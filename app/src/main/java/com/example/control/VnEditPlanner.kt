package com.example.control

import java.util.Locale

enum class VnEditStyle(val label: String) {
    CINEMATIC("Cinematic"),
    BIRTHDAY("Birthday"),
    VLOG("Vlog"),
    REELS_SHORT("Reels / Shorts"),
    CAPTIONS("Captions"),
    GENERAL("Custom Edit"),
}

data class VnEditPlan(
    val style: VnEditStyle,
    val aspectRatio: String,
    val targetHeightPx: Int,
    val introTitle: String?,
    val outroTitle: String?,
    val addTeluguCaptions: Boolean,
    val transitionStyle: String,
    val brightnessAdjust: Float,
    val contrastAdjust: Float,
    val saturationAdjust: Float,
    val trimStartMs: Long,
    val removeAudio: Boolean,
    val audioGuidance: String,
    val preserveOriginalMedia: Boolean = true,
    val exportAsNewFile: Boolean = true,
    val durationMs: Long = 0L,
    val steps: List<String> = emptyList(),
)

/**
 * Modular planner for VN Video Editor and native Media3 editing workflows.
 * Produces structured, deterministic edit plans from natural Telugu, Hindi, and English
 * voice commands while strictly preserving original media and avoiding unlicensed BGM.
 */
object VnEditPlanner {

    const val VN_FALLBACK_PACKAGE = "com.frontrow.vlog"

    fun buildPlan(
        rawCommand: String,
        sourceDurationMs: Long = 0L,
    ): VnEditPlan {
        val lower = rawCommand.lowercase(Locale.ROOT)
        val style = detectStyle(lower)
        val aspectRatio = detectAspectRatio(lower, style)
        val targetHeight = if (lower.contains("4k")) 2160 else if (lower.contains("720")) 720 else 1080
        val wantsTeluguCaptions = lower.contains("telugu caption") ||
            lower.contains("telugu subtitle") ||
            lower.contains("తెలుగు క్యాప్షన్") ||
            lower.contains("తెలుగు సబ్") ||
            (lower.contains("caption") && lower.any { it in '\u0C00'..'\u0C7F' })
        val removeAudio = lower.contains("mute") || lower.contains("remove audio") ||
            lower.contains("మ్యూట్") || lower.contains("म्यूट") || lower.contains("आवाज हटा")

        val trimSeconds = when {
            lower.contains("first 5") || lower.contains("మొదటి ఐదు") || lower.contains("पहले पांच") -> 5
            lower.contains("first 10") || lower.contains("మొదటి పది") || lower.contains("पहले दस") -> 10
            else -> Regex("(?:trim|cut|remove)\\s+(?:first\\s+)?(\\d{1,2})\\s*(?:s|sec|second|seconds)?")
                .find(lower)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
        }

        val (intro, outro, transition, b, c, s, audioNote) = when (style) {
            VnEditStyle.CINEMATIC -> StylePreset(
                intro = "Cinematic Film",
                outro = "Thanks for Watching",
                transition = "Cross Dissolve + Fade Out",
                brightness = -6f,
                contrast = 1.18f,
                saturation = 0.92f,
                audioNote = "Use user-provided or royalty-free cinematic ambient music with speech ducking",
            )
            VnEditStyle.BIRTHDAY -> StylePreset(
                intro = "Happy Birthday",
                outro = "Best Wishes Always",
                transition = "Warm Fade + Soft Zoom",
                brightness = 14f,
                contrast = 1.08f,
                saturation = 1.22f,
                audioNote = "Use user-provided or licensed celebratory background track",
            )
            VnEditStyle.VLOG -> StylePreset(
                intro = "Daily Vlog",
                outro = "See You Next Time",
                transition = "Quick Slide",
                brightness = 6f,
                contrast = 1.06f,
                saturation = 1.12f,
                audioNote = "Keep original voice clear; duck background music under speech",
            )
            VnEditStyle.REELS_SHORT -> StylePreset(
                intro = "Highlight Reel",
                outro = null,
                transition = "Beat Cut + Zoom",
                brightness = 8f,
                contrast = 1.12f,
                saturation = 1.18f,
                audioNote = "Vertical 9:16 pacing with licensed or user-provided audio",
            )
            VnEditStyle.CAPTIONS -> StylePreset(
                intro = null,
                outro = null,
                transition = "None (Preserve Flow)",
                brightness = 0f,
                contrast = 1.0f,
                saturation = 1.0f,
                audioNote = "Preserve original speech clarity for synchronized captions",
            )
            VnEditStyle.GENERAL -> StylePreset(
                intro = null,
                outro = null,
                transition = "Fade In / Fade Out",
                brightness = 4f,
                contrast = 1.04f,
                saturation = 1.05f,
                audioNote = "Preserve original audio unless muted",
            )
        }

        val steps = buildList {
            add("Verify VN installation via PackageManager (Play Store if missing)")
            add("Preserve original media file (export as new file)")
            add("Set aspect ratio $aspectRatio (${targetHeight}p)")
            if (trimSeconds > 0) add("Trim first ${trimSeconds}s")
            if (removeAudio) add("Mute original audio track")
            add("Apply ${style.label} color profile (B=$b, C=$c, S=$s)")
            add("Add transition: $transition")
            if (intro != null) add("Add intro title: \"$intro\"")
            if (outro != null) add("Add outro title: \"$outro\"")
            if (wantsTeluguCaptions) add("Generate synchronized Telugu caption SRT file")
            add("Preview and export to Movies/NexPilot or VN export folder")
        }

        return VnEditPlan(
            style = style,
            aspectRatio = aspectRatio,
            targetHeightPx = targetHeight,
            introTitle = intro,
            outroTitle = outro,
            addTeluguCaptions = wantsTeluguCaptions,
            transitionStyle = transition,
            brightnessAdjust = b,
            contrastAdjust = c,
            saturationAdjust = s,
            trimStartMs = trimSeconds * 1000L,
            removeAudio = removeAudio,
            audioGuidance = audioNote,
            preserveOriginalMedia = true,
            exportAsNewFile = true,
            durationMs = sourceDurationMs,
            steps = steps,
        )
    }

    fun buildCaptionLinesForStyle(plan: VnEditPlan, lang: SupportedLang): List<String> = when (plan.style) {
        VnEditStyle.BIRTHDAY -> when (lang) {
            SupportedLang.TE -> listOf("పుట్టినరోజు శుభాకాంక్షలు!", "మీకు సంతోషం మరియు ఆరోగ్యం కలుగుగాక.", "జ్ఞాపకాలతో అందమైన రోజు.")
            SupportedLang.HI -> listOf("जन्मदिन की हार्दिक शुभकामनाएँ!", "आपको ढेर सारी खुशियाँ मिलें।", "यादों से भरा एक खूबसूरत दिन।")
            else -> listOf("Happy Birthday!", "Wishing you joy and good health.", "A beautiful day full of memories.")
        }
        VnEditStyle.CINEMATIC -> when (lang) {
            SupportedLang.TE -> listOf("ప్రతి క్షణం ఒక కథ.", "సంతోషమైన జ్ఞాపకాలు.", "తదుపరి భాగంలో కలుద్దాం.")
            SupportedLang.HI -> listOf("हर पल एक कहानी है।", "खूबसूरत यादें।", "जल्द मिलते हैं।")
            else -> listOf("Every moment tells a story.", "Captured memories.", "Thanks for watching.")
        }
        else -> when (lang) {
            SupportedLang.TE -> listOf("స్వాగతం.", "నెక్స్‌పైలట్‌తో ఎడిట్ చేయబడింది.")
            SupportedLang.HI -> listOf("स्वागत है।", "नेक्सपायलट द्वारा संपादित।")
            else -> listOf("Welcome.", "Edited with NexPilot Mobile.")
        }
    }

    private fun detectStyle(lower: String): VnEditStyle = when {
        lower.contains("birthday") || lower.contains("పుట్టినరోజు") || lower.contains("బర్త్ డే") || lower.contains("బర్త్‌డే") || lower.contains("जन्मदिन") || lower.contains("बर्थडे") -> VnEditStyle.BIRTHDAY
        lower.contains("cinematic") || lower.contains("సినిమాటిక్") || lower.contains("सिनेमैटिक") -> VnEditStyle.CINEMATIC
        lower.contains("reel") || lower.contains("short") || lower.contains("రీల్") || lower.contains("షార్ట్") || lower.contains("रील") -> VnEditStyle.REELS_SHORT
        lower.contains("vlog") || lower.contains("వ్లాగ్") || lower.contains("व्लॉग") -> VnEditStyle.VLOG
        lower.contains("caption") || lower.contains("subtitle") || lower.contains("క్యాప్షన్") || lower.contains("సబ్‌టైటిల్") || lower.contains("कैप्शन") -> VnEditStyle.CAPTIONS
        else -> VnEditStyle.GENERAL
    }

    private fun detectAspectRatio(lower: String, style: VnEditStyle): String = when {
        lower.contains("9:16") || lower.contains("vertical") || lower.contains("portrait") -> "9:16"
        lower.contains("1:1") || lower.contains("square") -> "1:1"
        lower.contains("16:9") || lower.contains("landscape") || lower.contains("youtube") -> "16:9"
        style == VnEditStyle.REELS_SHORT || style == VnEditStyle.BIRTHDAY -> "9:16"
        else -> "16:9"
    }

    private data class StylePreset(
        val intro: String?,
        val outro: String?,
        val transition: String,
        val brightness: Float,
        val contrast: Float,
        val saturation: Float,
        val audioNote: String,
    )
}
