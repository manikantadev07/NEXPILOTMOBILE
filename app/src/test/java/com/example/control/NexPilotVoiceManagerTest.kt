package com.example.control

import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class NexPilotVoiceManagerTest {

    @Test
    fun `detectScriptLanguage identifies English and Indic scripts accurately`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = NexPilotVoiceManager(context)
        try {
            assertEquals("te", manager.detectScriptLanguage("వాట్సాప్ ఓపెన్ చేశాను."))
            assertEquals("hi", manager.detectScriptLanguage("यूट्यूब खोल दिया है।"))
            assertEquals("ta", manager.detectScriptLanguage("யூடியூப் திறக்கப்பட்டது."))
            assertEquals("kn", manager.detectScriptLanguage("ಸೆಟ್ಟಿಂಗ್ಸ್ ತೆರೆಯಲಾಗಿದೆ."))
            assertEquals("ml", manager.detectScriptLanguage("സെറ്റിംഗ്സ് തുറന്നു."))
            assertEquals("en", manager.detectScriptLanguage("How can I help you?"))
        } finally {
            manager.shutdown()
        }
    }

    @Test
    fun `ControlStateHolder tracks VoiceLoopState cleanly across lifecycle`() {
        ControlStateHolder.setServiceActive(true)
        assertEquals(VoiceLoopState.IDLE, ControlStateHolder.state.value.voiceLoopState)

        ControlStateHolder.setCursorSpeaking(true)
        assertEquals(VoiceLoopState.SPEAKING, ControlStateHolder.state.value.voiceLoopState)

        ControlStateHolder.setCursorSpeaking(false)
        ControlStateHolder.setHandsFreeListening(true)
        assertEquals(VoiceLoopState.LISTENING, ControlStateHolder.state.value.voiceLoopState)
        assertTrue(ControlStateHolder.state.value.isHandsFreeListening)

        ControlStateHolder.setAwaitingConfirmPrompt("Send message?")
        assertEquals(VoiceLoopState.AWAITING_APPROVAL, ControlStateHolder.state.value.voiceLoopState)

        ControlStateHolder.setServiceActive(false)
        assertEquals(VoiceLoopState.STOPPED, ControlStateHolder.state.value.voiceLoopState)
        assertFalse(ControlStateHolder.state.value.isHandsFreeListening)
        assertFalse(ControlStateHolder.state.value.hasMediaProjection)
    }

    @Test
    fun `pending onDone callback is preserved when subsequent speak before ready has null callback`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = NexPilotVoiceManager(context)
        try {
            var restartCount = 0
            manager.speak("Opening YouTube.") { restartCount++ }
            manager.speak("Still working.", null)

            val (queuedText, queuedDone) = manager.markReadyAndDrainPending()
            assertEquals("Still working.", queuedText)
            assertNotNull(queuedDone)
            queuedDone?.invoke()
            assertEquals(1, restartCount)

            val (afterText, afterDone) = manager.markReadyAndDrainPending()
            assertNull(afterText)
            assertNull(afterDone)
        } finally {
            manager.shutdown()
        }
    }

    @Test
    fun `completeUtterance resets speaking state and fires callback on main thread exactly once`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = NexPilotVoiceManager(context)
        ControlStateHolder.setServiceActive(true)
        try {
            var invocations = 0
            var ranOnMain = false
            ControlStateHolder.setCursorSpeaking(true)
            manager.registerActiveUtterance("utt-1") {
                invocations++
                ranOnMain = (Looper.myLooper() == Looper.getMainLooper())
                ControlStateHolder.setHandsFreeListening(true)
            }

            manager.completeUtterance("utt-1")
            // Duplicate completion (e.g., watchdog racing with onDone) must be idempotent.
            manager.completeUtterance("utt-1")
            shadowOf(Looper.getMainLooper()).idle()

            assertEquals(1, invocations)
            assertTrue(ranOnMain)
            assertFalse(ControlStateHolder.state.value.isCursorSpeaking)
            assertEquals(VoiceLoopState.LISTENING, ControlStateHolder.state.value.voiceLoopState)
        } finally {
            manager.shutdown()
            ControlStateHolder.setServiceActive(false)
        }
    }

    @Test
    fun `unexpected onStop restarts listening while explicit stop suppresses callback`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = NexPilotVoiceManager(context)
        ControlStateHolder.setServiceActive(true)
        try {
            var unexpectedRestart = 0
            ControlStateHolder.setCursorSpeaking(true)
            manager.registerActiveUtterance("utt-active") {
                unexpectedRestart++
                ControlStateHolder.setHandsFreeListening(true)
            }
            manager.handleUtteranceStopped("utt-active")
            shadowOf(Looper.getMainLooper()).idle()

            assertEquals(1, unexpectedRestart)
            assertFalse(ControlStateHolder.state.value.isCursorSpeaking)
            assertEquals(VoiceLoopState.LISTENING, ControlStateHolder.state.value.voiceLoopState)

            // Superseded utterance stopped after a new utterance replaces it must not fire old callback.
            var oldCallbackFired = 0
            var newCallbackFired = 0
            manager.registerActiveUtterance("utt-old") { oldCallbackFired++ }
            manager.registerActiveUtterance("utt-new") { newCallbackFired++ }
            manager.handleUtteranceStopped("utt-old")
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(0, oldCallbackFired)
            assertEquals(0, newCallbackFired)

            // Explicit stop() clears active state and suppresses callback.
            manager.stop()
            manager.handleUtteranceStopped("utt-new")
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(0, newCallbackFired)
            assertFalse(ControlStateHolder.state.value.isCursorSpeaking)
        } finally {
            manager.shutdown()
            ControlStateHolder.setServiceActive(false)
        }
    }

    @Test
    fun `registerActiveUtterance with null callback preserves previous active callback`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = NexPilotVoiceManager(context)
        try {
            var restartCount = 0
            manager.registerActiveUtterance("utt-1") { restartCount++ }
            manager.registerActiveUtterance("utt-2", null)

            manager.completeUtterance("utt-1")
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(0, restartCount)

            manager.completeUtterance("utt-2")
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(1, restartCount)
        } finally {
            manager.shutdown()
        }
    }

    @Test
    fun `watchdog timeout completes stalled utterance and invokes callback once`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = NexPilotVoiceManager(context)
        ControlStateHolder.setServiceActive(true)
        try {
            var callbackCount = 0
            ControlStateHolder.setCursorSpeaking(true)
            manager.registerActiveUtterance("utt-watchdog") {
                callbackCount++
                ControlStateHolder.setHandsFreeListening(true)
            }
            manager.scheduleWatchdog("utt-watchdog", 4_500L)

            shadowOf(Looper.getMainLooper()).idleFor(4_500L, TimeUnit.MILLISECONDS)
            assertEquals(1, callbackCount)
            assertFalse(ControlStateHolder.state.value.isCursorSpeaking)
            assertEquals(VoiceLoopState.LISTENING, ControlStateHolder.state.value.voiceLoopState)

            // Late onDone after watchdog must not double-invoke.
            manager.completeUtterance("utt-watchdog")
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(1, callbackCount)
        } finally {
            manager.shutdown()
            ControlStateHolder.setServiceActive(false)
        }
    }

    @Test
    fun `blank or stripped speech and init failure still invoke callback without stalling`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = NexPilotVoiceManager(context)
        try {
            var blankCount = 0
            manager.speak("   gemini 429   ") { blankCount++ }
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(1, blankCount)

            var queuedInitFailCount = 0
            manager.speak("Hello there.") { queuedInitFailCount++ }
            manager.markInitFailed()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(1, queuedInitFailCount)

            var postFailCount = 0
            manager.speak("Are you still there?") { postFailCount++ }
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(1, postFailCount)
        } finally {
            manager.shutdown()
        }
    }

    @Test
    fun `splitLanguageSegments separates Telugu, English, and mixed replies accurately`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = NexPilotVoiceManager(context)
        try {
            assertEquals("te-IN-Chirp3-HD-Charon", NexPilotVoiceManager.TELUGU_CHIRP3_VOICE)
            assertEquals("en-IN-Chirp3-HD-Charon", NexPilotVoiceManager.ENGLISH_CHIRP3_VOICE)

            val teOnly = manager.splitLanguageSegments("కిందకి స్క్రోల్ చేశాను.")
            assertEquals(1, teOnly.size)
            assertEquals("te", teOnly[0].lang)

            val enOnly = manager.splitLanguageSegments("Opened YouTube. Anything else?")
            assertEquals(1, enOnly.size)
            assertEquals("en", enOnly[0].lang)

            val mixed = manager.splitLanguageSegments("Butta Bomma పాట ప్లే చేస్తున్నాను.")
            assertEquals(2, mixed.size)
            assertEquals("en", mixed[0].lang)
            assertEquals("Butta Bomma", mixed[0].text)
            assertEquals("te", mixed[1].lang)
            assertTrue(mixed[1].text.contains("పాట"))

            val alternating = manager.splitLanguageSegments("YouTube లో Telugu songs వెతుకుతున్నాను.")
            assertEquals(4, alternating.size)
            assertEquals(listOf("en", "te", "en", "te"), alternating.map { it.lang })
        } finally {
            manager.shutdown()
        }
    }
}
