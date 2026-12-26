package com.example.control

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import kotlinx.coroutines.delay

/**
 * Play Store app discovery, pre-install verification via PackageManager, and official
 * Play Store listing/search launcher. Never performs silent installs or bypasses Play protections.
 *
 * Strictly distinguishes:
 * - [AppInstallStatus.INSTALLED]
 * - [AppInstallStatus.NOT_INSTALLED] (only when PackageManager throws NameNotFoundException)
 * - [AppInstallStatus.UNKNOWN_OR_UNVERIFIED] (visibility/security/lookup errors)
 */
object PlayStoreInstaller {

    val KNOWN_OFFICIAL_PACKAGES: Map<String, Pair<String, String>> = linkedMapOf(
        // Put more specific names first so "youtube music" is never mistaken for "youtube".
        "youtube music" to ("YouTube Music" to "com.google.android.apps.youtube.music"),
        "yt music" to ("YouTube Music" to "com.google.android.apps.youtube.music"),
        "battlegrounds mobile india" to ("BGMI" to "com.pubg.imobile"),
        "vn video editor" to ("VN Video Editor" to "com.frontrow.vlog"),
        "google chrome" to ("Chrome" to "com.android.chrome"),
        "vn editor" to ("VN Video Editor" to "com.frontrow.vlog"),
        "bgmi" to ("BGMI" to "com.pubg.imobile"),
        "vn" to ("VN Video Editor" to "com.frontrow.vlog"),
        "capcut" to ("CapCut" to "com.lemon.lvoverseas"),
        "inshot" to ("InShot" to "com.camerasideas.instashot"),
        "kinemaster" to ("KineMaster" to "com.nexstreaming.app.kinemasterfree"),
        "instagram" to ("Instagram" to "com.instagram.android"),
        "whatsapp" to ("WhatsApp" to "com.whatsapp"),
        "telegram" to ("Telegram" to "org.telegram.messenger"),
        "snapseed" to ("Snapseed" to "com.niksoftware.snapseed"),
        "lightroom" to ("Lightroom" to "com.adobe.lrmobile"),
        "picsart" to ("Picsart" to "com.picsart.studio"),
        "canva" to ("Canva" to "com.canva.editor"),
        "spotify" to ("Spotify" to "com.spotify.music"),
        "youtube" to ("YouTube" to "com.google.android.youtube"),
        "chrome" to ("Chrome" to "com.android.chrome"),
        "yt" to ("YouTube" to "com.google.android.youtube"),
    )

    fun resolveKnownOfficialApp(appQuery: String): Pair<String, String>? {
        val norm = appQuery.trim().lowercase().replace(Regex("\\s+"), " ")
        if (norm.isEmpty()) return null
        KNOWN_OFFICIAL_PACKAGES[norm]?.let { return it }
        // Word-boundary check ordered longest-first to avoid partial/cross-app confusion.
        for ((k, value) in KNOWN_OFFICIAL_PACKAGES.entries.sortedByDescending { it.key.length }) {
            val regex = Regex("(^|\\s)${Regex.escape(k)}(\\s|$)")
            if (regex.containsMatchIn(norm)) return value
        }
        return null
    }

    fun checkInstallStatus(context: Context, packageName: String): AppInstallStatus {
        val pkg = packageName.trim()
        if (pkg.isEmpty()) return AppInstallStatus.UNKNOWN_OR_UNVERIFIED
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo(
                    pkg,
                    PackageManager.PackageInfoFlags.of(0L),
                )
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(pkg, 0)
            }
            AppInstallStatus.INSTALLED
        } catch (_: PackageManager.NameNotFoundException) {
            AppInstallStatus.NOT_INSTALLED
        } catch (_: SecurityException) {
            AppInstallStatus.UNKNOWN_OR_UNVERIFIED
        } catch (_: Exception) {
            AppInstallStatus.UNKNOWN_OR_UNVERIFIED
        }
    }

    fun isPackageInstalled(context: Context, packageName: String): Boolean =
        checkInstallStatus(context, packageName) == AppInstallStatus.INSTALLED

    fun openListingOrSearch(context: Context, appQuery: String): Boolean {
        val official = resolveKnownOfficialApp(appQuery)
        if (official != null) {
            return NexPilotFileWorkspace.openPlayStoreForPackage(context, official.second)
        }
        val encoded = Uri.encode(appQuery.trim())
        val marketSearch = Intent(Intent.ACTION_VIEW, Uri.parse("market://search?q=$encoded&c=apps")).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val webSearch = Intent(
            Intent.ACTION_VIEW,
            Uri.parse("https://play.google.com/store/search?q=$encoded&c=apps"),
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching { context.startActivity(marketSearch); true }
            .getOrElse {
                runCatching { context.startActivity(webSearch); true }.getOrDefault(false)
            }
    }

    /**
     * Polls PackageManager safely (without silent installs or bypassing Play Store dialogs)
     * until [targetPackage] or [appQuery] becomes installed or [timeoutMs] expires.
     */
    suspend fun awaitInstalledPackage(
        context: Context,
        appQuery: String,
        targetPackage: String? = resolveKnownOfficialApp(appQuery)?.second,
        timeoutMs: Long = 90_000L,
        pollIntervalMs: Long = 2_500L,
        isStillActive: () -> Boolean = { true },
    ): InstalledAppInfo? {
        val deadlineMs = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadlineMs && isStillActive()) {
            delay(pollIntervalMs)
            if (!isStillActive()) return null
            if (!targetPackage.isNullOrBlank() && checkInstallStatus(context, targetPackage) == AppInstallStatus.INSTALLED) {
                InstalledAppsHelper.invalidateCache()
                val resolved = InstalledAppsHelper.resolveApp(context, targetPackage)
                return resolved ?: InstalledAppInfo(
                    displayName = resolveKnownOfficialApp(appQuery)?.first ?: appQuery,
                    lowercaseName = appQuery.lowercase(),
                    packageName = targetPackage,
                )
            }
            val matched = InstalledAppsHelper.resolveAppStatus(context, appQuery)
            if (matched.status == AppInstallStatus.INSTALLED && matched.appInfo != null) {
                return matched.appInfo
            }
        }
        return null
    }
}
