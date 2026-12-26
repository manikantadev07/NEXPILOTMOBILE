package com.example.service

import android.Manifest
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.AudioManager
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Base64
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import com.example.control.AgentController
import com.example.control.AgentLifecycleState
import com.example.control.ControlStateHolder
import com.example.control.NexPilotVoiceManager
import com.example.control.SpeechLanguageManager
import com.example.control.SpeechSessionGuard
import com.example.control.VoiceActivityGate
import com.example.control.VoiceLoopState
import com.example.data.UserPreferencesStore
import com.example.system.NexPilotTileService
import com.example.system.NexPilotWidgetProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.util.Locale
import kotlin.math.abs

class NexPilotControlService : Service() {

    companion object {
        const val ACTION_START = "com.example.nexpilot.ACTION_START"
        const val ACTION_STOP = "com.example.nexpilot.ACTION_STOP"
        const val ACTION_RUN_COMMAND = "com.example.nexpilot.ACTION_RUN_COMMAND"
        const val EXTRA_RESULT_CODE = "extra_result_code"
        const val EXTRA_RESULT_DATA = "extra_result_data"
        const val EXTRA_COMMAND_TEXT = "extra_command_text"
        const val NOTIFICATION_CHANNEL_ID = "nexpilot_control_channel"
        const val NOTIFICATION_ID = 4107

        private const val QUIET_RESTART_DELAY_MS = 1_800L
        private const val POST_TTS_SETTLE_DELAY_MS = 380L
        private const val INITIAL_BACKOFF_DELAY_MS = 2_000L
        private const val MAX_BACKOFF_DELAY_MS = 12_000L
        private const val MAX_AUDIO_ERROR_RETRIES = 3
        private const val CAPTURE_MAX_WIDTH = 540
        private const val CAPTURE_TIMEOUT_MS = 700L

        private val VOICE_LOCALES = listOf(
            "auto" to "Voice: Auto",
            "en-IN" to "Voice: English",
            "te-IN" to "Voice: తెలుగు",
            "hi-IN" to "Voice: हिन्दी",
            "ta-IN" to "Voice: தமிழ்",
            "kn-IN" to "Voice: ಕನ್ನಡ",
            "ml-IN" to "Voice: മലയാളം",
            "bn-IN" to "Voice: বাংলা",
            "mr-IN" to "Voice: मराठी",
        )

        fun startWithProjection(context: Context, resultCode: Int, data: Intent) {
            val intent = Intent(context, NexPilotControlService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_RESULT_CODE, resultCode)
                putExtra(EXTRA_RESULT_DATA, data)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stopService(context: Context) {
            context.stopService(Intent(context, NexPilotControlService::class.java))
        }

        fun runCommand(context: Context, command: String) {
            val trimmed = command.trim()
            if (trimmed.isEmpty()) return
            val intent = Intent(context, NexPilotControlService::class.java).apply {
                action = ACTION_RUN_COMMAND
                putExtra(EXTRA_COMMAND_TEXT, trimmed)
            }
            context.startService(intent)
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val screenshotMutex = Mutex()

    private lateinit var windowManager: WindowManager
    private lateinit var prefsStore: UserPreferencesStore
    private lateinit var voiceManager: NexPilotVoiceManager
    private lateinit var agentController: AgentController

    private var mediaProjection: MediaProjection? = null
    private var captureThread: HandlerThread? = null
    private var captureHandler: Handler? = null
    private var speechRecognizer: SpeechRecognizer? = null
    private var recognizerListenerAttached = false
    private val vadGate = VoiceActivityGate()
    private var audioManager: AudioManager? = null
    private var micPermissionVerified = false
    private var consecutiveSilentTimeouts = 0

    @Volatile
    private var handsFreeActive = false

    @Volatile
    private var isListeningVoice = false

    @Volatile
    private var isRecognizerStarting = false

    @Volatile
    private var isExecutingGoal = false

    private val sessionGuard = SpeechSessionGuard()

    private var greetingStarted = false
    private var backoffMs = INITIAL_BACKOFF_DELAY_MS
    private var consecutiveAudioErrors = 0

    private var cursorView: OverlayMascotView? = null
    private var cursorParams: WindowManager.LayoutParams? = null
    private var handleView: View? = null
    private var handleParams: WindowManager.LayoutParams? = null
    private var panelView: View? = null
    private var panelStatusText: TextView? = null
    private var panelLangChip: TextView? = null
    private var panelVoiceButton: TextView? = null
    private var confirmOverlayView: View? = null
    private var lastConfirmPrompt: String? = null
    private var cursorMoveAnimator: ValueAnimator? = null
    private var lastEventSequence = 0L
    private var observerStarted = false

    private val restartListeningRunnable = Runnable {
        if (handsFreeActive &&
            !isExecutingGoal &&
            !agentController.isBusy() &&
            !ControlStateHolder.state.value.isCursorSpeaking
        ) {
            startHandsFreeListening()
        }
    }

    private fun scheduleListeningRestart(delayMs: Long) {
        mainHandler.removeCallbacks(restartListeningRunnable)
        if (handsFreeActive && !isExecutingGoal && !ControlStateHolder.state.value.isCursorSpeaking) {
            mainHandler.postDelayed(restartListeningRunnable, delayMs)
        }
    }

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        audioManager = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        prefsStore = UserPreferencesStore(applicationContext)
        captureThread = HandlerThread("NexPilotScreenCapture").apply { start() }
        captureHandler = Handler(captureThread!!.looper)
        voiceManager = NexPilotVoiceManager(
            context = applicationContext,
            cloudTtsSynthesizer = { segments ->
                if (::agentController.isInitialized) {
                    agentController.synthesizeSpeech(segments)
                } else {
                    null
                }
            },
        )
        agentController = AgentController(
            scope = serviceScope,
            context = applicationContext,
            voiceManager = voiceManager,
            screenshotProvider = { captureScreenBase64() },
            onCycleCompleted = {
                mainHandler.post {
                    isExecutingGoal = false
                    scheduleListeningRestart(POST_TTS_SETTLE_DELAY_MS)
                }
            },
        )
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                shutdownCleanly()
                stopSelf()
                return START_NOT_STICKY
            }

            ACTION_RUN_COMMAND -> {
                val cmd = intent.getStringExtra(EXTRA_COMMAND_TEXT)?.trim()
                if (!handsFreeActive) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                if (!cmd.isNullOrEmpty() && ::agentController.isInitialized) {
                    hideCompactPanel()
                    pauseHandsFreeForGoal()
                    isExecutingGoal = true
                    agentController.startGoal(cmd, forceReplace = true)
                }
                return START_STICKY
            }

            ACTION_START -> {
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
                val resultData: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(EXTRA_RESULT_DATA)
                }

                val hasProjection = resultCode == Activity.RESULT_OK && resultData != null
                startForegroundCompat(hasProjection)

                if (hasProjection && resultData != null) {
                    attachMediaProjection(resultCode, resultData)
                } else {
                    ControlStateHolder.setMediaProjectionActive(false)
                }

                activateControlSession()
            }
        }
        return START_STICKY
    }

    private fun startForegroundCompat(hasProjection: Boolean) {
        val notification = buildActiveNotification()
        val hasMic = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED

        var serviceType = 0
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && hasProjection) {
            serviceType = serviceType or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && hasMic) {
            serviceType = serviceType or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        }

        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            notification,
            serviceType,
        )
    }

    private fun attachMediaProjection(resultCode: Int, data: Intent) {
        try {
            val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            mediaProjection?.stop()
            val projection = mgr.getMediaProjection(resultCode, data)
            projection?.registerCallback(
                object : MediaProjection.Callback() {
                    override fun onStop() {
                        mediaProjection = null
                        ControlStateHolder.setMediaProjectionActive(false)
                        mainHandler.post { refreshPanelText() }
                    }
                },
                captureHandler,
            )
            mediaProjection = projection
            ControlStateHolder.setMediaProjectionActive(projection != null)
        } catch (_: Exception) {
            mediaProjection = null
            ControlStateHolder.setMediaProjectionActive(false)
        }
    }

    private suspend fun captureScreenBase64(): String? = screenshotMutex.withLock {
        val projection = mediaProjection ?: return@withLock null
        val handler = captureHandler ?: return@withLock null
        val dm = resources.displayMetrics
        val rawWidth = dm.widthPixels.coerceAtLeast(360)
        val rawHeight = dm.heightPixels.coerceAtLeast(640)
        val scale = (CAPTURE_MAX_WIDTH.toFloat() / rawWidth.toFloat()).coerceAtMost(1f)
        val targetWidth = (rawWidth * scale).toInt().coerceAtLeast(240)
        val targetHeight = (rawHeight * scale).toInt().coerceAtLeast(360)
        val densityDpi = dm.densityDpi.coerceAtLeast(160)

        var imageReader: ImageReader? = null
        var virtualDisplay: VirtualDisplay? = null

        try {
            val reader = ImageReader.newInstance(targetWidth, targetHeight, PixelFormat.RGBA_8888, 2)
            imageReader = reader
            val deferred = CompletableDeferred<String?>()

            reader.setOnImageAvailableListener({ r ->
                val image = runCatching { r.acquireLatestImage() }.getOrNull() ?: return@setOnImageAvailableListener
                try {
                    if (deferred.isCompleted) return@setOnImageAvailableListener
                    val plane = image.planes.firstOrNull() ?: run {
                        deferred.complete(null)
                        return@setOnImageAvailableListener
                    }
                    val buffer = plane.buffer
                    val pixelStride = plane.pixelStride
                    val rowStride = plane.rowStride
                    val rowPadding = rowStride - pixelStride * targetWidth
                    val paddedWidth = targetWidth + (rowPadding / pixelStride).coerceAtLeast(0)

                    val rawBmp = Bitmap.createBitmap(paddedWidth, targetHeight, Bitmap.Config.ARGB_8888)
                    rawBmp.copyPixelsFromBuffer(buffer)
                    val croppedBmp = if (paddedWidth > targetWidth) {
                        Bitmap.createBitmap(rawBmp, 0, 0, targetWidth, targetHeight).also {
                            rawBmp.recycle()
                        }
                    } else {
                        rawBmp
                    }

                    val out = ByteArrayOutputStream()
                    croppedBmp.compress(Bitmap.CompressFormat.JPEG, 55, out)
                    croppedBmp.recycle()
                    val encoded = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
                    deferred.complete(encoded)
                } catch (_: Throwable) {
                    if (!deferred.isCompleted) deferred.complete(null)
                } finally {
                    image.close()
                }
            }, handler)

            virtualDisplay = projection.createVirtualDisplay(
                "NexPilotCapture",
                targetWidth,
                targetHeight,
                densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader.surface,
                null,
                handler,
            )

            withTimeoutOrNull(CAPTURE_TIMEOUT_MS) {
                deferred.await()
            }
        } catch (_: SecurityException) {
            mediaProjection = null
            ControlStateHolder.setMediaProjectionActive(false)
            null
        } catch (_: Exception) {
            null
        } finally {
            runCatching { virtualDisplay?.release() }
            runCatching { imageReader?.setOnImageAvailableListener(null, null) }
            runCatching { imageReader?.close() }
        }
    }

    private fun activateControlSession() {
        handsFreeActive = true
        ControlStateHolder.setServiceActive(true)
        serviceScope.launch {
            prefsStore.setServiceActive(true)
            val snapshot = prefsStore.getSnapshot()
            ControlStateHolder.setActiveVoiceLocale(snapshot.preferredSpeechLocale)
        }

        if (Settings.canDrawOverlays(this)) {
            showCursorOverlay()
            showSideHandleOverlay()
        }

        observeActionEvents()
        NexPilotWidgetProvider.requestRefreshAll(this)
        NexPilotTileService.requestRefresh(this)

        // Immediately greet on Home Screen and open hands-free listening inside UtteranceProgressListener.onDone
        if (!greetingStarted) {
            greetingStarted = true
            isExecutingGoal = false
            ControlStateHolder.setLifecycleState(AgentLifecycleState.GREETING)
            ControlStateHolder.updateLastAction("How can I help you?")
            mainHandler.postDelayed({
                if (handsFreeActive) {
                    voiceManager.speak("How can I help you?") {
                        scheduleListeningRestart(POST_TTS_SETTLE_DELAY_MS)
                    }
                }
            }, 220L)
        }
    }

    private fun observeActionEvents() {
        if (observerStarted) return
        observerStarted = true
        serviceScope.launch {
            ControlStateHolder.state.collect { state ->
                val event = state.actionEvent
                if (event.sequence > lastEventSequence) {
                    lastEventSequence = event.sequence
                    when {
                        event.isError -> cursorView?.triggerErrorFlash()
                        event.isTyping -> cursorView?.triggerTypingPulse()
                        else -> animateCursorMove(
                            sequence = event.sequence,
                            fromX = event.fromX,
                            fromY = event.fromY,
                            toX = event.toX,
                            toY = event.toY,
                            durationMs = event.durationMs,
                            triggerPulse = event.isTap,
                        )
                    }
                }
                cursorView?.updateVoiceState(
                    loopState = state.voiceLoopState,
                    speaking = state.isCursorSpeaking,
                    amplitude = state.speechAmplitude,
                )
                syncConfirmOverlay(state.awaitingConfirmPrompt)
                refreshPanelText()
            }
        }
    }

    private fun dp(value: Int): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP,
        value.toFloat(),
        resources.displayMetrics,
    ).toInt()

    private fun overlayWindowType(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

    private fun showCursorOverlay() {
        if (cursorView != null) return
        val sizePx = dp(64)
        val startX = resources.displayMetrics.widthPixels / 2 - sizePx / 2
        val startY = resources.displayMetrics.heightPixels / 2 - sizePx / 2
        ControlStateHolder.setInitialCursorPosition(
            (startX + sizePx / 2).toFloat(),
            (startY + sizePx / 2).toFloat(),
        )

        val params = WindowManager.LayoutParams(
            sizePx,
            sizePx,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = startX
            y = startY
        }
        val view = OverlayMascotView(this)
        cursorParams = params
        cursorView = view
        try {
            windowManager.addView(view, params)
        } catch (_: Exception) {
            cursorView = null
        }
    }

    private fun animateCursorMove(
        sequence: Long,
        fromX: Float,
        fromY: Float,
        toX: Float,
        toY: Float,
        durationMs: Long,
        triggerPulse: Boolean,
    ) {
        val view = cursorView ?: run {
            ControlStateHolder.notifyCursorAnimationFinished(sequence)
            return
        }
        val params = cursorParams ?: run {
            ControlStateHolder.notifyCursorAnimationFinished(sequence)
            return
        }
        val half = params.width / 2f
        var pulsed = false

        cursorMoveAnimator?.cancel()
        cursorMoveAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = durationMs.coerceIn(140L, 1200L)
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener { anim ->
                val f = anim.animatedValue as Float
                params.x = (fromX + (toX - fromX) * f - half).toInt()
                params.y = (fromY + (toY - fromY) * f - half).toInt()
                try {
                    windowManager.updateViewLayout(view, params)
                } catch (_: Exception) {
                }
                if (triggerPulse && !pulsed && f >= 0.96f) {
                    pulsed = true
                    view.triggerClickPulse()
                }
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    ControlStateHolder.notifyCursorAnimationFinished(sequence)
                }

                override fun onAnimationCancel(animation: Animator) {
                    ControlStateHolder.notifyCursorAnimationFinished(sequence)
                }
            })
            start()
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun showSideHandleOverlay() {
        if (handleView != null) return

        val handleWidth = dp(22)
        val handleHeight = dp(64)
        val params = WindowManager.LayoutParams(
            handleWidth,
            handleHeight,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = 0
            y = resources.displayMetrics.heightPixels / 3
        }

        val bar = View(this).apply {
            setBackgroundResource(R.drawable.overlay_handle_bg)
            contentDescription = getString(R.string.cd_more_options)
        }

        var initialY = 0
        var touchStartY = 0f
        var moved = false

        bar.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialY = params.y
                    touchStartY = event.rawY
                    moved = false
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val deltaY = event.rawY - touchStartY
                    if (abs(deltaY) > dp(6)) moved = true
                    if (moved) {
                        val maxY = (resources.displayMetrics.heightPixels - handleHeight - dp(32)).coerceAtLeast(dp(48))
                        params.y = (initialY + deltaY.toInt()).coerceIn(dp(48), maxY)
                        try {
                            windowManager.updateViewLayout(bar, params)
                        } catch (_: Exception) {
                        }
                    }
                    true
                }

                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        toggleCompactPanel()
                    }
                    true
                }

                else -> false
            }
        }

        handleParams = params
        handleView = bar
        try {
            windowManager.addView(bar, params)
        } catch (_: Exception) {
            handleView = null
        }
    }

    private fun syncConfirmOverlay(prompt: String?) {
        if (prompt == lastConfirmPrompt) return
        lastConfirmPrompt = prompt
        confirmOverlayView?.let {
            runCatching { windowManager.removeView(it) }
        }
        confirmOverlayView = null

        if (prompt.isNullOrBlank() || !Settings.canDrawOverlays(this)) return

        val params = WindowManager.LayoutParams(
            dp(296),
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = dp(92)
        }

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.overlay_panel_bg)
            setPadding(dp(18), dp(16), dp(18), dp(16))
        }

        val title = TextView(this).apply {
            text = "Confirm Action"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        }

        val body = TextView(this).apply {
            text = prompt
            setTextColor(Color.parseColor("#CBD5E1"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setPadding(0, dp(6), 0, dp(14))
        }

        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val cancelBtn = TextView(this).apply {
            text = getString(R.string.btn_cancel)
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#232A3B"))
                cornerRadius = dp(20).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(0, dp(48), 1f).apply {
                marginEnd = dp(10)
            }
            setOnClickListener {
                pauseHandsFreeForGoal()
                agentController.confirmPendingAction(false)
            }
        }

        val approveBtn = TextView(this).apply {
            text = getString(R.string.btn_approve)
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#05070B"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            background = GradientDrawable().apply {
                setColor(Color.WHITE)
                cornerRadius = dp(20).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(0, dp(48), 1f)
            setOnClickListener {
                pauseHandsFreeForGoal()
                isExecutingGoal = true
                agentController.confirmPendingAction(true)
            }
        }

        actions.addView(cancelBtn)
        actions.addView(approveBtn)
        card.addView(title)
        card.addView(body)
        card.addView(actions)

        confirmOverlayView = card
        runCatching { windowManager.addView(card, params) }.onFailure {
            confirmOverlayView = null
        }
    }

    private fun toggleCompactPanel() {
        if (panelView != null) {
            hideCompactPanel()
        } else {
            showCompactPanel()
        }
    }

    private fun cycleVoiceLanguage() {
        val current = ControlStateHolder.state.value.activeVoiceLocale
        val idx = VOICE_LOCALES.indexOfFirst { it.first.equals(current, ignoreCase = true) }
        val next = VOICE_LOCALES[(idx + 1) % VOICE_LOCALES.size]
        ControlStateHolder.setActiveVoiceLocale(next.first)
        serviceScope.launch {
            prefsStore.setPreferredSpeechLocale(next.first)
        }
        refreshPanelText()
        if (handsFreeActive && !isExecutingGoal && !ControlStateHolder.state.value.isCursorSpeaking) {
            pauseHandsFreeForGoal()
            mainHandler.postDelayed({ startHandsFreeListening() }, 180L)
        }
    }

    private fun showCompactPanel() {
        if (panelView != null) return
        val params = WindowManager.LayoutParams(
            dp(244),
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = dp(28)
            y = ((handleParams?.y ?: (resources.displayMetrics.heightPixels / 3)) - dp(12))
                .coerceAtLeast(dp(56))
        }

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.overlay_panel_bg)
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }

        val header = TextView(this).apply {
            text = getString(R.string.brand_full)
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        }

        val status = TextView(this).apply {
            setTextColor(Color.parseColor("#94A3B8"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, dp(4), 0, dp(10))
        }
        panelStatusText = status

        val langChip = TextView(this).apply {
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#E2E8F0"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#161D2C"))
                setStroke(dp(1), Color.parseColor("#2A354C"))
                cornerRadius = dp(20).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(48),
            ).apply {
                bottomMargin = dp(10)
            }
            setOnClickListener {
                cycleVoiceLanguage()
            }
        }
        panelLangChip = langChip

        val voiceBtn = TextView(this).apply {
            text = if (isListeningVoice) "Listening..." else "Hands-Free Active"
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#7DD3FC"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#182235"))
                setStroke(dp(1), Color.parseColor("#2E4466"))
                cornerRadius = dp(20).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(48),
            ).apply {
                bottomMargin = dp(10)
            }
            setOnClickListener {
                startHandsFreeListening()
            }
        }
        panelVoiceButton = voiceBtn

        val historyBtn = TextView(this).apply {
            text = getString(R.string.history_title)
            contentDescription = getString(R.string.cd_history_button)
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#E2E8F0"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#1B2330"))
                setStroke(dp(1), Color.parseColor("#2B3549"))
                cornerRadius = dp(20).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(48),
            ).apply {
                bottomMargin = dp(10)
            }
            setOnClickListener {
                hideCompactPanel()
                val historyIntent = Intent(this@NexPilotControlService, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                    putExtra(MainActivity.EXTRA_OPEN_HISTORY, true)
                }
                startActivity(historyIntent)
            }
        }

        val buttonsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val settingsBtn = TextView(this).apply {
            text = "Settings"
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#232A3B"))
                cornerRadius = dp(20).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(0, dp(48), 1f).apply {
                marginEnd = dp(8)
            }
            setOnClickListener {
                hideCompactPanel()
                val settingsIntent = Intent(this@NexPilotControlService, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                    putExtra(MainActivity.EXTRA_OPEN_SETTINGS, true)
                }
                startActivity(settingsIntent)
            }
        }

        val stopBtn = TextView(this).apply {
            text = getString(R.string.stop_button_label)
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#05070B"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            background = GradientDrawable().apply {
                setColor(Color.WHITE)
                cornerRadius = dp(20).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(0, dp(48), 1f)
            setOnClickListener {
                hideCompactPanel()
                shutdownCleanly()
                stopSelf()
            }
        }

        buttonsRow.addView(settingsBtn)
        buttonsRow.addView(stopBtn)

        container.addView(header)
        container.addView(status)
        container.addView(langChip)
        container.addView(voiceBtn)
        container.addView(historyBtn)
        container.addView(buttonsRow)

        panelView = container
        refreshPanelText()
        try {
            windowManager.addView(container, params)
        } catch (_: Exception) {
            panelView = null
        }
    }

    private fun isMediaPlayingNow(): Boolean = runCatching {
        audioManager?.isMusicActive == true
    }.getOrDefault(false)

    private fun destroySpeechRecognizer() {
        recognizerListenerAttached = false
        val old = speechRecognizer
        speechRecognizer = null
        runCatching {
            old?.cancel()
            old?.destroy()
        }
    }

    private fun ensureSpeechRecognizer(): SpeechRecognizer? {
        speechRecognizer?.let { return it }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) return null
        val recognizer = SpeechRecognizer.createSpeechRecognizer(this)
        recognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                if (speechRecognizer !== recognizer) return
                isRecognizerStarting = false
                isListeningVoice = true
                backoffMs = INITIAL_BACKOFF_DELAY_MS
                consecutiveAudioErrors = 0
                vadGate.reset()
                agentController.markListening()
                ControlStateHolder.setHandsFreeListening(true)
                ControlStateHolder.updateSpeechActivity(detected = false, amplitude = 0f)
                ControlStateHolder.updateLastAction("Listening...")
                refreshPanelText()
            }

            override fun onBeginningOfSpeech() {
                if (speechRecognizer !== recognizer) return
                consecutiveSilentTimeouts = 0
                val (detected, amp) = vadGate.onRmsSample(
                    rmsdB = if (isMediaPlayingNow()) 6.0f else 4.0f,
                    isMediaPlaying = isMediaPlayingNow(),
                )
                if (detected) {
                    ControlStateHolder.updateSpeechActivity(detected = true, amplitude = amp)
                }
            }

            override fun onRmsChanged(rmsdB: Float) {
                if (!isListeningVoice || speechRecognizer !== recognizer) return
                val (detected, amp) = vadGate.onRmsSample(
                    rmsdB = rmsdB,
                    isMediaPlaying = isMediaPlayingNow(),
                )
                ControlStateHolder.updateSpeechActivity(detected = detected, amplitude = amp)
            }

            override fun onBufferReceived(buffer: ByteArray?) {}

            override fun onEndOfSpeech() {
                if (speechRecognizer !== recognizer) return
                isRecognizerStarting = false
                isListeningVoice = false
                vadGate.reset()
                ControlStateHolder.updateSpeechActivity(detected = false, amplitude = 0f)
                ControlStateHolder.setHandsFreeListening(false)
                refreshPanelText()
            }

            override fun onError(error: Int) {
                if (speechRecognizer !== recognizer) return
                val sessionId = sessionGuard.currentSessionId()
                if (sessionGuard.shouldIgnoreError(sessionId)) return
                isRecognizerStarting = false
                isListeningVoice = false
                vadGate.reset()
                ControlStateHolder.updateSpeechActivity(detected = false, amplitude = 0f)
                ControlStateHolder.setHandsFreeListening(false)

                if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
                    micPermissionVerified = false
                    ControlStateHolder.updateLastAction("Microphone permission needed")
                    refreshPanelText()
                    return
                }

                if (error == SpeechRecognizer.ERROR_AUDIO) {
                    consecutiveAudioErrors += 1
                    destroySpeechRecognizer()
                    if (consecutiveAudioErrors > MAX_AUDIO_ERROR_RETRIES) {
                        ControlStateHolder.updateLastAction("Microphone error")
                        refreshPanelText()
                        return
                    }
                }

                if (error == SpeechRecognizer.ERROR_CLIENT || error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY) {
                    destroySpeechRecognizer()
                }

                if (error == SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED ||
                    error == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE
                ) {
                    ControlStateHolder.setActiveVoiceLocale("auto")
                    serviceScope.launch { prefsStore.setPreferredSpeechLocale("auto") }
                    ControlStateHolder.updateLastAction("Switched voice input to Auto")
                }

                refreshPanelText()
                if (handsFreeActive && !isExecutingGoal && !agentController.isBusy() && !ControlStateHolder.state.value.isCursorSpeaking) {
                    val delay = when (error) {
                        SpeechRecognizer.ERROR_NO_MATCH,
                        SpeechRecognizer.ERROR_SPEECH_TIMEOUT,
                        -> {
                            consecutiveSilentTimeouts += 1
                            vadGate.quietRestartDelayMs(consecutiveSilentTimeouts, isMediaPlayingNow())
                        }

                        SpeechRecognizer.ERROR_AUDIO,
                        SpeechRecognizer.ERROR_NETWORK,
                        SpeechRecognizer.ERROR_NETWORK_TIMEOUT,
                        SpeechRecognizer.ERROR_RECOGNIZER_BUSY,
                        SpeechRecognizer.ERROR_CLIENT,
                        SpeechRecognizer.ERROR_SERVER,
                        -> {
                            ControlStateHolder.setVoiceLoopState(VoiceLoopState.ERROR_BACKOFF)
                            backoffMs.also {
                                backoffMs = (backoffMs * 2L).coerceAtMost(MAX_BACKOFF_DELAY_MS)
                            }
                        }

                        else -> QUIET_RESTART_DELAY_MS
                    }
                    scheduleListeningRestart(delay)
                }
            }

            override fun onResults(results: Bundle?) {
                // Reject stale callbacks and duplicate final results for the same session.
                if (speechRecognizer !== recognizer) return
                val sessionId = sessionGuard.currentSessionId()
                if (!sessionGuard.tryAcceptFinalResult(sessionId)) {
                    runCatching { Log.d("NexPilotExec", "speech onResults ignored stale/dup session=$sessionId") }
                    return
                }
                runCatching { Log.d("NexPilotExec", "speech onResults accepted session=$sessionId") }

                isRecognizerStarting = false
                isListeningVoice = false
                backoffMs = INITIAL_BACKOFF_DELAY_MS
                vadGate.reset()
                ControlStateHolder.updateSpeechActivity(detected = false, amplitude = 0f)
                ControlStateHolder.setHandsFreeListening(false)

                val candidates = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                val scores = results?.getFloatArray(SpeechRecognizer.CONFIDENCE_SCORES)
                val spoken = candidates?.firstOrNull()?.trim()
                val topConfidence = scores?.firstOrNull() ?: -1f
                val mediaPlaying = isMediaPlayingNow()

                if (spoken.isNullOrEmpty()) {
                    consecutiveSilentTimeouts += 1
                    scheduleListeningRestart(vadGate.quietRestartDelayMs(consecutiveSilentTimeouts, mediaPlaying))
                    return
                }

                // Ignore low-confidence or filler noise while YouTube/music audio is playing.
                if (vadGate.shouldIgnoreDuringMedia(spoken, topConfidence, mediaPlaying)) {
                    consecutiveSilentTimeouts += 1
                    scheduleListeningRestart(vadGate.quietRestartDelayMs(consecutiveSilentTimeouts, true))
                    return
                }

                consecutiveSilentTimeouts = 0

                // Ask user to repeat instead of executing a guessed low-confidence command.
                if (topConfidence in 0f..vadGate.minConfidenceThreshold(mediaPlaying)) {
                    val lang = agentController.getConversationLanguage()
                    pauseHandsFreeForGoal()
                    ControlStateHolder.updateLastAction(SpeechLanguageManager.repeatCommand(lang))
                    voiceManager.speak(SpeechLanguageManager.repeatCommand(lang)) {
                        scheduleListeningRestart(POST_TTS_SETTLE_DELAY_MS)
                    }
                    return
                }

                ControlStateHolder.setVoiceLoopState(VoiceLoopState.PROCESSING)
                handleRecognizedVoiceCommand(spoken, sessionId)
            }

            // Never execute commands from partial recognition results.
            override fun onPartialResults(partialResults: Bundle?) {
                if (!sessionGuard.shouldExecutePartial()) return
            }
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        speechRecognizer = recognizer
        recognizerListenerAttached = true
        return recognizer
    }

    private fun startHandsFreeListening() {
        mainHandler.removeCallbacks(restartListeningRunnable)
        if (!handsFreeActive ||
            isExecutingGoal ||
            agentController.isBusy() ||
            isListeningVoice ||
            isRecognizerStarting ||
            ControlStateHolder.state.value.isCursorSpeaking
        ) {
            return
        }
        // Check RECORD_AUDIO only until verified once (avoids redundant OS checks on every turn).
        if (!micPermissionVerified) {
            val micGranted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.RECORD_AUDIO,
            ) == PackageManager.PERMISSION_GRANTED
            if (!micGranted) {
                ControlStateHolder.setHandsFreeListening(false)
                ControlStateHolder.updateLastAction("Microphone access needed")
                refreshPanelText()
                return
            }
            micPermissionVerified = true
        }
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { startHandsFreeListening() }
            return
        }

        val recognizer = ensureSpeechRecognizer()
        if (recognizer == null) {
            ControlStateHolder.setHandsFreeListening(false)
            ControlStateHolder.updateLastAction("Voice input unavailable")
            refreshPanelText()
            return
        }

        isRecognizerStarting = true
        val newSessionId = sessionGuard.beginSession()
        runCatching { Log.d("NexPilotExec", "speech startListening session=$newSessionId") }
        try {
            val activeLocale = ControlStateHolder.state.value.activeVoiceLocale
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1_400L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 950L)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)

                if (activeLocale == "auto" || activeLocale.isBlank()) {
                    val convoLang = agentController.getConversationLanguage()
                    val defaultTag = Locale.getDefault().toLanguageTag()
                    val autoPrimaryLocale = when {
                        convoLang == com.example.control.SupportedLang.TE -> "te-IN"
                        convoLang == com.example.control.SupportedLang.HI -> "hi-IN"
                        convoLang == com.example.control.SupportedLang.BN -> "bn-IN"
                        convoLang == com.example.control.SupportedLang.MR -> "mr-IN"
                        defaultTag.startsWith("te", ignoreCase = true) -> "te-IN"
                        defaultTag.endsWith("-IN", ignoreCase = true) -> defaultTag
                        else -> "en-IN"
                    }
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, autoPrimaryLocale)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, autoPrimaryLocale)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        putExtra(
                            RecognizerIntent.EXTRA_ENABLE_LANGUAGE_SWITCH,
                            RecognizerIntent.LANGUAGE_SWITCH_HIGH_PRECISION,
                        )
                        putStringArrayListExtra(
                            RecognizerIntent.EXTRA_LANGUAGE_SWITCH_ALLOWED_LANGUAGES,
                            arrayListOf("te-IN", "en-IN", "hi-IN", "ta-IN", "kn-IN", "ml-IN", "bn-IN", "mr-IN"),
                        )
                    }
                } else {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, activeLocale)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, activeLocale)
                }
            }
            recognizer.startListening(intent)
        } catch (_: Exception) {
            isRecognizerStarting = false
            isListeningVoice = false
            destroySpeechRecognizer()
            ControlStateHolder.setHandsFreeListening(false)
            if (handsFreeActive && !isExecutingGoal && !ControlStateHolder.state.value.isCursorSpeaking) {
                mainHandler.removeCallbacks(restartListeningRunnable)
                mainHandler.postDelayed(restartListeningRunnable, QUIET_RESTART_DELAY_MS)
            }
        }
    }

    private fun maybeSwitchVoiceLocale(spoken: String): String? {
        val lower = spoken.lowercase(Locale.ROOT).trim()
        return when {
            lower == "switch to telugu" || lower == "speak telugu" || lower == "తెలుగు లోకి మార్చు" -> "te-IN"
            lower == "switch to hindi" || lower == "speak hindi" -> "hi-IN"
            lower == "switch to tamil" || lower == "speak tamil" -> "ta-IN"
            lower == "switch to kannada" || lower == "speak kannada" -> "kn-IN"
            lower == "switch to malayalam" || lower == "speak malayalam" -> "ml-IN"
            lower == "switch to bengali" || lower == "speak bengali" -> "bn-IN"
            lower == "switch to marathi" || lower == "speak marathi" -> "mr-IN"
            lower == "switch to english" || lower == "speak english" -> "en-IN"
            lower == "switch to auto" || lower == "auto language" -> "auto"
            else -> null
        }
    }

    private fun handleRecognizedVoiceCommand(spoken: String, recognitionSessionId: Long = 0L) {
        val lowerTrimmed = spoken.lowercase(Locale.ROOT).trim().replace(Regex("[.,!?।]+$"), "")
        if (lowerTrimmed in setOf(
                "stop nexpilot", "stop nex pilot", "exit nexpilot", "shutdown nexpilot",
                "నెక్స్ పైలట్ ఆపు", "నెక్స్‌పైలట్ ఆపు", "नेक्सपायलट बंद करो",
            )
        ) {
            val lang = SpeechLanguageManager.detectLanguage(spoken)
            pauseHandsFreeForGoal()
            voiceManager.speak(SpeechLanguageManager.stopped(lang)) {
                shutdownCleanly()
                stopSelf()
            }
            return
        }

        val newLocale = maybeSwitchVoiceLocale(spoken)
        if (newLocale != null) {
            ControlStateHolder.setActiveVoiceLocale(newLocale)
            serviceScope.launch { prefsStore.setPreferredSpeechLocale(newLocale) }
            val targetLang = SpeechLanguageManager.fromBcp47OrAuto(newLocale)
                ?: SpeechLanguageManager.detectLanguage(spoken)
            val label = VOICE_LOCALES.firstOrNull { it.first == newLocale }?.second ?: newLocale
            pauseHandsFreeForGoal()
            voiceManager.speak(SpeechLanguageManager.localeSwitched(targetLang, label)) {
                scheduleListeningRestart(POST_TTS_SETTLE_DELAY_MS)
            }
            return
        }

        val pendingConfirm = ControlStateHolder.state.value.awaitingConfirmPrompt
        if (!pendingConfirm.isNullOrBlank()) {
            when {
                SpeechLanguageManager.isAffirmative(spoken) -> {
                    pauseHandsFreeForGoal()
                    isExecutingGoal = true
                    agentController.confirmPendingAction(true)
                    return
                }

                SpeechLanguageManager.isNegative(spoken) -> {
                    pauseHandsFreeForGoal()
                    agentController.confirmPendingAction(false)
                    return
                }
            }
        }

        if (isExecutingGoal || agentController.isBusy()) {
            return
        }

        hideCompactPanel()
        pauseHandsFreeForGoal()
        ControlStateHolder.setLifecycleState(AgentLifecycleState.PROCESSING_COMMAND)
        isExecutingGoal = true
        val acceptedId = agentController.startGoal(
            userGoal = spoken,
            recognitionSessionId = recognitionSessionId,
        )
        if (acceptedId == null) {
            isExecutingGoal = agentController.isBusy()
            if (!isExecutingGoal) {
                scheduleListeningRestart(QUIET_RESTART_DELAY_MS)
            }
        }
    }

    private fun pauseHandsFreeForGoal() {
        mainHandler.removeCallbacks(restartListeningRunnable)
        sessionGuard.invalidateActiveSession()
        isRecognizerStarting = false
        isListeningVoice = false
        vadGate.reset()
        ControlStateHolder.updateSpeechActivity(detected = false, amplitude = 0f)
        ControlStateHolder.setHandsFreeListening(false)
        // Cancel current recognition turn WITHOUT destroying the reused SpeechRecognizer instance.
        runCatching { speechRecognizer?.cancel() }
    }

    private fun refreshPanelText() {
        val s = ControlStateHolder.state.value
        val a11yStatus = if (NexPilotAccessibilityService.instance != null) "A11y OK" else "A11y Off"
        val screenStatus = if (s.hasMediaProjection) "Screen OK" else "Screen Off"
        val voiceState = when (s.voiceLoopState) {
            VoiceLoopState.LISTENING -> "Listening"
            VoiceLoopState.SPEECH_DETECTED -> "Hearing..."
            VoiceLoopState.PROCESSING -> "Thinking"
            VoiceLoopState.SPEAKING -> "Speaking"
            VoiceLoopState.EXECUTING -> "Working"
            VoiceLoopState.COMPLETED -> "Done"
            VoiceLoopState.AWAITING_APPROVAL -> "Confirm"
            VoiceLoopState.ERROR_BACKOFF -> "Retrying"
            VoiceLoopState.IDLE -> "Ready"
            VoiceLoopState.STOPPED -> "Stopped"
        }
        panelStatusText?.text = "$a11yStatus • $screenStatus • $voiceState"
        panelVoiceButton?.text = when (s.voiceLoopState) {
            VoiceLoopState.SPEECH_DETECTED -> "Hearing voice..."
            VoiceLoopState.LISTENING -> "Listening (quiet)"
            else -> "Hands-Free Active"
        }
        panelLangChip?.text = VOICE_LOCALES.firstOrNull {
            it.first.equals(s.activeVoiceLocale, ignoreCase = true)
        }?.second ?: "Voice: Auto"
    }

    private fun hideCompactPanel() {
        panelView?.let {
            try {
                windowManager.removeView(it)
            } catch (_: Exception) {
            }
        }
        panelView = null
        panelStatusText = null
        panelLangChip = null
        panelVoiceButton = null
    }

    private fun removeOverlays() {
        cursorMoveAnimator?.cancel()
        hideCompactPanel()
        confirmOverlayView?.let {
            runCatching { windowManager.removeView(it) }
        }
        confirmOverlayView = null
        lastConfirmPrompt = null
        cursorView?.let {
            it.setSpeaking(false)
            try {
                windowManager.removeView(it)
            } catch (_: Exception) {
            }
        }
        cursorView = null
        handleView?.let {
            try {
                windowManager.removeView(it)
            } catch (_: Exception) {
            }
        }
        handleView = null
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                NOTIFICATION_CHANNEL_ID,
                getString(R.string.notification_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = getString(R.string.notification_channel_description)
                setShowBadge(false)
            }
            val nm = getSystemService(NotificationManager::class.java)
            nm?.createNotificationChannel(channel)
        }
    }

    private fun buildActiveNotification(): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(MainActivity.EXTRA_OPEN_SETTINGS, true)
        }
        val contentPi = PendingIntent.getActivity(
            this,
            100,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stopIntent = Intent(this, NexPilotControlService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPi = PendingIntent.getService(
            this,
            101,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        return NotificationCompat.Builder(this, NOTIFICATION_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_nexpilot)
            .setContentTitle(getString(R.string.notification_title_active))
            .setContentText(getString(R.string.notification_text_active))
            .setOngoing(true)
            .setContentIntent(contentPi)
            .addAction(0, getString(R.string.stop_button_label), stopPi)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun shutdownCleanly() {
        handsFreeActive = false
        isExecutingGoal = false
        greetingStarted = false
        consecutiveAudioErrors = 0
        pauseHandsFreeForGoal()
        destroySpeechRecognizer()
        if (::agentController.isInitialized) {
            agentController.stop()
        }
        if (::voiceManager.isInitialized) {
            voiceManager.shutdown()
        }
        removeOverlays()
        runCatching { mediaProjection?.stop() }
        mediaProjection = null
        ControlStateHolder.setMediaProjectionActive(false)
        ControlStateHolder.setServiceActive(false)
        serviceScope.launch {
            prefsStore.setServiceActive(false)
        }
        NexPilotWidgetProvider.requestRefreshAll(this)
        NexPilotTileService.requestRefresh(this)
    }

    override fun onDestroy() {
        shutdownCleanly()
        runCatching { captureThread?.quitSafely() }
        captureThread = null
        captureHandler = null
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
