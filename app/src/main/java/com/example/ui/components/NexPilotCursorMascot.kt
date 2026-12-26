package com.example.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import com.example.R
import com.example.ui.theme.AccentCyan
import com.example.ui.theme.AccentDeepViolet
import com.example.ui.theme.AccentViolet

/**
 * Renders the exact photorealistic 3D puffy pearl-silver iridescent cursor mascot
 * extracted cleanly from the user's reference art (zero background seams, zero watermarks),
 * layered over a smooth ambient violet-blue to cyan radial glow aura.
 *
 * When [blinkProgress] > 0f, smoothly draws matched pearl-silver eyelids closing
 * vertically top-to-bottom over the exact coordinates of both glossy black oval eyes.
 */
@Composable
fun NexPilotCursorMascot(
    modifier: Modifier = Modifier,
    blinkProgress: Float = 0f,
    glowIntensity: Float = 1f,
    contentDescription: String? = "NexPilot cursor mascot",
) {
    val clampedBlink = blinkProgress.coerceIn(0f, 1f)
    val clampedGlow = glowIntensity.coerceIn(0f, 1.5f)

    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        // 1. Soft atmospheric radial violet-blue (left) + cyan (right) aura glow
        if (clampedGlow > 0f) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val s = size.minDimension
                val cx = size.width / 2f
                val cy = size.height / 2f

                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            AccentDeepViolet.copy(alpha = 0.36f * clampedGlow),
                            AccentViolet.copy(alpha = 0.14f * clampedGlow),
                            Color.Transparent,
                        ),
                        center = Offset(cx - s * 0.14f, cy + s * 0.06f),
                        radius = s * 0.48f,
                    ),
                    radius = s * 0.48f,
                    center = Offset(cx - s * 0.14f, cy + s * 0.06f),
                )

                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            AccentCyan.copy(alpha = 0.32f * clampedGlow),
                            AccentCyan.copy(alpha = 0.10f * clampedGlow),
                            Color.Transparent,
                        ),
                        center = Offset(cx + s * 0.15f, cy - s * 0.05f),
                        radius = s * 0.47f,
                    ),
                    radius = s * 0.47f,
                    center = Offset(cx + s * 0.15f, cy - s * 0.05f),
                )
            }
        }

        // 2. Exact photorealistic 3D cursor mascot PNG (transparent background, spotless cutout)
        Image(
            painter = painterResource(id = R.drawable.mascot_cursor_exact),
            contentDescription = contentDescription,
            contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxSize(0.76f),
        )

        // 3. Smooth vertical top-to-bottom blink eyelid overlay matched to sampled pearl cheek colors
        if (clampedBlink > 0.01f) {
            Canvas(modifier = Modifier.fillMaxSize(0.76f)) {
                val w = size.width
                val h = size.height

                // Coordinates derived directly from 512x512 connected-component centroids of mascot_cursor_exact.png:
                // Left eye bbox: 44x69 at (146, 179), Right eye bbox: 44x69 at (241, 163)
                val padX = 2.5f / 512f
                val padY = 2.5f / 512f

                val leftLidH = ((69f / 512f) + padY * 2f) * h * clampedBlink
                val leftX = ((146f / 512f) - padX) * w
                val leftY = ((179f / 512f) - padY) * h
                val leftW = ((44f / 512f) + padX * 2f) * w

                rotate(degrees = -5f, pivot = Offset(leftX + leftW / 2f, leftY + ((69f / 512f) * h) / 2f)) {
                    drawRoundRect(
                        brush = Brush.verticalGradient(
                            colors = listOf(Color(0xFFD9DCE8), Color(0xFFC4CADB), Color(0xFFB6BDD0)),
                            startY = leftY,
                            endY = leftY + leftLidH,
                        ),
                        topLeft = Offset(leftX, leftY),
                        size = Size(leftW, leftLidH),
                        cornerRadius = CornerRadius(leftW * 0.48f, leftW * 0.48f),
                    )
                }

                val rightLidH = ((69f / 512f) + padY * 2f) * h * clampedBlink
                val rightX = ((241f / 512f) - padX) * w
                val rightY = ((163f / 512f) - padY) * h
                val rightW = ((44f / 512f) + padX * 2f) * w

                rotate(degrees = -5f, pivot = Offset(rightX + rightW / 2f, rightY + ((69f / 512f) * h) / 2f)) {
                    drawRoundRect(
                        brush = Brush.verticalGradient(
                            colors = listOf(Color(0xFFECE6F0), Color(0xFFD5D7E4), Color(0xFFBDC4D6)),
                            startY = rightY,
                            endY = rightY + rightLidH,
                        ),
                        topLeft = Offset(rightX, rightY),
                        size = Size(rightW, rightLidH),
                        cornerRadius = CornerRadius(rightW * 0.48f, rightW * 0.48f),
                    )
                }
            }
        }
    }
}
