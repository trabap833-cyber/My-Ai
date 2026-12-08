package com.example.automation

import android.app.AlarmManager
import com.example.actions.AppCatalogResolver
import com.example.actions.ResolvedAppResult
import java.text.DateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

enum class ScheduledActionType(val label: String) {
    OPEN_APP("Open App"),
    OPEN_SETTINGS("Open Settings"),
    REMINDER("Reminder"),
    SOCIAL_POST("Social Upload"),
    DEVICE_ACTION("Device Action"),
    WHATSAPP_MESSAGE("WhatsApp Message"),
    SEND_SMS("Send SMS"),
    CALL_CONTACT("Call Contact"),
    MANAGE_FILES("Manage Files"),
    DOWNLOAD_FILE("Download File")
}

data class ParsedScheduledTask(
    val title: String,
    val actionType: ScheduledActionType,
    val targetQuery: String,
    val targetPackageHint: String? = null,
    val payloadText: String = "",
    val triggerAtMillis: Long,
    val repeatIntervalMillis: Long = 0L,
    val displayScheduleLabel: String,
    val isUrdu: Boolean = false
)

/**
 * Natural-language parser for scheduled tasks & reminders in English, Urdu (اردو), and Roman Urdu.
 *
 * Examples:
 * - "Open WhatsApp after one minute"
 * - "Open TikTok after ten minutes"
 * - "Open YouTube every day at 8 PM"
 * - "Every Monday at 9 AM clean app cache"
 * - "Call Ali at 5 PM"
 * - "TikTok par meri video shaam 7 baje upload karna"
 * - "Raat 10 baje Wi-Fi band kar dena"
 * - "Remind me tomorrow at 9 AM"
 */
object TaskScheduleParser {

    const val INTERVAL_WEEK: Long = AlarmManager.INTERVAL_DAY * 7L

    private val NON_SCHEDULE_QUESTION_REGEX = Regex(
        "^\\s*(?:how\\s+(?:to|do|can)|what\\s+(?:is|are)|why\\s+|explain|write\\s+code)\\b",
        RegexOption.IGNORE_CASE
    )

    private val URDU_CHARS_REGEX = Regex("[\\u0600-\\u06FF]")

    private val NUMBER_WORDS = mapOf(
        "a" to 1, "an" to 1, "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5,
        "six" to 6, "seven" to 7, "eight" to 8, "nine" to 9, "ten" to 10, "eleven" to 11,
        "twelve" to 12, "fifteen" to 15, "twenty" to 20, "thirty" to 30, "forty" to 40,
        "forty-five" to 45, "fifty" to 50, "sixty" to 60, "half" to 30,
        // Roman Urdu
        "ek" to 1, "aik" to 1, "ik" to 1, "do" to 2, "teen" to 3, "char" to 4, "chaar" to 4,
        "paanch" to 5, "panch" to 5, "chay" to 6, "che" to 6, "saat" to 7, "aath" to 8,
        "nau" to 9, "das" to 10, "pandrah" to 15, "bees" to 20, "tees" to 30,
        // Urdu script
        "ایک" to 1, "یک" to 1, "دو" to 2, "تین" to 3, "چار" to 4, "پانچ" to 5, "چھ" to 6,
        "سات" to 7, "آٹھ" to 8, "نو" to 9, "دس" to 10, "پندرہ" to 15, "بیس" to 20, "تیس" to 30
    )

    private val ENGLISH_AFTER_DELAY_REGEX = Regex(
        "\\b(?:after|in)\\s+(${numberTokenPattern()})\\s*(seconds?|secs?|s|minutes?|mins?|m|hours?|hrs?|h)\\b",
        RegexOption.IGNORE_CASE
    )

    private val URDU_AFTER_DELAY_REGEX = Regex(
        "(${numberTokenPattern()})\\s*(?:منٹ|سیکنڈ|گھنٹے|گھنٹہ|min(?:ute)?s?|secs?|seconds?|hours?|hrs?)\\s*(?:کے\\s*)?(?:بعد|baad)",
        RegexOption.IGNORE_CASE
    )

    private val EVERY_DAY_REGEX = Regex(
        "(?:every\\s+day|daily|every\\s+morning|every\\s+evening|every\\s+night|ہر\\s*روز|روزانہ|rozana)",
        RegexOption.IGNORE_CASE
    )

    private val EVERY_WEEK_REGEX = Regex(
        "(?:every\\s+week|weekly|every\\s+(?:monday|tuesday|wednesday|thursday|friday|saturday|sunday)|ہر\\s*ہفتے|ہفتہ\\s*وار|har\\s+hafte|ہر\\s*(?:پیر|منگل|بدھ|جمعرات|جمعہ|ہفتہ|اتوار))",
        RegexOption.IGNORE_CASE
    )

    private val WEEKDAY_MAP = mapOf(
        "sunday" to Calendar.SUNDAY, "اتوار" to Calendar.SUNDAY,
        "monday" to Calendar.MONDAY, "پیر" to Calendar.MONDAY,
        "tuesday" to Calendar.TUESDAY, "منگل" to Calendar.TUESDAY,
        "wednesday" to Calendar.WEDNESDAY, "بدھ" to Calendar.WEDNESDAY,
        "thursday" to Calendar.THURSDAY, "جمعرات" to Calendar.THURSDAY,
        "friday" to Calendar.FRIDAY, "جمعہ" to Calendar.FRIDAY,
        "saturday" to Calendar.SATURDAY, "ہفتہ" to Calendar.SATURDAY
    )

    private val TOMORROW_REGEX = Regex(
        "(?:tomorrow|کل|\\bkal\\b)",
        RegexOption.IGNORE_CASE
    )

    private val ISO_DATE_REGEX = Regex("\\b(\\d{4})-(\\d{1,2})-(\\d{1,2})\\b")

    private val MONTH_NAMES = mapOf(
        "january" to Calendar.JANUARY, "jan" to Calendar.JANUARY,
        "february" to Calendar.FEBRUARY, "feb" to Calendar.FEBRUARY,
        "march" to Calendar.MARCH, "mar" to Calendar.MARCH,
        "april" to Calendar.APRIL, "apr" to Calendar.APRIL,
        "may" to Calendar.MAY,
        "june" to Calendar.JUNE, "jun" to Calendar.JUNE,
        "july" to Calendar.JULY, "jul" to Calendar.JULY,
        "august" to Calendar.AUGUST, "aug" to Calendar.AUGUST,
        "september" to Calendar.SEPTEMBER, "sep" to Calendar.SEPTEMBER, "sept" to Calendar.SEPTEMBER,
        "october" to Calendar.OCTOBER, "oct" to Calendar.OCTOBER,
        "november" to Calendar.NOVEMBER, "nov" to Calendar.NOVEMBER,
        "december" to Calendar.DECEMBER, "dec" to Calendar.DECEMBER
    )

    private val NAMED_DATE_REGEX_DM = Regex(
        "\\b(\\d{1,2})\\s+(${MONTH_NAMES.keys.joinToString("|")})\\b",
        RegexOption.IGNORE_CASE
    )

    private val NAMED_DATE_REGEX_MD = Regex(
        "\\b(${MONTH_NAMES.keys.joinToString("|")})\\s+(\\d{1,2})\\b",
        RegexOption.IGNORE_CASE
    )

    private val REMIND_PREFIX_REGEX = Regex(
        "^\\s*(?:please\\s+)?(?:remind\\s+me|set\\s+(?:a\\s+)?reminder|یاد\\s*(?:دلاؤ|دلائیں|دلانا)|yaad\\s*(?:dilao|dilana))\\b",
        RegexOption.IGNORE_CASE
    )

    private fun numberTokenPattern(): String {
        val wordAlt = NUMBER_WORDS.keys.joinToString("|") { Regex.escape(it) }
        return "\\d+|\\d+\\.\\d+|$wordAlt|[۰-۹]+"
    }

    private fun normalizeUrduDigits(raw: String): String {
        val sb = StringBuilder(raw.length)
        for (ch in raw) {
            when (ch) {
                in '۰'..'۹' -> sb.append(('0'.code + (ch.code - '۰'.code)).toChar())
                in '٠'..'٩' -> sb.append(('0'.code + (ch.code - '٠'.code)).toChar())
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    private fun parseNumberValue(token: String): Int? {
        val norm = normalizeUrduDigits(token.trim()).lowercase(Locale.ROOT)
        norm.toIntOrNull()?.let { return it }
        NUMBER_WORDS[norm]?.let { return it }
        return null
    }

    fun parse(rawPrompt: String, nowMillis: Long = System.currentTimeMillis()): ParsedScheduledTask? {
        val trimmed = rawPrompt.trim().trimEnd('.', '۔', '!', '?', '؟')
        if (trimmed.isBlank() || NON_SCHEDULE_QUESTION_REGEX.containsMatchIn(trimmed)) return null

        val isUrdu = URDU_CHARS_REGEX.containsMatchIn(trimmed) ||
            trimmed.contains("baad", ignoreCase = true) ||
            trimmed.contains("kholo", ignoreCase = true) ||
            trimmed.contains("rozana", ignoreCase = true) ||
            trimmed.contains("yaad", ignoreCase = true) ||
            trimmed.contains("karna", ignoreCase = true) ||
            trimmed.contains("dena", ignoreCase = true) ||
            trimmed.contains("baje", ignoreCase = true) ||
            trimmed.contains("hafte", ignoreCase = true) ||
            trimmed.contains("kal ", ignoreCase = true)

        // Isolate command prefix before ":" or quoted body so phrases like
        // "WhatsApp kholo aur Ali ko message bhejo: Main 10 minute mein aa raha hoon."
        // are NEVER misparsed as a reminder or 10-minute timer.
        val scheduleHead = AutonomousTaskParser.extractCommandPrefixBeforeBody(trimmed)

        // 1. Check relative delay ("after one minute", "10 منٹ بعد", "5 min baad")
        val relativeDelayMillis = extractRelativeDelayMillis(scheduleHead)
        if (relativeDelayMillis != null) {
            val triggerAt = nowMillis + relativeDelayMillis
            val strippedTarget = stripTimeClauses(trimmed)
            val isReminder = REMIND_PREFIX_REGEX.containsMatchIn(scheduleHead)
            if (isReminder) {
                val msg = extractReminderMessage(strippedTarget)
                return ParsedScheduledTask(
                    title = "Reminder: ${msg.take(48)}",
                    actionType = ScheduledActionType.REMINDER,
                    targetQuery = msg,
                    payloadText = msg,
                    triggerAtMillis = triggerAt,
                    repeatIntervalMillis = 0L,
                    displayScheduleLabel = formatDelayLabel(relativeDelayMillis, isUrdu),
                    isUrdu = isUrdu
                )
            }

            AutonomousTaskParser.parse(strippedTarget)?.let { actionTask ->
                val schedType = mapAutonomousToScheduledType(actionTask.actionType)
                if (schedType != null) {
                    return ParsedScheduledTask(
                        title = actionTask.title,
                        actionType = schedType,
                        targetQuery = actionTask.targetQuery,
                        payloadText = encodeAutonomousPayload(actionTask),
                        triggerAtMillis = triggerAt,
                        repeatIntervalMillis = 0L,
                        displayScheduleLabel = formatDelayLabel(relativeDelayMillis, isUrdu),
                        isUrdu = isUrdu
                    )
                }
            }

            val appTarget = extractAppQueryFromSchedule(strippedTarget) ?: return null
            val knownSpec = AppCatalogResolver.findKnownSpec(appTarget)
            val displayTarget = knownSpec?.canonicalName ?: appTarget
            return ParsedScheduledTask(
                title = if (isUrdu) "$displayTarget کھولنا" else "Open $displayTarget",
                actionType = ScheduledActionType.OPEN_APP,
                targetQuery = displayTarget,
                targetPackageHint = knownSpec?.candidatePackages?.firstOrNull(),
                triggerAtMillis = triggerAt,
                repeatIntervalMillis = 0L,
                displayScheduleLabel = formatDelayLabel(relativeDelayMillis, isUrdu),
                isUrdu = isUrdu
            )
        }

        // 2. Daily, Weekly, Tomorrow, Custom Date, or Explicit Clock Time
        val isWeekly = EVERY_WEEK_REGEX.containsMatchIn(scheduleHead)
        val isDaily = !isWeekly && EVERY_DAY_REGEX.containsMatchIn(scheduleHead)
        val isTomorrow = TOMORROW_REGEX.containsMatchIn(scheduleHead)
        val customDate = extractCustomDate(scheduleHead, nowMillis)
        val targetWeekday = extractTargetWeekday(scheduleHead)
        val isReminder = REMIND_PREFIX_REGEX.containsMatchIn(scheduleHead)

        val clockMatch = findExplicitClockTime(scheduleHead)
        val hasRelativeDayOrTime = isDaily || isWeekly || isTomorrow || customDate != null ||
            trimmed.contains("kal subah", ignoreCase = true) ||
            trimmed.contains("کل صبح")

        if (hasRelativeDayOrTime || (clockMatch != null && (isReminder || containsActionVerb(scheduleHead)))) {
            val (hour24, minute) = clockMatch ?: when {
                trimmed.contains("morning", ignoreCase = true) || trimmed.contains("صبح") || trimmed.contains("subah", ignoreCase = true) -> 9 to 0
                trimmed.contains("evening", ignoreCase = true) || trimmed.contains("شام") || trimmed.contains("shaam", ignoreCase = true) -> 18 to 0
                trimmed.contains("night", ignoreCase = true) || trimmed.contains("رات") || trimmed.contains("raat", ignoreCase = true) -> 21 to 0
                else -> 9 to 0
            }

            val triggerAt = computeTriggerMillis(
                nowMillis = nowMillis,
                hour24 = hour24,
                minute = minute,
                forceTomorrow = isTomorrow,
                customDate = customDate,
                targetWeekday = targetWeekday
            )
            val repeatMillis = when {
                isWeekly -> INTERVAL_WEEK
                isDaily -> AlarmManager.INTERVAL_DAY
                else -> 0L
            }
            val stripped = stripTimeClauses(trimmed)
            val labelPrefix = when {
                isWeekly -> if (isUrdu) "ہفتہ وار" else "Weekly"
                isDaily -> if (isUrdu) "روزانہ" else "Daily"
                customDate != null -> if (isUrdu) "مقررہ تاریخ" else "Custom date"
                isTomorrow -> if (isUrdu) "کل" else "Tomorrow"
                else -> if (isUrdu) "مقررہ وقت" else "Scheduled"
            }

            if (isReminder) {
                val msg = extractReminderMessage(stripped)
                return ParsedScheduledTask(
                    title = "Reminder: ${msg.take(48)}",
                    actionType = ScheduledActionType.REMINDER,
                    targetQuery = msg,
                    payloadText = msg,
                    triggerAtMillis = triggerAt,
                    repeatIntervalMillis = repeatMillis,
                    displayScheduleLabel = "$labelPrefix • ${formatClockTime(triggerAt)}",
                    isUrdu = isUrdu
                )
            }

            // Delegate actionable tasks (WhatsApp, Call, SMS, Wi-Fi settings, File download, Social upload, Chrome/YouTube)
            AutonomousTaskParser.parse(stripped)?.let { actionTask ->
                val schedType = mapAutonomousToScheduledType(actionTask.actionType)
                if (schedType != null) {
                    return ParsedScheduledTask(
                        title = actionTask.title,
                        actionType = schedType,
                        targetQuery = actionTask.targetQuery,
                        targetPackageHint = actionTask.socialPlatform?.primaryPackages?.firstOrNull(),
                        payloadText = encodeAutonomousPayload(actionTask),
                        triggerAtMillis = triggerAt,
                        repeatIntervalMillis = repeatMillis,
                        displayScheduleLabel = "$labelPrefix • ${formatClockTime(triggerAt)}",
                        isUrdu = isUrdu
                    )
                }
            }

            val appTarget = extractAppQueryFromSchedule(stripped)
            if (appTarget != null) {
                val knownSpec = AppCatalogResolver.findKnownSpec(appTarget)
                val displayTarget = knownSpec?.canonicalName ?: appTarget
                return ParsedScheduledTask(
                    title = if (isUrdu) "$displayTarget کھولنا" else "Open $displayTarget",
                    actionType = ScheduledActionType.OPEN_APP,
                    targetQuery = displayTarget,
                    targetPackageHint = knownSpec?.candidatePackages?.firstOrNull(),
                    triggerAtMillis = triggerAt,
                    repeatIntervalMillis = repeatMillis,
                    displayScheduleLabel = listOf(labelPrefix, formatClockTime(triggerAt))
                        .filter { it.isNotBlank() }.joinToString(" at "),
                    isUrdu = isUrdu
                )
            }
        }

        return null
    }

    private fun extractRelativeDelayMillis(text: String): Long? {
        val en = ENGLISH_AFTER_DELAY_REGEX.find(text)
        if (en != null) {
            val count = parseNumberValue(en.groupValues[1]) ?: return null
            val unit = en.groupValues[2].lowercase(Locale.ROOT)
            return unitToMillis(count, unit)
        }
        val ur = URDU_AFTER_DELAY_REGEX.find(text)
        if (ur != null) {
            val count = parseNumberValue(ur.groupValues[1]) ?: return null
            val full = ur.value.lowercase(Locale.ROOT)
            val unit = when {
                full.contains("سیکنڈ") || full.contains("sec") -> "s"
                full.contains("گھنٹ") || full.contains("hour") || full.contains("hr") -> "h"
                else -> "m"
            }
            return unitToMillis(count, unit)
        }
        return null
    }

    private fun unitToMillis(count: Int, unit: String): Long {
        val safeCount = count.coerceAtLeast(1)
        return when {
            unit.startsWith("s") -> safeCount * 1_000L
            unit.startsWith("h") -> safeCount * 3_600_000L
            else -> safeCount * 60_000L
        }
    }

    private fun extractCustomDate(text: String, nowMillis: Long): Triple<Int, Int, Int>? {
        val norm = normalizeUrduDigits(text)
        ISO_DATE_REGEX.find(norm)?.let { m ->
            val y = m.groupValues[1].toIntOrNull() ?: return@let
            val month1 = m.groupValues[2].toIntOrNull()?.coerceIn(1, 12) ?: return@let
            val d = m.groupValues[3].toIntOrNull()?.coerceIn(1, 31) ?: return@let
            return Triple(y, month1 - 1, d)
        }
        val currentCal = Calendar.getInstance().apply { timeInMillis = nowMillis }
        val year = currentCal.get(Calendar.YEAR)

        NAMED_DATE_REGEX_DM.find(norm)?.let { m ->
            val d = m.groupValues[1].toIntOrNull()?.coerceIn(1, 31) ?: return@let
            val month = MONTH_NAMES[m.groupValues[2].lowercase(Locale.ROOT)] ?: return@let
            return Triple(year, month, d)
        }
        NAMED_DATE_REGEX_MD.find(norm)?.let { m ->
            val month = MONTH_NAMES[m.groupValues[1].lowercase(Locale.ROOT)] ?: return@let
            val d = m.groupValues[2].toIntOrNull()?.coerceIn(1, 31) ?: return@let
            return Triple(year, month, d)
        }
        return null
    }

    private fun extractTargetWeekday(text: String): Int? {
        val lower = text.lowercase(Locale.ROOT)
        for ((token, dayConst) in WEEKDAY_MAP) {
            if (lower.contains(token)) return dayConst
        }
        return null
    }

    private fun findExplicitClockTime(text: String): Pair<Int, Int>? {
        val normalized = normalizeUrduDigits(text)
        val explicitTimeRegex = Regex(
            "(?:\\bat\\s+(\\d{1,2})(?::(\\d{2}))?\\s*(am|pm)?|(\\d{1,2})(?::(\\d{2}))?\\s*(am|pm)|(\\d{1,2})(?::(\\d{2}))?\\s*(?:بجے|baje))",
            RegexOption.IGNORE_CASE
        )
        val match = explicitTimeRegex.find(normalized) ?: return null
        val hourRaw: Int
        val minRaw: Int
        var meridiem: String

        when {
            match.groupValues[1].isNotEmpty() -> {
                hourRaw = match.groupValues[1].toIntOrNull() ?: return null
                minRaw = match.groupValues[2].toIntOrNull() ?: 0
                meridiem = match.groupValues[3].lowercase(Locale.ROOT)
            }
            match.groupValues[4].isNotEmpty() -> {
                hourRaw = match.groupValues[4].toIntOrNull() ?: return null
                minRaw = match.groupValues[5].toIntOrNull() ?: 0
                meridiem = match.groupValues[6].lowercase(Locale.ROOT)
            }
            else -> {
                hourRaw = match.groupValues[7].toIntOrNull() ?: return null
                minRaw = match.groupValues[8].toIntOrNull() ?: 0
                meridiem = ""
            }
        }

        if (meridiem.isEmpty()) {
            meridiem = when {
                normalized.contains("رات") || normalized.contains("شام") ||
                    normalized.contains("evening", ignoreCase = true) ||
                    normalized.contains("night", ignoreCase = true) ||
                    normalized.contains("shaam", ignoreCase = true) ||
                    normalized.contains("raat", ignoreCase = true) -> "pm"
                normalized.contains("صبح") || normalized.contains("morning", ignoreCase = true) ||
                    normalized.contains("subah", ignoreCase = true) -> "am"
                else -> ""
            }
        }

        val h24 = when {
            meridiem == "pm" && hourRaw in 1..11 -> hourRaw + 12
            meridiem == "am" && hourRaw == 12 -> 0
            else -> hourRaw.coerceIn(0, 23)
        }
        return h24 to minRaw.coerceIn(0, 59)
    }

    private fun computeTriggerMillis(
        nowMillis: Long,
        hour24: Int,
        minute: Int,
        forceTomorrow: Boolean,
        customDate: Triple<Int, Int, Int>?,
        targetWeekday: Int?
    ): Long {
        val cal = Calendar.getInstance().apply {
            timeInMillis = nowMillis
            set(Calendar.HOUR_OF_DAY, hour24)
            set(Calendar.MINUTE, minute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        if (customDate != null) {
            cal.set(Calendar.YEAR, customDate.first)
            cal.set(Calendar.MONTH, customDate.second)
            cal.set(Calendar.DAY_OF_MONTH, customDate.third)
            if (cal.timeInMillis <= nowMillis) {
                cal.add(Calendar.YEAR, 1)
            }
            return cal.timeInMillis
        }
        if (targetWeekday != null) {
            while (cal.get(Calendar.DAY_OF_WEEK) != targetWeekday || cal.timeInMillis <= nowMillis) {
                cal.add(Calendar.DAY_OF_YEAR, 1)
            }
            return cal.timeInMillis
        }
        if (forceTomorrow) {
            cal.add(Calendar.DAY_OF_YEAR, 1)
        } else if (cal.timeInMillis <= nowMillis) {
            cal.add(Calendar.DAY_OF_YEAR, 1)
        }
        return cal.timeInMillis
    }

    private fun containsActionVerb(text: String): Boolean {
        val lower = text.lowercase(Locale.ROOT)
        return lower.contains("open") || lower.contains("launch") || lower.contains("start") ||
            lower.contains("call") || lower.contains("send") || lower.contains("whatsapp") ||
            lower.contains("upload") || lower.contains("post") || lower.contains("publish") ||
            lower.contains("share") || lower.contains("download") || lower.contains("clean") ||
            lower.contains("band") || lower.contains("karna") || lower.contains("karo") ||
            lower.contains("dena") || lower.contains("bhejo") ||
            lower.contains("کھول") || lower.contains("چلا") || lower.contains("kholo") || lower.contains("chalao") ||
            lower.contains("بھیج") || lower.contains("کال") || lower.contains("ڈاؤن")
    }

    private fun stripTimeClauses(text: String): String {
        return text
            .replace(ENGLISH_AFTER_DELAY_REGEX, " ")
            .replace(URDU_AFTER_DELAY_REGEX, " ")
            .replace(EVERY_WEEK_REGEX, " ")
            .replace(EVERY_DAY_REGEX, " ")
            .replace(ISO_DATE_REGEX, " ")
            .replace(NAMED_DATE_REGEX_DM, " ")
            .replace(NAMED_DATE_REGEX_MD, " ")
            .replace(TOMORROW_REGEX, " ")
            .replace(
                Regex("(?:\\bat\\s+\\d{1,2}(?::\\d{2})?\\s*(?:am|pm)?|\\d{1,2}(?::\\d{2})?\\s*(?:am|pm)|\\d{1,2}(?::\\d{2})?\\s*(?:بجے|baje))", RegexOption.IGNORE_CASE),
                " "
            )
            .replace(Regex("\\b(?:on|for)\\s+(?:monday|tuesday|wednesday|thursday|friday|saturday|sunday)\\b", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("\\b(?:in\\s+the\\s+)?(?:morning|evening|night)\\b", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("(?:صبح|شام|رات|دوپہر|subah|shaam|raat)", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private fun extractReminderMessage(stripped: String): String {
        val cleaned = stripped
            .replace(REMIND_PREFIX_REGEX, "")
            .replace(Regex("^\\s*(?:to|that|about|کہ)\\s+", RegexOption.IGNORE_CASE), "")
            .trim()
        return cleaned.ifBlank { "Scheduled MY AI Reminder" }
    }

    private fun extractAppQueryFromSchedule(stripped: String): String? {
        val enMatch = Regex(
            "(?:open|launch|start|run)\\s+([\\p{L}0-9\\s._&-]{2,40})",
            RegexOption.IGNORE_CASE
        ).find(stripped)
        if (enMatch != null) {
            val candidate = enMatch.groupValues[1].trim()
            if (candidate.isNotBlank()) return candidate
        }

        val urMatch = Regex(
            "^\\s*(?:جی\\s+|براہ\\s*کرم\\s+)?(.+?)\\s+(?:کھولو|کھولیں|کھول\\s*دو|اوپن\\s*کرو|چلاؤ|kholo|khol\\s*do|chalao)\\s*$",
            RegexOption.IGNORE_CASE
        ).find(stripped)
        if (urMatch != null) {
            val candidate = urMatch.groupValues[1].trim()
            if (candidate.isNotBlank()) return candidate
        }

        val known = AppCatalogResolver.findKnownSpec(stripped)
        return known?.canonicalName
    }

    private fun formatDelayLabel(delayMillis: Long, isUrdu: Boolean): String {
        val mins = delayMillis / 60_000L
        val secs = delayMillis / 1_000L
        return when {
            mins >= 60L -> {
                val hrs = mins / 60L
                if (isUrdu) "$hrs گھنٹے بعد" else "After $hrs hour${if (hrs > 1) "s" else ""}"
            }
            mins >= 1L -> if (isUrdu) "$mins منٹ بعد" else "After $mins minute${if (mins > 1) "s" else ""}"
            else -> if (isUrdu) "$secs سیکنڈ بعد" else "After $secs second${if (secs > 1) "s" else ""}"
        }
    }

    private fun formatClockTime(timeMillis: Long): String {
        return DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(timeMillis))
    }

    fun formatProposalReply(
        parsed: ParsedScheduledTask,
        resolvedApp: ResolvedAppResult?,
        languageCode: String
    ): String {
        val useUrdu = languageCode.equals("ur", ignoreCase = true) || parsed.isUrdu
        val timeText = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
            .format(Date(parsed.triggerAtMillis))

        if (useUrdu) {
            if (resolvedApp != null && resolvedApp.installState != com.example.actions.AppInstallState.INSTALLED) {
                return if (resolvedApp.installState == com.example.actions.AppInstallState.DISABLED) {
                    "**${resolvedApp.displayName}** آپ کے فون میں موجود ہے لیکن اس وقت Disabled ہے۔ براہ کرم Android App Settings میں جا کر اسے فعال کریں۔"
                } else {
                    "**${resolvedApp.displayName}** اس فون پر انسٹال نہیں ہے۔"
                }
            }
            return "جی، میں نے شیڈول ٹاسک **${parsed.title}** (${parsed.displayScheduleLabel} • $timeText) تیار کر دیا ہے۔ جاری رکھنے کے لیے نیچے **Confirm & Schedule** دبائیں۔"
        }

        if (resolvedApp != null && resolvedApp.installState != com.example.actions.AppInstallState.INSTALLED) {
            return if (resolvedApp.installState == com.example.actions.AppInstallState.DISABLED) {
                "**${resolvedApp.displayName}** is currently disabled in Android Settings, so it cannot be scheduled to launch until enabled."
            } else {
                "**${resolvedApp.displayName}** is not installed on this device."
            }
        }

        return "I prepared scheduled task **${parsed.title}** (${parsed.displayScheduleLabel} • $timeText).\n\nTap **Confirm & Schedule** below to save and arm this alarm."
    }

    private fun mapAutonomousToScheduledType(type: AutonomousTaskActionType): ScheduledActionType? {
        return when (type) {
            AutonomousTaskActionType.WHATSAPP_MESSAGE -> ScheduledActionType.WHATSAPP_MESSAGE
            AutonomousTaskActionType.SEND_SMS -> ScheduledActionType.SEND_SMS
            AutonomousTaskActionType.CALL_CONTACT -> ScheduledActionType.CALL_CONTACT
            AutonomousTaskActionType.MANAGE_FILES -> ScheduledActionType.MANAGE_FILES
            AutonomousTaskActionType.DOWNLOAD_FILE -> ScheduledActionType.DOWNLOAD_FILE
            AutonomousTaskActionType.SOCIAL_POST -> ScheduledActionType.SOCIAL_POST
            AutonomousTaskActionType.OPEN_SETTINGS -> ScheduledActionType.OPEN_SETTINGS
            AutonomousTaskActionType.OPEN_URL -> ScheduledActionType.DEVICE_ACTION
            AutonomousTaskActionType.OPEN_APP -> ScheduledActionType.OPEN_APP
            else -> null
        }
    }

    fun encodeAutonomousPayload(task: ParsedAutonomousTask): String {
        return org.json.JSONObject().apply {
            put("actionType", task.actionType.name)
            put("targetQuery", task.targetQuery)
            put("messageText", task.messageText)
            put("settingsAction", task.settingsAction)
            put("url", task.url)
            put("cleanTempCache", task.cleanTempCache)
            put("isUrdu", task.isUrdu)
            put("mediaMimeType", task.mediaMimeType)
            task.socialPlatform?.let { put("socialPlatform", it.name) }
        }.toString()
    }
}
