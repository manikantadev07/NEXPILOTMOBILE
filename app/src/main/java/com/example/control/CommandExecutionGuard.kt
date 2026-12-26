package com.example.control

import android.content.Context
import android.os.SystemClock
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

/**
 * Per-action execution status used to prevent blind retries of non-idempotent actions
 * (creating browser tabs, sending messages, submitting forms, creating files, installing apps).
 */
enum class ActionExecutionStatus {
    PENDING,
    STARTED,
    SUCCEEDED,
    FAILED,
    UNKNOWN,
}

enum class ActionIdempotencyClass {
    IDEMPOTENT,
    NON_IDEMPOTENT,
}

data class CommandExecutionRecord(
    val commandId: String,
    val recognitionSessionId: Long,
    val actionId: String,
    val state: CommandExecutionState,
    val stepIndex: Int,
    val actionStatus: ActionExecutionStatus,
    val completionResult: String? = null,
    val updatedAtMs: Long = System.currentTimeMillis(),
)

/**
 * Thread-safe guard for SpeechRecognizer callbacks.
 *
 * Guarantees:
 * - `onPartialResults()` never creates or executes a command.
 * - Only one accepted final `onResults()` callback may create a command event per session.
 * - Stale or duplicated callbacks from earlier recognition sessions are ignored even after
 *   later sessions start.
 */
class SpeechSessionGuard(
    private val maxTrackedSessions: Int = 64,
) {
    private val lock = Any()
    private val sessionSeq = AtomicLong(0L)

    @Volatile
    private var activeSessionId: Long = 0L

    private val acceptedFinalSessionIds = LinkedHashSet<Long>()
    private val acceptedErrorSessionIds = LinkedHashSet<Long>()

    fun currentSessionId(): Long = activeSessionId

    fun beginSession(): Long = synchronized(lock) {
        val id = sessionSeq.incrementAndGet()
        activeSessionId = id
        id
    }

    /**
     * Invalidates the active recognition session (e.g., when pausing/cancelling) so late
     * callbacks from that turn are rejected without blocking future sessions.
     */
    fun invalidateActiveSession() {
        synchronized(lock) {
            activeSessionId = 0L
        }
    }

    fun shouldExecutePartial(): Boolean = false

    /**
     * Atomically accepts a final recognition result for [sessionId] at most once.
     * Returns `false` if the session is stale, already cancelled, or already processed.
     */
    fun tryAcceptFinalResult(sessionId: Long): Boolean = synchronized(lock) {
        if (sessionId <= 0L) return false
        if (sessionId != activeSessionId) return false
        if (acceptedFinalSessionIds.contains(sessionId)) return false
        acceptedFinalSessionIds.add(sessionId)
        trimSet(acceptedFinalSessionIds)
        activeSessionId = 0L
        true
    }

    /**
     * Returns `true` if an `onError` callback for [sessionId] is stale or duplicate and should be ignored.
     */
    fun shouldIgnoreError(sessionId: Long): Boolean = synchronized(lock) {
        if (sessionId <= 0L) return true
        if (sessionId != activeSessionId) return true
        if (acceptedFinalSessionIds.contains(sessionId)) return true
        if (acceptedErrorSessionIds.contains(sessionId)) return true
        acceptedErrorSessionIds.add(sessionId)
        trimSet(acceptedErrorSessionIds)
        activeSessionId = 0L
        false
    }

    private fun trimSet(set: LinkedHashSet<Long>) {
        while (set.size > maxTrackedSessions) {
            val it = set.iterator()
            if (it.hasNext()) {
                it.next()
                it.remove()
            } else {
                break
            }
        }
    }
}

/**
 * Authoritative per-command action & progress-speech guard.
 *
 * Scoped by `commandId` (NOT by permanent command text) so:
 * - One accepted command executes each non-idempotent action ID/key AT MOST ONCE even when
 *   screen trees change, callbacks replay, or steps time out.
 * - An intentional new command later ("Create New Tab" spoken a second time) receives a new
 *   `commandId` and executes cleanly once.
 * - Lightweight TTL persistence records the latest action state for process-recreation
 *   diagnostics and expires automatically after [RECORD_TTL_MS].
 */
class ActionExecutionGuard(
    private val context: Context? = null,
    private val maxTrackedCommands: Int = 48,
) {
    private val lock = Any()
    private val acceptedRecognitionSessions = LinkedHashSet<Long>()
    private val actionStatuses = LinkedHashMap<String, ActionExecutionStatus>()
    private val nonIdempotentKeysByCommand = LinkedHashMap<String, MutableSet<String>>()
    private val spokenProgressKeysByCommand = LinkedHashMap<String, MutableSet<String>>()
    private val latestRecordsByCommand = LinkedHashMap<String, CommandExecutionRecord>()

    fun tryAcceptRecognitionSession(recognitionSessionId: Long): Boolean = synchronized(lock) {
        if (recognitionSessionId <= 0L) return true
        if (acceptedRecognitionSessions.contains(recognitionSessionId)) return false
        acceptedRecognitionSessions.add(recognitionSessionId)
        while (acceptedRecognitionSessions.size > maxTrackedCommands * 2) {
            val it = acceptedRecognitionSessions.iterator()
            if (it.hasNext()) {
                it.next()
                it.remove()
            } else {
                break
            }
        }
        true
    }

    fun tryStartAction(
        commandId: String,
        actionId: String,
        idempotency: ActionIdempotencyClass,
        nonIdempotentKey: String? = null,
    ): Boolean = synchronized(lock) {
        val current = actionStatuses[actionId] ?: ActionExecutionStatus.PENDING
        if (current == ActionExecutionStatus.STARTED || current == ActionExecutionStatus.SUCCEEDED) {
            return false
        }
        if (idempotency == ActionIdempotencyClass.NON_IDEMPOTENT && current == ActionExecutionStatus.UNKNOWN) {
            return false
        }
        if (idempotency == ActionIdempotencyClass.NON_IDEMPOTENT && !nonIdempotentKey.isNullOrBlank()) {
            val usedKeys = nonIdempotentKeysByCommand.getOrPut(commandId) { mutableSetOf() }
            if (usedKeys.contains(nonIdempotentKey)) {
                return false
            }
            usedKeys.add(nonIdempotentKey)
        }
        actionStatuses[actionId] = ActionExecutionStatus.STARTED
        trimMapsLocked()
        true
    }

    fun markActionStatus(
        commandId: String,
        actionId: String,
        status: ActionExecutionStatus,
    ) {
        synchronized(lock) {
            actionStatuses[actionId] = status
            val existing = latestRecordsByCommand[commandId]
            if (existing != null) {
                val updated = existing.copy(
                    actionId = actionId,
                    actionStatus = status,
                    updatedAtMs = System.currentTimeMillis(),
                )
                latestRecordsByCommand[commandId] = updated
                persistRecord(updated)
            }
            trimMapsLocked()
        }
    }

    fun getActionStatus(actionId: String): ActionExecutionStatus = synchronized(lock) {
        actionStatuses[actionId] ?: ActionExecutionStatus.PENDING
    }

    fun hasExecutedNonIdempotentKey(commandId: String, key: String): Boolean = synchronized(lock) {
        nonIdempotentKeysByCommand[commandId]?.contains(key) == true
    }

    /**
     * Ensures a progress announcement for a specific action is spoken at most once per command.
     */
    fun tryMarkProgressSpoken(commandId: String, progressKey: String): Boolean = synchronized(lock) {
        val normalized = normalizeProgressKey(progressKey)
        if (normalized.isEmpty()) return false
        val spoken = spokenProgressKeysByCommand.getOrPut(commandId) { mutableSetOf() }
        val added = spoken.add(normalized)
        trimMapsLocked()
        added
    }

    fun recordState(record: CommandExecutionRecord) {
        synchronized(lock) {
            latestRecordsByCommand[record.commandId] = record
            trimMapsLocked()
            persistRecord(record)
        }
    }

    fun getLatestRecord(commandId: String): CommandExecutionRecord? = synchronized(lock) {
        latestRecordsByCommand[commandId]
    }

    fun loadRecentPersistedRecord(nowMs: Long = System.currentTimeMillis()): CommandExecutionRecord? {
        val prefs = context?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) ?: return null
        val updatedAt = prefs.getLong(KEY_UPDATED_AT, 0L)
        if (updatedAt <= 0L || nowMs - updatedAt > RECORD_TTL_MS) {
            prefs.edit().clear().apply()
            return null
        }
        val cmdId = prefs.getString(KEY_COMMAND_ID, null) ?: return null
        val actionId = prefs.getString(KEY_ACTION_ID, "") ?: ""
        val stateName = prefs.getString(KEY_STATE, CommandExecutionState.IDLE.name) ?: CommandExecutionState.IDLE.name
        val statusName = prefs.getString(KEY_ACTION_STATUS, ActionExecutionStatus.PENDING.name)
            ?: ActionExecutionStatus.PENDING.name
        val state = runCatching { CommandExecutionState.valueOf(stateName) }.getOrDefault(CommandExecutionState.IDLE)
        val status = runCatching { ActionExecutionStatus.valueOf(statusName) }.getOrDefault(ActionExecutionStatus.PENDING)
        return CommandExecutionRecord(
            commandId = cmdId,
            recognitionSessionId = prefs.getLong(KEY_SESSION_ID, 0L),
            actionId = actionId,
            state = state,
            stepIndex = prefs.getInt(KEY_STEP_INDEX, 0),
            actionStatus = status,
            completionResult = prefs.getString(KEY_COMPLETION_RESULT, null),
            updatedAtMs = updatedAt,
        )
    }

    private fun persistRecord(record: CommandExecutionRecord) {
        val prefs = context?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) ?: return
        runCatching {
            prefs.edit()
                .putString(KEY_COMMAND_ID, record.commandId)
                .putLong(KEY_SESSION_ID, record.recognitionSessionId)
                .putString(KEY_ACTION_ID, record.actionId)
                .putString(KEY_STATE, record.state.name)
                .putInt(KEY_STEP_INDEX, record.stepIndex)
                .putString(KEY_ACTION_STATUS, record.actionStatus.name)
                .putString(KEY_COMPLETION_RESULT, record.completionResult)
                .putLong(KEY_UPDATED_AT, record.updatedAtMs)
                .apply()
        }
    }

    private fun trimMapsLocked() {
        while (latestRecordsByCommand.size > maxTrackedCommands) {
            val oldest = latestRecordsByCommand.entries.firstOrNull()?.key ?: break
            latestRecordsByCommand.remove(oldest)
            nonIdempotentKeysByCommand.remove(oldest)
            spokenProgressKeysByCommand.remove(oldest)
            val prefix = "$oldest:"
            actionStatuses.keys.removeAll { it.startsWith(prefix) }
        }
        while (actionStatuses.size > maxTrackedCommands * 12) {
            val oldest = actionStatuses.entries.firstOrNull()?.key ?: break
            actionStatuses.remove(oldest)
        }
    }

    companion object {
        private const val PREFS_NAME = "nexpilot_exec_guard"
        private const val KEY_COMMAND_ID = "command_id"
        private const val KEY_SESSION_ID = "session_id"
        private const val KEY_ACTION_ID = "action_id"
        private const val KEY_STATE = "state"
        private const val KEY_STEP_INDEX = "step_index"
        private const val KEY_ACTION_STATUS = "action_status"
        private const val KEY_COMPLETION_RESULT = "completion_result"
        private const val KEY_UPDATED_AT = "updated_at"
        internal const val RECORD_TTL_MS = 5 * 60 * 1_000L

        private val NON_IDEMPOTENT_PATTERNS = listOf(
            "new tab", "new_tab", "create tab", "add tab", "కొత్త ట్యాబ్", "नया टैब",
            "send", "పంపు", "పంపించు", "भेजें", "भेजो",
            "submit", "post", "publish", "pay", "purchase", "buy", "order", "confirm",
            "install", "ఇన్‌స్టాల్", "इंस्टॉल",
            "create file", "delete", "remove", "erase", "uninstall",
        )

        fun normalizeProgressKey(text: String): String {
            val lower = text.lowercase(Locale.ROOT)
                .replace(Regex("[^\\p{L}\\p{M}\\p{N}\\s_]"), " ")
                .replace(Regex("\\s+"), " ")
                .trim()
            return when {
                lower.contains("new tab") || lower.contains("chrome_new_tab") ||
                    lower.contains("కొత్త ట్యాబ్") || lower.contains("नया टैब") -> "progress:new_tab"
                lower.contains("creating file") || lower.contains("create_file") -> "progress:create_file"
                lower.contains("installing") || lower.contains("play_store_install") -> "progress:install"
                lower.contains("sending") -> "progress:send"
                else -> lower.take(48)
            }
        }

        fun classifyNonIdempotentTap(
            currentPackage: String,
            reason: String,
            nodeLabel: String = "",
            resourceId: String = "",
        ): String? {
            val combined = "$reason $nodeLabel $resourceId".lowercase(Locale.ROOT)
            if (combined.contains("new_tab") || combined.contains("new tab") ||
                combined.contains("create tab") || combined.contains("add tab") ||
                combined.contains("కొత్త ట్యాబ్") || combined.contains("नया टैब")
            ) {
                return "non_idempotent:${currentPackage.lowercase(Locale.ROOT)}:create_new_tab"
            }
            val hit = NON_IDEMPOTENT_PATTERNS.firstOrNull { combined.contains(it) } ?: return null
            val bucket = hit.replace(Regex("\\s+"), "_")
            return "non_idempotent:${currentPackage.lowercase(Locale.ROOT)}:$bucket"
        }

        fun monotonicMs(): Long = runCatching { SystemClock.elapsedRealtime() }.getOrDefault(System.currentTimeMillis())
    }
}
