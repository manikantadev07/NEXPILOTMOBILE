package com.example.control

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

enum class VoiceLoopState {
    STOPPED,
    IDLE,
    SPEAKING,
    LISTENING,
    SPEECH_DETECTED,
    PROCESSING,
    EXECUTING,
    COMPLETED,
    AWAITING_APPROVAL,
    ERROR_BACKOFF,
}

enum class AgentLifecycleState {
    IDLE,
    REQUESTING_PERMISSION,
    STARTING_SERVICE,
    CAPTURING_SCREEN,
    GREETING,
    LISTENING,
    PROCESSING_COMMAND,
    EXECUTING_ACTION,
    SPEAKING,
    AWAITING_APPROVAL,
    RECOVERING,
    STOPPED,
}

data class CursorActionEvent(
    val sequence: Long = 0L,
    val fromX: Float = 0f,
    val fromY: Float = 0f,
    val toX: Float = 0f,
    val toY: Float = 0f,
    val isTap: Boolean = false,
    val isSwipe: Boolean = false,
    val isTyping: Boolean = false,
    val isError: Boolean = false,
    val durationMs: Long = 300L,
)

data class ControlRuntimeState(
    val isServiceActive: Boolean = false,
    val accessibilityConnected: Boolean = false,
    val hasMediaProjection: Boolean = false,
    val cursorX: Float = 540f,
    val cursorY: Float = 960f,
    val isCursorSpeaking: Boolean = false,
    val isHandsFreeListening: Boolean = false,
    val speechAmplitude: Float = 0f,
    val voiceLoopState: VoiceLoopState = VoiceLoopState.STOPPED,
    val lifecycleState: AgentLifecycleState = AgentLifecycleState.STOPPED,
    val awaitingConfirmPrompt: String? = null,
    val lastActionSummary: String = "Ready",
    val activeVoiceLocale: String = "auto",
    val actionEvent: CursorActionEvent = CursorActionEvent(),
)

object ControlStateHolder {
    private val _state = MutableStateFlow(ControlRuntimeState())
    val state: StateFlow<ControlRuntimeState> = _state.asStateFlow()

    private val arrivalWaiters = ConcurrentHashMap<Long, CompletableDeferred<Unit>>()

    fun setServiceActive(active: Boolean) {
        _state.update {
            it.copy(
                isServiceActive = active,
                hasMediaProjection = if (!active) false else it.hasMediaProjection,
                isHandsFreeListening = if (!active) false else it.isHandsFreeListening,
                voiceLoopState = if (active) VoiceLoopState.IDLE else VoiceLoopState.STOPPED,
                lifecycleState = if (active) AgentLifecycleState.STARTING_SERVICE else AgentLifecycleState.STOPPED,
                awaitingConfirmPrompt = if (!active) null else it.awaitingConfirmPrompt,
                lastActionSummary = if (active) "Active" else "Stopped",
            )
        }
        if (!active) {
            arrivalWaiters.values.forEach { it.complete(Unit) }
            arrivalWaiters.clear()
        }
    }

    fun setMediaProjectionActive(active: Boolean) {
        _state.update {
            it.copy(
                hasMediaProjection = active,
                lifecycleState = if (active && it.isServiceActive) {
                    AgentLifecycleState.CAPTURING_SCREEN
                } else {
                    it.lifecycleState
                },
            )
        }
    }

    fun setLifecycleState(lifecycle: AgentLifecycleState) {
        _state.update { it.copy(lifecycleState = lifecycle) }
    }

    fun setAccessibilityConnected(connected: Boolean) {
        _state.update { it.copy(accessibilityConnected = connected) }
    }

    fun setInitialCursorPosition(x: Float, y: Float) {
        _state.update { it.copy(cursorX = x, cursorY = y) }
    }

    fun setCursorSpeaking(speaking: Boolean) {
        _state.update { prev ->
            val nextLoop = when {
                !prev.isServiceActive -> VoiceLoopState.STOPPED
                speaking -> VoiceLoopState.SPEAKING
                prev.awaitingConfirmPrompt != null -> VoiceLoopState.AWAITING_APPROVAL
                prev.isHandsFreeListening -> VoiceLoopState.LISTENING
                prev.voiceLoopState == VoiceLoopState.SPEAKING -> VoiceLoopState.IDLE
                else -> prev.voiceLoopState
            }
            val nextLifecycle = when {
                !prev.isServiceActive -> AgentLifecycleState.STOPPED
                speaking && prev.lifecycleState == AgentLifecycleState.GREETING -> AgentLifecycleState.GREETING
                speaking -> AgentLifecycleState.SPEAKING
                prev.awaitingConfirmPrompt != null -> AgentLifecycleState.AWAITING_APPROVAL
                prev.isHandsFreeListening -> AgentLifecycleState.LISTENING
                else -> AgentLifecycleState.IDLE
            }
            prev.copy(
                isCursorSpeaking = speaking,
                voiceLoopState = nextLoop,
                lifecycleState = nextLifecycle,
            )
        }
    }

    fun setHandsFreeListening(listening: Boolean) {
        _state.update { prev ->
            val nextLoop = when {
                !prev.isServiceActive -> VoiceLoopState.STOPPED
                listening -> VoiceLoopState.LISTENING
                prev.isCursorSpeaking -> VoiceLoopState.SPEAKING
                prev.awaitingConfirmPrompt != null -> VoiceLoopState.AWAITING_APPROVAL
                prev.voiceLoopState == VoiceLoopState.LISTENING -> VoiceLoopState.IDLE
                else -> prev.voiceLoopState
            }
            val nextLifecycle = when {
                !prev.isServiceActive -> AgentLifecycleState.STOPPED
                listening -> AgentLifecycleState.LISTENING
                prev.isCursorSpeaking -> AgentLifecycleState.SPEAKING
                prev.awaitingConfirmPrompt != null -> AgentLifecycleState.AWAITING_APPROVAL
                else -> prev.lifecycleState
            }
            prev.copy(
                isHandsFreeListening = listening,
                voiceLoopState = nextLoop,
                lifecycleState = nextLifecycle,
            )
        }
    }

    fun setVoiceLoopState(loopState: VoiceLoopState) {
        _state.update { prev ->
            val lifecycle = when (loopState) {
                VoiceLoopState.STOPPED -> AgentLifecycleState.STOPPED
                VoiceLoopState.IDLE -> AgentLifecycleState.IDLE
                VoiceLoopState.SPEAKING -> AgentLifecycleState.SPEAKING
                VoiceLoopState.LISTENING -> AgentLifecycleState.LISTENING
                VoiceLoopState.SPEECH_DETECTED -> AgentLifecycleState.LISTENING
                VoiceLoopState.PROCESSING -> AgentLifecycleState.PROCESSING_COMMAND
                VoiceLoopState.EXECUTING -> AgentLifecycleState.EXECUTING_ACTION
                VoiceLoopState.COMPLETED -> AgentLifecycleState.IDLE
                VoiceLoopState.AWAITING_APPROVAL -> AgentLifecycleState.AWAITING_APPROVAL
                VoiceLoopState.ERROR_BACKOFF -> AgentLifecycleState.RECOVERING
            }
            prev.copy(
                voiceLoopState = loopState,
                lifecycleState = lifecycle,
                isHandsFreeListening = loopState == VoiceLoopState.LISTENING || loopState == VoiceLoopState.SPEECH_DETECTED,
                speechAmplitude = if (loopState == VoiceLoopState.SPEECH_DETECTED) prev.speechAmplitude else 0f,
            )
        }
    }

    fun updateSpeechActivity(detected: Boolean, amplitude: Float) {
        _state.update { prev ->
            if (!prev.isServiceActive || prev.isCursorSpeaking) return@update prev
            if (prev.voiceLoopState != VoiceLoopState.LISTENING && prev.voiceLoopState != VoiceLoopState.SPEECH_DETECTED) {
                return@update prev
            }
            val nextLoop = if (detected) VoiceLoopState.SPEECH_DETECTED else VoiceLoopState.LISTENING
            val nextAmp = if (detected) amplitude.coerceIn(0f, 1f) else 0f
            if (prev.voiceLoopState == nextLoop && !isSignificantAmplitudeChange(prev.speechAmplitude, nextAmp)) {
                return@update prev
            }
            prev.copy(
                voiceLoopState = nextLoop,
                isHandsFreeListening = true,
                speechAmplitude = nextAmp,
            )
        }
    }

    fun setActiveVoiceLocale(localeTag: String) {
        _state.update { it.copy(activeVoiceLocale = localeTag) }
    }

    fun setAwaitingConfirmPrompt(prompt: String?) {
        _state.update { prev ->
            val nextLoop = when {
                !prev.isServiceActive -> VoiceLoopState.STOPPED
                !prompt.isNullOrBlank() -> VoiceLoopState.AWAITING_APPROVAL
                prev.isCursorSpeaking -> VoiceLoopState.SPEAKING
                prev.isHandsFreeListening -> VoiceLoopState.LISTENING
                else -> VoiceLoopState.IDLE
            }
            val nextLifecycle = when {
                !prev.isServiceActive -> AgentLifecycleState.STOPPED
                !prompt.isNullOrBlank() -> AgentLifecycleState.AWAITING_APPROVAL
                prev.isCursorSpeaking -> AgentLifecycleState.SPEAKING
                prev.isHandsFreeListening -> AgentLifecycleState.LISTENING
                else -> AgentLifecycleState.IDLE
            }
            prev.copy(
                awaitingConfirmPrompt = prompt,
                voiceLoopState = nextLoop,
                lifecycleState = nextLifecycle,
            )
        }
    }

    fun dispatchTapVisual(x: Float, y: Float, durationMs: Long = 300L): Long {
        var seq = 0L
        _state.update { prev ->
            seq = prev.actionEvent.sequence + 1L
            prev.copy(
                cursorX = x,
                cursorY = y,
                lastActionSummary = "Tap (${x.toInt()}, ${y.toInt()})",
                actionEvent = CursorActionEvent(
                    sequence = seq,
                    fromX = prev.cursorX,
                    fromY = prev.cursorY,
                    toX = x,
                    toY = y,
                    isTap = true,
                    isSwipe = false,
                    durationMs = durationMs.coerceIn(140L, 600L),
                ),
            )
        }
        return seq
    }

    suspend fun awaitCursorArrival(sequence: Long, timeoutMs: Long = 450L) {
        val deferred = arrivalWaiters.computeIfAbsent(sequence) { CompletableDeferred() }
        try {
            withTimeoutOrNull(timeoutMs) {
                deferred.await()
            }
        } finally {
            arrivalWaiters.remove(sequence)
        }
    }

    fun notifyCursorAnimationFinished(sequence: Long) {
        arrivalWaiters.remove(sequence)?.complete(Unit)
    }

    fun dispatchTypingVisual(x: Float, y: Float) {
        _state.update { prev ->
            prev.copy(
                cursorX = x,
                cursorY = y,
                actionEvent = CursorActionEvent(
                    sequence = prev.actionEvent.sequence + 1L,
                    fromX = prev.cursorX,
                    fromY = prev.cursorY,
                    toX = x,
                    toY = y,
                    isTap = false,
                    isSwipe = false,
                    isTyping = true,
                    durationMs = 220L,
                ),
            )
        }
    }

    fun dispatchErrorVisual() {
        _state.update { prev ->
            prev.copy(
                actionEvent = CursorActionEvent(
                    sequence = prev.actionEvent.sequence + 1L,
                    fromX = prev.cursorX,
                    fromY = prev.cursorY,
                    toX = prev.cursorX,
                    toY = prev.cursorY,
                    isTap = false,
                    isSwipe = false,
                    isError = true,
                    durationMs = 140L,
                ),
            )
        }
    }

    fun dispatchSwipeVisual(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long): Long {
        var seq = 0L
        _state.update { prev ->
            seq = prev.actionEvent.sequence + 1L
            prev.copy(
                cursorX = x2,
                cursorY = y2,
                lastActionSummary = "Swipe (${x1.toInt()},${y1.toInt()}) -> (${x2.toInt()},${y2.toInt()})",
                actionEvent = CursorActionEvent(
                    sequence = seq,
                    fromX = x1,
                    fromY = y1,
                    toX = x2,
                    toY = y2,
                    isTap = false,
                    isSwipe = true,
                    durationMs = durationMs.coerceIn(120L, 1800L),
                ),
            )
        }
        return seq
    }

    fun updateLastAction(summary: String) {
        _state.update { it.copy(lastActionSummary = summary) }
    }
}
