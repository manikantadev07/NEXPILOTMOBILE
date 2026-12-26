package com.example.ui.screens

import android.os.Build
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccessibilityNew
import androidx.compose.material.icons.outlined.FilterNone
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.control.PermissionsSnapshot
import com.example.ui.components.NexPilotCursorMascot
import com.example.ui.theme.EmeraldGranted
import com.example.ui.theme.InterFont
import com.example.ui.theme.OledBlack
import com.example.ui.theme.PlusJakartaSans
import com.example.ui.theme.PureWhite

/**
 * Exact copy-paste visual match to Screenshot 4:
 * Exact 3D mascot + "NexPilot" / spaced "MOBILE" -> "Enable Permissions"
 * -> 3 dark-glass #151821 cards with #212A39 icon badges & #1B2330 "Allow" pills
 * (turning green checkmark when granted) -> bottom pure white "Continue" pill.
 */
@Composable
fun PermissionsScreen(
    permissions: PermissionsSnapshot,
    onRequestAccessibility: () -> Unit,
    onRequestMicrophone: () -> Unit,
    onRequestOverlay: () -> Unit,
    onRequestNotifications: () -> Unit = {},
    onContinueClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(OledBlack)
            .windowInsetsPadding(WindowInsets.safeDrawing),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 460.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 18.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(modifier = Modifier.height(4.dp))

            NexPilotCursorMascot(
                modifier = Modifier.size(192.dp),
                glowIntensity = 0.96f,
                contentDescription = stringResource(R.string.cd_cursor_mascot),
            )

            Text(
                text = stringResource(R.string.brand_title),
                fontFamily = PlusJakartaSans,
                fontWeight = FontWeight.Bold,
                fontSize = 27.sp,
                letterSpacing = (-0.5).sp,
                color = PureWhite,
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = stringResource(R.string.brand_subtitle),
                fontFamily = PlusJakartaSans,
                fontWeight = FontWeight.Medium,
                fontSize = 11.5.sp,
                letterSpacing = 5.5.sp,
                color = Color(0xFF8AA7C9),
            )

            Spacer(modifier = Modifier.height(26.dp))

            Text(
                text = stringResource(R.string.permissions_heading),
                fontFamily = PlusJakartaSans,
                fontWeight = FontWeight.Bold,
                fontSize = 30.5.sp,
                letterSpacing = (-0.6).sp,
                color = PureWhite,
                textAlign = TextAlign.Center,
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = stringResource(R.string.permissions_subtitle),
                fontFamily = InterFont,
                fontSize = 14.5.sp,
                color = Color(0xFF94A0B5),
                textAlign = TextAlign.Center,
            )

            Spacer(modifier = Modifier.height(28.dp))

            PermissionGlassCard(
                icon = Icons.Outlined.AccessibilityNew,
                iconContentDescription = stringResource(R.string.cd_accessibility_icon),
                title = stringResource(R.string.perm_accessibility_title),
                subtitle = stringResource(R.string.perm_accessibility_subtitle),
                granted = permissions.accessibilityGranted,
                onAllowClick = onRequestAccessibility,
                testTag = "allow_accessibility_button",
            )

            Spacer(modifier = Modifier.height(14.dp))

            PermissionGlassCard(
                icon = Icons.Rounded.Mic,
                iconContentDescription = stringResource(R.string.cd_mic_icon),
                title = stringResource(R.string.perm_mic_title),
                subtitle = stringResource(R.string.perm_mic_subtitle),
                granted = permissions.microphoneGranted,
                onAllowClick = onRequestMicrophone,
                testTag = "allow_mic_button",
            )

            Spacer(modifier = Modifier.height(14.dp))

            PermissionGlassCard(
                icon = Icons.Outlined.FilterNone,
                iconContentDescription = stringResource(R.string.cd_overlay_icon),
                title = stringResource(R.string.perm_overlay_title),
                subtitle = stringResource(R.string.perm_overlay_subtitle),
                granted = permissions.overlayGranted,
                onAllowClick = onRequestOverlay,
                testTag = "allow_overlay_button",
            )

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                Spacer(modifier = Modifier.height(14.dp))

                PermissionGlassCard(
                    icon = Icons.Outlined.Notifications,
                    iconContentDescription = stringResource(R.string.cd_notifications_icon),
                    title = stringResource(R.string.perm_notifications_title),
                    subtitle = stringResource(R.string.perm_notifications_subtitle),
                    granted = permissions.notificationsGranted,
                    onAllowClick = onRequestNotifications,
                    testTag = "allow_notifications_button",
                )
            }

            Spacer(modifier = Modifier.weight(1f, fill = true))
            Spacer(modifier = Modifier.height(28.dp))

            Button(
                onClick = onContinueClick,
                shape = RoundedCornerShape(32.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = PureWhite,
                    contentColor = OledBlack,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(55.dp)
                    .testTag("permissions_continue_button"),
            ) {
                Text(
                    text = stringResource(R.string.btn_continue),
                    fontFamily = PlusJakartaSans,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 16.5.sp,
                )
            }

            Spacer(modifier = Modifier.height(10.dp))
        }
    }
}

@Composable
private fun PermissionGlassCard(
    icon: ImageVector,
    iconContentDescription: String,
    title: String,
    subtitle: String,
    granted: Boolean,
    onAllowClick: () -> Unit,
    testTag: String,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color(0xFF151821), RoundedCornerShape(20.dp))
            .border(
                width = 1.dp,
                color = if (granted) EmeraldGranted.copy(alpha = 0.48f) else Color(0xFF283042),
                shape = RoundedCornerShape(20.dp),
            )
            .padding(horizontal = 16.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(46.dp)
                .background(Color(0xFF212A39), RoundedCornerShape(12.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = iconContentDescription,
                tint = Color(0xFF63A8FF),
                modifier = Modifier.size(24.dp),
            )
        }

        Spacer(modifier = Modifier.width(14.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                fontFamily = PlusJakartaSans,
                fontWeight = FontWeight.SemiBold,
                fontSize = 16.sp,
                color = PureWhite,
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = subtitle,
                fontFamily = InterFont,
                fontSize = 13.sp,
                color = Color(0xFF8C97AB),
            )
        }

        Spacer(modifier = Modifier.width(10.dp))

        if (granted) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .testTag(testTag),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .background(EmeraldGranted.copy(alpha = 0.16f), CircleShape)
                        .border(1.2.dp, EmeraldGranted.copy(alpha = 0.78f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = stringResource(R.string.cd_permission_granted),
                        tint = EmeraldGranted,
                        modifier = Modifier.size(19.dp),
                    )
                }
            }
        } else {
            OutlinedButton(
                onClick = onAllowClick,
                shape = RoundedCornerShape(24.dp),
                border = BorderStroke(1.dp, Color(0xFF3E485E)),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = Color(0xFF1B2330),
                    contentColor = PureWhite,
                ),
                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 0.dp),
                modifier = Modifier
                    .height(48.dp)
                    .testTag(testTag),
            ) {
                Text(
                    text = stringResource(R.string.btn_allow),
                    fontFamily = PlusJakartaSans,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 14.sp,
                )
            }
        }
    }
}
