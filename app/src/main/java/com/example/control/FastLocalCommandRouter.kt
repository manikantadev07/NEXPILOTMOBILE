package com.example.control

import android.content.Context
import java.util.Locale

sealed interface FastLocalCommand {
    data class OpenApp(val packageName: String, val appLabel: String, val followUpGoal: String? = null) : FastLocalCommand
    data class InstallApp(val targetAppName: String, val fullGoal: String) : FastLocalCommand
    data class CloseCurrentApp(val swipeFromRecents: Boolean) : FastLocalCommand
    data class CloseNamedApp(val appLabel: String, val packageName: String?) : FastLocalCommand
    data object OpenGalleryPicker : FastLocalCommand
    data object GoHome : FastLocalCommand
    data object GoBack : FastLocalCommand
    data object OpenRecents : FastLocalCommand
    data class SwipeDirection(val direction: Direction, val isSmall: Boolean = false) : FastLocalCommand {
        enum class Direction { UP, DOWN, LEFT, RIGHT }
    }
    data class PinchZoom(val zoomIn: Boolean) : FastLocalCommand
    data class DoubleTapCenter(val label: String) : FastLocalCommand
    data class DragTrim(val dragRight: Boolean) : FastLocalCommand
    data object CheckDownloads : FastLocalCommand
    data class CreateFile(val title: String, val isSrt: Boolean) : FastLocalCommand
    data class SearchSfx(val query: String) : FastLocalCommand
    data class ImportLatestToEditor(val packageName: String?, val appLabel: String) : FastLocalCommand
    data class MapsSearch(val query: String, val startNavigation: Boolean = false) : FastLocalCommand
    data class SmsCompose(val recipient: String, val messageText: String) : FastLocalCommand
    data class GmailCompose(val recipient: String, val messageText: String) : FastLocalCommand
    data class CallContact(val recipient: String) : FastLocalCommand
    data class PhotoAdjust(val options: PhotoEditOptions) : FastLocalCommand
    data class VideoTrimEdit(val trimStartMs: Long, val removeAudio: Boolean = false, val targetHeightPx: Int? = null) : FastLocalCommand
    data class LoginAssist(val appLabel: String?, val packageName: String?, val fullGoal: String) : FastLocalCommand
    data class VnEditWorkflow(val plan: VnEditPlan, val fullGoal: String, val checkInstallFirst: Boolean) : FastLocalCommand
    data class ChromeNewTab(val openChromeFirst: Boolean, val fullGoal: String) : FastLocalCommand
}

enum class CommandPriority { P1_INSTANT_LOCAL, P2_CONTEXT_AWARE, P3_AI_ASSISTED }

data class IntentFrame(
    val language: SupportedLang,
    val originalUtterance: String,
    val actionType: String,
    val targetApp: String?,
    val query: String?,
    val position: Int?,
    val priority: CommandPriority,
    val confidence: Float,
    val localCommand: FastLocalCommand? = null,
)

/**
 * Zero-latency (<5ms) on-device multilingual command router.
 * Supports English, Telugu, Hindi, Tamil, Kannada, Malayalam, and mixed commands.
 * Multi-step commands launch the target app immediately and attach [followUpGoal] so
 * [AgentController] continues seamlessly via the HTTPS Supabase agent without delay.
 */
object FastLocalCommandRouter {

    private val APP_ALIASES: List<Pair<List<String>, Pair<String, List<String>>>> = listOf(
        // Video Editors
        listOf("capcut", "cap cut", "క్యాప్ కట్", "క్యాప్‌కట్") to ("CapCut" to listOf("com.lemon.lvoverseas")),
        listOf("inshot", "in shot", "ఇన్‌షాట్", "ఇన్ షాట్") to ("InShot" to listOf("com.camerasideas.instashot")),
        listOf("vn", "vn editor", "vn video") to ("VN" to listOf("com.frontrow.vlog")),
        listOf("kinemaster", "kine master", "కైన్ మాస్టర్") to ("KineMaster" to listOf("com.nexstreaming.app.kinemasterfree")),
        listOf("filmora", "filmorago") to ("Filmora" to listOf("com.wondershare.filmorago")),
        listOf("premiere rush", "adobe rush") to ("Premiere Rush" to listOf("com.adobe.premiererush.videoeditor")),
        listOf("powerdirector", "power director") to ("PowerDirector" to listOf("com.cyberlink.powerdirector.DRA140225_01")),
        listOf("alight motion") to ("Alight Motion" to listOf("com.alightcreative.motion")),
        listOf("youcut", "you cut") to ("YouCut" to listOf("com.camerasideas.trimmer")),

        // Photo Editors
        listOf("snapseed", "snap seed", "స్నాప్ సీడ్") to ("Snapseed" to listOf("com.niksoftware.snapseed")),
        listOf("lightroom", "light room", "లైట్ రూమ్") to ("Lightroom" to listOf("com.adobe.lrmobile")),
        listOf("picsart", "pics art", "పిక్స్ ఆర్ట్") to ("Picsart" to listOf("com.picsart.studio")),
        listOf("canva", "కాన్వా") to ("Canva" to listOf("com.canva.editor")),
        listOf("photoshop", "ps express") to ("Photoshop Express" to listOf("com.adobe.psmobile")),
        listOf("remini") to ("Remini" to listOf("com.bigwinepot.nwdn.international")),
        listOf("photoroom", "photo room") to ("PhotoRoom" to listOf("com.photoroom.app")),

        // Gallery / Photos
        listOf("google photos", "photos", "gallery", "photo gallery", "గ్యాలరీ", "ఫోటోలు", "ఫోటో గ్యాలరీ") to (
            "Photos" to listOf(
                "com.google.android.apps.photos",
                "com.sec.android.gallery3d",
                "com.miui.gallery",
                "com.oneplus.gallery",
                "com.coloros.gallery3d",
                "com.android.gallery3d",
            )
        ),

        // Core Apps
        listOf("youtube", "you tube", "యూట్యూబ్", "యూ ట్యూబ్", "यूट्यूब", "यू ट्यूब", "युट्युब") to ("YouTube" to listOf("com.google.android.youtube")),
        listOf("whatsapp", "whats app", "వాట్సాప్", "వాట్స్ యాప్", "వాట్సప్", "व्हाट्सएप", "व्हाट्सऐप", "वॉट्सऐप") to ("WhatsApp" to listOf("com.whatsapp")),
        listOf("instagram", "insta", "ఇన్‌స్టాగ్రామ్", "ఇన్స్టాగ్రామ్", "ఇన్స్టా", "ఇన్‌స్టా", "इंस्टाग्राम", "इंस्टा") to ("Instagram" to listOf("com.instagram.android")),
        listOf("telegram", "టెలిగ్రామ్", "टेलीग्राम") to ("Telegram" to listOf("org.telegram.messenger")),
        listOf("chrome", "browser", "క్రోమ్", "బ్రౌజర్", "क्रोम", "ब्राउज़र", "ब्राउजर") to ("Chrome" to listOf("com.android.chrome")),
        listOf("gmail", "email", "mail", "జీమెయిల్", "ఈమెయిల్", "మెయిల్", "जीमेल", "ईमेल") to ("Gmail" to listOf("com.google.android.gm")),
        listOf("messages", "sms", "text messages", "మెసేజెస్", "సందేశాలు", "मैसेज", "मैसेजेस", "एसएमएस") to ("Messages" to listOf("com.google.android.apps.messaging", "com.samsung.android.messaging")),
        listOf("phone", "dialer", "ఫోన్", "డయలర్", "फोन", "फ़ोन", "डायलर") to ("Phone" to listOf("com.google.android.dialer", "com.samsung.android.dialer")),
        listOf("maps", "google maps", "మ్యాప్స్", "గూగుల్ మ్యాప్స్", "मैप्स", "गूगल मैप्स") to ("Maps" to listOf("com.google.android.apps.maps")),
        listOf("settings", "సెట్టింగ్స్", "సెట్టింగ్", "सेटिंग्स", "सेटिंग") to ("Settings" to listOf("com.android.settings")),
        listOf("camera", "కెమెరా", "कैमरा", "कैमरे") to ("Camera" to listOf("com.android.camera", "com.google.android.GoogleCamera", "com.sec.android.app.camera")),
        listOf("spotify", "స్పాటిఫై", "स्पॉटिफाई", "स्पॉटीफाई") to ("Spotify" to listOf("com.spotify.music")),
        listOf("play store", "playstore", "google play", "ప్లే స్టోర్", "ప్లేస్టోర్", "గూగుల్ ప్లే", "प्ले स्टोर", "प्लेस्टोर", "गूगल प्ले") to ("Play Store" to listOf("com.android.vending")),
        listOf("files", "file manager", "ఫైల్స్", "ఫైల్ మేనేజర్", "फाइल्स", "फाइल मैनेजर") to ("Files" to listOf("com.google.android.apps.nbu.files", "com.android.documentsui")),
        listOf("calculator", "క్యాలిక్యులేటర్", "कैलकुलेटर", "कैलक्यूलेटर") to ("Calculator" to listOf("com.google.android.calculator", "com.android.calculator2")),
        listOf("clock", "alarm", "క్లాక్", "అలారం", "घड़ी", "अलार्म") to ("Clock" to listOf("com.google.android.deskclock", "com.android.deskclock")),
    )

    private val LEADING_NOISE_PREFIXES = listOf(
        "నా ఫోన్‌లో ",
        "నా ఫోన్లో ",
        "ఫోన్‌లో ",
        "ఫోన్లో ",
        "ఈ ఫోన్‌లో ",
        "దయచేసి ",
        "ఒక్కసారి ",
        "కొంచెం ",
        "मेरे फोन में ",
        "मेरे फ़ोन में ",
        "फोन में ",
        "फ़ोन में ",
        "कृपया ",
        "प्लीज़ ",
        "प्लीज ",
        "जरा ",
        "ज़रा ",
        "एक बार ",
        "थोड़ा ",
        "थोडा ",
        "in my phone ",
        "on my phone ",
        "please ",
        "kindly ",
        "can you ",
        "could you ",
        "will you ",
        "would you ",
        "go ahead and ",
        "ok ",
        "okay ",
        "hey nexpilot ",
        "nexpilot ",
        "హే నెక్స్‌పైలట్ ",
        "నెక్స్‌పైలట్ ",
        "నెక్స్ పైలట్ ",
        "हे नेक्सपायलट ",
        "नेक्सपायलट ",
        "hey ",
        "hi ",
    )

    fun parse(rawCommand: String, context: Context? = null): FastLocalCommand? {
        val original = rawCommand.trim()
        if (original.isEmpty()) return null
        val lower = stripLeadingNoise(
            original.lowercase(Locale.ROOT).replace(Regex("[.,!?।]+$"), "").trim()
        )

        val isSmallScroll = isSmallScrollModifier(original)
        val normalizedNav = normalizeForLocalMatch(original)
        val allowSimpleLocalMatch = !hasMultiStepLocalBlocker(lower)

        // 1. Instant System Navigation (Telugu, English, Hindi — flexible phrase matching)
        if (allowSimpleLocalMatch) {
            if (isHomeCommand(normalizedNav)) {
                return FastLocalCommand.GoHome
            }
            if (isBackCommand(normalizedNav)) {
                return FastLocalCommand.GoBack
            }
            if (isRecentsCommand(normalizedNav)) {
                return FastLocalCommand.OpenRecents
            }
        }

        // 2. Instant Play-Policy-Compliant Photo/Video Gallery Picker
        if (
            lower.contains("pick photo") ||
            lower.contains("pick video") ||
            lower.contains("select photo") ||
            lower.contains("select video") ||
            lower.contains("choose photo") ||
            lower.contains("choose video") ||
            lower.contains("access gallery") ||
            lower.contains("open photo picker") ||
            lower.contains("ఫోటో ఎంచుకో") ||
            lower.contains("వీడియో ఎంచుకో") ||
            lower.contains("ఫోటో సెలెక్ట్") ||
            lower.contains("వీడియో సెలెక్ట్") ||
            lower.contains("గ్యాలరీ యాక్సెస్") ||
            lower.contains("फोटो चुनो") ||
            lower.contains("फ़ोटो चुनो") ||
            lower.contains("वीडियो चुनो") ||
            lower.contains("फोटो सेलेक्ट") ||
            lower.contains("वीडियो सेलेक्ट") ||
            lower.contains("गैलरी से चुनो")
        ) {
            return FastLocalCommand.OpenGalleryPicker
        }

        // 2b. Instant Check Downloads
        if (
            lower in setOf(
                "downloads", "check downloads", "show downloads", "open downloads", "my downloads",
                "డౌన్‌లోడ్స్", "డౌన్లోడ్స్", "డౌన్‌లోడ్స్ చెక్ చేయి", "డౌన్లోడ్స్ చెక్ చేయి",
                "డౌన్‌లోడ్స్ చూపించు", "డౌన్లోడ్స్ చూపించు", "డౌన్‌లోడ్స్ ఓపెన్ చేయి", "నా డౌన్‌లోడ్స్",
                "डाउनलोड", "डाउनलोड्स", "डाउनलोड्स दिखाओ", "डाउनलोड्स खोलो", "मेरे डाउनलोड्स", "डाउनलोड चेक करो",
            ) ||
            lower.startsWith("check download") ||
            lower.startsWith("open download") ||
            lower.startsWith("show download")
        ) {
            return FastLocalCommand.CheckDownloads
        }

        // 2c. Instant Create File / Script / SRT Subtitles
        val createCmd = extractCreateFileCommand(lower)
        if (createCmd != null) {
            return createCmd
        }

        // 2d. Instant Search / Download SFX from Google
        val sfxQuery = extractSfxSearchQuery(lower)
        if (sfxQuery != null) {
            return FastLocalCommand.SearchSfx(sfxQuery)
        }

        // 2e. Instant Import latest SFX / SRT into VN, CapCut, InShot, or chooser
        val importTarget = extractImportEditorTarget(lower, context)
        if (importTarget != null) {
            return importTarget
        }

        // 3. Instant Close App
        val closeTarget = extractCloseTarget(lower)
        if (closeTarget != null) {
            if (closeTarget.isEmpty() || closeTarget in setOf(
                    "this", "app", "current", "current app", "this app",
                    "ఇది", "యాప్", "ఈ యాప్",
                    "ऐप", "यह ऐप", "ये ऐप", "इसे", "इस ऐप",
                )
            ) {
                return FastLocalCommand.CloseCurrentApp(swipeFromRecents = lower.contains("swipe") || lower.contains("kill") || lower.contains("clear"))
            }
            val resolved = resolveApp(closeTarget, context)
            return FastLocalCommand.CloseNamedApp(
                appLabel = resolved?.second ?: closeTarget.replaceFirstChar { it.uppercase() },
                packageName = resolved?.first,
            )
        }

        // 4. Instant Cursor-Driven Video/Photo Editor & Screen Navigation Gestures
        if (allowSimpleLocalMatch) {
            matchLocalGesture(normalizedNav, isSmallScroll)?.let { return it }
        }

        // 4b. Instant Maps search / navigation
        val mapsCmd = extractMapsCommand(lower)
        if (mapsCmd != null) return mapsCmd

        // 4c. Instant Photo / Video local editing engine commands
        val photoCmd = extractPhotoEditCommand(lower)
        if (photoCmd != null) return photoCmd

        val videoCmd = extractVideoEditCommand(lower)
        if (videoCmd != null) return videoCmd

        // 4d. Instant Call / SMS / Gmail intents (safe handoff with confirmation)
        val callTarget = extractCallTarget(lower)
        if (callTarget != null) return FastLocalCommand.CallContact(callTarget)

        val smsCmd = extractSmsCommand(original, lower)
        if (smsCmd != null) return smsCmd

        val emailCmd = extractGmailCommand(original, lower)
        if (emailCmd != null) return emailCmd

        // 4d-2. Secure Login Assistance (never captures or transmits passwords/OTPs)
        val loginCmd = extractLoginAssistCommand(original, lower, context)
        if (loginCmd != null) return loginCmd

        // 4d-3. VN Video Editing Workflow (handles install check + style/caption planning)
        val vnEditCmd = extractVnEditCommand(original, lower)
        if (vnEditCmd != null) return vnEditCmd

        // 4d-4. Chrome New Tab (single verified non-idempotent local execution)
        val chromeTabCmd = extractChromeNewTabCommand(original, lower)
        if (chromeTabCmd != null) return chromeTabCmd

        // 4e. Play Store Install Workflow (e.g. "Open Play Store and install BGMI", "నా ఫోన్లో YouTube లేకపోతే Install చేయి")
        val installTarget = extractInstallTarget(lower)
        if (installTarget != null) {
            return FastLocalCommand.InstallApp(
                targetAppName = installTarget,
                fullGoal = original,
            )
        }

        // 5. Instant Open App (supports English, Telugu mid-sentence 'ఓపెన్ చేసి', Hindi, Tamil, Kannada, Malayalam)
        val openTarget = extractOpenTarget(lower)
        if (openTarget != null && openTarget.isNotEmpty()) {
            val isComplex = hasComplexEditIntent(lower)
            val resolved = resolveApp(openTarget, context)
            if (resolved != null) {
                return FastLocalCommand.OpenApp(
                    packageName = resolved.first,
                    appLabel = resolved.second,
                    followUpGoal = if (isComplex) original else null,
                )
            }
        }

        return null
    }

    /**
     * Structured multilingual intent extractor used for prioritization and diagnostics.
     */
    fun parseIntent(
        rawCommand: String,
        currentPackage: String = "",
        context: Context? = null,
        conversationLang: SupportedLang? = null,
    ): IntentFrame {
        val lang = SpeechLanguageManager.detectLanguage(rawCommand, conversationLang)
        val local = parse(rawCommand, context)
        val smart = SmartCommandParser.parse(rawCommand, currentPackage)
        return when {
            local is FastLocalCommand.OpenApp && local.followUpGoal == null -> IntentFrame(
                lang, rawCommand, "OPEN_APP", local.appLabel, null, null,
                CommandPriority.P1_INSTANT_LOCAL, 0.96f, local,
            )
            local is FastLocalCommand.SwipeDirection -> IntentFrame(
                lang, rawCommand, "SCROLL_${local.direction.name}", currentPackage.ifBlank { null }, null, null,
                CommandPriority.P1_INSTANT_LOCAL, 0.96f, local,
            )
            local is FastLocalCommand.GoHome -> IntentFrame(
                lang, rawCommand, "HOME", null, null, null,
                CommandPriority.P1_INSTANT_LOCAL, 0.98f, local,
            )
            local is FastLocalCommand.GoBack -> IntentFrame(
                lang, rawCommand, "BACK", null, null, null,
                CommandPriority.P1_INSTANT_LOCAL, 0.98f, local,
            )
            local is FastLocalCommand.OpenRecents -> IntentFrame(
                lang, rawCommand, "RECENTS", null, null, null,
                CommandPriority.P1_INSTANT_LOCAL, 0.96f, local,
            )
            local is FastLocalCommand.InstallApp -> IntentFrame(
                lang, rawCommand, "INSTALL_APP", local.targetAppName, null, null,
                CommandPriority.P2_CONTEXT_AWARE, 0.92f, local,
            )
            local is FastLocalCommand.LoginAssist -> IntentFrame(
                lang, rawCommand, "LOGIN_ASSIST", local.appLabel, null, null,
                CommandPriority.P2_CONTEXT_AWARE, 0.92f, local,
            )
            local is FastLocalCommand.VnEditWorkflow -> IntentFrame(
                lang, rawCommand, "EDIT_VIDEO", "VN Video Editor", local.plan.style.label, null,
                CommandPriority.P3_AI_ASSISTED, 0.90f, local,
            )
            local is FastLocalCommand.ChromeNewTab -> IntentFrame(
                lang, rawCommand, "CHROME_NEW_TAB", "Chrome", null, null,
                CommandPriority.P2_CONTEXT_AWARE, 0.95f, local,
            )
            smart is SmartScreenCommand.SelectScreenItem -> IntentFrame(
                lang, rawCommand, "SELECT_${smart.kind.name}", currentPackage.ifBlank { null }, null, smart.position,
                CommandPriority.P2_CONTEXT_AWARE, 0.90f, local,
            )
            smart is SmartScreenCommand.SearchMedia -> IntentFrame(
                lang, rawCommand, "SEARCH_MEDIA", smart.appLabel, smart.query, null,
                CommandPriority.P2_CONTEXT_AWARE, 0.92f, local,
            )
            local is FastLocalCommand.OpenApp && local.followUpGoal != null -> IntentFrame(
                lang, rawCommand, "OPEN_APP_AND_PLAN", local.appLabel, local.followUpGoal, null,
                CommandPriority.P3_AI_ASSISTED, 0.88f, local,
            )
            local != null -> IntentFrame(
                lang, rawCommand, local::class.simpleName.orEmpty().uppercase(Locale.ROOT), null, null, null,
                CommandPriority.P1_INSTANT_LOCAL, 0.90f, local,
            )
            else -> IntentFrame(
                lang, rawCommand, "AI_PLAN", currentPackage.ifBlank { null }, rawCommand, null,
                CommandPriority.P3_AI_ASSISTED, 0.65f, null,
            )
        }
    }

    private fun stripLeadingNoise(text: String): String {
        var current = text.trim()
        var changed = true
        while (changed) {
            changed = false
            for (prefix in LEADING_NOISE_PREFIXES) {
                if (current.startsWith(prefix)) {
                    current = current.removePrefix(prefix).trim()
                    changed = true
                }
            }
        }
        return current
    }

    private val ZERO_WIDTH_REGEX = Regex("[\\u200B-\\u200D\\uFEFF]")
    private val PUNCT_EDGE_REGEX = Regex("^[.,!?।:;\"'()]+|[.,!?।:;\"'()]+$")
    private val HYPHEN_JOIN_REGEX = Regex("[\\-–—]+")
    private val MULTI_SPACE_REGEX = Regex("\\s+")

    private val LOCAL_POLITE_PREFIXES = listOf(
        "hey nexpilot ", "nexpilot ", "ok ", "okay ", "hey ", "hello ", "hi ",
        "please ", "kindly ", "can you ", "could you ", "will you ", "would you ",
        "go ahead and ", "just ", "now ",
        "హే నెక్స్‌పైలట్ ", "నెక్స్‌పైలట్ ", "నెక్స్ పైలట్ ", "దయచేసి ", "ఒక్కసారి ", "కొంచెం ", "ఇప్పుడు ", "ప్లీజ్ ",
        "हे नेक्सपायलट ", "नेक्सपायलट ", "कृपया ", "जरा ", "ज़रा ", "प्लीज़ ", "प्लीज ", "एक बार ", "थोड़ा ", "थोडा ", "अब ",
        "in my phone ", "on my phone ", "నా ఫోన్లో ", "ఫోన్లో ", "ఈ ఫోన్లో ", "मेरे फोन में ", "फोन में ",
    )

    private val LOCAL_POLITE_SUFFIXES = listOf(
        " ఓపెన్ చేయండి", " ఓపెన్ చెయ్యండి", " ఓపెన్ చేయి", " ఓపెన్ చెయ్యి", " ఓపెన్ చేయ్",
        " చూపించండి", " చూపించు", " చూపండి", " తిప్పండి", " నొక్కండి",
        " చేయండి", " చెయ్యండి", " వెళ్ళండి", " వెళదాం", " జరపండి", " లాగండి",
        " చెయ్యి", " చేయి", " చేయ్", " చెయ్", " వెళ్ళు", " జరుపు", " లాగు",
        " ఒక్కసారి", " కొంచెం", " ప్లీజ్", " ఇప్పుడు",
        " कर दीजिए", " कर देना", " कर दो", " कर दे", " कीजिए", " दीजिए",
        " दिखा दीजिए", " दिखाओ", " दिखाइए", " दिखा दो",
        " चले जाओ", " जाइए", " जाओ", " खोलिए", " खोल दो", " खोल दे", " खोलो",
        " खिसकाओ", " सरकाओ", " प्लीज़", " प्लीज", " एक बार", " थोड़ा", " थोडा",
        " करो", " दो", " लो",
        " cheyandi", " cheyyi", " cheyi", " chey", " vellu",
        " kardo", " kar do", " kijiye", " karo", " dikhao", " jao", " kholo",
        " please", " for me", " thank you", " thanks", " right now",
        " a little", " a bit", " slightly", " one time", " once", " now",
    ).sortedByDescending { it.length }

    internal fun normalizeForLocalMatch(raw: String): String {
        var text = raw
            .replace(ZERO_WIDTH_REGEX, "")
            .replace("फ़", "फ")
            .replace("ज़", "ज")
            .replace("ड़", "ड")
            .replace("ढ़", "ढ")
            .replace('’', '\'')
            .replace('‘', '\'')
            .lowercase(Locale.ROOT)
            .replace(HYPHEN_JOIN_REGEX, " ")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()
            .replace(PUNCT_EDGE_REGEX, "")
            .trim()

        var changed = true
        while (changed) {
            changed = false
            for (prefix in LOCAL_POLITE_PREFIXES) {
                if (text.startsWith(prefix)) {
                    text = text.removePrefix(prefix).trim()
                    changed = true
                }
            }
            for (suffix in LOCAL_POLITE_SUFFIXES) {
                if (text.endsWith(suffix) && text.length > suffix.length + 1) {
                    text = text.removeSuffix(suffix).trim()
                    changed = true
                }
            }
        }
        val compact = text
            .replace(Regex("\\b(?:a\\s+little\\s+bit|a\\s+little|a\\s+bit|little\\s+bit|slightly)\\b"), " ")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()
        return compact
    }

    private fun isSmallScrollModifier(raw: String): Boolean {
        val lower = raw.replace(ZERO_WIDTH_REGEX, "").lowercase(Locale.ROOT)
        return Regex("\\b(?:a\\s+little\\s+bit|a\\s+little|a\\s+bit|little\\s+bit|slightly|tiny\\s+bit)\\b")
            .containsMatchIn(lower) ||
            lower.contains("కొంచెం") ||
            lower.contains("కాస్త") ||
            lower.contains("చిన్నగా") ||
            lower.contains("थोड़ा") ||
            lower.contains("थोडा") ||
            lower.contains("जरा") ||
            lower.contains("ज़रा") ||
            lower.contains("konchem") ||
            lower.contains("thoda")
    }

    private val LOCAL_MULTI_STEP_BLOCKER_REGEX = Regex(
        "\\b(and|then|after|search|find|play|message|msg|send|call|reply|watch|" +
            "install|download|navigate|directions|route|sms|email|compose|dial|until)\\b",
        RegexOption.IGNORE_CASE,
    )

    private val LOCAL_MULTI_STEP_INDIC_MARKERS = listOf(
        "తర్వాత", "మరియు", "ఓపెన్ చేసి", "తెరిచి", "వెతుకు", "సెర్చ్", "ప్లే",
        "మెసేజ్", "పంపు", "పంపించు", "కాల్", "ఇన్స్టాల్", "ఇన్‌స్టాల్",
        "और", "फिर", "खोलकर", "सर्च", "भेजो", "इंस्टॉल", "प्ले", "चलाओ", "बजाओ",
    )

    private fun hasMultiStepLocalBlocker(lower: String): Boolean {
        val cleaned = lower.replace(ZERO_WIDTH_REGEX, "")
        return LOCAL_MULTI_STEP_BLOCKER_REGEX.containsMatchIn(cleaned) ||
            LOCAL_MULTI_STEP_INDIC_MARKERS.any { cleaned.contains(it) }
    }

    private fun isHomeCommand(norm: String): Boolean {
        val patterns = listOf(
            Regex("^(?:go\\s+(?:to\\s+)?(?:the\\s+)?|open\\s+(?:the\\s+)?|take\\s+me\\s+(?:to\\s+)?|back\\s+to\\s+|return\\s+(?:to\\s+)?(?:the\\s+)?|show\\s+(?:me\\s+)?(?:the\\s+)?)?(?:home|main|start)(?:\\s+screen|\\s+page)?$"),
            Regex("^(?:home\\s*(?:screen|ki|pe|par)?(?:\\s*(?:vellu|open|jao))?|ghar(?:\\s*jao)?)$"),
            Regex("^హోమ్(?:\\s*స్క్రీన్|\\s*పేజీ)?(?:\\s*(?:కి|కు|ని|ను))?$"),
            Regex("^(?:होम|मेन|मुख्य)(?:\\s*(?:स्क्रीन|पेज))?(?:\\s*(?:पर|पे|को))?$"),
        )
        return patterns.any { it.matches(norm) }
    }

    private fun isBackCommand(norm: String): Boolean {
        val patterns = listOf(
            Regex("^(?:go\\s+|navigate\\s+|take\\s+me\\s+|move\\s+|step\\s+|one\\s+step\\s+)?(?:back|backward|previous(?:\\s+screen|\\s+page)?)$"),
            Regex("^(?:venakki|venakaki|venukaku|piche|peeche|wapas|vapas)(?:\\s+vellu|\\s+jao)?$"),
            Regex("^(?:వెనక్కి|వెనకకి|వెనుకకు|బ్యాక్|ముందు\\s*స్క్రీన్)(?:\\s*(?:కి|కు))?$"),
            Regex("^(?:वापस|पीछे|बैक|पिछली\\s*स्क्रीन)(?:\\s*(?:पर|पे|जाओ))?$"),
        )
        return patterns.any { it.matches(norm) }
    }

    private fun isRecentsCommand(norm: String): Boolean {
        val patterns = listOf(
            Regex("^(?:open\\s+|show\\s+|view\\s+|go\\s+to\\s+)?(?:recents?|recent\\s+apps?|recent\\s+windows?|background\\s+apps?|app\\s+switcher|multitask(?:ing)?)$"),
            Regex("^(?:రీసెంట్స్|రీసెంట్\\s*యాప్స్|రీసెంట్\\s*యాప్|రీసెంట్\\s*యాప్లు|ఇటీవలి\\s*యాప్స్|ఇటీవలి\\s*యాప్లు|బ్యాక్గ్రౌండ్\\s*యాప్స్|బ్యాక్\\s*గ్రౌండ్\\s*యాప్స్)$"),
            Regex("^(?:रीसेंट\\s*(?:ऐप्स?|एप्स?|ऐप)|रीसेंट्स|हाल\\s*के\\s*ऐप्स?|बैकग्राउंड\\s*ऐप्स?|ऐप\\s*स्विचर)$"),
        )
        return patterns.any { it.matches(norm) }
    }

    private fun matchLocalGesture(norm: String, isSmallScroll: Boolean = false): FastLocalCommand? {
        return when {
            // Zoom
            Regex("^(?:zoom\\s*in|pinch\\s*out|enlarge|make\\s+(?:it\\s+)?bigger|జూమ్\\s*ఇన్|పెద్దగా|పెద్దది|जूम\\s*इन|बडा|बड़ा)$").matches(norm) ->
                FastLocalCommand.PinchZoom(zoomIn = true)

            Regex("^(?:zoom\\s*out|pinch\\s*in|shrink|make\\s+(?:it\\s+)?smaller|జూమ్\\s*అవుట్|చిన్నగా|చిన్నది|जूम\\s*आउट|छोटा)$").matches(norm) ->
                FastLocalCommand.PinchZoom(zoomIn = false)

            // Timeline trim drags
            Regex("^(?:trim|slide|move\\s+clip)\\s+right$").matches(norm) ->
                FastLocalCommand.DragTrim(dragRight = true)

            Regex("^(?:trim|slide|move\\s+clip)\\s+left$").matches(norm) ->
                FastLocalCommand.DragTrim(dragRight = false)

            // Scroll down / Swipe up / Next video (natural English, Telugu, Hindi + romanized)
            Regex("^(?:(?:scroll|move|go|page)\\s+(?:further\\s+)?(?:the\\s+)?(?:screen\\s+|page\\s+)?down|scroll\\s+down\\s+(?:the\\s+)?(?:screen|page)|swipe\\s+(?:the\\s+)?(?:screen\\s+)?up(?:ward)?|flick\\s+up|drag\\s+up|next\\s+video|down\\s+scroll|page\\s+down)$").matches(norm) ||
                Regex("^(?:kindaki|kindiki|kindaku|neeche|niche)(?:\\s+(?:scroll|swipe|jarupu|karo|jao))?$").matches(norm) ||
                Regex("^(?:scroll\\s+(?:kindaki|kindiki|neeche|niche)|swipe\\s+(?:upar|oopar))$").matches(norm) ||
                Regex("^(?:(?:స్క్రీన్|పేజీ)\\s+)?(?:కిందకి|కిందికి|కిందకు|క్రిందకి|క్రిందికి|క్రిందకు|నీచే)(?:\\s+(?:స్క్రోల్|జరుపు|లాగు|డౌన్))?$").matches(norm) ||
                Regex("^(?:స్క్రోల్\\s*(?:డౌన్|కిందకి|కిందికి|కిందకు)|పైకి\\s*స్వైప్|నెక్స్ట్\\s*వీడియో)$").matches(norm) ||
                Regex("^(?:(?:स्क्रीन|पेज)\\s+)?(?:नीचे\\s*(?:स्क्रॉल|जाओ|खिसकाओ|सरकाओ|लाओ|करो|डाउन)?|ऊपर\\s*स्वाइप|स्क्रॉल\\s*डाउन|डाउन\\s*स्क्रॉल|अगला\\s*वीडियो)$").matches(norm) ->
                FastLocalCommand.SwipeDirection(FastLocalCommand.SwipeDirection.Direction.UP, isSmall = isSmallScroll)

            // Scroll up / Swipe down (natural English, Telugu, Hindi + romanized)
            Regex("^(?:(?:scroll|move|go|page)\\s+(?:further\\s+|back\\s+)?(?:the\\s+)?(?:screen\\s+|page\\s+)?up|scroll\\s+up\\s+(?:the\\s+)?(?:screen|page)|swipe\\s+(?:the\\s+)?(?:screen\\s+)?down(?:ward)?|flick\\s+down|drag\\s+down|previous\\s+video|up\\s+scroll|page\\s+up)$").matches(norm) ||
                Regex("^(?:paiki|paiku|upar|oopar)(?:\\s+(?:scroll|swipe|jarupu|karo|jao))?$").matches(norm) ||
                Regex("^(?:scroll\\s+(?:paiki|paiku|upar|oopar)|swipe\\s+(?:neeche|niche))$").matches(norm) ||
                Regex("^(?:(?:స్క్రీన్|పేజీ)\\s+)?(?:పైకి|పైకు|మీదకి|మీదకు)(?:\\s+(?:స్క్రోల్|జరుపు|లాగు|అప్))?$").matches(norm) ||
                Regex("^(?:స్క్రోల్\\s*(?:అప్|పైకి|పైకు)|కిందకి\\s*స్వైప్|కిందికి\\s*స్వైప్|మునుపటి\\s*వీడియో)$").matches(norm) ||
                Regex("^(?:(?:स्क्रीन|पेज)\\s+)?(?:ऊपर\\s*(?:स्क्रॉल|जाओ|खिसकाओ|सरकाओ|लाओ|करो|अप)?|नीचे\\s*स्वाइप|स्क्रॉल\\s*अप|अप\\s*स्क्रॉल|पिछला\\s*वीडियो)$").matches(norm) ->
                FastLocalCommand.SwipeDirection(FastLocalCommand.SwipeDirection.Direction.DOWN, isSmall = isSmallScroll)

            // Swipe left / Scroll right / Timeline right
            Regex("^(?:(?:swipe|slide|flick|move|go)\\s+(?:to\\s+)?(?:the\\s+)?left(?:\\s+side)?|left\\s+swipe|scroll\\s+(?:to\\s+)?(?:the\\s+)?right|timeline\\s+right)$").matches(norm) ||
                Regex("^(?:edama\\s*(?:vaipu)?\\s*(?:swipe|jarupu)|baaye\\s*swipe|baye\\s*swipe|left\\s*jarupu)$").matches(norm) ||
                Regex("^(?:ఎడమ\\s*(?:వైపు|వైపుకు|కు|కి)?(?:\\s*(?:స్వైప్|జరుపు|లాగు|స్క్రోల్))?|స్వైప్\\s*లెఫ్ట్|లెఫ్ట్\\s*(?:కి\\s*)?(?:స్వైప్|జరుపు))$").matches(norm) ||
                Regex("^(?:(?:बाईं|बाएं|बाएँ)\\s*(?:ओर|तरफ)?\\s*(?:स्वाइप|स्क्रॉल|खिसकाओ|सरकाओ|करो)|लेफ्ट\\s*स्वाइप|स्वाइप\\s*लेफ्ट)$").matches(norm) ->
                FastLocalCommand.SwipeDirection(FastLocalCommand.SwipeDirection.Direction.LEFT)

            // Swipe right / Scroll left / Timeline left
            Regex("^(?:(?:swipe|slide|flick|move|go)\\s+(?:to\\s+)?(?:the\\s+)?right(?:\\s+side)?|right\\s+swipe|scroll\\s+(?:to\\s+)?(?:the\\s+)?left|timeline\\s+left)$").matches(norm) ||
                Regex("^(?:kudi\\s*(?:vaipu)?\\s*(?:swipe|jarupu)|daaye\\s*swipe|daye\\s*swipe|right\\s*jarupu)$").matches(norm) ||
                Regex("^(?:కుడి\\s*(?:వైపు|వైపుకు|కు|కి)?(?:\\s*(?:స్వైప్|జరుపు|లాగు|స్క్రోల్))?|స్వైప్\\s*రైట్|రైట్\\s*(?:కి\\s*)?(?:స్వైప్|జరుపు))$").matches(norm) ||
                Regex("^(?:(?:दाईं|दाएं|दाएँ)\\s*(?:ओर|तरफ)?\\s*(?:स्वाइप|स्क्रॉल|खिसकाओ|सरकाओ|करो)|राइट\\s*स्वाइप|स्वाइप\\s*राइट)$").matches(norm) ->
                FastLocalCommand.SwipeDirection(FastLocalCommand.SwipeDirection.Direction.RIGHT)

            // Double tap
            Regex("^(?:double\\s*(?:tap|click)(?:\\s+here|\\s+(?:the\\s+)?center|\\s+(?:the\\s+)?screen)?|(?:tap|click)\\s+twice|like|డబుల్\\s*(?:ట్యాప్|టాప్)|రెండు\\s*సార్లు\\s*(?:నొక్కు|ట్యాప్)|లైక్|डबल\\s*(?:टैप|क्लिक)|दो\\s*बार\\s*(?:टैप|क्लिक)|लाइक)$").matches(norm) ->
                FastLocalCommand.DoubleTapCenter("Double tap")

            else -> null
        }
    }

    private val MULTI_STEP_ENGLISH_REGEX = Regex(
        "\\b(and|then|search|find|play|message|msg|send|call|reply|watch|open\\s+and|" +
            "install|download|navigate|directions|route|sms|email|compose|dial|" +
            "filter|caption|captions|subtitle|subtitles|export|text|sticker|stickers|" +
            "music|audio|effect|effects|transition|transitions|speed|crop|cut|split|" +
            "remove background|retouch|blur|color grade|brightness|contrast|saturation)\\b",
        RegexOption.IGNORE_CASE,
    )

    private val COMPLEX_MULTILINGUAL_KEYWORDS = listOf(
        // Telugu
        "ఓపెన్ చేసి", "తెరిచి", "కట్", "ఫిల్టర్", "ఎక్స్‌పోర్ట్", "ఎడిట్", "సబ్‌టైటిల్",
        "మ్యూజిక్", "టెక్స్ట్", "సెర్చ్", "మెసేజ్", "పంపు", "పంపించు", "ఇన్‌స్టాల్", "వెతుకు", "కాల్",
        // Hindi
        "खोलकर", "चलाओ", "भेजो", "सर्च", "इंस्टॉल", "कॉल",
        // Tamil
        "திறந்து", "தேடு", "அனுப்பு", "நிறுவு",
        // Kannada
        "ತೆರೆದು", "ಹುಡುಕು", "ಕಳುಹಿಸು",
        // Malayalam
        "തുറന്ന്", "തിരയുക", "അയയ്ക്കുക",
    )

    private fun hasComplexEditIntent(lower: String): Boolean =
        MULTI_STEP_ENGLISH_REGEX.containsMatchIn(lower) ||
            COMPLEX_MULTILINGUAL_KEYWORDS.any { kw -> lower.contains(kw) }

    private fun extractMapsCommand(lower: String): FastLocalCommand.MapsSearch? {
        val navMatch = Regex("(?:navigate|directions|route)\\s+(?:to|for)\\s+(.+)").find(lower)
        if (navMatch != null) {
            val dest = navMatch.groupValues[1].replace("in google maps", "").replace("on maps", "").trim()
            if (dest.isNotEmpty()) return FastLocalCommand.MapsSearch(dest, startNavigation = true)
        }
        val mapsOpenMatch = Regex("(?:open\\s+maps\\s+(?:and|to)?\\s*(?:find|search)\\s+|find\\s+)(.+?)(?:\\s+(?:in|on)\\s+(?:google\\s+)?maps)?$").find(lower)
        if (mapsOpenMatch != null && (lower.contains("maps") || lower.contains("near me"))) {
            val q = mapsOpenMatch.groupValues[1].trim()
            if (q.isNotEmpty()) return FastLocalCommand.MapsSearch(q, startNavigation = false)
        }
        val openPlaceInMaps = Regex("open\\s+(.+?)\\s+in\\s+(?:google\\s+)?maps$").find(lower)
        if (openPlaceInMaps != null) {
            val q = openPlaceInMaps.groupValues[1].trim()
            if (q.isNotEmpty()) return FastLocalCommand.MapsSearch(q, startNavigation = false)
        }
        return null
    }

    private fun extractPhotoEditCommand(lower: String): FastLocalCommand.PhotoAdjust? {
        val isPhoto = lower.contains("photo") || lower.contains("image") || lower.contains("ఫోటో") || lower.contains("फ़ोटो")
        if (!isPhoto) return null
        val isBrightness = lower.contains("brightness") || lower.contains("bright") || lower.contains("బ్రైట్‌నెస్") || lower.contains("బ్రైట్నెస్") || lower.contains("ब्राइटनेस")
        val isCropSquare = lower.contains("crop square") || lower.contains("square")
        val isBw = lower.contains("black and white") || lower.contains("grayscale") || lower.contains("greyscale")
        val isSepia = lower.contains("sepia") || lower.contains("vintage")
        val isRotate = lower.contains("rotate") || lower.contains("రోటేట్") || lower.contains("रोटेट")
        if (!isBrightness && !isCropSquare && !isBw && !isSepia && !isRotate) return null

        val brightness = when {
            isBrightness && (lower.contains("decrease") || lower.contains("lower") || lower.contains("తగ్గించు") || lower.contains("कम") || lower.contains("घटा")) -> -28f
            isBrightness -> 28f
            else -> 0f
        }
        val filter = when {
            isBw -> PhotoFilter.GRAYSCALE
            isSepia -> PhotoFilter.SEPIA
            else -> PhotoFilter.NONE
        }
        val rotateDeg = when {
            isRotate && lower.contains("180") -> 180f
            isRotate && lower.contains("left") -> -90f
            isRotate -> 90f
            else -> 0f
        }
        return FastLocalCommand.PhotoAdjust(
            PhotoEditOptions(
                brightness = brightness,
                filter = filter,
                cropSquare = isCropSquare,
                rotateDegrees = rotateDeg,
            )
        )
    }

    private fun extractVideoEditCommand(lower: String): FastLocalCommand.VideoTrimEdit? {
        val isVideo = lower.contains("video") || lower.contains("వీడియో") || lower.contains("वीडियो")
        if (!isVideo) return null
        val hasTrim = lower.contains("trim") || lower.contains("remove") || lower.contains("cut") || lower.contains("మొదటి") || lower.contains("ट्रिम") || lower.contains("काट") || lower.contains("हटा")
        val hasMute = lower.contains("mute") || lower.contains("remove audio") ||
            lower.contains("మ్యూట్") || lower.contains("ఆడియో తీసివేయి") ||
            lower.contains("म्यूट") || lower.contains("आवाज हटा")
        if (!hasTrim && !hasMute) return null

        val seconds = when {
            lower.contains("పది") || lower.contains("ten") || lower.contains("दस") -> 10
            lower.contains("ఐదు") || lower.contains("five") || lower.contains("पांच") || lower.contains("पाँच") -> 5
            else -> Regex("(\\d{1,3})\\s*(?:sec|secs|second|seconds|సెకన్|సెకన్లు|सेकंड|सेकण्ड)").find(lower)?.groupValues?.getOrNull(1)?.toIntOrNull()
        } ?: if (hasTrim) 5 else 0

        val height = if (lower.contains("full hd") || lower.contains("1080")) 1080 else null
        return FastLocalCommand.VideoTrimEdit(
            trimStartMs = seconds * 1000L,
            removeAudio = hasMute,
            targetHeightPx = height,
        )
    }

    private fun extractCallTarget(lower: String): String? {
        val en = Regex("^call\\s+(.+)$").find(lower)?.groupValues?.getOrNull(1)?.trim()
        if (!en.isNullOrBlank() && !en.contains("whatsapp")) return en
        val te = Regex("^(.+?)\\s*(?:కి|కు|ని)?\\s*(?:కాల్|ఫోన్)\\s*(?:చేయండి|చెయ్యండి|చేయి|చెయ్యి|చేయ్)$").find(lower)?.groupValues?.getOrNull(1)?.trim()
        if (!te.isNullOrBlank() && !te.contains("whatsapp") && !te.contains("వాట్సాప్")) return te
        val hi = Regex("^(.+?)\\s*को\\s*(?:कॉल|फोन|फ़ोन)\\s*(?:करो|लगाओ|कीजिए|कर\\s*दो)$").find(lower)?.groupValues?.getOrNull(1)?.trim()
        if (!hi.isNullOrBlank() && !hi.contains("whatsapp") && !hi.contains("व्हाट्स")) return hi
        return null
    }

    private fun extractSmsCommand(original: String, lower: String): FastLocalCommand.SmsCompose? {
        val match = Regex("^(?:send\\s+sms|sms|text)\\s+(?:to\\s+)?(.+?)(?:\\s+(?:saying|that|:)\\s+(.+))?$", RegexOption.IGNORE_CASE)
            .find(original.trim()) ?: return null
        val recipient = match.groupValues[1].trim()
        val msg = match.groupValues.getOrNull(2)?.trim().orEmpty()
        if (recipient.isEmpty() || lower.contains("whatsapp")) return null
        return FastLocalCommand.SmsCompose(recipient = recipient, messageText = msg)
    }

    private fun extractGmailCommand(original: String, lower: String): FastLocalCommand.GmailCompose? {
        if (!lower.contains("gmail") && !lower.contains("email")) return null
        val match = Regex("^(?:send\\s+)?(?:gmail|email)\\s+(?:to\\s+)?(.+?)(?:\\s+(?:saying|that|:)\\s+(.+))?$", RegexOption.IGNORE_CASE)
            .find(original.trim())
        if (match != null) {
            val recipient = match.groupValues[1].trim()
            val msg = match.groupValues.getOrNull(2)?.trim().orEmpty()
            if (recipient.isNotEmpty()) return FastLocalCommand.GmailCompose(recipient = recipient, messageText = msg)
        }
        val teMatch = Regex("(?:gmail|జీమెయిల్)(?:లో| లో)?\\s*(.+?)(?:కి| కి)\\s*(?:email|ఈమెయిల్)", RegexOption.IGNORE_CASE)
            .find(original.trim())
        if (teMatch != null) {
            val recipient = teMatch.groupValues[1].trim()
            if (recipient.isNotEmpty()) return FastLocalCommand.GmailCompose(recipient = recipient, messageText = "")
        }
        return null
    }

    private fun extractLoginAssistCommand(
        original: String,
        lower: String,
        context: Context?,
    ): FastLocalCommand.LoginAssist? {
        val hasLogin = lower.contains("login") || lower.contains("log in") ||
            lower.contains("sign in") || lower.contains("signin") ||
            lower.contains("లాగిన్") || lower.contains("సైన్ ఇన్") ||
            lower.contains("लॉगिन") || lower.contains("लॉग इन") || lower.contains("साइन इन")
        if (!hasLogin) return null

        val cleanedTarget = listOf(
            Regex("(?:login|log\\s+in|sign\\s+in)\\s+(?:to|into|in)\\s+(.+)"),
            Regex("(.+?)\\s*(?:లో| లో)\\s*(?:లాగిన్|సైన్\\s*ఇన్)"),
            Regex("(.+?)\\s*(?:में|पर)\\s*(?:लॉगिन|लॉग\\s*इन|साइन\\s*इन)"),
        ).firstNotNullOfOrNull { it.find(lower)?.groupValues?.getOrNull(1)?.trim() }

        val appCandidate = cleanedTarget
            ?.replace(Regex("\\b(this app|app|my account|account|ఈ యాప్|యాప్|ऐप|इस ऐप)\\b"), "")
            ?.trim()
            ?.takeIf { it.isNotBlank() }

        val resolved = appCandidate?.let { resolveApp(it, context) }
        return FastLocalCommand.LoginAssist(
            appLabel = resolved?.second ?: appCandidate?.replaceFirstChar { it.uppercase() },
            packageName = resolved?.first,
            fullGoal = original,
        )
    }

    private fun extractVnEditCommand(
        original: String,
        lower: String,
    ): FastLocalCommand.VnEditWorkflow? {
        val mentionsVn = Regex("\\bvn\\b").containsMatchIn(lower) ||
            lower.contains("వీఎన్") || lower.contains("విఎన్") || lower.contains("वीएन")
        val mentionsStyleEdit = lower.contains("birthday video") ||
            lower.contains("cinematic") || lower.contains("సినిమాటిక్") || lower.contains("सिनेमैटिक") ||
            (lower.contains("telugu caption") || lower.contains("తెలుగు క్యాప్షన్")) ||
            ((lower.contains("ఫోటో") || lower.contains("photo") || lower.contains("వీడియో") || lower.contains("video")) &&
                (lower.contains("birthday") || lower.contains("పుట్టినరోజు") || lower.contains("బర్త్‌డే") || lower.contains("edit") || lower.contains("ఎడిట్") || lower.contains("एडिट")))
        if (!mentionsVn && !mentionsStyleEdit) return null
        // Simple "open VN" without edit intent should still use fast OpenApp.
        val hasEditIntent = lower.contains("edit") || lower.contains("ఎడిట్") || lower.contains("एडिट") ||
            lower.contains("birthday") || lower.contains("పుట్టినరోజు") || lower.contains("cinematic") ||
            lower.contains("సినిమాటిక్") || lower.contains("caption") || lower.contains("క్యాప్షన్") ||
            lower.contains("subtitle") || lower.contains("reel") || lower.contains("vlog") ||
            lower.contains("మార్చు") || lower.contains("बनाओ")
        if (!hasEditIntent) return null

        val checkInstall = lower.contains("install") || lower.contains("ఇన్‌స్టాల్") || lower.contains("ఇన్స్టాల్") ||
            lower.contains("इंस्टॉल") || mentionsVn
        val plan = VnEditPlanner.buildPlan(original)
        return FastLocalCommand.VnEditWorkflow(
            plan = plan,
            fullGoal = original,
            checkInstallFirst = checkInstall,
        )
    }

    private fun extractChromeNewTabCommand(
        original: String,
        lower: String,
    ): FastLocalCommand.ChromeNewTab? {
        val mentionsNewTab = lower.contains("new tab") ||
            lower.contains("new_tab") ||
            lower.contains("కొత్త ట్యాబ్") ||
            lower.contains("కొత్త టాబ్") ||
            lower.contains("नया टैब") ||
            lower.contains("न्यू टैब")
        if (!mentionsNewTab) return null
        val mentionsOtherBrowser = lower.contains("firefox") || lower.contains("edge") ||
            lower.contains("brave") || lower.contains("opera") || lower.contains("safari")
        if (mentionsOtherBrowser) return null
        val mentionsChrome = lower.contains("chrome") || lower.contains("క్రోమ్") || lower.contains("क्रोम")
        return FastLocalCommand.ChromeNewTab(
            openChromeFirst = mentionsChrome,
            fullGoal = original,
        )
    }

    private fun extractInstallTarget(lower: String): String? {
        val hasInstall = lower.contains("install") || lower.contains("ఇన్‌స్టాల్") || lower.contains("ఇన్స్టాల్") || lower.contains("इंस्टॉल")
        if (!hasInstall) return null

        val patterns = listOf(
            Regex("(?:if|when)\\s+(.+?)\\s+(?:is\\s+)?not\\s+installed.*?install"),
            Regex("(.+?)\\s+(?:లేకపోతే|లేకుంటే|ఇన్‌స్టాల్\\s*లేకపోతే).*?(?:install|ఇన్‌స్టాల్|ఇన్స్టాల్)"),
            Regex("(?:open|launch)\\s+play\\s*store\\s+(?:and|&|then)?\\s*install\\s+(.+)"),
            Regex("(?:play\\s*store|ప్లే\\s*స్టోర్)\\s*(?:లో| లో)?\\s*(.+?)\\s+(?:ని\\s*)?(?:install|ఇన్‌స్టాల్|ఇన్స్టాల్)(?:\\s+(?:చేయండి|చెయ్యండి|చేయి|చెయ్యి|చేయ్))?"),
            Regex("(?:play\\s*store|ప్లే\\s*స్టోర్)\\s*(?:ఓపెన్\\s*చేసి|తెరిచి|open)\\s+(.+?)\\s+(?:ని\\s*)?(?:install|ఇన్‌స్టాల్|ఇన్స్టాల్)(?:\\s+(?:చేయండి|చెయ్యండి|చేయి|చెయ్యి|చేయ్))?"),
            Regex("(?:प्ले\\s*स्टोर|play\\s*store)\\s*(?:खोलकर|से|में|पर)\\s+(.+?)\\s*(?:इंस्टॉल|install)(?:\\s*(?:करो|कर\\s*दो|कीजिए))?"),
            Regex("^install\\s+(.+?)(?:\\s+from\\s+play\\s*store)?$"),
            Regex("^(.+?)\\s+(?:install|ఇన్‌స్టాల్|ఇన్స్టాల్|इंस्टॉल)(?:\\s+(?:చేయండి|చెయ్యండి|చేయి|చెయ్యి|చేయ్|करो|कर\\s*दो|कीजिए))?$"),
        )
        for (regex in patterns) {
            val match = regex.find(lower)
            val candidate = match?.groupValues?.getOrNull(1)
                ?.replace(Regex("\\b(app|game|from play store|on play store|in play store|in my phone|on my phone)\\b"), "")
                ?.replace("నా ఫోన్లో", "")
                ?.replace("నా ఫోన్‌లో", "")
                ?.replace("मेरे फोन में", "")
                ?.replace("యాప్", "")
                ?.trim()
            if (!candidate.isNullOrBlank()) {
                return candidate
            }
        }
        return null
    }

    private fun extractCreateFileCommand(lower: String): FastLocalCommand.CreateFile? {
        val isSrt = lower.contains("subtitle") || lower.contains("caption") || lower.contains("srt") || lower.contains("సబ్‌టైటిల్")
        val prefixes = listOf(
            "create subtitles for ", "create subtitle for ", "create subtitles ", "create captions for ", "create captions ",
            "create srt ", "create file ", "create script for ", "create script ", "create note ", "make file ", "new file ",
        )
        for (prefix in prefixes) {
            if (lower.startsWith(prefix)) {
                val title = lower.removePrefix(prefix).trim().ifEmpty { if (isSrt) "video_captions" else "nexpilot_note" }
                return FastLocalCommand.CreateFile(title = title, isSrt = isSrt)
            }
        }
        if (lower.contains("ఫైల్ క్రియేట్") || lower.contains("సబ్‌టైటిల్స్ క్రియేట్")) {
            val cleaned = lower
                .replace("ఫైల్ క్రియేట్ చేయి", "")
                .replace("సబ్‌టైటిల్స్ క్రియేట్ చేయి", "")
                .trim()
                .ifEmpty { if (isSrt) "video_captions" else "nexpilot_note" }
            return FastLocalCommand.CreateFile(title = cleaned, isSrt = isSrt)
        }
        return null
    }

    private fun extractSfxSearchQuery(lower: String): String? {
        val sfxIntent = lower.contains("sound effect") ||
            lower.contains("sfx") ||
            lower.contains("background music") ||
            lower.contains("bgm") ||
            lower.contains("సౌండ్ ఎఫెక్ట్")
        val searchIntent = lower.contains("search") ||
            lower.contains("find") ||
            lower.contains("download") ||
            lower.contains("google") ||
            lower.contains("get ") ||
            lower.contains("వెతుకు") ||
            lower.contains("డౌన్‌లోడ్") ||
            lower.contains("డౌన్లోడ్")
        if (!sfxIntent || !searchIntent) return null

        val cleaned = lower
            .replace("search google for", "")
            .replace("search for", "")
            .replace("search", "")
            .replace("download", "")
            .replace("find", "")
            .replace("get", "")
            .replace("sound effect", "")
            .replace("sfx", "")
            .replace("background music", "background music")
            .replace("సౌండ్ ఎఫెక్ట్", "")
            .replace("వెతుకు", "")
            .replace("డౌన్‌లోడ్ చేయి", "")
            .replace("డౌన్లోడ్ చేయి", "")
            .replace("from google", "")
            .replace("on google", "")
            .trim()
        return cleaned.ifEmpty { "cinematic whoosh" }
    }

    private fun extractImportEditorTarget(lower: String, context: Context?): FastLocalCommand.ImportLatestToEditor? {
        val hasImport = lower.startsWith("import ") ||
            lower.contains("import to ") ||
            lower.contains("import into ") ||
            lower.contains("send to ") ||
            lower.contains("ఇంపోర్ట్")
        if (!hasImport) return null

        val candidate = when {
            lower.contains("into ") -> lower.substringAfter("into ").trim()
            lower.contains("to ") -> lower.substringAfter("to ").trim()
            else -> lower.replace("ఇంపోర్ట్ చేయి", "").replace("ఇంపోర్ట్", "").replace("import", "").trim()
        }.removeSuffix(" app").trim()

        if (candidate.isEmpty() || candidate in setOf("editor", "video editor", "sfx", "audio", "file")) {
            return FastLocalCommand.ImportLatestToEditor(packageName = null, appLabel = "editor")
        }
        val resolved = resolveApp(candidate, context)
        return FastLocalCommand.ImportLatestToEditor(
            packageName = resolved?.first,
            appLabel = resolved?.second ?: candidate.replaceFirstChar { it.uppercase() },
        )
    }

    private fun extractCloseTarget(lower: String): String? {
        val prefixes = listOf("close ", "exit ", "quit ", "kill ", "shut down ")
        for (prefix in prefixes) {
            if (lower.startsWith(prefix)) {
                return lower.removePrefix(prefix).removeSuffix(" app").trim()
            }
        }
        val indicSuffixes = listOf(
            "క్లోజ్ చేయండి", "క్లోజ్ చెయ్యండి", "క్లోజ్ చేయి", "క్లోజ్ చెయ్యి", "క్లోజ్ చేయ్",
            "మూసివేయండి", "మూసివేయి", "ఆపేయి", "బంద్ చేయండి", "బంద్ చేయి", "బంద్ చెయ్యి",
            "बंद कर दीजिए", "बंद कीजिए", "बंद कर दो", "बंद करो", "एग्जिट करो",
            "close cheyi", "close chey", "band karo",
        )
        for (suffix in indicSuffixes) {
            if (lower.endsWith(suffix)) {
                return lower.removeSuffix(suffix).trim()
            }
        }
        return if (lower == "close" || lower == "exit" || lower == "quit" || lower == "बंद करो" || lower == "క్లోజ్ చేయి") "" else null
    }

    private fun extractOpenTarget(lower: String): String? {
        // 1. Mid-sentence Indic conjunctive forms (e.g. "వాట్సాప్ ఓపెన్ చేసి Rahul కి మెసేజ్ పంపించు")
        val conjunctiveMarkers = listOf("ఓపెన్ చేసి", "ఓపెన్ చెయ్యి", "తెరిచి", "खोलकर", "திறந்து", "ತೆರೆದು", "തുറന്ന്")
        for (marker in conjunctiveMarkers) {
            val idx = lower.indexOf(marker)
            if (idx > 0) {
                val target = stripLeadingNoise(lower.substring(0, idx)).removeSuffix(" app").removeSuffix(" ऐप").trim()
                if (target.isNotEmpty()) return target
            }
        }

        // 2. English prefixes ("Open WhatsApp and...", "Open YouTube, find...")
        val prefixes = listOf("open ", "launch ", "start ", "run ")
        for (prefix in prefixes) {
            if (lower.startsWith(prefix)) {
                val remainder = lower.removePrefix(prefix)
                    .substringBefore(" and ")
                    .substringBefore(" then ")
                    .substringBefore(", ")
                    .substringBefore(" to ")
                    .removeSuffix(" app")
                    .trim()
                return remainder.ifEmpty { null }
            }
        }

        // 3. Suffix forms ("నా ఫోన్‌లో Settings ఓపెన్ చేయి", "यूट्यूब खोलो", "YouTube open cheyi")
        val suffixes = listOf(
            "ఓపెన్ చేయండి", "ఓపెన్ చెయ్యండి", "ఓపెన్ చేయి", "ఓపెన్ చెయ్యి", "ఓపెన్ చేయ్",
            "తెరవండి", "తెరువు", "స్టార్ట్ చేయండి", "స్టార్ట్ చేయి",
            "open cheyandi", "open cheyyi", "open cheyi", "open chey",
            "खोलिए", "खोल दो", "खोल दे", "खोलो", "खोलें",
            "ओपन कीजिए", "ओपन कर दो", "ओपन करो", "शुरू करो",
            "kholo", "khol do", "open karo",
            "திற", "திறக்கவும்",
            "ತೆರೆ", "ತೆರೆಯಿರಿ",
            "തുറക്കുക", "തുറക്കൂ",
        )
        for (suffix in suffixes) {
            if (lower.endsWith(suffix)) {
                val target = stripLeadingNoise(lower.removeSuffix(suffix))
                    .removeSuffix(" app")
                    .removeSuffix(" ऐप")
                    .trim()
                return target.ifEmpty { null }
            }
        }

        // 4. Direct short app names (e.g., "CapCut" or "Snapseed")
        if (lower.split(" ").size <= 2) {
            val aliasHit = APP_ALIASES.firstOrNull { (aliases, _) -> aliases.any { it == lower } }
            if (aliasHit != null) return lower
        }
        return null
    }

    internal fun resolveApp(query: String, context: Context?): Pair<String, String>? {
        val normalized = stripLeadingNoise(query.trim().lowercase(Locale.ROOT))
        if (normalized.isEmpty()) return null

        // 1. Dynamic PackageManager lookup across all installed apps (exact + synonym + fuzzy)
        if (context != null) {
            val resolved = InstalledAppsHelper.resolveApp(context, normalized)
            if (resolved != null) {
                return resolved.packageName to resolved.displayName
            }
        }

        // 2. Built-in alias fallback (used in pure JVM tests when context == null or if package is missing)
        val matchedAlias = APP_ALIASES.firstOrNull { (aliases, _) ->
            aliases.any { alias -> normalized == alias || normalized.contains(alias) || alias.contains(normalized) }
        }
        if (matchedAlias != null) {
            val (label, packages) = matchedAlias.second
            if (context == null) {
                return packages.first() to label
            }
            val installedPkg = packages.firstOrNull { pkg ->
                context.packageManager.getLaunchIntentForPackage(pkg) != null
            }
            if (installedPkg != null) {
                return installedPkg to label
            }
        }

        return null
    }
}
