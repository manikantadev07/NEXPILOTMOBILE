package com.example.ui.screens

import androidx.compose.animation.core.EaseInOutSine
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.ui.components.NexPilotCursorMascot
import com.example.ui.theme.AccentCyan
import com.example.ui.theme.AccentDeepViolet
import com.example.ui.theme.AccentViolet
import com.example.ui.theme.CrispWhite
import com.example.ui.theme.InterFont
import com.example.ui.theme.OledBlack
import com.example.ui.theme.PlusJakartaSans
import com.example.ui.theme.PureWhite

/**
 * Exact copy-paste visual match to Screenshot 2:
 * Pure #06070B OLED black with zero clutter.
 * Top-right circular dark-gray three-dots button opening ONLY 4 options:
 *   1. Add widget to home screen
 *   2. Add quick settings
 *   3. Switch account
 *   4. Sign out
 * Center: One large dark-glass glowing circle with soft violet-blue-to-cyan outer glow
 * and crisp gradient border stacking: exact 3D mascot -> "NexPilot Mobile" -> bold "Start".
 */
@Composable
fun StartCircleScreen(
    isServiceActive: Boolean,
    historyCount: Int = 0,
    statusBanner: String?,
    onBannerConsumed: () -> Unit,
    onStartCircleClick: () -> Unit,
    onOpenHistoryClick: () -> Unit = {},
    onAddWidgetClick: () -> Unit,
    onAddQuickSettingsClick: () -> Unit,
    onSwitchAccountClick: () -> Unit,
    onSignOutClick: () -> Unit,
) {
    var menuExpanded by remember { mutableStateOf(false) }
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(statusBanner) {
        if (!statusBanner.isNullOrBlank()) {
            snackbarHostState.showSnackbar(statusBanner)
            onBannerConsumed()
        }
    }

    val pulse = rememberInfiniteTransition(label = "aura_pulse")
    val glowAlpha by pulse.animateFloat(
        initialValue = 0.78f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2800, easing = EaseInOutSine),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "glow_alpha",
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(OledBlack)
            .windowInsetsPadding(WindowInsets.safeDrawing),
    ) {
        // Top-left circular dark-gray History button (balances top-right menu button cleanly)
        Box(
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(top = 12.dp, start = 16.dp),
        ) {
            IconButton(
                onClick = onOpenHistoryClick,
                modifier = Modifier.testTag("history_menu_button"),
            ) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .background(Color(0xFF21242E), CircleShape)
                        .border(1.dp, Color(0xFF525661), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.History,
                        contentDescription = stringResource(R.string.cd_history_button),
                        tint = Color(0xFFD5DAE5),
                        modifier = Modifier.size(22.dp),
                    )
                    if (historyCount > 0) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(7.dp)
                                .size(7.dp)
                                .background(AccentCyan, CircleShape),
                        )
                    }
                }
            }
        }

        // Top-right circular dark-gray three-dots menu button (exact Screenshot 2 match)
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(top = 12.dp, end = 16.dp),
        ) {
            IconButton(
                onClick = { menuExpanded = true },
                modifier = Modifier.testTag("settings_menu_button"),
            ) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .background(Color(0xFF21242E), CircleShape)
                        .border(1.dp, Color(0xFF525661), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.MoreHoriz,
                        contentDescription = stringResource(R.string.cd_more_options),
                        tint = Color(0xFFD5DAE5),
                        modifier = Modifier.size(22.dp),
                    )
                }
            }

            DropdownMenu(
                expanded = menuExpanded,
                onDismissRequest = { menuExpanded = false },
                shape = RoundedCornerShape(18.dp),
                containerColor = Color(0xFF141822),
                border = BorderStroke(1.dp, Color(0xFF2E3649)),
            ) {
                DropdownMenuItem(
                    text = {
                        Text(
                            text = stringResource(R.string.menu_add_widget),
                            fontFamily = InterFont,
                            fontSize = 14.5.sp,
                            color = CrispWhite,
                        )
                    },
                    onClick = {
                        menuExpanded = false
                        onAddWidgetClick()
                    },
                    modifier = Modifier.testTag("menu_add_widget"),
                )
                DropdownMenuItem(
                    text = {
                        Text(
                            text = stringResource(R.string.menu_add_qs),
                            fontFamily = InterFont,
                            fontSize = 14.5.sp,
                            color = CrispWhite,
                        )
                    },
                    onClick = {
                        menuExpanded = false
                        onAddQuickSettingsClick()
                    },
                    modifier = Modifier.testTag("menu_add_qs"),
                )
                DropdownMenuItem(
                    text = {
                        Text(
                            text = stringResource(R.string.menu_switch_account),
                            fontFamily = InterFont,
                            fontSize = 14.5.sp,
                            color = CrispWhite,
                        )
                    },
                    onClick = {
                        menuExpanded = false
                        onSwitchAccountClick()
                    },
                    modifier = Modifier.testTag("menu_switch_account"),
                )
                DropdownMenuItem(
                    text = {
                        Text(
                            text = stringResource(R.string.menu_sign_out),
                            fontFamily = InterFont,
                            fontSize = 14.5.sp,
                            color = Color(0xFFFCA5A5),
                        )
                    },
                    onClick = {
                        menuExpanded = false
                        onSignOutClick()
                    },
                    modifier = Modifier.testTag("menu_sign_out"),
                )
            }
        }

        // Centered glowing Start circle (exact Screenshot 2 match)
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 24.dp),
            contentAlignment = Alignment.Center,
        ) {
            val circleSize = minOf(maxWidth * 0.87f, maxHeight * 0.47f, 326.dp)
            val auraCanvasSize = circleSize * 1.54f

            Canvas(modifier = Modifier.size(auraCanvasSize)) {
                val r = size.minDimension / 2f
                val cx = size.width / 2f
                val cy = size.height / 2f

                // Outer violet-purple glow (left side matching Screenshot 2)
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            AccentDeepViolet.copy(alpha = 0.32f * glowAlpha),
                            AccentViolet.copy(alpha = 0.12f * glowAlpha),
                            Color.Transparent,
                        ),
                        center = Offset(cx - r * 0.28f, cy + r * 0.04f),
                        radius = r * 0.78f,
                    ),
                    radius = r * 0.78f,
                    center = Offset(cx - r * 0.28f, cy + r * 0.04f),
                )

                // Outer cyan glow (right side matching Screenshot 2)
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            Color(0xFF67A1B7).copy(alpha = 0.34f * glowAlpha),
                            AccentCyan.copy(alpha = 0.12f * glowAlpha),
                            Color.Transparent,
                        ),
                        center = Offset(cx + r * 0.26f, cy - r * 0.04f),
                        radius = r * 0.78f,
                    ),
                    radius = r * 0.78f,
                    center = Offset(cx + r * 0.26f, cy - r * 0.04f),
                )

                // Crisp luminous violet-to-cyan gradient border ring
                val ringRadius = circleSize.toPx() / 2f
                drawCircle(
                    brush = Brush.linearGradient(
                        colors = listOf(
                            Color(0xFFC084FC),
                            Color(0xFF9F8CFF),
                            Color(0xFF7DD3FC),
                            Color(0xFF67E8F9),
                        ),
                        start = Offset(cx - ringRadius, cy),
                        end = Offset(cx + ringRadius, cy),
                    ),
                    radius = ringRadius,
                    center = Offset(cx, cy),
                    style = Stroke(width = 2.8.dp.toPx()),
                )
            }

            // Inner dark-glass circle button (#2C3242 top sheen fading into deep obsidian glass)
            Box(
                modifier = Modifier
                    .size(circleSize)
                    .clip(CircleShape)
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                Color(0xFF2C3242),
                                Color(0xFF1A1F2B),
                                Color(0xFF0E1118),
                            ),
                        )
                    )
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = ripple(color = AccentCyan.copy(alpha = 0.35f)),
                        onClick = onStartCircleClick,
                    )
                    .testTag("start_circle_button"),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    NexPilotCursorMascot(
                        modifier = Modifier.size(circleSize * 0.56f),
                        glowIntensity = 0.72f,
                        contentDescription = stringResource(R.string.cd_cursor_mascot),
                    )
                    Text(
                        text = stringResource(R.string.brand_full),
                        fontFamily = InterFont,
                        fontWeight = FontWeight.Normal,
                        fontSize = 18.5.sp,
                        color = Color(0xFFA2AEC2),
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = stringResource(
                            if (isServiceActive) R.string.stop_button_label else R.string.start_button_label
                        ),
                        fontFamily = PlusJakartaSans,
                        fontWeight = FontWeight.Bold,
                        fontSize = 32.sp,
                        letterSpacing = (-0.5).sp,
                        color = PureWhite,
                    )
                }
            }
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(horizontal = 20.dp, vertical = 20.dp),
        )
    }
}
