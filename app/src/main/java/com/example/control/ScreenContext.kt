package com.example.control

import org.json.JSONObject
import java.util.Locale
import kotlin.math.abs

enum class ScreenState {
    HOME,
    APP_HOME,
    SEARCH_INPUT,
    SEARCH_RESULTS,
    MEDIA_PLAYER,
    OTHER,
}

enum class ScreenItemKind {
    ANY,
    SONG_VIDEO,
    IMAGE,
    BUTTON,
}

enum class SideFilter {
    ANY,
    LEFT,
    RIGHT,
}

data class ScreenBounds(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
) {
    val width: Int get() = (right - left).coerceAtLeast(0)
    val height: Int get() = (bottom - top).coerceAtLeast(0)
    val centerX: Int get() = left + width / 2
    val centerY: Int get() = top + height / 2
    val isEmpty: Boolean get() = width <= 0 || height <= 0
}

data class ScreenNode(
    val nodeId: String,
    val className: String,
    val text: String,
    val contentDescription: String,
    val hint: String,
    val resourceId: String,
    val clickable: Boolean,
    val editable: Boolean,
    val scrollable: Boolean,
    val clickableAncestorId: String?,
    val bounds: ScreenBounds,
) {
    val bestLabel: String
        get() = text.ifBlank { contentDescription }.ifBlank { hint }.trim()

    val clickTargetNodeId: String
        get() = if (clickable) nodeId else (clickableAncestorId ?: nodeId)

    val combinedLower: String
        get() = "$text $contentDescription $hint".lowercase(Locale.ROOT).trim()

    val isAdOrSponsored: Boolean
        get() {
            val l = combinedLower
            return l == "sponsored" ||
                l.startsWith("sponsored ") ||
                l.contains("· sponsored") ||
                l.startsWith("ad ·") ||
                l.startsWith("ad ") ||
                l == "ad" ||
                l.contains("promoted") ||
                l.contains("ప్రకటన")
        }
}

data class VisibleResultItem(
    val position: Int,
    val nodeId: String,
    val clickTargetNodeId: String,
    val title: String,
    val contentDescription: String,
    val resourceId: String,
    val bounds: ScreenBounds,
    val kind: ScreenItemKind,
)

sealed interface SongMatchEvaluation {
    data class BestMatch(val item: VisibleResultItem, val score: Int) : SongMatchEvaluation
    data class Ambiguous(val candidates: List<VisibleResultItem>) : SongMatchEvaluation
    data object NoMatch : SongMatchEvaluation
}

data class ScreenContextSnapshot(
    val currentPackage: String = "",
    val currentScreenState: ScreenState = ScreenState.HOME,
    val lastCompletedAction: String = "",
    val lastSearchQuery: String? = null,
    val visibleItems: List<VisibleResultItem> = emptyList(),
    val selectedItem: VisibleResultItem? = null,
    val conversationLang: SupportedLang = SupportedLang.EN,
    val updatedAtMs: Long = 0L,
)

/**
 * Short-lived, thread-safe screen and task context shared across follow-up commands.
 * Prevents stale prior tasks from replaying while letting follow-ups like "scroll down",
 * "open fifth song", or "play this song" act on the current foreground screen.
 */
class ScreenContextTracker {
    private val lock = Any()
    private var snapshot = ScreenContextSnapshot()

    fun getSnapshot(): ScreenContextSnapshot = synchronized(lock) { snapshot }

    fun updateLanguage(lang: SupportedLang) {
        synchronized(lock) {
            snapshot = snapshot.copy(conversationLang = lang, updatedAtMs = System.currentTimeMillis())
        }
    }

    fun updateAfterAction(
        currentPackage: String? = null,
        screenState: ScreenState? = null,
        lastCompletedAction: String? = null,
        lastSearchQuery: String? = null,
        clearSearchQuery: Boolean = false,
        visibleItems: List<VisibleResultItem>? = null,
        selectedItem: VisibleResultItem? = null,
        clearSelectedItem: Boolean = false,
        conversationLang: SupportedLang? = null,
    ) {
        synchronized(lock) {
            val nextPkg = currentPackage?.takeIf { it.isNotBlank() } ?: snapshot.currentPackage
            val pkgChanged = currentPackage != null &&
                currentPackage.isNotBlank() &&
                snapshot.currentPackage.isNotBlank() &&
                currentPackage != snapshot.currentPackage
            snapshot = snapshot.copy(
                currentPackage = nextPkg,
                currentScreenState = screenState ?: snapshot.currentScreenState,
                lastCompletedAction = lastCompletedAction ?: snapshot.lastCompletedAction,
                lastSearchQuery = when {
                    clearSearchQuery -> null
                    lastSearchQuery != null -> lastSearchQuery
                    pkgChanged -> null
                    else -> snapshot.lastSearchQuery
                },
                visibleItems = visibleItems ?: if (pkgChanged) emptyList() else snapshot.visibleItems,
                selectedItem = when {
                    clearSelectedItem -> null
                    selectedItem != null -> selectedItem
                    pkgChanged -> null
                    else -> snapshot.selectedItem
                },
                conversationLang = conversationLang ?: snapshot.conversationLang,
                updatedAtMs = System.currentTimeMillis(),
            )
        }
    }

    fun reset() {
        synchronized(lock) {
            snapshot = ScreenContextSnapshot()
        }
    }
}

/**
 * Pure screen-hierarchy analyzer for element positioning, ordinal selection,
 * search-box/trigger detection, result verification, song matching, and playback detection.
 */
object ScreenElementAnalyzer {

    private val BOTTOM_NAV_LABELS = setOf(
        "home", "shorts", "subscriptions", "library", "you", "create",
        "search", "your library", "premium", "explore", "trending",
        "హోమ్", "షార్ట్స్", "లైబ్రరీ", "మీరు",
    )

    private val IGNORE_CHROME_LABELS = setOf(
        "more options", "action menu", "menu", "share", "subscribe", "subscribed",
        "cast", "cast. disconnected", "notifications", "account", "navigate up",
        "back", "close", "clear", "clear query", "voice search", "search with your voice",
        "filters", "filter", "all", "videos", "shorts", "watched", "recently uploaded",
        "unwatched", "live", "playlists", "channels", "for you", "new to you",
        "music", "gaming", "news", "mixes", "dislike", "like", "save", "download",
        "ask", "clip", "remix", "report", "captions", "settings", "fullscreen",
        "enter fullscreen", "exit fullscreen", "autoplay", "miniplayer",
        "search results", "search filters", "channels", "people also watched",
        "previously watched", "learn more", "watch later", "add to queue",
    )

    private val DURATION_ONLY_REGEX = Regex("^\\d{1,2}:\\d{2}(?::\\d{2})?$")
    private val TIMESTAMP_REGEX = Regex("(\\d{1,2}):(\\d{2})(?::(\\d{2}))?")

    private val IGNORE_RESOURCE_HINTS = listOf(
        "menu_item", "bottom_bar", "pivot_bar", "tab_", "chip", "filter",
        "cast_button", "notification", "avatar", "account_button", "voice_search",
        "search_clear", "navigate_up", "toolbar_back", "overflow", "action_menu",
        "ad_badge", "sponsored",
    )

    private val SEARCH_TRIGGER_HINTS = listOf(
        "search_button", "menu_search", "search_bar", "search_box", "search_icon",
        "search_src_text", "search_plate", "search_edit_text", "action_search",
    )

    private val PLAY_BUTTON_LABELS = setOf(
        "play", "play video", "play song", "play audio", "resume", "play music", "ప్లే", "ప్లే చేయి",
    )

    private val PAUSE_BUTTON_LABELS = setOf(
        "pause", "pause video", "pause song", "pause audio", "పాజ్", "ఆపు",
    )

    private val QUERY_STOP_WORDS = setOf(
        "song", "songs", "video", "videos", "music", "audio", "official", "full",
        "lyrical", "lyric", "hd", "4k", "telugu", "hindi", "movie", "cinema",
        "పాట", "పాటలు", "సాంగ్", "సాంగ్స్", "వీడియో", "సినిమా", "లో", "లోని",
    )

    fun parseHierarchy(uiTree: JSONObject): Triple<String, Pair<Int, Int>, List<ScreenNode>> {
        val pkg = uiTree.optString("packageName")
        val w = uiTree.optInt("screenWidth", 1080).coerceAtLeast(1)
        val h = uiTree.optInt("screenHeight", 2400).coerceAtLeast(1)
        val nodesArray = uiTree.optJSONArray("nodes") ?: return Triple(pkg, w to h, emptyList())
        val out = ArrayList<ScreenNode>(nodesArray.length())

        for (i in 0 until nodesArray.length()) {
            val obj = nodesArray.optJSONObject(i) ?: continue
            val b = obj.optJSONObject("bounds") ?: continue
            val bounds = ScreenBounds(
                left = b.optInt("left", 0),
                top = b.optInt("top", 0),
                right = b.optInt("right", 0),
                bottom = b.optInt("bottom", 0),
            )
            if (bounds.isEmpty) continue
            out.add(
                ScreenNode(
                    nodeId = obj.optString("node_id"),
                    className = obj.optString("class"),
                    text = obj.optString("text"),
                    contentDescription = obj.optString("contentDescription"),
                    hint = obj.optString("hint"),
                    resourceId = obj.optString("resourceId"),
                    clickable = obj.optBoolean("clickable", false),
                    editable = obj.optBoolean("editable", false),
                    scrollable = obj.optBoolean("scrollable", false),
                    clickableAncestorId = obj.optString("clickableAncestorId").ifBlank { null },
                    bounds = bounds,
                )
            )
        }
        return Triple(pkg, w to h, out)
    }

    fun extractResultItems(
        nodes: List<ScreenNode>,
        screenWidth: Int,
        screenHeight: Int,
        kind: ScreenItemKind = ScreenItemKind.ANY,
        side: SideFilter = SideFilter.ANY,
    ): List<VisibleResultItem> {
        val minHeaderY = (screenHeight * 0.11f).toInt()
        val maxBottomY = (screenHeight * 0.89f).toInt()

        if (kind == ScreenItemKind.BUTTON) {
            return extractButtons(nodes, screenWidth, side)
        }

        val minResultHeight = (screenHeight * 0.045f).toInt().coerceAtLeast(64)
        val minResultWidth = (screenWidth * 0.28f).toInt().coerceAtLeast(140)
        val minTopFilter = if (kind == ScreenItemKind.IMAGE) (screenHeight * 0.09f).toInt() else minHeaderY

        val adRegions = nodes
            .filter { it.isAdOrSponsored || it.resourceId.lowercase(Locale.ROOT).contains("ad_badge") }
            .map { it.bounds }

        val candidates = nodes.filter { node ->
            if (node.editable || node.scrollable) return@filter false
            if (node.isAdOrSponsored) return@filter false
            val resLower = node.resourceId.lowercase(Locale.ROOT)
            if (IGNORE_RESOURCE_HINTS.any { resLower.contains(it) }) return@filter false

            val b = node.bounds
            if (b.centerY < minTopFilter || b.centerY > maxBottomY) return@filter false
            if (b.height < minResultHeight || b.width < minResultWidth) return@filter false
            if (kind == ScreenItemKind.SONG_VIDEO && adRegions.any { ad -> boundsContainsCenter(b, ad) }) {
                return@filter false
            }

            val sideOk = when (side) {
                SideFilter.LEFT -> b.centerX < screenWidth / 2
                SideFilter.RIGHT -> b.centerX >= screenWidth / 2
                SideFilter.ANY -> true
            }
            if (!sideOk) return@filter false

            val labelLower = node.bestLabel.lowercase(Locale.ROOT)
            if (labelLower in BOTTOM_NAV_LABELS || labelLower in IGNORE_CHROME_LABELS) return@filter false
            if (DURATION_ONLY_REGEX.matches(labelLower)) return@filter false

            // Must be actionable (clickable or inside clickable ancestor) and represent real content
            val actionable = node.clickable || !node.clickableAncestorId.isNullOrBlank()
            if (!actionable) return@filter false

            val classLower = node.className.lowercase(Locale.ROOT)
            val isImageNode = classLower.contains("image") || resLower.contains("thumbnail") || resLower.contains("image")
            val hasMeaningfulLabel = node.bestLabel.length >= 3

            when (kind) {
                ScreenItemKind.IMAGE -> isImageNode || resLower.contains("thumb") || resLower.contains("photo") || hasMeaningfulLabel
                ScreenItemKind.SONG_VIDEO -> hasMeaningfulLabel || isImageNode
                else -> hasMeaningfulLabel || isImageNode
            }
        }

        // Deduplicate nodes representing the same card (same clickableAncestorId or heavily overlapping bounds)
        val deduped = mutableListOf<ScreenNode>()
        val sortedCandidates = candidates.sortedWith(
            compareBy<ScreenNode> { it.bounds.top / 24 }
                .thenByDescending { it.bestLabel.length }
                .thenByDescending { if (it.clickable) 1 else 0 }
                .thenBy { it.bounds.left }
        )

        for (candidate in sortedCandidates) {
            val existingIdx = deduped.indexOfFirst { existing ->
                sameCard(existing, candidate)
            }
            if (existingIdx == -1) {
                deduped.add(candidate)
            } else {
                val existing = deduped[existingIdx]
                // Prefer the node with richer title text, while keeping clickable target
                if (candidate.bestLabel.length > existing.bestLabel.length &&
                    (candidate.clickable || !candidate.clickableAncestorId.isNullOrBlank())
                ) {
                    deduped[existingIdx] = candidate
                }
            }
        }

        // Final top-to-bottom, left-to-right ordering for predictable ordinal positions (1st, 2nd, ..., 5th, last)
        val rowTolerance = (screenHeight * 0.04f).toInt().coerceAtLeast(36)
        val ordered = deduped.sortedWith { a, b ->
            if (abs(a.bounds.top - b.bounds.top) <= rowTolerance) {
                a.bounds.left.compareTo(b.bounds.left)
            } else {
                a.bounds.top.compareTo(b.bounds.top)
            }
        }

        return ordered.mapIndexed { idx, node ->
            val resolvedTitle = node.bestLabel.ifBlank { "Item ${idx + 1}" }
            VisibleResultItem(
                position = idx + 1,
                nodeId = node.nodeId,
                clickTargetNodeId = node.clickTargetNodeId,
                title = resolvedTitle,
                contentDescription = node.contentDescription,
                resourceId = node.resourceId,
                bounds = node.bounds,
                kind = if (kind == ScreenItemKind.ANY) ScreenItemKind.SONG_VIDEO else kind,
            )
        }
    }

    private fun extractButtons(
        nodes: List<ScreenNode>,
        screenWidth: Int,
        side: SideFilter,
    ): List<VisibleResultItem> {
        val midX = screenWidth / 2
        val candidates = nodes.filter { node ->
            if (node.editable || node.scrollable) return@filter false
            val actionable = node.clickable || !node.clickableAncestorId.isNullOrBlank()
            if (!actionable) return@filter false
            val b = node.bounds
            if (b.width < 28 || b.height < 28) return@filter false

            val classLower = node.className.lowercase(Locale.ROOT)
            val isButtonLike = classLower.contains("button") ||
                classLower.contains("imagebutton") ||
                classLower.contains("imageview") ||
                (node.clickable && b.height < screenWidth / 3 && node.bestLabel.isNotBlank())
            if (!isButtonLike) return@filter false

            when (side) {
                SideFilter.LEFT -> b.centerX < midX
                SideFilter.RIGHT -> b.centerX >= midX
                SideFilter.ANY -> true
            }
        }

        val deduped = mutableListOf<ScreenNode>()
        for (c in candidates.sortedByDescending { if (it.clickable) 1 else 0 }) {
            if (deduped.none { abs(it.bounds.centerX - c.bounds.centerX) < 36 && abs(it.bounds.centerY - c.bounds.centerY) < 36 }) {
                deduped.add(c)
            }
        }

        val ordered = deduped.sortedWith(compareBy<ScreenNode> { it.bounds.top / 32 }.thenBy { it.bounds.left })
        return ordered.mapIndexed { idx, node ->
            VisibleResultItem(
                position = idx + 1,
                nodeId = node.nodeId,
                clickTargetNodeId = node.clickTargetNodeId,
                title = node.bestLabel.ifBlank { "Button ${idx + 1}" },
                contentDescription = node.contentDescription,
                resourceId = node.resourceId,
                bounds = node.bounds,
                kind = ScreenItemKind.BUTTON,
            )
        }
    }

    private fun sameCard(a: ScreenNode, b: ScreenNode): Boolean {
        if (!a.clickableAncestorId.isNullOrBlank() && a.clickableAncestorId == b.clickableAncestorId) {
            return true
        }
        val overlapLeft = maxOf(a.bounds.left, b.bounds.left)
        val overlapTop = maxOf(a.bounds.top, b.bounds.top)
        val overlapRight = minOf(a.bounds.right, b.bounds.right)
        val overlapBottom = minOf(a.bounds.bottom, b.bounds.bottom)
        val overlapW = (overlapRight - overlapLeft).coerceAtLeast(0)
        val overlapH = (overlapBottom - overlapTop).coerceAtLeast(0)
        val overlapArea = overlapW.toLong() * overlapH.toLong()
        val smallerArea = minOf(
            a.bounds.width.toLong() * a.bounds.height.toLong(),
            b.bounds.width.toLong() * b.bounds.height.toLong(),
        ).coerceAtLeast(1L)
        if (overlapArea.toFloat() / smallerArea.toFloat() >= 0.45f) return true

        // Same vertical slot (e.g., thumbnail + title row inside same YouTube result card)
        val sameBand = abs(a.bounds.centerY - b.bounds.centerY) < 90 &&
            (a.bounds.width > 200 || b.bounds.width > 200) &&
            a.text.isNotBlank() && b.text.isNotBlank() &&
            a.bestLabel.equals(b.bestLabel, ignoreCase = true)
        return sameBand
    }

    fun findSearchTriggerNode(nodes: List<ScreenNode>, screenHeight: Int): ScreenNode? {
        val topLimit = (screenHeight * 0.22f).toInt()
        return nodes.firstOrNull { node ->
            if (node.editable) return@firstOrNull false
            if (node.bounds.centerY > topLimit) return@firstOrNull false
            val resLower = node.resourceId.lowercase(Locale.ROOT)
            val descLower = node.combinedLower
            val looksSearch = SEARCH_TRIGGER_HINTS.any { resLower.contains(it) } ||
                descLower == "search" ||
                descLower.contains("search youtube") ||
                descLower.contains("search music") ||
                descLower.startsWith("search ") ||
                descLower == "వెతుకు" ||
                descLower == "సెర్చ్" ||
                descLower == "खोजें"
            val notVoice = !descLower.contains("voice") && !resLower.contains("voice")
            looksSearch && notVoice && (node.clickable || !node.clickableAncestorId.isNullOrBlank())
        }
    }

    fun findSearchInputNode(nodes: List<ScreenNode>): ScreenNode? {
        return nodes.firstOrNull { node ->
            node.editable && !node.combinedLower.contains("password") &&
                (node.resourceId.lowercase(Locale.ROOT).contains("search") ||
                    node.combinedLower.contains("search") ||
                    node.hint.lowercase(Locale.ROOT).contains("search") ||
                    node.hint.contains("వెతుకు"))
        } ?: nodes.firstOrNull { it.editable && !it.combinedLower.contains("password") }
    }

    fun findPlayButton(nodes: List<ScreenNode>): ScreenNode? =
        nodes.firstOrNull { node ->
            if (node.editable) return@firstOrNull false
            val actionLabel = node.contentDescription.lowercase(Locale.ROOT).trim()
                .ifBlank { node.text.lowercase(Locale.ROOT).trim() }
            val resLower = node.resourceId.lowercase(Locale.ROOT)
            val isPlay = when {
                actionLabel in PLAY_BUTTON_LABELS -> true
                actionLabel in PAUSE_BUTTON_LABELS -> false
                actionLabel.startsWith("play ") && !actionLabel.contains("playlist") && !actionLabel.contains("autoplay") -> true
                actionLabel.isNotBlank() -> false
                else -> (resLower.contains("play") || resLower.contains("player_control_play_pause")) &&
                    !resLower.contains("pause") &&
                    !resLower.contains("playlist") &&
                    !resLower.contains("autoplay") &&
                    !resLower.contains("player_view")
            }
            isPlay && (node.clickable || !node.clickableAncestorId.isNullOrBlank())
        }

    fun findPauseButton(nodes: List<ScreenNode>): ScreenNode? =
        nodes.firstOrNull { node ->
            if (node.editable) return@firstOrNull false
            val actionLabel = node.contentDescription.lowercase(Locale.ROOT).trim()
                .ifBlank { node.text.lowercase(Locale.ROOT).trim() }
            val resLower = node.resourceId.lowercase(Locale.ROOT)
            val isPause = when {
                actionLabel in PAUSE_BUTTON_LABELS -> true
                actionLabel in PLAY_BUTTON_LABELS -> false
                actionLabel.startsWith("pause ") -> true
                actionLabel.isNotBlank() -> false
                else -> resLower.contains("pause") &&
                    !resLower.contains("paused")
            }
            isPause && (node.clickable || !node.clickableAncestorId.isNullOrBlank())
        }

    fun isYouTubeWatchPage(nodes: List<ScreenNode>): Boolean =
        nodes.any { node ->
            val resLower = node.resourceId.lowercase(Locale.ROOT)
            val labelLower = node.combinedLower
            resLower.contains("watch_player") ||
                resLower.contains("player_control") ||
                resLower.contains("time_bar_current_time") ||
                resLower.contains("player_overlays") ||
                labelLower.contains("video player") ||
                labelLower.contains("enter fullscreen") ||
                labelLower.contains("exit fullscreen") ||
                labelLower.contains("minimize")
        }

    fun extractPlaybackTimeSeconds(nodes: List<ScreenNode>): Int? {
        val candidate = nodes.firstOrNull { node ->
            val resLower = node.resourceId.lowercase(Locale.ROOT)
            resLower.contains("time_bar_current_time") || resLower.contains("player_current_time")
        } ?: return null
        val match = TIMESTAMP_REGEX.find(candidate.text.ifBlank { candidate.contentDescription }) ?: return null
        val parts = match.groupValues
        return if (parts[3].isNotBlank()) {
            parts[1].toInt() * 3600 + parts[2].toInt() * 60 + parts[3].toInt()
        } else {
            parts[1].toInt() * 60 + parts[2].toInt()
        }
    }

    private fun boundsContainsCenter(outer: ScreenBounds, inner: ScreenBounds): Boolean =
        inner.centerX in outer.left..outer.right && inner.centerY in outer.top..outer.bottom

    fun hasSearchResults(
        nodes: List<ScreenNode>,
        screenWidth: Int,
        screenHeight: Int,
        query: String,
    ): Boolean {
        val items = extractResultItems(nodes, screenWidth, screenHeight, ScreenItemKind.SONG_VIDEO)
        if (items.isEmpty()) return false
        val tokens = tokenizeQuery(query)
        if (tokens.isEmpty()) return items.isNotEmpty()
        // Either at least one card matches query tokens, or multiple distinct result cards appeared below the header
        val hasTokenHit = items.any { item ->
            val lower = "${item.title} ${item.contentDescription}".lowercase(Locale.ROOT)
            tokens.any { lower.contains(it) }
        }
        return hasTokenHit || items.size >= 2
    }

    fun evaluateSongMatch(items: List<VisibleResultItem>, requestedQuery: String): SongMatchEvaluation {
        if (items.isEmpty()) return SongMatchEvaluation.NoMatch
        val normQuery = normalizeTitle(requestedQuery)
        val coreTokens = tokenizeQuery(requestedQuery)
        if (normQuery.isEmpty() && coreTokens.isEmpty()) return SongMatchEvaluation.NoMatch

        val scored = items.mapNotNull { item ->
            val titleNorm = normalizeTitle(item.title)
            val fullNorm = normalizeTitle("${item.title} ${item.contentDescription}")
            if (titleNorm.isEmpty() && fullNorm.isEmpty()) return@mapNotNull null

            var score = 0
            if (normQuery.isNotEmpty() && titleNorm == normQuery) {
                score += 120
            } else if (normQuery.isNotEmpty() && titleNorm.contains(normQuery)) {
                score += 90
            } else if (normQuery.isNotEmpty() && fullNorm.contains(normQuery)) {
                score += 75
            }

            if (coreTokens.isNotEmpty()) {
                val matched = coreTokens.count { token -> fullNorm.contains(token) }
                val ratio = matched.toFloat() / coreTokens.size.toFloat()
                score += (ratio * 60f).toInt()
                if (matched == 0) score = 0
            }

            // Slight preference for actual songs/official lyrical tracks when scores tie
            val lower = fullNorm
            if (score > 0 && (lower.contains("song") || lower.contains("lyrical") || lower.contains("audio") || lower.contains("official"))) {
                score += 6
            }
            // Small penalty for shorts/reels/compilations unless requested
            if (score > 0 && !normQuery.contains("short") && lower.contains("#shorts")) {
                score -= 20
            }
            // Slight top-position bonus only as a minor tie-breaker
            if (score > 0) {
                score += (6 - item.position).coerceAtLeast(0)
            }

            if (score >= 40) item to score else null
        }.sortedByDescending { it.second }

        if (scored.isEmpty()) return SongMatchEvaluation.NoMatch
        val top = scored[0]
        if (scored.size >= 2) {
            val runnerUp = scored[1]
            val topTitleNorm = normalizeTitle(top.first.title)
            val runnerTitleNorm = normalizeTitle(runnerUp.first.title)
            val topIsExact = normQuery.isNotEmpty() && topTitleNorm == normQuery
            val sameTitle = topTitleNorm == runnerTitleNorm
            // If two different non-exact titles are nearly tied, ask the user instead of guessing.
            if (!sameTitle && !topIsExact && (top.second - runnerUp.second) <= 4) {
                return SongMatchEvaluation.Ambiguous(listOf(top.first, runnerUp.first))
            }
        }
        return SongMatchEvaluation.BestMatch(top.first, top.second)
    }

    fun findChromeNewTabButton(nodes: List<ScreenNode>): ScreenNode? {
        return nodes.firstOrNull { node ->
            if (node.editable) return@firstOrNull false
            val resLower = node.resourceId.lowercase(Locale.ROOT)
            val labelLower = node.combinedLower
            val isIncognito = labelLower.contains("incognito") || resLower.contains("incognito")
            if (isIncognito) return@firstOrNull false
            val isNewTab = resLower.contains("new_tab_button") ||
                resLower.contains("new_tab_view") ||
                resLower.contains("toolbar_new_tab") ||
                labelLower == "new tab" ||
                labelLower.contains("create new tab") ||
                labelLower.contains("open new tab") ||
                labelLower.contains("new tab") ||
                labelLower.contains("కొత్త ట్యాబ్") ||
                labelLower.contains("नया टैब")
            isNewTab && (node.clickable || !node.clickableAncestorId.isNullOrBlank())
        }
    }

    fun findChromeTabSwitcherButton(nodes: List<ScreenNode>): ScreenNode? {
        return nodes.firstOrNull { node ->
            if (node.editable) return@firstOrNull false
            val resLower = node.resourceId.lowercase(Locale.ROOT)
            val labelLower = node.combinedLower
            resLower.contains("tab_switcher_button") ||
                resLower.contains("toggle_tab_switcher") ||
                labelLower.contains("switch or close tabs") ||
                Regex("\\b\\d+\\s+open\\s+tabs?\\b").containsMatchIn(labelLower)
        }
    }

    fun extractChromeTabCount(nodes: List<ScreenNode>): Int? {
        val btn = findChromeTabSwitcherButton(nodes) ?: return null
        val text = "${btn.text} ${btn.contentDescription}".trim()
        val match = Regex("(\\d+)").find(text) ?: return null
        return match.groupValues.getOrNull(1)?.toIntOrNull()?.takeIf { it >= 0 }
    }

    fun isChromeNewTabPage(nodes: List<ScreenNode>): Boolean {
        return nodes.any { node ->
            val resLower = node.resourceId.lowercase(Locale.ROOT)
            val labelLower = node.combinedLower
            resLower.contains("search_box_text") ||
                resLower.contains("ntp_") ||
                labelLower.contains("search or type web address") ||
                labelLower.contains("search or type url") ||
                labelLower == "new tab"
        }
    }

    fun verifyNewTabCreated(
        beforeCount: Int?,
        afterCount: Int?,
        beforeHasNewTabPage: Boolean,
        afterNodes: List<ScreenNode>,
        afterPkg: String,
    ): Boolean {
        if (afterPkg.isNotBlank() && afterPkg != InstalledAppsHelper.CHROME_PACKAGE) {
            return false
        }
        if (beforeCount != null && afterCount != null) {
            return afterCount > beforeCount
        }
        if (!beforeHasNewTabPage && isChromeNewTabPage(afterNodes)) {
            return true
        }
        return false
    }

    private fun normalizeTitle(raw: String): String =
        raw.lowercase(Locale.ROOT)
            .replace(Regex("[^\\p{L}\\p{N}\\s]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

    private fun tokenizeQuery(raw: String): List<String> =
        normalizeTitle(raw)
            .split(" ")
            .filter { it.length >= 2 && it !in QUERY_STOP_WORDS }
            .ifEmpty { normalizeTitle(raw).split(" ").filter { it.length >= 2 } }
}
