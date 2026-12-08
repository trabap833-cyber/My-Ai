package com.example.data

import java.util.Locale

data class DetectedLanguage(
    val code: String,
    val displayName: String,
    val bcp47Tag: String,
    val speechRecognitionTag: String,
    val ttsFallbackTags: List<String>,
    val isRtl: Boolean,
    val isRomanScript: Boolean = false
)

object LanguageDetector {

    private val URDU_SPECIFIC_CHARS = setOf(
        'پ', 'چ', 'ژ', 'گ', 'ٹ', 'ڈ', 'ڑ', 'ں', 'ے', 'ہ', 'ھ', 'ۂ', 'ۓ', 'ؤ'
    )

    private val URDU_ARABIC_WORDS = setOf(
        "ہے", "ہیں", "تھا", "تھی", "تھے", "اور", "مجھے", "آپ", "کیسے", "میں",
        "کا", "کی", "کے", "نہیں", "ہوں", "کیا", "یہ", "وہ", "کو", "سے", "پر",
        "شکریہ", "السلام", "علیکم", "مدد", "بتائیں", "سمجھائیں", "میرا", "میری",
        "کھولو", "کھولیں", "چلاؤ", "چلائیں", "سکرول", "بند", "پڑھو", "منٹ",
        "بعد", "روزانہ", "کل", "آج", "بجے", "یاد", "دلاؤ", "دلائیں", "دلانا",
        "جی", "ہاں", "صبح", "شام", "رات", "ہر", "سیکنڈ", "گھنٹے", "ایپ"
    )

    private val PUNJABI_SHAHMUKHI_WORDS = setOf(
        "تسی", "تسیں", "کیہ", "ساڈا", "ساڈی", "تواڈا", "تہاڈا", "اوہدا", "ایہہ",
        "وچ", "نال", "پنجاب", "پنجابی", "مینوں", "تینوں", "ہوندے", "کردے", "کیتا",
        "آیا", "گیا", "ہن", "کدوں", "کتھے", "کیویں", "چنگا", "ودھیا", "پاء", "بھرا"
    )

    private val ARABIC_SPECIFIC_WORDS = setOf(
        "كيف", "ماذا", "لماذا", "أين", "متى", "مرحبا", "أهلا", "شكرا", "من", "في",
        "على", "إلى", "عن", "هذا", "هذه", "الذي", "التي", "هل", "نعم", "لا", "أريد"
    )

    private val ROMAN_URDU_WORDS = setOf(
        "assalam", "salam", "alaikum", "kya", "kaise", "kaisa", "kaisi", "hain", "hai",
        "hoon", "hun", "mujhe", "mujhko", "aap", "tum", "mera", "meri", "mere", "tera",
        "teri", "karo", "karna", "kardo", "karain", "karein", "nahi", "nahin", "haan",
        "han", "shukriya", "meherbani", "mein", "main", "aur", "batao", "batain", "batayein",
        "samjhao", "samjhayein", "theek", "acha", "achha", "bohot", "bahut", "yaar", "bhai",
        "madad", "zaroorat", "waqt", "khuda", "allah", "hafiz", "subah", "shaam", "likho",
        "parho", "sunao", "chahiye", "chahta", "chahti", "kyun", "kahan", "kab", "kaun",
        "kholo", "kholna", "baad", "rozana", "baje", "yaad", "dilana", "dila", "kal",
        "aaj", "raat", "chalao", "band"
    )

    private val ROMAN_PUNJABI_WORDS = setOf(
        "tussi", "tusi", "kiddan", "kiven", "kiwen", "saada", "sada", "saadi", "tuhada",
        "twaada", "paaji", "paji", "veer", "veere", "changa", "vadiya", "wadhiya", "mainu",
        "tenu", "vich", "naal", "punjab", "punjabi", "haal", "sat", "sri", "akal", "kithay",
        "kitthe", "kadon", "aaho", "nai", "kardi", "karda", "hogya"
    )

    private val SPANISH_WORDS = setOf(
        "hola", "gracias", "como", "cómo", "estas", "estás", "que", "qué", "por", "para",
        "buenos", "días", "dias", "buenas", "noches", "quiero", "puedes", "ayuda", "donde"
    )

    private val FRENCH_WORDS = setOf(
        "bonjour", "merci", "comment", "vous", "allez", "salut", "pourquoi", "avec", "dans",
        "pour", "c'est", "est-ce", "pouvez", "aider", "français", "francais", "oui", "non"
    )

    private val GERMAN_WORDS = setOf(
        "hallo", "danke", "wie", "geht", "guten", "morgen", "abend", "ich", "nicht",
        "und", "oder", "warum", "können", "kannst", "hilfe", "bitte", "deutsch"
    )

    private val TURKISH_WORDS = setOf(
        "merhaba", "teşekkür", "tesekkur", "nasılsın", "nasilsin", "selam", "evet",
        "hayır", "hayir", "lütfen", "lutfen", "yardım", "yardim", "neden", "nedir"
    )

    fun detectLanguage(text: String, fallbackLanguageCode: String = "en"): DetectedLanguage {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) {
            return fromCodeOrDefault(fallbackLanguageCode)
        }

        var gurmukhiCount = 0
        var devanagariCount = 0
        var arabicScriptCount = 0
        var urduSpecificCharCount = 0
        var cjkCount = 0
        var japaneseKanaCount = 0
        var latinCount = 0
        var turkishCharCount = 0
        var spanishAccentCount = 0
        var frenchAccentCount = 0
        var germanCharCount = 0

        for (ch in trimmed) {
            when {
                ch in '\u0A00'..'\u0A7F' -> gurmukhiCount++
                ch in '\u0900'..'\u097F' -> devanagariCount++
                ch in '\u0600'..'\u06FF' || ch in '\u0750'..'\u077F' ||
                    ch in '\uFB50'..'\uFDFF' || ch in '\uFE70'..'\uFEFF' -> {
                    arabicScriptCount++
                    if (ch in URDU_SPECIFIC_CHARS) urduSpecificCharCount++
                }
                ch in '\u3040'..'\u30FF' -> japaneseKanaCount++
                ch in '\u4E00'..'\u9FFF' -> cjkCount++
                ch in setOf('ğ', 'Ğ', 'ş', 'Ş', 'ı', 'İ') -> {
                    turkishCharCount++
                    latinCount++
                }
                ch in setOf('ñ', 'Ñ', '¿', '¡') -> {
                    spanishAccentCount++
                    latinCount++
                }
                ch in setOf('ç', 'Ç', 'à', 'À', 'è', 'È', 'ê', 'Ê', 'ë', 'Ë', 'î', 'Î', 'ô', 'Ô', 'ù', 'Ù', 'û', 'Û') -> {
                    frenchAccentCount++
                    latinCount++
                }
                ch in setOf('ß', 'ä', 'Ä', 'ö', 'Ö', 'ü', 'Ü') -> {
                    germanCharCount++
                    latinCount++
                }
                ch.isLetter() -> latinCount++
            }
        }

        val words = trimmed.lowercase(Locale.ROOT)
            .split(Regex("[\\s,.;:!?\"'()\\[\\]{}]+"))
            .filter { it.isNotBlank() }

        // Mixed-script Urdu/Shahmukhi commands (e.g., "WhatsApp کھولو۔" or "10 منٹ بعد TikTok کھولو")
        // contain fewer script characters than the embedded English app name, so check explicit
        // Urdu characters / Urdu or Shahmukhi keywords whenever Arabic script is present.
        if (arabicScriptCount > 0 && devanagariCount == 0 && gurmukhiCount == 0) {
            val punjabiHits = words.count { it in PUNJABI_SHAHMUKHI_WORDS }
            val urduWordHits = words.count { it in URDU_ARABIC_WORDS }
            val arabicHits = words.count { it in ARABIC_SPECIFIC_WORDS }
            if (punjabiHits > 0 && punjabiHits >= urduWordHits) {
                return DetectedLanguage(
                    code = "pa",
                    displayName = "Punjabi (Shahmukhi)",
                    bcp47Tag = "pa-PK",
                    speechRecognitionTag = "ur-PK",
                    ttsFallbackTags = listOf("ur-PK", "pa-PK", "ur-IN"),
                    isRtl = true
                )
            }
            if (urduSpecificCharCount > 0 || urduWordHits > arabicHits) {
                return DetectedLanguage(
                    code = "ur",
                    displayName = "Urdu",
                    bcp47Tag = "ur-PK",
                    speechRecognitionTag = "ur-PK",
                    ttsFallbackTags = listOf("ur-PK", "ur-IN", "ur"),
                    isRtl = true
                )
            }
        }

        // Evaluate non-Latin script dominance first for mixed-language support
        val maxIndicOrEastCount = maxOf(
            gurmukhiCount,
            devanagariCount,
            arabicScriptCount,
            japaneseKanaCount,
            cjkCount
        )

        if (maxIndicOrEastCount > 0 && maxIndicOrEastCount * 2 >= latinCount) {
            return when (maxIndicOrEastCount) {
                gurmukhiCount -> DetectedLanguage(
                    code = "pa",
                    displayName = "Punjabi (Gurmukhi)",
                    bcp47Tag = "pa-IN",
                    speechRecognitionTag = "pa-IN",
                    ttsFallbackTags = listOf("pa-IN", "pa", "hi-IN"),
                    isRtl = false
                )
                devanagariCount -> DetectedLanguage(
                    code = "hi",
                    displayName = "Hindi",
                    bcp47Tag = "hi-IN",
                    speechRecognitionTag = "hi-IN",
                    ttsFallbackTags = listOf("hi-IN", "hi"),
                    isRtl = false
                )
                japaneseKanaCount -> DetectedLanguage(
                    code = "ja",
                    displayName = "Japanese",
                    bcp47Tag = "ja-JP",
                    speechRecognitionTag = "ja-JP",
                    ttsFallbackTags = listOf("ja-JP", "ja"),
                    isRtl = false
                )
                cjkCount -> DetectedLanguage(
                    code = "zh",
                    displayName = "Chinese",
                    bcp47Tag = "zh-CN",
                    speechRecognitionTag = "zh-CN",
                    ttsFallbackTags = listOf("zh-CN", "zh"),
                    isRtl = false
                )
                else -> {
                    val punjabiHits = words.count { it in PUNJABI_SHAHMUKHI_WORDS }
                    val urduWordHits = words.count { it in URDU_ARABIC_WORDS }
                    val arabicHits = words.count { it in ARABIC_SPECIFIC_WORDS }

                    when {
                        punjabiHits > 0 && punjabiHits >= urduWordHits -> DetectedLanguage(
                            code = "pa",
                            displayName = "Punjabi (Shahmukhi)",
                            bcp47Tag = "pa-PK",
                            speechRecognitionTag = "ur-PK",
                            ttsFallbackTags = listOf("ur-PK", "pa-PK", "ur-IN", "hi-IN"),
                            isRtl = true
                        )
                        urduSpecificCharCount > 0 || urduWordHits > arabicHits -> DetectedLanguage(
                            code = "ur",
                            displayName = "Urdu",
                            bcp47Tag = "ur-PK",
                            speechRecognitionTag = "ur-PK",
                            ttsFallbackTags = listOf("ur-PK", "ur-IN", "ur", "hi-IN"),
                            isRtl = true
                        )
                        else -> DetectedLanguage(
                            code = "ar",
                            displayName = "Arabic",
                            bcp47Tag = "ar-SA",
                            speechRecognitionTag = "ar-SA",
                            ttsFallbackTags = listOf("ar-SA", "ar"),
                            isRtl = true
                        )
                    }
                }
            }
        }

        if (latinCount > 0 && words.isNotEmpty()) {
            val romanPunjabiHits = words.count { it in ROMAN_PUNJABI_WORDS }
            val romanUrduHits = words.count { it in ROMAN_URDU_WORDS }
            val spanishHits = words.count { it in SPANISH_WORDS } + spanishAccentCount
            val frenchHits = words.count { it in FRENCH_WORDS } + frenchAccentCount
            val germanHits = words.count { it in GERMAN_WORDS } + germanCharCount
            val turkishHits = words.count { it in TURKISH_WORDS } + turkishCharCount

            val topScore = maxOf(
                romanPunjabiHits,
                romanUrduHits,
                spanishHits,
                frenchHits,
                germanHits,
                turkishHits
            )

            if (topScore >= 1) {
                return when (topScore) {
                    romanPunjabiHits -> if (romanPunjabiHits >= romanUrduHits) {
                        DetectedLanguage(
                            code = "pa",
                            displayName = "Punjabi (Roman)",
                            bcp47Tag = "pa-IN",
                            speechRecognitionTag = "pa-IN",
                            ttsFallbackTags = listOf("pa-IN", "ur-PK", "hi-IN", "en-IN"),
                            isRtl = false,
                            isRomanScript = true
                        )
                    } else {
                        DetectedLanguage(
                            code = "ur",
                            displayName = "Roman Urdu",
                            bcp47Tag = "ur-PK",
                            speechRecognitionTag = "ur-PK",
                            ttsFallbackTags = listOf("ur-PK", "ur-IN", "hi-IN", "en-IN"),
                            isRtl = false,
                            isRomanScript = true
                        )
                    }
                    romanUrduHits -> DetectedLanguage(
                        code = "ur",
                        displayName = "Roman Urdu",
                        bcp47Tag = "ur-PK",
                        speechRecognitionTag = "ur-PK",
                        ttsFallbackTags = listOf("ur-PK", "ur-IN", "hi-IN", "en-IN"),
                        isRtl = false,
                        isRomanScript = true
                    )
                    spanishHits -> fromCodeOrDefault("es")
                    frenchHits -> fromCodeOrDefault("fr")
                    germanHits -> fromCodeOrDefault("de")
                    turkishHits -> fromCodeOrDefault("tr")
                    else -> fromCodeOrDefault("en")
                }
            }
            return fromCodeOrDefault("en")
        }

        // Neutral / numbers / punctuation / ultra-short symbols inherit conversation language
        return fromCodeOrDefault(fallbackLanguageCode)
    }

    fun resolveConversationLanguage(
        userPrompt: String,
        preferredLanguageCode: String,
        historyMessages: List<ChatMessage>,
        previousActiveLanguage: String? = null
    ): DetectedLanguage {
        val activeFallback = historyMessages
            .lastOrNull { it.languageCode.isNotBlank() && it.languageCode != "auto" }
            ?.languageCode
            ?: previousActiveLanguage?.takeIf { it.isNotBlank() && it != "auto" }
            ?: preferredLanguageCode.takeIf { it.isNotBlank() && it != "auto" }
            ?: Locale.getDefault().language.takeIf { it.isNotBlank() }
            ?: "en"

        if (preferredLanguageCode != "auto") {
            val detected = detectLanguage(userPrompt, preferredLanguageCode)
            val hasExplicitNonLatinScript = userPrompt.any {
                it in '\u0600'..'\u06FF' || it in '\u0900'..'\u097F' ||
                    it in '\u0A00'..'\u0A7F' || it in '\u4E00'..'\u9FFF' || it in '\u3040'..'\u30FF'
            }
            return if (hasExplicitNonLatinScript) detected else fromCodeOrDefault(preferredLanguageCode)
        }

        val trimmed = userPrompt.trim()
        val hasLetters = trimmed.any { it.isLetter() }
        if (!hasLetters) {
            return fromCodeOrDefault(activeFallback)
        }
        return detectLanguage(trimmed, fallbackLanguageCode = activeFallback)
    }

    fun fromCodeOrDefault(code: String): DetectedLanguage {
        val normalized = code.trim().lowercase(Locale.ROOT)
        return when (normalized) {
            "ur", "ur-pk", "ur-in" -> DetectedLanguage(
                code = "ur",
                displayName = "Urdu",
                bcp47Tag = "ur-PK",
                speechRecognitionTag = "ur-PK",
                ttsFallbackTags = listOf("ur-PK", "ur-IN", "ur", "hi-IN"),
                isRtl = true
            )
            "pa", "pa-in", "pa-pk" -> DetectedLanguage(
                code = "pa",
                displayName = "Punjabi",
                bcp47Tag = "pa-IN",
                speechRecognitionTag = "pa-IN",
                ttsFallbackTags = listOf("pa-IN", "pa", "ur-PK", "hi-IN"),
                isRtl = false
            )
            "ar", "ar-sa" -> DetectedLanguage(
                code = "ar",
                displayName = "Arabic",
                bcp47Tag = "ar-SA",
                speechRecognitionTag = "ar-SA",
                ttsFallbackTags = listOf("ar-SA", "ar"),
                isRtl = true
            )
            "hi", "hi-in" -> DetectedLanguage(
                code = "hi",
                displayName = "Hindi",
                bcp47Tag = "hi-IN",
                speechRecognitionTag = "hi-IN",
                ttsFallbackTags = listOf("hi-IN", "hi"),
                isRtl = false
            )
            "es", "es-es" -> DetectedLanguage(
                code = "es",
                displayName = "Spanish",
                bcp47Tag = "es-ES",
                speechRecognitionTag = "es-ES",
                ttsFallbackTags = listOf("es-ES", "es-MX", "es"),
                isRtl = false
            )
            "fr", "fr-fr" -> DetectedLanguage(
                code = "fr",
                displayName = "French",
                bcp47Tag = "fr-FR",
                speechRecognitionTag = "fr-FR",
                ttsFallbackTags = listOf("fr-FR", "fr"),
                isRtl = false
            )
            "de", "de-de" -> DetectedLanguage(
                code = "de",
                displayName = "German",
                bcp47Tag = "de-DE",
                speechRecognitionTag = "de-DE",
                ttsFallbackTags = listOf("de-DE", "de"),
                isRtl = false
            )
            "tr", "tr-tr" -> DetectedLanguage(
                code = "tr",
                displayName = "Turkish",
                bcp47Tag = "tr-TR",
                speechRecognitionTag = "tr-TR",
                ttsFallbackTags = listOf("tr-TR", "tr"),
                isRtl = false
            )
            "zh", "zh-cn" -> DetectedLanguage(
                code = "zh",
                displayName = "Chinese",
                bcp47Tag = "zh-CN",
                speechRecognitionTag = "zh-CN",
                ttsFallbackTags = listOf("zh-CN", "zh"),
                isRtl = false
            )
            "ja", "ja-jp" -> DetectedLanguage(
                code = "ja",
                displayName = "Japanese",
                bcp47Tag = "ja-JP",
                speechRecognitionTag = "ja-JP",
                ttsFallbackTags = listOf("ja-JP", "ja"),
                isRtl = false
            )
            else -> DetectedLanguage(
                code = "en",
                displayName = "English",
                bcp47Tag = "en-US",
                speechRecognitionTag = "en-US",
                ttsFallbackTags = listOf("en-US", "en-GB", "en"),
                isRtl = false
            )
        }
    }
}
