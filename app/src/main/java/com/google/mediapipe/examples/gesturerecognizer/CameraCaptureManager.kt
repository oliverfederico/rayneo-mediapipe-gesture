package com.google.mediapipe.examples.gesturerecognizer

import android.annotation.SuppressLint
import android.content.Context
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.util.Log
import android.util.Range
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.core.*
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import java.util.concurrent.ExecutorService

class CameraCaptureManager(
    private val context: Context,
    private val lifecycleOwner: LifecycleOwner,
    private val viewModel: MainViewModel,
    private val backgroundExecutor: ExecutorService,
    private val previewView: PreviewView,
    private val onImageCaptured: (ImageProxy) -> Unit
) {
    private var cameraProvider: ProcessCameraProvider? = null
    private var preview: Preview? = null
    private var imageAnalyzer: ImageAnalysis? = null
    
    var availableCameraIds = listOf<String>()
        private set
        
    var currentCameraIndex = 0

    init {
        enumerateCameras()
    }

    private fun enumerateCameras() {
        try {
            val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            availableCameraIds = cameraManager.cameraIdList.toList()
            Log.d("Hand gesture recognizer", "Found hardware cameras: $availableCameraIds")
            if (availableCameraIds.isEmpty()) {
                availableCameraIds = listOf("0") // Fallback
            }

            // Prefer the IR/VGA spatial camera (usually ID 1) over the main RGB camera by default
            val vgaIndex = availableCameraIds.indexOf("1")
            if (vgaIndex != -1) {
                currentCameraIndex = vgaIndex
            }

        } catch (e: Exception) {
            Log.e("Hand gesture recognizer", "Failed to enumerate cameras", e)
            availableCameraIds = listOf("0")
        }
    }

    fun startCamera() {
        val cameraProviderFuture = ProcessCameraProvider.getInstance(context)
        cameraProviderFuture.addListener({
            cameraProvider = cameraProviderFuture.get()
            bindCameraUseCases()
        }, ContextCompat.getMainExecutor(context))
    }

    fun nextCamera() {
        currentCameraIndex = (currentCameraIndex + 1) % availableCameraIds.size
        bindCameraUseCases()
    }

    @SuppressLint("UnsafeOptInUsageError")
    fun bindCameraUseCases() {
        val cameraProvider = cameraProvider ?: return
        val targetCameraId = availableCameraIds.getOrNull(currentCameraIndex) ?: "0"

        val cameraSelector = CameraSelector.Builder()
            .addCameraFilter { cameraInfos ->
                cameraInfos.filter {
                    Camera2CameraInfo.from(it).cameraId == targetCameraId
                }
            }
            .build()

        if (!cameraProvider.hasCamera(cameraSelector)) {
            viewModel.updateGestureResultText("Cam $targetCameraId invalid via CameraX")
            if (targetCameraId != "0" && currentCameraIndex != 0) {
                 currentCameraIndex = 0
                 bindCameraUseCases()
            }
            return
        }

        // Cap the Camera framerate to 30 FPS at the hardware level using Camera2Interop
        // This prevents the camera hardware from spinning up to 60fps and burning power
        val resolutionSelector = ResolutionSelector.Builder()
            .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
            .build()
        val builder = Preview.Builder().setResolutionSelector(resolutionSelector)
        val ext = Camera2Interop.Extender(builder)
        ext.setCaptureRequestOption(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, Range(15, 30))
        preview = builder.build()

        // Bind surface only to the left view
        preview?.setSurfaceProvider(previewView.surfaceProvider)

        // Apply the same 30 FPS hardware cap to the ImageAnalyzer pipeline
        val analysisResolutionSelector = ResolutionSelector.Builder()
            .setResolutionStrategy(ResolutionStrategy(android.util.Size(640, 480), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER))
            .build()

        val analyzerBuilder = ImageAnalysis.Builder()
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_BLOCK_PRODUCER)
            .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
            .setResolutionSelector(analysisResolutionSelector)

        val analyzerExt = Camera2Interop.Extender(analyzerBuilder)
        analyzerExt.setCaptureRequestOption(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, Range(15, 30))

        imageAnalyzer = analyzerBuilder.build()
            .also {
                it.setAnalyzer(backgroundExecutor) { image ->
                    onImageCaptured(image)
                }
            }

        cameraProvider.unbindAll()

        try {
            if (viewModel.uiState.value.isVideoVisible) {
                cameraProvider.bindToLifecycle(lifecycleOwner, cameraSelector, preview, imageAnalyzer)
            } else {
                cameraProvider.bindToLifecycle(lifecycleOwner, cameraSelector, imageAnalyzer)
            }
        } catch (exc: Exception) {
            Log.e("Hand gesture recognizer", "Use case binding failed", exc)
            viewModel.updateGestureResultText("Failed to bind Cam $targetCameraId")
        }
    }
}