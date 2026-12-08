package com.example.ai.local

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.core.graphics.createBitmap
import com.example.data.AttachmentKind
import com.example.data.PendingAttachment
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.label.ImageLabeling
import com.google.mlkit.vision.label.defaults.ImageLabelerOptions
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Fully offline, on-device attachment analysis using:
 * - ML Kit Text Recognition (OCR on photos, screenshots, camera captures, and PDF pages)
 * - ML Kit Image Labeling (offline visual object/scene labeling)
 * - Android PdfRenderer (offline PDF page rasterization)
 * - Already extracted text for DOCX, TXT, MD, CSV, JSON, and code files
 */
object OfflineDocumentAndVisionAnalyzer {

    private const val MAX_PDF_PAGES_OFFLINE = 6
    private const val MAX_CONTEXT_CHARS = 12_000

    suspend fun buildOfflinePromptWithAttachments(
        context: Context,
        userPrompt: String,
        attachments: List<PendingAttachment>
    ): String = withContext(Dispatchers.IO) {
        if (attachments.isEmpty()) return@withContext userPrompt.trim()

        val contexts = attachments.map { attachment ->
            when (attachment.kind) {
                AttachmentKind.IMAGE -> {
                    val ocr = attachment.bitmap?.let { extractBitmapText(it) }.orEmpty()
                    val labels = attachment.bitmap?.let { extractImageLabels(it) }.orEmpty()
                    formatAttachmentSection(
                        name = attachment.displayName,
                        kindLabel = "Offline Image Analysis",
                        extractedText = ocr,
                        visualLabels = labels
                    )
                }
                AttachmentKind.PDF -> {
                    val bytes = attachment.pdfBytes
                    val pdfText = if (bytes != null && bytes.isNotEmpty()) {
                        extractPdfTextViaRendererAndOcr(context, bytes)
                    } else ""
                    formatAttachmentSection(
                        name = attachment.displayName,
                        kindLabel = "Offline PDF OCR Analysis",
                        extractedText = pdfText,
                        visualLabels = emptyList()
                    )
                }
                AttachmentKind.DOCUMENT -> {
                    formatAttachmentSection(
                        name = attachment.displayName,
                        kindLabel = "Offline Document Content",
                        extractedText = attachment.extractedText.orEmpty(),
                        visualLabels = emptyList()
                    )
                }
            }
        }

        combinePromptAndAttachmentContexts(userPrompt, contexts)
    }

    internal fun formatAttachmentSection(
        name: String,
        kindLabel: String,
        extractedText: String,
        visualLabels: List<String>
    ): String = buildString {
        append("[${kindLabel}: $name]\n")
        if (visualLabels.isNotEmpty()) {
            append("Detected visual elements: ").append(visualLabels.joinToString(", ")).append('\n')
        }
        if (extractedText.isNotBlank()) {
            append("Extracted text:\n").append(extractedText.trim().take(MAX_CONTEXT_CHARS))
        } else if (visualLabels.isEmpty()) {
            append("No readable text or visual labels could be extracted offline from this attachment.")
        }
        append("\n[End of $name]")
    }

    internal fun combinePromptAndAttachmentContexts(
        userPrompt: String,
        attachmentSections: List<String>
    ): String {
        val base = userPrompt.trim().ifBlank {
            "Analyze the extracted offline file/image information below and provide a clear summary and helpful answer."
        }
        if (attachmentSections.isEmpty()) return base
        return buildString {
            append(base)
            append("\n\n")
            append(attachmentSections.joinToString("\n\n").take(MAX_CONTEXT_CHARS))
        }
    }

    private suspend fun extractBitmapText(bitmap: Bitmap): String {
        return runCatching {
            val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
            val image = InputImage.fromBitmap(bitmap, 0)
            val result = recognizer.process(image).await()
            result.text.trim()
        }.getOrDefault("")
    }

    private suspend fun extractImageLabels(bitmap: Bitmap): List<String> {
        return runCatching {
            val labeler = ImageLabeling.getClient(
                ImageLabelerOptions.Builder()
                    .setConfidenceThreshold(0.55f)
                    .build()
            )
            val image = InputImage.fromBitmap(bitmap, 0)
            val labels = labeler.process(image).await()
            labels.sortedByDescending { it.confidence }
                .take(8)
                .map { "${it.text} (${(it.confidence * 100).toInt()}%)" }
        }.getOrDefault(emptyList())
    }

    private suspend fun extractPdfTextViaRendererAndOcr(context: Context, pdfBytes: ByteArray): String {
        val tempFile = File(context.cacheDir, "offline_pdf_${System.nanoTime()}.pdf")
        return try {
            tempFile.writeBytes(pdfBytes)
            val sb = StringBuilder()
            ParcelFileDescriptor.open(tempFile, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { renderer ->
                    val pagesToRead = renderer.pageCount.coerceAtMost(MAX_PDF_PAGES_OFFLINE)
                    for (index in 0 until pagesToRead) {
                        renderer.openPage(index).use { page ->
                            val scale = 2
                            val width = (page.width * scale).coerceIn(480, 1800)
                            val height = (page.height * scale).coerceIn(480, 2400)
                            val bmp = createBitmap(width, height)
                            try {
                                bmp.eraseColor(Color.WHITE)
                                page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                val pageText = extractBitmapText(bmp)
                                if (pageText.isNotBlank()) {
                                    sb.append("--- Page ${index + 1} ---\n").append(pageText).append("\n")
                                }
                            } finally {
                                bmp.recycle()
                            }
                        }
                    }
                    if (renderer.pageCount > MAX_PDF_PAGES_OFFLINE) {
                        sb.append("\n[Note: Analyzed first $MAX_PDF_PAGES_OFFLINE of ${renderer.pageCount} PDF pages offline]")
                    }
                }
            }
            sb.toString().trim()
        } catch (_: Throwable) {
            ""
        } finally {
            runCatching { tempFile.delete() }
        }
    }
}
