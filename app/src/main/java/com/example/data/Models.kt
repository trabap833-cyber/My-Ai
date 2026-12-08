package com.example.data

import android.graphics.Bitmap
import android.net.Uri
import androidx.annotation.Keep
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp

@Keep
@IgnoreExtraProperties
data class UserProfile(
    @DocumentId val id: String = "",
    val userId: String = "",
    val displayName: String = "",
    val email: String? = null,
    val preferredLanguage: String = "auto",
    val preferredModel: String = AiModelOption.GEMINI_3_5_FLASH_LITE.modelId,
    val darkMode: Boolean = true,
    val autoSpeakResponses: Boolean = false,
    val streamResponses: Boolean = true,
    val speechRate: Double = 1.0,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class Conversation(
    @DocumentId val id: String = "",
    val userId: String = "",
    val title: String = "New Chat",
    val folder: String = "General",
    val pinned: Boolean = false,
    val modelName: String = AiModelOption.GEMINI_3_5_FLASH_LITE.modelId,
    val lastMessagePreview: String = "",
    val messageCount: Long = 0L,
    val isLocalOnly: Boolean = false,
    val syncPending: Boolean = false,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class ChatMessage(
    @DocumentId val id: String = "",
    val userId: String = "",
    val conversationId: String = "",
    val role: String = "user",
    val content: String = "",
    val attachmentNames: List<String> = emptyList(),
    val attachmentTypes: List<String> = emptyList(),
    val languageCode: String = "auto",
    val engineUsed: String = "",
    val isOfflineGenerated: Boolean = false,
    val edited: Boolean = false,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

data class MemoryNote(
    val id: String,
    val userId: String,
    val content: String,
    val category: String = "Preference",
    val createdAtMillis: Long = System.currentTimeMillis(),
    val updatedAtMillis: Long = System.currentTimeMillis()
)

enum class AiEngineMode(
    val displayName: String,
    val shortLabel: String,
    val description: String
) {
    AUTO(
        displayName = "Auto Hybrid",
        shortLabel = "Auto",
        description = "Uses Gemini online when connected and switches automatically to your on-device LLM when offline."
    ),
    ONLINE_ONLY(
        displayName = "Online Mode",
        shortLabel = "Online",
        description = "Always uses Gemini via Firebase AI Logic with multimodal vision, PDF, and cloud capabilities."
    ),
    OFFLINE_ONLY(
        displayName = "Offline Mode",
        shortLabel = "Offline",
        description = "Runs 100% on-device using your downloaded local LLM & offline speech. Conversations stay private on-device."
    );

    companion object {
        fun fromName(name: String): AiEngineMode =
            entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: AUTO
    }
}

enum class AiModelOption(
    val modelId: String,
    val displayName: String,
    val description: String,
    val supportsVision: Boolean = true
) {
    GEMINI_4_HYDROGEN(
        modelId = "gemini-4-hydrogen",
        displayName = "Gemini 4 Hydrogen",
        description = "Flagship fast model for multilingual chat, image OCR/translation & coding",
        supportsVision = true
    ),
    GEMINI_3_5_FLASH_LITE(
        modelId = "gemini-3.5-flash-lite",
        displayName = "Gemini 3.5 Flash-Lite",
        description = "Instant, ultra-low latency default model for fast chat & translations",
        supportsVision = true
    ),
    GEMINI_3_8_FLASH(
        modelId = "gemini-3.8-flash",
        displayName = "Gemini 3.8 Flash",
        description = "Frontier-class intelligence for everyday tasks & multimodal analysis",
        supportsVision = true
    ),
    GEMINI_4_ARGON(
        modelId = "gemini-4-argon",
        displayName = "Gemini 4 Argon",
        description = "Deep reasoning model for complex coding, math & research (Blaze plan)",
        supportsVision = true
    );

    companion object {
        fun fromId(id: String): AiModelOption =
            entries.firstOrNull { it.modelId == id } ?: GEMINI_3_5_FLASH_LITE
    }
}

enum class LanguageOption(
    val code: String,
    val displayName: String,
    val nativeLabel: String,
    val bcp47Tag: String,
    val isRtl: Boolean
) {
    AUTO("auto", "Auto-Detect", "Smart Detection", "en-US", false),
    ENGLISH("en", "English", "English", "en-US", false),
    URDU("ur", "Urdu", "اردو", "ur-PK", true),
    ARABIC("ar", "Arabic", "العربية", "ar-SA", true),
    HINDI("hi", "Hindi", "हिन्दी", "hi-IN", false),
    PUNJABI("pa", "Punjabi", "ਪੰਜਾਬੀ / پنجابی", "pa-IN", false),
    SPANISH("es", "Spanish", "Español", "es-ES", false),
    FRENCH("fr", "French", "Français", "fr-FR", false),
    CHINESE("zh", "Chinese", "中文", "zh-CN", false),
    TURKISH("tr", "Turkish", "Türkçe", "tr-TR", false),
    GERMAN("de", "German", "Deutsch", "de-DE", false),
    JAPANESE("ja", "Japanese", "日本語", "ja-JP", false);

    companion object {
        fun fromCode(code: String): LanguageOption =
            entries.firstOrNull { it.code == code } ?: AUTO
    }
}

enum class AttachmentKind(val typeLabel: String) {
    IMAGE("image"),
    PDF("pdf"),
    DOCUMENT("document")
}

data class PendingAttachment(
    val id: String,
    val displayName: String,
    val mimeType: String,
    val sizeBytes: Long,
    val kind: AttachmentKind,
    val previewUri: Uri? = null,
    val bitmap: Bitmap? = null,
    val pdfBytes: ByteArray? = null,
    val extractedText: String? = null
)

val CONVERSATION_FOLDERS = listOf("General", "Coding", "Writing", "Study", "Work", "Research")
