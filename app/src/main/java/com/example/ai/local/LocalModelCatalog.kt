package com.example.ai.local

import java.io.File
import java.io.FileInputStream
import java.util.Locale

enum class ModelVerificationStatus(val label: String) {
    VERIFIED_READY("Verified Ready"),
    DOWNLOADED_UNTESTED("Untested — Tap Test Model"),
    CORRUPTED("Corrupted"),
    INCOMPATIBLE("Hardware Incompatible"),
    FAILED("Verification Failed")
}

data class ModelVerificationRecord(
    val modelId: String,
    val status: ModelVerificationStatus,
    val fileSizeBytes: Long = 0L,
    val sha256: String? = null,
    val backendTested: String? = null,
    val verifiedAtMillis: Long = 0L,
    val errorMessage: String? = null
)

data class LocalLlmModelSpec(
    val id: String,
    val name: String,
    val fileName: String,
    val downloadUrl: String,
    val expectedSizeBytes: Long,
    val minRamGb: Double,
    val quantization: String,
    val description: String,
    val strongLanguages: List<String>,
    val bestEffortLanguages: List<String>,
    val isCustomImport: Boolean = false,
    val customAbsolutePath: String? = null,
    val sha256: String? = null,
    val supportsVision: Boolean = false
) {
    val minAcceptableBytes: Long
        get() = if (isCustomImport) 1_024L else (expectedSizeBytes * 0.90).toLong()
}

data class OfflineVoiceModelSpec(
    val id: String,
    val languageCode: String,
    val languageName: String,
    val folderName: String,
    val zipFileName: String,
    val downloadUrl: String,
    val expectedSizeBytes: Long,
    val note: String,
    val sha256: String? = null
)

object LocalModelFormatValidator {
    private val LITERTLM_MAGIC = byteArrayOf(
        0x4C, // 'L'
        0x49, // 'I'
        0x54, // 'T'
        0x45, // 'E'
        0x52, // 'R'
        0x54, // 'T'
        0x4C, // 'L'
        0x4D  // 'M'
    )

    private val ZIP_MAGIC = byteArrayOf(0x50, 0x4B, 0x03, 0x04)

    fun isValidDownloadUrl(url: String): Boolean {
        val trimmed = url.trim()
        if (trimmed.isBlank()) return false
        val lower = trimmed.lowercase(Locale.ROOT)
        return lower.startsWith("https://") ||
            lower.startsWith("http://127.0.0.1") ||
            lower.startsWith("http://localhost")
    }

    fun isDisallowedErrorContentType(contentType: String?): Boolean {
        if (contentType.isNullOrBlank()) return false
        val lower = contentType.lowercase(Locale.ROOT)
        return lower.startsWith("text/html") ||
            lower.startsWith("text/plain") ||
            lower.startsWith("application/json") ||
            lower.startsWith("application/xml") ||
            lower.startsWith("text/xml")
    }

    fun looksLikeHtmlOrErrorPayload(prefix: ByteArray, length: Int): Boolean {
        val count = length.coerceAtMost(prefix.size)
        if (count <= 0) return false
        val ascii = String(prefix, 0, count, Charsets.UTF_8).trimStart().lowercase(Locale.ROOT)
        return ascii.startsWith("<!doctype") ||
            ascii.startsWith("<html") ||
            ascii.startsWith("<?xml") ||
            ascii.startsWith("{\"error") ||
            ascii.startsWith("{\"detail")
    }

    fun hasValidLiteRtLmHeader(file: File): Boolean {
        if (!file.exists() || !file.isFile || file.length() < 64L) return false
        return runCatching {
            FileInputStream(file).use { fis ->
                val header = ByteArray(16)
                val read = fis.read(header)
                if (read < LITERTLM_MAGIC.size) return false
                for (i in LITERTLM_MAGIC.indices) {
                    if (header[i] != LITERTLM_MAGIC[i]) return false
                }
                true
            }
        }.getOrDefault(false)
    }

    fun hasValidZipHeader(file: File): Boolean {
        if (!file.exists() || !file.isFile || file.length() < 22L) return false
        return runCatching {
            FileInputStream(file).use { fis ->
                val header = ByteArray(4)
                val read = fis.read(header)
                if (read < ZIP_MAGIC.size) return false
                for (i in ZIP_MAGIC.indices) {
                    if (header[i] != ZIP_MAGIC[i]) return false
                }
                true
            }
        }.getOrDefault(false)
    }

    fun extractSha256IfHex(etagOrHash: String?): String? {
        val cleaned = etagOrHash?.trim()?.trim('"')?.removePrefix("W/")?.trim('"') ?: return null
        return if (cleaned.matches(Regex("^[0-9a-fA-F]{64}$"))) cleaned.lowercase(Locale.ROOT) else null
    }
}

object LocalModelCatalog {

    val curatedLlmModels: List<LocalLlmModelSpec> = listOf(
        LocalLlmModelSpec(
            id = "qwen3-0.6b-int4",
            name = "Qwen3 0.6B (Compact INT4)",
            fileName = "Qwen3-0.6B_dynamic_wi4b32_afp32.litertlm",
            downloadUrl = "https://huggingface.co/litert-community/Qwen3-0.6B/resolve/main/Qwen3-0.6B_dynamic_wi4b32_afp32.litertlm",
            expectedSizeBytes = 343_490_560L,
            minRamGb = 3.0,
            quantization = "INT4 (Dynamic block-32)",
            description = "Fastest compact offline model (~328 MB). Ideal for phones with 3–4 GB RAM, everyday Q&A, code help, and battery efficiency.",
            strongLanguages = listOf("English", "Chinese", "Spanish", "French", "German"),
            bestEffortLanguages = listOf("Arabic", "Turkish", "Hindi", "Urdu", "Roman Urdu", "Japanese"),
            sha256 = "bf1aba9ce8d963124407353c6aa4cbf72eba78db21ae133de983eac672ce83e0"
        ),
        LocalLlmModelSpec(
            id = "qwen3-0.6b-int8",
            name = "Qwen3 0.6B (Standard INT8)",
            fileName = "Qwen3-0.6B.litertlm",
            downloadUrl = "https://huggingface.co/litert-community/Qwen3-0.6B/resolve/main/Qwen3-0.6B.litertlm",
            expectedSizeBytes = 613_722_264L,
            minRamGb = 4.0,
            quantization = "INT8 (Higher precision)",
            description = "Balanced on-device model (~585 MB) with sharper reasoning, coding, and instruction following for 4 GB+ RAM devices.",
            strongLanguages = listOf("English", "Chinese", "Spanish", "French", "German", "Arabic", "Turkish"),
            bestEffortLanguages = listOf("Urdu", "Roman Urdu", "Hindi", "Punjabi", "Japanese"),
            sha256 = "c5f39b4191926786c3e6668b62af4d6eb15248dfc7a5348252a9b406f33f2108"
        ),
        LocalLlmModelSpec(
            id = "gemma-4-e2b-it",
            name = "Gemma 4 E2B Instruct",
            fileName = "gemma-4-E2B-it.litertlm",
            downloadUrl = "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/main/gemma-4-E2B-it.litertlm",
            expectedSizeBytes = 2_588_147_712L,
            minRamGb = 6.0,
            quantization = "Mixed 2/4/8-bit LiteRT-LM",
            description = "Flagship offline model (~2.41 GB) for 6–8 GB+ RAM devices with strong multilingual (Urdu, Arabic, Hindi, Punjabi, European) and reasoning quality.",
            strongLanguages = listOf(
                "English", "Urdu", "Roman Urdu", "Arabic", "Hindi",
                "Punjabi", "Spanish", "French", "German", "Turkish", "Chinese", "Japanese"
            ),
            bestEffortLanguages = listOf("Roman Punjabi"),
            sha256 = "181938105e0eefd105961417e8da75903eacda102c4fce9ce90f50b97139a63c"
        )
    )

    val offlineVoiceModels: List<OfflineVoiceModelSpec> = listOf(
        OfflineVoiceModelSpec(
            id = "vosk-en-us",
            languageCode = "en",
            languageName = "English (US)",
            folderName = "vosk-model-small-en-us-0.15",
            zipFileName = "vosk-model-small-en-us-0.15.zip",
            downloadUrl = "https://alphacephei.com/vosk/models/vosk-model-small-en-us-0.15.zip",
            expectedSizeBytes = 41L * 1024L * 1024L,
            note = "Fast offline English speech recognition & wake-word spotting (~41 MB)."
        ),
        OfflineVoiceModelSpec(
            id = "vosk-hi",
            languageCode = "hi",
            languageName = "Hindi (हिन्दी)",
            folderName = "vosk-model-small-hi-0.22",
            zipFileName = "vosk-model-small-hi-0.22.zip",
            downloadUrl = "https://alphacephei.com/vosk/models/vosk-model-small-hi-0.22.zip",
            expectedSizeBytes = 43L * 1024L * 1024L,
            note = "Offline Hindi speech recognition (~43 MB). Also helpful for spoken Hindustani phrasing."
        ),
        OfflineVoiceModelSpec(
            id = "vosk-es",
            languageCode = "es",
            languageName = "Spanish (Español)",
            folderName = "vosk-model-small-es-0.42",
            zipFileName = "vosk-model-small-es-0.42.zip",
            downloadUrl = "https://alphacephei.com/vosk/models/vosk-model-small-es-0.42.zip",
            expectedSizeBytes = 40L * 1024L * 1024L,
            note = "Offline Spanish speech recognition (~40 MB)."
        ),
        OfflineVoiceModelSpec(
            id = "vosk-fr",
            languageCode = "fr",
            languageName = "French (Français)",
            folderName = "vosk-model-small-fr-0.22",
            zipFileName = "vosk-model-small-fr-0.22.zip",
            downloadUrl = "https://alphacephei.com/vosk/models/vosk-model-small-fr-0.22.zip",
            expectedSizeBytes = 41L * 1024L * 1024L,
            note = "Offline French speech recognition (~41 MB)."
        ),
        OfflineVoiceModelSpec(
            id = "vosk-de",
            languageCode = "de",
            languageName = "German (Deutsch)",
            folderName = "vosk-model-small-de-0.15",
            zipFileName = "vosk-model-small-de-0.15.zip",
            downloadUrl = "https://alphacephei.com/vosk/models/vosk-model-small-de-0.15.zip",
            expectedSizeBytes = 45L * 1024L * 1024L,
            note = "Offline German speech recognition (~45 MB)."
        ),
        OfflineVoiceModelSpec(
            id = "vosk-tr",
            languageCode = "tr",
            languageName = "Turkish (Türkçe)",
            folderName = "vosk-model-small-tr-0.3",
            zipFileName = "vosk-model-small-tr-0.3.zip",
            downloadUrl = "https://alphacephei.com/vosk/models/vosk-model-small-tr-0.3.zip",
            expectedSizeBytes = 35L * 1024L * 1024L,
            note = "Offline Turkish speech recognition (~35 MB)."
        ),
        OfflineVoiceModelSpec(
            id = "vosk-zh",
            languageCode = "zh",
            languageName = "Chinese (中文)",
            folderName = "vosk-model-small-cn-0.22",
            zipFileName = "vosk-model-small-cn-0.22.zip",
            downloadUrl = "https://alphacephei.com/vosk/models/vosk-model-small-cn-0.22.zip",
            expectedSizeBytes = 42L * 1024L * 1024L,
            note = "Offline Mandarin Chinese speech recognition (~42 MB)."
        ),
        OfflineVoiceModelSpec(
            id = "vosk-ja",
            languageCode = "ja",
            languageName = "Japanese (日本語)",
            folderName = "vosk-model-small-ja-0.22",
            zipFileName = "vosk-model-small-ja-0.22.zip",
            downloadUrl = "https://alphacephei.com/vosk/models/vosk-model-small-ja-0.22.zip",
            expectedSizeBytes = 48L * 1024L * 1024L,
            note = "Offline Japanese speech recognition (~48 MB)."
        )
    )

    /**
     * Clearly reports which languages have official offline Vosk speech recognition packs
     * vs languages that require Android online speech recognition or text input when offline.
     */
    fun getOfflineSpeechSupportNote(languageCode: String): String {
        val code = languageCode.lowercase()
        val hasPack = offlineVoiceModels.any { it.languageCode == code }
        return if (hasPack) {
            "Offline Vosk speech pack available for download."
        } else {
            when (code) {
                "ur", "pa", "ar" ->
                    "No official small offline Vosk pack exists for this language yet. Use downloaded English/Hindi packs or switch to Online Speech / text input for Urdu, Punjabi & Arabic."
                else ->
                    "Offline speech falls back to your installed English Vosk pack or online SpeechRecognizer when connected."
            }
        }
    }

    fun findLlmById(id: String, customModels: List<LocalLlmModelSpec> = emptyList()): LocalLlmModelSpec? =
        (curatedLlmModels + customModels).firstOrNull { it.id == id }
}
