package com.example.data

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SupabaseAgentClientTest {

    private fun sampleRequest() = AgentStepRequest(
        userGoal = "Open YouTube and search Telugu songs",
        currentPackage = "com.google.android.youtube",
        installedApps = listOf("YouTube:com.google.android.youtube", "WhatsApp:com.whatsapp"),
        screenWidth = 1080,
        screenHeight = 2400,
        uiElementsJson = JSONObject().put("nodeCount", 2),
        recentSteps = listOf("open_app(YouTube ok)"),
    )

    @Test
    fun `validates supabase config and reports exact missing or invalid keys`() {
        val placeholder = SupabaseAgentClient(
            supabaseUrl = "SUPABASE_URL_PLACEHOLDER",
            supabaseAnonKey = "SUPABASE_ANON_KEY_PLACEHOLDER",
        )
        assertFalse(placeholder.isConfigured())
        val invalid = placeholder.validateConfiguration() as SupabaseConfigValidation.Invalid
        assertEquals(listOf("SUPABASE_URL", "SUPABASE_ANON_KEY"), invalid.missingKeyNames)

        val insecure = SupabaseAgentClient("http://example.supabase.co", "test-anon-key")
        assertFalse(insecure.isConfigured())

        val loopback = SupabaseAgentClient("https://127.0.0.1:8080", "test-anon-key")
        assertFalse(loopback.isConfigured())

        val localhost = SupabaseAgentClient("https://localhost", "test-anon-key")
        assertFalse(localhost.isConfigured())

        val duplicatePath = SupabaseAgentClient(
            supabaseUrl = "https://example.supabase.co/functions/v1/nexpilot-mobile-agent",
            supabaseAnonKey = "test-anon-key",
        )
        assertFalse(duplicatePath.isConfigured())
        assertEquals(
            listOf("SUPABASE_URL"),
            (duplicatePath.validateConfiguration() as SupabaseConfigValidation.Invalid).missingKeyNames,
        )
    }

    @Test
    fun `accepts valid https url with optional quotes and trailing slash`() {
        val quoted = SupabaseAgentClient(
            supabaseUrl = "\"https://example.supabase.co/\"",
            supabaseAnonKey = "\"anon-key-value\"",
        )
        assertTrue(quoted.isConfigured())
        val valid = quoted.validateConfiguration() as SupabaseConfigValidation.Valid
        assertEquals("https://example.supabase.co/functions/v1/nexpilot-mobile-agent", valid.endpoint)
    }

    @Test
    fun `rejects anon key mistakenly supplied as firebase token`() = runBlocking {
        val logs = mutableListOf<String>()
        val client = SupabaseAgentClient(
            supabaseUrl = "https://example.supabase.co",
            supabaseAnonKey = "same-secret-key",
            tokenProvider = { "same-secret-key" },
            logger = { logs.add(it) },
        )
        val outcome = client.requestStepOutcome(sampleRequest()) as AgentDecisionOutcome.Failure
        assertEquals(BackendErrorCode.INVALID_FIREBASE_TOKEN, outcome.error.code)
        assertFalse(outcome.error.retryable)
        assertTrue(logs.none { it.contains("same-secret-key") })
    }

    @Test
    fun `refreshes firebase token once on 401 and returns INVALID_FIREBASE_TOKEN if persistent`() = runBlocking {
        var calls = 0
        val refreshFlags = mutableListOf<Boolean>()
        val logs = mutableListOf<String>()
        val client = SupabaseAgentClient(
            supabaseUrl = "https://example.supabase.co",
            supabaseAnonKey = "public-anon-key",
            tokenProvider = { forceRefresh ->
                refreshFlags.add(forceRefresh)
                if (forceRefresh) "refreshed-firebase-token" else "initial-firebase-token"
            },
            postExecutor = { endpoint, anonKey, token, bodyJson, reqId ->
                calls++
                assertEquals("https://example.supabase.co/functions/v1/nexpilot-mobile-agent", endpoint)
                assertEquals("public-anon-key", anonKey)
                assertTrue(reqId.isNotBlank())
                assertTrue(bodyJson.contains("installedApps"))
                if (token == "initial-firebase-token") {
                    SupabaseAgentClient.HttpPostResult(401, """{"success":false,"error":{"code":"INVALID_FIREBASE_TOKEN","message":"Expired","retryable":false},"requestId":"$reqId"}""", reqId)
                } else {
                    SupabaseAgentClient.HttpPostResult(
                        200,
                        """{"success":true,"action":{"type":"done","summary":"Completed","verified":true},"speakText":"Done.","requestId":"$reqId"}""",
                        reqId,
                    )
                }
            },
            logger = { logs.add(it) },
        )

        val outcome = client.requestStepOutcome(sampleRequest())
        assertEquals(listOf(false, true), refreshFlags)
        assertEquals(2, calls)
        assertTrue(outcome is AgentDecisionOutcome.Success)
        // Verify logs never contain tokens or keys
        assertTrue(logs.none { it.contains("firebase-token") || it.contains("public-anon-key") })

        val alwaysUnauthorized = SupabaseAgentClient(
            supabaseUrl = "https://example.supabase.co",
            supabaseAnonKey = "public-anon-key",
            tokenProvider = { "bad-token-value" },
            postExecutor = { _, _, _, _, reqId ->
                SupabaseAgentClient.HttpPostResult(401, """{"success":false,"error":{"code":"INVALID_FIREBASE_TOKEN","message":"Invalid token","retryable":false},"requestId":"$reqId"}""", reqId)
            },
            logger = {},
        )
        val fail = alwaysUnauthorized.requestStepOutcome(sampleRequest()) as AgentDecisionOutcome.Failure
        assertEquals(BackendErrorCode.INVALID_FIREBASE_TOKEN, fail.error.code)
        assertEquals(401, fail.error.httpStatus)
        assertFalse(fail.error.retryable)
    }

    @Test
    fun `maps 404, 429 quota, 503 provider unavailable, 504 timeout, and never returns fake Wait`() = runBlocking {
        val notDeployed = SupabaseAgentClient(
            supabaseUrl = "https://example.supabase.co",
            supabaseAnonKey = "anon-key",
            tokenProvider = { "fb-token" },
            postExecutor = { _, _, _, _, _ ->
                SupabaseAgentClient.HttpPostResult(404, """{"code":"NOT_FOUND","message":"Requested function was not found"}""")
            },
            logger = {},
        )
        val r404 = notDeployed.requestStepOutcome(sampleRequest()) as AgentDecisionOutcome.Failure
        assertEquals(BackendErrorCode.SUPABASE_FUNCTION_NOT_DEPLOYED, r404.error.code)
        assertEquals(404, r404.error.httpStatus)
        assertFalse(r404.error.retryable)

        val quota = SupabaseAgentClient(
            supabaseUrl = "https://example.supabase.co",
            supabaseAnonKey = "anon-key",
            tokenProvider = { "fb-token" },
            postExecutor = { _, _, _, _, reqId ->
                SupabaseAgentClient.HttpPostResult(429, """{"success":false,"error":{"code":"PROVIDER_QUOTA_EXCEEDED","message":"Quota reached","retryable":false},"requestId":"$reqId"}""", reqId)
            },
            logger = {},
        )
        val rQuota = quota.requestStepOutcome(sampleRequest()) as AgentDecisionOutcome.Failure
        assertEquals(BackendErrorCode.PROVIDER_QUOTA_EXCEEDED, rQuota.error.code)
        assertFalse(rQuota.error.retryable)

        val unavailable = SupabaseAgentClient(
            supabaseUrl = "https://example.supabase.co",
            supabaseAnonKey = "anon-key",
            tokenProvider = { "fb-token" },
            postExecutor = { _, _, _, _, reqId ->
                SupabaseAgentClient.HttpPostResult(503, """{"success":false,"error":{"code":"PROVIDER_UNAVAILABLE","message":"All providers failed","retryable":true},"requestId":"$reqId"}""", reqId)
            },
            logger = {},
        )
        val r503 = unavailable.requestStepOutcome(sampleRequest()) as AgentDecisionOutcome.Failure
        assertEquals(BackendErrorCode.PROVIDER_UNAVAILABLE, r503.error.code)
        assertEquals(503, r503.error.httpStatus)

        val timeout = SupabaseAgentClient(
            supabaseUrl = "https://example.supabase.co",
            supabaseAnonKey = "anon-key",
            tokenProvider = { "fb-token" },
            postExecutor = { _, _, _, _, reqId ->
                SupabaseAgentClient.HttpPostResult(504, """{"success":false,"error":{"code":"SERVER_TIMEOUT","message":"Timed out","retryable":false},"requestId":"$reqId"}""", reqId)
            },
            logger = {},
        )
        val r504 = timeout.requestStepOutcome(sampleRequest()) as AgentDecisionOutcome.Failure
        assertEquals(BackendErrorCode.SERVER_TIMEOUT, r504.error.code)
    }

    @Test
    fun `classifies malformed JSON and unknown action types without retrying`() = runBlocking {
        var calls = 0
        val badJson = SupabaseAgentClient(
            supabaseUrl = "https://example.supabase.co",
            supabaseAnonKey = "anon-key",
            tokenProvider = { "fb-token" },
            postExecutor = { _, _, _, _, reqId ->
                calls++
                SupabaseAgentClient.HttpPostResult(200, "not-valid-json{{{", reqId)
            },
            logger = {},
        )
        val jsonFail = badJson.requestStepOutcome(sampleRequest()) as AgentDecisionOutcome.Failure
        assertEquals(BackendErrorCode.INVALID_AI_RESPONSE, jsonFail.error.code)
        assertEquals(1, calls)

        calls = 0
        val unknownAction = SupabaseAgentClient(
            supabaseUrl = "https://example.supabase.co",
            supabaseAnonKey = "anon-key",
            tokenProvider = { "fb-token" },
            postExecutor = { _, _, _, _, reqId ->
                calls++
                SupabaseAgentClient.HttpPostResult(200, """{"success":true,"action":{"type":"teleport_mars"}}""", reqId)
            },
            logger = {},
        )
        val actionFail = unknownAction.requestStepOutcome(sampleRequest()) as AgentDecisionOutcome.Failure
        assertEquals(BackendErrorCode.INVALID_ACTION_JSON, actionFail.error.code)
        assertEquals(1, calls)
    }

    @Test
    fun `maps network exceptions to DNS_FAILURE, NO_INTERNET, CONNECTION_TIMEOUT, and RESPONSE_TIMEOUT`() = runBlocking {
        suspend fun runWithEx(ex: Exception): BackendErrorCode {
            val client = SupabaseAgentClient(
                supabaseUrl = "https://example.supabase.co",
                supabaseAnonKey = "anon-key",
                tokenProvider = { "fb-token" },
                postExecutor = { _, _, _, _, _ -> throw ex },
                logger = {},
            )
            return (client.requestStepOutcome(sampleRequest()) as AgentDecisionOutcome.Failure).error.code
        }

        assertEquals(BackendErrorCode.DNS_FAILURE, runWithEx(UnknownHostException("host")))
        assertEquals(BackendErrorCode.NO_INTERNET, runWithEx(ConnectException("refused")))
        assertEquals(BackendErrorCode.CONNECTION_TIMEOUT, runWithEx(SocketTimeoutException("failed to connect")))
        assertEquals(BackendErrorCode.RESPONSE_TIMEOUT, runWithEx(SocketTimeoutException("Read timed out")))
    }

    @Test
    fun `checkHealth sends healthCheck payload and parses provider flags without exposing secrets`() = runBlocking {
        val client = SupabaseAgentClient(
            supabaseUrl = "https://example.supabase.co",
            supabaseAnonKey = "anon-key",
            tokenProvider = { "fb-token" },
            postExecutor = { _, _, _, bodyJson, reqId ->
                assertTrue(bodyJson.contains("\"healthCheck\":true"))
                assertTrue(bodyJson.contains("\"probeProvider\":true"))
                SupabaseAgentClient.HttpPostResult(
                    200,
                    """{
                        "success": true,
                        "requestId": "$reqId",
                        "firebaseProjectConfigured": true,
                        "authVerified": true,
                        "providers": {"gemini": true, "groq": true, "xai": false, "openai": false, "huggingface": false, "tavily": false},
                        "configuredProviderCount": 2,
                        "usableProviderConfigured": true,
                        "providerProbe": {"attempted": true, "actionValid": true, "provider": "gemini"}
                    }""",
                    reqId,
                )
            },
            logger = {},
        )
        val res = client.checkHealth(probeProvider = true) as BackendHealthResult.Ok
        assertTrue(res.status.success)
        assertTrue(res.status.authVerified)
        assertEquals(2, res.status.configuredProviderCount)
        assertTrue(res.status.probeActionValid)
        assertEquals("gemini", res.status.probeProvider)
    }

    @Test
    fun `parses new synchronized actions and clamps extended photo and video fields`() {
        val client = SupabaseAgentClient(
            supabaseUrl = "https://example.supabase.co",
            supabaseAnonKey = "anon-key",
        )

        val tapParsed = client.parseDecisionResponse(
            """{"action":{"type":"tap","x":-50,"y":25000,"node_id":"n4","reason":"tap search"},"speakText":"Searching."}"""
        )
        val tap = tapParsed.action as AgentAction.Tap
        assertEquals(0f, tap.x)
        assertEquals(10_000f, tap.y)
        assertEquals("n4", tap.nodeId)

        val unsafeDownload = client.parseDecisionResponse(
            """{"action":{"type":"download_sfx","url":"http://127.0.0.1/boom.mp3","fileName":"boom.mp3","reason":"sfx"}}"""
        )
        assertTrue(unsafeDownload.action is AgentAction.SearchSfx)

        val extPhoto = client.parseDecisionResponse(
            """{"action":{"type":"photo_adjust","brightness":250,"exposure":5,"rotateDegrees":90,"flipHorizontal":true,"aspectRatio":"16:9","filter":"sepia","overlayText":"Hello"}}"""
        ).action as AgentAction.PhotoAdjust
        assertEquals(100f, extPhoto.brightness)
        assertEquals(2f, extPhoto.exposure)
        assertEquals(90f, extPhoto.rotateDegrees)
        assertTrue(extPhoto.flipHorizontal)
        assertEquals("16:9", extPhoto.aspectRatio)
        assertEquals("sepia", extPhoto.filter)
        assertEquals("Hello", extPhoto.overlayText)

        val video = client.parseDecisionResponse(
            """{"action":{"type":"video_edit","trimStartMs":10000,"trimEndMs":null,"removeAudio":true,"rotationDegrees":90,"targetHeightPx":9999}}"""
        ).action as AgentAction.VideoEdit
        assertEquals(10_000L, video.trimStartMs)
        assertEquals(null, video.trimEndMs)
        assertTrue(video.removeAudio)
        assertEquals(2160, video.targetHeightPx)

        val install = client.parseDecisionResponse(
            """{"action":{"type":"play_store_install","appName":"BGMI","reason":"install game"}}"""
        ).action as AgentAction.PlayStoreInstall
        assertEquals("BGMI", install.appName)

        val maps = client.parseDecisionResponse(
            """{"action":{"type":"maps_search","query":"Charminar","startNavigation":true}}"""
        ).action as AgentAction.MapsSearch
        assertEquals("Charminar", maps.query)
        assertTrue(maps.startNavigation)

        val sms = client.parseDecisionResponse(
            """{"action":{"type":"sms_compose","recipient":"Ravi","messageText":"On my way"}}"""
        ).action as AgentAction.SmsCompose
        assertEquals("Ravi", sms.recipient)
        assertEquals("On my way", sms.messageText)

        val gmail = client.parseDecisionResponse(
            """{"action":{"type":"gmail_compose","recipient":"a@b.com","subject":"Hi","messageText":"Body"}}"""
        ).action as AgentAction.GmailCompose
        assertEquals("a@b.com", gmail.recipient)
        assertEquals("Hi", gmail.subject)
        assertEquals("Body", gmail.messageText)

        val call = client.parseDecisionResponse(
            """{"action":{"type":"call_contact","recipient":"Mom"}}"""
        ).action as AgentAction.CallContact
        assertEquals("Mom", call.recipient)
    }

    @Test
    fun `does not retry non-retryable 503 provider model or key errors`() = runBlocking {
        var calls = 0
        val client = SupabaseAgentClient(
            supabaseUrl = "https://example.supabase.co",
            supabaseAnonKey = "anon-key",
            tokenProvider = { "fb-token" },
            postExecutor = { _, _, _, _, reqId ->
                calls++
                SupabaseAgentClient.HttpPostResult(
                    503,
                    """{"success":false,"error":{"code":"PROVIDER_UNAVAILABLE","message":"Configured AI model is not available.","retryable":false},"requestId":"$reqId"}""",
                    reqId,
                )
            },
            logger = {},
        )
        val outcome = client.requestStepOutcome(sampleRequest()) as AgentDecisionOutcome.Failure
        assertEquals(1, calls)
        assertEquals(BackendErrorCode.PROVIDER_UNAVAILABLE, outcome.error.code)
        assertEquals(503, outcome.error.httpStatus)
        assertFalse(outcome.error.retryable)
    }

    @Test
    fun `does not silently retry 429, 503, 504, or read timeout even when retryable flag is true`() = runBlocking {
        for (status in listOf(429, 503, 504)) {
            var calls = 0
            val client = SupabaseAgentClient(
                supabaseUrl = "https://example.supabase.co",
                supabaseAnonKey = "anon-key",
                tokenProvider = { "fb-token" },
                postExecutor = { _, _, _, _, reqId ->
                    calls++
                    SupabaseAgentClient.HttpPostResult(
                        status,
                        """{"success":false,"error":{"code":"PROVIDER_UNAVAILABLE","message":"Busy","retryable":true},"requestId":"$reqId"}""",
                        reqId,
                    )
                },
                logger = {},
            )
            val outcome = client.requestStepOutcome(sampleRequest()) as AgentDecisionOutcome.Failure
            assertEquals("Expected single call for HTTP $status", 1, calls)
            assertEquals(status, outcome.error.httpStatus)
        }

        var readTimeoutCalls = 0
        val timeoutClient = SupabaseAgentClient(
            supabaseUrl = "https://example.supabase.co",
            supabaseAnonKey = "anon-key",
            tokenProvider = { "fb-token" },
            postExecutor = { _, _, _, _, _ ->
                readTimeoutCalls++
                throw SocketTimeoutException("Read timed out")
            },
            logger = {},
        )
        val timeoutOutcome = timeoutClient.requestStepOutcome(sampleRequest()) as AgentDecisionOutcome.Failure
        assertEquals(1, readTimeoutCalls)
        assertEquals(BackendErrorCode.RESPONSE_TIMEOUT, timeoutOutcome.error.code)
    }
}
