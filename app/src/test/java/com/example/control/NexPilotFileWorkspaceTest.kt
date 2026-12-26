package com.example.control

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NexPilotFileWorkspaceTest {

    @Test
    fun `sanitizes filenames against path traversal and special chars`() {
        assertEquals("whoosh_sfx.mp3", NexPilotFileWorkspace.sanitizeFileName("../whoosh/sfx.mp3"))
        assertEquals("captions.srt", NexPilotFileWorkspace.sanitizeFileName("..\\captions.srt"))
        assertEquals("nexpilot_file.txt", NexPilotFileWorkspace.sanitizeFileName("../../.."))
    }

    @Test
    fun `blocks non-https and private or loopback download urls`() {
        assertTrue(NexPilotFileWorkspace.isSafePublicHttpsUrl("https://cdn.example.com/sfx/whoosh.mp3"))
        assertFalse(NexPilotFileWorkspace.isSafePublicHttpsUrl("http://cdn.example.com/sfx/whoosh.mp3"))
        assertFalse(NexPilotFileWorkspace.isSafePublicHttpsUrl("https://localhost/audio.mp3"))
        assertFalse(NexPilotFileWorkspace.isSafePublicHttpsUrl("https://127.0.0.1/audio.mp3"))
        assertFalse(NexPilotFileWorkspace.isSafePublicHttpsUrl("https://169.254.169.254/latest/meta-data"))
        assertFalse(NexPilotFileWorkspace.isSafePublicHttpsUrl("https://192.168.1.5/audio.mp3"))
        assertFalse(NexPilotFileWorkspace.isSafePublicHttpsUrl("https://10.0.0.2/audio.mp3"))
    }

    @Test
    fun `generates valid SRT subtitle cues`() {
        val srt = NexPilotFileWorkspace.buildSrtContent(
            listOf("Hello everyone", "Edited with NexPilot"),
            secondsPerCue = 3,
        )
        assertTrue(srt.contains("1\n00:00:00,000 --> 00:00:03,000\nHello everyone"))
        assertTrue(srt.contains("2\n00:00:03,000 --> 00:00:06,000\nEdited with NexPilot"))
    }

    @Test
    fun `guesses accurate audio and subtitle mime types`() {
        assertEquals("audio/mpeg", NexPilotFileWorkspace.guessMimeType("whoosh.mp3"))
        assertEquals("audio/wav", NexPilotFileWorkspace.guessMimeType("riser.wav"))
        assertEquals("application/x-subrip", NexPilotFileWorkspace.guessMimeType("captions.srt"))
    }
}
