package com.google.mediapipe.examples.gesturerecognizer

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView

@Composable
fun GestureArScreen(
    viewModel: MainViewModel,
    gestureResultText: String,
    hudText: String,
    isLeft: Boolean,
    previewView: androidx.camera.view.PreviewView,
    overlayView: OverlayView
) {
    val uiState by viewModel.uiState.collectAsState()

    // Base Frame
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Transparent) // AR needs transparent background
    ) {
        // Camera Preview (only visible if enabled and we manage its lifecycle externally)
        if (uiState.isVideoVisible) {
            AndroidView(
                factory = { previewView },
                modifier = Modifier.fillMaxSize()
            )
        }

        // MediaPipe Overlay
        AndroidView(
            factory = { overlayView },
            modifier = Modifier
                .fillMaxSize()
                .padding(30.dp)
        )

        // HUD Text
        if (uiState.isHudVisible) {
            Text(
                text = hudText,
                color = Color(0xFF44FF66), // ar_green
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(30.dp)
            )
        }

        // Gesture Result Text (with 3D parallax effect)
        Text(
            text = gestureResultText,
            color = Color(0xFF4DE2FF), // ar_cyan
            fontSize = 28.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 32.dp)
                // Fake 3D effect: positive X offset on left eye, negative on right
                .offset(x = if (isLeft) 10.dp else (-10).dp)
        )

        // AR Debug Menu
        if (uiState.isMenuVisible) {
            Column(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .padding(start = 30.dp)
                    .background(Color.Black) // ar_menu_bg (Pure black = transparent on optical waveguide)
                    .padding(16.dp)
            ) {
                Text(
                    text = "DEBUG MENU",
                    color = Color.White,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(bottom = 8.dp)
                )

                MenuItem(
                    label = if (uiState.isHudVisible) "HUD: [ON]" else "HUD: [OFF]",
                    isSelected = uiState.menuSelectedIndex == 0,
                    isLeft = isLeft
                )
                MenuItem(
                    label = if (uiState.isVideoVisible) "CAM: [ON]" else "CAM: [OFF]",
                    isSelected = uiState.menuSelectedIndex == 1,
                    isLeft = isLeft
                )
                MenuItem(
                    label = if (viewModel.currentDelegate == GestureRecognizerHelper.DELEGATE_GPU) "HW: [GPU]" else "HW: [CPU]",
                    isSelected = uiState.menuSelectedIndex == 2,
                    isLeft = isLeft
                )
                MenuItem(
                    // Lens toggle is complex since we don't have availableCameraIds here directly
                    // We'll pass it a simple label for now, or we can pass the string down
                    label = "LENS: TOGGLE",
                    isSelected = uiState.menuSelectedIndex == 3,
                    isLeft = isLeft
                )
                MenuItem(
                    label = if (uiState.isDetailedStats) "STATS: [DETAIL]" else "STATS: [SIMPLE]",
                    isSelected = uiState.menuSelectedIndex == 4,
                    isLeft = isLeft
                )
            }
        }
    }
}

@Composable
fun MenuItem(label: String, isSelected: Boolean, isLeft: Boolean) {
    val textColor = if (isSelected) Color(0xFF4DE2FF) else Color.White
    val prefix = if (isSelected) "> " else "  "
    
    Text(
        text = "$prefix$label",
        color = textColor,
        fontSize = 18.sp,
        fontWeight = FontWeight.Bold,
        modifier = Modifier
            .padding(8.dp)
            .offset(x = if (isSelected) (if (isLeft) 5.dp else (-5).dp) else 0.dp)
    )
}
