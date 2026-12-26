package com.example.data

import android.util.Log
import com.example.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URL
import java.net.UnknownHostException
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class TtsSegmentRequest(
    val lang: String,
    val text: String,
)

data class CloudTtsAudioSegment(
    val lang: String,
    val voice: String,
    val audioBase64: String,
    val mimeType: String,
)

data class AgentStepRequest(
    val userGoal: String,
    val currentPackage: String,
    val installedApps: List<String> = emptyList(),
    val screenWidth: Int = 1080,
    val screenHeight: Int = 2400,
    val uiElementsJson: JSONObject,
    val recentSteps: List<String>,
    val screenshotBase64: String? = null,
    val commandId: String? = null,
    val stepIndex: Int? = null,
)

sealed interface AgentAction {
    val reason: String

    data class Tap(
        val x: Float,
        val y: Float,
        val nodeId: String? = null,
        override val reason: String,
    ) : AgentAction

    data class LongPress(
        val x: Float,
        val y: Float,
        val nodeId: String? = null,
        val durationMs: Long = 650L,
        override val reason: String,
    ) : AgentAction

    data class Type(
        val text: String,
        val x: Float? = null,
        val y: Float? = null,
        val nodeId: String? = null,
        val submit: Boolean = true,
        override val reason: String,
    ) : AgentAction

    data class ScrollDown(override val reason: String) : AgentAction
    data class ScrollUp(override val reason: String) : AgentAction

    data class Swipe(
        val x1: Float,
        val y1: Float,
        val x2: Float,
        val y2: Float,
        val durationMs: Long = 380L,
        override val reason: String,
    ) : AgentAction

    data class OpenApp(
        val packageName: String,
        val appName: String? = null,
        override val reason: String,
    ) : AgentAction

    data class Back(override val reason: String) : AgentAction
    data class Home(override val reason: String) : AgentAction
    data class Wait(val durationMs: Long = 800L, override val reason: String) : AgentAction

    data class CreateFile(
        val fileName: String,
        val content: String,
        val isSrt: Boolean = false,
        override val reason: String,
    ) : AgentAction

    data class DownloadSfx(
        val url: String,
        val fileName: String,
        val targetEditorPackage: String? = null,
        override val reason: String,
    ) : AgentAction

    data class ImportToEditor(
        val targetEditorPackage: String? = null,
        val fileName: String? = null,
        override val reason: String,
    ) : AgentAction

    data class CheckDownloads(override val reason: String) : AgentAction
    data class SearchSfx(val query: String, override val reason: String) : AgentAction

    data class PhotoAdjust(
        val brightness: Float = 0f,
        val contrast: Float = 1f,
        val saturation: Float = 1f,
        val exposure: Float = 0f,
        val rotateDegrees: Float = 0f,
        val flipHorizontal: Boolean = false,
        val cropSquare: Boolean = false,
        val aspectRatio: String? = null,
        val filter: String? = null,
        val overlayText: String? = null,
        override val reason: String,
    ) : AgentAction

    data class VideoEdit(
        val trimStartMs: Long = 0L,
        val trimEndMs: Long? = null,
        val removeAudio: Boolean = false,
        val rotationDegrees: Float = 0f,
        val targetHeightPx: Int? = null,
        override val reason: String,
    ) : AgentAction

    data class PlayStoreInstall(
        val appName: String,
        override val reason: String,
    ) : AgentAction

    data class MapsSearch(
        val query: String,
        val startNavigation: Boolean = false,
        override val reason: String,
    ) : AgentAction

    data class SmsCompose(
        val recipient: String,
        val messageText: String,
        override val reason: String,
    ) : AgentAction

    data class GmailCompose(
        val recipient: String,
        val subject: String = "",
        val messageText: String = "",
        override val reason: String,
    ) : AgentAction

    data class CallContact(
        val recipient: String,
        override val reason: String,
    ) : AgentAction

    data class ConfirmRequired(
        val prompt: String,
        val recipient: String? = null,
        val messageText: String? = null,
        val sensitivityType: String? = null,
        override val reason: String,
    ) : AgentAction

    data class Done(
        val summary: String,
        val verified: Boolean = true,
        override val reason: String,
    ) : AgentAction
}

data class AgentDecisionResponse(
    val action: AgentAction,
    val speakText: String? = null,
    val retryHint: Boolean = false,
)

enum class BackendErrorCode {
    CONFIGURATION_MISSING,
    NO_INTERNET,
    DNS_FAILURE,
    CONNECTION_TIMEOUT,
    RESPONSE_TIMEOUT,
    FIREBASE_AUTH_REQUIRED,
    INVALID_FIREBASE_TOKEN,
    SUPABASE_FUNCTION_NOT_DEPLOYED,
    SUPABASE_HTTP_ERROR,
    PROVIDER_UNAVAILABLE,
    PROVIDER_QUOTA_EXCEEDED,
    INVALID_AI_RESPONSE,
    INVALID_ACTION_JSON,
    SERVER_TIMEOUT,
    RATE_LIMITED,
    UNKNOWN_BACKEND_ERROR,
}

data class BackendError(
    val code: BackendErrorCode,
    val httpStatus: Int? = null,
    val retryable: Boolean,
    val userMessage: String,
    val requestId: String,
    val missingConfigKey: String? = null,
)

class BackendException(val error: BackendError) : Exception("[${error.code}] ${error.userMessage}")

private class BackendParseException(
    val code: BackendErrorCode,
    override val message: String,
) : Exception(message)

sealed interface SupabaseConfigValidation {
    data class Valid(
        val baseUrl: String,
        val endpoint: String,
        val host: String,
        val anonKey: String,
    ) : SupabaseConfigValidation

    data class Invalid(
        val missingKeyNames: List<String>,
        val userMessage: String,
    ) : SupabaseConfigValidation
}

data class BackendHealthStatus(
    val success: Boolean,
    val requestId: String,
    val firebaseProjectConfigured: Boolean,
    val authVerified: Boolean,
    val providersConfigured: Map<String, Boolean>,
    val configuredProviderCount: Int,
    val usableProviderConfigured: Boolean,
    val probeAttempted: Boolean,
    val probeActionValid: Boolean,
    val probeProvider: String? = null,
    val probeErrorCode: String? = null,
)

sealed interface BackendHealthResult {
    data class Ok(val status: BackendHealthStatus) : BackendHealthResult
    data class Failed(val error: BackendError) : BackendHealthResult
}

sealed interface AgentDecisionOutcome {
    data class Success(val decision: AgentDecisionResponse, val requestId: String) : AgentDecisionOutcome
    data class Failure(val error: BackendError) : AgentDecisionOutcome
}

/**
 * HTTPS bridge from NexPilot Mobile to the Supabase Edge Function (`nexpilot-mobile-agent`).
 *
 * Security & Reliability invariants:
 * - Never targets 127.0.0.1, localhost, or plain HTTP.
 * - Uses ONLY public `BuildConfig.SUPABASE_URL` and `BuildConfig.SUPABASE_ANON_KEY`.
 * - Zero AI or search API keys exist in the Android APK.
 * - Authenticates every request with `X-Firebase-Token` from [FirebaseAuthManager.getFirebaseIdToken].
 * - Never logs tokens, API keys, Authorization headers, messages, or screenshots.
 * - Never returns fake `Wait` actions on backend, network, auth, or JSON failures.
 */
class SupabaseAgentClient(
    private val supabaseUrl: String = BuildConfig.SUPABASE_URL,
    private val supabaseAnonKey: String = BuildConfig.SUPABASE_ANON_KEY,
    private val tokenProvider: suspend (forceRefresh: Boolean) -> String = { refresh ->
        FirebaseAuthManager.getFirebaseIdToken(forceRefresh = refresh)
    },
    private val postExecutor: ((
        endpoint: String,
        anonKey: String,
        firebaseIdToken: String,
        bodyJson: String,
        requestId: String,
    ) -> HttpPostResult)? = null,
    private val logger: (String) -> Unit = { line -> Log.i(TAG, line) },
) {

    data class HttpPostResult(val statusCode: Int, val body: String, val requestId: String? = null)

    private fun cleanConfigValue(raw: String): String =
        raw.trim().removeSurrounding("\"").removeSurrounding("'").trim()

    private fun isMissingOrPlaceholder(value: String): Boolean =
        value.isEmpty() || value.contains("PLACEHOLDER", ignoreCase = true)

    fun validateConfiguration(): SupabaseConfigValidation {
        val baseUrl = cleanConfigValue(supabaseUrl).trimEnd('/')
        val anonKey = cleanConfigValue(supabaseAnonKey)
        val invalid = mutableListOf<String>()

        if (isMissingOrPlaceholder(baseUrl) || !isAllowedEndpointUrl(baseUrl) || baseUrl.contains("/functions/v1", ignoreCase = true)) {
            invalid.add("SUPABASE_URL")
        }
        if (isMissingOrPlaceholder(anonKey)) {
            invalid.add("SUPABASE_ANON_KEY")
        }

        if (invalid.isNotEmpty()) {
            val keysText = invalid.joinToString(", ")
            return SupabaseConfigValidation.Invalid(
                missingKeyNames = invalid,
                userMessage = "Missing or invalid backend configuration: $keysText.",
            )
        }

        val host = runCatching { URI(baseUrl).host.orEmpty() }.getOrDefault("")
        return SupabaseConfigValidation.Valid(
            baseUrl = baseUrl,
            endpoint = "$baseUrl/functions/v1/$FUNCTION_NAME",
            host = host,
            anonKey = anonKey,
        )
    }

    private val inFlightCommandSteps = ConcurrentHashMap.newKeySet<String>()

    fun isConfigured(): Boolean = validateConfiguration() is SupabaseConfigValidation.Valid

    suspend fun requestStepOutcome(request: AgentStepRequest): AgentDecisionOutcome {
        val requestId = UUID.randomUUID().toString()
        val startedAt = System.currentTimeMillis()

        val dedupeKey = request.commandId?.takeIf { it.isNotBlank() }?.let { cmdId ->
            "${cmdId}:${request.stepIndex ?: request.recentSteps.size}"
        }
        if (dedupeKey != null && !inFlightCommandSteps.add(dedupeKey)) {
            val err = BackendError(
                code = BackendErrorCode.RATE_LIMITED,
                httpStatus = null,
                retryable = false,
                userMessage = "Request for this command step is already in progress.",
                requestId = requestId,
            )
            emitLog(requestId, "", null, startedAt, "deduped", 0, "DUPLICATE_IN_FLIGHT", "skipped")
            return AgentDecisionOutcome.Failure(err)
        }

        try {
            val config = when (val validation = validateConfiguration()) {
                is SupabaseConfigValidation.Valid -> validation
                is SupabaseConfigValidation.Invalid -> {
                    val err = BackendError(
                        code = BackendErrorCode.CONFIGURATION_MISSING,
                        httpStatus = null,
                        retryable = false,
                        userMessage = validation.userMessage,
                        requestId = requestId,
                        missingConfigKey = validation.missingKeyNames.joinToString(","),
                    )
                    emitLog(requestId, "", null, startedAt, "config_missing", 0, err.code.name, "failure")
                    return AgentDecisionOutcome.Failure(err)
                }
            }

            val bodyJson = buildRequestBody(request)
            return when (val post = executeAuthenticatedPost(config, bodyJson, requestId, startedAt, "agent_step", request.commandId)) {
                is AuthenticatedPostResult.Failed -> AgentDecisionOutcome.Failure(post.error)
                is AuthenticatedPostResult.Success -> {
                    try {
                        val parsed = parseDecisionResponse(post.body)
                        emitLog(post.requestId, config.host, post.statusCode, startedAt, "ok", post.retries, null, "success")
                        AgentDecisionOutcome.Success(parsed, post.requestId)
                    } catch (e: BackendParseException) {
                        val err = BackendError(
                            code = e.code,
                            httpStatus = post.statusCode,
                            retryable = true,
                            userMessage = e.message,
                            requestId = post.requestId,
                        )
                        emitLog(post.requestId, config.host, post.statusCode, startedAt, "ok", post.retries, err.code.name, "parse_failure")
                        AgentDecisionOutcome.Failure(err)
                    } catch (_: Exception) {
                        val err = BackendError(
                            code = BackendErrorCode.INVALID_AI_RESPONSE,
                            httpStatus = post.statusCode,
                            retryable = true,
                            userMessage = "Received an unreadable response from the assistant server.",
                            requestId = post.requestId,
                        )
                        emitLog(post.requestId, config.host, post.statusCode, startedAt, "ok", post.retries, err.code.name, "parse_failure")
                        AgentDecisionOutcome.Failure(err)
                    }
                }
            }
        } finally {
            if (dedupeKey != null) {
                inFlightCommandSteps.remove(dedupeKey)
            }
        }
    }

    /**
     * Synthesizes speech segments via the authenticated Supabase Edge Function using
     * Google Cloud TTS Chirp 3 HD (Charon Male). Credentials stay strictly server-side.
     * Returns null when unavailable/unconfigured so caller falls back cleanly to Android TTS.
     */
    suspend fun synthesizeSpeech(segments: List<TtsSegmentRequest>): List<CloudTtsAudioSegment>? = withContext(Dispatchers.IO) {
        if (segments.isEmpty()) return@withContext null
        val config = validateConfiguration() as? SupabaseConfigValidation.Valid ?: return@withContext null
        val token = runCatching { tokenProvider(false) }.getOrNull()?.takeIf { it.isNotBlank() && it != config.anonKey }
            ?: return@withContext null
        val requestId = UUID.randomUUID().toString()
        val arr = JSONArray()
        segments.take(8).forEach { seg ->
            arr.put(JSONObject().put("lang", seg.lang).put("text", seg.text.take(320)))
        }
        val payload = JSONObject()
            .put("ttsSynthesize", true)
            .put("segments", arr)
            .toString()

        val conn = runCatching { URL(config.endpoint).openConnection() as HttpURLConnection }.getOrNull()
            ?: return@withContext null
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = TTS_CONNECT_TIMEOUT_MS
            conn.readTimeout = TTS_READ_TIMEOUT_MS
            conn.doOutput = true
            conn.useCaches = false
            conn.setRequestProperty("apikey", config.anonKey)
            conn.setRequestProperty("Authorization", "Bearer ${config.anonKey}")
            conn.setRequestProperty("X-Firebase-Token", token)
            conn.setRequestProperty("X-Request-Id", requestId)
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("Accept", "application/json")
            val bytes = payload.toByteArray(Charsets.UTF_8)
            conn.setFixedLengthStreamingMode(bytes.size)
            conn.outputStream.use { out ->
                out.write(bytes)
                out.flush()
            }
            if (conn.responseCode !in 200..299) return@withContext null
            val body = BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { it.readText() }
            val root = JSONObject(body)
            if (!root.optBoolean("success", false)) return@withContext null
            val segArr = root.optJSONArray("segments") ?: return@withContext null
            val out = mutableListOf<CloudTtsAudioSegment>()
            for (i in 0 until segArr.length()) {
                val obj = segArr.optJSONObject(i) ?: continue
                val audio = obj.optString("audioBase64").trim()
                if (audio.isEmpty()) return@withContext null
                out.add(
                    CloudTtsAudioSegment(
                        lang = obj.optString("lang", "en"),
                        voice = obj.optString("voice"),
                        audioBase64 = audio,
                        mimeType = obj.optString("mimeType", "audio/mpeg"),
                    )
                )
            }
            out.takeIf { it.size == segments.take(8).size }
        } catch (_: Exception) {
            null
        } finally {
            conn.disconnect()
        }
    }

    suspend fun requestNextAction(request: AgentStepRequest): Result<AgentDecisionResponse> {
        return when (val outcome = requestStepOutcome(request)) {
            is AgentDecisionOutcome.Success -> Result.success(outcome.decision)
            is AgentDecisionOutcome.Failure -> Result.failure(BackendException(outcome.error))
        }
    }

    /**
     * Separate authenticated health check that does not consume daily user action quota.
     * Verifies endpoint reachability, Firebase auth, server config, and optional live provider JSON probe.
     */
    suspend fun checkHealth(probeProvider: Boolean = false): BackendHealthResult {
        val requestId = UUID.randomUUID().toString()
        val startedAt = System.currentTimeMillis()
        val config = when (val validation = validateConfiguration()) {
            is SupabaseConfigValidation.Valid -> validation
            is SupabaseConfigValidation.Invalid -> {
                return BackendHealthResult.Failed(
                    BackendError(
                        code = BackendErrorCode.CONFIGURATION_MISSING,
                        httpStatus = null,
                        retryable = false,
                        userMessage = validation.userMessage,
                        requestId = requestId,
                        missingConfigKey = validation.missingKeyNames.joinToString(","),
                    )
                )
            }
        }

        val payload = JSONObject().apply {
            put("healthCheck", true)
            put("probeProvider", probeProvider)
        }.toString()

        return when (val post = executeAuthenticatedPost(config, payload, requestId, startedAt, "health_check")) {
            is AuthenticatedPostResult.Failed -> BackendHealthResult.Failed(post.error)
            is AuthenticatedPostResult.Success -> {
                try {
                    val root = JSONObject(post.body)
                    val providersObj = root.optJSONObject("providers") ?: JSONObject()
                    val providersMap = buildMap<String, Boolean> {
                        val keys = providersObj.keys()
                        while (keys.hasNext()) {
                            val k = keys.next()
                            put(k, providersObj.optBoolean(k, false))
                        }
                    }
                    val probeObj = root.optJSONObject("providerProbe") ?: JSONObject()
                    val status = BackendHealthStatus(
                        success = root.optBoolean("success", false),
                        requestId = root.optString("requestId").ifBlank { post.requestId },
                        firebaseProjectConfigured = root.optBoolean("firebaseProjectConfigured", false),
                        authVerified = root.optBoolean("authVerified", false),
                        providersConfigured = providersMap,
                        configuredProviderCount = root.optInt("configuredProviderCount", 0),
                        usableProviderConfigured = root.optBoolean("usableProviderConfigured", false),
                        probeAttempted = probeObj.optBoolean("attempted", false),
                        probeActionValid = probeObj.optBoolean("actionValid", false),
                        probeProvider = probeObj.optString("provider").ifBlank { null },
                        probeErrorCode = probeObj.optString("errorCode").ifBlank { null },
                    )
                    BackendHealthResult.Ok(status)
                } catch (_: Exception) {
                    BackendHealthResult.Failed(
                        BackendError(
                            code = BackendErrorCode.INVALID_AI_RESPONSE,
                            httpStatus = post.statusCode,
                            retryable = false,
                            userMessage = "Health check returned unreadable JSON.",
                            requestId = post.requestId,
                        )
                    )
                }
            }
        }
    }

    private sealed interface AuthenticatedPostResult {
        data class Success(val statusCode: Int, val body: String, val requestId: String, val retries: Int) : AuthenticatedPostResult
        data class Failed(val error: BackendError) : AuthenticatedPostResult
    }

    private suspend fun executeAuthenticatedPost(
        config: SupabaseConfigValidation.Valid,
        bodyJson: String,
        initialRequestId: String,
        startedAt: Long,
        operation: String,
        commandId: String? = null,
    ): AuthenticatedPostResult = withContext(Dispatchers.IO) {
        var refreshedAuth = false
        var activeRequestId = initialRequestId

        for (attempt in 0..MAX_SILENT_RETRIES) {
            val token = try {
                tokenProvider(refreshedAuth)
            } catch (e: FirebaseTokenException) {
                val (code, retryable) = when (e.code) {
                    FirebaseTokenErrorCode.AUTH_REQUIRED -> BackendErrorCode.FIREBASE_AUTH_REQUIRED to false
                    FirebaseTokenErrorCode.INVALID_TOKEN -> BackendErrorCode.INVALID_FIREBASE_TOKEN to false
                    FirebaseTokenErrorCode.NETWORK_ERROR -> BackendErrorCode.NO_INTERNET to true
                }
                if (retryable && attempt < MAX_SILENT_RETRIES) {
                    delay(RETRY_BACKOFF_MS[attempt.coerceAtMost(RETRY_BACKOFF_MS.lastIndex)])
                    continue
                }
                val err = BackendError(code, null, retryable, e.message, activeRequestId)
                emitLog(activeRequestId, config.host, null, startedAt, e.code.name, attempt, code.name, "failure", operation)
                return@withContext AuthenticatedPostResult.Failed(err)
            } catch (_: Exception) {
                val err = BackendError(
                    code = BackendErrorCode.FIREBASE_AUTH_REQUIRED,
                    httpStatus = null,
                    retryable = false,
                    userMessage = "Please sign in with Google or Email to continue.",
                    requestId = activeRequestId,
                )
                emitLog(activeRequestId, config.host, null, startedAt, "auth_missing", attempt, err.code.name, "failure", operation)
                return@withContext AuthenticatedPostResult.Failed(err)
            }

            if (token.isBlank() || token == config.anonKey) {
                val err = BackendError(
                    code = BackendErrorCode.INVALID_FIREBASE_TOKEN,
                    httpStatus = null,
                    retryable = false,
                    userMessage = "Your sign-in token is missing or invalid. Please sign in again.",
                    requestId = activeRequestId,
                )
                emitLog(activeRequestId, config.host, null, startedAt, "invalid_local_token", attempt, err.code.name, "failure", operation)
                return@withContext AuthenticatedPostResult.Failed(err)
            }

            try {
                val response = postExecutor?.invoke(config.endpoint, config.anonKey, token, bodyJson, activeRequestId)
                    ?: executePost(config.endpoint, config.anonKey, token, bodyJson, activeRequestId, commandId)

                val serverReqId = response.requestId?.takeIf { it.isNotBlank() } ?: activeRequestId
                activeRequestId = serverReqId

                if (response.statusCode in 200..299) {
                    return@withContext AuthenticatedPostResult.Success(
                        statusCode = response.statusCode,
                        body = response.body,
                        requestId = activeRequestId,
                        retries = attempt,
                    )
                }

                if (response.statusCode == HttpURLConnection.HTTP_UNAUTHORIZED) {
                    if (!refreshedAuth) {
                        refreshedAuth = true
                        emitLog(activeRequestId, config.host, 401, startedAt, "refreshing_token", attempt, null, "retry", operation)
                        continue
                    }
                    val parsedErr = parseServerError(response.statusCode, response.body, activeRequestId)
                        ?: BackendError(
                            code = BackendErrorCode.INVALID_FIREBASE_TOKEN,
                            httpStatus = 401,
                            retryable = false,
                            userMessage = "Your sign-in session expired. Please sign in again.",
                            requestId = activeRequestId,
                        )
                    emitLog(activeRequestId, config.host, 401, startedAt, "unauthorized", attempt, parsedErr.code.name, "failure", operation)
                    return@withContext AuthenticatedPostResult.Failed(parsedErr)
                }

                val mappedError = parseServerError(response.statusCode, response.body, activeRequestId)
                    ?: mapHttpStatusError(response.statusCode, activeRequestId)

                // Edge Function already cascades across models/providers within its 22s deadline.
                // Never blindly retry 429/503/504 from Android or it multiplies quota & latency.
                if (mappedError.retryable && attempt < MAX_SILENT_RETRIES &&
                    (response.statusCode == 500 || response.statusCode == 502)
                ) {
                    emitLog(activeRequestId, config.host, response.statusCode, startedAt, "ok", attempt, mappedError.code.name, "retry", operation)
                    delay(RETRY_BACKOFF_MS[attempt.coerceAtMost(RETRY_BACKOFF_MS.lastIndex)])
                    continue
                }

                emitLog(activeRequestId, config.host, response.statusCode, startedAt, "ok", attempt, mappedError.code.name, "failure", operation)
                return@withContext AuthenticatedPostResult.Failed(mappedError)
            } catch (e: Exception) {
                val mapped = mapNetworkException(e, activeRequestId)
                val shouldRetryException = mapped.retryable &&
                    mapped.code != BackendErrorCode.RESPONSE_TIMEOUT &&
                    attempt < MAX_SILENT_RETRIES
                if (shouldRetryException) {
                    emitLog(activeRequestId, config.host, null, startedAt, "ok", attempt, mapped.code.name, "retry", operation)
                    delay(RETRY_BACKOFF_MS[attempt.coerceAtMost(RETRY_BACKOFF_MS.lastIndex)])
                    continue
                }
                emitLog(activeRequestId, config.host, null, startedAt, "ok", attempt, mapped.code.name, "failure", operation)
                return@withContext AuthenticatedPostResult.Failed(mapped)
            }
        }

        val fallback = BackendError(
            code = BackendErrorCode.UNKNOWN_BACKEND_ERROR,
            httpStatus = null,
            retryable = true,
            userMessage = "Unable to complete the request. Please try again.",
            requestId = activeRequestId,
        )
        AuthenticatedPostResult.Failed(fallback)
    }

    private fun parseServerError(statusCode: Int, rawBody: String, fallbackRequestId: String): BackendError? {
        if (rawBody.isBlank()) return null
        return runCatching {
            val root = JSONObject(rawBody)
            val reqId = root.optString("requestId").ifBlank { fallbackRequestId }
            val errorObj = root.optJSONObject("error")
            if (errorObj != null) {
                val serverCode = parseErrorCode(errorObj.optString("code"), statusCode)
                val msg = errorObj.optString("message").trim()
                    .ifBlank { defaultMessageForCode(serverCode, statusCode) }
                    .take(240)
                val retryable = if (errorObj.has("retryable")) {
                    errorObj.optBoolean("retryable", serverCode == BackendErrorCode.PROVIDER_UNAVAILABLE)
                } else {
                    statusCode == 429 || statusCode >= 500
                }
                BackendError(
                    code = serverCode,
                    httpStatus = statusCode,
                    retryable = retryable,
                    userMessage = msg,
                    requestId = reqId,
                )
            } else {
                val msg = root.optString("message").ifBlank { root.optString("error") }.trim()
                val code = when {
                    statusCode == 404 && root.optString("code").equals("NOT_FOUND", ignoreCase = true) ->
                        BackendErrorCode.SUPABASE_FUNCTION_NOT_DEPLOYED
                    statusCode == 404 -> BackendErrorCode.SUPABASE_FUNCTION_NOT_DEPLOYED
                    else -> mapHttpStatusError(statusCode, reqId).code
                }
                BackendError(
                    code = code,
                    httpStatus = statusCode,
                    retryable = statusCode == 429 || statusCode >= 500,
                    userMessage = if (code == BackendErrorCode.SUPABASE_FUNCTION_NOT_DEPLOYED) {
                        "Assistant Edge Function (nexpilot-mobile-agent) is not deployed on Supabase."
                    } else {
                        msg.ifBlank { defaultMessageForCode(code, statusCode) }.take(240)
                    },
                    requestId = reqId,
                )
            }
        }.getOrNull()
    }

    private fun parseErrorCode(raw: String, statusCode: Int): BackendErrorCode {
        val norm = raw.trim().uppercase()
        return BackendErrorCode.entries.firstOrNull { it.name == norm } ?: when (statusCode) {
            401 -> BackendErrorCode.INVALID_FIREBASE_TOKEN
            403 -> BackendErrorCode.INVALID_FIREBASE_TOKEN
            404 -> BackendErrorCode.SUPABASE_FUNCTION_NOT_DEPLOYED
            429 -> BackendErrorCode.RATE_LIMITED
            502 -> BackendErrorCode.INVALID_AI_RESPONSE
            503 -> BackendErrorCode.PROVIDER_UNAVAILABLE
            504 -> BackendErrorCode.SERVER_TIMEOUT
            else -> BackendErrorCode.SUPABASE_HTTP_ERROR
        }
    }

    private fun mapHttpStatusError(statusCode: Int, requestId: String): BackendError = when (statusCode) {
        401 -> BackendError(
            BackendErrorCode.INVALID_FIREBASE_TOKEN, 401, false,
            "Your sign-in session expired. Please sign in again.", requestId,
        )
        403 -> BackendError(
            BackendErrorCode.INVALID_FIREBASE_TOKEN, 403, false,
            "Access was denied by the backend. Please sign in again.", requestId,
        )
        404 -> BackendError(
            BackendErrorCode.SUPABASE_FUNCTION_NOT_DEPLOYED, 404, false,
            "Assistant Edge Function (nexpilot-mobile-agent) is not deployed on Supabase.", requestId,
        )
        429 -> BackendError(
            BackendErrorCode.RATE_LIMITED, 429, true,
            "Too many requests right now. Please wait a moment and try again.", requestId,
        )
        502 -> BackendError(
            BackendErrorCode.INVALID_AI_RESPONSE, 502, true,
            "The AI server returned an invalid response. Please try again.", requestId,
        )
        503 -> BackendError(
            BackendErrorCode.PROVIDER_UNAVAILABLE, 503, true,
            "AI service is temporarily unavailable. Please try again.", requestId,
        )
        504 -> BackendError(
            BackendErrorCode.SERVER_TIMEOUT, 504, true,
            "The AI server timed out. Please try again.", requestId,
        )
        else -> BackendError(
            BackendErrorCode.SUPABASE_HTTP_ERROR, statusCode, statusCode >= 500,
            "Backend returned HTTP $statusCode.", requestId,
        )
    }

    private fun mapNetworkException(e: Exception, requestId: String): BackendError = when (e) {
        is UnknownHostException -> BackendError(
            BackendErrorCode.DNS_FAILURE, null, true,
            "Unable to resolve the server address. Check your internet connection.", requestId,
        )
        is NoRouteToHostException, is ConnectException -> BackendError(
            BackendErrorCode.NO_INTERNET, null, true,
            "No internet connection. Please check your network and try again.", requestId,
        )
        is SocketTimeoutException -> {
            val isConnect = e.message.orEmpty().contains("connect", ignoreCase = true)
            BackendError(
                code = if (isConnect) BackendErrorCode.CONNECTION_TIMEOUT else BackendErrorCode.RESPONSE_TIMEOUT,
                httpStatus = null,
                retryable = true,
                userMessage = if (isConnect) "Connection timed out. Please try again." else "Server response timed out. Please try again.",
                requestId = requestId,
            )
        }
        else -> BackendError(
            BackendErrorCode.UNKNOWN_BACKEND_ERROR, null, true,
            "Network error while contacting the assistant backend.", requestId,
        )
    }

    private fun defaultMessageForCode(code: BackendErrorCode, statusCode: Int?): String = when (code) {
        BackendErrorCode.CONFIGURATION_MISSING -> "Backend configuration is missing."
        BackendErrorCode.NO_INTERNET -> "No internet connection."
        BackendErrorCode.DNS_FAILURE -> "Could not resolve backend host."
        BackendErrorCode.CONNECTION_TIMEOUT -> "Connection timed out."
        BackendErrorCode.RESPONSE_TIMEOUT -> "Response timed out."
        BackendErrorCode.FIREBASE_AUTH_REQUIRED -> "Please sign in to continue."
        BackendErrorCode.INVALID_FIREBASE_TOKEN -> "Session expired. Please sign in again."
        BackendErrorCode.SUPABASE_FUNCTION_NOT_DEPLOYED -> "Assistant Edge Function is not deployed on Supabase."
        BackendErrorCode.SUPABASE_HTTP_ERROR -> "Backend returned HTTP ${statusCode ?: "error"}."
        BackendErrorCode.PROVIDER_UNAVAILABLE -> "AI service is temporarily unavailable."
        BackendErrorCode.PROVIDER_QUOTA_EXCEEDED -> "AI usage quota has been reached."
        BackendErrorCode.INVALID_AI_RESPONSE -> "Received an invalid response from the AI service."
        BackendErrorCode.INVALID_ACTION_JSON -> "Received an unsupported action from the AI service."
        BackendErrorCode.SERVER_TIMEOUT -> "The AI server timed out."
        BackendErrorCode.RATE_LIMITED -> "Too many requests. Please wait briefly."
        BackendErrorCode.UNKNOWN_BACKEND_ERROR -> "Unexpected backend error."
    }

    private fun emitLog(
        requestId: String,
        host: String,
        httpStatus: Int?,
        startedAt: Long,
        authStatus: String,
        retryCount: Int,
        errorCode: String?,
        result: String,
        operation: String = "agent_step",
    ) {
        runCatching {
            val line = JSONObject().apply {
                put("requestId", requestId)
                put("ts", Instant.now().toString())
                put("op", operation)
                if (host.isNotBlank()) put("host", host)
                if (httpStatus != null) put("httpStatus", httpStatus)
                put("durationMs", (System.currentTimeMillis() - startedAt).coerceAtLeast(0L))
                put("authStatus", authStatus)
                put("retryCount", retryCount)
                if (!errorCode.isNullOrBlank()) put("errorCode", errorCode)
                put("result", result)
            }.toString()
            logger(line)
        }
    }

    internal fun buildRequestBody(request: AgentStepRequest): String {
        val recentArray = JSONArray()
        request.recentSteps.takeLast(MAX_RECENT_STEPS).forEach { recentArray.put(it.take(300)) }

        val appsArray = JSONArray()
        request.installedApps.take(80).forEach { appsArray.put(it.take(120)) }

        return JSONObject().apply {
            put("userGoal", request.userGoal.trim().take(1_000))
            put("currentPackage", request.currentPackage.trim().take(200))
            put("installedApps", appsArray)
            put("screenWidth", request.screenWidth.coerceIn(1, 10_000))
            put("screenHeight", request.screenHeight.coerceIn(1, 10_000))
            put("uiElementsJson", request.uiElementsJson)
            put("recentSteps", recentArray)
            if (!request.screenshotBase64.isNullOrBlank()) {
                put("screenshotBase64", request.screenshotBase64)
            }
            if (!request.commandId.isNullOrBlank()) {
                put("commandId", request.commandId.take(64))
            }
        }.toString()
    }

    private fun executePost(
        endpoint: String,
        anonKey: String,
        firebaseIdToken: String,
        bodyJson: String,
        requestId: String,
        commandId: String? = null,
    ): HttpPostResult {
        val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            doOutput = true
            useCaches = false
            setRequestProperty("apikey", anonKey)
            setRequestProperty("Authorization", "Bearer $anonKey")
            setRequestProperty("X-Firebase-Token", firebaseIdToken)
            setRequestProperty("X-Request-Id", requestId)
            if (!commandId.isNullOrBlank()) {
                setRequestProperty("X-Command-Id", commandId.take(64))
            }
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Accept", "application/json")
        }

        return try {
            val payloadBytes = bodyJson.toByteArray(Charsets.UTF_8)
            conn.setFixedLengthStreamingMode(payloadBytes.size)
            conn.outputStream.use { out ->
                out.write(payloadBytes)
                out.flush()
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val responseBody = if (stream != null) {
                BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { it.readText() }
            } else {
                ""
            }
            val echoedReqId = conn.getHeaderField("X-Request-Id")
            HttpPostResult(statusCode = code, body = responseBody, requestId = echoedReqId)
        } finally {
            conn.disconnect()
        }
    }

    internal fun parseDecisionResponse(raw: String): AgentDecisionResponse {
        val root = try {
            JSONObject(raw)
        } catch (_: Exception) {
            throw BackendParseException(
                BackendErrorCode.INVALID_AI_RESPONSE,
                "Received malformed JSON from the assistant server.",
            )
        }

        if (root.has("success") && !root.optBoolean("success", true)) {
            throw BackendParseException(
                BackendErrorCode.INVALID_AI_RESPONSE,
                "Assistant server returned an unsuccessful payload.",
            )
        }

        val actionObj = root.optJSONObject("action")
            ?: throw BackendParseException(
                BackendErrorCode.INVALID_ACTION_JSON,
                "Assistant response is missing an action object.",
            )
        val type = actionObj.optString("type").trim().lowercase()
        if (type.isEmpty()) {
            throw BackendParseException(
                BackendErrorCode.INVALID_ACTION_JSON,
                "Assistant response is missing an action type.",
            )
        }
        val reason = actionObj.optString("reason").trim().take(240)
        val retryHint = root.optBoolean("retryHint", false)
        val speakText = root.optString("speakText").trim().takeIf { it.isNotEmpty() }?.take(320)
        val nodeId = actionObj.optString("node_id")
            .ifBlank { actionObj.optString("nodeId") }
            .trim()
            .take(64)
            .ifEmpty { null }

        fun safeCoord(key: String, defaultVal: Double = 0.0): Float {
            val v = actionObj.optDouble(key, defaultVal)
            return if (v.isFinite()) v.toFloat().coerceIn(0f, 10_000f) else defaultVal.toFloat()
        }

        val action: AgentAction = when (type) {
            "tap" -> AgentAction.Tap(
                x = safeCoord("x", 0.0),
                y = safeCoord("y", 0.0),
                nodeId = nodeId,
                reason = reason,
            )

            "long_press" -> AgentAction.LongPress(
                x = safeCoord("x", 0.0),
                y = safeCoord("y", 0.0),
                nodeId = nodeId,
                durationMs = actionObj.optLong("durationMs", 650L).coerceIn(350L, 2_500L),
                reason = reason,
            )

            "type", "type_and_search" -> AgentAction.Type(
                text = actionObj.optString("text").take(1_000),
                x = if (actionObj.has("x") && !actionObj.isNull("x")) safeCoord("x", 0.0) else null,
                y = if (actionObj.has("y") && !actionObj.isNull("y")) safeCoord("y", 0.0) else null,
                nodeId = nodeId,
                submit = if (actionObj.has("submit")) actionObj.optBoolean("submit", true) else (type == "type_and_search"),
                reason = reason,
            )

            "scroll_down" -> AgentAction.ScrollDown(reason = reason)
            "scroll_up" -> AgentAction.ScrollUp(reason = reason)

            "swipe" -> AgentAction.Swipe(
                x1 = safeCoord("x1", 540.0),
                y1 = safeCoord("y1", 1200.0),
                x2 = safeCoord("x2", 540.0),
                y2 = safeCoord("y2", 400.0),
                durationMs = actionObj.optLong("durationMs", 380L).coerceIn(100L, 2_000L),
                reason = reason,
            )

            "open_app" -> {
                val rawPkg = actionObj.optString("packageName").trim()
                val validPkg = if (PACKAGE_REGEX.matches(rawPkg)) rawPkg else ""
                val appName = actionObj.optString("appName").trim().take(100).ifEmpty { null }
                AgentAction.OpenApp(
                    packageName = validPkg.ifEmpty { appName.orEmpty() },
                    appName = appName,
                    reason = reason,
                )
            }

            "back" -> AgentAction.Back(reason = reason)
            "home" -> AgentAction.Home(reason = reason)

            "wait" -> AgentAction.Wait(
                durationMs = actionObj.optLong("durationMs", 800L).coerceIn(200L, 5_000L),
                reason = reason,
            )

            "create_file" -> AgentAction.CreateFile(
                fileName = actionObj.optString("fileName", "nexpilot_project.txt").trim().take(100),
                content = actionObj.optString("content", "").take(8_000),
                isSrt = actionObj.optBoolean("isSrt", false),
                reason = reason,
            )

            "download_sfx" -> {
                val candidateUrl = actionObj.optString("url", "").trim()
                if (!isAllowedEndpointUrl(candidateUrl)) {
                    AgentAction.SearchSfx(
                        query = actionObj.optString("fileName", "sound effect")
                            .substringBeforeLast('.').ifBlank { "sound effect" },
                        reason = reason,
                    )
                } else {
                    val targetPkg = actionObj.optString("targetEditorPackage").trim()
                        .takeIf { PACKAGE_REGEX.matches(it) }
                    AgentAction.DownloadSfx(
                        url = candidateUrl.take(1_000),
                        fileName = actionObj.optString("fileName", "sfx_clip.mp3").trim().take(100),
                        targetEditorPackage = targetPkg,
                        reason = reason,
                    )
                }
            }

            "import_to_editor" -> {
                val targetPkg = actionObj.optString("targetEditorPackage").trim()
                    .takeIf { PACKAGE_REGEX.matches(it) }
                AgentAction.ImportToEditor(
                    targetEditorPackage = targetPkg,
                    fileName = actionObj.optString("fileName").trim().take(100).ifEmpty { null },
                    reason = reason,
                )
            }

            "check_downloads" -> AgentAction.CheckDownloads(reason = reason)

            "search_sfx" -> AgentAction.SearchSfx(
                query = actionObj.optString("query", "whoosh transition").trim().take(120),
                reason = reason,
            )

            "photo_adjust" -> AgentAction.PhotoAdjust(
                brightness = actionObj.optDouble("brightness", 0.0).toFloat().coerceIn(-100f, 100f),
                contrast = actionObj.optDouble("contrast", 1.0).toFloat().coerceIn(0.3f, 2.5f),
                saturation = actionObj.optDouble("saturation", 1.0).toFloat().coerceIn(0f, 2.5f),
                exposure = actionObj.optDouble("exposure", 0.0).toFloat().coerceIn(-2f, 2f),
                rotateDegrees = actionObj.optDouble("rotateDegrees", 0.0).toFloat().coerceIn(-360f, 360f),
                flipHorizontal = actionObj.optBoolean("flipHorizontal", false),
                cropSquare = actionObj.optBoolean("cropSquare", false),
                aspectRatio = actionObj.optString("aspectRatio").trim().take(12).ifEmpty { null },
                filter = actionObj.optString("filter").trim().take(32).ifEmpty { null },
                overlayText = actionObj.optString("overlayText").trim().take(80).ifEmpty { null },
                reason = reason,
            )

            "video_edit" -> AgentAction.VideoEdit(
                trimStartMs = actionObj.optLong("trimStartMs", 0L).coerceIn(0L, 3_600_000L),
                trimEndMs = if (actionObj.has("trimEndMs") && !actionObj.isNull("trimEndMs")) {
                    actionObj.optLong("trimEndMs", 0L).coerceIn(200L, 3_600_000L)
                } else {
                    null
                },
                removeAudio = actionObj.optBoolean("removeAudio", false),
                rotationDegrees = actionObj.optDouble("rotationDegrees", 0.0).toFloat().coerceIn(-360f, 360f),
                targetHeightPx = if (actionObj.has("targetHeightPx") && !actionObj.isNull("targetHeightPx")) {
                    actionObj.optInt("targetHeightPx", 1080).coerceIn(360, 2160)
                } else {
                    null
                },
                reason = reason,
            )

            "play_store_install" -> AgentAction.PlayStoreInstall(
                appName = actionObj.optString("appName").trim().take(100),
                reason = reason,
            )

            "maps_search" -> AgentAction.MapsSearch(
                query = actionObj.optString("query").trim().take(200),
                startNavigation = actionObj.optBoolean("startNavigation", false),
                reason = reason,
            )

            "sms_compose" -> AgentAction.SmsCompose(
                recipient = actionObj.optString("recipient").trim().take(120),
                messageText = actionObj.optString("messageText").trim().take(500),
                reason = reason,
            )

            "gmail_compose" -> AgentAction.GmailCompose(
                recipient = actionObj.optString("recipient").trim().take(160),
                subject = actionObj.optString("subject").trim().take(160),
                messageText = actionObj.optString("messageText").trim().take(2_000),
                reason = reason,
            )

            "call_contact" -> AgentAction.CallContact(
                recipient = actionObj.optString("recipient").trim().take(120),
                reason = reason,
            )

            "confirm_required" -> AgentAction.ConfirmRequired(
                prompt = actionObj.optString("prompt").trim().take(320)
                    .ifBlank { reason.ifBlank { "Please confirm this action." } },
                recipient = actionObj.optString("recipient").trim().take(120).ifEmpty { null },
                messageText = actionObj.optString("messageText").trim().take(500).ifEmpty { null },
                sensitivityType = actionObj.optString("sensitivityType").trim().take(48).ifEmpty { null },
                reason = reason,
            )

            "done" -> AgentAction.Done(
                summary = actionObj.optString("summary").trim().take(320)
                    .ifBlank { reason.ifBlank { "Done." } },
                verified = if (actionObj.has("verified")) actionObj.optBoolean("verified", true) else true,
                reason = reason,
            )

            else -> throw BackendParseException(
                BackendErrorCode.INVALID_ACTION_JSON,
                "Unsupported action type received from assistant server: $type",
            )
        }

        return AgentDecisionResponse(
            action = action,
            speakText = speakText,
            retryHint = retryHint,
        )
    }

    internal fun isAllowedEndpointUrl(rawUrl: String): Boolean {
        val uri = runCatching { URI(rawUrl.trim()) }.getOrNull() ?: return false
        val scheme = uri.scheme?.lowercase() ?: return false
        val host = uri.host?.lowercase() ?: return false
        if (scheme != "https" || host.isBlank()) return false
        if (host == "localhost" || host == "127.0.0.1" || host == "::1" || host.endsWith(".local")) {
            return false
        }
        return true
    }

    companion object {
        private const val TAG = "SupabaseAgentClient"
        const val FUNCTION_NAME = "nexpilot-mobile-agent"
        private const val CONNECT_TIMEOUT_MS = 8_000
        // Exceeds Edge Function REQUEST_DEADLINE_MS (22s) with 8s headroom
        private const val READ_TIMEOUT_MS = 30_000
        private const val TTS_CONNECT_TIMEOUT_MS = 4_000
        private const val TTS_READ_TIMEOUT_MS = 7_500
        private const val MAX_RECENT_STEPS = 8
        private const val MAX_SILENT_RETRIES = 1
        private val RETRY_BACKOFF_MS = longArrayOf(400L)
        private val PACKAGE_REGEX = Regex("^[a-zA-Z0-9._]{2,128}$")
    }
}
