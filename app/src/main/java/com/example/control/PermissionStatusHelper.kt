package com.example.control

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import android.text.TextUtils
import androidx.core.content.ContextCompat
import com.example.service.NexPilotAccessibilityService

data class PermissionsSnapshot(
    val accessibilityGranted: Boolean = false,
    val microphoneGranted: Boolean = false,
    val overlayGranted: Boolean = false,
    val notificationsGranted: Boolean = true,
) {
    val allGranted: Boolean
        get() = accessibilityGranted && microphoneGranted && overlayGranted && notificationsGranted
}

object PermissionStatusHelper {
    fun readStatus(context: Context): PermissionsSnapshot {
        val notificationsOk = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
        return PermissionsSnapshot(
            accessibilityGranted = isAccessibilityServiceEnabled(context),
            microphoneGranted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.RECORD_AUDIO,
            ) == PackageManager.PERMISSION_GRANTED,
            overlayGranted = Settings.canDrawOverlays(context),
            notificationsGranted = notificationsOk,
        )
    }

    fun isAccessibilityServiceEnabled(context: Context): Boolean {
        if (NexPilotAccessibilityService.instance != null) return true
        val expectedComponent = ComponentName(
            context,
            NexPilotAccessibilityService::class.java,
        ).flattenToString()
        val enabledServices = Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
        ) ?: return false

        val splitter = TextUtils.SimpleStringSplitter(':')
        splitter.setString(enabledServices)
        while (splitter.hasNext()) {
            val component = splitter.next()
            if (component.equals(expectedComponent, ignoreCase = true)) {
                return true
            }
        }
        return false
    }
}
