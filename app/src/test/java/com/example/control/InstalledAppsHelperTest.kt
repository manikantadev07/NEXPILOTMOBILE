package com.example.control

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class InstalledAppsHelperTest {

    private val sampleApps = listOf(
        InstalledAppInfo("YouTube", "youtube", "com.google.android.youtube"),
        InstalledAppInfo("YouTube Music", "youtube music", "com.google.android.apps.youtube.music"),
        InstalledAppInfo("WhatsApp", "whatsapp", "com.whatsapp"),
        InstalledAppInfo("Google Chrome", "google chrome", "com.android.chrome"),
        InstalledAppInfo("Instagram", "instagram", "com.instagram.android"),
        InstalledAppInfo("Settings", "settings", "com.android.settings"),
        InstalledAppInfo("Google Play Store", "google play store", "com.android.vending"),
        InstalledAppInfo("CapCut", "capcut", "com.lemon.lvoverseas"),
    )

    @Test
    fun `resolves exact names, synonyms, and package names cleanly`() {
        assertEquals(
            "com.google.android.youtube",
            InstalledAppsHelper.resolveFromList(sampleApps, "youtube")?.packageName,
        )
        assertEquals(
            "com.whatsapp",
            InstalledAppsHelper.resolveFromList(sampleApps, "Whats App")?.packageName,
        )
        assertEquals(
            "com.android.chrome",
            InstalledAppsHelper.resolveFromList(sampleApps, "chrome")?.packageName,
        )
        assertEquals(
            "com.android.vending",
            InstalledAppsHelper.resolveFromList(sampleApps, "playstore")?.packageName,
        )
        assertEquals(
            "com.android.settings",
            InstalledAppsHelper.resolveFromList(sampleApps, "com.android.settings")?.packageName,
        )
    }

    @Test
    fun `resolves mild voice typos fuzzily and rejects unrelated garbage`() {
        val typo = InstalledAppsHelper.resolveFromList(sampleApps, "watsapp")
        assertNotNull(typo)
        assertEquals("com.whatsapp", typo?.packageName)

        val unknown = InstalledAppsHelper.resolveFromList(sampleApps, "zzzznonexistentapp")
        assertNull(unknown)
    }
}
