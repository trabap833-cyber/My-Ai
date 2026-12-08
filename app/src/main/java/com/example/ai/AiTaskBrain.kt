package com.example.ai

import android.content.Context
import com.example.ai.local.OfflineDocumentAndVisionAnalyzer
import com.example.automation.AutonomousTaskParser
import com.example.automation.ParsedAutonomousTask
import com.example.data.DetectedLanguage
import com.example.data.PendingAttachment
import com.example.data.local.ScheduledTaskEntity
import com.example.data.local.TaskExecutionLogEntity
import java.text.DateFormat
import java.util.Date
import java.util.Locale

/**
 * Intelligent task reasoning, multi-step command decomposition, context formatting,
 * and zero-error Offline Fallback responder for MY AI.
 */
object AiTaskBrain {

    private val COMPOUND_SPLIT_REGEX = Regex(
        "\\s*(?:;|\\band\\s+then\\b|\\bthen\\b|\\baur\\s+phir\\b|\\bphir\\b|\\buske\\s+baad\\b|\\bاس\\s+کے\\s+بعد\\b|\\bپھر\\b)\\s*",
        RegexOption.IGNORE_CASE
    )

    /**
     * Decomposes multi-step user commands into ordered autonomous tasks while keeping
     * single compound commands (like "WhatsApp kholo aur Ali ko message bhejo: ..." or
     * "YouTube kholo aur meri playlist chalao") intact as one rich task.
     */
    fun decomposeCompoundCommand(rawPrompt: String): List<ParsedAutonomousTask> {
        val trimmed = rawPrompt.trim()
        if (trimmed.isEmpty()) return emptyList()

        // If message contains a body delimiter after ":", only split if no message body exists
        // so colons/clauses inside a WhatsApp/SMS body are never broken up.
        val colonIdx = trimmed.indexOf(':')
        if (colonIdx > 0) {
            return listOfNotNull(AutonomousTaskParser.parse(trimmed))
        }

        val segments = trimmed.split(COMPOUND_SPLIT_REGEX)
            .map { it.trim() }
            .filter { it.isNotEmpty() }

        if (segments.size <= 1) {
            return listOfNotNull(AutonomousTaskParser.parse(trimmed))
        }

        val parsedSegments = segments.mapNotNull { AutonomousTaskParser.parse(it) }
        return if (parsedSegments.size == segments.size) {
            parsedSegments
        } else {
            listOfNotNull(AutonomousTaskParser.parse(trimmed))
        }
    }

    /**
     * Builds concise memory & recent task status lines for injection into Online/Offline AI prompts.
     */
    fun formatTaskMemoryContext(
        scheduledTasks: List<ScheduledTaskEntity>,
        executionLogs: List<TaskExecutionLogEntity>
    ): List<String> {
        val lines = mutableListOf<String>()
        scheduledTasks
            .filter { it.status == "PENDING" || it.status == "RUNNING" || it.status == "NEEDS_USER_TAP" }
            .take(5)
            .forEach { task ->
                val whenStr = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
                    .format(Date(task.triggerAtMillis))
                lines.add("Active task [${task.status}]: ${task.title} ($whenStr)")
            }
        executionLogs
            .take(5)
            .forEach { log ->
                lines.add("Recent execution [${log.status}]: ${log.title} — ${log.detail.take(80)}")
            }
        return lines
    }
}

/**
 * Provides helpful, natural offline replies whenever cloud Gemini cannot be reached
 * (for example during Firebase App Check attestation fallback or network loss) and
 * no local `.litertlm` model has been downloaded yet.
 */
object OfflineFallbackResponder {

    private val ARITHMETIC_REGEX = Regex("^\\s*(-?\\d+(?:\\.\\d+)?)\\s*([+\\-*/])\\s*(-?\\d+(?:\\.\\d+)?)\\s*[=?؟]?\\s*$")

    suspend fun buildOfflineAssistantReply(
        context: Context?,
        prompt: String,
        attachments: List<PendingAttachment>,
        detectedLanguage: DetectedLanguage,
        memoryNotes: List<String>,
        recentTaskContext: List<String>,
        isAppCheckFallback: Boolean
    ): String {
        val cleanPrompt = prompt.trim()
        val isUrduScript = detectedLanguage.code == "ur" && !detectedLanguage.isRomanScript
        val isRomanUrdu = detectedLanguage.isRomanScript && (
            detectedLanguage.code == "ur" ||
                cleanPrompt.contains("kya", ignoreCase = true) ||
                cleanPrompt.contains("kaise", ignoreCase = true) ||
                cleanPrompt.contains("bhai", ignoreCase = true) ||
                cleanPrompt.contains("hai", ignoreCase = true) ||
                cleanPrompt.contains("karo", ignoreCase = true)
            )

        // 1. Offline attachment analysis (OCR / TXT / DOCX / PDF metadata)
        if (attachments.isNotEmpty() && context != null) {
            val analyzed = OfflineDocumentAndVisionAnalyzer.buildOfflinePromptWithAttachments(
                context = context,
                userPrompt = cleanPrompt,
                attachments = attachments
            )
            val header = when {
                isUrduScript -> "آف لائن دستاویز/تصویر کا خلاصہ:"
                isRomanUrdu -> "Offline Mode mein file/image ka khulasa:"
                else -> "Offline attachment analysis:"
            }
            return "$header\n\n$analyzed"
        }

        // 2. Simple arithmetic evaluation locally
        ARITHMETIC_REGEX.matchEntire(cleanPrompt)?.let { match ->
            val a = match.groupValues[1].toDoubleOrNull()
            val op = match.groupValues[2]
            val b = match.groupValues[3].toDoubleOrNull()
            if (a != null && b != null) {
                val res = when (op) {
                    "+" -> a + b
                    "-" -> a - b
                    "*" -> a * b
                    "/" -> if (b != 0.0) a / b else Double.NaN
                    else -> Double.NaN
                }
                if (!res.isNaN()) {
                    val formatted = if (res % 1.0 == 0.0) res.toLong().toString() else String.format(Locale.US, "%.4f", res).trimEnd('0').trimEnd('.')
                    return when {
                        isUrduScript -> "جواب: **$formatted**"
                        isRomanUrdu -> "Jawab: **$formatted**"
                        else -> "The answer is **$formatted**."
                    }
                }
            }
        }

        // 3. Task/schedule status inquiry
        val lower = cleanPrompt.lowercase(Locale.ROOT)
        if ((lower.contains("task") || lower.contains("schedule") || lower.contains("status") ||
                lower.contains("ٹاسک") || lower.contains("کام")) && recentTaskContext.isNotEmpty()
        ) {
            val summary = recentTaskContext.joinToString("\n") { "• $it" }
            return when {
                isUrduScript -> "آپ کے حالیہ ٹاسکس کی تفصیل:\n$summary"
                isRomanUrdu -> "Aap ke haaliya tasks ki tafseel:\n$summary"
                else -> "Here is your recent task & automation status:\n$summary"
            }
        }

        // 4. Greetings
        if (lower in setOf("hi", "hello", "hey", "assalam o alaikum", "salam", "سلام", "السلام علیکم")) {
            return when {
                isUrduScript -> "وعلیکم السلام! میں آپ کا MY AI اسسٹنٹ ہوں اور اس وقت آف لائن موڈ میں کام کر رہا ہوں۔ آپ مجھ سے ایپس کھولنے، واٹس ایپ میسج، کال، ٹاسک شیڈول کرنے یا فائل مینجمنٹ کا کہہ سکتے ہیں۔"
                isRomanUrdu -> "Wa Alaikum Assalam! Main MY AI hoon aur is waqt Offline Mode mein kaam kar raha hoon. Aap apps kholne, WhatsApp message, call, task schedule ya file management ke commands de sakte hain."
                else -> "Hello! I'm MY AI running in Offline Mode right now. I can execute Android app actions, schedule tasks, manage files, and respond locally. For full generative AI offline answers, download a local model in Model Manager."
            }
        }

        // 5. General intelligent offline guidance (never show a raw App Check error!)
        val memoryHint = memoryNotes.firstOrNull()?.let { "\n\nRemembered context: $it" }.orEmpty()
        val reasonNoteUrdu = if (isAppCheckFallback) {
            "کلاؤڈ تصدیق (App Check) عارضی طور پر دستیاب نہ ہونے کی وجہ سے میں نے خودکار طور پر آف لائن موڈ فعال کر دیا ہے۔"
        } else {
            "اس وقت میں آف لائن موڈ میں ہوں۔"
        }
        val reasonNoteRoman = if (isAppCheckFallback) {
            "Cloud attestation (App Check) dastiyab na hone ki wajah se MY AI automatically Offline Mode mein chal raha hai."
        } else {
            "Is waqt MY AI Offline Mode mein kaam kar raha hai."
        }
        val reasonNoteEn = if (isAppCheckFallback) {
            "Cloud attestation is unavailable in this build, so MY AI switched smoothly to **Offline Mode**."
        } else {
            "MY AI is currently running in **Offline Mode**."
        }

        return when {
            isUrduScript -> "$reasonNoteUrdu\n\nفوری آف لائن AI جوابات کے لیے **Settings -> Model & Voice Manager** سے کوئی آف لائن ماڈل (جیسے Qwen3 0.6B یا Gemma) ڈاؤن لوڈ کریں۔ اس دوران آپ تمام اینڈرائیڈ ٹاسکس (WhatsApp، کالز، شیڈولنگ، فائلز) براہِ راست چلا سکتے ہیں۔$memoryHint"
            isRomanUrdu -> "$reasonNoteRoman\n\nMukammal offline AI jawab ke liye **Model Manager** se Qwen3 ya Gemma model download kar lein. Aap abhi bhi WhatsApp messages, calls, alarms, aur social scheduling commands bina rukawat chala sakte hain.$memoryHint"
            else -> "$reasonNoteEn\n\nTo unlock full generative AI responses completely offline, download an on-device `.litertlm` model in **Settings → Model & Voice Manager**. All Android device automation, calling, messaging, scheduling, and file tools continue working right now.$memoryHint"
        }
    }
}
