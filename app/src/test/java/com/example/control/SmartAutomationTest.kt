package com.example.control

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
class SmartAutomationTest {

    private fun buildNode(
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

    // Test A — Single YouTube search parsing & query preservation
    @Test
    fun `testA parses Telugu and English YouTube searches without translating titles`() {
        val te = SmartCommandParser.parse("యూట్యూబ్ ఓపెన్ చేసి మహర్షి సాంగ్స్ సెర్చ్ చేయి.")
        assertTrue(te is SmartScreenCommand.SearchMedia)
        val teSearch = te as SmartScreenCommand.SearchMedia
        assertEquals(SmartCommandParser.YOUTUBE_PACKAGE, teSearch.appPackage)
        assertEquals("మహర్షి సాంగ్స్", teSearch.query)
        assertFalse(teSearch.autoPlay)

        val en = SmartCommandParser.parse("Open YouTube and search for Mahesh Babu songs")
        assertTrue(en is SmartScreenCommand.SearchMedia)
        val enSearch = en as SmartScreenCommand.SearchMedia
        assertEquals(SmartCommandParser.YOUTUBE_PACKAGE, enSearch.appPackage)
        assertEquals("Mahesh Babu songs", enSearch.query)
        assertFalse(enSearch.autoPlay)

        val inApp = SmartCommandParser.parse("మహర్షి సినిమా పాటలు సెర్చ్ చేయి", SmartCommandParser.YOUTUBE_PACKAGE)
        assertTrue(inApp is SmartScreenCommand.SearchMedia)
        assertEquals("మహర్షి సినిమా పాటలు", (inApp as SmartScreenCommand.SearchMedia).query)
        assertFalse(inApp.autoPlay)

        val melody = SmartCommandParser.parse("తెలుగు మెలోడీ సాంగ్స్ సెర్చ్ చేయి.")
        assertTrue(melody is SmartScreenCommand.SearchMedia)
        assertEquals("తెలుగు మెలోడీ సాంగ్స్", (melody as SmartScreenCommand.SearchMedia).query)
        assertFalse(melody.autoPlay)
    }

    // Test B — Follow-up scroll commands stay local and never replay search
    @Test
    fun `testB follow up scroll commands route locally without repeating search`() {
        val tracker = ScreenContextTracker()
        tracker.updateAfterAction(
            currentPackage = SmartCommandParser.YOUTUBE_PACKAGE,
            screenState = ScreenState.SEARCH_RESULTS,
            lastCompletedAction = "search(మహర్షి సాంగ్స్)",
            lastSearchQuery = "మహర్షి సాంగ్స్",
            conversationLang = SupportedLang.TE,
        )

        val down = FastLocalCommandRouter.parse("కిందకి స్క్రోల్ చేయి.")
        assertEquals(FastLocalCommand.SwipeDirection(FastLocalCommand.SwipeDirection.Direction.UP), down)
        assertNull(SmartCommandParser.parse("కిందకి స్క్రోల్ చేయి.", SmartCommandParser.YOUTUBE_PACKAGE))

        val up = FastLocalCommandRouter.parse("పైకి స్క్రోల్ చేయి.")
        assertEquals(FastLocalCommand.SwipeDirection(FastLocalCommand.SwipeDirection.Direction.DOWN), up)
        assertNull(SmartCommandParser.parse("పైకి స్క్రోల్ చేయి.", SmartCommandParser.YOUTUBE_PACKAGE))

        assertEquals("మహర్షి సాంగ్స్", tracker.getSnapshot().lastSearchQuery)
    }

    // Test C — Ordinal and side-filtered screen element selection
    @Test
    fun `testC extracts 10 YouTube song cards skipping chrome and ads and selects fifth item accurately`() {
        val nodes = JSONArray()
        // Header/search chrome & filter chips (must be ignored)
        nodes.put(buildNode("hdr_back", 0, 40, 120, 150, desc = "Navigate up", resId = "com.google.android.youtube:id/toolbar_back"))
        nodes.put(buildNode("hdr_search", 140, 40, 820, 150, text = "Maharshi songs", resId = "com.google.android.youtube:id/search_query", editable = true))
        nodes.put(buildNode("chip_all", 20, 170, 200, 240, text = "All", resId = "com.google.android.youtube:id/chip"))

        // Sponsored ad card (must be ignored)
        nodes.put(buildNode("ad_card", 20, 260, 1060, 430, text = "Sponsored Best music app", resId = "com.google.android.youtube:id/ad_badge"))

        // 10 real song cards with duplicate child label sharing clickableAncestorId
        for (i in 1..10) {
            val top = 260 + i * 170
            val bottom = top + 140
            val cardId = "card_$i"
            nodes.put(buildNode(cardId, 20, top, 1060, bottom, text = "Maharshi Song $i - Official Lyrical"))
            nodes.put(buildNode("thumb_$i", 20, top, 360, bottom, desc = "Thumbnail $i", cls = "android.widget.ImageView", clickable = false, clickableAncestorId = cardId))
            nodes.put(buildNode("title_$i", 380, top + 10, 1040, top + 80, text = "Maharshi Song $i - Official Lyrical", clickable = false, clickableAncestorId = cardId))
        }

        // Bottom navigation chrome (must be ignored)
        nodes.put(buildNode("nav_home", 0, 2240, 270, 2380, text = "Home", resId = "com.google.android.youtube:id/pivot_bar"))
        nodes.put(buildNode("nav_shorts", 270, 2240, 540, 2380, text = "Shorts", resId = "com.google.android.youtube:id/pivot_bar"))

        val tree = JSONObject()
            .put("packageName", SmartCommandParser.YOUTUBE_PACKAGE)
            .put("screenWidth", 1080)
            .put("screenHeight", 2400)
            .put("nodes", nodes)

        val (_, dims, parsed) = ScreenElementAnalyzer.parseHierarchy(tree)
        val items = ScreenElementAnalyzer.extractResultItems(parsed, dims.first, dims.second, ScreenItemKind.SONG_VIDEO)

        assertEquals(10, items.size)
        assertEquals("card_5", items[4].clickTargetNodeId)
        assertEquals(5, items[4].position)
        assertTrue(items[4].title.contains("Song 5"))
        assertEquals("card_10", items.last().clickTargetNodeId)

        val fifthCmd = SmartCommandParser.parse("ఐదో పాట ఓపెన్ చేయి.") as SmartScreenCommand.SelectScreenItem
        assertEquals(5, fifthCmd.position)
        assertEquals(ScreenItemKind.SONG_VIDEO, fifthCmd.kind)
        assertFalse(fifthCmd.autoPlay)

        val firstImgCmd = SmartCommandParser.parse("మొదటి ఇమేజ్ ఓపెన్ చేయి.") as SmartScreenCommand.SelectScreenItem
        assertEquals(1, firstImgCmd.position)
        assertEquals(ScreenItemKind.IMAGE, firstImgCmd.kind)

        val fifthImgCmd = SmartCommandParser.parse("ఐదో ఇమేజ్ క్లిక్ చేయి.") as SmartScreenCommand.SelectScreenItem
        assertEquals(5, fifthImgCmd.position)
        assertEquals(ScreenItemKind.IMAGE, fifthImgCmd.kind)

        val thirdSongPlay = SmartCommandParser.parse("మూడో పాట ప్లే చేయి.") as SmartScreenCommand.SelectScreenItem
        assertEquals(3, thirdSongPlay.position)
        assertTrue(thirdSongPlay.autoPlay)

        val secondVideo = SmartCommandParser.parse("రెండో వీడియో ఓపెన్ చేయి.") as SmartScreenCommand.SelectScreenItem
        assertEquals(2, secondVideo.position)
        assertEquals(ScreenItemKind.SONG_VIDEO, secondVideo.kind)

        val lastRes = SmartCommandParser.parse("చివరి రిజల్ట్ సెలెక్ట్ చేయి.") as SmartScreenCommand.SelectScreenItem
        assertTrue(lastRes.isLast)
        assertNull(lastRes.position)

        val rightSecondBtn = SmartCommandParser.parse("కుడివైపు ఉన్న రెండో బటన్ క్లిక్ చేయి.") as SmartScreenCommand.SelectScreenItem
        assertEquals(2, rightSecondBtn.position)
        assertEquals(ScreenItemKind.BUTTON, rightSecondBtn.kind)
        assertEquals(SideFilter.RIGHT, rightSecondBtn.side)
    }

    // Test C2 — Right-side button counting
    @Test
    fun `testC counts buttons filtered by right side accurately`() {
        val nodes = listOf(
            ScreenNode("l1", "android.widget.Button", "Left 1", "", "", "", true, false, false, null, ScreenBounds(40, 600, 220, 700)),
            ScreenNode("r1", "android.widget.Button", "Share", "", "", "", true, false, false, null, ScreenBounds(700, 400, 960, 500)),
            ScreenNode("r2", "android.widget.Button", "Save", "", "", "", true, false, false, null, ScreenBounds(700, 700, 960, 800)),
        )
        val rightButtons = ScreenElementAnalyzer.extractResultItems(nodes, 1080, 2400, ScreenItemKind.BUTTON, SideFilter.RIGHT)
        assertEquals(2, rightButtons.size)
        assertEquals("r2", rightButtons[1].nodeId)
        assertEquals("Save", rightButtons[1].title)
    }

    // Test D — Song playback parsing, exact match, ambiguity detection, and play/pause detection
    @Test
    fun `testD parses song play requests and matches song titles honestly`() {
        val butta = SmartCommandParser.parse("Butta Bomma song play చేయి.") as SmartScreenCommand.SearchMedia
        assertTrue(butta.autoPlay)
        assertEquals("Butta Bomma song", butta.query)

        val maharshi = SmartCommandParser.parse("మహర్షి సినిమాలోని పాట ప్లే చేయి.") as SmartScreenCommand.SearchMedia
        assertTrue(maharshi.autoPlay)
        assertTrue(maharshi.query.contains("మహర్షి"))

        val srivalli = SmartCommandParser.parse("Srivalli song YouTubeలో ప్లే చేయి.") as SmartScreenCommand.SearchMedia
        assertTrue(srivalli.autoPlay)
        assertEquals(SmartCommandParser.YOUTUBE_PACKAGE, srivalli.appPackage)
        assertEquals("Srivalli song", srivalli.query)

        val followUpPlay = SmartCommandParser.parse("ఆ పాట ప్లే చేయి.")
        assertEquals(SmartScreenCommand.PlaySelectedMedia, followUpPlay)
        assertEquals(SmartScreenCommand.PlaySelectedMedia, SmartCommandParser.parse("play this song"))

        val items = listOf(
            VisibleResultItem(1, "n1", "n1", "Butta Bomma Full Video Song | Ala Vaikunthapurramuloo", "", "", ScreenBounds(0, 300, 1080, 500), ScreenItemKind.SONG_VIDEO),
            VisibleResultItem(2, "n2", "n2", "Samajavaragamana Official Lyrical", "", "", ScreenBounds(0, 520, 1080, 720), ScreenItemKind.SONG_VIDEO),
        )
        val best = ScreenElementAnalyzer.evaluateSongMatch(items, "Butta Bomma song")
        assertTrue(best is SongMatchEvaluation.BestMatch)
        assertEquals("n1", (best as SongMatchEvaluation.BestMatch).item.nodeId)

        val ambiguousItems = listOf(
            VisibleResultItem(1, "a1", "a1", "Chitti Story Cover A", "", "", ScreenBounds(0, 300, 1080, 500), ScreenItemKind.SONG_VIDEO),
            VisibleResultItem(2, "a2", "a2", "Chitti Story Cover B", "", "", ScreenBounds(0, 520, 1080, 720), ScreenItemKind.SONG_VIDEO),
        )
        val amb = ScreenElementAnalyzer.evaluateSongMatch(ambiguousItems, "Chitti Story")
        assertTrue(amb is SongMatchEvaluation.Ambiguous)

        val playerNodes = listOf(
            ScreenNode("play_btn", "android.widget.ImageButton", "", "Play video", "", "player_play_pause_button", true, false, false, null, ScreenBounds(480, 900, 600, 1020)),
        )
        assertNotNull(ScreenElementAnalyzer.findPlayButton(playerNodes))
        assertNull(ScreenElementAnalyzer.findPauseButton(playerNodes))
    }

    // Test E & F — Telugu vs English detection and response preservation
    @Test
    fun `testE and testF detect Telugu and English accurately and match response language`() {
        assertEquals(SupportedLang.TE, SpeechLanguageManager.detectLanguage("యూట్యూబ్ ఓపెన్ చేయి"))
        assertEquals(SupportedLang.TE, SpeechLanguageManager.detectLanguage("మహర్షి సినిమా పాటలు సెర్చ్ చేయి"))
        assertEquals(SupportedLang.TE, SpeechLanguageManager.detectLanguage("కిందకి స్క్రోల్ చేయి"))
        assertEquals(SupportedLang.TE, SpeechLanguageManager.detectLanguage("Butta Bomma song play చేయి."))
        // Neutral song title after Telugu turn preserves Telugu
        assertEquals(SupportedLang.TE, SpeechLanguageManager.detectLanguage("Butta Bomma", SupportedLang.TE))
        // Explicit English command switches cleanly to English
        assertEquals(SupportedLang.EN, SpeechLanguageManager.detectLanguage("Scroll down", SupportedLang.TE))

        assertTrue(SpeechLanguageManager.searchingFor(SupportedLang.TE, "మహర్షి పాటలు").contains("సెర్చ్ చేస్తున్నాను"))
        assertEquals("Scrolled down.", SpeechLanguageManager.scrolled(SupportedLang.EN, down = true))
        assertTrue(SpeechLanguageManager.scrolled(SupportedLang.TE, down = true).contains("కిందకి స్క్రోల్"))
        assertTrue(SpeechLanguageManager.repeatCommand(SupportedLang.TE).contains("మళ్లీ చెప్పండి"))
        assertTrue(SpeechLanguageManager.repeatCommand(SupportedLang.EN).contains("repeat"))
    }

    // Test G & H — Intentional repeat executes once per command; silence triggers zero extra actions
    @Test
    fun `testG and testH allow intentional repeated Scroll down and stay idle after completion`() = runTest {
        var completions = 0
        val controller = AgentController(
            scope = this,
            context = null,
            onCycleCompleted = { completions++ },
        )

        val first = controller.startGoal("Scroll down")
        assertNotNull(first)
        advanceUntilIdle()
        assertEquals(1, completions)
        assertEquals(CommandExecutionState.IDLE, controller.state.value.commandState)
        assertNull(controller.state.value.activeCommandId)

        // Advance time with silence — NO automatic re-execution
        advanceUntilIdle()
        assertEquals(1, completions)

        val second = controller.startGoal("Scroll down")
        assertNotNull(second)
        assertNotEquals(first, second)
        advanceUntilIdle()
        assertEquals(2, completions)
        assertEquals(CommandExecutionState.IDLE, controller.state.value.commandState)
        assertNull(controller.state.value.activeCommandId)

        // Compound commands are not prematurely downgraded
        assertNull(SmartCommandParser.parse("Scroll down and tap the first video"))
        assertNull(SmartCommandParser.parse("Open YouTube and scroll down"))
    }
}
