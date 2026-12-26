package com.example.ui.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaPlayer
import android.util.Log
import com.example.R
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * High-reliability, zero-latency audio controller for the NexPilot splash sequence.
 *
 * Uses [MediaPlayer] for the stereo ambient Cmaj9 pad and pre-loaded static [AudioTrack]
 * buffers (`USAGE_MEDIA` / `CONTENT_TYPE_MUSIC`) for all SFX so sounds play reliably at
 * audible volume on both physical phone speakers and streaming virtual devices — with zero
 * async SoundPool decode races or dropped short clips.
 */
class SplashAudioPlayer(context: Context) {

    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    private val mediaAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
        .build()

    private val focusRequest: AudioFocusRequest = AudioFocusRequest.Builder(
        AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK,
    )
        .setAudioAttributes(mediaAttributes)
        .setWillPauseWhenDucked(false)
        .build()

    @Volatile
    private var released = false

    @Volatile
    private var hasFocus = false

    private var bgmPlayer: MediaPlayer? = null

    private val glideTrack: AudioTrack?
    private val blinkTrack: AudioTrack?
    private val mobileRevealTrack: AudioTrack?
    private val letterTracks: List<AudioTrack>
    private val letterSampleRate: Int
    private var nextLetterTrackIdx = 0

    init {
        val glidePcm = loadWavPcm(R.raw.splash_glide)
        val blinkPcm = loadWavPcm(R.raw.splash_blink)
        val revealPcm = loadWavPcm(R.raw.splash_mobile_reveal)
        val letterPcm = loadWavPcm(R.raw.splash_letter)

        glideTrack = glidePcm?.let { createStaticTrack(it, SFX_VOLUME) }
        blinkTrack = blinkPcm?.let { createStaticTrack(it, SFX_VOLUME) }
        mobileRevealTrack = revealPcm?.let { createStaticTrack(it, REVEAL_VOLUME) }

        letterSampleRate = letterPcm?.sampleRate ?: DEFAULT_SAMPLE_RATE
        letterTracks = if (letterPcm != null) {
            List(LETTER_POOL_SIZE) { createStaticTrack(letterPcm, LETTER_VOLUME) }.filterNotNull()
        } else {
            emptyList()
        }

        Log.d(
            TAG,
            "Initialized audio tracks: glide=${glideTrack != null}, blink=${blinkTrack != null}, " +
                "reveal=${mobileRevealTrack != null}, letterPool=${letterTracks.size}",
        )
    }

    private data class WavPcm(
        val pcmBytes: ByteArray,
        val sampleRate: Int,
        val channels: Int,
    )

    private fun loadWavPcm(resId: Int): WavPcm? {
        return runCatching {
            val bytes = appContext.resources.openRawResource(resId).use { it.readBytes() }
            if (bytes.size < 44) return null

            val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            if (buf.getInt(0) != RIFF_TAG || buf.getInt(8) != WAVE_TAG) return null

            var offset = 12
            var sampleRate = DEFAULT_SAMPLE_RATE
            var channels = 1
            var dataOffset = -1
            var dataSize = -1

            while (offset + 8 <= bytes.size) {
                val chunkId = buf.getInt(offset)
                val chunkSize = buf.getInt(offset + 4)
                val bodyStart = offset + 8
                if (chunkSize < 0 || bodyStart > bytes.size) break

                when (chunkId) {
                    FMT_TAG -> {
                        if (bodyStart + 16 <= bytes.size) {
                            channels = buf.getShort(bodyStart + 2).toInt().coerceIn(1, 2)
                            sampleRate = buf.getInt(bodyStart + 4).coerceIn(8_000, 96_000)
                        }
                    }

                    DATA_TAG -> {
                        dataOffset = bodyStart
                        dataSize = minOf(chunkSize, bytes.size - bodyStart)
                        break
                    }
                }
                offset = bodyStart + chunkSize + (chunkSize and 1)
            }

            if (dataOffset < 0 || dataSize <= 0) return null
            WavPcm(
                pcmBytes = bytes.copyOfRange(dataOffset, dataOffset + dataSize),
                sampleRate = sampleRate,
                channels = channels,
            )
        }.onFailure { err ->
            Log.w(TAG, "Failed to parse WAV resource $resId: ${err.message}")
        }.getOrNull()
    }

    private fun createStaticTrack(wav: WavPcm, volume: Float): AudioTrack? {
        return runCatching {
            val channelMask = if (wav.channels == 2) {
                AudioFormat.CHANNEL_OUT_STEREO
            } else {
                AudioFormat.CHANNEL_OUT_MONO
            }
            val format = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(wav.sampleRate)
                .setChannelMask(channelMask)
                .build()

            val track = AudioTrack.Builder()
                .setAudioAttributes(mediaAttributes)
                .setAudioFormat(format)
                .setBufferSizeInBytes(wav.pcmBytes.size)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()

            val written = track.write(wav.pcmBytes, 0, wav.pcmBytes.size)
            if (written <= 0) {
                Log.w(TAG, "AudioTrack write returned $written")
                track.release()
                return null
            }
            track.setVolume(volume)
            track
        }.onFailure { err ->
            Log.w(TAG, "Failed to build static AudioTrack: ${err.message}")
        }.getOrNull()
    }

    private fun ensureAudioFocus() {
        if (hasFocus || released) return
        runCatching {
            val res = audioManager?.requestAudioFocus(focusRequest)
            hasFocus = (res == AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
        }.onFailure { err ->
            Log.w(TAG, "Audio focus request failed: ${err.message}")
        }
    }

    private fun replayTrack(track: AudioTrack?, pitchRate: Float = 1.0f, baseSampleRate: Int = 0) {
        if (released || track == null) return
        ensureAudioFocus()
        runCatching {
            if (track.playState != AudioTrack.PLAYSTATE_STOPPED) {
                track.stop()
            }
            track.reloadStaticData()
            if (baseSampleRate > 0) {
                val targetRate = (baseSampleRate * pitchRate).toInt().coerceIn(8_000, 64_000)
                track.setPlaybackRate(targetRate)
            }
            track.play()
        }.onFailure { err ->
            Log.w(TAG, "AudioTrack replay failed: ${err.message}")
        }
    }

    fun startBgm() {
        if (released || bgmPlayer != null) return
        ensureAudioFocus()
        runCatching {
            val afd = appContext.resources.openRawResourceFd(R.raw.splash_bgm) ?: return
            val player = MediaPlayer()
            try {
                player.setAudioAttributes(mediaAttributes)
                afd.use { descriptor ->
                    player.setDataSource(
                        descriptor.fileDescriptor,
                        descriptor.startOffset,
                        descriptor.length,
                    )
                }
                player.isLooping = false
                player.setVolume(BGM_VOLUME, BGM_VOLUME)
                player.setOnCompletionListener { completed ->
                    runCatching { completed.release() }
                    if (bgmPlayer === completed) {
                        bgmPlayer = null
                    }
                }
                player.setOnErrorListener { failed, what, extra ->
                    Log.w(TAG, "BGM MediaPlayer error what=$what extra=$extra")
                    runCatching { failed.release() }
                    if (bgmPlayer === failed) {
                        bgmPlayer = null
                    }
                    true
                }
                player.prepare()
                if (released) {
                    player.release()
                    return
                }
                bgmPlayer = player
                player.start()
                Log.d(TAG, "BGM started (mediaVol=${audioManager?.getStreamVolume(AudioManager.STREAM_MUSIC)})")
            } catch (t: Throwable) {
                runCatching { afd.close() }
                runCatching { player.release() }
                throw t
            }
        }.onFailure { err ->
            Log.w(TAG, "Failed to start BGM: ${err.message}")
        }
    }

    fun playGlide() {
        replayTrack(glideTrack)
    }

    fun playBlink() {
        replayTrack(blinkTrack)
    }

    fun playLetterPop(index: Int, total: Int) {
        if (released || letterTracks.isEmpty()) return
        val fraction = if (total > 1) index.toFloat() / (total - 1).toFloat() else 0f
        // Rising pitch ("zhup! zhup! zhup!") across each letter of "NexPilot"
        val pitchRate = (0.88f + fraction * 0.48f).coerceIn(0.85f, 1.45f)
        val track = letterTracks[nextLetterTrackIdx % letterTracks.size]
        nextLetterTrackIdx = (nextLetterTrackIdx + 1) % letterTracks.size
        replayTrack(track, pitchRate = pitchRate, baseSampleRate = letterSampleRate)
    }

    fun playMobileReveal() {
        replayTrack(mobileRevealTrack)
    }

    fun release() {
        if (released) return
        released = true
        runCatching {
            bgmPlayer?.let { player ->
                if (player.isPlaying) {
                    player.stop()
                }
                player.release()
            }
        }
        bgmPlayer = null

        runCatching { glideTrack?.release() }
        runCatching { blinkTrack?.release() }
        runCatching { mobileRevealTrack?.release() }
        letterTracks.forEach { track -> runCatching { track.release() } }

        if (hasFocus) {
            hasFocus = false
            runCatching { audioManager?.abandonAudioFocusRequest(focusRequest) }
        }
    }

    companion object {
        private const val TAG = "SplashAudio"
        private const val DEFAULT_SAMPLE_RATE = 44_100
        private const val LETTER_POOL_SIZE = 3

        private const val BGM_VOLUME = 0.56f
        private const val SFX_VOLUME = 0.96f
        private const val LETTER_VOLUME = 0.98f
        private const val REVEAL_VOLUME = 0.94f

        // Little-endian ASCII tags: "RIFF", "WAVE", "fmt ", "data"
        private const val RIFF_TAG = 0x46464952
        private const val WAVE_TAG = 0x45564157
        private const val FMT_TAG = 0x20746D66
        private const val DATA_TAG = 0x61746164
    }
}
