package com.example.control

import com.example.service.NexPilotAccessibilityService
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ScrollAndYouTubePlaybackTest {

    private fun jsonNode(
        id: String,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        text: String = "",
        desc: String = "",
        resId: String = "",
        cls: String = "android.view.ViewGroup",
        clickable: Boolean = true,
        editable: Boolean = false,
        clickableAncestorId: String? = null,
    ): JSONObject = JSONObject().apply {
        put("node_id", id)
        put("class", cls)
        if (text.isNotEmpty()) put("text", text)
        if (desc.isNotEmpty()) put("contentDescription", desc)
        if (resId.isNotEmpty()) put("resourceId", resId)
        put("clickable", clickable)
        put("editable", editable)
        put("scrollable", false)
        if (!clickableAncestorId.isNullOrBlank()) put("clickableAncestorId", clickableAncestorId)
        put("bounds", JSONObject().apply {
            put("left", left)
            put("top", top)
            put("right", right)
            put("bottom", bottom)
        })
    }

    // Scenario 1, 2, 3 — Single scroll, silence = no repeat, intentional repeat = second scroll, small scroll gesture
    @Test
    fun `scroll commands distinguish full vs small scroll and execute once per commandId`() = runTest {
        val fullTe = FastLocalCommandRouter.parse("కిందకి స్క్రోల్ చేయి.")
        assertEquals(FastLocalCommand.SwipeDirection(FastLocalCommand.SwipeDirection.Direction.UP, isSmall = false), fullTe)

        val smallEn = FastLocalCommandRouter.parse("scroll a little down")
        assertEquals(FastLocalCommand.SwipeDirection(FastLocalCommand.SwipeDirection.Direction.UP, isSmall = true), smallEn)

        val smallEnAfter = FastLocalCommandRouter.parse("scroll down a little")
        assertEquals(FastLocalCommand.SwipeDirection(FastLocalCommand.SwipeDirection.Direction.UP, isSmall = true), smallEnAfter)

        val smallTe = FastLocalCommandRouter.parse("కొంచెం కిందకి స్క్రోల్ చేయి")
        assertEquals(FastLocalCommand.SwipeDirection(FastLocalCommand.SwipeDirection.Direction.UP, isSmall = true), smallTe)

        val smallUpHi = FastLocalCommandRouter.parse("थोड़ा ऊपर स्क्रॉल करो")
        assertEquals(FastLocalCommand.SwipeDirection(FastLocalCommand.SwipeDirection.Direction.DOWN, isSmall = true), smallUpHi)

        // Action guard blocks a second scroll inside the same commandId
        val guard = ActionExecutionGuard()
        assertTrue(
            guard.tryStartAction(
                commandId = "scroll-cmd-1",
                actionId = "scroll-cmd-1:scroll_down",
                idempotency = ActionIdempotencyClass.NON_IDEMPOTENT,
                nonIdempotentKey = "gesture:scroll_down",
            )
        )
        guard.markActionStatus("scroll-cmd-1", "scroll-cmd-1:scroll_down", ActionExecutionStatus.SUCCEEDED)
        assertFalse(
            guard.tryStartAction(
                commandId = "scroll-cmd-1",
                actionId = "scroll-cmd-1:scroll_down_repeat",
                idempotency = ActionIdempotencyClass.NON_IDEMPOTENT,
                nonIdempotentKey = "gesture:scroll_down",
            )
        )
        // Intentional new commandId executes cleanly once
        assertTrue(
            guard.tryStartAction(
                commandId = "scroll-cmd-2",
                actionId = "scroll-cmd-2:scroll_down",
                idempotency = ActionIdempotencyClass.NON_IDEMPOTENT,
                nonIdempotentKey = "gesture:scroll_down",
            )
        )

        // AgentController lifecycle: 1 command -> 1 completion, silence -> still 1, new command -> 2
        var completions = 0
        val controller = AgentController(scope = this, context = null, onCycleCompleted = { completions++ })

        assertTrue(controller.isSingleScrollIntent("కిందకి స్క్రోల్ చేయి"))
        assertTrue(controller.isSingleScrollIntent("scroll a little down"))
        assertFalse(controller.isSingleScrollIntent("scroll down and open first video"))

        val firstId = controller.startGoal("కిందకి స్క్రోల్ చేయి", recognitionSessionId = 201L)
        assertNotNull(firstId)
        advanceUntilIdle()
        assertEquals(1, completions)
        assertEquals(CommandExecutionState.IDLE, controller.state.value.commandState)

        // Silence — no extra scroll runs
        advanceUntilIdle()
        assertEquals(1, completions)

        // Intentional repeat with a new session ID -> 1 additional scroll
        val secondId = controller.startGoal("కిందకి స్క్రోల్ చేయి", recognitionSessionId = 202L)
        assertNotNull(secondId)
        assertNotEquals(firstId, secondId)
        advanceUntilIdle()
        assertEquals(2, completions)
    }

    // Scenario 4 — Maharshi songs search parses once with autoPlay=false and guard blocks duplicate search
    @Test
    fun `maharshi songs search parses once and non-idempotent guard prevents duplicate search`() {
        val en = SmartCommandParser.parse("Search Maharshi songs", SmartCommandParser.YOUTUBE_PACKAGE)
        assertTrue(en is SmartScreenCommand.SearchMedia)
        val enSearch = en as SmartScreenCommand.SearchMedia
        assertEquals(SmartCommandParser.YOUTUBE_PACKAGE, enSearch.appPackage)
        assertEquals("Maharshi songs", enSearch.query)
        assertFalse(enSearch.autoPlay)

        val te = SmartCommandParser.parse("మహర్షి సాంగ్స్ సెర్చ్ చేయి.", SmartCommandParser.YOUTUBE_PACKAGE)
        assertTrue(te is SmartScreenCommand.SearchMedia)
        assertEquals("మహర్షి సాంగ్స్", (te as SmartScreenCommand.SearchMedia).query)
        assertFalse(te.autoPlay)

        val guard = ActionExecutionGuard()
        assertTrue(guard.tryStartAction("cmd-s1", "cmd-s1:youtube_search", ActionIdempotencyClass.NON_IDEMPOTENT, "youtube:search"))
        guard.markActionStatus("cmd-s1", "cmd-s1:youtube_search", ActionExecutionStatus.SUCCEEDED)
        assertFalse(guard.tryStartAction("cmd-s1", "cmd-s1:youtube_search_2", ActionIdempotencyClass.NON_IDEMPOTENT, "youtube:search"))
    }

    // Scenario 5 — All requested Telugu & English song selection commands parse cleanly without searching literally
    @Test
    fun `first, visible, and fifth song commands parse as screen selection without auto-scroll on first or visible`() {
        val firstTe = SmartCommandParser.parse("మొదటి పాట ప్లే చేయి.", SmartCommandParser.YOUTUBE_PACKAGE)
        assertTrue("Expected SelectScreenItem, got $firstTe", firstTe is SmartScreenCommand.SelectScreenItem)
        firstTe as SmartScreenCommand.SelectScreenItem
        assertEquals(1, firstTe.position)
        assertTrue(firstTe.autoPlay)
        assertFalse(firstTe.allowScroll)

        val visibleTe = SmartCommandParser.parse("కనిపిస్తున్న పాట ప్లే చేయి.", SmartCommandParser.YOUTUBE_PACKAGE)
        assertTrue("Expected SelectScreenItem, got $visibleTe", visibleTe is SmartScreenCommand.SelectScreenItem)
        visibleTe as SmartScreenCommand.SelectScreenItem
        assertEquals(1, visibleTe.position)
        assertTrue(visibleTe.autoPlay)
        assertFalse(visibleTe.allowScroll)

        val fifthTe = SmartCommandParser.parse("ఐదో పాట ఓపెన్ చేయి.", SmartCommandParser.YOUTUBE_PACKAGE)
        assertTrue("Expected SelectScreenItem, got $fifthTe", fifthTe is SmartScreenCommand.SelectScreenItem)
        fifthTe as SmartScreenCommand.SelectScreenItem
        assertEquals(5, fifthTe.position)
        assertFalse(fifthTe.autoPlay)
        assertTrue(fifthTe.allowScroll)

        val firstEn = SmartCommandParser.parse("Play the first song.", SmartCommandParser.YOUTUBE_PACKAGE)
        assertTrue("Expected SelectScreenItem, got $firstEn", firstEn is SmartScreenCommand.SelectScreenItem)
        firstEn as SmartScreenCommand.SelectScreenItem
        assertEquals(1, firstEn.position)
        assertTrue(firstEn.autoPlay)
        assertFalse(firstEn.allowScroll)

        val visibleEn = SmartCommandParser.parse("Play the visible video.", SmartCommandParser.YOUTUBE_PACKAGE)
        assertTrue("Expected SelectScreenItem, got $visibleEn", visibleEn is SmartScreenCommand.SelectScreenItem)
        visibleEn as SmartScreenCommand.SelectScreenItem
        assertEquals(1, visibleEn.position)
        assertTrue(visibleEn.autoPlay)
        assertFalse(visibleEn.allowScroll)
    }

    // Scenario 6 — YouTube result extraction skips child-labeled sponsored ads & duration badges; verifies playback indicators
    @Test
    fun `youtube hierarchy skips child-labeled ads and durations and detects playback state accurately`() {
        val nodes = JSONArray().apply {
            // Outer ad card WITHOUT "sponsored" in its own label, only on a child badge
            put(jsonNode("ad_outer", 0, 280, 1080, 620, desc = "Great Music App Deal - Install"))
            put(jsonNode("ad_child", 30, 560, 220, 600, text = "Sponsored", resId = "com.google.android.youtube:id/ad_badge", clickable = false, clickableAncestorId = "ad_outer"))

            // Duration-only badge that must not become a song result
            put(jsonNode("dur_only", 820, 740, 1000, 820, text = "4:12", clickable = true))

            // Real first song container with title in contentDescription
            put(jsonNode("song_1", 0, 650, 1080, 960, desc = "Choti Choti Baatein Video Song | Maharshi | Mahesh Babu | 4 minutes 12 seconds"))
            put(jsonNode("song_1_title", 20, 850, 960, 930, text = "Choti Choti Baatein Video Song", clickable = false, clickableAncestorId = "song_1"))

            // Real second song
            put(jsonNode("song_2", 0, 980, 1080, 1290, desc = "Everest Anchuna Video Song | Maharshi | 4 minutes 5 seconds"))
        }
        val tree = JSONObject()
            .put("packageName", SmartCommandParser.YOUTUBE_PACKAGE)
            .put("screenWidth", 1080)
            .put("screenHeight", 2400)
            .put("nodes", nodes)

        val (_, dims, parsed) = ScreenElementAnalyzer.parseHierarchy(tree)
        val items = ScreenElementAnalyzer.extractResultItems(parsed, dims.first, dims.second, ScreenItemKind.SONG_VIDEO)
        assertEquals(2, items.size)
        assertEquals("song_1", items[0].clickTargetNodeId)
        assertTrue(items[0].title.contains("Choti Choti Baatein"))
        assertEquals("song_2", items[1].clickTargetNodeId)

        // Watch page and playback indicator checks
        val watchNodes = listOf(
            ScreenNode("pause_btn", "android.widget.ImageView", "", "Pause video", "", "com.google.android.youtube:id/player_control_play_pause_replay_button", true, false, false, null, ScreenBounds(480, 400, 600, 520)),
            ScreenNode("time_bar", "android.widget.TextView", "0:03", "", "", "com.google.android.youtube:id/time_bar_current_time", false, false, false, null, ScreenBounds(40, 700, 120, 740)),
        )
        assertTrue(ScreenElementAnalyzer.isYouTubeWatchPage(watchNodes))
        assertNotNull(ScreenElementAnalyzer.findPauseButton(watchNodes))
        assertEquals(3, ScreenElementAnalyzer.extractPlaybackTimeSeconds(watchNodes))

        // Localized messages exist for unchanged scroll & unreadable YouTube hierarchy
        assertTrue(SpeechLanguageManager.scrollNoChange(SupportedLang.EN, down = true).isNotBlank())
        assertTrue(SpeechLanguageManager.scrollNoChange(SupportedLang.TE, down = true).isNotBlank())
        assertTrue(SpeechLanguageManager.youtubeResultsUnreadable(SupportedLang.EN).isNotBlank())
        assertTrue(SpeechLanguageManager.youtubeResultsUnreadable(SupportedLang.TE).isNotBlank())
    }

    // Scenario 7 — Stale accessibility events and duplicate recognition callbacks never replay a previous action
    @Test
    fun `passive accessibility service never restarts commands and guard rejects duplicate callbacks`() {
        val service = NexPilotAccessibilityService()
        assertEquals(0L, service.lastAccessibilityEventMs)
        service.onAccessibilityEvent(null)
        assertTrue(service.lastAccessibilityEventMs > 0L)
        assertNull(NexPilotAccessibilityService.instance)

        val sessionGuard = SpeechSessionGuard()
        val s1 = sessionGuard.beginSession()
        assertTrue(sessionGuard.tryAcceptFinalResult(s1))
        assertFalse(sessionGuard.tryAcceptFinalResult(s1))
        assertTrue(sessionGuard.shouldIgnoreError(s1))
        assertFalse(sessionGuard.shouldExecutePartial())
    }
}
