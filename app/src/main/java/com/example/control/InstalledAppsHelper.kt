package com.example.control

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import java.util.Locale

enum class AppInstallStatus {
    INSTALLED,
    NOT_INSTALLED,
    UNKNOWN_OR_UNVERIFIED,
}

data class InstalledAppInfo(
    val displayName: String,
    val lowercaseName: String,
    val packageName: String,
)

data class AppResolutionResult(
    val status: AppInstallStatus,
    val appInfo: InstalledAppInfo? = null,
    val packageName: String? = null,
    val hasLaunchIntent: Boolean = false,
    val isEnabled: Boolean = false,
    val diagnostic: String = "",
)

sealed interface AppLaunchOutcome {
    data class Launched(val appInfo: InstalledAppInfo) : AppLaunchOutcome
    data class InstalledButNotLaunchable(
        val appInfo: InstalledAppInfo,
        val reason: String,
    ) : AppLaunchOutcome
    data class NotInstalled(val packageName: String?, val label: String) : AppLaunchOutcome
    data class UnknownOrUnverified(
        val packageName: String?,
        val label: String,
        val reason: String,
    ) : AppLaunchOutcome
}

/**
 * Discovers launchable apps via PackageManager, resolves canonical package IDs without
 * confusing related apps (e.g., YouTube vs YouTube Music, Chrome vs other browsers),
 * and strictly distinguishes INSTALLED vs NOT_INSTALLED vs UNKNOWN_OR_UNVERIFIED.
 */
object InstalledAppsHelper {

    const val YOUTUBE_PACKAGE = "com.google.android.youtube"
    const val YOUTUBE_MUSIC_PACKAGE = "com.google.android.apps.youtube.music"
    const val CHROME_PACKAGE = "com.android.chrome"

    private val CANONICAL_PACKAGE_ALIASES: List<Pair<List<String>, Pair<String, String>>> = listOf(
        // Put more specific names BEFORE shorter prefixes (YouTube Music before YouTube)
        listOf("youtube music", "yt music", "com.google.android.apps.youtube.music") to
            ("YouTube Music" to YOUTUBE_MUSIC_PACKAGE),
        listOf("youtube", "you tube", "yt", "యూట్యూబ్", "యూ ట్యూబ్", "यूट्यूब", "यू ट्यूब", "युट्युब", YOUTUBE_PACKAGE) to
            ("YouTube" to YOUTUBE_PACKAGE),
        listOf("google chrome", "chrome", "క్రోమ్", "क्रोम", CHROME_PACKAGE) to
            ("Chrome" to CHROME_PACKAGE),
        listOf("whatsapp business", "com.whatsapp.w4b") to
            ("WhatsApp Business" to "com.whatsapp.w4b"),
        listOf("whatsapp", "whats app", "wa", "వాట్సాప్", "వాట్స్ యాప్", "వాట్సప్", "व्हाट्सएप", "व्हाट्सऐप", "वॉट्सऐप", "com.whatsapp") to
            ("WhatsApp" to "com.whatsapp"),
        listOf("instagram", "insta", "ig", "ఇన్‌స్టాగ్రామ్", "ఇన్స్టాగ్రామ్", "ఇన్స్టా", "इंस्टाग्राम", "इंस्टा", "com.instagram.android") to
            ("Instagram" to "com.instagram.android"),
        listOf("play store", "google play store", "playstore", "google play", "ప్లే స్టోర్", "प्ले स्टोर", "com.android.vending") to
            ("Play Store" to "com.android.vending"),
        listOf("settings", "system settings", "సెట్టింగ్స్", "सेटिंग्स", "com.android.settings") to
            ("Settings" to "com.android.settings"),
        listOf("gmail", "google mail", "జీమెయిల్", "जीमेल", "com.google.android.gm") to
            ("Gmail" to "com.google.android.gm"),
        listOf("maps", "google maps", "మ్యాప్స్", "गूगल मैप्स", "com.google.android.apps.maps") to
            ("Maps" to "com.google.android.apps.maps"),
        listOf("telegram", "టెలిగ్రామ్", "टेलीग्राम", "org.telegram.messenger") to
            ("Telegram" to "org.telegram.messenger"),
        listOf("spotify", "స్పాటిఫై", "स्पॉटिफाई", "com.spotify.music") to
            ("Spotify" to "com.spotify.music"),
        listOf("capcut", "cap cut", "క్యాప్ కట్", "క్యాప్‌కట్", "com.lemon.lvoverseas") to
            ("CapCut" to "com.lemon.lvoverseas"),
        listOf("vn", "vn editor", "vn video editor", "వీఎన్", "విఎన్", "वीएन", "com.frontrow.vlog") to
            ("VN Video Editor" to "com.frontrow.vlog"),
        listOf("inshot", "in shot", "ఇన్‌షాట్", "ఇన్ షాట్", "com.camerasideas.instashot") to
            ("InShot" to "com.camerasideas.instashot"),
        listOf("snapseed", "snap seed", "స్నాప్ సీడ్", "com.niksoftware.snapseed") to
            ("Snapseed" to "com.niksoftware.snapseed"),
        listOf("bgmi", "battlegrounds mobile india", "com.pubg.imobile") to
            ("BGMI" to "com.pubg.imobile"),
    )

    private val COMMON_SYNONYMS: Map<String, List<String>> = mapOf(
        "youtube" to listOf("youtube", "you tube", "yt", YOUTUBE_PACKAGE),
        "youtube music" to listOf("youtube music", "yt music", YOUTUBE_MUSIC_PACKAGE),
        "whatsapp" to listOf("whatsapp", "whats app", "wa", "com.whatsapp"),
        "chrome" to listOf("chrome", "google chrome", CHROME_PACKAGE),
        "instagram" to listOf("instagram", "insta", "ig", "com.instagram.android"),
        "settings" to listOf("settings", "system settings", "com.android.settings"),
        "play store" to listOf("play store", "google play store", "playstore", "google play", "com.android.vending"),
        "photos" to listOf("photos", "google photos", "gallery", "photo gallery", "com.google.android.apps.photos"),
        "gmail" to listOf("gmail", "mail", "email", "google mail", "com.google.android.gm"),
        "messages" to listOf("messages", "sms", "text messages", "messaging", "com.google.android.apps.messaging", "com.samsung.android.messaging"),
        "phone" to listOf("phone", "dialer", "calls", "call", "com.google.android.dialer", "com.samsung.android.dialer"),
        "maps" to listOf("maps", "google maps", "navigation", "com.google.android.apps.maps"),
        "camera" to listOf("camera", "com.android.camera", "com.google.android.GoogleCamera", "com.sec.android.app.camera"),
        "telegram" to listOf("telegram", "org.telegram.messenger"),
        "spotify" to listOf("spotify", "com.spotify.music"),
        "capcut" to listOf("capcut", "cap cut", "com.lemon.lvoverseas"),
        "vn" to listOf("vn", "vn video editor", "com.frontrow.vlog"),
        "inshot" to listOf("inshot", "in shot", "com.camerasideas.instashot"),
        "snapseed" to listOf("snapseed", "com.niksoftware.snapseed"),
        "bgmi" to listOf("bgmi", "battlegrounds mobile india", "com.pubg.imobile"),
    )

    // Guard against confusing distinct apps during loose containment/fuzzy fallback.
    private val EXCLUSIVE_CANONICAL_PACKAGES: Map<String, Set<String>> = mapOf(
        "youtube" to setOf(YOUTUBE_PACKAGE),
        "youtube music" to setOf(YOUTUBE_MUSIC_PACKAGE),
        "chrome" to setOf(CHROME_PACKAGE),
    )

    private const val CACHE_TTL_MS = 15_000L

    @Volatile
    private var cachedApps: List<InstalledAppInfo> = emptyList()

    @Volatile
    private var cacheTimestampMs: Long = 0L

    fun invalidateCache() {
        cachedApps = emptyList()
        cacheTimestampMs = 0L
    }

    fun resolveCanonicalPackage(requestedNameOrPackage: String): Pair<String, String>? {
        val raw = requestedNameOrPackage.trim()
        if (raw.isEmpty()) return null
        val lower = raw.lowercase(Locale.ROOT).replace(Regex("[.,!?।]+$"), "").trim()
        val norm = normalizeKey(lower)

        for ((aliases, labelAndPkg) in CANONICAL_PACKAGE_ALIASES) {
            for (alias in aliases) {
                val aliasLower = alias.lowercase(Locale.ROOT)
                if (lower == aliasLower || (norm.isNotEmpty() && norm == normalizeKey(aliasLower))) {
                    return labelAndPkg
                }
            }
        }
        return null
    }

    fun getInstalledApps(context: Context, forceRefresh: Boolean = false): List<InstalledAppInfo> {
        val now = System.currentTimeMillis()
        val currentCache = cachedApps
        if (!forceRefresh && currentCache.isNotEmpty() && now - cacheTimestampMs < CACHE_TTL_MS) {
            return currentCache
        }

        val pm = context.packageManager
        val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolveList = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentActivities(launcherIntent, PackageManager.ResolveInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentActivities(launcherIntent, 0)
            }
        }.getOrDefault(emptyList())

        val seenPackages = HashSet<String>()
        val result = ArrayList<InstalledAppInfo>(resolveList.size)
        for (info in resolveList) {
            val pkg = info.activityInfo?.packageName ?: continue
            if (pkg == context.packageName) continue
            if (!seenPackages.add(pkg)) continue
            val label = runCatching { info.loadLabel(pm).toString().trim() }.getOrDefault("")
            if (label.isEmpty()) continue
            result.add(
                InstalledAppInfo(
                    displayName = label,
                    lowercaseName = label.lowercase(Locale.ROOT),
                    packageName = pkg,
                )
            )
        }
        return result.sortedBy { it.lowercaseName }.also {
            if (it.isNotEmpty()) {
                cachedApps = it
                cacheTimestampMs = now
            }
        }
    }

    /**
     * Compact list sent to the Supabase planning agent: e.g. "youtube: com.google.android.youtube"
     */
    fun getCompactInstalledApps(context: Context?, limit: Int = 80): List<String> {
        if (context == null) return emptyList()
        return getInstalledApps(context)
            .take(limit)
            .map { "${it.lowercaseName}: ${it.packageName}" }
    }

    /**
     * Inspects PackageManager directly for [packageName] and distinguishes:
     * - INSTALLED (even if launch intent is null or app is disabled)
     * - NOT_INSTALLED (ONLY when PackageManager throws NameNotFoundException)
     * - UNKNOWN_OR_UNVERIFIED (visibility/security/system lookup error)
     */
    fun inspectPackage(
        context: Context,
        packageName: String,
        fallbackLabel: String? = null,
    ): AppResolutionResult {
        val pkg = packageName.trim()
        if (pkg.isEmpty()) {
            return AppResolutionResult(
                status = AppInstallStatus.UNKNOWN_OR_UNVERIFIED,
                diagnostic = "empty_package_name",
            )
        }
        val pm = context.packageManager
        return try {
            val pkgInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(pkg, 0)
            }
            val appInfo = pkgInfo.applicationInfo
            val enabled = appInfo?.enabled != false
            val label = runCatching {
                appInfo?.let { pm.getApplicationLabel(it).toString().trim() }.orEmpty()
            }.getOrDefault("").ifBlank { fallbackLabel?.takeIf { it.isNotBlank() } ?: pkg }
            val launchIntent = resolveLaunchIntent(pm, pkg)
            AppResolutionResult(
                status = AppInstallStatus.INSTALLED,
                appInfo = InstalledAppInfo(
                    displayName = label,
                    lowercaseName = label.lowercase(Locale.ROOT),
                    packageName = pkg,
                ),
                packageName = pkg,
                hasLaunchIntent = launchIntent != null,
                isEnabled = enabled,
                diagnostic = when {
                    !enabled -> "installed_disabled"
                    launchIntent == null -> "installed_no_launch_intent"
                    else -> "installed_launchable"
                },
            )
        } catch (_: PackageManager.NameNotFoundException) {
            AppResolutionResult(
                status = AppInstallStatus.NOT_INSTALLED,
                packageName = pkg,
                diagnostic = "name_not_found",
            )
        } catch (se: SecurityException) {
            AppResolutionResult(
                status = AppInstallStatus.UNKNOWN_OR_UNVERIFIED,
                packageName = pkg,
                diagnostic = "security_exception:${se.message.orEmpty()}",
            )
        } catch (e: Exception) {
            AppResolutionResult(
                status = AppInstallStatus.UNKNOWN_OR_UNVERIFIED,
                packageName = pkg,
                diagnostic = "lookup_error:${e.javaClass.simpleName}",
            )
        }
    }

    /**
     * Authoritative app status resolver. Checks canonical package ID directly via PackageManager
     * first so an installed YouTube or Chrome is NEVER misreported as missing due to a stale
     * launcher cache or alias mismatch.
     */
    fun resolveAppStatus(context: Context, requestedNameOrPackage: String): AppResolutionResult {
        val raw = requestedNameOrPackage.trim()
        if (raw.isEmpty()) {
            return AppResolutionResult(
                status = AppInstallStatus.UNKNOWN_OR_UNVERIFIED,
                diagnostic = "empty_query",
            )
        }

        // 1. Direct package name query (e.g., "com.google.android.youtube", "com.android.chrome")
        if (looksLikePackageName(raw)) {
            return inspectPackage(context, raw, fallbackLabel = null)
        }

        // 2. Canonical alias query (e.g., "youtube" / "యూట్యూబ్" -> com.google.android.youtube,
        //    "chrome" / "క్రోమ్" -> com.android.chrome) — strict, no YouTube Music confusion.
        val canonical = resolveCanonicalPackage(raw)
        if (canonical != null) {
            return inspectPackage(context, canonical.second, fallbackLabel = canonical.first)
        }

        // 3. Installed launcher query for arbitrary user apps
        val installed = getInstalledApps(context)
        val matched = resolveFromList(installed, raw)
        if (matched != null) {
            return inspectPackage(context, matched.packageName, fallbackLabel = matched.displayName)
        }

        // Retry once bypassing cache in case an app was just installed.
        val refreshed = getInstalledApps(context, forceRefresh = true)
        val refreshedMatch = resolveFromList(refreshed, raw)
        if (refreshedMatch != null) {
            return inspectPackage(context, refreshedMatch.packageName, fallbackLabel = refreshedMatch.displayName)
        }

        // If launcher query returned completely empty on Android, package visibility may be restricted.
        return if (refreshed.isEmpty()) {
            AppResolutionResult(
                status = AppInstallStatus.UNKNOWN_OR_UNVERIFIED,
                diagnostic = "launcher_query_empty",
            )
        } else {
            AppResolutionResult(
                status = AppInstallStatus.NOT_INSTALLED,
                diagnostic = "not_found_in_installed_apps",
            )
        }
    }

    fun resolveApp(context: Context, requestedNameOrPackage: String): InstalledAppInfo? {
        val status = resolveAppStatus(context, requestedNameOrPackage)
        return if (status.status == AppInstallStatus.INSTALLED) status.appInfo else null
    }

    internal fun resolveFromList(
        installed: List<InstalledAppInfo>,
        requestedNameOrPackage: String,
    ): InstalledAppInfo? {
        val raw = requestedNameOrPackage.trim()
        if (raw.isEmpty() || installed.isEmpty()) return null
        val lower = raw.lowercase(Locale.ROOT)
        val normalizedQuery = normalizeKey(lower)

        // 1. Exact package match
        installed.firstOrNull { it.packageName.equals(raw, ignoreCase = true) }?.let { return it }

        // 2. Exact lowercase display name match
        installed.firstOrNull { it.lowercaseName == lower }?.let { return it }

        // 3. Normalized alphanumeric match ("play store" == "playstore", "whats app" == "whatsapp")
        installed.firstOrNull { normalizeKey(it.lowercaseName) == normalizedQuery }?.let { return it }

        // 4. Known synonym match against installed apps
        for ((key, variants) in COMMON_SYNONYMS) {
            if (variants.any { it == lower || normalizeKey(it) == normalizedQuery }) {
                val allowedPackages = EXCLUSIVE_CANONICAL_PACKAGES[key]
                for (variant in variants) {
                    installed.firstOrNull { app ->
                        (allowedPackages == null || app.packageName in allowedPackages) && (
                            app.packageName.equals(variant, ignoreCase = true) ||
                                app.lowercaseName == variant ||
                                normalizeKey(app.lowercaseName) == normalizeKey(variant)
                            )
                    }?.let { return it }
                }
                // If query explicitly maps to an exclusive canonical app (e.g. "youtube" or "chrome"),
                // do NOT fall through and accidentally pick "YouTube Music" or another browser!
                if (allowedPackages != null) return null
            }
        }

        // 5. Prefix or containment match (shortest matching label wins)
        val prefixMatch = installed
            .filter { it.lowercaseName.startsWith(lower) || normalizeKey(it.lowercaseName).startsWith(normalizedQuery) }
            .minByOrNull { it.lowercaseName.length }
        if (prefixMatch != null) return prefixMatch

        val containsMatch = installed
            .filter {
                it.lowercaseName.contains(lower) ||
                    lower.contains(it.lowercaseName) ||
                    it.packageName.lowercase(Locale.ROOT).contains(normalizedQuery)
            }
            .minByOrNull { it.lowercaseName.length }
        if (containsMatch != null) return containsMatch

        // 6. Fuzzy Levenshtein similarity for mild speech-recognition typos (e.g. "watsapp")
        var bestApp: InstalledAppInfo? = null
        var bestScore = Int.MAX_VALUE
        val maxAllowedDistance = (normalizedQuery.length / 3).coerceIn(1, 3)
        for (app in installed) {
            val candidate = normalizeKey(app.lowercaseName)
            val dist = levenshtein(normalizedQuery, candidate)
            if (dist <= maxAllowedDistance && dist < bestScore) {
                bestScore = dist
                bestApp = app
            }
        }
        return bestApp
    }

    /**
     * Resolves and launches an app while explicitly distinguishing:
     * Launched vs InstalledButNotLaunchable vs NotInstalled vs UnknownOrUnverified.
     * NEVER treats a null launch intent or lookup error as NOT_INSTALLED.
     */
    fun launchResolvedApp(
        context: Context,
        requestedNameOrPackage: String,
        fallbackLabel: String? = null,
    ): AppLaunchOutcome {
        val resolution = resolveAppStatus(context, requestedNameOrPackage)
        val label = resolution.appInfo?.displayName ?: fallbackLabel ?: requestedNameOrPackage
        return when (resolution.status) {
            AppInstallStatus.NOT_INSTALLED -> AppLaunchOutcome.NotInstalled(
                packageName = resolution.packageName,
                label = label,
            )

            AppInstallStatus.UNKNOWN_OR_UNVERIFIED -> AppLaunchOutcome.UnknownOrUnverified(
                packageName = resolution.packageName,
                label = label,
                reason = resolution.diagnostic,
            )

            AppInstallStatus.INSTALLED -> {
                val appInfo = resolution.appInfo ?: InstalledAppInfo(
                    displayName = label,
                    lowercaseName = label.lowercase(Locale.ROOT),
                    packageName = resolution.packageName.orEmpty(),
                )
                val pm = context.packageManager
                val launchIntent = resolveLaunchIntent(pm, appInfo.packageName)
                if (launchIntent == null) {
                    return AppLaunchOutcome.InstalledButNotLaunchable(
                        appInfo = appInfo,
                        reason = if (!resolution.isEnabled) "app_disabled" else "no_launcher_intent",
                    )
                }
                launchIntent.addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
                )
                val started = runCatching {
                    context.startActivity(launchIntent)
                    true
                }.getOrDefault(false)
                if (started) {
                    AppLaunchOutcome.Launched(appInfo)
                } else {
                    AppLaunchOutcome.InstalledButNotLaunchable(
                        appInfo = appInfo,
                        reason = "start_activity_failed",
                    )
                }
            }
        }
    }

    fun launchApp(context: Context, requestedNameOrPackage: String): InstalledAppInfo? =
        (launchResolvedApp(context, requestedNameOrPackage) as? AppLaunchOutcome.Launched)?.appInfo

    private fun resolveLaunchIntent(pm: PackageManager, packageName: String): Intent? {
        runCatching { pm.getLaunchIntentForPackage(packageName) }.getOrNull()?.let { return it }
        // Fallback: query launcher activity explicitly scoped to the target package.
        val scopedIntent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
            setPackage(packageName)
        }
        val match = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentActivities(scopedIntent, PackageManager.ResolveInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentActivities(scopedIntent, 0)
            }.firstOrNull()
        }.getOrNull() ?: return null
        return Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
            setClassName(match.activityInfo.packageName, match.activityInfo.name)
        }
    }

    private fun looksLikePackageName(value: String): Boolean =
        value.contains('.') && !value.contains(' ') && Regex("^[a-zA-Z0-9_.]+$").matches(value)

    private fun normalizeKey(text: String): String =
        text.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]"), "")

    private fun levenshtein(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        val dp = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            var prev = dp[0]
            dp[0] = i
            for (j in 1..b.length) {
                val temp = dp[j]
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                dp[j] = minOf(dp[j] + 1, dp[j - 1] + 1, prev + cost)
                prev = temp
            }
        }
        return dp[b.length]
    }
}
