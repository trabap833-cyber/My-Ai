package com.example.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Xml
import android.media.ExifInterface
import com.example.data.AttachmentKind
import com.example.data.PendingAttachment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Locale
import java.util.UUID
import java.util.zip.ZipInputStream

object AttachmentProcessor {

    private const val MAX_BINARY_BYTES = 18L * 1024L * 1024L // Keep safely under Gemini 20MB inline limit
    private const val MAX_INLINE_IMAGE_BYTES = 15L * 1024L * 1024L
    private const val MAX_TEXT_FILE_BYTES = 5L * 1024L * 1024L
    private const val MAX_EXTRACTED_CHARS = 80_000
    private const val MAX_IMAGE_DIMENSION = 2048

    private val supportedImageMimeTypes = setOf(
        "image/jpeg",
        "image/jpg",
        "image/png",
        "image/webp"
    )

    private val textExtensions = setOf(
        "txt", "md", "markdown", "csv", "json", "xml", "html", "htm",
        "kt", "kts", "java", "py", "js", "ts", "tsx", "jsx", "css",
        "yaml", "yml", "sql", "sh", "log", "rtf"
    )

    suspend fun processImageUri(
        context: Context,
        uri: Uri,
        fallbackName: String = "image.jpg"
    ): Result<PendingAttachment> = withContext(Dispatchers.IO) {
        runCatching {
            val resolver = context.contentResolver
            val (name, size) = queryDisplayNameAndSize(context, uri, fallbackName)
            val declaredMime = resolver.getType(uri)?.lowercase(Locale.ROOT)

            if (size > MAX_BINARY_BYTES) {
                throw IllegalArgumentException("Image '$name' exceeds 18 MB limit.")
            }

            val rawBytes = resolver.openInputStream(uri)?.use { it.readBytes() }
                ?: throw IllegalStateException("Unable to read selected image.")

            if (rawBytes.isEmpty()) {
                throw IllegalArgumentException("Selected image '$name' is empty (0 bytes).")
            }
            if (rawBytes.size.toLong() > MAX_BINARY_BYTES) {
                throw IllegalArgumentException("Image '$name' exceeds 18 MB limit (${formatFileSize(rawBytes.size.toLong())}).")
            }

            val processed = prepareBitmapForVision(
                rawBytes = rawBytes,
                declaredMime = declaredMime,
                fileName = name
            )

            Result.success(
                PendingAttachment(
                    id = UUID.randomUUID().toString(),
                    displayName = name,
                    mimeType = processed.second,
                    sizeBytes = rawBytes.size.toLong(),
                    kind = AttachmentKind.IMAGE,
                    previewUri = uri,
                    bitmap = processed.first
                )
            )
        }.getOrElse { Result.failure(it) }
    }

    internal fun detectImageMimeFromMagicBytes(bytes: ByteArray): String? {
        if (bytes.size >= 3 &&
            bytes[0] == 0xFF.toByte() &&
            bytes[1] == 0xD8.toByte() &&
            bytes[2] == 0xFF.toByte()
        ) {
            return "image/jpeg"
        }
        if (bytes.size >= 8 &&
            bytes[0] == 0x89.toByte() &&
            bytes[1] == 0x50.toByte() &&
            bytes[2] == 0x4E.toByte() &&
            bytes[3] == 0x47.toByte()
        ) {
            return "image/png"
        }
        if (bytes.size >= 12 &&
            bytes[0] == 'R'.code.toByte() &&
            bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() &&
            bytes[3] == 'F'.code.toByte() &&
            bytes[8] == 'W'.code.toByte() &&
            bytes[9] == 'E'.code.toByte() &&
            bytes[10] == 'B'.code.toByte() &&
            bytes[11] == 'P'.code.toByte()
        ) {
            return "image/webp"
        }
        return null
    }

    internal fun prepareBitmapForVision(
        rawBytes: ByteArray,
        declaredMime: String?,
        fileName: String
    ): Pair<Bitmap, String> {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, bounds)
        val magicMime = detectImageMimeFromMagicBytes(rawBytes)
        val decodedMime = magicMime ?: bounds.outMimeType?.lowercase(Locale.ROOT)
        if (decodedMime.isNullOrBlank() || (bounds.outWidth > 0 && bounds.outHeight <= 0)) {
            throw IllegalArgumentException("Invalid or corrupted image '$fileName'. Supported formats: JPG, JPEG, PNG, WEBP.")
        }
        val normalizedMime = if (decodedMime == "image/jpg") "image/jpeg" else decodedMime
        if (normalizedMime !in supportedImageMimeTypes) {
            val ext = fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
            val extAllowed = ext in setOf("jpg", "jpeg", "png", "webp") && declaredMime in supportedImageMimeTypes
            if (!extAllowed) {
                throw IllegalArgumentException(
                    "Unsupported image format ($decodedMime) for '$fileName'. Supported formats: JPG, JPEG, PNG, WEBP."
                )
            }
        }

        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = if (bounds.outWidth > 0 && bounds.outHeight > 0) {
                calculateInSampleSize(bounds, MAX_IMAGE_DIMENSION, MAX_IMAGE_DIMENSION)
            } else 1
            inJustDecodeBounds = false
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, decodeOpts)
            ?.takeIf { it.width > 0 && it.height > 0 }
            ?: throw IllegalArgumentException("Invalid or corrupted image '$fileName'. Unable to decode image pixels.")

        val rotated = rotateBitmapIfNeeded(rawBytes, decoded)
        val flattened = flattenAlphaOnWhiteIfNeeded(rotated)
        val encoded = ensureInlinePayloadBudget(flattened)
        return encoded to normalizedMime
    }

    internal fun flattenAlphaOnWhiteIfNeeded(bitmap: Bitmap): Bitmap {
        if (!bitmap.hasAlpha()) return bitmap
        val result = Bitmap.createBitmap(bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(result)
        canvas.drawColor(Color.WHITE)
        canvas.drawBitmap(bitmap, 0f, 0f, null)
        return result
    }

    private fun ensureInlinePayloadBudget(bitmap: Bitmap): Bitmap {
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out)
        if (out.size().toLong() <= MAX_INLINE_IMAGE_BYTES) return bitmap

        // Scale proportionally if extremely dense image still compresses above budget
        val ratio = kotlin.math.sqrt(MAX_INLINE_IMAGE_BYTES.toDouble() / out.size().toDouble()).coerceIn(0.4, 0.9)
        val targetW = (bitmap.width * ratio).toInt().coerceAtLeast(320)
        val targetH = (bitmap.height * ratio).toInt().coerceAtLeast(320)
        return Bitmap.createScaledBitmap(bitmap, targetW, targetH, true)
    }

    suspend fun processDocumentUri(
        context: Context,
        uri: Uri
    ): Result<PendingAttachment> = withContext(Dispatchers.IO) {
        runCatching {
            val resolver = context.contentResolver
            val (name, reportedSize) = queryDisplayNameAndSize(context, uri, "document")
            val mimeType = resolver.getType(uri).orEmpty().lowercase()
            val ext = name.substringAfterLast('.', "").lowercase()

            when {
                mimeType.startsWith("image/") || ext in setOf("jpg", "jpeg", "png", "webp", "gif") -> {
                    return@withContext processImageUri(context, uri, name)
                }

                mimeType == "application/pdf" || ext == "pdf" -> {
                    if (reportedSize > MAX_BINARY_BYTES) {
                        throw IllegalArgumentException("PDF '$name' is too large (max 18 MB).")
                    }
                    val bytes = resolver.openInputStream(uri)?.use { it.readBytes() }
                        ?: throw IllegalStateException("Unable to read PDF file.")
                    if (bytes.isEmpty()) {
                        throw IllegalArgumentException("PDF file '$name' is empty.")
                    }
                    if (bytes.size > MAX_BINARY_BYTES) {
                        throw IllegalArgumentException("PDF '$name' exceeds 18 MB limit.")
                    }
                    PendingAttachment(
                        id = UUID.randomUUID().toString(),
                        displayName = name,
                        mimeType = "application/pdf",
                        sizeBytes = bytes.size.toLong(),
                        kind = AttachmentKind.PDF,
                        previewUri = uri,
                        pdfBytes = bytes
                    )
                }

                mimeType.contains("wordprocessingml") || ext == "docx" -> {
                    if (reportedSize > MAX_TEXT_FILE_BYTES) {
                        throw IllegalArgumentException("DOCX '$name' exceeds 5 MB limit.")
                    }
                    val bytes = resolver.openInputStream(uri)?.use { it.readBytes() }
                        ?: throw IllegalStateException("Unable to read DOCX file.")
                    val text = extractDocxText(bytes).take(MAX_EXTRACTED_CHARS)
                    if (text.isBlank()) {
                        throw IllegalArgumentException("No readable text found in '$name'.")
                    }
                    PendingAttachment(
                        id = UUID.randomUUID().toString(),
                        displayName = name,
                        mimeType = "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                        sizeBytes = bytes.size.toLong(),
                        kind = AttachmentKind.DOCUMENT,
                        previewUri = uri,
                        extractedText = text
                    )
                }

                mimeType.startsWith("text/") || ext in textExtensions || mimeType == "application/json" -> {
                    if (reportedSize > MAX_TEXT_FILE_BYTES) {
                        throw IllegalArgumentException("File '$name' exceeds 5 MB limit.")
                    }
                    val bytes = resolver.openInputStream(uri)?.use { it.readBytes() }
                        ?: throw IllegalStateException("Unable to read '$name'.")
                    val text = bytes.toString(Charsets.UTF_8).take(MAX_EXTRACTED_CHARS)
                    if (text.isBlank()) {
                        throw IllegalArgumentException("File '$name' is empty.")
                    }
                    PendingAttachment(
                        id = UUID.randomUUID().toString(),
                        displayName = name,
                        mimeType = mimeType.ifBlank { "text/plain" },
                        sizeBytes = bytes.size.toLong(),
                        kind = AttachmentKind.DOCUMENT,
                        previewUri = uri,
                        extractedText = text
                    )
                }

                else -> {
                    throw IllegalArgumentException(
                        "Unsupported file type ($name). Supported: PDF, DOCX, TXT, MD, CSV, JSON, Code, and Images."
                    )
                }
            }
        }
    }

    fun createTempCameraFile(context: Context): File {
        val dir = File(context.cacheDir, "camera").apply { mkdirs() }
        return File(dir, "capture_${System.currentTimeMillis()}.jpg")
    }

    fun formatFileSize(bytes: Long): String {
        if (bytes < 1024) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024) return "${"%.1f".format(kb)} KB"
        val mb = kb / 1024.0
        return "${"%.1f".format(mb)} MB"
    }

    private fun queryDisplayNameAndSize(
        context: Context,
        uri: Uri,
        fallbackName: String
    ): Pair<String, Long> {
        var name = fallbackName
        var size = 0L
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
            if (cursor.moveToFirst()) {
                if (nameIdx >= 0) {
                    cursor.getString(nameIdx)?.takeIf { it.isNotBlank() }?.let { name = it }
                }
                if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                    size = cursor.getLong(sizeIdx)
                }
            }
        }
        return name to size
    }

    private fun extractDocxText(docxBytes: ByteArray): String {
        val sb = StringBuilder()
        ZipInputStream(docxBytes.inputStream()).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                if (entry.name == "word/document.xml") {
                    val xmlBytes = ByteArrayOutputStream().apply {
                        val buffer = ByteArray(4096)
                        var read = zip.read(buffer)
                        while (read != -1) {
                            write(buffer, 0, read)
                            read = zip.read(buffer)
                        }
                    }.toByteArray()

                    val parser = Xml.newPullParser()
                    parser.setInput(xmlBytes.inputStream(), "UTF-8")
                    var eventType = parser.eventType
                    while (eventType != XmlPullParser.END_DOCUMENT) {
                        when (eventType) {
                            XmlPullParser.START_TAG -> {
                                if (parser.name == "t" || parser.name.endsWith(":t")) {
                                    sb.append(parser.nextText())
                                } else if (parser.name == "tab" || parser.name.endsWith(":tab")) {
                                    sb.append('\t')
                                }
                            }
                            XmlPullParser.END_TAG -> {
                                if (parser.name == "p" || parser.name.endsWith(":p")) {
                                    sb.append('\n')
                                }
                            }
                        }
                        eventType = parser.next()
                    }
                    break
                }
                zip.closeEntry()
                entry = zip.nextEntry
            }
        }
        return sb.toString().trim()
    }

    // Bitmap decoding handled via prepareBitmapForVision above.

    private fun calculateInSampleSize(
        options: BitmapFactory.Options,
        reqWidth: Int,
        reqHeight: Int
    ): Int {
        val (height, width) = options.outHeight to options.outWidth
        var inSampleSize = 1
        if (height > reqHeight || width > reqWidth) {
            val halfHeight = height / 2
            val halfWidth = width / 2
            while (halfHeight / inSampleSize >= reqHeight && halfWidth / inSampleSize >= reqWidth) {
                inSampleSize *= 2
            }
        }
        return inSampleSize
    }

    private fun rotateBitmapIfNeeded(bytes: ByteArray, bitmap: Bitmap): Bitmap {
        return try {
            val exif = ExifInterface(bytes.inputStream())
            val orientation = exif.getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL
            )
            val degrees = when (orientation) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                else -> 0f
            }
            if (degrees == 0f) bitmap
            else {
                val matrix = Matrix().apply { postRotate(degrees) }
                Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
            }
        } catch (_: Exception) {
            bitmap
        }
    }
}
