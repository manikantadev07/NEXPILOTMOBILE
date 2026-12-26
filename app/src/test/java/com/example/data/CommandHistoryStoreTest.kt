package com.example.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.ui.screens.formatRelativeTimestamp
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CommandHistoryStoreTest {

    private lateinit var context: Context

    @Before
    fun setUp() = runBlocking {
        context = ApplicationProvider.getApplicationContext()
        CommandHistoryStore.clearHistory(null)
        CommandHistoryStore.clearHistory(context)
    }

    @After
    fun tearDown() = runBlocking {
        CommandHistoryStore.clearHistory(null)
        CommandHistoryStore.clearHistory(context)
    }

    @Test
    fun `tracks command lifecycle in memory when context is null`() = runBlocking {
        val id = CommandHistoryStore.startRecord(
            context = null,
            commandText = "  Open YouTube and search Telugu songs  ",
            isFastPath = false,
            timestampMs = 1_700_000_000_000L,
        )

        CommandHistoryStore.appendStep(null, id, "open_app(YouTube)")
        CommandHistoryStore.appendStep(null, id, "   ")
        CommandHistoryStore.appendStep(null, id, "type_and_search(Telugu songs)")
        CommandHistoryStore.updateRecord(
            context = null,
            recordId = id,
            outcomeSummary = "Playing Telugu songs on YouTube.",
            status = CommandOutcomeStatus.COMPLETED,
        )

        val records = CommandHistoryStore.getHistory(null)
        assertEquals(1, records.size)
        val rec = records.first()
        assertEquals(id, rec.id)
        assertEquals("Open YouTube and search Telugu songs", rec.commandText)
        assertEquals(listOf("open_app(YouTube)", "type_and_search(Telugu songs)"), rec.steps)
        assertEquals("Playing Telugu songs on YouTube.", rec.outcomeSummary)
        assertEquals(CommandOutcomeStatus.COMPLETED, rec.status)
        assertFalse(rec.isFastPath)
    }

    @Test
    fun `retains newest first and enforces 50 record limit`() = runBlocking {
        repeat(55) { index ->
            CommandHistoryStore.startRecord(
                context = null,
                commandText = "Command $index",
                isFastPath = index % 2 == 0,
                timestampMs = 1_700_000_000_000L + index,
            )
        }

        val records = CommandHistoryStore.getHistory(null)
        assertEquals(50, records.size)
        assertEquals("Command 54", records.first().commandText)
        assertEquals("Command 5", records.last().commandText)
    }

    @Test
    fun `encode and decode round-trips all fields and handles invalid json`() {
        val sample = listOf(
            VoiceCommandRecord(
                id = "rec-1",
                commandText = "Scroll down",
                timestampMs = 1_700_000_001_000L,
                steps = listOf("scroll_down()"),
                outcomeSummary = "Done.",
                status = CommandOutcomeStatus.COMPLETED,
                isFastPath = true,
            ),
            VoiceCommandRecord(
                id = "rec-2",
                commandText = "Delete draft",
                timestampMs = 1_700_000_002_000L,
                steps = listOf("tap(Delete)"),
                outcomeSummary = "Cancelled by user.",
                status = CommandOutcomeStatus.CANCELLED,
                isFastPath = false,
            ),
        )

        val encoded = CommandHistoryStore.encodeList(sample)
        val decoded = CommandHistoryStore.decodeList(encoded)
        assertEquals(sample, decoded)

        assertTrue(CommandHistoryStore.decodeList(null).isEmpty())
        assertTrue(CommandHistoryStore.decodeList("").isEmpty())
        assertTrue(CommandHistoryStore.decodeList("not-valid-json").isEmpty())
    }

    @Test
    fun `persists records to DataStore and clears cleanly`() = runBlocking {
        val id = CommandHistoryStore.startRecord(
            context = context,
            commandText = "Open Settings",
            isFastPath = true,
            timestampMs = 1_700_000_005_000L,
        )
        CommandHistoryStore.appendStep(context, id, "open_app(Settings)")
        CommandHistoryStore.updateRecord(
            context = context,
            recordId = id,
            outcomeSummary = "Opened Settings.",
            status = CommandOutcomeStatus.COMPLETED,
        )

        val observed = CommandHistoryStore.observeHistory(context).first()
        assertEquals(1, observed.size)
        assertEquals("Open Settings", observed.first().commandText)
        assertTrue(observed.first().isFastPath)
        assertEquals(listOf("open_app(Settings)"), observed.first().steps)

        CommandHistoryStore.clearHistory(context)
        assertTrue(CommandHistoryStore.getHistory(context).isEmpty())
    }

    @Test
    fun `formats relative timestamps cleanly`() {
        val now = 1_700_000_000_000L
        assertEquals("Recent", formatRelativeTimestamp(0L, now))
        assertEquals("Just now", formatRelativeTimestamp(now - 20_000L, now))
        assertEquals("15m ago", formatRelativeTimestamp(now - 15 * 60_000L, now))
        assertEquals("3h ago", formatRelativeTimestamp(now - 3 * 3_600_000L, now))
    }
}
