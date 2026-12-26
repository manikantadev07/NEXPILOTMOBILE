package com.example.control

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FastLocalCommandRouterTest {

    @Test
    fun `opens video and photo editors instantly`() {
        val capcut = FastLocalCommandRouter.parse("open CapCut")
        assertTrue(capcut is FastLocalCommand.OpenApp)
        assertEquals("CapCut", (capcut as FastLocalCommand.OpenApp).appLabel)
        assertNull(capcut.followUpGoal)

        val snapseed = FastLocalCommandRouter.parse("launch snapseed")
        assertTrue(snapseed is FastLocalCommand.OpenApp)
        assertEquals("Snapseed", (snapseed as FastLocalCommand.OpenApp).appLabel)

        val teluguInshot = FastLocalCommandRouter.parse("ఇన్‌షాట్ ఓపెన్ చేయి")
        assertTrue(teluguInshot is FastLocalCommand.OpenApp)
        assertEquals("InShot", (teluguInshot as FastLocalCommand.OpenApp).appLabel)
    }

    @Test
    fun `opens editor or app immediately and attaches followUpGoal for multi-step commands`() {
        val editCmd = FastLocalCommandRouter.parse("open CapCut and cut the first 5 seconds with subtitles")
        assertTrue(editCmd is FastLocalCommand.OpenApp)
        val open = editCmd as FastLocalCommand.OpenApp
        assertEquals("CapCut", open.appLabel)
        assertNotNull(open.followUpGoal)

        val ytSearch = FastLocalCommandRouter.parse("Open YouTube and search Telugu songs")
        assertTrue(ytSearch is FastLocalCommand.OpenApp)
        val ytOpen = ytSearch as FastLocalCommand.OpenApp
        assertEquals("YouTube", ytOpen.appLabel)
        assertEquals("Open YouTube and search Telugu songs", ytOpen.followUpGoal)

        val waMsg = FastLocalCommandRouter.parse("Open WhatsApp and message Ravi")
        assertTrue(waMsg is FastLocalCommand.OpenApp)
        val waOpen = waMsg as FastLocalCommand.OpenApp
        assertEquals("WhatsApp", waOpen.appLabel)
        assertNotNull(waOpen.followUpGoal)
    }

    @Test
    fun `closes current and named apps in English and Telugu`() {
        val closeCurrent = FastLocalCommandRouter.parse("close app")
        assertTrue(closeCurrent is FastLocalCommand.CloseCurrentApp)

        val closeSwipe = FastLocalCommandRouter.parse("kill current app")
        assertTrue(closeSwipe is FastLocalCommand.CloseCurrentApp)
        assertTrue((closeSwipe as FastLocalCommand.CloseCurrentApp).swipeFromRecents)

        val closeYouTube = FastLocalCommandRouter.parse("close YouTube")
        assertTrue(closeYouTube is FastLocalCommand.CloseNamedApp)
        assertEquals("YouTube", (closeYouTube as FastLocalCommand.CloseNamedApp).appLabel)

        val closeTelugu = FastLocalCommandRouter.parse("వాట్సాప్ క్లోజ్ చేయి")
        assertTrue(closeTelugu is FastLocalCommand.CloseNamedApp)
    }

    @Test
    fun `routes gallery picker and editor cursor gestures`() {
        assertEquals(FastLocalCommand.OpenGalleryPicker, FastLocalCommandRouter.parse("pick video"))
        assertEquals(FastLocalCommand.OpenGalleryPicker, FastLocalCommandRouter.parse("ఫోటో ఎంచుకో"))
        assertEquals(FastLocalCommand.PinchZoom(true), FastLocalCommandRouter.parse("zoom in"))
        assertEquals(FastLocalCommand.PinchZoom(false), FastLocalCommandRouter.parse("zoom out"))
        assertEquals(FastLocalCommand.DragTrim(true), FastLocalCommandRouter.parse("trim right"))
        assertEquals(FastLocalCommand.DragTrim(false), FastLocalCommandRouter.parse("trim left"))
        assertEquals(
            FastLocalCommand.SwipeDirection(FastLocalCommand.SwipeDirection.Direction.LEFT),
            FastLocalCommandRouter.parse("timeline right"),
        )
        assertTrue(FastLocalCommandRouter.parse("double tap") is FastLocalCommand.DoubleTapCenter)
    }

    @Test
    fun `routes navigation commands instantly`() {
        assertEquals(FastLocalCommand.GoHome, FastLocalCommandRouter.parse("go home"))
        assertEquals(FastLocalCommand.GoHome, FastLocalCommandRouter.parse("హోమ్"))
        assertEquals(FastLocalCommand.GoBack, FastLocalCommandRouter.parse("go back"))
        assertEquals(FastLocalCommand.OpenRecents, FastLocalCommandRouter.parse("recent apps"))
    }

    @Test
    fun `routes downloads, file creation, SFX search, and editor imports`() {
        assertEquals(FastLocalCommand.CheckDownloads, FastLocalCommandRouter.parse("check downloads"))
        assertEquals(FastLocalCommand.CheckDownloads, FastLocalCommandRouter.parse("డౌన్‌లోడ్స్ చెక్ చేయి"))

        val srt = FastLocalCommandRouter.parse("create subtitles for travel vlog")
        assertTrue(srt is FastLocalCommand.CreateFile)
        assertTrue((srt as FastLocalCommand.CreateFile).isSrt)

        val note = FastLocalCommandRouter.parse("create file video_script")
        assertTrue(note is FastLocalCommand.CreateFile)
        assertEquals("video_script", (note as FastLocalCommand.CreateFile).title)

        val sfx = FastLocalCommandRouter.parse("search google for cinematic whoosh sound effect")
        assertTrue(sfx is FastLocalCommand.SearchSfx)
        assertTrue((sfx as FastLocalCommand.SearchSfx).query.contains("whoosh"))

        val importVn = FastLocalCommandRouter.parse("import to VN")
        assertTrue(importVn is FastLocalCommand.ImportLatestToEditor)
        assertEquals("VN", (importVn as FastLocalCommand.ImportLatestToEditor).appLabel)
    }

    @Test
    fun `routes play store install workflows and multilingual mid-sentence open commands`() {
        val teluguInstall = FastLocalCommandRouter.parse("Play Store ఓపెన్ చేసి BGMI install చేయి.")
        assertTrue(teluguInstall is FastLocalCommand.InstallApp)
        assertTrue((teluguInstall as FastLocalCommand.InstallApp).targetAppName.contains("bgmi", ignoreCase = true))

        val englishInstall = FastLocalCommandRouter.parse("install BGMI")
        assertTrue(englishInstall is FastLocalCommand.InstallApp)
        assertEquals("bgmi", (englishInstall as FastLocalCommand.InstallApp).targetAppName.lowercase())

        val teluguWhatsApp = FastLocalCommandRouter.parse("వాట్సాప్ ఓపెన్ చేసి Rahul కి మెసేజ్ పంపించు.")
        assertTrue(teluguWhatsApp is FastLocalCommand.OpenApp)
        assertEquals("com.whatsapp", (teluguWhatsApp as FastLocalCommand.OpenApp).packageName)
        assertNotNull(teluguWhatsApp.followUpGoal)

        val teluguSettings = FastLocalCommandRouter.parse("నా ఫోన్‌లో Settings ఓపెన్ చేయి.")
        assertTrue(teluguSettings is FastLocalCommand.OpenApp)
        assertEquals("Settings", (teluguSettings as FastLocalCommand.OpenApp).appLabel)
        assertNull(teluguSettings.followUpGoal)

        val hindiYouTube = FastLocalCommandRouter.parse("यूट्यूब खोलो")
        assertTrue(hindiYouTube is FastLocalCommand.OpenApp)
        assertEquals("com.google.android.youtube", (hindiYouTube as FastLocalCommand.OpenApp).packageName)
    }

    @Test
    fun `routes maps, native photo and video edits, calls, sms, gmail, and play store telugu`() {
        val mapsNav = FastLocalCommandRouter.parse("navigate to Hyderabad airport")
        assertTrue(mapsNav is FastLocalCommand.MapsSearch)
        assertEquals("hyderabad airport", (mapsNav as FastLocalCommand.MapsSearch).query)
        assertTrue(mapsNav.startNavigation)

        val mapsSearch = FastLocalCommandRouter.parse("open petrol bunks in Google Maps")
        assertTrue(mapsSearch is FastLocalCommand.MapsSearch)
        assertEquals("petrol bunks", (mapsSearch as FastLocalCommand.MapsSearch).query)
        assertTrue(!(mapsSearch).startNavigation)

        val photoTelugu = FastLocalCommandRouter.parse("ఈ ఫోటో brightness పెంచి Galleryలో save చేయి")
        assertTrue(photoTelugu is FastLocalCommand.PhotoAdjust)
        assertEquals(28f, (photoTelugu as FastLocalCommand.PhotoAdjust).options.brightness, 0.01f)

        val videoTelugu = FastLocalCommandRouter.parse("ఈ వీడియో మొదటి పది సెకన్లు remove చేసి save చేయి")
        assertTrue(videoTelugu is FastLocalCommand.VideoTrimEdit)
        assertEquals(10_000L, (videoTelugu as FastLocalCommand.VideoTrimEdit).trimStartMs)

        val callEn = FastLocalCommandRouter.parse("call Ravi")
        assertTrue(callEn is FastLocalCommand.CallContact)
        assertEquals("ravi", (callEn as FastLocalCommand.CallContact).recipient)

        val callTe = FastLocalCommandRouter.parse("రాహుల్ కి కాల్ చేయి")
        assertTrue(callTe is FastLocalCommand.CallContact)
        assertEquals("రాహుల్", (callTe as FastLocalCommand.CallContact).recipient)

        val sms = FastLocalCommandRouter.parse("send sms to Rahul saying Running late")
        assertTrue(sms is FastLocalCommand.SmsCompose)
        assertEquals("Rahul", (sms as FastLocalCommand.SmsCompose).recipient)
        assertEquals("Running late", sms.messageText)

        val gmail = FastLocalCommandRouter.parse("email boss@example.com saying Report attached")
        assertTrue(gmail is FastLocalCommand.GmailCompose)
        assertEquals("boss@example.com", (gmail as FastLocalCommand.GmailCompose).recipient)
        assertEquals("Report attached", gmail.messageText)

        val playStoreLo = FastLocalCommandRouter.parse("Play Storeలో BGMI Install చేయి.")
        assertTrue(playStoreLo is FastLocalCommand.InstallApp)
        assertTrue((playStoreLo as FastLocalCommand.InstallApp).targetAppName.contains("bgmi", ignoreCase = true))
    }

    @Test
    fun `routes natural Telugu English and Hindi scroll swipe and navigation variations locally`() {
        val scrollDown = FastLocalCommand.SwipeDirection(FastLocalCommand.SwipeDirection.Direction.UP)
        val scrollUp = FastLocalCommand.SwipeDirection(FastLocalCommand.SwipeDirection.Direction.DOWN)
        val swipeLeft = FastLocalCommand.SwipeDirection(FastLocalCommand.SwipeDirection.Direction.LEFT)
        val swipeRight = FastLocalCommand.SwipeDirection(FastLocalCommand.SwipeDirection.Direction.RIGHT)

        // Exact Part 8 required commands
        assertEquals(scrollDown, FastLocalCommandRouter.parse("కిందకి స్క్రోల్ చేయ్"))
        assertEquals(scrollDown, FastLocalCommandRouter.parse("కిందకి స్క్రోల్ చేయి"))
        assertEquals(scrollDown, FastLocalCommandRouter.parse("కిందికి స్క్రోల్"))
        assertEquals(scrollUp, FastLocalCommandRouter.parse("పైకి స్క్రోల్ చేయి"))
        assertEquals(scrollDown, FastLocalCommandRouter.parse("Scroll down"))
        assertEquals(scrollDown, FastLocalCommandRouter.parse("Please scroll down"))
        assertEquals(swipeLeft, FastLocalCommandRouter.parse("Swipe left"))
        assertEquals(FastLocalCommand.GoBack, FastLocalCommandRouter.parse("వెనక్కి వెళ్ళు"))
        assertEquals(FastLocalCommand.GoHome, FastLocalCommandRouter.parse("హోమ్ స్క్రీన్ ఓపెన్ చేయి"))

        // Additional natural spoken variations (Telugu, English, Hindi)
        assertEquals(scrollDown, FastLocalCommandRouter.parse("కిందికి స్క్రోల్ చేయి."))
        assertEquals(scrollDown, FastLocalCommandRouter.parse("కిందకు జరుపు"))
        assertEquals(scrollDown, FastLocalCommandRouter.parse("స్క్రోల్ డౌన్"))
        assertEquals(scrollDown, FastLocalCommandRouter.parse("Move down"))
        assertEquals(scrollDown, FastLocalCommandRouter.parse("Scroll the screen down!"))
        assertEquals(scrollDown, FastLocalCommandRouter.parse("नीचे स्क्रॉल करो"))
        assertEquals(scrollUp, FastLocalCommandRouter.parse("పైకి జరుపు"))
        assertEquals(scrollUp, FastLocalCommandRouter.parse("ऊपर स्क्रॉल करो"))
        assertEquals(swipeRight, FastLocalCommandRouter.parse("Swipe right please"))
        assertEquals(swipeLeft, FastLocalCommandRouter.parse("ఎడమవైపు జరుపు"))
        assertEquals(swipeRight, FastLocalCommandRouter.parse("కుడివైపు జరుపు"))
        assertEquals(FastLocalCommand.OpenRecents, FastLocalCommandRouter.parse("Open recent apps"))
        assertEquals(FastLocalCommand.OpenRecents, FastLocalCommandRouter.parse("రీసెంట్ యాప్స్ ఓపెన్ చేయి"))
        assertEquals(FastLocalCommand.GoHome, FastLocalCommandRouter.parse("होम स्क्रीन खोलो"))
        assertEquals(FastLocalCommand.GoBack, FastLocalCommandRouter.parse("पीछे जाओ"))
        assertEquals(FastLocalCommand.PinchZoom(true), FastLocalCommandRouter.parse("జూమ్ ఇన్ చేయి"))
        assertTrue(FastLocalCommandRouter.parse("డబుల్ ట్యాప్ చేయి") is FastLocalCommand.DoubleTapCenter)
    }

    @Test
    fun `keeps complex multi-step commands on AI follow-up instead of downgrading to bare local gesture`() {
        val ytComplex = FastLocalCommandRouter.parse("Open YouTube and search for Telugu songs.")
        assertTrue(ytComplex is FastLocalCommand.OpenApp)
        val ytOpen = ytComplex as FastLocalCommand.OpenApp
        assertEquals("YouTube", ytOpen.appLabel)
        assertEquals("Open YouTube and search for Telugu songs.", ytOpen.followUpGoal)

        val scrollAndTap = FastLocalCommandRouter.parse("Scroll down and tap the first video")
        assertNull(scrollAndTap)

        val openAndScroll = FastLocalCommandRouter.parse("Open YouTube and scroll down")
        assertTrue(openAndScroll is FastLocalCommand.OpenApp)
        assertNotNull((openAndScroll as FastLocalCommand.OpenApp).followUpGoal)
    }

    @Test
    fun `routes romanized Telugu and Hindi navigation gestures and app controls`() {
        val scrollDown = FastLocalCommand.SwipeDirection(FastLocalCommand.SwipeDirection.Direction.UP)
        val scrollUp = FastLocalCommand.SwipeDirection(FastLocalCommand.SwipeDirection.Direction.DOWN)
        val swipeLeft = FastLocalCommand.SwipeDirection(FastLocalCommand.SwipeDirection.Direction.LEFT)
        val swipeRight = FastLocalCommand.SwipeDirection(FastLocalCommand.SwipeDirection.Direction.RIGHT)

        assertEquals(scrollDown, FastLocalCommandRouter.parse("kindaki scroll"))
        assertEquals(scrollUp, FastLocalCommandRouter.parse("paiki jarupu"))
        assertEquals(FastLocalCommand.GoBack, FastLocalCommandRouter.parse("venakki vellu"))
        assertEquals(swipeLeft, FastLocalCommandRouter.parse("edama vaipu swipe"))
        assertEquals(swipeRight, FastLocalCommandRouter.parse("kudi jarupu"))

        assertEquals(scrollDown, FastLocalCommandRouter.parse("neeche karo"))
        assertEquals(scrollUp, FastLocalCommandRouter.parse("upar scroll"))
        assertEquals(FastLocalCommand.GoBack, FastLocalCommandRouter.parse("peeche jao"))
        assertEquals(FastLocalCommand.GoHome, FastLocalCommandRouter.parse("home pe jao"))
        assertEquals(swipeLeft, FastLocalCommandRouter.parse("baaye swipe"))
        assertEquals(swipeRight, FastLocalCommandRouter.parse("daaye swipe"))

        val ytOpenTe = FastLocalCommandRouter.parse("YouTube open cheyi")
        assertTrue(ytOpenTe is FastLocalCommand.OpenApp)
        assertEquals("com.google.android.youtube", (ytOpenTe as FastLocalCommand.OpenApp).packageName)

        val waOpenHi = FastLocalCommandRouter.parse("WhatsApp kholo")
        assertTrue(waOpenHi is FastLocalCommand.OpenApp)
        assertEquals("com.whatsapp", (waOpenHi as FastLocalCommand.OpenApp).packageName)

        val closeBandKaro = FastLocalCommandRouter.parse("app band karo")
        assertTrue(closeBandKaro is FastLocalCommand.CloseCurrentApp)
    }

    @Test
    fun `routes polite prefix punctuation hyphen and gesture variations across languages`() {
        val scrollDown = FastLocalCommand.SwipeDirection(FastLocalCommand.SwipeDirection.Direction.UP)
        val scrollUp = FastLocalCommand.SwipeDirection(FastLocalCommand.SwipeDirection.Direction.DOWN)

        val smallScrollDown = FastLocalCommand.SwipeDirection(FastLocalCommand.SwipeDirection.Direction.UP, isSmall = true)
        assertEquals(smallScrollDown, FastLocalCommandRouter.parse("దయచేసి కొంచెం కిందికి స్క్రోల్ చేయండి"))
        assertEquals(smallScrollDown, FastLocalCommandRouter.parse("कृपया थोड़ा नीचे खिसकाओ"))
        assertEquals(smallScrollDown, FastLocalCommandRouter.parse("ok please scroll-down a bit"))
        assertEquals(scrollDown, FastLocalCommandRouter.parse("page down"))
        assertEquals(scrollUp, FastLocalCommandRouter.parse("page up"))
        assertEquals(scrollDown, FastLocalCommandRouter.parse("flick up"))
        assertEquals(scrollUp, FastLocalCommandRouter.parse("flick down"))

        assertTrue(FastLocalCommandRouter.parse("double-tap screen") is FastLocalCommand.DoubleTapCenter)
        assertTrue(FastLocalCommandRouter.parse("tap twice") is FastLocalCommand.DoubleTapCenter)
        assertTrue(FastLocalCommandRouter.parse("రెండు సార్లు నొక్కు") is FastLocalCommand.DoubleTapCenter)
        assertTrue(FastLocalCommandRouter.parse("दो बार टैप") is FastLocalCommand.DoubleTapCenter)

        assertEquals(FastLocalCommand.PinchZoom(true), FastLocalCommandRouter.parse("make it bigger"))
        assertEquals(FastLocalCommand.PinchZoom(false), FastLocalCommandRouter.parse("make it smaller"))
        assertEquals(FastLocalCommand.PinchZoom(true), FastLocalCommandRouter.parse("बड़ा करो"))
        assertEquals(FastLocalCommand.PinchZoom(false), FastLocalCommandRouter.parse("छोटा करो"))
    }

    @Test
    fun `routes expanded Telugu and Hindi core actions and preserves playback guards`() {
        assertEquals(FastLocalCommand.CheckDownloads, FastLocalCommandRouter.parse("डाउनलोड्स दिखाओ"))
        assertEquals(FastLocalCommand.CheckDownloads, FastLocalCommandRouter.parse("డౌన్‌లోడ్స్ చూపించు"))
        assertEquals(FastLocalCommand.OpenGalleryPicker, FastLocalCommandRouter.parse("फोटो चुनो"))

        val callHi = FastLocalCommandRouter.parse("राहुल को कॉल करो")
        assertTrue(callHi is FastLocalCommand.CallContact)
        assertEquals("राहुल", (callHi as FastLocalCommand.CallContact).recipient)

        val callTe = FastLocalCommandRouter.parse("రవి కి ఫోన్ చేయండి")
        assertTrue(callTe is FastLocalCommand.CallContact)
        assertEquals("రవి", (callTe as FastLocalCommand.CallContact).recipient)

        val installHi = FastLocalCommandRouter.parse("प्ले स्टोर से BGMI इंस्टॉल करो")
        assertTrue(installHi is FastLocalCommand.InstallApp)
        assertTrue((installHi as FastLocalCommand.InstallApp).targetAppName.contains("bgmi", ignoreCase = true))

        assertTrue(FastLocalCommandRouter.parse("ऐप बंद कीजिए") is FastLocalCommand.CloseCurrentApp)

        val waHi = FastLocalCommandRouter.parse("व्हाट्सऐप खोलिए")
        assertTrue(waHi is FastLocalCommand.OpenApp)
        assertEquals("com.whatsapp", (waHi as FastLocalCommand.OpenApp).packageName)

        val muteTe = FastLocalCommandRouter.parse("వీడియో మ్యూట్ చేయి")
        assertTrue(muteTe is FastLocalCommand.VideoTrimEdit)
        assertTrue((muteTe as FastLocalCommand.VideoTrimEdit).removeAudio)

        val muteHi = FastLocalCommandRouter.parse("वीडियो म्यूट करो")
        assertTrue(muteHi is FastLocalCommand.VideoTrimEdit)
        assertTrue((muteHi as FastLocalCommand.VideoTrimEdit).removeAudio)

        val brightTe = FastLocalCommandRouter.parse("ఫోటో బ్రైట్నెస్ తగ్గించు")
        assertTrue(brightTe is FastLocalCommand.PhotoAdjust)
        assertTrue((brightTe as FastLocalCommand.PhotoAdjust).options.brightness < 0f)

        val brightHi = FastLocalCommandRouter.parse("फ़ोटो ब्राइटनेस कम करो")
        assertTrue(brightHi is FastLocalCommand.PhotoAdjust)
        assertTrue((brightHi as FastLocalCommand.PhotoAdjust).options.brightness < 0f)

        // Safety guards: song play and multi-step commands must not downgrade
        val songPlayHi = FastLocalCommandRouter.parse("गाना चलाओ")
        assertTrue(songPlayHi !is FastLocalCommand.OpenApp)
        assertNull(FastLocalCommandRouter.parse("Scroll down and tap the first video"))

        val maheshYt = FastLocalCommandRouter.parse("Open YouTube and search for Mahesh Babu songs")
        assertTrue(maheshYt is FastLocalCommand.OpenApp)
        assertEquals("Open YouTube and search for Mahesh Babu songs", (maheshYt as FastLocalCommand.OpenApp).followUpGoal)
    }
}
