package com.example.control

import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import kotlin.math.abs

/**
 * Lightweight on-device Voice Activity Detection (VAD) gate and audio-session
 * effect helper.
 *
 * Goals:
 * - Prevent continuous blinking/pulsing while the user is silent.
 * - Raise speech-detection & confidence thresholds while media (e.g., YouTube/music)
 *   is playing so video dialogue is not mistaken for a new user command.
 * - Attach hardware/platform [AcousticEchoCanceler] and [NoiseSuppressor] when
 *   supported by an AudioRecord session ID.
 * - Never suppress OS privacy indicators or alter system volume settings.
 */
class VoiceActivityGate(
    private val quietRmsThresholdDb: Float = QUIET_RMS_THRESHOLD_DB,
    private val mediaRmsThresholdDb: Float = MEDIA_RMS_THRESHOLD_DB,
    private val quietRequiredFrames: Int = 2,
    private val mediaRequiredFrames: Int = 4,
    private val silenceReleaseMs: Long = SILENCE_RELEASE_MS,
) {
    private var activeVoiceFrames: Int = 0
    private var lastSpeechTimestampMs: Long = 0L
    private var smoothedAmplitude: Float = 0f

    @Volatile
    var isSpeechDetected: Boolean = false
        private set

    fun reset() {
        activeVoiceFrames = 0
        lastSpeechTimestampMs = 0L
        smoothedAmplitude = 0f
        isSpeechDetected = false
    }

    /**
     * Evaluates one RMS sample from [android.speech.RecognitionListener.onRmsChanged].
     * Returns a pair of `(speechActive, normalizedAmplitude 0f..1f)`.
     */
    fun onRmsSample(
        rmsdB: Float,
        isMediaPlaying: Boolean,
        nowMs: Long = System.currentTimeMillis(),
    ): Pair<Boolean, Float> {
        val threshold = if (isMediaPlaying) mediaRmsThresholdDb else quietRmsThresholdDb
        val neededFrames = if (isMediaPlaying) mediaRequiredFrames else quietRequiredFrames

        if (rmsdB >= threshold) {
            activeVoiceFrames += 1
            lastSpeechTimestampMs = nowMs
            val rawNorm = ((rmsdB - threshold) / 9f).coerceIn(0.15f, 1f)
            smoothedAmplitude = smoothedAmplitude * 0.45f + rawNorm * 0.55f
            if (activeVoiceFrames >= neededFrames) {
                isSpeechDetected = true
            }
        } else {
            activeVoiceFrames = (activeVoiceFrames - 1).coerceAtLeast(0)
            if (isSpeechDetected && nowMs - lastSpeechTimestampMs >= silenceReleaseMs) {
                isSpeechDetected = false
                smoothedAmplitude = 0f
            } else if (isSpeechDetected) {
                smoothedAmplitude = (smoothedAmplitude * 0.72f).coerceAtLeast(0.08f)
            } else {
                smoothedAmplitude = 0f
            }
        }

        val reportedAmp = if (isSpeechDetected) smoothedAmplitude.coerceIn(0f, 1f) else 0f
        return isSpeechDetected to reportedAmp
    }

    /**
     * Minimum recognition confidence score required before executing a command.
     * Media playback requires higher confidence to avoid triggering on video/music dialogue.
     */
    fun minConfidenceThreshold(isMediaPlaying: Boolean): Float =
        if (isMediaPlaying) MEDIA_MIN_CONFIDENCE else QUIET_MIN_CONFIDENCE

    /**
     * Computes a calm restart delay after silent `ERROR_NO_MATCH` / `ERROR_SPEECH_TIMEOUT`
     * so SpeechRecognizer does not rapidly loop and chime when the room is quiet.
     */
    fun quietRestartDelayMs(consecutiveSilentTimeouts: Int, isMediaPlaying: Boolean): Long {
        val base = when {
            consecutiveSilentTimeouts <= 1 -> if (isMediaPlaying) 2_600L else 1_800L
            consecutiveSilentTimeouts == 2 -> if (isMediaPlaying) 3_800L else 2_800L
            consecutiveSilentTimeouts == 3 -> if (isMediaPlaying) 5_000L else 3_800L
            else -> if (isMediaPlaying) 6_000L else 4_800L
        }
        return base
    }

    /**
     * Rejects likely background media bleed (e.g., very long song lyrics or single filler noises)
     * when media audio is actively playing and confidence is borderline.
     */
    fun shouldIgnoreDuringMedia(
        transcript: String,
        confidence: Float,
        isMediaPlaying: Boolean,
    ): Boolean {
        if (!isMediaPlaying) return false
        val trimmed = transcript.trim()
        if (trimmed.length < 2) return true
        // When confidence is reported by the engine and below media threshold, ignore instead of interrupting media.
        if (confidence in 0f..MEDIA_MIN_CONFIDENCE) return true
        // Single-character or filler vocalizations during media playback are noise.
        val normalized = trimmed.lowercase().replace(Regex("[.,!?।]+"), "").trim()
        if (normalized in MEDIA_NOISE_FILLERS) return true
        return false
    }

    companion object {
        const val QUIET_RMS_THRESHOLD_DB = 2.8f
        const val MEDIA_RMS_THRESHOLD_DB = 5.4f
        const val QUIET_MIN_CONFIDENCE = 0.35f
        const val MEDIA_MIN_CONFIDENCE = 0.52f
        const val SILENCE_RELEASE_MS = 650L

        private val MEDIA_NOISE_FILLERS = setOf(
            "ah", "uh", "um", "hm", "hmm", "oh", "ha", "la", "ooh", "yeah", "hey",
            "అ", "ఆ", "హ", "ఉ", "अ", "आ", "ओ", "ह",
        )

        /**
         * Safely attaches platform [AcousticEchoCanceler] and [NoiseSuppressor] to an
         * active AudioRecord session ID if supported by the device HAL.
         */
        fun attachAudioEffects(audioSessionId: Int): AttachedAudioEffects {
            if (audioSessionId <= 0) return AttachedAudioEffects(null, null)
            val aec = runCatching {
                if (AcousticEchoCanceler.isAvailable()) {
                    AcousticEchoCanceler.create(audioSessionId)?.apply { enabled = true }
                } else null
            }.getOrNull()
            val ns = runCatching {
                if (NoiseSuppressor.isAvailable()) {
                    NoiseSuppressor.create(audioSessionId)?.apply { enabled = true }
                } else null
            }.getOrNull()
            return AttachedAudioEffects(aec, ns)
        }
    }
}

data class AttachedAudioEffects(
    val echoCanceler: AcousticEchoCanceler?,
    val noiseSuppressor: NoiseSuppressor?,
) {
    fun release() {
        runCatching { echoCanceler?.release() }
        runCatching { noiseSuppressor?.release() }
    }
}

/**
 * Checks whether a normalized delta is meaningful before propagating RMS UI updates
 * so silent background noise doesn't cause unnecessary view/state invalidations.
 */
internal fun isSignificantAmplitudeChange(previous: Float, next: Float): Boolean =
    abs(previous - next) >= 0.04f || (previous > 0f && next == 0f) || (previous == 0f && next > 0f)
