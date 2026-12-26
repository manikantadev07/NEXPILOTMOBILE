package com.example.control

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlayStoreInstallerTest {

    @Test
    fun `resolves known official Play Store package ids`() {
        assertEquals("BGMI" to "com.pubg.imobile", PlayStoreInstaller.resolveKnownOfficialApp("BGMI"))
        assertEquals("BGMI" to "com.pubg.imobile", PlayStoreInstaller.resolveKnownOfficialApp("install bgmi game"))
        assertEquals("VN Video Editor" to "com.frontrow.vlog", PlayStoreInstaller.resolveKnownOfficialApp("vn"))
        assertEquals("CapCut" to "com.lemon.lvoverseas", PlayStoreInstaller.resolveKnownOfficialApp("capcut"))
        assertEquals("InShot" to "com.camerasideas.instashot", PlayStoreInstaller.resolveKnownOfficialApp("inshot"))
        assertEquals("WhatsApp" to "com.whatsapp", PlayStoreInstaller.resolveKnownOfficialApp("whatsapp"))
    }

    @Test
    fun `returns null for unknown apps so installer falls back to official store search`() {
        assertNull(PlayStoreInstaller.resolveKnownOfficialApp("SomeUnknownCustomApp123"))
        assertNull(PlayStoreInstaller.resolveKnownOfficialApp(""))
    }
}
