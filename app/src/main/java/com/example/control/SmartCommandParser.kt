package com.example.control

import java.util.Locale

sealed interface SmartScreenCommand {
    data class SearchMedia(
        val appPackage: String,
        val appLabel: String,
        val query: String,
        val autoPlay: Boolean,
        val explicitAppMentioned: Boolean,
    ) : SmartScreenCommand

    data class SelectScreenItem(
        val position: Int?,
        val isLast: Boolean,
        val kind: ScreenItemKind,
        val side: SideFilter,
        val autoPlay: Boolean,
        val allowScroll: Boolean = false,
    ) : SmartScreenCommand

    data object PlaySelectedMedia : SmartScreenCommand
}

/**
 * Parses context-aware on-device smart commands in Telugu, English, Hindi, and mixed speech:
 * - YouTube/music searches (preserving original song/movie/artist titles verbatim)
 * - Song playback requests ("Butta Bomma song play చేయి", "Srivalli song YouTubeలో ప్లే చేయి")
 * - Ordinal & position-based item clicks ("ఐదో పాట ఓపెన్ చేయి", "కుడివైపు ఉన్న రెండో బటన్ క్లిక్ చేయి")
 * - Follow-up playback ("ఆ పాట ప్లే చేయి", "play this song")
 */
object SmartCommandParser {

    const val YOUTUBE_PACKAGE = "com.google.android.youtube"
    const val SPOTIFY_PACKAGE = "com.spotify.music"
    const val YT_MUSIC_PACKAGE = "com.google.android.apps.youtube.music"

    private val MEDIA_PACKAGES = mapOf(
        YOUTUBE_PACKAGE to "YouTube",
        SPOTIFY_PACKAGE to "Spotify",
        YT_MUSIC_PACKAGE to "YouTube Music",
    )

    private val ZERO_WIDTH_REGEX = Regex("[\\u200B-\\u200D\\uFEFF]")
    private val PUNCT_EDGE_REGEX = Regex("^[.,!?।:;\"'()]+|[.,!?।:;\"'()]+$")
    private val MULTI_SPACE_REGEX = Regex("\\s+")

    private val ORDINAL_WORDS: List<Pair<String, Int>> = listOf(
        // Telugu (native + romanized)
        "మొదటి" to 1, "మొదట" to 1, "ఫస్ట్" to 1, "modati" to 1, "first" to 1, "1st" to 1, "1వ" to 1,
        "రెండో" to 2, "రెండవ" to 2, "సెకండ్" to 2, "rendo" to 2, "rendava" to 2, "second" to 2, "2nd" to 2, "2వ" to 2,
        "మూడో" to 3, "మూడవ" to 3, "థర్డ్" to 3, "moodo" to 3, "moodava" to 3, "third" to 3, "3rd" to 3, "3వ" to 3,
        "నాలుగో" to 4, "నాలుగవ" to 4, "నాల్గో" to 4, "ఫోర్త్" to 4, "naalgo" to 4, "fourth" to 4, "4th" to 4, "4వ" to 4,
        "ఐదో" to 5, "ఐదవ" to 5, "అయిదో" to 5, "ఫిఫ్త్" to 5, "aido" to 5, "aidava" to 5, "fifth" to 5, "5th" to 5, "5వ" to 5,
        "ఆరో" to 6, "ఆరవ" to 6, "సిక్స్త్" to 6, "aaro" to 6, "sixth" to 6, "6th" to 6, "6వ" to 6,
        "ఏడో" to 7, "ఏడవ" to 7, "సెవెన్త్" to 7, "aedo" to 7, "seventh" to 7, "7th" to 7, "7వ" to 7,
        "ఎనిమిదో" to 8, "ఎనిమిదవ" to 8, "ఎయిత్" to 8, "enimido" to 8, "eighth" to 8, "8th" to 8, "8వ" to 8,
        "తొమ్మిదో" to 9, "తొమ్మిదవ" to 9, "నైన్త్" to 9, "tommido" to 9, "ninth" to 9, "9th" to 9, "9వ" to 9,
        "పదో" to 10, "పదవ" to 10, "టెన్త్" to 10, "pado" to 10, "tenth" to 10, "10th" to 10, "10వ" to 10,
        // Hindi
        "पहला" to 1, "पहली" to 1, "पहले" to 1,
        "दूसरा" to 2, "दूसरी" to 2, "दूसरे" to 2,
        "तीसरा" to 3, "तीसरी" to 3, "तीसरे" to 3,
        "चौथा" to 4, "चौथी" to 4, "चौथे" to 4,
        "पांचवा" to 5, "पाँचवा" to 5, "पांचवीं" to 5, "पाँचवीं" to 5,
        "छठा" to 6, "सातवां" to 7, "आठवां" to 8, "नौवां" to 9, "दसवां" to 10,
    ).sortedByDescending { it.first.length }

    private val LAST_WORDS = listOf("చివరి", "లాస్ట్", "last", "final", "आखिरी")

    private val SONG_VIDEO_TOKENS = listOf(
        "పాట", "పాటను", "సాంగ్", "వీడియో", "వీడియోను", "ట్రాక్", "మ్యూజిక్",
        "song", "video", "track", "music", "gaana", "गाना", "वीडियो",
    )
    private val IMAGE_TOKENS = listOf(
        "ఇమేజ్", "ఇమేజ్‌ను", "ఫోటో", "ఫోటోను", "చిత్రం", "పిక్చర్", "థంబ్‌నెయిల్",
        "image", "photo", "picture", "thumbnail", "pic", "इमेज", "फ़ोटो",
    )
    private val BUTTON_TOKENS = listOf("బటన్", "బటన్‌ను", "button", "बटन")
    private val RESULT_TOKENS = listOf(
        "రిజల్ట్", "ఐటమ్", "ఆప్షన్", "లింక్", "result", "item", "option", "one", "link", "परिणाम",
    )

    private val NON_MEDIA_DOMAIN_KEYWORDS = listOf(
        "play store", "playstore", "ప్లే స్టోర్", "install", "ఇన్‌స్టాల్", "ఇన్స్టాల్",
        "whatsapp", "వాట్సాప్", "gmail", "email", "జీమెయిల్", "sms", "message", "మెసేజ్",
        "google maps", "maps", "మ్యాప్స్", "directions", "navigate", "route",
        "sound effect", "sfx", "సౌండ్ ఎఫెక్ట్", "download", "డౌన్‌లోడ్",
        "call ", "కాల్", "create file", "subtitle", "caption", "srt",
        "brightness", "contrast", "crop", "trim", "mute", "rotate",
    )

    private val SCROLL_PREFIX_REGEX = Regex(
        "\\b(scroll|swipe)\\s+(down|up|left|right)\\s+(and|then)\\b",
        RegexOption.IGNORE_CASE,
    )

    fun parse(
        rawCommand: String,
        currentPackage: String = "",
    ): SmartScreenCommand? {
        val cleaned = rawCommand
            .replace(ZERO_WIDTH_REGEX, "")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()
            .replace(PUNCT_EDGE_REGEX, "")
            .trim()
        if (cleaned.isEmpty()) return null
        val lower = cleaned.lowercase(Locale.ROOT)

        // Do not hijack unrelated domains or compound scroll+tap commands
        if (NON_MEDIA_DOMAIN_KEYWORDS.any { lower.contains(it) }) return null
        if (SCROLL_PREFIX_REGEX.containsMatchIn(lower)) return null

        // 1. Follow-up playback of the currently selected song ("ఆ పాట ప్లే చేయి", "play this song")
        if (isPlaySelectedCommand(lower)) {
            return SmartScreenCommand.PlaySelectedMedia
        }

        // 2. Visible / first / top song or video on current screen ("కనిపిస్తున్న పాట ప్లే చేయి", "Play the visible video")
        val visibleCmd = parseVisibleSelection(lower)
        if (visibleCmd != null) {
            return visibleCmd
        }

        // 3. Ordinal / position-based screen item selection ("ఐదో పాట ఓపెన్ చేయి", "కుడివైపు ఉన్న రెండో బటన్ క్లిక్ చేయి")
        val ordinalCmd = parseOrdinalSelection(lower)
        if (ordinalCmd != null) {
            return ordinalCmd
        }

        // 4. YouTube / Music search or named song search & play
        val searchCmd = parseSearchOrPlayMedia(cleaned, lower, currentPackage)
        if (searchCmd != null) {
            return searchCmd
        }

        return null
    }

    private fun parseVisibleSelection(lower: String): SmartScreenCommand.SelectScreenItem? {
        if (lower.contains("search") || lower.contains("సెర్చ్") || lower.contains("వెతుకు")) return null
        val actionVerb = listOf(
            "play", "open", "tap", "click", "select", "watch", "start",
            "ప్లే", "ఓపెన్", "క్లిక్", "ట్యాప్", "సెలెక్ట్", "చూపించు",
            "चलाओ", "खोलो", "बजाओ",
        ).any { lower.contains(it) }
        if (!actionVerb) return null

        val isVisibleMarker = listOf(
            "visible video", "visible song", "visible result", "visible track",
            "video on screen", "song on screen", "on screen video", "on screen song",
            "shown video", "shown song", "showing video", "showing song",
            "top video", "top song", "top result", "current visible",
            "కనిపిస్తున్న పాట", "కనిపిస్తున్న వీడియో", "కనిపించే పాట", "కనిపించే వీడియో",
            "స్క్రీన్ మీద ఉన్న పాట", "స్క్రీన్ మీద ఉన్న వీడియో", "స్క్రీన్‌లో ఉన్న పాట", "స్క్రీన్‌లో ఉన్న వీడియో",
            "పైన ఉన్న పాట", "పైన ఉన్న వీడియో",
            "दिख रहा गाना", "दिख रहा वीडियो", "सामने वाला गाना", "सामने वाला वीडियो",
        ).any { lower.contains(it) }
        if (!isVisibleMarker) return null

        val autoPlay = lower.contains("play") || lower.contains("ప్లే") ||
            lower.contains("चलाओ") || lower.contains("बजाओ")
        val kind = if (lower.contains("result") || lower.contains("రిజల్ట్")) {
            ScreenItemKind.ANY
        } else {
            ScreenItemKind.SONG_VIDEO
        }
        return SmartScreenCommand.SelectScreenItem(
            position = 1,
            isLast = false,
            kind = kind,
            side = SideFilter.ANY,
            autoPlay = autoPlay,
            allowScroll = false,
        )
    }

    private fun isPlaySelectedCommand(lower: String): Boolean {
        val exact = setOf(
            "play", "play it", "play this", "play this song", "play that song", "play this video",
            "play that video", "play the song", "play selected song", "resume", "resume song",
            "ప్లే", "ప్లే చేయి", "ప్లే చెయ్యి", "ప్లే చేయండి",
            "ఆ పాట ప్లే చేయి", "ఆ పాట ప్లే చెయ్యి", "ఈ పాట ప్లే చేయి", "ఈ పాట ప్లే చెయ్యి",
            "ఆ వీడియో ప్లే చేయి", "ఈ వీడియో ప్లే చేయి", "పాట ప్లే చేయి", "పాటను ప్లే చేయి",
            "play cheyi", "play chey", "aa paata play cheyi", "ee paata play cheyi",
            "यह गाना चलाओ", "गाना चलाओ", "चलाओ",
        )
        return lower in exact
    }

    private fun parseOrdinalSelection(lower: String): SmartScreenCommand.SelectScreenItem? {
        // Guard: if the user explicitly asks to "search", don't treat as an ordinal click
        if (lower.contains("search") || lower.contains("సెర్చ్") || lower.contains("వెతుకు")) return null

        val actionVerbPresent = listOf(
            "open", "tap", "click", "select", "play", "choose", "pick", "watch", "show",
            "ఓపెన్", "క్లిక్", "ట్యాప్", "సెలెక్ట్", "ప్లే", "చూపించు", "ఎంచుకో", "కొట్టు",
            "खोलो", "चलाओ", "क्लिक", "चुनो",
        ).any { lower.contains(it) }
        if (!actionVerbPresent) return null

        val side = when {
            lower.contains("కుడివైపు") || lower.contains("కుడి") || Regex("\\bright\\b").containsMatchIn(lower) || lower.contains("दाईं") -> SideFilter.RIGHT
            lower.contains("ఎడమవైపు") || lower.contains("ఎడమ") || Regex("\\bleft\\b").containsMatchIn(lower) || lower.contains("बाईं") -> SideFilter.LEFT
            else -> SideFilter.ANY
        }

        val kind = when {
            BUTTON_TOKENS.any { lower.contains(it) } -> ScreenItemKind.BUTTON
            IMAGE_TOKENS.any { lower.contains(it) } -> ScreenItemKind.IMAGE
            SONG_VIDEO_TOKENS.any { lower.contains(it) } -> ScreenItemKind.SONG_VIDEO
            RESULT_TOKENS.any { lower.contains(it) } -> ScreenItemKind.ANY
            else -> return null
        }

        val isLast = LAST_WORDS.any { token ->
            if (token.all { it.code < 128 }) {
                Regex("\\b$token\\b").containsMatchIn(lower)
            } else {
                lower.contains(token)
            }
        }

        val ordinal = if (isLast) null else extractOrdinal(lower)
        if (!isLast && ordinal == null) return null

        val autoPlay = lower.contains("play") || lower.contains("ప్లే") || lower.contains("चलाओ")
        val allowScroll = !isLast && ordinal != null && ordinal > 1 && kind != ScreenItemKind.BUTTON
        return SmartScreenCommand.SelectScreenItem(
            position = ordinal,
            isLast = isLast,
            kind = kind,
            side = side,
            autoPlay = autoPlay,
            allowScroll = allowScroll,
        )
    }

    private fun extractOrdinal(lower: String): Int? {
        for ((word, value) in ORDINAL_WORDS) {
            if (word.all { it.code < 128 }) {
                if (Regex("\\b${Regex.escape(word)}\\b").containsMatchIn(lower)) return value
            } else {
                if (lower.contains(word)) return value
            }
        }
        val numMatch = Regex("(?:result|song|video|item|image|button|number|no\\.?)\\s*(\\d{1,2})\\b").find(lower)
            ?: Regex("\\b(\\d{1,2})(?:st|nd|rd|th|వ)\\b").find(lower)
        val n = numMatch?.groupValues?.getOrNull(1)?.toIntOrNull()
        return n?.takeIf { it in 1..30 }
    }

    private fun parseSearchOrPlayMedia(
        originalCleaned: String,
        lower: String,
        currentPackage: String,
    ): SmartScreenCommand.SearchMedia? {
        val mentionsYouTube = lower.contains("youtube") || lower.contains("you tube") || lower.contains("యూట్యూబ్") || lower.contains("यूट्यूब")
        val mentionsSpotify = lower.contains("spotify") || lower.contains("స్పాటిఫై")
        val mentionsYtMusic = lower.contains("youtube music") || lower.contains("yt music")

        val explicitApp = when {
            mentionsYtMusic -> YT_MUSIC_PACKAGE to "YouTube Music"
            mentionsSpotify -> SPOTIFY_PACKAGE to "Spotify"
            mentionsYouTube -> YOUTUBE_PACKAGE to "YouTube"
            else -> null
        }

        val hasSearchIntent = lower.contains("search") || lower.contains("సెర్చ్") || lower.contains("వెతుకు") ||
            lower.contains("find ") || lower.contains("सर्च") || lower.contains("खोज")
        val hasPlayIntent = Regex("\\bplay\\b").containsMatchIn(lower) ||
            lower.contains("ప్లే") || lower.contains("चलाओ") || lower.contains("बजाओ")
        val hasSongContext = SONG_VIDEO_TOKENS.any { lower.contains(it) } || explicitApp != null

        // "Open YouTube and scroll down" — NOT a search/play command
        if (!hasSearchIntent && !hasPlayIntent) return null
        // Avoid hijacking generic non-media "search" commands outside YouTube/media unless song/music keywords are present
        if (!hasSongContext && currentPackage !in MEDIA_PACKAGES.keys) {
            return null
        }

        val targetPkg = explicitApp?.first
            ?: if (currentPackage in MEDIA_PACKAGES.keys) currentPackage else YOUTUBE_PACKAGE
        val targetLabel = explicitApp?.second ?: MEDIA_PACKAGES[targetPkg] ?: "YouTube"

        val autoPlay = hasPlayIntent && !hasSearchIntent
        val query = extractPreservedQuery(originalCleaned, autoPlay = autoPlay)
        if (query.isBlank() || query.length < 2) return null

        // Safety: if the extracted query is just a generic pronoun, skip so PlaySelectedMedia handles it
        val qLower = query.lowercase(Locale.ROOT)
        if (qLower in setOf("it", "this", "that", "this song", "that song", "ఆ పాట", "ఈ పాట", "పాట")) return null

        return SmartScreenCommand.SearchMedia(
            appPackage = targetPkg,
            appLabel = targetLabel,
            query = query,
            autoPlay = autoPlay,
            explicitAppMentioned = explicitApp != null,
        )
    }

    /**
     * Extracts the search query / song title while preserving original Telugu or English words verbatim.
     */
    private fun extractPreservedQuery(original: String, autoPlay: Boolean): String {
        var q = original
            .replace(ZERO_WIDTH_REGEX, "")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()
            .replace(PUNCT_EDGE_REGEX, "")
            .trim()

        // Strip leading "Open YouTube and" / "యూట్యూబ్ ఓపెన్ చేసి"
        val leadingPatterns = listOf(
            Regex("^(?:hey\\s+nexpilot\\s+|nexpilot\\s+|please\\s+|kindly\\s+|can\\s+you\\s+|could\\s+you\\s+)+", RegexOption.IGNORE_CASE),
            Regex("^(?:open|launch|go\\s+to)\\s+(?:youtube\\s+music|yt\\s+music|youtube|spotify)\\s*(?:and|then|,)?\\s*", RegexOption.IGNORE_CASE),
            Regex("^(?:యూట్యూబ్|youtube|స్పాటిఫై|spotify|यूट्यूब)\\s*(?:ఓపెన్\\s*చేసి|ఓపెన్\\s*చెయ్యి|తెరిచి|లో|లోకి|खोलकर|में)?\\s*", RegexOption.IGNORE_CASE),
            Regex("^(?:search\\s+(?:another\\s+song|for|on\\s+youtube\\s+for|youtube\\s+for|in\\s+youtube\\s+for|in\\s+spotify\\s+for)?\\s*)", RegexOption.IGNORE_CASE),
            Regex("^(?:find\\s+(?:the\\s+)?(?:song\\s+)?)", RegexOption.IGNORE_CASE),
            Regex("^(?:play\\s+(?:the\\s+song\\s+)?)", RegexOption.IGNORE_CASE),
        )
        for (pattern in leadingPatterns) {
            q = q.replaceFirst(pattern, "").trim()
        }

        // Remove trailing command verbs and explicit app phrases without stripping song/movie names
        val trailingPatterns = listOf(
            Regex("\\s*(?:on|in|from)\\s+(?:youtube\\s+music|yt\\s+music|youtube|spotify)\\s*$", RegexOption.IGNORE_CASE),
            Regex("\\s*(?:youtube\\s*లో|యూట్యూబ్\\s*లో|spotify\\s*లో|స్పాటిఫై\\s*లో)\\s*$", RegexOption.IGNORE_CASE),
            Regex("\\s*(?:సెర్చ్\\s*చేయండి|సెర్చ్\\s*చెయ్యండి|సెర్చ్\\s*చేయి|సెర్చ్\\s*చెయ్యి|సెర్చ్\\s*చేయ్|సెర్చ్|వెతుకు|వెతకండి)\\s*$"),
            Regex("\\s*(?:ప్లే\\s*చేయండి|ప్లే\\s*చెయ్యండి|ప్లే\\s*చేయి|ప్లే\\s*చెయ్యి|ప్లే\\s*చేయ్|ప్లే)\\s*$"),
            Regex("\\s*(?:search\\s*చేయి|search\\s*చెయ్యి|search\\s*చేయండి|search\\s*cheyi|play\\s*చేయి|play\\s*చెయ్యి|play\\s*చేయండి|play\\s*cheyi|play\\s*chey)\\s*$", RegexOption.IGNORE_CASE),
            Regex("\\s*(?:please|now|once)\\s*$", RegexOption.IGNORE_CASE),
            Regex("\\s*(?:सर्च\\s*करो|सर्च\\s*कीजिए|खोजो|चलाओ|बजाओ)\\s*$"),
        )
        var changed = true
        while (changed) {
            val before = q
            for (pattern in trailingPatterns) {
                q = q.replaceFirst(pattern, "").trim()
            }
            // Strip mid-clause "YouTubeలో" right before removed play verb
            q = q.replace(Regex("\\s*(?:youtube|యూట్యూబ్|spotify|స్పాటిఫై)\\s*లో\\s*$", RegexOption.IGNORE_CASE), "").trim()
            q = q.replace(Regex("\\s+(?:on|in)\\s+(?:youtube|spotify)\\s*$", RegexOption.IGNORE_CASE), "").trim()
            changed = q != before
        }

        // Also handle "Open YouTube search X" where "and" was omitted
        if (autoPlay) {
            q = q.replace(Regex("^(?:for\\s+)", RegexOption.IGNORE_CASE), "").trim()
        } else {
            q = q.replace(Regex("^(?:for\\s+|in\\s+youtube\\s+|on\\s+youtube\\s+)", RegexOption.IGNORE_CASE), "").trim()
        }

        return q.replace(PUNCT_EDGE_REGEX, "").replace(MULTI_SPACE_REGEX, " ").trim()
    }
}
