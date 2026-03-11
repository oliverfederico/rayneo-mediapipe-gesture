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

import androidx.lifecycle.ViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class UiState(
    val isHudVisible: Boolean = true,
    val isVideoVisible: Boolean = false,
    val isDetailedStats: Boolean = false,
    val isMenuVisible: Boolean = false,
    val menuSelectedIndex: Int = 0 // 0: HUD, 1: CAM, 2: HW, 3: LENS, 4: STATS
)

class MainViewModel : ViewModel() {
    // Default to GPU for AR glasses to improve performance and lower CPU heat/power consumption
    private var _delegate: Int = GestureRecognizerHelper.DELEGATE_GPU
    private var _minHandDetectionConfidence: Float =
        GestureRecognizerHelper.DEFAULT_HAND_DETECTION_CONFIDENCE
    private var _minHandTrackingConfidence: Float = GestureRecognizerHelper
        .DEFAULT_HAND_TRACKING_CONFIDENCE
    private var _minHandPresenceConfidence: Float = GestureRecognizerHelper
        .DEFAULT_HAND_PRESENCE_CONFIDENCE
    
    val currentDelegate: Int get() = _delegate
    val currentMinHandDetectionConfidence: Float get() = _minHandDetectionConfidence
    val currentMinHandTrackingConfidence: Float get() = _minHandTrackingConfidence
    val currentMinHandPresenceConfidence: Float get() = _minHandPresenceConfidence

    private val _uiState = MutableStateFlow(UiState())
    val uiState: StateFlow<UiState> = _uiState.asStateFlow()

    private val _gestureResultText = MutableStateFlow("Wait…")
    val gestureResultText: StateFlow<String> = _gestureResultText.asStateFlow()

    private val _hudText = MutableStateFlow("Loading HUD…")
    val hudText: StateFlow<String> = _hudText.asStateFlow()

    // HUD Smoothing Variables
    private var frameCount = 0
    private var lastFpsTimestamp = 0L
    private var smoothedOutputFps = 0
    private var smoothedCameraFps = 0
    
    // Confidence Smoothing Variables
    private var accumulatedConfidence = 0f
    private var confidenceSampleCount = 0
    private var smoothedConfidence = -1f

    fun updateGestureResultText(text: String) {
        _gestureResultText.value = text
    }

    fun updateHudText(text: String) {
        _hudText.value = text
    }

    fun processResults(
        inferenceTime: Long, 
        liveConfidence: Float, 
        systemMonitor: SystemMonitor
    ) {
        frameCount++
        
        // Only accumulate confidence if a hand is actively detected
        if (liveConfidence >= 0f) {
            accumulatedConfidence += liveConfidence
            confidenceSampleCount++
        }

        val currentTime = android.os.SystemClock.uptimeMillis()
        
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

        val state = uiState.value
        if (state.isHudVisible) {
            formatHudText(systemMonitor, state.isDetailedStats)
        }
    }

    private fun formatHudText(systemMonitor: SystemMonitor, isDetailedStats: Boolean) {
        val cpuTemp = systemMonitor.getThrottledCpuTemperature()
        val gpuTemp = systemMonitor.getThrottledGpuTemperature()
        
        val cpuTempStr = if (cpuTemp > 0) String.format(java.util.Locale.US, "%.1f", cpuTemp) else "N/A"
        val gpuTempStr = if (gpuTemp > 0) String.format(java.util.Locale.US, "%.1f", gpuTemp) else "N/A"
        
        val batteryTemp = systemMonitor.batteryTemp
        val batteryLevel = systemMonitor.batteryLevel
        val isChargingStr = if (systemMonitor.isCharging) "(Charging)" else ""

        val thermalStatus = systemMonitor.getThermalStatusString()
        
        var hudTextStr = "Cam: $smoothedOutputFps FPS | Out: $smoothedCameraFps FPS\n"
        
        if (smoothedConfidence >= 0f) {
            hudTextStr += "Conf: ${String.format(java.util.Locale.US, "%.2f", smoothedConfidence)}\n"
        }
        
        hudTextStr += "T: Bat ${batteryTemp}°C, CPU $cpuTempStr°C, GPU $gpuTempStr°C\n"
        
        // Only display Thermal Status if it is actively throttling
        hudTextStr += if (thermalStatus != "NONE") {
            "B: $batteryLevel% $isChargingStr | Thm: $thermalStatus"
        } else {
            "B: $batteryLevel% $isChargingStr"
        }
        
        if (isDetailedStats) {
            val details = systemMonitor.detailedCpuTemps.entries.joinToString("\n") { 
                "${it.key}: ${String.format(java.util.Locale.US, "%.1f", it.value)}°C" 
            }
            if (details.isNotEmpty()) {
                hudTextStr += "\n-- Thermals --\n$details"
            }
        }
        _hudText.value = hudTextStr
    }

    fun setDelegate(delegate: Int) {
        _delegate = delegate
    }

    fun setMinHandDetectionConfidence(confidence: Float) {
        _minHandDetectionConfidence = confidence
    }

    fun setMinHandTrackingConfidence(confidence: Float) {
        _minHandTrackingConfidence = confidence
    }

    fun setMinHandPresenceConfidence(confidence: Float) {
        _minHandPresenceConfidence = confidence
    }

    // UI Actions
    fun closeMenu() {
        _uiState.update { it.copy(isMenuVisible = false) }
    }

    fun toggleMenu() {
        _uiState.update { it.copy(isMenuVisible = !it.isMenuVisible) }
    }

    fun selectMenuAction() {
        _uiState.update { state ->
            if (!state.isMenuVisible) return@update state
            when (state.menuSelectedIndex) {
                0 -> state.copy(isHudVisible = !state.isHudVisible)
                1 -> state.copy(isVideoVisible = !state.isVideoVisible)
                // 2 and 3 are handled by activity since they need hardware/camera interaction, 
                // but we might want to move it here or just trigger an event. Let's let activity 
                // handle the specific side effects while observing state if needed, or we return an event.
                4 -> state.copy(isDetailedStats = !state.isDetailedStats)
                else -> state
            }
        }
    }

    fun nextMenuItem() {
        _uiState.update { state ->
            if (state.isMenuVisible) state.copy(menuSelectedIndex = (state.menuSelectedIndex + 1) % 5)
            else state
        }
    }

    fun previousMenuItem() {
        _uiState.update { state ->
            if (state.isMenuVisible) state.copy(menuSelectedIndex = (state.menuSelectedIndex - 1 + 5) % 5)
            else state
        }
    }
}
