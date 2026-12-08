package com.example.ai.local

import com.example.connectivity.ConnectivityStatus
import com.example.connectivity.NetworkTransport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

enum class DownloadStatus(val label: String) {
    NOT_STARTED("Not Started"),
    DOWNLOADING("Downloading"),
    PAUSED("Paused"),
    WAITING_FOR_INTERNET("Waiting for Internet"),
    RESUMING("Resuming"),
    VERIFYING("Verifying"),
    INSTALLING_LOADING("Installing / Loading Model"),
    COMPLETED("Installed"),
    FAILED("Failed"),
    CANCELLED("Cancelled");

    val isActiveTransfer: Boolean
        get() = this == DOWNLOADING || this == RESUMING || this == VERIFYING || this == INSTALLING_LOADING

    val isRecoverable: Boolean
        get() = this == NOT_STARTED || this == DOWNLOADING || this == RESUMING ||
            this == WAITING_FOR_INTERNET || this == PAUSED
}

data class DownloadTaskState(
    val id: String,
    val kind: String = "LLM",
    val title: String,
    val status: DownloadStatus = DownloadStatus.NOT_STARTED,
    val bytesDownloaded: Long = 0L,
    val totalBytes: Long = 0L,
    val speedBytesPerSec: Long = 0L,
    val etaSeconds: Long = -1L,
    val priority: Int = 0,
    val wifiOnly: Boolean = true,
    val supportsRange: Boolean = true,
    val eTag: String? = null,
    val message: String? = null
) {
    val remainingBytes: Long
        get() = if (totalBytes > bytesDownloaded) totalBytes - bytesDownloaded else 0L

    val progressFraction: Float
        get() = if (totalBytes > 0L) (bytesDownloaded.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else 0f

    val percentage: Int
        get() = (progressFraction * 100f).toInt().coerceIn(0, 100)
}

sealed interface DownloadControlSignal {
    data object Pause : DownloadControlSignal
    data object WaitForInternet : DownloadControlSignal
    data object Cancel : DownloadControlSignal
}

data class RangeHeaderParseResult(
    val startByte: Long,
    val endByte: Long,
    val totalBytes: Long?
)

/**
 * Pure HTTP Range + 206 Partial Content + ETag + SHA-256 resumable downloader.
 * Preserves `.part` files on Pause, Waiting for Internet, app shutdown, or network drops.
 */
class ResumableDownloadEngine(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(25, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()
) {
    companion object {
        private const val BUFFER_SIZE = 64 * 1024
        private const val MAX_TRANSIENT_RETRIES = 5
        private const val MAX_RANGE_RESETS = 2
        private val RETRY_BACKOFF_MS = longArrayOf(1_000L, 2_000L, 4_000L, 8_000L, 12_000L)

        private fun headerAcrossRedirects(response: Response, name: String): String? {
            var cur: Response? = response
            while (cur != null) {
                val value = cur.header(name)?.takeIf { it.isNotBlank() }
                if (value != null) return value
                cur = cur.priorResponse
            }
            return null
        }

        private fun normalizeValidator(value: String?): String? {
            return value?.trim()?.takeIf { it.isNotBlank() }
        }

        fun parseContentRange(header: String?): RangeHeaderParseResult? {
            if (header.isNullOrBlank()) return null
            // Example: "bytes 1024-2047/4096" or "bytes 1024-2047/*"
            val regex = Regex("^\\s*bytes\\s+(\\d+)-(\\d+)/(\\d+|\\*)\\s*$", RegexOption.IGNORE_CASE)
            val match = regex.matchEntire(header) ?: return null
            val start = match.groupValues[1].toLongOrNull() ?: return null
            val end = match.groupValues[2].toLongOrNull() ?: return null
            val total = match.groupValues[3].toLongOrNull()
            if (end < start) return null
            return RangeHeaderParseResult(startByte = start, endByte = end, totalBytes = total)
        }

        fun parseTotalFrom416ContentRange(header: String?): Long? {
            if (header.isNullOrBlank()) return null
            val regex = Regex("^\\s*bytes\\s+\\*/(\\d+)\\s*$", RegexOption.IGNORE_CASE)
            return regex.matchEntire(header)?.groupValues?.getOrNull(1)?.toLongOrNull()
        }

        fun computeSha256(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            FileInputStream(file).use { fis ->
                val buf = ByteArray(64 * 1024)
                var read = fis.read(buf)
                while (read != -1) {
                    digest.update(buf, 0, read)
                    read = fis.read(buf)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }

        fun isNetworkPermitted(status: ConnectivityStatus, wifiOnly: Boolean): Boolean {
            if (!status.isOnline) return false
            if (wifiOnly && status.transport == NetworkTransport.CELLULAR) return false
            return true
        }

        fun formatSpeed(bytesPerSec: Long): String {
            return when {
                bytesPerSec <= 0L -> "0 B/s"
                bytesPerSec < 1_024L -> "$bytesPerSec B/s"
                bytesPerSec < 1_024L * 1_024L -> "${"%.1f".format(bytesPerSec / 1_024.0)} KB/s"
                else -> "${"%.2f".format(bytesPerSec / (1_024.0 * 1_024.0))} MB/s"
            }
        }

        fun formatEta(etaSeconds: Long): String {
            if (etaSeconds < 0L) return "Calculating…"
            val hours = etaSeconds / 3_600L
            val mins = (etaSeconds % 3_600L) / 60L
            val secs = etaSeconds % 60L
            return when {
                hours > 0L -> "${hours}h ${mins}m"
                mins > 0L -> "${mins}m ${secs}s"
                else -> "${secs}s"
            }
        }
    }

    data class TransferResult(
        val bytesDownloaded: Long,
        val totalBytes: Long,
        val eTag: String?,
        val lastModified: String?,
        val supportsRange: Boolean,
        val serverContentLength: Long? = null
    )

    class PausedByControlException(val signal: DownloadControlSignal) : CancellationException("Download paused/interrupted: $signal")

    suspend fun downloadWithResume(
        url: String,
        partFile: File,
        expectedBytes: Long,
        savedETag: String?,
        savedLastModified: String?,
        wifiOnly: Boolean,
        networkProvider: () -> ConnectivityStatus,
        controlSignalProvider: () -> DownloadControlSignal?,
        onProgress: suspend (
            status: DownloadStatus,
            bytesDownloaded: Long,
            totalBytes: Long,
            speedBytesPerSec: Long,
            etaSeconds: Long,
            eTag: String?,
            lastModified: String?,
            supportsRange: Boolean,
            message: String
        ) -> Unit
    ): TransferResult {
        if (!LocalModelFormatValidator.isValidDownloadUrl(url)) {
            throw IllegalArgumentException("Blocked unsafe or empty model download URL.")
        }
        val parentDir = partFile.parentFile ?: File(".")
        parentDir.mkdirs()

        var retryCount = 0
        var rangeResetCount = 0
        var activeETag = normalizeValidator(savedETag)
        var activeLastModified = normalizeValidator(savedLastModified)
        var lastKnownHttpETag: String? = activeETag

        while (true) {
            controlSignalProvider()?.let { signal ->
                throw PausedByControlException(signal)
            }
            val net = networkProvider()
            if (!isNetworkPermitted(net, wifiOnly)) {
                throw PausedByControlException(DownloadControlSignal.WaitForInternet)
            }

            val existingOffsetRaw = if (partFile.exists()) partFile.length() else 0L
            // Guard against corrupted oversized .part before issuing invalid Range
            val existingOffset = if (expectedBytes > 0L && existingOffsetRaw > expectedBytes) {
                rangeResetCount++
                if (rangeResetCount > MAX_RANGE_RESETS) {
                    throw IllegalStateException(
                        "Partial download size ($existingOffsetRaw B) exceeded expected file size ($expectedBytes B)."
                    )
                }
                partFile.delete()
                0L
            } else {
                existingOffsetRaw
            }

            // If exact expected size is already on disk, allow final range/verification check or return directly if no server recheck needed
            val initialRemaining = (expectedBytes - existingOffset).coerceAtLeast(0L)
            DeviceHardwareEvaluator.checkFreeStorageForDownload(parentDir, initialRemaining)?.let { spaceErr ->
                throw IOException(spaceErr)
            }

            val isResuming = existingOffset > 0L
            onProgress(
                if (isResuming) DownloadStatus.RESUMING else DownloadStatus.DOWNLOADING,
                existingOffset,
                expectedBytes.coerceAtLeast(existingOffset),
                0L,
                -1L,
                activeETag,
                activeLastModified,
                true,
                if (isResuming) "Resuming from byte $existingOffset…" else "Connecting…"
            )

            val reqBuilder = Request.Builder().url(url)
            if (isResuming) {
                reqBuilder.header("Range", "bytes=$existingOffset-")
                val ifRangeCandidate = lastKnownHttpETag ?: activeETag
                if (!ifRangeCandidate.isNullOrBlank() && !ifRangeCandidate.startsWith("W/", ignoreCase = true)) {
                    reqBuilder.header("If-Range", ifRangeCandidate)
                } else if (!activeLastModified.isNullOrBlank()) {
                    reqBuilder.header("If-Range", activeLastModified)
                }
            }

            try {
                client.newCall(reqBuilder.build()).execute().use { response ->
                    val code = response.code
                    val contentType = response.header("Content-Type")
                    if (LocalModelFormatValidator.isDisallowedErrorContentType(contentType)) {
                        throw IllegalStateException(
                            "Server returned '$contentType' instead of a binary model file. The download link may require login or returned an error page."
                        )
                    }

                    // HuggingFace redirects emit X-Linked-ETag (canonical LFS SHA-256) on the 302 and
                    // a CDN-specific ETag (Xet hash) on the edge 200/206. Track canonical identity separately
                    // from edge ETag so CDN mirror switches do not wipe valid `.part` progress.
                    val linkedOriginETag = normalizeValidator(headerAcrossRedirects(response, "X-Linked-ETag"))
                    val edgeETag = normalizeValidator(response.header("ETag"))
                    val canonicalETag = linkedOriginETag ?: edgeETag ?: activeETag
                    if (edgeETag != null) {
                        lastKnownHttpETag = edgeETag
                    }
                    val respLastMod = normalizeValidator(
                        response.header("Last-Modified") ?: headerAcrossRedirects(response, "Last-Modified")
                    ) ?: activeLastModified
                    val acceptRanges = response.header("Accept-Ranges")?.equals("bytes", ignoreCase = true) == true
                    val linkedTotalSize = headerAcrossRedirects(response, "X-Linked-Size")
                        ?.toLongOrNull()
                        ?.takeIf { it > 0L }

                    when {
                        code == 206 -> {
                            val parsedRange = parseContentRange(response.header("Content-Range"))
                            val eTagChanged = !activeETag.isNullOrBlank() &&
                                !canonicalETag.isNullOrBlank() &&
                                activeETag != canonicalETag
                            val lastModifiedChanged = (activeETag.isNullOrBlank() || canonicalETag.isNullOrBlank()) &&
                                !activeLastModified.isNullOrBlank() &&
                                !respLastMod.isNullOrBlank() &&
                                activeLastModified != respLastMod

                            if (parsedRange == null || parsedRange.startByte != existingOffset || eTagChanged || lastModifiedChanged) {
                                rangeResetCount++
                                if (rangeResetCount > MAX_RANGE_RESETS) {
                                    throw IllegalStateException(
                                        "Server repeatedly returned an invalid Range/ETag/Last-Modified during resume; aborting cleanly."
                                    )
                                }
                                // Server returned mismatched range or file changed on server: safely restart from 0
                                if (partFile.exists()) partFile.delete()
                                activeETag = canonicalETag
                                activeLastModified = respLastMod
                                retryCount = 0
                                continue
                            }

                            val rangeSliceLen = (parsedRange.endByte - parsedRange.startByte) + 1L
                            val bodyContentLen = response.body?.contentLength()?.takeIf { it > 0L }
                            if (bodyContentLen != null && bodyContentLen != rangeSliceLen) {
                                throw IOException(
                                    "Inconsistent HTTP 206 Content-Length ($bodyContentLen B) vs Content-Range slice ($rangeSliceLen B)."
                                )
                            }

                            val total = parsedRange.totalBytes
                                ?: linkedTotalSize
                                ?: expectedBytes.takeIf { it > 0L }
                                ?: (existingOffset + rangeSliceLen)

                            if (total > 0L && expectedBytes > 0L && total != expectedBytes) {
                                // Authoritative server size differs from stale expected metadata? Keep larger authoritative total unless huge mismatch
                                if (parsedRange.totalBytes != null && linkedTotalSize != null && parsedRange.totalBytes != linkedTotalSize) {
                                    throw IOException("Server reported conflicting total size ($total B vs $linkedTotalSize B).")
                                }
                            }

                            val remainingToTransfer = (total - existingOffset).coerceAtLeast(0L)
                            DeviceHardwareEvaluator.checkFreeStorageForDownload(parentDir, remainingToTransfer)?.let { spaceErr ->
                                throw IOException(spaceErr)
                            }

                            activeETag = canonicalETag
                            activeLastModified = respLastMod

                            streamResponseBody(
                                response = response,
                                partFile = partFile,
                                startOffset = existingOffset,
                                totalBytes = total,
                                eTag = activeETag,
                                lastModified = activeLastModified,
                                supportsRange = true,
                                wifiOnly = wifiOnly,
                                networkProvider = networkProvider,
                                controlSignalProvider = controlSignalProvider,
                                onProgress = onProgress
                            )

                            val bytesNow = if (partFile.exists()) partFile.length() else 0L
                            val expectedEndOfThisRange = (parsedRange.endByte + 1L).coerceAtLeast(existingOffset)
                            val targetFullBytes = parsedRange.totalBytes ?: linkedTotalSize ?: expectedBytes.takeIf { it > 0L } ?: total

                            if (bytesNow < expectedEndOfThisRange || (targetFullBytes > 0L && bytesNow < targetFullBytes)) {
                                // Stream terminated early (or server sent a partial byte chunk): resume safely via Range!
                                if (bytesNow > existingOffset) {
                                    retryCount = 0
                                    continue
                                } else {
                                    throw IOException("Resumed stream ended at $bytesNow/$targetFullBytes bytes with no progress.")
                                }
                            }
                            if (targetFullBytes > 0L && bytesNow > targetFullBytes) {
                                throw IllegalStateException(
                                    "Downloaded file grew larger than expected ($bytesNow B > $targetFullBytes B)."
                                )
                            }

                            return TransferResult(
                                bytesDownloaded = bytesNow,
                                totalBytes = targetFullBytes.coerceAtLeast(bytesNow),
                                eTag = activeETag,
                                lastModified = activeLastModified,
                                supportsRange = true,
                                serverContentLength = targetFullBytes.takeIf { it > 0L }
                            )
                        }

                        code == 200 -> {
                            // Server sent full content (either offset == 0 or server ignored Range / If-Range failed)
                            val responseLen = response.body?.contentLength()?.takeIf { it > 0L }
                            val bodyLen = responseLen ?: linkedTotalSize ?: expectedBytes
                            DeviceHardwareEvaluator.checkFreeStorageForDownload(parentDir, bodyLen)?.let { spaceErr ->
                                throw IOException(spaceErr)
                            }
                            val serverSupportsRange = acceptRanges
                            if (existingOffset > 0L && partFile.exists()) {
                                // Safe restart from 0 because server returned 200 instead of 206 (never append duplicate bytes)
                                partFile.delete()
                            }
                            activeETag = canonicalETag
                            activeLastModified = respLastMod

                            streamResponseBody(
                                response = response,
                                partFile = partFile,
                                startOffset = 0L,
                                totalBytes = bodyLen,
                                eTag = activeETag,
                                lastModified = activeLastModified,
                                supportsRange = serverSupportsRange,
                                wifiOnly = wifiOnly,
                                networkProvider = networkProvider,
                                controlSignalProvider = controlSignalProvider,
                                onProgress = onProgress
                            )

                            val bytesNow = if (partFile.exists()) partFile.length() else 0L
                            val authoritativeTotal = maxOf(linkedTotalSize ?: 0L, expectedBytes.coerceAtLeast(0L))
                            val strictExpected = maxOf(responseLen ?: 0L, authoritativeTotal)
                            if (strictExpected > 0L && bytesNow < strictExpected) {
                                if (bytesNow > 0L && (serverSupportsRange || authoritativeTotal > bytesNow)) {
                                    // Connection or truncated CDN body ended early; resume from exact offset via 206!
                                    retryCount = 0
                                    continue
                                } else {
                                    throw IOException(
                                        "Transfer ended prematurely at $bytesNow/$strictExpected bytes (server truncated response)."
                                    )
                                }
                            }
                            if (strictExpected > 0L && bytesNow > strictExpected) {
                                throw IllegalStateException(
                                    "Downloaded file grew larger than expected ($bytesNow B > $strictExpected B)."
                                )
                            }

                            return TransferResult(
                                bytesDownloaded = bytesNow,
                                totalBytes = bodyLen.coerceAtLeast(bytesNow),
                                eTag = activeETag,
                                lastModified = activeLastModified,
                                supportsRange = serverSupportsRange,
                                serverContentLength = strictExpected.takeIf { it > 0L }
                            )
                        }

                        code == 416 -> {
                            val totalFromHeader = parseTotalFrom416ContentRange(response.header("Content-Range"))
                            if (totalFromHeader != null && existingOffset == totalFromHeader && totalFromHeader > 0L) {
                                return TransferResult(
                                    bytesDownloaded = existingOffset,
                                    totalBytes = totalFromHeader,
                                    eTag = canonicalETag,
                                    lastModified = respLastMod,
                                    supportsRange = true,
                                    serverContentLength = totalFromHeader
                                )
                            }
                            if (partFile.exists()) partFile.delete()
                            activeETag = null
                            activeLastModified = null
                            lastKnownHttpETag = null
                            retryCount++
                            if (retryCount > MAX_TRANSIENT_RETRIES) {
                                throw IllegalStateException("HTTP 416 Range Not Satisfiable (existing offset=$existingOffset, server total=$totalFromHeader)")
                            }
                            continue
                        }

                        code == 412 -> {
                            rangeResetCount++
                            if (rangeResetCount > MAX_RANGE_RESETS) {
                                throw IllegalStateException("HTTP 412 Precondition Failed repeatedly while resuming.")
                            }
                            // Precondition failed / ETag or Last-Modified mismatch -> restart cleanly from 0
                            if (partFile.exists()) partFile.delete()
                            activeETag = null
                            activeLastModified = null
                            lastKnownHttpETag = null
                            retryCount = 0
                            continue
                        }

                        code == 429 || code in 500..599 -> {
                            throw IOException("HTTP $code: ${response.message}")
                        }

                        else -> {
                            throw IllegalStateException("HTTP $code: ${response.message} (url=$url)")
                        }
                    }
                }
            } catch (e: PausedByControlException) {
                throw e
            } catch (e: CancellationException) {
                if (!currentCoroutineContext().isActive) {
                    throw e
                }
                throw e
            } catch (e: IOException) {
                val currentNet = networkProvider()
                if (!isNetworkPermitted(currentNet, wifiOnly)) {
                    throw PausedByControlException(DownloadControlSignal.WaitForInternet)
                }
                if (retryCount < MAX_TRANSIENT_RETRIES) {
                    val waitMs = RETRY_BACKOFF_MS[retryCount.coerceAtMost(RETRY_BACKOFF_MS.lastIndex)]
                    retryCount++
                    val bytesNow = if (partFile.exists()) partFile.length() else 0L
                    onProgress(
                        DownloadStatus.RESUMING,
                        bytesNow,
                        expectedBytes.coerceAtLeast(bytesNow),
                        0L,
                        -1L,
                        activeETag,
                        activeLastModified,
                        true,
                        "Connection interrupted (${e.javaClass.simpleName}) — retrying (${retryCount}/$MAX_TRANSIENT_RETRIES)…"
                    )
                    delay(waitMs)
                    continue
                }
                throw e
            }
        }
    }

    private suspend fun streamResponseBody(
        response: Response,
        partFile: File,
        startOffset: Long,
        totalBytes: Long,
        eTag: String?,
        lastModified: String?,
        supportsRange: Boolean,
        wifiOnly: Boolean,
        networkProvider: () -> ConnectivityStatus,
        controlSignalProvider: () -> DownloadControlSignal?,
        onProgress: suspend (
            status: DownloadStatus,
            bytesDownloaded: Long,
            totalBytes: Long,
            speedBytesPerSec: Long,
            etaSeconds: Long,
            eTag: String?,
            lastModified: String?,
            supportsRange: Boolean,
            message: String
        ) -> Unit
    ) {
        val body = response.body ?: throw IOException("Empty response body")
        val append = startOffset > 0L
        var downloaded = startOffset
        var windowBytes = 0L
        var windowStartMs = System.currentTimeMillis()
        var lastEmitMs = windowStartMs
        var smoothedSpeed = 0L
        var checkedFirstChunk = false

        onProgress(
            DownloadStatus.DOWNLOADING,
            downloaded,
            totalBytes.coerceAtLeast(downloaded),
            0L,
            -1L,
            eTag,
            lastModified,
            supportsRange,
            if (append) "Resuming transfer…" else "Downloading…"
        )

        body.byteStream().use { input ->
            FileOutputStream(partFile, append).use { output ->
                val buffer = ByteArray(BUFFER_SIZE)
                var read = input.read(buffer)
                while (read != -1) {
                    if (!currentCoroutineContext().isActive) {
                        output.flush()
                        throw CancellationException("Download job cancelled")
                    }
                    if (!checkedFirstChunk) {
                        checkedFirstChunk = true
                        if (LocalModelFormatValidator.looksLikeHtmlOrErrorPayload(buffer, read)) {
                            output.close()
                            if (!append) {
                                partFile.delete()
                                throw IllegalStateException(
                                    "Server returned HTML/error content instead of a binary model file."
                                )
                            } else {
                                // Do not append HTML into valid partial bytes and do not wipe prior progress
                                throw IOException(
                                    "Server returned HTML/error content while resuming; previous bytes preserved."
                                )
                            }
                        }
                    }
                    controlSignalProvider()?.let { signal ->
                        output.flush()
                        throw PausedByControlException(signal)
                    }
                    if (!isNetworkPermitted(networkProvider(), wifiOnly)) {
                        output.flush()
                        throw PausedByControlException(DownloadControlSignal.WaitForInternet)
                    }

                    output.write(buffer, 0, read)
                    downloaded += read
                    windowBytes += read

                    val now = System.currentTimeMillis()
                    val elapsedWindowMs = now - windowStartMs
                    if (elapsedWindowMs >= 500L) {
                        val instantSpeed = (windowBytes * 1000L) / elapsedWindowMs.coerceAtLeast(1L)
                        smoothedSpeed = if (smoothedSpeed == 0L) instantSpeed
                        else ((smoothedSpeed * 6L + instantSpeed * 4L) / 10L)
                        windowBytes = 0L
                        windowStartMs = now
                    }

                    if (now - lastEmitMs >= 300L) {
                        lastEmitMs = now
                        output.flush()
                        val remaining = (totalBytes - downloaded).coerceAtLeast(0L)
                        val eta = if (smoothedSpeed > 0L && totalBytes > 0L) remaining / smoothedSpeed else -1L
                        onProgress(
                            DownloadStatus.DOWNLOADING,
                            downloaded,
                            totalBytes.coerceAtLeast(downloaded),
                            smoothedSpeed,
                            eta,
                            eTag,
                            lastModified,
                            supportsRange,
                            "Downloading (${formatSpeed(smoothedSpeed)})"
                        )
                    }

                    read = input.read(buffer)
                }
                output.flush()
            }
        }
    }
}
