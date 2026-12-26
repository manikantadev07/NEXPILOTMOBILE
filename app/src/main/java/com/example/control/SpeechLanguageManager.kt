package com.example.control

import java.util.Locale

enum class SupportedLang(val bcp47: String, val code: String, val displayLabel: String) {
    EN("en-IN", "en", "English"),
    TE("te-IN", "te", "తెలుగు"),
    HI("hi-IN", "hi", "हिन्दी"),
    TA("ta-IN", "ta", "தமிழ்"),
    KN("kn-IN", "kn", "ಕನ್ನಡ"),
    ML("ml-IN", "ml", "മലയാളം"),
    BN("bn-IN", "bn", "বাংলা"),
    MR("mr-IN", "mr", "मराठी"),
}

/**
 * Detects spoken instruction language (native script + mixed romanized Telugu/Hindi hints)
 * and produces natural, consistent native-language feedback and approval prompts.
 */
object SpeechLanguageManager {

    private val ROMANIZED_TELUGU_HINTS = Regex(
        "\\b(cheyi|cheyyi|chey|cheppu|pampinchu|pampu|open cheyi|close cheyi|teruvu|vetuku|kaavali|kavali|" +
            "naa|naku|eppudu|ela|akkada|ikkada|lo|ki|ni|pettandi|pettu|teesi|choodu|chudu|modati|sekanlu|" +
            "paata|pata|paatalu|patalu|kindaki|kindiki|kindaku|paiki|paiku|venakki|venakaki|jarupu|" +
            "rendo|rendava|moodo|moodava|naalgo|naalgava|aido|aidava|chivari|aaro|aedo|enimido|tommido|pado|" +
            "sinima|avunu|vaddu|sare|aapu|inkemaina)\\b",
        RegexOption.IGNORE_CASE,
    )

    private val ROMANIZED_HINDI_HINTS = Regex(
        "\\b(kholo|bhejo|band karo|lagao|banao|dikhao|dhundo|karo|mujhe|mera|meri|kya|kaise|aur|" +
            "neeche|upar|peeche|paanchva|pahla|doosra|teesra|gaana|bajao)\\b",
        RegexOption.IGNORE_CASE,
    )

    private val CLEAR_ENGLISH_COMMAND_HINTS = Regex(
        "\\b(open|close|launch|search|find|play|pause|scroll|swipe|tap|click|select|go|back|home|" +
            "recent|zoom|double|trim|create|check|import|download|navigate|call|send|email|sms|text|" +
            "first|second|third|fourth|fifth|sixth|seventh|eighth|ninth|tenth|last|this|that|song|video|image|result|button|please|switch|stop)\\b",
        RegexOption.IGNORE_CASE,
    )

    fun detectLanguage(text: String): SupportedLang = detectLanguage(text, null)

    fun detectLanguage(text: String, conversationLang: SupportedLang?): SupportedLang {
        for (ch in text) {
            when (ch) {
                in '\u0C00'..'\u0C7F' -> return SupportedLang.TE
                in '\u0980'..'\u09FF' -> return SupportedLang.BN
                in '\u0900'..'\u097F' -> {
                    val marathiHints = listOf("आहे", "नाही", "करा", "उघडा", "खाली", "वर", "मागे", "बंद करा", "मराठी")
                    return if (marathiHints.any { text.contains(it) }) SupportedLang.MR else SupportedLang.HI
                }
                in '\u0B80'..'\u0BFF' -> return SupportedLang.TA
                in '\u0C80'..'\u0CFF' -> return SupportedLang.KN
                in '\u0D00'..'\u0D7F' -> return SupportedLang.ML
            }
        }
        val lower = text.lowercase(Locale.ROOT)
        if (ROMANIZED_TELUGU_HINTS.containsMatchIn(lower)) return SupportedLang.TE
        if (ROMANIZED_HINDI_HINTS.containsMatchIn(lower)) return SupportedLang.HI
        if (CLEAR_ENGLISH_COMMAND_HINTS.containsMatchIn(lower)) return SupportedLang.EN
        return conversationLang ?: SupportedLang.EN
    }

    fun fromBcp47OrAuto(tag: String): SupportedLang? = when (tag.lowercase(Locale.ROOT).substringBefore('-')) {
        "te" -> SupportedLang.TE
        "hi" -> SupportedLang.HI
        "ta" -> SupportedLang.TA
        "kn" -> SupportedLang.KN
        "ml" -> SupportedLang.ML
        "bn" -> SupportedLang.BN
        "mr" -> SupportedLang.MR
        "en" -> SupportedLang.EN
        else -> null
    }

    fun openedApp(lang: SupportedLang, appLabel: String): String = when (lang) {
        SupportedLang.TE -> "$appLabel ఓపెన్ చేశాను. ఇంకేమైనా సహాయం కావాలా?"
        SupportedLang.HI -> "$appLabel खोल दिया है। और क्या मदद करूं?"
        SupportedLang.TA -> "$appLabel திறக்கப்பட்டது. வேறு ஏதாவது உதவி வேண்டுமா?"
        SupportedLang.KN -> "$appLabel ತೆರೆಯಲಾಗಿದೆ. ಇನ್ನೇನಾದರೂ ಸಹಾಯ ಬೇಕಾ?"
        SupportedLang.ML -> "$appLabel തുറന്നു. മറ്റെന്തെങ്കിലും സഹായം വേണോ?"
        SupportedLang.BN -> "$appLabel খোলা হয়েছে। আর কিছু সাহায্য লাগবে?"
        SupportedLang.MR -> "$appLabel उघडले आहे. आणखी काही मदत हवी का?"
        SupportedLang.EN -> "Opened $appLabel. Anything else?"
    }

    fun openingApp(lang: SupportedLang, appLabel: String): String = when (lang) {
        SupportedLang.TE -> "$appLabel ఓపెన్ చేస్తున్నాను."
        SupportedLang.HI -> "$appLabel खोल रहा हूं।"
        SupportedLang.TA -> "$appLabel திறக்கிறேன்."
        SupportedLang.KN -> "$appLabel ತೆರೆಯುತ್ತಿದ್ದೇನೆ."
        SupportedLang.ML -> "$appLabel തുറക്കുന്നു."
        SupportedLang.BN -> "$appLabel খুলছি।"
        SupportedLang.MR -> "$appLabel उघडत आहे."
        SupportedLang.EN -> "Opening $appLabel."
    }

    fun closedApp(lang: SupportedLang, appLabel: String? = null): String = when (lang) {
        SupportedLang.TE -> if (appLabel != null) "$appLabel క్లోజ్ చేశాను. ఇంకేమైనా కావాలా?" else "క్లోజ్ చేశాను. ఇంకేమైనా కావాలా?"
        SupportedLang.HI -> if (appLabel != null) "$appLabel बंद कर दिया है।" else "बंद कर दिया है।"
        SupportedLang.TA -> if (appLabel != null) "$appLabel மூடப்பட்டது." else "மூடப்பட்டது."
        SupportedLang.KN -> if (appLabel != null) "$appLabel ಮುಚ್ಚಲಾಗಿದೆ." else "ಮುಚ್ಚಲಾಗಿದೆ."
        SupportedLang.ML -> if (appLabel != null) "$appLabel അടച്ചു." else "അടച്ചു."
        SupportedLang.BN -> if (appLabel != null) "$appLabel বন্ধ করা হয়েছে।" else "বন্ধ করা হয়েছে।"
        SupportedLang.MR -> if (appLabel != null) "$appLabel बंद केले आहे." else "बंद केले आहे."
        SupportedLang.EN -> if (appLabel != null) "Closed $appLabel. Anything else?" else "Closed. Anything else?"
    }

    fun done(lang: SupportedLang): String = when (lang) {
        SupportedLang.TE -> "పూర్తయింది. ఇంకేమైనా కావాలా?"
        SupportedLang.HI -> "हो गया। और कुछ?"
        SupportedLang.TA -> "முடிந்தது. வேறு ஏதாவது?"
        SupportedLang.KN -> "ಮುಗಿಯಿತು. ಇನ್ನೇನಾದರೂ?"
        SupportedLang.ML -> "കഴിഞ്ഞു. മറ്റെന്തെങ്കിലും?"
        SupportedLang.BN -> "হয়ে গেছে। আর কিছু?"
        SupportedLang.MR -> "झाले. आणखी काही?"
        SupportedLang.EN -> "Done. Anything else?"
    }

    fun cancelled(lang: SupportedLang): String = when (lang) {
        SupportedLang.TE -> "రద్దు చేశాను. ఇంకేమైనా సహాయం కావాలా?"
        SupportedLang.HI -> "रद्द कर दिया है। और कुछ?"
        SupportedLang.TA -> "ரத்து செய்யப்பட்டது. வேறு ஏதாவது?"
        SupportedLang.KN -> "ರದ್ದುಗೊಳಿಸಲಾಗಿದೆ. ಇನ್ನೇನಾದರೂ?"
        SupportedLang.ML -> "റദ്ദാക്കി. മറ്റെന്തെങ്കിലും?"
        SupportedLang.BN -> "বাতিল করা হয়েছে। আর কিছু?"
        SupportedLang.MR -> "रद्द केले आहे. आणखी काही?"
        SupportedLang.EN -> "Cancelled. Anything else?"
    }

    fun alreadyInstalledOffer(lang: SupportedLang, appLabel: String): String = when (lang) {
        SupportedLang.TE -> "$appLabel ఇప్పటికే ఇన్‌స్టాల్ అయి ఉంది. ఓపెన్ చేయమంటారా?"
        SupportedLang.HI -> "$appLabel पहले से इंस्टॉल है। क्या इसे खोलूं?"
        SupportedLang.TA -> "$appLabel ஏற்கனவே நிறுவப்பட்டுள்ளது. திறக்கவா?"
        SupportedLang.KN -> "$appLabel ಈಗಾಗಲೇ ಇನ್‌ಸ್ಟಾಲ್ ಆಗಿದೆ. ತೆರೆಯಲಾ?"
        SupportedLang.ML -> "$appLabel ഇതിനകം ഇൻസ്റ്റാൾ ചെയ്തിട്ടുണ്ട്. തുറക്കണോ?"
        SupportedLang.BN -> "$appLabel ইতিমধ্যেই ইনস্টল করা আছে। খুলব?"
        SupportedLang.MR -> "$appLabel आधीपासून इन्स्टॉल आहे. उघडू का?"
        SupportedLang.EN -> "$appLabel is already installed. Open it?"
    }

    fun notInstalledOpeningStore(lang: SupportedLang, appLabel: String): String = when (lang) {
        SupportedLang.TE -> "$appLabel ఇన్‌స్టాల్ కాలేదు. Play Store ఓపెన్ చేస్తున్నాను."
        SupportedLang.HI -> "$appLabel इंस्टॉल नहीं है। Play Store खोल रहा हूं।"
        SupportedLang.TA -> "$appLabel நிறுவப்படவில்லை. Play Store திறக்கிறேன்."
        SupportedLang.KN -> "$appLabel ಇನ್‌ಸ್ಟಾಲ್ ಆಗಿಲ್ಲ. Play Store ತೆರೆಯುತ್ತಿದ್ದೇನೆ."
        SupportedLang.ML -> "$appLabel ഇൻസ്റ്റാൾ ചെയ്തിട്ടില്ല. Play Store തുറക്കുന്നു."
        SupportedLang.BN -> "$appLabel ইনস্টল করা নেই। Play Store খুলছি।"
        SupportedLang.MR -> "$appLabel इन्स्टॉल नाही. Play Store उघडत आहे."
        SupportedLang.EN -> "$appLabel isn't installed. Opening Play Store."
    }

    fun confirmSendMessage(lang: SupportedLang, recipient: String?, message: String?): String = when (lang) {
        SupportedLang.TE -> {
            val who = recipient?.let { "$it కి" } ?: "ఈ కాంటాక్ట్‌కి"
            val body = message?.let { "\"${it.take(120)}\" " } ?: ""
            "$who ${body}ఈ మెసేజ్ పంపించాలా?"
        }
        SupportedLang.HI -> {
            val who = recipient ?: "इस संपर्क को"
            val body = message?.let { "\"${it.take(120)}\" " } ?: ""
            "क्या $who को ${body}संदेश भेजें?"
        }
        SupportedLang.TA -> "${recipient ?: "இவருக்கு"} இந்த செய்தியை அனுப்பவா?"
        SupportedLang.KN -> "${recipient ?: "ಇವರಿಗೆ"} ಈ ಸಂದೇಶ ಕಳುಹಿಸాలా?"
        SupportedLang.ML -> "${recipient ?: "ഇയാൾക്ക്"} ഈ സന്ദേശം അയയ്ക്കണോ?"
        SupportedLang.BN -> "${recipient ?: "এনাকে"} এই বার্তা পাঠাব?"
        SupportedLang.MR -> "${recipient ?: "यांना"} हा संदेश पाठवू का?"
        SupportedLang.EN -> buildString {
            append("Send ")
            if (!message.isNullOrBlank()) append("\"${message.take(120)}\" ") else append("this message ")
            if (!recipient.isNullOrBlank()) append("to $recipient?") else append("now?")
        }
    }

    fun confirmCall(lang: SupportedLang, recipient: String): String = when (lang) {
        SupportedLang.TE -> "$recipient కి కాల్ చేయాలా?"
        SupportedLang.HI -> "क्या $recipient को कॉल करें?"
        SupportedLang.TA -> "$recipient அவர்களுக்கு அழைக்கவா?"
        SupportedLang.KN -> "$recipient ಗೆ ಕರೆ ಮಾಡಲಾ?"
        SupportedLang.ML -> "$recipient നെ വിളിക്കണോ?"
        SupportedLang.BN -> "$recipient কে কল করব?"
        SupportedLang.MR -> "$recipient ला कॉल करू का?"
        SupportedLang.EN -> "Open dialer to call $recipient?"
    }

    fun mapsOpened(lang: SupportedLang, query: String, navigating: Boolean): String = when (lang) {
        SupportedLang.TE -> if (navigating) "$query కి నావిగేషన్ ఓపెన్ చేశాను." else "Google Maps లో $query వెతుకుతున్నాను."
        SupportedLang.HI -> if (navigating) "$query के लिए नेविगेशन खोल दिया है।" else "Google Maps में $query खोज रहा हूं।"
        SupportedLang.TA -> if (navigating) "$query வழிகாட்டுதல் திறக்கப்பட்டது." else "Google Maps-இல் $query தேடுகிறேன்."
        SupportedLang.KN -> if (navigating) "$query ಗೆ ನ್ಯಾವಿಗೇಷನ್ ತೆರೆಯಲಾಗಿದೆ." else "Google Maps ನಲ್ಲಿ $query ಹುಡುಕುತ್ತಿದ್ದೇನೆ."
        SupportedLang.ML -> if (navigating) "$query ലേക്കുള്ള നാവിഗേഷൻ തുറന്നു." else "Google Maps-ൽ $query തിരയുന്നു."
        SupportedLang.BN -> if (navigating) "$query এর নেভিগেশন খোলা হয়েছে।" else "Google Maps এ $query খুঁজছি।"
        SupportedLang.MR -> if (navigating) "$query साठी नेव्हिगेशन उघडले आहे." else "Google Maps वर $query शोधत आहे."
        SupportedLang.EN -> if (navigating) "Opening navigation to $query." else "Searching Google Maps for $query."
    }

    fun photoSaved(lang: SupportedLang): String = when (lang) {
        SupportedLang.TE -> "ఫోటో ఎడిట్ చేసి గ్యాలరీలో సేవ్ చేశాను. ఇంకేమైనా కావాలా?"
        SupportedLang.HI -> "फ़ोटो एडिट करके गैलरी में सेव कर दी है।"
        SupportedLang.TA -> "புகைப்படம் திருத்தி கேலரியில் சேமிக்கப்பட்டது."
        SupportedLang.KN -> "ಫೋಟೋ ಎಡಿಟ್ ಮಾಡಿ ಗ್ಯಾಲರಿಯಲ್ಲಿ ಉಳಿಸಲಾಗಿದೆ."
        SupportedLang.ML -> "ഫോട്ടോ എഡിറ്റ് ചെയ്ത് ഗാലറിയിൽ സേവ് ചെയ്തു."
        SupportedLang.BN -> "ছবি এডিট করে গ্যালারিতে সেভ করা হয়েছে।"
        SupportedLang.MR -> "फोटो एडिट करून गॅलरीत सेव्ह केला आहे."
        SupportedLang.EN -> "Photo edited and saved to Pictures. Anything else?"
    }

    fun videoSaved(lang: SupportedLang): String = when (lang) {
        SupportedLang.TE -> "వీడియో ఎడిట్ చేసి సేవ్ చేశాను. ఇంకేమైనా కావాలా?"
        SupportedLang.HI -> "वीडियो एडिट करके सेव कर दिया है।"
        SupportedLang.TA -> "வீடியோ திருத்தி சேமிக்கப்பட்டது."
        SupportedLang.KN -> "ವೀಡಿಯೋ ಎಡಿಟ್ ಮಾಡಿ ಉಳಿಸಲಾಗಿದೆ."
        SupportedLang.ML -> "വീഡിയോ എഡിറ്റ് ചെയ്ത് സേവ് ചെയ്തു."
        SupportedLang.BN -> "ভিডিও এডিট করে সেভ করা হয়েছে।"
        SupportedLang.MR -> "व्हिडिओ एडिट करून सेव्ह केला आहे."
        SupportedLang.EN -> "Video edited and saved to Movies. Anything else?"
    }

    fun pickMediaFirst(lang: SupportedLang, isVideo: Boolean): String = when (lang) {
        SupportedLang.TE -> if (isVideo) "దయచేసి ముందుగా గ్యాలరీ నుండి ఒక వీడియోను ఎంచుకోండి." else "దయచేసి ముందుగా గ్యాలరీ నుండి ఒక ఫోటోను ఎంచుకోండి."
        SupportedLang.HI -> if (isVideo) "कृपया पहले गैलरी से एक वीडियो चुनें।" else "कृपया पहले गैलरी से एक फ़ोटो चुनें।"
        SupportedLang.TA -> if (isVideo) "முதலில் கேலரியிலிருந்து ஒரு வீடியோவைத் தேர்ந்தெடுக்கவும்." else "முதலில் கேலரியிலிருந்து ஒரு புகைப்படத்தைத் தேர்ந்தெடுக்கவும்."
        SupportedLang.KN -> if (isVideo) "ದಯವಿಟ್ಟು ಮೊದಲು ಗ್ಯಾಲರಿಯಿಂದ ವೀಡಿಯೋ ಆಯ್ಕೆಮಾಡಿ." else "ದಯವಿಟ್ಟು ಮೊದಲು ಗ್ಯಾಲರಿಯಿಂದ ಫೋಟೋ ಆಯ್ಕೆಮಾಡಿ."
        SupportedLang.ML -> if (isVideo) "ദയവായി ആദ്യം ഗാലറിയിൽ നിന്ന് ഒരു വീഡിയോ തിരഞ്ഞെടുക്കുക." else "ദയവായി ആദ്യം ഗാലറിയിൽ നിന്ന് ഒരു ഫോട്ടോ തിരഞ്ഞെടുക്കുക."
        SupportedLang.BN -> if (isVideo) "অনুগ্রহ করে প্রথমে গ্যালারি থেকে একটি ভিডিও বেছে নিন।" else "অনুগ্রহ করে প্রথমে গ্যালারি থেকে একটি ছবি বেছে নিন।"
        SupportedLang.MR -> if (isVideo) "कृपया आधी गॅलरीतून एक व्हिडिओ निवडा." else "कृपया आधी गॅलरीतून एक फोटो निवडा."
        SupportedLang.EN -> if (isVideo) "Please pick a video from your gallery first." else "Please pick a photo from your gallery first."
    }

    fun stopped(lang: SupportedLang): String = when (lang) {
        SupportedLang.TE -> "నెక్స్‌పైలట్ ఆపుతున్నాను."
        SupportedLang.HI -> "नेक्सपायलट बंद कर रहा हूं।"
        SupportedLang.TA -> "நெக்ஸ்பைலட்டை நிறுத்துகிறேன்."
        SupportedLang.KN -> "ನೆಕ್ಸ್‌ಪೈಲಟ್ ನಿಲ್ಲಿಸುತ್ತಿದ್ದೇನೆ."
        SupportedLang.ML -> "നെക്സ്പൈലറ്റ് നിർത്തുന്നു."
        SupportedLang.BN -> "নেক্সপাইলট বন্ধ করছি।"
        SupportedLang.MR -> "नेक्सपायलट बंद करत आहे."
        SupportedLang.EN -> "Stopping NexPilot."
    }

    fun multipleContacts(lang: SupportedLang, names: List<String>): String {
        val list = names.take(3).joinToString(", ")
        return when (lang) {
            SupportedLang.TE -> "ఒకటి కంటే ఎక్కువ కాంటాక్ట్స్ దొరికాయి: $list. ఎవరికి చేయాలో చెప్పండి?"
            SupportedLang.HI -> "एक से ज़्यादा संपर्क मिले: $list। किसे चुनूं?"
            SupportedLang.TA -> "பல தொடர்புகள் உள்ளன: $list. யாரைத் தேர்ந்தெடுக்க?"
            SupportedLang.KN -> "ಹಲವು ಸಂಪರ್ಕಗಳು ಸಿಕ್ಕಿವೆ: $list. ಯಾರನ್ನು ಆಯ್ಕೆಮಾಡಲಿ?"
            SupportedLang.ML -> "ഒന്നിലധികം കോൺടാക്റ്റുകൾ കണ്ടെത്തി: $list. ആരെ തിരഞ്ഞെടുക്കണം?"
            SupportedLang.BN -> "একাধিক পরিচিতি পাওয়া গেছে: $list। কাকে নির্বাচন করব?"
            SupportedLang.MR -> "एकापेक्षा जास्त संपर्क आढळले: $list. कोणाला निवडू?"
            SupportedLang.EN -> "Found multiple contacts: $list. Which one should I use?"
        }
    }

    fun installPendingStore(lang: SupportedLang, appLabel: String): String = when (lang) {
        SupportedLang.TE -> "$appLabel కోసం Play Store ఓపెన్ చేశాను. ఇన్‌స్టాల్ పూర్తయిన వెంటనే ఓపెన్ చేస్తాను."
        SupportedLang.HI -> "$appLabel के लिए Play Store खोल दिया है। इंस्टॉल पूरा होते ही खोल दूँगा।"
        SupportedLang.BN -> "$appLabel এর জন্য Play Store খুলেছি। ইনস্টল শেষ হলেই খুলে দেব।"
        SupportedLang.MR -> "$appLabel साठी Play Store उघडले आहे. इन्स्टॉल पूर्ण होताच उघडतो."
        else -> "Opened Play Store for $appLabel. I'll launch it automatically once installation completes."
    }

    fun installVerifiedLaunched(lang: SupportedLang, appLabel: String): String = when (lang) {
        SupportedLang.TE -> "$appLabel ఇన్‌స్టాల్ పూర్తయింది. ఓపెన్ చేస్తున్నాను."
        SupportedLang.HI -> "$appLabel इंस्टॉल हो गया है। खोल रहा हूँ।"
        SupportedLang.BN -> "$appLabel ইনস্টল সম্পন্ন হয়েছে। খুলছি।"
        SupportedLang.MR -> "$appLabel इन्स्टॉल पूर्ण झाले आहे. उघडत आहे."
        else -> "$appLabel is installed. Launching now."
    }

    fun installNotCompleted(lang: SupportedLang, appLabel: String): String = when (lang) {
        SupportedLang.TE -> "$appLabel ఇన్‌స్టాల్ ఇంకా పూర్తి కాలేదు. Play Store లో Install నొక్కండి."
        SupportedLang.HI -> "$appLabel अभी इंस्टॉल नहीं हुआ है। कृपया Play Store में इंस्टॉल पूरा करें।"
        else -> "$appLabel installation hasn't finished yet. Please complete it in Play Store."
    }

    fun loginSecureHandoff(lang: SupportedLang, appLabel: String?): String {
        val target = appLabel?.takeIf { it.isNotBlank() } ?: "this app"
        return when (lang) {
            SupportedLang.TE -> "$target లాగిన్ స్క్రీన్ సిద్ధంగా ఉంది. భద్రత కోసం పాస్‌వర్డ్, OTP లేదా బయోమెట్రిక్‌ను మీరే పూర్తి చేయండి."
            SupportedLang.HI -> "$target की लॉगिन स्क्रीन तैयार है। सुरक्षा के लिए पासवर्ड, OTP या बायोमेट्रिक खुद पूरा करें।"
            SupportedLang.BN -> "$target লগইন স্ক্রিন প্রস্তুত। নিরাপত্তার জন্য পাসওয়ার্ড বা OTP নিজে দিন।"
            SupportedLang.MR -> "$target लॉगिन स्क्रीन तयार आहे. सुरक्षेसाठी पासवर्ड किंवा OTP स्वतः पूर्ण करा."
            else -> "Login screen detected for $target. For security, please use Autofill, biometrics, or enter your password/OTP directly."
        }
    }

    fun loginAlreadySignedIn(lang: SupportedLang, appLabel: String?): String {
        val target = appLabel?.takeIf { it.isNotBlank() } ?: "this app"
        return when (lang) {
            SupportedLang.TE -> "$target లో ఇప్పటికే లాగిన్ అయి ఉన్నట్లు కనిపిస్తోంది."
            SupportedLang.HI -> "$target में आप पहले से लॉग इन दिख रहे हैं।"
            else -> "You appear to already be signed into $target."
        }
    }

    fun vnPlanReady(lang: SupportedLang, styleLabel: String, openedVn: Boolean): String = when (lang) {
        SupportedLang.TE -> if (openedVn) {
            "$styleLabel ఎడిట్ ప్లాన్ సిద్ధమైంది. VN లో మీడియా ఇంపోర్ట్ చేసి ప్రివ్యూ చేయండి."
        } else {
            "$styleLabel ఎడిట్ ప్లాన్ సిద్ధమైంది. ముందుగా VN ఇన్‌స్టాల్ లేదా మీడియా ఎంచుకోండి."
        }
        SupportedLang.HI -> if (openedVn) {
            "$styleLabel एडिट प्लान तैयार है। VN में मीडिया इंपोर्ट कर रहा हूँ।"
        } else {
            "$styleLabel एडिट प्लान तैयार है। पहले VN इंस्टॉल करें या मीडिया चुनें।"
        }
        else -> if (openedVn) {
            "$styleLabel edit plan is ready. Opening VN with your selected media."
        } else {
            "$styleLabel edit plan is ready. Please install VN or select media first."
        }
    }

    fun appInstalledCannotLaunch(lang: SupportedLang, appLabel: String): String = when (lang) {
        SupportedLang.TE -> "$appLabel ఇప్పటికే ఇన్‌స్టాల్ అయి ఉంది, కానీ ఇప్పుడు ఓపెన్ చేయలేకపోయాను."
        SupportedLang.HI -> "$appLabel पहले से इंस्टॉल है, लेकिन अभी इसे खोला नहीं जा सका।"
        SupportedLang.BN -> "$appLabel ইতিমধ্যেই ইনস্টল করা আছে, তবে এখন খোলা যায়নি।"
        SupportedLang.MR -> "$appLabel आधीपासून इन्स्टॉल आहे, पण सध्या उघडता आले नाही."
        else -> "$appLabel is installed, but I couldn't launch it right now."
    }

    fun appStatusUnknown(lang: SupportedLang, appLabel: String): String = when (lang) {
        SupportedLang.TE -> "$appLabel ఇన్‌స్టాల్ అయి ఉందో లేదో ఇప్పుడు ధృవీకరించలేకపోయాను. Play Store ఓపెన్ చేయడం లేదు."
        SupportedLang.HI -> "अभी यह जांच नहीं सका कि $appLabel इंस्टॉल है या नहीं। Play Store नहीं खोल रहा हूँ।"
        SupportedLang.BN -> "$appLabel ইনস্টল আছে কিনা এখন যাচাই করা যায়নি। Play Store খুলছি না।"
        SupportedLang.MR -> "$appLabel इन्स्टॉल आहे की नाही हे सध्या तपासता आले नाही. Play Store उघडत नाही."
        else -> "I couldn't verify whether $appLabel is installed right now, so I won't open Play Store."
    }

    fun creatingNewTab(lang: SupportedLang): String = when (lang) {
        SupportedLang.TE -> "కొత్త ట్యాబ్ ఓపెన్ చేస్తున్నాను."
        SupportedLang.HI -> "नया टैब खोल रहा हूँ।"
        SupportedLang.BN -> "নতুন ট্যাব খুলছি।"
        SupportedLang.MR -> "नवीन टॅब उघडत आहे."
        else -> "Creating a new tab."
    }

    fun newTabCreated(lang: SupportedLang): String = when (lang) {
        SupportedLang.TE -> "కొత్త ట్యాబ్ క్రియేట్ చేశాను. ఇంకేమైనా కావాలా?"
        SupportedLang.HI -> "नया टैब खुल गया है। और कुछ?"
        SupportedLang.BN -> "নতুন ট্যাব খোলা হয়েছে। আর কিছু?"
        SupportedLang.MR -> "नवीन टॅब उघडला आहे. आणखी काही?"
        else -> "Created a new tab. Anything else?"
    }

    fun newTabNotVerified(lang: SupportedLang): String = when (lang) {
        SupportedLang.TE -> "కొత్త ట్యాబ్ ఓపెన్ అయిందో ధృవీకరించలేకపోయాను. డూప్లికేట్ ట్యాబ్ క్రియేట్ చేయకుండా ఆపుతున్నాను."
        SupportedLang.HI -> "नया टैब खुला या नहीं, यह पुष्टि नहीं हो सकी। दोबारा प्रयास नहीं कर रहा हूँ।"
        else -> "I couldn't verify whether the new tab opened, so I won't tap again."
    }

    fun scrollNoChange(lang: SupportedLang, down: Boolean): String = when (lang) {
        SupportedLang.TE -> if (down) "ఈ స్క్రీన్‌లో ఇంకా కిందకి స్క్రోల్ కాలేదు." else "ఈ స్క్రీన్‌లో ఇంకా పైకి స్క్రోల్ కాలేదు."
        SupportedLang.HI -> if (down) "इस स्क्रीन पर और नीचे स्क्रॉल नहीं हुआ।" else "इस स्क्रीन पर और ऊपर स्क्रॉल नहीं हुआ।"
        SupportedLang.BN -> if (down) "এই স্ক্রিনে আর নিচে স্ক্রল করা যায়নি।" else "এই স্ক্রিনে আর উপরে স্ক্রল করা যায়নি।"
        SupportedLang.MR -> if (down) "या स्क्रीनवर आणखी खाली स्क्रोल झाले नाही." else "या स्क्रीनवर आणखी वर स्क्रोल झाले नाही."
        else -> if (down) "The screen didn't scroll further down." else "The screen didn't scroll further up."
    }

    fun youtubeResultsUnreadable(lang: SupportedLang): String = when (lang) {
        SupportedLang.TE -> "YouTube స్క్రీన్‌లో పాటల రిజల్ట్స్ స్పష్టంగా కనిపించలేదు. తప్పుగా క్లిక్ చేయకుండా ఆపుతున్నాను."
        SupportedLang.HI -> "YouTube स्क्रीन पर गाने के परिणाम साफ़ नहीं मिले। गलत क्लिक से बचने के लिए रुक रहा हूँ।"
        SupportedLang.BN -> "YouTube স্ক্রিনে গানের ফলাফল স্পষ্টভাবে পড়া যায়নি। ভুল ক্লিক এড়াতে থামছি।"
        SupportedLang.MR -> "YouTube स्क्रीनवर गाण्याचे निकाल स्पष्टपणे मिळाले नाहीत. चुकीचा क्लिक टाळण्यासाठी थांबत आहे."
        else -> "YouTube didn't expose a reliable song result on screen, so I stopped instead of guessing."
    }

    fun backendUnavailable(lang: SupportedLang): String = when (lang) {
        SupportedLang.TE -> "ప్రస్తుతం AI సర్వర్‌ను కనెక్ట్ చేయలేకపోతున్నాను. మీ ఇంటర్నెట్ కనెక్షన్‌ను తనిఖీ చేయండి."
        SupportedLang.HI -> "अभी AI सर्वर से कनेक्ट नहीं हो पा रहा है। कृपया अपना इंटरनेट जांचें।"
        SupportedLang.TA -> "தற்போது AI சேவையகத்தை இணைக்க முடியவில்லை. இணைய இணைப்பைச் சரிபார்க்கவும்."
        SupportedLang.KN -> "ಪ್ರಸ್ತುತ AI ಸರ್ವರ್‌ಗೆ ಸಂಪರ್ಕಿಸಲಾಗುತ್ತಿಲ್ಲ. ನಿಮ್ಮ ಇಂಟರ್ನೆಟ್ ಪರಿಶೀಲಿಸಿ."
        SupportedLang.ML -> "ഇപ്പോൾ AI സെർവറുമായി ബന്ധപ്പെടാൻ കഴിയുന്നില്ല. ഇന്റർനെറ്റ് പരിശോധിക്കുക."
        SupportedLang.BN -> "এই মুহূর্তে AI সার্ভারে সংযোগ করা যাচ্ছে না। অনুগ্রহ করে ইন্টারনেট পরীক্ষা করুন।"
        SupportedLang.MR -> "सध्या AI सर्व्हरशी कनेक्ट करता येत नाही. कृपया तुमचे इंटरनेट तपासा."
        SupportedLang.EN -> "I cannot reach the AI server right now. Please check your internet connection."
    }

    fun providerUnavailable(lang: SupportedLang): String = when (lang) {
        SupportedLang.TE -> "AI సేవ ప్రస్తుతం అందుబాటులో లేదు. కాసేపట్లో మళ్లీ ప్రయత్నించండి."
        SupportedLang.HI -> "AI सेवा अभी अस्थायी रूप से उपलब्ध नहीं है। कृपया थोड़ी देर बाद प्रयास करें।"
        SupportedLang.EN -> "The AI service is temporarily unavailable. Please try again in a moment."
        else -> "The AI service is temporarily unavailable. Please try again in a moment."
    }

    fun accessDenied(lang: SupportedLang): String = when (lang) {
        SupportedLang.TE -> "ఈ AI అభ్యర్థనకు అనుమతి లేదు. దయచేసి మళ్లీ Sign In చేయండి."
        SupportedLang.HI -> "इस AI अनुरोध की अनुमति नहीं है। कृपया फिर से साइन इन करें।"
        SupportedLang.EN -> "Access to the AI service was denied. Please check your account settings."
        else -> "Access to the AI service was denied. Please check your account settings."
    }

    fun serverError(lang: SupportedLang, statusCode: Int?): String {
        val codeSuffix = statusCode?.let { " (HTTP $it)" }.orEmpty()
        return when (lang) {
            SupportedLang.TE -> "AI సర్వర్ లోపం జరిగింది$codeSuffix. దయచేసి మళ్లీ ప్రయత్నించండి."
            SupportedLang.HI -> "AI सर्वर में त्रुटि आई है$codeSuffix। कृपया फिर से प्रयास करें।"
            SupportedLang.EN -> "The AI server returned an error$codeSuffix. Please try again."
            else -> "The AI server returned an error$codeSuffix. Please try again."
        }
    }

    fun functionNotDeployed(lang: SupportedLang): String = when (lang) {
        SupportedLang.TE -> "AI బ్యాకెండ్ ఫంక్షన్ ఇంకా Supabaseలో deploy కాలేదు."
        SupportedLang.HI -> "AI बैकएंड फ़ंक्शन अभी Supabase पर deploy नहीं हुआ है।"
        SupportedLang.TA -> "AI பின்தள செயல்பாடு இன்னும் Supabase-இல் deploy செய்யப்படவில்லை."
        SupportedLang.KN -> "AI ಬ್ಯಾಕೆಂಡ್ ಫಂಕ್ಷನ್ ಇನ್ನೂ Supabase ನಲ್ಲಿ deploy ಆಗಿಲ್ಲ."
        SupportedLang.ML -> "AI ബാക്ക്‌എൻഡ് ഫംഗ്ഷൻ ഇതുവരെ Supabase-ൽ deploy ചെയ്തിട്ടില്ല."
        SupportedLang.BN -> "অ্যাসিস্ট্যান্ট ব্যাকএন্ড ফাংশনটি এখনও Supabase-এ deploy করা হয়নি।"
        SupportedLang.MR -> "असिस्टंट बॅकएंड फंक्शन अद्याप Supabase वर deploy केलेले नाही."
        SupportedLang.EN -> "The assistant backend function is not deployed on Supabase yet."
    }

    fun sessionExpired(lang: SupportedLang): String = when (lang) {
        SupportedLang.TE -> "మీ లాగిన్ సెషన్ ముగిసింది. దయచేసి మళ్లీ Sign In చేయండి."
        SupportedLang.HI -> "आपका लॉगिन सत्र समाप्त हो गया है। कृपया फिर से साइन इन करें।"
        SupportedLang.TA -> "உங்கள் உள்நுழைவு அமர்வு முடிந்தது. மீண்டும் உள்நுழையவும்."
        SupportedLang.KN -> "ನಿಮ್ಮ ಲಾಗಿನ್ ಅವಧಿ ಮುಗಿದಿದೆ. ದಯವಿಟ್ಟು ಮತ್ತೆ ಸೈನ್ ಇನ್ ಮಾಡಿ."
        SupportedLang.ML -> "നിങ്ങളുടെ ലോഗിൻ സെഷൻ അവസാനിച്ചു. ദയവായി വീണ്ടും സൈൻ ഇൻ ചെയ്യുക."
        SupportedLang.BN -> "আপনার সাইন-ইন সেশন শেষ হয়ে গেছে। অনুগ্রহ করে আবার সাইন ইন করুন।"
        SupportedLang.MR -> "तुमचे साइन-इन सत्र संपले आहे. कृपया पुन्हा साइन इन करा."
        SupportedLang.EN -> "Your sign-in session expired. Please sign in again."
    }

    fun quotaExceeded(lang: SupportedLang): String = when (lang) {
        SupportedLang.TE -> "ప్రస్తుతం AI వినియోగ పరిమితి పూర్తయింది. దయచేసి కాసేపు ఆగి ప్రయత్నించండి."
        SupportedLang.HI -> "AI उपयोग सीमा पूरी हो गई है। कृपया थोड़ी देर बाद प्रयास करें।"
        SupportedLang.TA -> "AI பயன்பாட்டு வரம்பு முடிந்தது. சிறிது நேரம் கழித்து முயற்சிக்கவும்."
        SupportedLang.KN -> "AI ಬಳಕೆಯ ಮಿತಿ ಮುಗಿದಿದೆ. ದಯವಿಟ್ಟು ಸ್ವಲ್ಪ ಸಮಯದ ನಂತರ ಪ್ರಯತ್ನಿಸಿ."
        SupportedLang.ML -> "AI ഉപയോഗ പരിധി എത്തിയിരിക്കുന്നു. അൽപ്പം കഴിഞ്ഞ് ശ്രമിക്കുക."
        SupportedLang.BN -> "AI ব্যবহারের সীমা শেষ হয়ে গেছে। অনুগ্রহ করে পরে আবার চেষ্টা করুন।"
        SupportedLang.MR -> "AI वापर मर्यादा संपली आहे. कृपया थोड्या वेळाने पुन्हा प्रयत्न करा."
        SupportedLang.EN -> "AI usage quota is exhausted right now. Please try again later."
    }

    fun rateLimited(lang: SupportedLang): String = when (lang) {
        SupportedLang.TE -> "చాలా త్వరగా అభ్యర్థనలు వచ్చాయి. ఒక్క క్షణం ఆగి మళ్లీ చెప్పండి."
        SupportedLang.HI -> "बहुत तेज़ अनुरोध आए हैं। कृपया एक पल रुककर प्रयास करें।"
        SupportedLang.TA -> "அதிக கோரிக்கைகள் வந்துள்ளன. சிறிது நேரம் கழித்து முயற்சிக்கவும்."
        SupportedLang.KN -> "ಹೆಚ್ಚು ವಿನಂತಿಗಳು ಬಂದಿವೆ. ದಯವಿಟ್ಟು ಕ್ಷಣಕಾಲ ನಿರೀಕ್ಷಿಸಿ."
        SupportedLang.ML -> "കൂടുതൽ അഭ്യർത്ഥനകൾ വന്നു. ദയവായി അൽപ്പം കാത്തിരിക്കുക."
        SupportedLang.BN -> "এই মুহূর্তে অনেক বেশি অনুরোধ এসেছে। একটু অপেক্ষা করে আবার চেষ্টা করুন।"
        SupportedLang.MR -> "सध्या खूप विनंत्या आल्या आहेत. कृपया थोडे थांबून पुन्हा प्रयत्न करा."
        SupportedLang.EN -> "Too many requests right now. Please wait a moment and try again."
    }

    fun serverTimeout(lang: SupportedLang): String = when (lang) {
        SupportedLang.TE -> "AI సర్వర్ నుండి సమాధానం ఆలస్యమవుతోంది. దయచేసి మళ్లీ ప్రయత్నించండి."
        SupportedLang.HI -> "AI सर्वर से जवाब मिलने में समय लग रहा है। कृपया फिर से प्रयास करें।"
        SupportedLang.TA -> "AI சேவையகப் பதில் தாமதமாகிறது. மீண்டும் முயற்சிக்கவும்."
        SupportedLang.KN -> "AI ಸರ್ವರ್ ಪ್ರತಿಕ್ರಿಯೆ ತಡವಾಗುತ್ತಿದೆ. ದಯವಿಟ್ಟು ಮತ್ತೆ ಪ್ರಯತ್ನಿಸಿ."
        SupportedLang.ML -> "AI സെർവർ മറുപടി വൈകുന്നു. വീണ്ടും ശ്രമിക്കുക."
        SupportedLang.BN -> "AI সার্ভারের উত্তর পেতে দেরি হচ্ছে। অনুগ্রহ করে আবার চেষ্টা করুন।"
        SupportedLang.MR -> "AI सर्व्हरकडून प्रतिसाद मिळायला वेळ लागत आहे. कृपया पुन्हा प्रयत्न करा."
        SupportedLang.EN -> "The AI server timed out. Please try again."
    }

    fun invalidResponse(lang: SupportedLang): String = when (lang) {
        SupportedLang.TE -> "AI సర్వర్ నుండి సరైన సమాధానం రాలేదు. దయచేసి మళ్లీ ప్రయత్నించండి."
        SupportedLang.HI -> "AI सर्वर से सही जवाब नहीं मिला। कृपया फिर से प्रयास करें।"
        SupportedLang.TA -> "AI சேவையகத்திலிருந்து சரியான பதில் வரவில்லை. மீண்டும் முயற்சிக்கவும்."
        SupportedLang.KN -> "AI ಸರ್ವರ್‌ನಿಂದ ಸರಿಯಾದ ಪ್ರತಿಕ್ರಿಯೆ ಬರಲಿಲ್ಲ. ಮತ್ತೆ ಪ್ರಯತ್ನಿಸಿ."
        SupportedLang.ML -> "AI സെർവറിൽ നിന്ന് ശരിയായ മറുപടി ലഭിച്ചില്ല. വീണ്ടും ശ്രമിക്കുക."
        SupportedLang.BN -> "AI সার্ভার থেকে সঠিক উত্তর পাওয়া যায়নি। অনুগ্রহ করে আবার চেষ্টা করুন।"
        SupportedLang.MR -> "AI सर्व्हरकडून योग्य प्रतिसाद मिळाला नाही. कृपया पुन्हा प्रयत्न करा."
        SupportedLang.EN -> "Received an invalid response from the AI server. Please try again."
    }

    fun configMissing(lang: SupportedLang, keyName: String?): String {
        val label = keyName?.takeIf { it.isNotBlank() } ?: "SUPABASE_URL, SUPABASE_ANON_KEY"
        return when (lang) {
            SupportedLang.TE -> "బ్యాకెండ్ సెట్టింగ్ మిస్ అయింది: $label."
            SupportedLang.HI -> "बैकएंड कॉन्फ़िगरेशन गायब है: $label."
            SupportedLang.EN -> "Backend configuration is missing: $label."
            else -> "Backend configuration is missing: $label."
        }
    }

    fun navHome(lang: SupportedLang): String = when (lang) {
        SupportedLang.TE -> "హోమ్ స్క్రీన్ ఓపెన్ చేశాను. ఇంకేమైనా కావాలా?"
        SupportedLang.HI -> "होम स्क्रीन खोल दी है। और कुछ?"
        SupportedLang.EN -> "Home. Anything else?"
        else -> "Home. Anything else?"
    }

    fun navBack(lang: SupportedLang): String = when (lang) {
        SupportedLang.TE -> "వెనక్కి వెళ్ళాను. ఇంకేమైనా కావాలా?"
        SupportedLang.HI -> "पीछे आ गया हूँ। और कुछ?"
        SupportedLang.EN -> "Back. Anything else?"
        else -> "Back. Anything else?"
    }

    fun navRecents(lang: SupportedLang): String = when (lang) {
        SupportedLang.TE -> "రీసెంట్ యాప్స్ ఓపెన్ చేశాను."
        SupportedLang.HI -> "रीसेंट ऐप्स खोल दिए हैं।"
        SupportedLang.EN -> "Recent apps."
        else -> "Recent apps."
    }

    fun scrolled(lang: SupportedLang, down: Boolean): String = when (lang) {
        SupportedLang.TE -> if (down) "కిందకి స్క్రోల్ చేశాను." else "పైకి స్క్రోల్ చేశాను."
        SupportedLang.HI -> if (down) "नीचे स्क्रॉल कर दिया है।" else "ऊपर स्क्रॉल कर दिया है।"
        SupportedLang.EN -> if (down) "Scrolled down." else "Scrolled up."
        else -> if (down) "Scrolled down." else "Scrolled up."
    }

    fun swiped(lang: SupportedLang, left: Boolean): String = when (lang) {
        SupportedLang.TE -> if (left) "ఎడమవైపు స్వైప్ చేశాను." else "కుడివైపు స్వైప్ చేశాను."
        SupportedLang.HI -> if (left) "बाईं ओर स्वाइप कर दिया है।" else "दाईं ओर स्वाइप कर दिया है।"
        SupportedLang.EN -> if (left) "Swiped left." else "Swiped right."
        else -> if (left) "Swiped left." else "Swiped right."
    }

    fun accessibilityRequired(lang: SupportedLang): String = when (lang) {
        SupportedLang.TE -> "ఈ యాక్షన్ చేయడానికి దయచేసి Accessibility Serviceను ఆన్ చేయండి."
        SupportedLang.HI -> "इस काम के लिए कृपया Accessibility Service चालू करें।"
        SupportedLang.EN -> "Please enable Accessibility Service first."
        else -> "Please enable Accessibility Service first."
    }

    fun searchingFor(lang: SupportedLang, query: String): String = when (lang) {
        SupportedLang.TE -> "$query కోసం సెర్చ్ చేస్తున్నాను."
        SupportedLang.HI -> "$query के लिए सर्च कर रहा हूँ।"
        else -> "Searching for $query."
    }

    fun searchResultsReady(lang: SupportedLang, query: String): String = when (lang) {
        SupportedLang.TE -> "$query రిజల్ట్స్ వచ్చాయి."
        SupportedLang.HI -> "$query के परिणाम आ गए हैं।"
        else -> "Showing results for $query."
    }

    fun searchInputNotFound(lang: SupportedLang): String = when (lang) {
        SupportedLang.TE -> "సెర్చ్ బాక్స్ కనిపించలేదు. దయచేసి యాప్ లోపల నుండి మళ్లీ చెప్పండి."
        SupportedLang.HI -> "सर्च बॉक्स नहीं मिला। कृपया दोबारा कोशिश करें।"
        else -> "Could not find the search box. Please try again."
    }

    fun searchFailed(lang: SupportedLang, query: String): String = when (lang) {
        SupportedLang.TE -> "$query సెర్చ్ చేయలేకపోయాను. దయచేసి మళ్లీ ప్రయత్నించండి."
        SupportedLang.HI -> "$query सर्च नहीं हो सका। कृपया फिर से प्रयास करें।"
        else -> "Could not complete the search for $query."
    }

    fun openingResult(lang: SupportedLang, position: Int?, isLast: Boolean, title: String? = null): String {
        val label = when {
            isLast -> when (lang) {
                SupportedLang.TE -> "చివరి రిజల్ట్"
                SupportedLang.HI -> "आखिरी परिणाम"
                else -> "the last result"
            }
            position != null -> when (lang) {
                SupportedLang.TE -> "$position నంబర్ రిజల్ట్"
                SupportedLang.HI -> "परिणाम $position"
                else -> "result number $position"
            }
            else -> when (lang) {
                SupportedLang.TE -> "రిజల్ట్"
                SupportedLang.HI -> "परिणाम"
                else -> "the result"
            }
        }
        val cleanTitle = title?.trim()?.take(48).orEmpty()
        return when (lang) {
            SupportedLang.TE -> if (cleanTitle.isNotEmpty()) "$cleanTitle ఓపెన్ చేశాను." else "$label ఓపెన్ చేశాను."
            SupportedLang.HI -> if (cleanTitle.isNotEmpty()) "$cleanTitle खोल दिया है।" else "$label खोल दिया है।"
            else -> if (cleanTitle.isNotEmpty()) "Opened $cleanTitle." else "Opened $label."
        }
    }

    fun resultNotFound(lang: SupportedLang, position: Int?, isLast: Boolean): String = when {
        isLast -> when (lang) {
            SupportedLang.TE -> "స్క్రీన్‌లో చివరి రిజల్ట్ కనిపించలేదు."
            SupportedLang.HI -> "स्क्रीन पर कोई परिणाम नहीं मिला।"
            else -> "No matching results are visible on screen."
        }
        position != null -> when (lang) {
            SupportedLang.TE -> "స్క్రీన్‌లో $position నంబర్ రిజల్ట్ కనిపించలేదు."
            SupportedLang.HI -> "स्क्रीन पर परिणाम $position नहीं मिला।"
            else -> "Could not find result number $position on screen."
        }
        else -> when (lang) {
            SupportedLang.TE -> "ఆ రిజల్ట్ స్క్రీన్‌లో కనిపించలేదు."
            SupportedLang.HI -> "वह परिणाम स्क्रीन पर नहीं मिला।"
            else -> "Could not find that item on screen."
        }
    }

    fun playingSong(lang: SupportedLang, title: String): String {
        val clean = title.trim().take(52)
        return when (lang) {
            SupportedLang.TE -> "$clean ప్లే అవుతోంది."
            SupportedLang.HI -> "$clean चल रहा है।"
            else -> "Playing $clean."
        }
    }

    fun alreadyPlaying(lang: SupportedLang, title: String? = null): String {
        val clean = title?.trim()?.take(48).orEmpty()
        return when (lang) {
            SupportedLang.TE -> if (clean.isNotEmpty()) "$clean ఇప్పటికే ప్లే అవుతోంది." else "పాట ఇప్పటికే ప్లే అవుతోంది."
            SupportedLang.HI -> if (clean.isNotEmpty()) "$clean पहले से चल रहा है।" else "गाना पहले से चल रहा है।"
            else -> if (clean.isNotEmpty()) "$clean is already playing." else "Playback is already active."
        }
    }

    fun playbackNotVerified(lang: SupportedLang, title: String? = null): String {
        val clean = title?.trim()?.take(48).orEmpty()
        return when (lang) {
            SupportedLang.TE -> if (clean.isNotEmpty()) "$clean ఓపెన్ చేశాను, కానీ ప్లేబ్యాక్ ఇంకా స్టార్ట్ కాలేదు." else "ప్లేబ్యాక్ స్టార్ట్ కాలేదు. దయచేసి ప్లే బటన్ నొక్కండి."
            SupportedLang.HI -> if (clean.isNotEmpty()) "$clean खोल दिया, लेकिन प्लेबैक अभी शुरू नहीं हुआ।" else "प्लेबैक शुरू नहीं हुआ।"
            else -> if (clean.isNotEmpty()) "Opened $clean, but playback has not started yet." else "Playback has not started yet."
        }
    }

    fun noPlayControlFound(lang: SupportedLang): String = when (lang) {
        SupportedLang.TE -> "ఈ స్క్రీన్‌లో ప్లే బటన్ కనిపించలేదు."
        SupportedLang.HI -> "इस स्क्रीन पर प्ले बटन नहीं मिला।"
        else -> "No play button found on the current screen."
    }

    fun multipleSongsFound(lang: SupportedLang, titles: List<String>): String {
        val joined = titles.take(2).joinToString(" లేదా ") { it.take(36) }
        val joinedEn = titles.take(2).joinToString(" or ") { it.take(36) }
        val joinedHi = titles.take(2).joinToString(" या ") { it.take(36) }
        return when (lang) {
            SupportedLang.TE -> "ఒకటి కంటే ఎక్కువ పాటలు దొరికాయి: $joined. ఏది ప్లే చేయాలో చెప్పండి?"
            SupportedLang.HI -> "एक से ज़्यादा गाने मिले: $joinedHi। कौन सा चलाऊँ?"
            else -> "Found similar matches: $joinedEn. Which one should I play?"
        }
    }

    fun repeatCommand(lang: SupportedLang): String = when (lang) {
        SupportedLang.TE -> "సరిగ్గా వినిపించలేదు. దయచేసి మళ్లీ చెప్పండి."
        SupportedLang.HI -> "ठीक से समझ नहीं आया। कृपया दोबारा कहें।"
        else -> "I didn't catch that clearly. Please repeat."
    }

    fun localeSwitched(lang: SupportedLang, label: String): String = when (lang) {
        SupportedLang.TE -> "$label ఆన్ చేశాను."
        SupportedLang.HI -> "$label चालू कर दिया है।"
        else -> "$label enabled."
    }

    fun isAffirmative(spoken: String): Boolean {
        val lower = spoken.lowercase(Locale.ROOT).trim().replace(Regex("[.,!?।]+$"), "")
        return lower in setOf(
            "yes", "yeah", "yup", "approve", "confirm", "ok", "okay", "proceed", "go ahead", "send it", "do it",
            "అవును", "సరే", "పంపించు", "ఓకే", "cheyi", "avunu", "sare",
            "हाँ", "हां", "ठीक है", "भेज दो", "ओके",
            "ஆம்", "சரி", "அனுப்பு",
            "ಹೌದು", "ಸರಿ", "ಕಳುಹಿಸಿ",
            "അതെ", "ശരി", "അയയ്ക്കൂ",
        )
    }

    fun isNegative(spoken: String): Boolean {
        val lower = spoken.lowercase(Locale.ROOT).trim().replace(Regex("[.,!?।]+$"), "")
        return lower in setOf(
            "no", "nope", "cancel", "stop", "abort", "don't", "do not", "never mind",
            "వద్దు", "క్యాన్సిల్", "ఆపు", "vaddu", "cancel cheyi",
            "नहीं", "रद्द करें", "मत भेजो", "रुको",
            "இல்லை", "வேண்டாம்", "ரத்து",
            "ಬೇಡ", "ಇಲ್ಲ", "ರದ್ದು",
            "വേണ്ട", "ഇല്ല", "റദ്ദാക്കുക",
        )
    }
}
