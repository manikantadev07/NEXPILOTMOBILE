package com.example.service

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.AnimatorSet
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.DecelerateInterpolator
import com.example.R
import com.example.control.VoiceLoopState

/**
 * Lightweight native View rendered in a touch-transparent WindowManager layer.
 * Preserves the exact Cursor #12 3D boomerang artwork + vertical black oval eyes
 * with distinct live feedback rings for speaking, listening, tapping, typing, and errors.
 */
class OverlayMascotView(context: Context) : View(context) {

    private var pulseProgress = 1f
    private var pulseAnimator: ValueAnimator? = null
    private var typingPulseProgress = 1f
    private var typingAnimator: ValueAnimator? = null
    private var errorPulseProgress = 1f
    private var errorAnimator: ValueAnimator? = null
    private var blinkProgress = 0f
    private var blinkAnimator: AnimatorSet? = null
    private var speakingPhase = 0f
    private var isSpeaking = false
    private var speakingAnimator: ValueAnimator? = null
    private var speechAmplitude = 0f
    private var isListening = false
    private var isSpeechDetected = false
    private var isProcessing = false

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val lidPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val drawRect = RectF()
    private val lidRect = RectF()
    private val mascotBitmap: Bitmap? = try {
        BitmapFactory.decodeResource(context.resources, R.drawable.mascot_cursor_exact)
    } catch (_: Exception) {
        null
    }

    fun triggerClickPulse() {
        pulseAnimator?.cancel()
        pulseAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 300L
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                pulseProgress = anim.animatedValue as Float
                invalidate()
            }
            start()
        }
        triggerEyeBlink()
    }

    fun triggerTypingPulse() {
        typingAnimator?.cancel()
        typingAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 340L
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                typingPulseProgress = anim.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    fun triggerErrorFlash() {
        errorAnimator?.cancel()
        errorAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 420L
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                errorPulseProgress = anim.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    fun triggerEyeBlink() {
        blinkAnimator?.cancel()
        val close = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 110L
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener { anim ->
                blinkProgress = anim.animatedValue as Float
                invalidate()
            }
        }
        val open = ValueAnimator.ofFloat(1f, 0f).apply {
            duration = 120L
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                blinkProgress = anim.animatedValue as Float
                invalidate()
            }
        }
        blinkAnimator = AnimatorSet().apply {
            playSequentially(close, open)
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationCancel(animation: Animator) {
                    blinkProgress = 0f
                }
            })
            start()
        }
    }

    fun updateVoiceState(loopState: VoiceLoopState, speaking: Boolean, amplitude: Float = 0f) {
        setSpeaking(speaking || loopState == VoiceLoopState.SPEAKING)
        val nextListening = !speaking && (loopState == VoiceLoopState.LISTENING || loopState == VoiceLoopState.SPEECH_DETECTED)
        val nextSpeechDetected = !speaking && loopState == VoiceLoopState.SPEECH_DETECTED
        val nextProcessing = !speaking && (loopState == VoiceLoopState.PROCESSING || loopState == VoiceLoopState.EXECUTING)
        val nextAmp = if (nextSpeechDetected) amplitude.coerceIn(0f, 1f) else 0f
        if (isListening != nextListening ||
            isSpeechDetected != nextSpeechDetected ||
            isProcessing != nextProcessing ||
            kotlin.math.abs(speechAmplitude - nextAmp) >= 0.03f
        ) {
            isListening = nextListening
            isSpeechDetected = nextSpeechDetected
            isProcessing = nextProcessing
            speechAmplitude = nextAmp
            invalidate()
        }
    }

    fun setSpeaking(speaking: Boolean) {
        if (isSpeaking == speaking) return
        isSpeaking = speaking
        if (speaking) {
            speakingAnimator?.cancel()
            speakingAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 700L
                repeatCount = ValueAnimator.INFINITE
                repeatMode = ValueAnimator.REVERSE
                interpolator = AccelerateDecelerateInterpolator()
                addUpdateListener { anim ->
                    speakingPhase = anim.animatedValue as Float
                    invalidate()
                }
                start()
            }
        } else {
            speakingAnimator?.cancel()
            speakingAnimator = null
            speakingPhase = 0f
            invalidate()
        }
    }

    override fun onDetachedFromWindow() {
        pulseAnimator?.cancel()
        typingAnimator?.cancel()
        errorAnimator?.cancel()
        blinkAnimator?.cancel()
        speakingAnimator?.cancel()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val s = minOf(width, height).toFloat()
        if (s <= 0f) return
        val cx = width / 2f
        val cy = height / 2f

        // Static calm ring while silent LISTENING (no flashing); animates only on SPEECH_DETECTED.
        if (isListening && !isSpeaking) {
            val activeAmp = if (isSpeechDetected) speechAmplitude else 0f
            val ringRadius = s * (0.37f + activeAmp * 0.09f)
            val ringAlpha = if (isSpeechDetected) {
                (130 + (activeAmp * 110)).toInt().coerceIn(0, 255)
            } else {
                92
            }
            paint.shader = null
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = s * if (isSpeechDetected) 0.038f else 0.024f
            paint.color = Color.argb(ringAlpha, 56, 189, 248)
            canvas.drawCircle(cx, cy, ringRadius, paint)
        } else if (isProcessing && !isSpeaking) {
            // Subtle static violet ring indicating processing / task execution
            paint.shader = null
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = s * 0.026f
            paint.color = Color.argb(120, 167, 139, 250)
            canvas.drawCircle(cx, cy, s * 0.37f, paint)
        }

        // Smooth breathing luminous voice-reply ring while Cursor #12 answers aloud
        if (isSpeaking) {
            val ringRadius = s * (0.37f + speakingPhase * 0.10f)
            val ringAlpha = (150 + (speakingPhase * 90)).toInt().coerceIn(0, 255)
            paint.shader = null
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = s * 0.042f
            paint.color = Color.argb(ringAlpha, 56, 189, 248)
            canvas.drawCircle(cx, cy, ringRadius, paint)

            val innerAlpha = (90 + ((1f - speakingPhase) * 90)).toInt().coerceIn(0, 255)
            paint.strokeWidth = s * 0.025f
            paint.color = Color.argb(innerAlpha, 167, 139, 250)
            canvas.drawCircle(cx, cy, s * (0.32f + (1f - speakingPhase) * 0.08f), paint)
        }

        // Expanding click-pulse ring around the upper-left cursor tip
        if (pulseProgress < 1f) {
            val alpha = ((1f - pulseProgress) * 220).toInt().coerceIn(0, 255)
            val tipX = cx - s * 0.24f
            val tipY = cy - s * 0.24f
            val r = s * (0.08f + pulseProgress * 0.36f)
            paint.shader = null
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = s * 0.045f * (1f - pulseProgress * 0.55f)
            paint.color = Color.argb(alpha, 56, 189, 248)
            canvas.drawCircle(tipX, tipY, r, paint)
        }

        // Violet shimmer halo while typing/injecting text
        if (typingPulseProgress < 1f) {
            val alpha = ((1f - typingPulseProgress) * 210).toInt().coerceIn(0, 255)
            val r = s * (0.18f + typingPulseProgress * 0.26f)
            paint.shader = null
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = s * 0.036f
            paint.color = Color.argb(alpha, 167, 139, 250)
            canvas.drawCircle(cx, cy, r, paint)
        }

        // Subtle coral error flash when OS rejects an action or attention is needed
        if (errorPulseProgress < 1f) {
            val alpha = ((1f - errorPulseProgress) * 230).toInt().coerceIn(0, 255)
            val r = s * (0.28f + errorPulseProgress * 0.16f)
            paint.shader = null
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = s * 0.042f
            paint.color = Color.argb(alpha, 248, 113, 113)
            canvas.drawCircle(cx, cy, r, paint)
        }

        // Subtle violet + cyan aura halo behind the floating mascot (brightens only on speech or speaking)
        val glowBoost = when {
            isSpeaking -> 1.0f + speakingPhase * 0.45f
            isSpeechDetected -> 1.0f + speechAmplitude * 0.38f
            else -> 1.0f
        }
        paint.style = Paint.Style.FILL
        paint.shader = RadialGradient(
            cx - s * 0.08f,
            cy + s * 0.04f,
            s * 0.44f,
            intArrayOf(Color.argb((95 * glowBoost).toInt().coerceAtMost(175), 123, 97, 255), Color.TRANSPARENT),
            null,
            Shader.TileMode.CLAMP,
        )
        canvas.drawCircle(cx - s * 0.08f, cy + s * 0.04f, s * 0.44f, paint)

        paint.shader = RadialGradient(
            cx + s * 0.12f,
            cy - s * 0.04f,
            s * 0.42f,
            intArrayOf(Color.argb((85 * glowBoost).toInt().coerceAtMost(170), 56, 189, 248), Color.TRANSPARENT),
            null,
            Shader.TileMode.CLAMP,
        )
        canvas.drawCircle(cx + s * 0.12f, cy - s * 0.04f, s * 0.42f, paint)

        paint.shader = null
        val scale = if (isSpeaking) (0.78f + speakingPhase * 0.05f) else 0.78f
        val drawSize = s * scale
        val left = cx - drawSize / 2f
        val top = cy - drawSize / 2f
        drawRect.set(left, top, cx + drawSize / 2f, cy + drawSize / 2f)

        mascotBitmap?.let { bmp ->
            canvas.drawBitmap(bmp, null, drawRect, paint)
        }

        // Smooth vertical top-to-bottom eyelid blink matched to 512x512 eye coordinates
        if (blinkProgress > 0.01f) {
            val pad = 2.5f / 512f
            drawEyelid(
                canvas = canvas,
                originX = left,
                originY = top,
                drawSize = drawSize,
                normX = (146f / 512f) - pad,
                normY = (179f / 512f) - pad,
                normW = (44f / 512f) + pad * 2f,
                normH = (69f / 512f) + pad * 2f,
                topColor = Color.rgb(0xD9, 0xDC, 0xE8),
                midColor = Color.rgb(0xC4, 0xCA, 0xDB),
                bottomColor = Color.rgb(0xB6, 0xBD, 0xD0),
            )
            drawEyelid(
                canvas = canvas,
                originX = left,
                originY = top,
                drawSize = drawSize,
                normX = (241f / 512f) - pad,
                normY = (163f / 512f) - pad,
                normW = (44f / 512f) + pad * 2f,
                normH = (69f / 512f) + pad * 2f,
                topColor = Color.rgb(0xEC, 0xE6, 0xF0),
                midColor = Color.rgb(0xD5, 0xD7, 0xE4),
                bottomColor = Color.rgb(0xBD, 0xC4, 0xD6),
            )
        }
    }

    private fun drawEyelid(
        canvas: Canvas,
        originX: Float,
        originY: Float,
        drawSize: Float,
        normX: Float,
        normY: Float,
        normW: Float,
        normH: Float,
        topColor: Int,
        midColor: Int,
        bottomColor: Int,
    ) {
        val eyeX = originX + normX * drawSize
        val eyeY = originY + normY * drawSize
        val eyeW = normW * drawSize
        val fullEyeH = normH * drawSize
        val lidH = fullEyeH * blinkProgress.coerceIn(0f, 1f)
        if (lidH <= 0.5f) return

        lidPaint.shader = LinearGradient(
            eyeX, eyeY, eyeX, eyeY + lidH,
            intArrayOf(topColor, midColor, bottomColor),
            null,
            Shader.TileMode.CLAMP,
        )
        lidRect.set(eyeX, eyeY, eyeX + eyeW, eyeY + lidH)
        canvas.save()
        canvas.rotate(-5f, eyeX + eyeW / 2f, eyeY + fullEyeH / 2f)
        canvas.drawRoundRect(lidRect, eyeW * 0.48f, eyeW * 0.48f, lidPaint)
        canvas.restore()
    }
}
