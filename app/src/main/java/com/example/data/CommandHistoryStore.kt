package com.example.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

private val Context.commandHistoryDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "nexpilot_command_history"
)

enum class CommandOutcomeStatus {
    RUNNING,
    COMPLETED,
    CANCELLED,
    FAILED,
}

data class VoiceCommandRecord(
    val id: String,
    val commandText: String,
    val timestampMs: Long,
    val steps: List<String> = emptyList(),
    val outcomeSummary: String = "",
    val status: CommandOutcomeStatus = CommandOutcomeStatus.RUNNING,
    val isFastPath: Boolean = false,
)

/**
 * Persistent store for voice and agent command history (up to 50 recent entries).
 * Uses DataStore Preferences with JSON serialization and mirrors into an in-memory
 * fallback list when Context is absent in unit tests.
 */
object CommandHistoryStore {

    private const val MAX_RECORDS = 50
    private val KEY_HISTORY_JSON = stringPreferencesKey("history_records_json")
    private val inMemoryFallback = MutableStateFlow<List<VoiceCommandRecord>>(emptyList())

    fun observeHistory(context: Context?): Flow<List<VoiceCommandRecord>> {
        if (context == null) return inMemoryFallback
        val appCtx = context.applicationContext
        return appCtx.commandHistoryDataStore.data.map { prefs ->
            decodeList(prefs[KEY_HISTORY_JSON])
        }
    }

    suspend fun getHistory(context: Context?): List<VoiceCommandRecord> {
        if (context == null) return inMemoryFallback.value
        val appCtx = context.applicationContext
        val raw = runCatching {
            appCtx.commandHistoryDataStore.data.first()[KEY_HISTORY_JSON]
        }.getOrNull()
        return decodeList(raw)
    }

    suspend fun startRecord(
        context: Context?,
        commandText: String,
        isFastPath: Boolean = false,
        timestampMs: Long = System.currentTimeMillis(),
    ): String {
        val id = UUID.randomUUID().toString()
        val record = VoiceCommandRecord(
            id = id,
            commandText = commandText.trim().take(500),
            timestampMs = timestampMs,
            steps = emptyList(),
            outcomeSummary = "Working on it...",
            status = CommandOutcomeStatus.RUNNING,
            isFastPath = isFastPath,
        )
        mutateHistory(context) { current ->
            listOf(record) + current.take(MAX_RECORDS - 1)
        }
        return id
    }

    suspend fun updateRecord(
        context: Context?,
        recordId: String,
        steps: List<String>? = null,
        outcomeSummary: String? = null,
        status: CommandOutcomeStatus? = null,
        isFastPath: Boolean? = null,
    ) {
        mutateHistory(context) { current ->
            current.map { item ->
                if (item.id == recordId) {
                    item.copy(
                        steps = steps ?: item.steps,
                        outcomeSummary = outcomeSummary ?: item.outcomeSummary,
                        status = status ?: item.status,
                        isFastPath = isFastPath ?: item.isFastPath,
                    )
                } else {
                    item
                }
            }
        }
    }

    suspend fun appendStep(context: Context?, recordId: String, stepLabel: String) {
        val cleaned = stepLabel.trim().take(240)
        if (cleaned.isEmpty()) return
        mutateHistory(context) { current ->
            current.map { item ->
                if (item.id == recordId) {
                    item.copy(steps = (item.steps + cleaned).takeLast(25))
                } else {
                    item
                }
            }
        }
    }

    suspend fun clearHistory(context: Context?) {
        inMemoryFallback.value = emptyList()
        if (context == null) return
        val appCtx = context.applicationContext
        runCatching {
            appCtx.commandHistoryDataStore.edit { prefs ->
                prefs.remove(KEY_HISTORY_JSON)
            }
        }
    }

    private suspend fun mutateHistory(
        context: Context?,
        transform: (List<VoiceCommandRecord>) -> List<VoiceCommandRecord>,
    ) {
        if (context == null) {
            inMemoryFallback.value = transform(inMemoryFallback.value).take(MAX_RECORDS)
            return
        }
        val appCtx = context.applicationContext
        runCatching {
            appCtx.commandHistoryDataStore.edit { prefs ->
                val existing = decodeList(prefs[KEY_HISTORY_JSON])
                val updated = transform(existing).take(MAX_RECORDS)
                prefs[KEY_HISTORY_JSON] = encodeList(updated)
            }
        }
    }

    internal fun encodeList(records: List<VoiceCommandRecord>): String {
        val arr = JSONArray()
        records.take(MAX_RECORDS).forEach { rec ->
            val stepsArr = JSONArray()
            rec.steps.forEach { stepsArr.put(it) }
            arr.put(
                JSONObject().apply {
                    put("id", rec.id)
                    put("commandText", rec.commandText)
                    put("timestampMs", rec.timestampMs)
                    put("steps", stepsArr)
                    put("outcomeSummary", rec.outcomeSummary)
                    put("status", rec.status.name)
                    put("isFastPath", rec.isFastPath)
                }
            )
        }
        return arr.toString()
    }

    internal fun decodeList(raw: String?): List<VoiceCommandRecord> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            val result = ArrayList<VoiceCommandRecord>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = obj.optString("id").trim()
                val cmd = obj.optString("commandText").trim()
                if (id.isEmpty() || cmd.isEmpty()) continue
                val stepsJson = obj.optJSONArray("steps")
                val steps = buildList {
                    if (stepsJson != null) {
                        for (j in 0 until stepsJson.length()) {
                            val s = stepsJson.optString(j).trim()
                            if (s.isNotEmpty()) add(s)
                        }
                    }
                }
                val statusName = obj.optString("status", CommandOutcomeStatus.COMPLETED.name)
                val status = runCatching { CommandOutcomeStatus.valueOf(statusName) }
                    .getOrDefault(CommandOutcomeStatus.COMPLETED)
                result.add(
                    VoiceCommandRecord(
                        id = id,
                        commandText = cmd,
                        timestampMs = obj.optLong("timestampMs", 0L),
                        steps = steps,
                        outcomeSummary = obj.optString("outcomeSummary", ""),
                        status = status,
                        isFastPath = obj.optBoolean("isFastPath", false),
                    )
                )
            }
            result
        }.getOrDefault(emptyList())
    }
}
