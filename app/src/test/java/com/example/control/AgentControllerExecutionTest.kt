package com.example.control

import com.example.data.AgentStepRequest
import com.example.data.SupabaseAgentClient
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AgentControllerExecutionTest {

    @Test
    fun `rejects overlapping duplicate startGoal while active and allows intentional repeat after completion`() = runTest {
        var completions = 0
        val controller = AgentController(
            scope = this,
            context = null,
            onCycleCompleted = { completions++ },
        )

        // First command accepted
        val firstId = controller.startGoal("Scroll down")
        assertNotNull(firstId)
        assertTrue(controller.isBusy())

        // Duplicate overlapping call while first is still active MUST be ignored
        val duplicateId = controller.startGoal("Scroll down")
        assertNull(duplicateId)

        // First command finishes once (fails cleanly because A11y service is null in JVM test)
        advanceUntilIdle()
        assertEquals(1, completions)
        assertEquals(CommandExecutionState.IDLE, controller.state.value.commandState)

        // Intentional second "Scroll down" AFTER completion MUST be accepted with a NEW commandId
        val secondId = controller.startGoal("Scroll down")
        assertNotNull(secondId)
        assertNotEquals(firstId, secondId)

        advanceUntilIdle()
        assertEquals(2, completions)
        assertEquals(CommandExecutionState.IDLE, controller.state.value.commandState)
    }

    @Test
    fun `executes five consecutive distinct commands in order without repeating`() = runTest {
        var completions = 0
        val controller = AgentController(
            scope = this,
            context = null,
            onCycleCompleted = { completions++ },
        )
        val commands = listOf(
            "Scroll down",
            "Scroll up",
            "Go back",
            "Go home",
            "Open recent apps",
        )
        val seenIds = mutableSetOf<String>()

        for ((idx, cmd) in commands.withIndex()) {
            val id = controller.startGoal(cmd)
            assertNotNull("Command '$cmd' should be accepted", id)
            assertTrue("Command ID must be unique", seenIds.add(id!!))
            advanceUntilIdle()
            assertEquals("Expected exact completion count after '$cmd'", idx + 1, completions)
        }
        assertEquals(5, seenIds.size)
    }

    @Test
    fun `SupabaseAgentClient deduplicates concurrent requests for identical commandId and stepIndex`() = runTest {
        val gate = CountDownLatch(1)
        val httpCalls = AtomicInteger(0)
        val client = SupabaseAgentClient(
            supabaseUrl = "https://example.supabase.co",
            supabaseAnonKey = "anon-key",
            tokenProvider = { "fb-token" },
            postExecutor = { _, _, _, bodyJson, reqId ->
                httpCalls.incrementAndGet()
                assertTrue(bodyJson.contains("\"commandId\":\"cmd-abc-123\""))
                gate.await(2, TimeUnit.SECONDS)
                SupabaseAgentClient.HttpPostResult(
                    200,
                    """{"success":true,"action":{"type":"done","summary":"OK","verified":true},"requestId":"$reqId"}""",
                    reqId,
                )
            },
            logger = {},
        )
        val req = AgentStepRequest(
            userGoal = "Search Telugu songs",
            currentPackage = "com.google.android.youtube",
            uiElementsJson = JSONObject().put("nodeCount", 1),
            recentSteps = emptyList(),
            commandId = "cmd-abc-123",
            stepIndex = 1,
        )

        val first = async { client.requestStepOutcome(req) }
        // Let first call enter postExecutor and hold the in-flight key
        kotlinx.coroutines.delay(50)
        val second = client.requestStepOutcome(req)
        gate.countDown()
        first.await()

        assertEquals(1, httpCalls.get())
        assertTrue(second is com.example.data.AgentDecisionOutcome.Failure)
    }
}
