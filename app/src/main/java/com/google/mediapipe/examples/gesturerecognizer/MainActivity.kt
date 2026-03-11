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
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.ffalcon.mercury.android.sdk.ui.activity.BaseMirrorActivity
import com.google.mediapipe.examples.gesturerecognizer.databinding.ActivityMainBinding
import com.google.mediapipe.tasks.vision.core.RunningMode
import kotlinx.coroutines.launch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class MainActivity : BaseMirrorActivity<ActivityMainBinding>(), GestureRecognizerHelper.GestureRecognizerListener {
    private val viewModel: MainViewModel by viewModels()

    private lateinit var gestureRecognizerHelper: GestureRecognizerHelper
    private lateinit var cameraManager: CameraCaptureManager

    // We instantiate these once and pass them into the Compose View
    private lateinit var overlayViewLeft: OverlayView
    private lateinit var overlayViewRight: OverlayView
    private lateinit var previewViewLeft: androidx.camera.view.PreviewView
    private lateinit var previewViewRight: androidx.camera.view.PreviewView

    private lateinit var backgroundExecutor: ExecutorService
    private lateinit var systemMonitor: SystemMonitor

    private val requestPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { isGranted: Boolean ->
            if (isGranted) {
                cameraManager.startCamera()
            } else {
                viewModel.updateGestureResultText("Camera Permission Denied")
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        systemMonitor = SystemMonitor(this)
        backgroundExecutor = Executors.newSingleThreadExecutor()

        // Initialize legacy views needed by CameraX and MediaPipe
        overlayViewLeft = OverlayView(this, null)
        overlayViewRight = OverlayView(this, null)
        previewViewLeft = androidx.camera.view.PreviewView(this)
        previewViewRight = androidx.camera.view.PreviewView(this)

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

        cameraManager = CameraCaptureManager(
            context = this,
            lifecycleOwner = this,
            viewModel = viewModel,
            backgroundExecutor = backgroundExecutor,
            previewView = previewViewLeft // The SDK automatically handles binocular replication of this surface in theory
        ) { imageProxy ->
            gestureRecognizerHelper.recognizeLiveStream(imageProxy = imageProxy)
        }

        mBindingPair.updateView {
            val isLeft = mBindingPair.checkIsLeft(this)
            composeView.setContent {
                val gestureResultText by viewModel.gestureResultText.collectAsState()
                val hudText by viewModel.hudText.collectAsState()

                GestureArScreen(
                    viewModel = viewModel,
                    gestureResultText = gestureResultText,
                    hudText = hudText,
                    isLeft = isLeft,
                    previewView = if (isLeft) previewViewLeft else previewViewRight,
                    overlayView = if (isLeft) overlayViewLeft else overlayViewRight
                )
            }
        }

        initEvent()

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            cameraManager.startCamera()
        } else {
            requestPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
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
                                        cameraManager.bindCameraUseCases() 
                                    }
                                    2 -> {
                                        val newDelegate = if (viewModel.currentDelegate == GestureRecognizerHelper.DELEGATE_GPU) {
                                            GestureRecognizerHelper.DELEGATE_CPU
                                        } else {
                                            GestureRecognizerHelper.DELEGATE_GPU
                                        }
                                        viewModel.setDelegate(newDelegate)
                                        // Fake an update to trigger Compose recompilation for delegate change
                                        viewModel.selectMenuAction()
                                        viewModel.selectMenuAction()
                                        backgroundExecutor.execute {
                                            gestureRecognizerHelper.currentDelegate = newDelegate
                                            gestureRecognizerHelper.clearGestureRecognizer()
                                            gestureRecognizerHelper.setupGestureRecognizer()
                                        }
                                    }
                                    3 -> {
                                        cameraManager.nextCamera()
                                        // Fake an update to trigger Compose recompilation
                                        viewModel.selectMenuAction()
                                        viewModel.selectMenuAction()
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

    override fun onResume() {
        super.onResume()
        systemMonitor.start()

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

    override fun onError(error: String, errorCode: Int) {
        viewModel.updateGestureResultText(error)
    }

    override fun onResults(resultBundle: GestureRecognizerHelper.ResultBundle) {
        val results = resultBundle.results.firstOrNull()
        val gestureCategories = results?.gestures()

        var liveConfidence = -1f
        var gestureName = getString(R.string.ar_waiting_gesture)

        if (gestureCategories?.isNotEmpty() == true) {
            val bestGesture = gestureCategories.first().firstOrNull()
            if (bestGesture != null) {
                liveConfidence = bestGesture.score()
                gestureName = bestGesture.categoryName()
            }
        }

        // Offload calculation and formatting to ViewModel
        viewModel.processResults(resultBundle.inferenceTime, liveConfidence, systemMonitor)
        viewModel.updateGestureResultText(gestureName)

        runOnUiThread {
            if (results != null) {
                overlayViewLeft.setResults(results, resultBundle.inputImageHeight, resultBundle.inputImageWidth, RunningMode.LIVE_STREAM)
                overlayViewRight.setResults(results, resultBundle.inputImageHeight, resultBundle.inputImageWidth, RunningMode.LIVE_STREAM)
            } else {
                overlayViewLeft.clear()
                overlayViewRight.clear()
            }
            overlayViewLeft.invalidate()
            overlayViewRight.invalidate()
        }
    }
}
