package com.example.control

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import android.util.Base64
import com.example.data.CloudTtsAudioSegment
import com.example.data.TtsSegmentRequest
import com.example.data.UserPreferencesStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class SpeechLanguageSegment(
    val lang: String,
    val text: String,
)

/**
 * Enforces consistent per-language voice selection across Telugu (`te-IN-Chirp3-HD-Charon`),
 * Indian English (`en-IN-Chirp3-HD-Charon`), Hindi, Tamil, Kannada, and Malayalam replies.
 * Uses server-side Google Cloud TTS when available and falls back seamlessly to the best
 * local Android TTS voice with mixed-language segment switching. Guarantees [onDone] runs
 * once on the Main thread (with an internal watchdog fallback) so hands-free listening never stalls.
 */
class NexPilotVoiceManager(
    context: Context,
    private val cloudTtsSynthesizer: (suspend (List<TtsSegmentRequest>) -> List<CloudTtsAudioSegment>?)? = null,
) {

    private val appContext = context.applicationContext
    private val prefsStore = UserPreferencesStore(appContext)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val utteranceCallbacks = ConcurrentHashMap<String, () -> Unit>()
    private val lockedVoicesByLang = ConcurrentHashMap<String, Voice>()
    private val tempAudioFiles = mutableListOf<File>()

    private val mediaSpeechAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    private val stateLock = Any()

    @Volatile
    private var isReady = false

    @Volatile
    private var initFailed = false

    @Volatile
    private var released = false

    @Volatile
    private var primaryVoice: Voice? = null

    private var pendingUtterance: String? = null
    private var pendingOnDone: (() -> Unit)? = null

    @Volatile
    private var activeUtteranceId: String? = null

    @Volatile
    private var watchdogRunnable: Runnable? = null

    @Volatile
    private var cloudTtsCooldownUntilMs: Long = 0L

    private var activeMediaPlayer: MediaPlayer? = null
    private var tts: TextToSpeech? = null

    init {
        tts = TextToSpeech(appContext) { status ->
            if (released) return@TextToSpeech
            if (status != TextToSpeech.SUCCESS) {
                markInitFailed()
                return@TextToSpeech
            }
            val engine = tts ?: return@TextToSpeech
            runCatching {
                engine.setAudioAttributes(mediaSpeechAttributes)
                engine.setPitch(FIXED_PITCH)
                engine.setSpeechRate(FIXED_SPEECH_RATE)
                engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {
                        if (activeUtteranceId == utteranceId) {
                            ControlStateHolder.setCursorSpeaking(true)
                        }
                    }

                    override fun onDone(utteranceId: String?) {
                        completeUtterance(utteranceId)
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        completeUtterance(utteranceId)
                    }

                    override fun onError(utteranceId: String?, errorCode: Int) {
                        completeUtterance(utteranceId)
                    }

                    override fun onStop(utteranceId: String?, interrupted: Boolean) {
                        handleUtteranceStopped(utteranceId)
                    }
                })
            }
            scope.launch {
                lockConsistentVoices(engine)
                val (queued, queuedDone) = markReadyAndDrainPending()
                if (!queued.isNullOrBlank()) {
                    speakNow(queued, queuedDone)
                } else if (queuedDone != null && !released) {
                    mainHandler.post { queuedDone.invoke() }
                }
            }
        }
    }

    internal fun markInitFailed() {
        val cb: (() -> Unit)?
        synchronized(stateLock) {
            initFailed = true
            cb = pendingOnDone
            pendingUtterance = null
            pendingOnDone = null
        }
        ControlStateHolder.setCursorSpeaking(false)
        if (cb != null && !released) {
            mainHandler.post { cb.invoke() }
        }
    }

    internal fun markReadyAndDrainPending(): Pair<String?, (() -> Unit)?> {
        return synchronized(stateLock) {
            isReady = true
            val queued = pendingUtterance
            val queuedDone = pendingOnDone
            pendingUtterance = null
            pendingOnDone = null
            queued to queuedDone
        }
    }

    internal fun handleUtteranceStopped(utteranceId: String?) {
        if (utteranceId == null) return
        val isActive = synchronized(stateLock) { activeUtteranceId == utteranceId }
        if (isActive) {
            // Unexpected external/audio-focus stop while utterance was still active:
            // complete it so the hands-free SpeechRecognizer loop restarts instead of stalling.
            completeUtterance(utteranceId)
        } else {
            // Stopped intentionally via stop()/shutdown() or superseded by a newer QUEUE_FLUSH utterance.
            utteranceCallbacks.remove(utteranceId)
        }
    }

    internal fun completeUtterance(utteranceId: String?) {
        val shouldClearSpeaking: Boolean
        synchronized(stateLock) {
            if (activeUtteranceId == utteranceId) {
                activeUtteranceId = null
                shouldClearSpeaking = true
                cancelWatchdogLocked()
            } else {
                shouldClearSpeaking = false
            }
        }
        if (shouldClearSpeaking) {
            ControlStateHolder.setCursorSpeaking(false)
        }
        val callback = if (utteranceId != null) utteranceCallbacks.remove(utteranceId) else null
        if (callback != null && !released) {
            mainHandler.post { callback.invoke() }
        }
    }

    private fun cancelWatchdog() {
        synchronized(stateLock) {
            cancelWatchdogLocked()
        }
    }

    private fun cancelWatchdogLocked() {
        watchdogRunnable?.let { mainHandler.removeCallbacks(it) }
        watchdogRunnable = null
    }

    private suspend fun lockConsistentVoices(engine: TextToSpeech) {
        val available = runCatching { engine.voices?.toList().orEmpty() }.getOrDefault(emptyList())
        if (available.isEmpty()) return

        val prefs = runCatching { prefsStore.getSnapshot() }.getOrNull()
        val savedMap = prefs?.lockedVoiceLocaleMap.orEmpty()

        val savedPrimary = (savedMap["en"] ?: prefs?.lockedVoiceName)?.let { name ->
            available.firstOrNull { it.name == name }
        }
        val chosenPrimary = savedPrimary ?: selectBestLocalVoice(
            voices = available,
            preferredLocales = listOf(Locale("en", "IN"), Locale.US, Locale.UK, Locale.ENGLISH),
        )
        if (chosenPrimary != null) {
            primaryVoice = chosenPrimary
            lockedVoicesByLang["en"] = chosenPrimary
            if (savedPrimary == null) {
                runCatching { prefsStore.setLockedVoiceName(chosenPrimary.name) }
            }
            runCatching {
                engine.voice = chosenPrimary
                engine.setPitch(FIXED_PITCH)
                engine.setSpeechRate(FIXED_SPEECH_RATE)
            }
        }

        val indicTargets = listOf(
            "te" to listOf(Locale("te", "IN"), Locale("te")),
            "hi" to listOf(Locale("hi", "IN"), Locale("hi")),
            "ta" to listOf(Locale("ta", "IN"), Locale("ta")),
            "kn" to listOf(Locale("kn", "IN"), Locale("kn")),
            "ml" to listOf(Locale("ml", "IN"), Locale("ml")),
            "bn" to listOf(Locale("bn", "IN"), Locale("bn")),
            "mr" to listOf(Locale("mr", "IN"), Locale("mr")),
        )

        for ((langCode, locales) in indicTargets) {
            val savedName = savedMap[langCode]
            val saved = savedName?.let { n -> available.firstOrNull { it.name == n } }
            val chosen = saved ?: selectBestLocalVoice(
                voices = available,
                preferredLocales = locales,
                requireExactLanguageMatch = true,
            )
            if (chosen != null) {
                lockedVoicesByLang[langCode] = chosen
                if (saved == null) {
                    runCatching { prefsStore.setLockedVoiceForLang(langCode, chosen.name) }
                }
            }
        }
    }

    private fun selectBestLocalVoice(
        voices: List<Voice>,
        preferredLocales: List<Locale>,
        requireExactLanguageMatch: Boolean = false,
    ): Voice? {
        for (target in preferredLocales) {
            val exactLocal = voices
                .filter { v ->
                    !v.isNetworkConnectionRequired &&
                        v.locale.language.equals(target.language, ignoreCase = true) &&
                        (target.country.isEmpty() || v.locale.country.equals(target.country, ignoreCase = true))
                }
                .sortedWith(voicePreferenceComparator())
                .firstOrNull()
            if (exactLocal != null) return exactLocal

            val langLocal = voices
                .filter { v ->
                    !v.isNetworkConnectionRequired &&
                        v.locale.language.equals(target.language, ignoreCase = true)
                }
                .sortedWith(voicePreferenceComparator())
                .firstOrNull()
            if (langLocal != null) return langLocal
        }

        if (requireExactLanguageMatch) return null

        return voices
            .filter { !it.isNetworkConnectionRequired }
            .sortedWith(voicePreferenceComparator())
            .firstOrNull()
            ?: voices.sortedBy { it.name }.firstOrNull()
    }

    private fun voicePreferenceComparator(): Comparator<Voice> =
        compareByDescending<Voice> { v ->
            val lower = v.name.lowercase(Locale.ROOT)
            when {
                lower.contains("charon") -> 3
                lower.contains("male") || lower.contains("-m-") || lower.endsWith("-m") -> 2
                lower.contains("neural") || lower.contains("wavenet") -> 1
                else -> 0
            }
        }
            .thenByDescending { it.quality }
            .thenBy { it.name }

    fun speak(rawText: String, onDone: (() -> Unit)? = null) {
        if (released) return
        val cleaned = sanitizeForSpeech(rawText)
        if (cleaned.isEmpty()) {
            if (onDone != null) {
                mainHandler.post { onDone.invoke() }
            }
            return
        }

        val action = synchronized(stateLock) {
            when {
                released -> SpeakAction.IGNORE
                initFailed -> SpeakAction.INVOKE_DONE_ONLY
                !isReady -> {
                    pendingUtterance = cleaned
                    pendingOnDone = onDone ?: pendingOnDone
                    SpeakAction.QUEUED
                }
                else -> SpeakAction.SPEAK_NOW
            }
        }

        when (action) {
            SpeakAction.IGNORE, SpeakAction.QUEUED -> return
            SpeakAction.INVOKE_DONE_ONLY -> {
                if (onDone != null) {
                    mainHandler.post { onDone.invoke() }
                }
            }
            SpeakAction.SPEAK_NOW -> speakNow(cleaned, onDone)
        }
    }

    internal fun registerActiveUtterance(utteranceId: String, onDone: (() -> Unit)?) {
        synchronized(stateLock) {
            cancelWatchdogLocked()
            val previousId = activeUtteranceId
            val previousCallback = previousId?.let { utteranceCallbacks[it] }
            utteranceCallbacks.clear()
            activeUtteranceId = utteranceId
            val effectiveOnDone = onDone ?: previousCallback
            if (effectiveOnDone != null) {
                utteranceCallbacks[utteranceId] = effectiveOnDone
            }
        }
    }

    internal fun scheduleWatchdog(utteranceId: String, safetyDelayMs: Long) {
        val watchdog = Runnable {
            val stillActive = synchronized(stateLock) { activeUtteranceId == utteranceId && !released }
            if (stillActive) {
                completeUtterance(utteranceId)
            }
        }
        synchronized(stateLock) {
            if (activeUtteranceId == utteranceId && !released) {
                cancelWatchdogLocked()
                watchdogRunnable = watchdog
                mainHandler.postDelayed(watchdog, safetyDelayMs)
            }
        }
    }

    private fun speakNow(text: String, onDone: (() -> Unit)?) {
        val segments = splitLanguageSegments(text)
        val synthesizer = cloudTtsSynthesizer
        val canTryCloud = synthesizer != null &&
            segments.isNotEmpty() &&
            segments.all { it.lang == "te" || it.lang == "en" } &&
            System.currentTimeMillis() >= cloudTtsCooldownUntilMs

        if (canTryCloud && synthesizer != null) {
            val utteranceId = UUID.randomUUID().toString()
            stopMediaPlayerOnly()
            runCatching { tts?.stop() }
            registerActiveUtterance(utteranceId, onDone)
            ControlStateHolder.setCursorSpeaking(true)
            val safetyDelay = (text.length * 95L + 4_500L).coerceIn(6_000L, 18_000L)
            scheduleWatchdog(utteranceId, safetyDelay)

            scope.launch {
                val requests = segments.map { TtsSegmentRequest(it.lang, it.text) }
                val cloudAudio = runCatching { synthesizer(requests) }.getOrNull()
                val stillActive = synchronized(stateLock) { activeUtteranceId == utteranceId && !released }
                if (!stillActive) return@launch

                if (!cloudAudio.isNullOrEmpty()) {
                    mainHandler.post {
                        val activeNow = synchronized(stateLock) { activeUtteranceId == utteranceId && !released }
                        if (activeNow) {
                            playCloudAudioSegments(utteranceId, cloudAudio, 0)
                        }
                    }
                } else {
                    cloudTtsCooldownUntilMs = System.currentTimeMillis() + CLOUD_TTS_RETRY_COOLDOWN_MS
                    mainHandler.post {
                        val activeNow = synchronized(stateLock) { activeUtteranceId == utteranceId && !released }
                        if (activeNow) {
                            speakSegmentsLocally(utteranceId, segments)
                        }
                    }
                }
            }
            return
        }

        val engine = tts
        if (engine == null) {
            if (onDone != null && !released) mainHandler.post { onDone.invoke() }
            return
        }
        val utteranceId = UUID.randomUUID().toString()
        stopMediaPlayerOnly()
        registerActiveUtterance(utteranceId, onDone)
        ControlStateHolder.setCursorSpeaking(true)
        speakSegmentsLocally(utteranceId, segments.ifEmpty { listOf(SpeechLanguageSegment(detectScriptLanguage(text), text)) })
    }

    private fun playCloudAudioSegments(
        utteranceId: String,
        audioSegments: List<CloudTtsAudioSegment>,
        index: Int,
    ) {
        val stillActive = synchronized(stateLock) { activeUtteranceId == utteranceId && !released }
        if (!stillActive) return
        if (index >= audioSegments.size) {
            cleanupTempAudioFiles()
            completeUtterance(utteranceId)
            return
        }
        val segment = audioSegments[index]
        val tempFile = try {
            val bytes = Base64.decode(segment.audioBase64, Base64.DEFAULT)
            File.createTempFile("nexpilot_tts_", ".mp3", appContext.cacheDir).apply {
                writeBytes(bytes)
                synchronized(tempAudioFiles) { tempAudioFiles.add(this) }
            }
        } catch (_: Exception) {
            cleanupTempAudioFiles()
            completeUtterance(utteranceId)
            return
        }

        try {
            stopMediaPlayerOnly()
            val player = MediaPlayer().apply {
                setAudioAttributes(mediaSpeechAttributes)
                setDataSource(tempFile.absolutePath)
                setOnCompletionListener {
                    tempFile.delete()
                    playCloudAudioSegments(utteranceId, audioSegments, index + 1)
                }
                setOnErrorListener { _, _, _ ->
                    tempFile.delete()
                    cleanupTempAudioFiles()
                    completeUtterance(utteranceId)
                    true
                }
                prepare()
                start()
            }
            synchronized(stateLock) {
                if (activeUtteranceId == utteranceId && !released) {
                    activeMediaPlayer = player
                } else {
                    runCatching {
                        player.stop()
                        player.release()
                    }
                    tempFile.delete()
                }
            }
        } catch (_: Exception) {
            tempFile.delete()
            cleanupTempAudioFiles()
            completeUtterance(utteranceId)
        }
    }

    private fun speakSegmentsLocally(
        utteranceId: String,
        segments: List<SpeechLanguageSegment>,
    ) {
        val engine = tts
        if (engine == null || segments.isEmpty()) {
            completeUtterance(utteranceId)
            return
        }

        var queuedAny = false
        for (i in segments.indices) {
            val seg = segments[i]
            val targetVoice = lockedVoicesByLang[seg.lang] ?: primaryVoice
            val queueMode = if (i == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
            // Attach final utteranceId ONLY to the last segment so onDone fires once at the end.
            val segUtteranceId = if (i == segments.lastIndex) utteranceId else "${utteranceId}_part_$i"
            val result = runCatching {
                if (targetVoice != null && engine.voice?.name != targetVoice.name) {
                    engine.voice = targetVoice
                }
                engine.setPitch(FIXED_PITCH)
                engine.setSpeechRate(FIXED_SPEECH_RATE)
                engine.speak(seg.text, queueMode, null, segUtteranceId)
            }.getOrDefault(TextToSpeech.ERROR)
            if (result == TextToSpeech.SUCCESS) {
                queuedAny = true
            }
        }

        if (!queuedAny) {
            completeUtterance(utteranceId)
        } else {
            val totalLen = segments.sumOf { it.text.length }
            val safetyDelay = (totalLen * 95L + 1_500L).coerceIn(5_000L, 16_000L)
            scheduleWatchdog(utteranceId, safetyDelay)
        }
    }

    private fun stopMediaPlayerOnly() {
        val player = synchronized(stateLock) {
            activeMediaPlayer.also { activeMediaPlayer = null }
        }
        if (player != null) {
            runCatching {
                if (player.isPlaying) player.stop()
                player.release()
            }
        }
    }

    private fun cleanupTempAudioFiles() {
        val files = synchronized(tempAudioFiles) {
            tempAudioFiles.toList().also { tempAudioFiles.clear() }
        }
        files.forEach { runCatching { it.delete() } }
    }

    fun stop() {
        synchronized(stateLock) {
            cancelWatchdogLocked()
            pendingUtterance = null
            pendingOnDone = null
            activeUtteranceId = null
            utteranceCallbacks.clear()
        }
        stopMediaPlayerOnly()
        cleanupTempAudioFiles()
        ControlStateHolder.setCursorSpeaking(false)
        runCatching { tts?.stop() }
    }

    fun shutdown() {
        synchronized(stateLock) {
            if (released) return
            released = true
            cancelWatchdogLocked()
            pendingUtterance = null
            pendingOnDone = null
            activeUtteranceId = null
            utteranceCallbacks.clear()
        }
        stopMediaPlayerOnly()
        cleanupTempAudioFiles()
        ControlStateHolder.setCursorSpeaking(false)
        runCatching {
            tts?.stop()
            tts?.shutdown()
        }
        tts = null
        scope.cancel()
    }

    private enum class SpeakAction {
        IGNORE,
        QUEUED,
        INVOKE_DONE_ONLY,
        SPEAK_NOW,
    }

    internal fun detectScriptLanguage(text: String): String {
        for (ch in text) {
            when (ch) {
                in '\u0C00'..'\u0C7F' -> return "te" // Telugu
                in '\u0900'..'\u097F' -> return "hi" // Hindi / Devanagari
                in '\u0B80'..'\u0BFF' -> return "ta" // Tamil
                in '\u0C80'..'\u0CFF' -> return "kn" // Kannada
                in '\u0D00'..'\u0D7F' -> return "ml" // Malayalam
                in '\u0980'..'\u09FF' -> return "bn" // Bengali
            }
        }
        return "en"
    }

    /**
     * Splits mixed-script replies (e.g., Telugu + English titles like "Butta Bomma పాట ప్లే చేస్తున్నాను")
     * into ordered language segments so Telugu uses `te-IN-Chirp3-HD-Charon` and English uses
     * `en-IN-Chirp3-HD-Charon` (or their corresponding local Android TTS voices).
     */
    internal fun splitLanguageSegments(rawText: String): List<SpeechLanguageSegment> {
        val text = rawText.replace(Regex("\\s+"), " ").trim()
        if (text.isEmpty()) return emptyList()

        val segments = mutableListOf<SpeechLanguageSegment>()
        val buffer = StringBuilder()
        var currentLang: String? = null

        fun charScriptLang(ch: Char): String? = when (ch) {
            in '\u0C00'..'\u0C7F' -> "te"
            in '\u0900'..'\u097F' -> "hi"
            in '\u0B80'..'\u0BFF' -> "ta"
            in '\u0C80'..'\u0CFF' -> "kn"
            in '\u0D00'..'\u0D7F' -> "ml"
            in '\u0980'..'\u09FF' -> "bn"
            in 'A'..'Z', in 'a'..'z' -> "en"
            else -> null
        }

        val defaultLang = detectScriptLanguage(text)

        for (ch in text) {
            val lang = charScriptLang(ch)
            if (lang == null || lang == currentLang) {
                buffer.append(ch)
            } else if (currentLang == null) {
                currentLang = lang
                buffer.append(ch)
            } else {
                val flushed = buffer.toString().trim()
                if (flushed.isNotEmpty()) {
                    segments.add(SpeechLanguageSegment(currentLang, flushed))
                }
                buffer.clear()
                currentLang = lang
                buffer.append(ch)
            }
        }

        val tail = buffer.toString().trim()
        if (tail.isNotEmpty()) {
            segments.add(SpeechLanguageSegment(currentLang ?: defaultLang, tail))
        }

        // Merge adjacent same-language segments if any punctuation-only edge occurred.
        val merged = mutableListOf<SpeechLanguageSegment>()
        for (seg in segments) {
            val prev = merged.lastOrNull()
            if (prev != null && prev.lang == seg.lang) {
                merged[merged.lastIndex] = prev.copy(text = "${prev.text} ${seg.text}".trim())
            } else {
                merged.add(seg)
            }
        }
        return merged.take(8)
    }

    private fun sanitizeForSpeech(input: String): String {
        return input
            .replace(INTERNAL_TERM_REGEX, "")
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(320)
    }

    companion object {
        const val TELUGU_CHIRP3_VOICE = "te-IN-Chirp3-HD-Charon"
        const val ENGLISH_CHIRP3_VOICE = "en-IN-Chirp3-HD-Charon"
        private const val FIXED_PITCH = 0.96f
        private const val FIXED_SPEECH_RATE = 0.93f
        private const val CLOUD_TTS_RETRY_COOLDOWN_MS = 5 * 60 * 1000L
        private val INTERNAL_TERM_REGEX = Regex(
            "\\b(gemini|groq|grok|xai|openai|hugging\\s*face|hfield|tavily|fallback|api\\s*key|429|500|502|503|401)\\b",
            RegexOption.IGNORE_CASE,
        )
    }
}
