package com.example.share

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.core.content.FileProvider
import com.example.BuildConfig
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.zip.ZipFile

data class ApkShareInfo(
    val apkFile: File?,
    val sizeBytes: Long,
    val isSplitApk: Boolean,
    val splitCount: Int,
    val errorMessage: String? = null,
    val exportedFiles: List<File> = emptyList(),
    val packageName: String? = null,
    val versionName: String? = null,
    val hasNativeLibs: Boolean = false,
    val sha256Short: String? = null,
    val zipVerified: Boolean = false,
    val exclusionsNote: String =
        "Chats, memory notes, API/App Check tokens, and offline .litertlm models are excluded for privacy (export offline models separately in Model Manager)."
)

private data class ZipApkInspection(
    val hasManifest: Boolean,
    val hasDex: Boolean,
    val hasResources: Boolean,
    val hasNativeLibs: Boolean
)

/**
 * Exports MY AI's real installed APK (plus all split APKs if installed via an Android App Bundle)
 * using atomic file copies, SHA-256 copy verification, ZIP manifest/dex/resource integrity checks,
 * PackageManager archive inspection, and Android FileProvider + ClipData URI grants.
 */
object ApkShareHelper {

    fun inspectAndPrepareShareApk(context: Context): ApkShareInfo {
        val appInfo = context.applicationInfo
        val sourcePath = appInfo.sourceDir
        if (sourcePath.isNullOrBlank()) {
            return ApkShareInfo(
                apkFile = null,
                sizeBytes = 0L,
                isSplitApk = false,
                splitCount = 0,
                errorMessage = "Installed APK path is unavailable in this environment."
            )
        }

        val sourceFile = File(sourcePath)
        if (!sourceFile.exists() || !sourceFile.isFile || sourceFile.length() == 0L) {
            return ApkShareInfo(
                apkFile = null,
                sizeBytes = 0L,
                isSplitApk = false,
                splitCount = 0,
                errorMessage = "Installed base APK file could not be read."
            )
        }

        val validSplitSources = appInfo.splitSourceDirs
            ?.filter { it.isNotBlank() }
            ?.map { File(it) }
            ?.filter { it.exists() && it.isFile && it.length() > 0L }
            .orEmpty()
        val isSplit = validSplitSources.isNotEmpty()
        val splitCount = validSplitSources.size

        val shareDir = File(context.cacheDir, "apk_share").apply { mkdirs() }
        // Remove stale temp files from interrupted previous exports
        shareDir.listFiles()?.filter { it.name.endsWith(".tmp") }?.forEach { runCatching { it.delete() } }

        val safeVersion = BuildConfig.VERSION_NAME.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val baseDestFile = File(shareDir, "MY_AI_v${safeVersion}.apk")

        val baseCopyRes = copyAndVerifyApk(
            sourceFile = sourceFile,
            destFile = baseDestFile,
            requireDex = true
        )
        if (baseCopyRes.isFailure) {
            return ApkShareInfo(
                apkFile = null,
                sizeBytes = 0L,
                isSplitApk = isSplit,
                splitCount = splitCount,
                errorMessage = baseCopyRes.exceptionOrNull()?.localizedMessage
                    ?: "Base APK failed integrity verification."
            )
        }
        val (baseInspect, baseSha) = baseCopyRes.getOrThrow()

        val exportedList = mutableListOf(baseDestFile)
        var anyNativeLibs = baseInspect.hasNativeLibs
        validSplitSources.forEachIndexed { index, splitSrc ->
            val cleanSplitName = splitSrc.nameWithoutExtension
                .replace(Regex("[^A-Za-z0-9._-]"), "_")
                .ifBlank { "split_$index" }
            val splitDest = File(shareDir, "MY_AI_v${safeVersion}_${index}_$cleanSplitName.apk")
            val splitRes = copyAndVerifyApk(
                sourceFile = splitSrc,
                destFile = splitDest,
                requireDex = false
            )
            if (splitRes.isFailure) {
                return ApkShareInfo(
                    apkFile = null,
                    sizeBytes = 0L,
                    isSplitApk = isSplit,
                    splitCount = splitCount,
                    errorMessage = "Split APK '${splitSrc.name}' failed verification: ${splitRes.exceptionOrNull()?.localizedMessage}"
                )
            }
            val (splitInspect, _) = splitRes.getOrThrow()
            if (splitInspect.hasNativeLibs) anyNativeLibs = true
            exportedList.add(splitDest)
        }

        val archiveInfo = runCatching {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageArchiveInfo(baseDestFile.absolutePath, 0)
        }.getOrNull()

        if (archiveInfo != null &&
            archiveInfo.packageName != null &&
            archiveInfo.packageName != context.packageName
        ) {
            return ApkShareInfo(
                apkFile = null,
                sizeBytes = 0L,
                isSplitApk = isSplit,
                splitCount = splitCount,
                errorMessage = "Exported APK package mismatch (${archiveInfo.packageName} != ${context.packageName})."
            )
        }

        val totalSize = exportedList.sumOf { it.length() }
        val warningNote = if (isSplit) {
            "This install uses Android App Bundle splits (${exportedList.size} APKs total: base + $splitCount split(s)). All ${exportedList.size} APKs will be shared together — install via SAI (Split APKs Installer) on the target phone."
        } else {
            null
        }

        return ApkShareInfo(
            apkFile = baseDestFile,
            sizeBytes = totalSize,
            isSplitApk = isSplit,
            splitCount = splitCount,
            errorMessage = warningNote,
            exportedFiles = exportedList,
            packageName = archiveInfo?.packageName ?: context.packageName,
            versionName = archiveInfo?.versionName ?: BuildConfig.VERSION_NAME,
            hasNativeLibs = anyNativeLibs,
            sha256Short = baseSha.take(12),
            zipVerified = true
        )
    }

    private fun copyAndVerifyApk(
        sourceFile: File,
        destFile: File,
        requireDex: Boolean
    ): Result<Pair<ZipApkInspection, String>> = runCatching {
        val sourceSha = sha256Hex(sourceFile)
        val alreadyValid = destFile.exists() &&
            destFile.length() == sourceFile.length() &&
            sha256Hex(destFile) == sourceSha &&
            inspectApkZip(destFile, requireDex).isSuccess

        if (!alreadyValid) {
            val tmpFile = File(destFile.parentFile, "${destFile.name}.tmp")
            FileInputStream(sourceFile).use { input ->
                FileOutputStream(tmpFile).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var read = input.read(buffer)
                    while (read != -1) {
                        output.write(buffer, 0, read)
                        read = input.read(buffer)
                    }
                    output.flush()
                }
            }
            val copiedSha = sha256Hex(tmpFile)
            if (copiedSha != sourceSha || tmpFile.length() != sourceFile.length()) {
                tmpFile.delete()
                throw IllegalStateException("Copied APK checksum mismatch.")
            }
            if (destFile.exists()) destFile.delete()
            if (!tmpFile.renameTo(destFile)) {
                tmpFile.copyTo(destFile, overwrite = true)
                tmpFile.delete()
            }
        }

        val inspection = inspectApkZip(destFile, requireDex).getOrThrow()
        inspection to sourceSha
    }

    private fun inspectApkZip(file: File, requireDex: Boolean): Result<ZipApkInspection> = runCatching {
        ZipFile(file).use { zip ->
            var hasManifest = false
            var hasDex = false
            var hasResources = false
            var hasNativeLibs = false
            val entries = zip.entries()
            var entryCount = 0
            while (entries.hasMoreElements()) {
                val name = entries.nextElement().name
                entryCount++
                when {
                    name == "AndroidManifest.xml" -> hasManifest = true
                    name.startsWith("classes") && name.endsWith(".dex") -> hasDex = true
                    name == "resources.arsc" || name.startsWith("res/") -> hasResources = true
                    name.startsWith("lib/") && name.endsWith(".so") -> hasNativeLibs = true
                }
            }
            if (entryCount == 0 || !hasManifest) {
                throw IllegalStateException("APK archive '${file.name}' is missing AndroidManifest.xml.")
            }
            if (requireDex && !hasDex) {
                throw IllegalStateException("Base APK '${file.name}' is missing executable DEX bytecode.")
            }
            if (!hasResources && requireDex) {
                throw IllegalStateException("Base APK '${file.name}' is missing compiled resources.")
            }
            ZipApkInspection(
                hasManifest = hasManifest,
                hasDex = hasDex,
                hasResources = hasResources,
                hasNativeLibs = hasNativeLibs
            )
        }
    }

    private fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buf = ByteArray(64 * 1024)
            var read = input.read(buf)
            while (read != -1) {
                digest.update(buf, 0, read)
                read = input.read(buf)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun getShareApkUri(context: Context, apkFile: File): Uri {
        return FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile
        )
    }

    fun buildShareApkIntent(context: Context): Result<Intent> = runCatching {
        val info = inspectAndPrepareShareApk(context)
        val baseFile = info.apkFile
        if (baseFile == null || !info.zipVerified) {
            throw IllegalStateException(info.errorMessage ?: "Verified APK unavailable for sharing.")
        }

        val files = info.exportedFiles.ifEmpty { listOf(baseFile) }
        val uris = ArrayList<Uri>(files.size).apply {
            files.forEach { add(getShareApkUri(context, it)) }
        }

        val clipData = ClipData.newUri(context.contentResolver, files.first().name, uris.first()).apply {
            for (i in 1 until uris.size) {
                addItem(ClipData.Item(uris[i]))
            }
        }

        val sendIntent = if (uris.size > 1) {
            Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                type = "application/vnd.android.package-archive"
                putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
                putExtra(
                    Intent.EXTRA_SUBJECT,
                    "MY AI Android App (v${info.versionName ?: BuildConfig.VERSION_NAME} • Split Bundle)"
                )
                putExtra(
                    Intent.EXTRA_TEXT,
                    "Install MY AI (${uris.size} split APK files). Save all ${uris.size} files in one folder and install together using SAI (Split APKs Installer).\n\n${info.exclusionsNote}"
                )
                this.clipData = clipData
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        } else {
            Intent(Intent.ACTION_SEND).apply {
                type = "application/vnd.android.package-archive"
                putExtra(Intent.EXTRA_STREAM, uris.first())
                putExtra(
                    Intent.EXTRA_SUBJECT,
                    "MY AI Android App (v${info.versionName ?: BuildConfig.VERSION_NAME})"
                )
                putExtra(
                    Intent.EXTRA_TEXT,
                    "Install MY AI (Personal Hybrid Online & Offline AI Assistant).\n\n${info.exclusionsNote}"
                )
                this.clipData = clipData
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }

        Intent.createChooser(sendIntent, "Share MY AI APK").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    fun launchShareApk(context: Context): Result<ApkShareInfo> = runCatching {
        val info = inspectAndPrepareShareApk(context)
        val chooser = buildShareApkIntent(context).getOrThrow()
        context.startActivity(chooser)
        info
    }
}
