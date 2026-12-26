package com.example.control

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class VoiceAndWorkflowUpgradeTest {

    @Test
    fun `voice activity gate distinguishes quiet silence from sustained speech and raises thresholds during media`() {
        val gate = VoiceActivityGate()

        // Quiet single spike should not trigger speech
        val (firstSpike, amp1) = gate.onRmsSample(rmsdB = 4.0f, isMediaPlaying = false, nowMs = 1_000L)
        assertFalse(firstSpike)
        assertEquals(0f, amp1, 0.001f)

        // Second consecutive quiet-mode voice frame triggers SPEECH_DETECTED
        val (secondFrame, amp2) = gate.onRmsSample(rmsdB = 4.5f, isMediaPlaying = false, nowMs = 1_100L)
        assertTrue(secondFrame)
        assertTrue(amp2 > 0f)

        // Releases back to silent after silenceReleaseMs
        val (released, ampReleased) = gate.onRmsSample(rmsdB = 0.5f, isMediaPlaying = false, nowMs = 2_000L)
        assertFalse(released)
        assertEquals(0f, ampReleased, 0.001f)

        // During media playback, 4.5 dB stays ignored and requires >= 4 frames above media threshold (5.4 dB)
        gate.reset()
        repeat(4) { i ->
            val (mediaLow, _) = gate.onRmsSample(rmsdB = 4.5f, isMediaPlaying = true, nowMs = 3_000L + i * 100L)
            assertFalse(mediaLow)
        }
        repeat(3) { i ->
            val (mediaEarly, _) = gate.onRmsSample(rmsdB = 7.0f, isMediaPlaying = true, nowMs = 3_500L + i * 100L)
            assertFalse(mediaEarly)
        }
        val (mediaConfirmed, mediaAmp) = gate.onRmsSample(rmsdB = 7.0f, isMediaPlaying = true, nowMs = 3_900L)
        assertTrue(mediaConfirmed)
        assertTrue(mediaAmp > 0f)
    }

    @Test
    fun `voice activity gate applies progressive restart backoff and rejects media filler noise`() {
        val gate = VoiceActivityGate()

        val q1 = gate.quietRestartDelayMs(1, isMediaPlaying = false)
        val q2 = gate.quietRestartDelayMs(2, isMediaPlaying = false)
        val q3 = gate.quietRestartDelayMs(3, isMediaPlaying = false)
        val q4 = gate.quietRestartDelayMs(5, isMediaPlaying = false)
        assertTrue(q1 >= 1_800L)
        assertTrue(q2 > q1 && q3 > q2 && q4 > q3)

        val m1 = gate.quietRestartDelayMs(1, isMediaPlaying = true)
        assertTrue(m1 > q1)

        assertTrue(gate.minConfidenceThreshold(isMediaPlaying = true) > gate.minConfidenceThreshold(isMediaPlaying = false))
        assertTrue(gate.shouldIgnoreDuringMedia("hmm", confidence = 0.85f, isMediaPlaying = true))
        assertTrue(gate.shouldIgnoreDuringMedia("open youtube", confidence = 0.40f, isMediaPlaying = true))
        assertFalse(gate.shouldIgnoreDuringMedia("open youtube", confidence = 0.80f, isMediaPlaying = true))
        assertFalse(gate.shouldIgnoreDuringMedia("hmm", confidence = 0.40f, isMediaPlaying = false))
    }

    @Test
    fun `vn edit planner builds cinematic birthday and telugu caption plans while preserving originals`() {
        val cinematic = VnEditPlanner.buildPlan("Edit this video in cinematic 16:9 and trim first 5 seconds", sourceDurationMs = 30_000L)
        assertEquals(VnEditStyle.CINEMATIC, cinematic.style)
        assertEquals("16:9", cinematic.aspectRatio)
        assertEquals(5_000L, cinematic.trimStartMs)
        assertTrue(cinematic.preserveOriginalMedia)
        assertTrue(cinematic.exportAsNewFile)
        assertTrue(cinematic.steps.isNotEmpty())

        val birthday = VnEditPlanner.buildPlan("ఈ ఫోటోను మంచి birthday video లాగా మార్చు")
        assertEquals(VnEditStyle.BIRTHDAY, birthday.style)
        assertEquals("9:16", birthday.aspectRatio)
        assertTrue(birthday.preserveOriginalMedia)
        assertTrue(birthday.exportAsNewFile)
        val birthdayTeLines = VnEditPlanner.buildCaptionLinesForStyle(birthday, SupportedLang.TE)
        assertTrue(birthdayTeLines.isNotEmpty())
        assertTrue(birthdayTeLines.first().any { it in '\u0C00'..'\u0C7F' })

        val captions = VnEditPlanner.buildPlan("ఈ వీడియోకి Telugu captions యాడ్ చేయి మ్యూట్ చేసి")
        assertTrue(captions.addTeluguCaptions)
        assertTrue(captions.removeAudio)
    }

    @Test
    fun `router parses login assist vn workflows conditional installs and intent priority`() {
        val loginTe = FastLocalCommandRouter.parse("ఈ యాప్‌లో లాగిన్ అవ్వు")
        assertTrue(loginTe is FastLocalCommand.LoginAssist)

        val loginEn = FastLocalCommandRouter.parse("Login to Instagram")
        assertTrue(loginEn is FastLocalCommand.LoginAssist)
        assertEquals("Instagram", (loginEn as FastLocalCommand.LoginAssist).appLabel)
        assertEquals("com.instagram.android", loginEn.packageName)

        val loginHi = FastLocalCommandRouter.parse("YouTube में लॉगिन करो")
        assertTrue(loginHi is FastLocalCommand.LoginAssist)
        assertEquals("YouTube", (loginHi as FastLocalCommand.LoginAssist).appLabel)

        val vnTe = FastLocalCommandRouter.parse("VN యాప్ ఇన్‌స్టాల్ చేసి ఈ వీడియోని ఎడిట్ చేయి")
        assertTrue(vnTe is FastLocalCommand.VnEditWorkflow)
        assertTrue((vnTe as FastLocalCommand.VnEditWorkflow).checkInstallFirst)

        val birthdayTe = FastLocalCommandRouter.parse("ఈ ఫోటోను మంచి birthday video లాగా మార్చు")
        assertTrue(birthdayTe is FastLocalCommand.VnEditWorkflow)
        assertEquals(VnEditStyle.BIRTHDAY, (birthdayTe as FastLocalCommand.VnEditWorkflow).plan.style)

        val cinematicTe = FastLocalCommandRouter.parse("ఈ వీడియోను cinematic గా ఎడిట్ చేయి")
        assertTrue(cinematicTe is FastLocalCommand.VnEditWorkflow)
        assertEquals(VnEditStyle.CINEMATIC, (cinematicTe as FastLocalCommand.VnEditWorkflow).plan.style)

        val captionsTe = FastLocalCommandRouter.parse("ఈ వీడియోకి Telugu captions యాడ్ చేయి")
        assertTrue(captionsTe is FastLocalCommand.VnEditWorkflow)
        assertTrue((captionsTe as FastLocalCommand.VnEditWorkflow).plan.addTeluguCaptions)

        val conditionalInstall = FastLocalCommandRouter.parse("నా ఫోన్లో YouTube లేకపోతే Install చేయి")
        assertTrue(conditionalInstall is FastLocalCommand.InstallApp)
        assertTrue((conditionalInstall as FastLocalCommand.InstallApp).targetAppName.contains("youtube", ignoreCase = true))

        val p1Frame = FastLocalCommandRouter.parseIntent("Scroll down")
        assertEquals(CommandPriority.P1_INSTANT_LOCAL, p1Frame.priority)
        assertEquals("SCROLL_UP", p1Frame.actionType)

        val p2Frame = FastLocalCommandRouter.parseIntent("Open YouTube and search for Telugu songs")
        assertEquals(CommandPriority.P2_CONTEXT_AWARE, p2Frame.priority)
        assertEquals("SEARCH_MEDIA", p2Frame.actionType)
        assertNotNull(p2Frame.localCommand)

        val p3Frame = FastLocalCommandRouter.parseIntent("Open WhatsApp and reply politely to the latest message")
        assertEquals(CommandPriority.P3_AI_ASSISTED, p3Frame.priority)
        assertNotNull(p3Frame.localCommand)
    }

    @Test
    fun `sensitive action guard detects login screens without falsely flagging normal feeds`() {
        val loginTree = JSONObject().put(
            "nodes",
            JSONArray()
                .put(JSONObject().put("text", "Sign in").put("editable", false))
                .put(JSONObject().put("hint", "Password").put("password", true).put("editable", true)),
        )
        assertTrue(SensitiveActionGuard.isLoginScreen(loginTree))

        val feedTree = JSONObject().put(
            "nodes",
            JSONArray()
                .put(JSONObject().put("text", "Trending Videos").put("editable", false))
                .put(JSONObject().put("text", "Subscribe").put("editable", false)),
        )
        assertFalse(SensitiveActionGuard.isLoginScreen(feedTree))
    }

    @Test
    fun `speech language manager detects bengali and marathi and localizes new responses`() {
        assertEquals(SupportedLang.BN, SpeechLanguageManager.detectLanguage("বাংলা অ্যাপ খুলুন"))
        assertEquals(SupportedLang.MR, SpeechLanguageManager.detectLanguage("यूट्यूब उघडा करा"))

        assertTrue(SpeechLanguageManager.installPendingStore(SupportedLang.BN, "VN").contains("Play Store"))
        assertTrue(SpeechLanguageManager.installVerifiedLaunched(SupportedLang.MR, "VN").contains("VN"))
        assertTrue(SpeechLanguageManager.loginSecureHandoff(SupportedLang.TE, "Instagram").contains("OTP"))
        assertTrue(SpeechLanguageManager.vnPlanReady(SupportedLang.TE, "Cinematic", openedVn = true).contains("VN"))
    }

    @Test
    fun `control state holder keeps listening static until speech activity is detected`() {
        ControlStateHolder.setServiceActive(true)
        ControlStateHolder.setCursorSpeaking(false)
        ControlStateHolder.setVoiceLoopState(VoiceLoopState.LISTENING)

        val silent = ControlStateHolder.state.value
        assertEquals(VoiceLoopState.LISTENING, silent.voiceLoopState)
        assertEquals(0f, silent.speechAmplitude, 0.001f)

        ControlStateHolder.updateSpeechActivity(detected = true, amplitude = 0.62f)
        val active = ControlStateHolder.state.value
        assertEquals(VoiceLoopState.SPEECH_DETECTED, active.voiceLoopState)
        assertEquals(0.62f, active.speechAmplitude, 0.001f)

        // Transitioning to EXECUTING resets amplitude cleanly
        ControlStateHolder.setVoiceLoopState(VoiceLoopState.EXECUTING)
        val executing = ControlStateHolder.state.value
        assertEquals(VoiceLoopState.EXECUTING, executing.voiceLoopState)
        assertEquals(0f, executing.speechAmplitude, 0.001f)

        ControlStateHolder.setVoiceLoopState(VoiceLoopState.COMPLETED)
        assertEquals(VoiceLoopState.COMPLETED, ControlStateHolder.state.value.voiceLoopState)
        ControlStateHolder.setServiceActive(false)
    }
}
