package com.example.control

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechLanguageManagerTest {

    @Test
    fun `detects native scripts for all six supported languages`() {
        assertEquals(SupportedLang.TE, SpeechLanguageManager.detectLanguage("వాట్సాప్ ఓపెన్ చేయి"))
        assertEquals(SupportedLang.HI, SpeechLanguageManager.detectLanguage("यूट्यूब खोलो"))
        assertEquals(SupportedLang.TA, SpeechLanguageManager.detectLanguage("வாட்ஸ்அப் திறக்கவும்"))
        assertEquals(SupportedLang.KN, SpeechLanguageManager.detectLanguage("ವಾಟ್ಸಾಪ್ ತೆರೆಯಿರಿ"))
        assertEquals(SupportedLang.ML, SpeechLanguageManager.detectLanguage("വാട്സ്ആപ്പ് തുറക്കൂ"))
        assertEquals(SupportedLang.EN, SpeechLanguageManager.detectLanguage("Open YouTube and search music"))
    }

    @Test
    fun `detects mixed romanized Telugu and Hindi hints`() {
        assertEquals(SupportedLang.TE, SpeechLanguageManager.detectLanguage("WhatsApp open cheyi"))
        assertEquals(SupportedLang.TE, SpeechLanguageManager.detectLanguage("video modati 10 sekanlu teesi"))
        assertEquals(SupportedLang.HI, SpeechLanguageManager.detectLanguage("YouTube kholo"))
        assertEquals(SupportedLang.HI, SpeechLanguageManager.detectLanguage("message bhejo Rahul ko"))
    }

    @Test
    fun `parses BCP-47 tags and auto safely`() {
        assertEquals(SupportedLang.TE, SpeechLanguageManager.fromBcp47OrAuto("te-IN"))
        assertEquals(SupportedLang.EN, SpeechLanguageManager.fromBcp47OrAuto("en-IN"))
        assertEquals(SupportedLang.HI, SpeechLanguageManager.fromBcp47OrAuto("hi-IN"))
        assertNull(SpeechLanguageManager.fromBcp47OrAuto("auto"))
        assertNull(SpeechLanguageManager.fromBcp47OrAuto(""))
    }

    @Test
    fun `recognizes affirmative and negative confirmations across languages`() {
        assertTrue(SpeechLanguageManager.isAffirmative("yes"))
        assertTrue(SpeechLanguageManager.isAffirmative("Okay."))
        assertTrue(SpeechLanguageManager.isAffirmative("అవును"))
        assertTrue(SpeechLanguageManager.isAffirmative("cheyi"))
        assertTrue(SpeechLanguageManager.isAffirmative("हाँ"))
        assertTrue(SpeechLanguageManager.isAffirmative("ஆம்"))
        assertTrue(SpeechLanguageManager.isAffirmative("ಹೌದು"))
        assertTrue(SpeechLanguageManager.isAffirmative("അതെ"))
        assertFalse(SpeechLanguageManager.isAffirmative("maybe later"))

        assertTrue(SpeechLanguageManager.isNegative("no"))
        assertTrue(SpeechLanguageManager.isNegative("cancel"))
        assertTrue(SpeechLanguageManager.isNegative("వద్దు"))
        assertTrue(SpeechLanguageManager.isNegative("vaddu"))
        assertTrue(SpeechLanguageManager.isNegative("नहीं"))
        assertTrue(SpeechLanguageManager.isNegative("இல்லை"))
        assertTrue(SpeechLanguageManager.isNegative("ಬೇಡ"))
        assertTrue(SpeechLanguageManager.isNegative("വേണ്ട"))
        assertFalse(SpeechLanguageManager.isNegative("proceed"))
    }

    @Test
    fun `generates natural native-language prompts and completions`() {
        assertTrue(SpeechLanguageManager.openedApp(SupportedLang.TE, "YouTube").contains("YouTube"))
        assertTrue(SpeechLanguageManager.confirmSendMessage(SupportedLang.TE, "Ravi", "Hello").contains("Ravi"))
        assertTrue(SpeechLanguageManager.confirmCall(SupportedLang.EN, "Mom").contains("Mom"))
        assertTrue(SpeechLanguageManager.multipleContacts(SupportedLang.TE, listOf("Rahul A", "Rahul B")).contains("Rahul A"))
        assertTrue(SpeechLanguageManager.mapsOpened(SupportedLang.EN, "Hyderabad", true).contains("Hyderabad"))
        assertTrue(SpeechLanguageManager.stopped(SupportedLang.TE).isNotBlank())
        assertTrue(SpeechLanguageManager.pickMediaFirst(SupportedLang.EN, true).contains("video"))
        assertTrue(SpeechLanguageManager.pickMediaFirst(SupportedLang.EN, false).contains("photo"))
        assertTrue(SpeechLanguageManager.backendUnavailable(SupportedLang.TE).contains("ఇంటర్నెట్"))
        assertTrue(SpeechLanguageManager.sessionExpired(SupportedLang.TE).contains("Sign In"))
        assertTrue(SpeechLanguageManager.configMissing(SupportedLang.EN, "SUPABASE_URL").contains("SUPABASE_URL"))
        assertTrue(SpeechLanguageManager.functionNotDeployed(SupportedLang.EN).contains("Supabase"))
    }
}
