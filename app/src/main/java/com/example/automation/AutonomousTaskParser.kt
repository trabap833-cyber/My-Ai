package com.example.automation

import com.example.actions.DeviceAction
import com.example.actions.DeviceActionHandler

/**
 * Parses immediate actionable commands across English, Urdu (اردو), and Roman Urdu into executable
 * autonomous tasks. Carefully isolates message bodies (e.g., "...: Main 10 minute mein aa raha hoon.")
 * so time words inside a message never misclassify an immediate command as a scheduled reminder.
 */
object AutonomousTaskParser {

    private val URDU_CHARS_REGEX = Regex("[\\u0600-\\u06FF]")

    private val NON_ACTION_QUESTION_REGEX = Regex(
        "^\\s*(how\\s+(to|do|does|can)|what\\s+(is|are)|why\\s+(is|do|does|are)|explain|describe|tell\\s+me\\s+about|write\\s+(kotlin|java|python|code|a\\s+script))\\b",
        RegexOption.IGNORE_CASE
    )

    private val REMIND_PREFIX_REGEX = Regex(
        "^\\s*(?:please\\s+)?(?:remind\\s+me|set\\s+(?:a\\s+)?reminder|یاد\\s*(?:دلاؤ|دلائیں|دلانا)|yaad\\s*(?:dilao|dilana))\\b",
        RegexOption.IGNORE_CASE
    )

    private val SCHEDULE_OUTSIDE_BODY_REGEX = Regex(
        "(?:\\bafter\\s+\\w+|\\bin\\s+\\d+\\s*(?:sec|min|hr|hour)|\\bevery\\s+(?:day|night|morning|evening|week|hour|monday|tuesday|wednesday|thursday|friday|saturday|sunday)|\\bweekly\\b|\\btomorrow\\b|\\bat\\s+\\d{1,2}(?::\\d{2})?\\s*(?:am|pm)?\\b|منٹ\\s*(?:کے\\s*)?بعد|گھنٹے\\s*(?:کے\\s*)?بعد|گھنٹہ\\s*(?:کے\\s*)?بعد|سیکنڈ\\s*(?:کے\\s*)?بعد|روزانہ|ہر\\s*ہفتے|ہفتہ\\s*وار|کل\\s*صبح|کل\\s*شام|کل\\s*رات|\\bkal\\s+(?:subah|shaam|raat)\\b|baad\\s+khol|min(?:ute)?s?\\s+baad|\\b(?:shaam|raat|subah)\\s+\\d{1,2}\\s*baje|\\b\\d{1,2}\\s*baje|\\bhar\\s+hafte\\b|\\b\\d{4}-\\d{2}-\\d{2}\\b)",
        RegexOption.IGNORE_CASE
    )

    // WhatsApp command patterns
    private val WHATSAPP_OPEN_AND_MESSAGE_EN = Regex(
        "^\\s*(?:please\\s+)?(?:can\\s+you\\s+)?(?:open|launch|start)\\s+(?:whatsapp|watsapp)(?:\\s+and|\\s*,|\\s+then)?\\s+(?:send\\s+(?:a\\s+)?(?:whatsapp\\s+)?(?:message|msg|text)\\s+to|message|msg|text)\\s+(.+?)\\s*(?::|\\bsaying\\b|\\bthat\\b|-)\\s*(.+)$",
        RegexOption.IGNORE_CASE
    )

    private val WHATSAPP_DIRECT_MESSAGE_EN = Regex(
        "^\\s*(?:please\\s+)?(?:can\\s+you\\s+)?(?:send\\s+(?:a\\s+)?whatsapp\\s+(?:message|msg|text)\\s+to|whatsapp\\s+(?:message|msg|text)\\s+to|whatsapp\\s+|message\\s+(.+?)\\s+on\\s+whatsapp)(.+?)?$",
        RegexOption.IGNORE_CASE
    )

    private val WHATSAPP_URDU_ROMAN_REGEX = Regex(
        "^\\s*(?:please\\s+|جی\\s+|براہ\\s*کرم\\s+)?(?:(?:whatsapp|watsapp|واٹس\\s*ایپ|وٹس\\s*ایپ)\\s*(?:کھولو|کھولیں|کھول\\s*دو|open\\s*karo|kholo|khol\\s*do)\\s*(?:اور|aur|phir|,)?\\s*)?(.+?)\\s+(?:کو|ko)\\s+(?:whatsapp|watsapp|واٹس\\s*ایپ)?\\s*(?:پر|pe|par)?\\s*(?:میسج|پیغام|message|msg)\\s*(?:بھیجو|بھیجیں|بھیج\\s*دو|کرو|کریں|bhejo|bhej\\s*do|karo|send\\s*karo)\\s*(?::|-|کہ|ke|keh)?\\s*(.+)$",
        RegexOption.IGNORE_CASE
    )

    private val WHATSAPP_SIMPLE_COLON_EN = Regex(
        "^\\s*(?:please\\s+)?(?:send\\s+(?:a\\s+)?(?:whatsapp\\s+)?(?:message|msg)\\s+to|whatsapp\\s+message|whatsapp|msg\\s+on\\s+whatsapp\\s+to)\\s+([^:]{1,50})\\s*:\\s*(.+)$",
        RegexOption.IGNORE_CASE
    )

    private val MESSAGE_ON_WHATSAPP_EN = Regex(
        "^\\s*(?:please\\s+)?(?:can\\s+you\\s+)?(?:send\\s+(?:a\\s+)?(?:message|msg|text)\\s+to|message|msg|text)\\s+(.+?)\\s+on\\s+whatsapp\\s*(?::|\\bsaying\\b|\\bthat\\b|-)\\s*(.+)$",
        RegexOption.IGNORE_CASE
    )

    // SMS patterns
    private val SMS_EN_REGEX = Regex(
        "^\\s*(?:please\\s+)?(?:can\\s+you\\s+)?(?:send\\s+(?:an?\\s+)?(?:sms|text\\s+message)\\s+to|sms\\s+to|sms)\\s+([^:]{1,50}?)\\s*(?::|\\bsaying\\b|\\bthat\\b|-)\\s*(.+)$",
        RegexOption.IGNORE_CASE
    )

    private val SMS_URDU_ROMAN_REGEX = Regex(
        "^\\s*(?:جی\\s+|براہ\\s*کرم\\s+)?(.+?)\\s+(?:کو|ko)\\s+(?:sms|ایس\\s*ایم\\s*ایس)\\s*(?:بھیجو|بھیجیں|بھیج\\s*دو|کرو|bhejo|bhej\\s*do|karo)\\s*(?::|-|کہ|ke|keh)?\\s*(.+)$",
        RegexOption.IGNORE_CASE
    )

    // Call contact patterns
    private val CALL_EN_REGEX = Regex(
        "^\\s*(?:please\\s+)?(?:can\\s+you\\s+)?(?:call|dial|phone|ring)\\s+(.+?)(?:\\s+(?:on\\s+phone|now))?\\s*$",
        RegexOption.IGNORE_CASE
    )

    private val CALL_URDU_ROMAN_REGEX = Regex(
        "^\\s*(?:جی\\s+|براہ\\s*کرم\\s+)?(.+?)\\s+(?:کو|ko)\\s+(?:کال|فون|call|phone)\\s*(?:کرو|کریں|ملاؤ|لگاؤ|karo|lagao|milao)\\s*$",
        RegexOption.IGNORE_CASE
    )

    // YouTube playlist / search patterns
    private val YOUTUBE_PLAYLIST_REGEX = Regex(
        "(?:youtube|yt|یوٹیوب).*(?:playlist|watch\\s*later|liked\\s*videos|پلے\\s*لسٹ)",
        RegexOption.IGNORE_CASE
    )

    private val YOUTUBE_OPEN_SEARCH_REGEX = Regex(
        "^\\s*(?:please\\s+)?(?:(?:open|launch)\\s+(?:youtube|yt)|youtube\\s*(?:kholo|open\\s*karo|کھولو))(?:\\s+(?:and|aur|phir)\\s+|\\s*,\\s*)?(?:play|search|chalao|چلاؤ|سرچ\\s*کرو|search\\s*karo)?\\s+(.+?)\\s*(?:chalao|چلاؤ|search\\s*karo|on\\s*youtube)?\\s*$",
        RegexOption.IGNORE_CASE
    )

    // Chrome / Browser web search
    private val CHROME_SEARCH_EN = Regex(
        "^\\s*(?:please\\s+)?(?:open\\s+chrome\\s+(?:and\\s+)?(?:search|look\\s+up|find)|search\\s+(?:on\\s+)?chrome\\s+(?:for\\s+)?|google\\s+search\\s+(?:for\\s+)?)(.+)$",
        RegexOption.IGNORE_CASE
    )

    private val CHROME_SEARCH_URDU_ROMAN = Regex(
        "^\\s*(?:chrome|کروم|browser|براؤزر)\\s*(?:kholo|کھولو|open\\s*karo)?\\s*(?:aur|اور|phir)?\\s*(.+?)\\s*(?:search\\s*karo|سرچ\\s*کرو|dhundo|ڈھونڈو)\\s*$",
        RegexOption.IGNORE_CASE
    )

    // File download URL or file request
    private val URL_EXTRACT_REGEX = Regex("https?://\\S+", RegexOption.IGNORE_CASE)
    private val DOWNLOAD_COMMAND_REGEX = Regex(
        "(?:\\bdownload\\b|ڈاؤن\\s*لوڈ)",
        RegexOption.IGNORE_CASE
    )

    // Immediate social media workflow
    private val SOCIAL_IMMEDIATE_REGEX = Regex(
        "(?:tiktok|ٹک\\s*ٹاک|instagram|insta|انسٹاگرام|facebook|fb|فیس\\s*بک|youtube|یوٹیوب).*(?:upload|post|publish|share|اپلوڈ|پوسٹ|شیئر)|(?:upload|post|publish|share).*(?:tiktok|instagram|insta|facebook|fb|youtube)",
        RegexOption.IGNORE_CASE
    )

    // File management patterns
    private val CLEAN_CACHE_REGEX = Regex(
        "^\\s*(?:please\\s+)?(?:clean|clear|free\\s+up)\\s+(?:app\\s+|temp\\s+|temporary\\s+)?(?:cache|temp\\s+files|junk\\s+files|کیچ|عارضی\\s*فائلیں)\\s*$",
        RegexOption.IGNORE_CASE
    )

    private val MANAGE_FILES_REGEX = Regex(
        "^\\s*(?:please\\s+)?(?:can\\s+you\\s+)?(?:(?:open|show|manage|browse|check)\\s+(?:my\\s+)?(?:downloads|download\\s+folder|files|file\\s+manager|documents|storage)|(?:فائلیں|فائلز|ڈاؤن\\s*لوڈز|فائل\\s*مینیجر)\\s*(?:کھولو|کھولیں|دکھاؤ))\\s*$",
        RegexOption.IGNORE_CASE
    )

    /**
     * Extracts the text before any message body delimiter (`:`, `saying`, `that`, `ke`, quoted body)
     * so schedule keywords inside the message content don't misroute the command as a timer/reminder.
     */
    fun extractCommandPrefixBeforeBody(rawPrompt: String): String {
        val trimmed = rawPrompt.trim()
        val colonIdx = trimmed.indexOf(':')
        // Avoid cutting off https:// URL scheme as a message body delimiter
        val httpPrefix = trimmed.indexOf("://")
        if (colonIdx > 0 && colonIdx != httpPrefix) {
            return trimmed.substring(0, colonIdx).trim()
        }
        val quoteIdx = trimmed.indexOf('"')
        if (quoteIdx > 0) {
            return trimmed.substring(0, quoteIdx).trim()
        }
        return trimmed
    }

    fun parse(rawPrompt: String): ParsedAutonomousTask? {
        val trimmed = rawPrompt.trim()
        if (trimmed.isEmpty() || NON_ACTION_QUESTION_REGEX.containsMatchIn(trimmed)) return null
        if (REMIND_PREFIX_REGEX.containsMatchIn(trimmed)) return null

        val isUrdu = URDU_CHARS_REGEX.containsMatchIn(trimmed) ||
            trimmed.contains("kholo", ignoreCase = true) ||
            trimmed.contains("bhejo", ignoreCase = true) ||
            trimmed.contains("karo", ignoreCase = true) ||
            trimmed.contains("karna", ignoreCase = true) ||
            trimmed.contains("dena", ignoreCase = true) ||
            trimmed.contains("chalao", ignoreCase = true) ||
            trimmed.contains("mein", ignoreCase = true)

        val commandHead = extractCommandPrefixBeforeBody(trimmed)
        // If a scheduling time marker exists in the command header (outside message body),
        // defer to TaskScheduleParser instead of executing immediately.
        if (SCHEDULE_OUTSIDE_BODY_REGEX.containsMatchIn(commandHead)) {
            return null
        }

        // 1. WhatsApp compound / direct messaging
        parseWhatsAppCommand(trimmed, isUrdu)?.let { return it }

        // 2. SMS commands
        parseSmsCommand(trimmed, isUrdu)?.let { return it }

        // 3. Call / Dial contact or number
        parseCallCommand(trimmed, isUrdu)?.let { return it }

        // 4. YouTube playlist & compound search
        parseYouTubeCommand(trimmed, isUrdu)?.let { return it }

        // 5. Chrome / Browser search
        parseChromeSearchCommand(trimmed, isUrdu)?.let { return it }

        // 6. File Download via Android DownloadManager
        parseDownloadCommand(trimmed, isUrdu)?.let { return it }

        // 7. Social upload / post workflow preparation
        parseSocialCommand(trimmed, isUrdu)?.let { return it }

        // 8. File management & cache cleanup
        if (CLEAN_CACHE_REGEX.matches(trimmed.trimEnd('.', '۔', '!', '?', '؟'))) {
            return ParsedAutonomousTask(
                title = if (isUrdu) "ایپ کی عارضی فائلیں صاف کرنا" else "Clean App Temp Cache",
                actionType = AutonomousTaskActionType.MANAGE_FILES,
                targetQuery = "App Cache",
                cleanTempCache = true,
                isUrdu = isUrdu
            )
        }
        if (MANAGE_FILES_REGEX.matches(trimmed.trimEnd('.', '۔', '!', '?', '؟'))) {
            return ParsedAutonomousTask(
                title = if (isUrdu) "فائلیں اور ڈاؤن لوڈز کھولنا" else "Open Files & Downloads",
                actionType = AutonomousTaskActionType.MANAGE_FILES,
                targetQuery = "Downloads",
                cleanTempCache = false,
                isUrdu = isUrdu
            )
        }

        // 9. Fallback to standard DeviceActionHandler intents / Accessibility / Hardware actions
        val deviceAction = DeviceActionHandler.parseDeviceActionRequest(trimmed) ?: return null
        return fromDeviceAction(deviceAction, isUrdu)
    }

    private fun parseYouTubeCommand(trimmed: String, isUrdu: Boolean): ParsedAutonomousTask? {
        if (YOUTUBE_PLAYLIST_REGEX.containsMatchIn(trimmed)) {
            val url = "https://www.youtube.com/feed/playlists"
            return ParsedAutonomousTask(
                title = if (isUrdu) "YouTube پلے لسٹ کھولنا" else "Open YouTube Playlists",
                actionType = AutonomousTaskActionType.OPEN_URL,
                targetQuery = "YouTube Playlists",
                url = url,
                deviceAction = DeviceAction.OpenUrl(url),
                isUrdu = isUrdu
            )
        }
        YOUTUBE_OPEN_SEARCH_REGEX.matchEntire(trimmed.trimEnd('.', '۔', '!', '?', '؟'))?.let { m ->
            val rawQuery = m.groupValues[1]
                .replace(Regex("^(?:meri|my|your|the)\\s+", RegexOption.IGNORE_CASE), "")
                .trim()
            if (rawQuery.isNotBlank() && !rawQuery.equals("app", ignoreCase = true) &&
                !rawQuery.equals("youtube", ignoreCase = true)
            ) {
                val url = "https://www.youtube.com/results?search_query=" + android.net.Uri.encode(rawQuery)
                return ParsedAutonomousTask(
                    title = if (isUrdu) "YouTube: $rawQuery" else "YouTube: $rawQuery",
                    actionType = AutonomousTaskActionType.OPEN_URL,
                    targetQuery = rawQuery,
                    url = url,
                    deviceAction = DeviceAction.OpenUrl(url),
                    isUrdu = isUrdu
                )
            }
        }
        return null
    }

    private fun parseChromeSearchCommand(trimmed: String, isUrdu: Boolean): ParsedAutonomousTask? {
        val noPunct = trimmed.trimEnd('.', '۔', '!', '?', '؟')
        val query = CHROME_SEARCH_EN.matchEntire(noPunct)?.groupValues?.get(1)?.trim()
            ?: CHROME_SEARCH_URDU_ROMAN.matchEntire(noPunct)?.groupValues?.get(1)?.trim()
            ?: return null
        if (query.isBlank() || query.equals("chrome", ignoreCase = true)) return null
        val url = "https://www.google.com/search?q=" + android.net.Uri.encode(query)
        return ParsedAutonomousTask(
            title = if (isUrdu) "Chrome سرچ: $query" else "Search Chrome: $query",
            actionType = AutonomousTaskActionType.OPEN_URL,
            targetQuery = query,
            url = url,
            deviceAction = DeviceAction.OpenUrl(url),
            isUrdu = isUrdu
        )
    }

    private fun parseDownloadCommand(trimmed: String, isUrdu: Boolean): ParsedAutonomousTask? {
        if (!DOWNLOAD_COMMAND_REGEX.containsMatchIn(trimmed)) return null
        // Avoid intercepting "download offline model" / "download qwen" requests meant for Model Manager / Chat
        if (trimmed.contains("model", ignoreCase = true) ||
            trimmed.contains("qwen", ignoreCase = true) ||
            trimmed.contains("gemma", ignoreCase = true) ||
            trimmed.contains("vosk", ignoreCase = true)
        ) {
            return null
        }
        val urlMatch = URL_EXTRACT_REGEX.find(trimmed)?.value.orEmpty()
        return ParsedAutonomousTask(
            title = if (isUrdu) "فائل ڈاؤن لوڈ کرنا" else "Download File",
            actionType = AutonomousTaskActionType.DOWNLOAD_FILE,
            targetQuery = urlMatch.ifBlank { "File Download" },
            url = urlMatch,
            isUrdu = isUrdu
        )
    }

    private fun parseSocialCommand(trimmed: String, isUrdu: Boolean): ParsedAutonomousTask? {
        if (!SOCIAL_IMMEDIATE_REGEX.containsMatchIn(trimmed)) return null
        val platform = detectSocialPlatform(trimmed) ?: return null
        val isPhoto = trimmed.contains("photo", ignoreCase = true) ||
            trimmed.contains("image", ignoreCase = true) ||
            trimmed.contains("picture", ignoreCase = true) ||
            trimmed.contains("تصویر", ignoreCase = true)
        val isVideo = trimmed.contains("video", ignoreCase = true) ||
            trimmed.contains("reel", ignoreCase = true) ||
            trimmed.contains("short", ignoreCase = true) ||
            trimmed.contains("ویڈیو", ignoreCase = true)
        val mime = when {
            isPhoto && !isVideo -> "image/*"
            isVideo && !isPhoto -> "video/*"
            else -> "*/*"
        }
        val caption = extractCaptionAfterColonOrQuote(trimmed)
        return ParsedAutonomousTask(
            title = if (isUrdu) "${platform.displayName} پوسٹ تیار کرنا" else "Prepare ${platform.displayName} Post",
            actionType = AutonomousTaskActionType.SOCIAL_POST,
            targetQuery = platform.name,
            messageText = caption,
            isUrdu = isUrdu,
            mediaMimeType = mime,
            socialPlatform = platform
        )
    }

    fun detectSocialPlatform(text: String): SocialPlatform? {
        val l = text.lowercase()
        return when {
            l.contains("tiktok") || l.contains("ٹک ٹاک") -> SocialPlatform.TIKTOK
            l.contains("instagram") || l.contains("insta") || l.contains("انسٹا") -> SocialPlatform.INSTAGRAM
            l.contains("facebook") || Regex("\\bfb\\b").containsMatchIn(l) || l.contains("فیس بک") || l.contains("فیسبک") -> SocialPlatform.FACEBOOK
            l.contains("youtube") || Regex("\\byt\\b").containsMatchIn(l) || l.contains("یوٹیوب") -> SocialPlatform.YOUTUBE
            else -> null
        }
    }

    private fun extractCaptionAfterColonOrQuote(text: String): String {
        val colonIdx = text.indexOf(':')
        if (colonIdx > 0 && colonIdx + 1 < text.length) {
            return text.substring(colonIdx + 1).trim().trim('"', '\'')
        }
        val quoteStart = text.indexOf('"')
        val quoteEnd = text.lastIndexOf('"')
        if (quoteStart >= 0 && quoteEnd > quoteStart + 1) {
            return text.substring(quoteStart + 1, quoteEnd).trim()
        }
        return ""
    }

    private fun parseWhatsAppCommand(trimmed: String, isUrdu: Boolean): ParsedAutonomousTask? {
        val cleanEnd = trimmed.trim()
        WHATSAPP_OPEN_AND_MESSAGE_EN.matchEntire(cleanEnd)?.let { m ->
            val contact = cleanContactName(m.groupValues[1])
            val body = cleanMessageBody(m.groupValues[2])
            if (contact.isNotBlank() && body.isNotBlank()) {
                return buildWhatsAppTask(contact, body, isUrdu)
            }
        }
        MESSAGE_ON_WHATSAPP_EN.matchEntire(cleanEnd)?.let { m ->
            val contact = cleanContactName(m.groupValues[1])
            val body = cleanMessageBody(m.groupValues[2])
            if (contact.isNotBlank() && body.isNotBlank()) {
                return buildWhatsAppTask(contact, body, isUrdu)
            }
        }
        if (containsWhatsAppKeyword(cleanEnd)) {
            WHATSAPP_URDU_ROMAN_REGEX.matchEntire(cleanEnd)?.let { m ->
                val contact = cleanContactName(m.groupValues[1])
                val body = cleanMessageBody(m.groupValues[2])
                if (contact.isNotBlank() && body.isNotBlank()) {
                    return buildWhatsAppTask(contact, body, isUrdu)
                }
            }
        }
        WHATSAPP_SIMPLE_COLON_EN.matchEntire(cleanEnd)?.let { m ->
            val candidate = m.groupValues[1].trim()
            if (!candidate.contains("kholo", ignoreCase = true) &&
                !candidate.contains("open", ignoreCase = true) &&
                !candidate.contains(" bhejo", ignoreCase = true) &&
                !candidate.contains(" ko ", ignoreCase = true)
            ) {
                val contact = cleanContactName(candidate)
                val body = cleanMessageBody(m.groupValues[2])
                if (contact.isNotBlank() && body.isNotBlank()) {
                    return buildWhatsAppTask(contact, body, isUrdu)
                }
            }
        }
        return null
    }

    private fun parseSmsCommand(trimmed: String, isUrdu: Boolean): ParsedAutonomousTask? {
        SMS_EN_REGEX.matchEntire(trimmed)?.let { m ->
            val contact = cleanContactName(m.groupValues[1])
            val body = cleanMessageBody(m.groupValues[2])
            if (contact.isNotBlank() && body.isNotBlank()) {
                return ParsedAutonomousTask(
                    title = if (isUrdu) "$contact کو SMS بھیجنا" else "Send SMS to $contact",
                    actionType = AutonomousTaskActionType.SEND_SMS,
                    targetQuery = contact,
                    messageText = body,
                    isUrdu = isUrdu
                )
            }
        }
        SMS_URDU_ROMAN_REGEX.matchEntire(trimmed)?.let { m ->
            val contact = cleanContactName(m.groupValues[1])
            val body = cleanMessageBody(m.groupValues[2])
            if (contact.isNotBlank() && body.isNotBlank()) {
                return ParsedAutonomousTask(
                    title = if (isUrdu) "$contact کو SMS بھیجنا" else "Send SMS to $contact",
                    actionType = AutonomousTaskActionType.SEND_SMS,
                    targetQuery = contact,
                    messageText = body,
                    isUrdu = isUrdu
                )
            }
        }
        return null
    }

    private fun parseCallCommand(trimmed: String, isUrdu: Boolean): ParsedAutonomousTask? {
        val noPunct = trimmed.trim().trimEnd('.', '۔', '!', '?', '؟')
        CALL_URDU_ROMAN_REGEX.matchEntire(noPunct)?.let { m ->
            val contact = cleanContactName(m.groupValues[1])
            if (contact.isNotBlank() && !isGenericNonContactTarget(contact)) {
                return ParsedAutonomousTask(
                    title = if (isUrdu) "$contact کو کال کرنا" else "Call $contact",
                    actionType = AutonomousTaskActionType.CALL_CONTACT,
                    targetQuery = contact,
                    isUrdu = isUrdu
                )
            }
        }
        CALL_EN_REGEX.matchEntire(noPunct)?.let { m ->
            val contact = cleanContactName(m.groupValues[1])
            if (contact.isNotBlank() && !isGenericNonContactTarget(contact) && !contact.contains("emergency", true)) {
                return ParsedAutonomousTask(
                    title = if (isUrdu) "$contact کو کال کرنا" else "Call $contact",
                    actionType = AutonomousTaskActionType.CALL_CONTACT,
                    targetQuery = contact,
                    isUrdu = isUrdu
                )
            }
        }
        return null
    }

    fun fromDeviceAction(action: DeviceAction, isUrdu: Boolean = false): ParsedAutonomousTask {
        return when (action) {
            is DeviceAction.OpenApp -> ParsedAutonomousTask(
                title = if (isUrdu) "${action.resolvedLabel ?: action.appQuery} کھولنا" else "Open ${action.resolvedLabel ?: action.appQuery}",
                actionType = AutonomousTaskActionType.OPEN_APP,
                targetQuery = action.appQuery,
                deviceAction = action,
                isUrdu = isUrdu
            )
            is DeviceAction.OpenSettings -> ParsedAutonomousTask(
                title = "Open ${action.settingsLabel}",
                actionType = AutonomousTaskActionType.OPEN_SETTINGS,
                targetQuery = action.settingsLabel,
                settingsAction = action.settingsAction,
                deviceAction = action,
                isUrdu = isUrdu
            )
            is DeviceAction.OpenUrl -> ParsedAutonomousTask(
                title = "Open ${action.url}",
                actionType = AutonomousTaskActionType.OPEN_URL,
                targetQuery = action.url,
                url = action.url,
                deviceAction = action,
                isUrdu = isUrdu
            )
            is DeviceAction.DialNumber -> ParsedAutonomousTask(
                title = "Call ${action.phoneNumber}",
                actionType = AutonomousTaskActionType.CALL_CONTACT,
                targetQuery = action.phoneNumber,
                deviceAction = action,
                isUrdu = isUrdu
            )
            is DeviceAction.ToggleFlashlight -> ParsedAutonomousTask(
                title = when (action.turnOn) {
                    true -> "Turn On Flashlight"
                    false -> "Turn Off Flashlight"
                    null -> "Toggle Flashlight"
                },
                actionType = AutonomousTaskActionType.TOGGLE_FLASHLIGHT,
                targetQuery = "Flashlight",
                deviceAction = action,
                isUrdu = isUrdu
            )
            is DeviceAction.OpenCamera -> ParsedAutonomousTask(
                title = "Open Camera",
                actionType = AutonomousTaskActionType.OPEN_CAMERA,
                targetQuery = "Camera",
                deviceAction = action,
                isUrdu = isUrdu
            )
            is DeviceAction.MediaControl -> ParsedAutonomousTask(
                title = action.command.displayLabel,
                actionType = AutonomousTaskActionType.MEDIA_CONTROL,
                targetQuery = action.command.name,
                deviceAction = action,
                isUrdu = isUrdu
            )
            is DeviceAction.ReadScreenContent -> ParsedAutonomousTask(
                title = "Read Active Screen",
                actionType = AutonomousTaskActionType.READ_SCREEN,
                targetQuery = "Screen",
                deviceAction = action,
                isUrdu = isUrdu
            )
            is DeviceAction.ClickUiElement -> ParsedAutonomousTask(
                title = "Tap \"${action.targetLabel}\"",
                actionType = AutonomousTaskActionType.CLICK_UI,
                targetQuery = action.targetLabel,
                deviceAction = action,
                isUrdu = isUrdu
            )
            is DeviceAction.ScrollScreen -> ParsedAutonomousTask(
                title = "Scroll ${action.direction.displayLabel}",
                actionType = AutonomousTaskActionType.SCROLL_SCREEN,
                targetQuery = action.direction.name,
                deviceAction = action,
                isUrdu = isUrdu
            )
            is DeviceAction.AccessibilityNavigation -> ParsedAutonomousTask(
                title = action.commandLabel,
                actionType = AutonomousTaskActionType.GLOBAL_NAV,
                targetQuery = action.commandLabel,
                deviceAction = action,
                isUrdu = isUrdu
            )
            is DeviceAction.ShareText -> ParsedAutonomousTask(
                title = "Share Text",
                actionType = AutonomousTaskActionType.OPEN_APP,
                targetQuery = "Share",
                messageText = action.text,
                deviceAction = action,
                isUrdu = isUrdu
            )
            is DeviceAction.ManageFiles -> ParsedAutonomousTask(
                title = if (action.cleanTempCache) "Clean App Temp Cache" else "Open Files & Downloads",
                actionType = AutonomousTaskActionType.MANAGE_FILES,
                targetQuery = if (action.cleanTempCache) "App Cache" else "Downloads",
                cleanTempCache = action.cleanTempCache,
                deviceAction = action,
                isUrdu = isUrdu
            )
            is DeviceAction.DownloadUrl -> ParsedAutonomousTask(
                title = "Download ${action.fileName.ifBlank { "File" }}",
                actionType = AutonomousTaskActionType.DOWNLOAD_FILE,
                targetQuery = action.url,
                url = action.url,
                deviceAction = action,
                isUrdu = isUrdu
            )
        }
    }

    private fun buildWhatsAppTask(contact: String, body: String, isUrdu: Boolean): ParsedAutonomousTask {
        return ParsedAutonomousTask(
            title = if (isUrdu) "WhatsApp: $contact کو میسج" else "WhatsApp Message to $contact",
            actionType = AutonomousTaskActionType.WHATSAPP_MESSAGE,
            targetQuery = contact,
            messageText = body,
            isUrdu = isUrdu
        )
    }

    private fun containsWhatsAppKeyword(text: String): Boolean {
        return text.contains("whatsapp", ignoreCase = true) ||
            text.contains("watsapp", ignoreCase = true) ||
            text.contains("واٹس ایپ") ||
            text.contains("وٹس ایپ") ||
            text.contains("واٹسایپ")
    }

    private fun cleanContactName(raw: String): String {
        return raw.trim()
            .replace(Regex("^(?:my|the)\\s+", RegexOption.IGNORE_CASE), "")
            .trim('"', '\'', ':', '-', '،', ',')
            .trim()
    }

    private fun cleanMessageBody(raw: String): String {
        return raw.trim().trim('"', '\'').trim()
    }

    private fun isGenericNonContactTarget(target: String): Boolean {
        val l = target.lowercase()
        return l in setOf("me", "my ai", "ai", "assistant", "you", "back", "it") ||
            l.startsWith("an ") || l.startsWith("a ")
    }
}
