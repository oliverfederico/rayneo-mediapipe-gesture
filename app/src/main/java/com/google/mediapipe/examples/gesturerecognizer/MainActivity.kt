/*
 * Copyright 2022 The TensorFlow Authors. All Rights Reserved.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *             http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.google.mediapipe.examples.gesturerecognizer

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.util.Range
import android.view.View
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.ffalcon.mercury.android.sdk.ui.activity.BaseMirrorActivity
import com.ffalcon.mercury.android.sdk.core.make3DEffectForSide
import com.google.mediapipe.examples.gesturerecognizer.databinding.ActivityMainBinding
import com.google.mediapipe.tasks.vision.core.RunningMode
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.collectLatest

@OptIn(ExperimentalCamera2Interop::class)
class MainActivity : BaseMirrorActivity<ActivityMainBinding>(), GestureRecognizerHelper.GestureRecognizerListener {
    private val viewModel: MainViewModel by viewModels()

    private lateinit var gestureRecognizerHelper: GestureRecognizerHelper
    private var imageAnalyzer: ImageAnalysis? = null
    private var cameraProvider: ProcessCameraProvider? = null
    private var preview: Preview? = null
    
    private var availableCameraIds = listOf<String>()
    private var currentCameraIndex = 0

    private lateinit var backgroundExecutor: ExecutorService
    private lateinit var systemMonitor: SystemMonitor

    // HUD Smoothing Variables
    private var frameCount = 0
    private var lastFpsTimestamp = 0L
    private var smoothedOutputFps = 0
    private var smoothedCameraFps = 0
    
    // Confidence Smoothing Variables
    private var accumulatedConfidence = 0f
    private var confidenceSampleCount = 0
    private var smoothedConfidence = -1f

    private val requestPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { isGranted: Boolean ->
            if (isGranted) {
                enumerateCamerasAndStart()
            } else {
                showTemporaryMessage("Camera Permission Denied")
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        
        systemMonitor = SystemMonitor(this)
        backgroundExecutor = Executors.newSingleThreadExecutor()

        backgroundExecutor.execute {
            gestureRecognizerHelper = GestureRecognizerHelper(
                context = this,
                runningMode = RunningMode.LIVE_STREAM,
                minHandDetectionConfidence = viewModel.currentMinHandDetectionConfidence,
                minHandTrackingConfidence = viewModel.currentMinHandTrackingConfidence,
                minHandPresenceConfidence = viewModel.currentMinHandPresenceConfidence,
                currentDelegate = viewModel.currentDelegate,
                gestureRecognizerListener = this,
                isFrontCamera = false 
            )
        }

        initEvent()
        observeUiState()

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            enumerateCamerasAndStart()
        } else {
            requestPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }
    
    private fun enumerateCamerasAndStart() {
        try {
            val cameraManager = getSystemService(Context.CAMERA_SERVICE) as CameraManager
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
        
        setUpCamera()
    }

    private fun initEvent() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                templeActionViewModel.state.collect { action ->
                    val actionName = action.javaClass.simpleName
                    val state = viewModel.uiState.value
                    when (actionName) {
                        "DoubleClick" -> {
                            if (state.isMenuVisible) {
                                viewModel.closeMenu()
                            } else {
                                finish() // Exit gesture
                            }
                        }
                        "TripleClick" -> {
                            viewModel.toggleMenu()
                        }
                        "Click" -> {
                            if (state.isMenuVisible) {
                                when (state.menuSelectedIndex) {
                                    0, 4 -> {
                                        viewModel.selectMenuAction()
                                    }
                                    1 -> {
                                        viewModel.selectMenuAction()
                                        bindCameraUseCases() 
                                    }
                                    2 -> {
                                        val newDelegate = if (viewModel.currentDelegate == GestureRecognizerHelper.DELEGATE_GPU) {
                                            GestureRecognizerHelper.DELEGATE_CPU
                                        } else {
                                            GestureRecognizerHelper.DELEGATE_GPU
                                        }
                                        viewModel.setDelegate(newDelegate)
                                        updateMenuUi(viewModel.uiState.value)
                                        backgroundExecutor.execute {
                                            gestureRecognizerHelper.currentDelegate = newDelegate
                                            gestureRecognizerHelper.clearGestureRecognizer()
                                            gestureRecognizerHelper.setupGestureRecognizer()
                                        }
                                    }
                                    3 -> {
                                        currentCameraIndex = (currentCameraIndex + 1) % availableCameraIds.size
                                        updateMenuUi(viewModel.uiState.value)
                                        bindCameraUseCases()
                                    }
                                }
                            }
                        }
                        "SlideForward", "SlideDownwards" -> {
                            viewModel.nextMenuItem()
                        }
                        "SlideBackward", "SlideUpwards" -> {
                            viewModel.previousMenuItem()
                        }
                    }
                }
            }
        }
    }

    private fun observeUiState() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.uiState.collectLatest { state ->
                    updateMenuUi(state)
                }
            }
        }
    }

    private fun updateMenuUi(state: UiState) {
        mBindingPair.updateView {
            menuLayout.visibility = if (state.isMenuVisible) View.VISIBLE else View.GONE
            hudTextView.visibility = if (state.isHudVisible) View.VISIBLE else View.GONE
            viewFinder.visibility = if (state.isVideoVisible) View.VISIBLE else View.GONE

            val colorSelected = ContextCompat.getColor(this@MainActivity, R.color.ar_cyan)
            val colorUnselected = ContextCompat.getColor(this@MainActivity, R.color.ar_text_unselected)

            val hudStr = getString(if (state.isHudVisible) R.string.ar_hud_toggle_on else R.string.ar_hud_toggle_off)
            btnToggleHud.text = if (state.menuSelectedIndex == 0) hudStr.replace("  ", "> ") else hudStr.replace("> ", "  ")
            btnToggleHud.setTextColor(if (state.menuSelectedIndex == 0) colorSelected else colorUnselected)
            make3DEffectForSide(btnToggleHud, mBindingPair.checkIsLeft(this), state.menuSelectedIndex == 0, 5f)

            val camStr = getString(if (state.isVideoVisible) R.string.ar_cam_toggle_on else R.string.ar_cam_toggle_off)
            btnToggleCam.text = if (state.menuSelectedIndex == 1) camStr.replace("  ", "> ") else camStr.replace("> ", "  ")
            btnToggleCam.setTextColor(if (state.menuSelectedIndex == 1) colorSelected else colorUnselected)
            make3DEffectForSide(btnToggleCam, mBindingPair.checkIsLeft(this), state.menuSelectedIndex == 1, 5f)

            val hwStr = getString(if (viewModel.currentDelegate == GestureRecognizerHelper.DELEGATE_GPU) R.string.ar_hw_toggle_gpu else R.string.ar_hw_toggle_cpu)
            btnToggleDevice.text = if (state.menuSelectedIndex == 2) hwStr.replace("  ", "> ") else hwStr.replace("> ", "  ")
            btnToggleDevice.setTextColor(if (state.menuSelectedIndex == 2) colorSelected else colorUnselected)
            make3DEffectForSide(btnToggleDevice, mBindingPair.checkIsLeft(this), state.menuSelectedIndex == 2, 5f)

            val targetCameraId = availableCameraIds.getOrNull(currentCameraIndex) ?: "0"
            val lensBaseStr = getString(if (state.menuSelectedIndex == 3) R.string.ar_lens_toggle else R.string.ar_lens_toggle_inactive)
            btnToggleLens.text = String.format(lensBaseStr, targetCameraId)
            btnToggleLens.setTextColor(if (state.menuSelectedIndex == 3) colorSelected else colorUnselected)
            make3DEffectForSide(btnToggleLens, mBindingPair.checkIsLeft(this), state.menuSelectedIndex == 3, 5f)

            val statsModeStr = if (state.isDetailedStats) "DETAIL" else "SIMPLE"
            val statsBaseStr = getString(if (state.menuSelectedIndex == 4) R.string.ar_stats_toggle else R.string.ar_stats_toggle_inactive)
            btnToggleStats.text = String.format(statsBaseStr, statsModeStr)
            btnToggleStats.setTextColor(if (state.menuSelectedIndex == 4) colorSelected else colorUnselected)
            make3DEffectForSide(btnToggleStats, mBindingPair.checkIsLeft(this), state.menuSelectedIndex == 4, 5f)
        }
    }

    override fun onResume() {
        super.onResume()
        systemMonitor.start()
        
        lastFpsTimestamp = SystemClock.uptimeMillis()
        frameCount = 0

        backgroundExecutor.execute {
            if (this::gestureRecognizerHelper.isInitialized && gestureRecognizerHelper.isClosed()) {
                gestureRecognizerHelper.setupGestureRecognizer()
            }
        }
    }

    override fun onPause() {
        super.onPause()
        systemMonitor.stop()
        
        if (this::gestureRecognizerHelper.isInitialized) {
            viewModel.setMinHandDetectionConfidence(gestureRecognizerHelper.minHandDetectionConfidence)
            viewModel.setMinHandTrackingConfidence(gestureRecognizerHelper.minHandTrackingConfidence)
            viewModel.setMinHandPresenceConfidence(gestureRecognizerHelper.minHandPresenceConfidence)
            viewModel.setDelegate(gestureRecognizerHelper.currentDelegate)
            backgroundExecutor.execute { gestureRecognizerHelper.clearGestureRecognizer() }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        backgroundExecutor.shutdown()
        backgroundExecutor.awaitTermination(Long.MAX_VALUE, TimeUnit.NANOSECONDS)
    }

    private fun setUpCamera() {
        val cameraProviderFuture = ProcessCameraProvider.getInstance(this)
        cameraProviderFuture.addListener({
            cameraProvider = cameraProviderFuture.get()
            bindCameraUseCases()
        }, ContextCompat.getMainExecutor(this))
    }

    @OptIn(ExperimentalCamera2Interop::class)
    @SuppressLint("UnsafeOptInUsageError")
    private fun bindCameraUseCases() {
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
            runOnUiThread {
                showTemporaryMessage("Cam $targetCameraId invalid via CameraX")
            }
            if (targetCameraId != "0" && currentCameraIndex != 0) {
                 currentCameraIndex = 0
                 updateMenuUi(viewModel.uiState.value)
                 bindCameraUseCases()
            }
            return
        }

        // Cap the Camera framerate to 30 FPS at the hardware level using Camera2Interop
        // This prevents the camera hardware from spinning up to 60fps and burning power
        val builder = Preview.Builder().setTargetAspectRatio(AspectRatio.RATIO_4_3)
        val ext = Camera2Interop.Extender(builder)
        ext.setCaptureRequestOption(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, Range(15, 30))
        preview = builder.build()

        mBindingPair.setLeft {
            preview?.setSurfaceProvider(viewFinder.surfaceProvider)
        }

        // Apply the same 30 FPS hardware cap to the ImageAnalyzer pipeline
        val analyzerBuilder = ImageAnalysis.Builder()
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_BLOCK_PRODUCER)
            .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
            .setTargetResolution(android.util.Size(640, 480))
            
        val analyzerExt = Camera2Interop.Extender(analyzerBuilder)
        analyzerExt.setCaptureRequestOption(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, Range(15, 30))
        
        imageAnalyzer = analyzerBuilder.build()
            .also {
                it.setAnalyzer(backgroundExecutor) { image ->
                    gestureRecognizerHelper.recognizeLiveStream(imageProxy = image)
                }
            }

        cameraProvider.unbindAll()

        try {
            if (viewModel.uiState.value.isVideoVisible) {
                cameraProvider.bindToLifecycle(this, cameraSelector, preview, imageAnalyzer)
            } else {
                cameraProvider.bindToLifecycle(this, cameraSelector, imageAnalyzer)
            }
        } catch (exc: Exception) {
            Log.e("Hand gesture recognizer", "Use case binding failed", exc)
            runOnUiThread {
                showTemporaryMessage("Failed to bind Cam $targetCameraId")
            }
        }
    }

    override fun onError(error: String, errorCode: Int) {
        runOnUiThread {
            showTemporaryMessage(error)
        }
    }

    private fun showTemporaryMessage(message: String) {
        mBindingPair.updateView {
            gestureResultTextView.text = message
        }
    }

    private fun updateSmoothedStats(inferenceTime: Long, liveConfidence: Float) {
        frameCount++
        
        // Only accumulate confidence if a hand is actively detected
        if (liveConfidence >= 0f) {
            accumulatedConfidence += liveConfidence
            confidenceSampleCount++
        }

        val currentTime = SystemClock.uptimeMillis()
        
        if (currentTime - lastFpsTimestamp >= 1000) {
            smoothedOutputFps = frameCount
            smoothedCameraFps = if (inferenceTime > 0) (1000 / inferenceTime).toInt() else 0
            
            // Calculate average confidence over the last second
            smoothedConfidence = if (confidenceSampleCount > 0) {
                accumulatedConfidence / confidenceSampleCount
            } else {
                -1f
            }
            
            // Reset accumulators
            frameCount = 0
            accumulatedConfidence = 0f
            confidenceSampleCount = 0
            lastFpsTimestamp = currentTime
        }
    }

    override fun onResults(resultBundle: GestureRecognizerHelper.ResultBundle) {
        val cpuTemp = systemMonitor.getThrottledCpuTemperature()
        val gpuTemp = systemMonitor.getThrottledGpuTemperature()
        
        val cpuTempStr = if (cpuTemp > 0) String.format(Locale.US, "%.1f", cpuTemp) else "N/A"
        val gpuTempStr = if (gpuTemp > 0) String.format(Locale.US, "%.1f", gpuTemp) else "N/A"
        
        val batteryTemp = systemMonitor.batteryTemp
        val batteryLevel = systemMonitor.batteryLevel
        val isChargingStr = if (systemMonitor.isCharging) "(Charging)" else ""

        val results = resultBundle.results.firstOrNull()
        val gestureCategories = results?.gestures()
        
        var liveConfidence = -1f
        if (gestureCategories?.isNotEmpty() == true) {
            val bestGesture = gestureCategories.first().firstOrNull()
            if (bestGesture != null) {
                liveConfidence = bestGesture.score()
            }
        }

        // Cache smoothed metrics on the background thread before switching to UI
        updateSmoothedStats(resultBundle.inferenceTime, liveConfidence)

        runOnUiThread {
            var gestureName = getString(R.string.ar_waiting_gesture)
            if (gestureCategories?.isNotEmpty() == true) {
                val bestGesture = gestureCategories.first().firstOrNull()
                if (bestGesture != null) {
                    gestureName = bestGesture.categoryName()
                }
            }

            val state = viewModel.uiState.value

            if (state.isHudVisible) {
                val thermalStatus = systemMonitor.getThermalStatusString()
                
                var hudText = "Cam: $smoothedOutputFps FPS | Out: $smoothedCameraFps FPS\n"
                
                if (smoothedConfidence >= 0f) {
                    hudText += "Conf: ${String.format(Locale.US, "%.2f", smoothedConfidence)}\n"
                }
                
                hudText += "T: Bat ${batteryTemp}°C, CPU $cpuTempStr°C, GPU $gpuTempStr°C\n"
                
                // Only display Thermal Status if it is actively throttling
                hudText += if (thermalStatus != "NONE") {
                    "B: $batteryLevel% $isChargingStr | Thm: $thermalStatus"
                } else {
                    "B: $batteryLevel% $isChargingStr"
                }
                
                if (state.isDetailedStats) {
                    val details = systemMonitor.detailedCpuTemps.entries.joinToString("\n") { 
                        "${it.key}: ${String.format(Locale.US, "%.1f", it.value)}°C" 
                    }
                    if (details.isNotEmpty()) {
                        hudText += "\n-- Thermals --\n$details"
                    }
                }
                
                mBindingPair.updateView { hudTextView.text = hudText }
            }

            mBindingPair.updateView {
                gestureResultTextView.text = gestureName
                
                // RayNeo X3 Pro Enhancement: Add 3D Binocular Parallax to the result text
                make3DEffectForSide(gestureResultTextView, mBindingPair.checkIsLeft(this), true, 10f)
                
                if (results != null) {
                    overlay.setResults(
                        results,
                        resultBundle.inputImageHeight,
                        resultBundle.inputImageWidth,
                        RunningMode.LIVE_STREAM
                    )
                } else {
                    overlay.clear()
                }
                overlay.invalidate()
            }
        }
    }
}
