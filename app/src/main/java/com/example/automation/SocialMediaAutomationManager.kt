package com.example.automation

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.net.toUri
import com.example.actions.AppCatalogResolver
import com.example.actions.AppInstallState
import com.example.data.local.MyAiDatabase
import com.example.data.local.SocialPostTaskDao
import com.example.data.local.SocialPostTaskEntity
import com.example.data.local.TaskExecutionLogDao
import com.example.data.local.TaskExecutionLogEntity
import kotlinx.coroutines.flow.Flow
import java.util.UUID

enum class SocialPlatform(
    val displayName: String,
    val primaryPackages: List<String>,
    val limitationNote: String
) {
    TIKTOK(
        displayName = "TikTok",
        primaryPackages = listOf("com.zhiliaoapp.musically", "com.ss.android.ugc.trill"),
        limitationNote = "TikTok requires your account session & final tap inside the TikTok upload editor; MY AI prepares your photo or video, copies caption text, and opens TikTok's share/upload flow on confirmation."
    ),
    INSTAGRAM(
        displayName = "Instagram",
        primaryPackages = listOf("com.instagram.android"),
        limitationNote = "Instagram restricts silent third-party background uploads; MY AI opens Instagram Reels/Feed/Photo composer with your selected media and copies your caption to clipboard."
    ),
    FACEBOOK(
        displayName = "Facebook",
        primaryPackages = listOf("com.facebook.katana"),
        limitationNote = "Facebook requires final user confirmation inside the Facebook post composer; MY AI opens Facebook's photo/video composer with your caption ready to paste."
    ),
    YOUTUBE(
        displayName = "YouTube",
        primaryPackages = listOf("com.google.android.youtube"),
        limitationNote = "YouTube app accepts ACTION_SEND video/Shorts uploads with title/description prefilled, requiring your final tap on Next/Upload inside YouTube."
    )
}

/**
 * Manages authorized, user-confirmed Social Media photo and video upload workflows for TikTok,
 * Instagram, Facebook, and YouTube using Android's zero-permission Photo Picker (`PickVisualMedia`)
 * URI and real `ACTION_SEND` media MIME upload Intents.
 */
class SocialMediaAutomationManager(
    context: Context,
    private val socialPostTaskDao: SocialPostTaskDao,
    private val logDao: TaskExecutionLogDao,
    private val schedulerEngine: TaskSchedulerEngine
) {
    constructor(context: Context, database: MyAiDatabase, schedulerEngine: TaskSchedulerEngine) : this(
        context = context,
        socialPostTaskDao = database.socialPostTaskDao(),
        logDao = database.taskExecutionLogDao(),
        schedulerEngine = schedulerEngine
    )

    private val appContext = context.applicationContext

    val socialTasks: Flow<List<SocialPostTaskEntity>> = socialPostTaskDao.observeAll()

    fun checkPlatformInstalled(platform: SocialPlatform): AppInstallState {
        val pm = appContext.packageManager
        for (pkg in platform.primaryPackages) {
            val state = AppCatalogResolver.getPackageInstallState(pm, pkg)
            if (state != AppInstallState.NOT_INSTALLED) return state
        }
        return AppInstallState.NOT_INSTALLED
    }

    suspend fun createSocialTask(
        platform: SocialPlatform,
        videoUriString: String,
        videoDisplayName: String,
        title: String,
        caption: String,
        description: String,
        scheduledAtMillis: Long?,
        mediaMimeType: String = "video/*"
    ): SocialPostTaskEntity {
        val now = System.currentTimeMillis()
        val id = UUID.randomUUID().toString()
        val isFuture = scheduledAtMillis != null && scheduledAtMillis > now + 5_000L
        val targetTime = scheduledAtMillis ?: now
        val hasMedia = videoUriString.isNotBlank()
        val initialStatus = when {
            isFuture -> "SCHEDULED"
            hasMedia -> "AWAITING_CONFIRMATION"
            else -> "AWAITING_MEDIA"
        }

        val entity = SocialPostTaskEntity(
            id = id,
            platform = platform.name,
            videoUriString = videoUriString,
            videoDisplayName = videoDisplayName.ifBlank { if (hasMedia) "Selected Media" else "Media Needed" },
            title = title.trim(),
            caption = caption.trim(),
            description = description.trim(),
            scheduledAtMillis = targetTime,
            status = initialStatus,
            platformLimitationNote = platform.limitationNote,
            externalDetail = "MIME:${mediaMimeType.ifBlank { "video/*" }}",
            createdAtMillis = now,
            updatedAtMillis = now
        )
        socialPostTaskDao.upsert(entity)
        logDao.insert(
            TaskExecutionLogEntity(
                taskId = id,
                taskType = "SOCIAL_${platform.name}",
                title = "${platform.displayName}: ${entity.title.ifBlank { entity.videoDisplayName }}",
                status = entity.status,
                detail = when {
                    isFuture -> "Scheduled user-confirmed upload"
                    !hasMedia -> "Waiting for photo/video selection"
                    else -> "Ready for user-confirmed handoff"
                },
                timestampMillis = now
            )
        )
        if (isFuture) {
            schedulerEngine.scheduleSocialHandoffTask(
                socialTaskId = id,
                platformLabel = platform.displayName,
                videoTitle = entity.title.ifBlank { entity.videoDisplayName },
                triggerAtMillis = targetTime
            )
        }
        return entity
    }

    suspend fun attachMediaToTask(
        taskId: String,
        mediaUriString: String,
        mediaDisplayName: String,
        mediaMimeType: String = "video/*"
    ): SocialPostTaskEntity? {
        val existing = socialPostTaskDao.getById(taskId) ?: return null
        val now = System.currentTimeMillis()
        val keepScheduled = existing.status == "SCHEDULED" && existing.scheduledAtMillis > now + 5_000L
        val updated = existing.copy(
            videoUriString = mediaUriString,
            videoDisplayName = mediaDisplayName.ifBlank { "Selected Media" },
            status = if (keepScheduled) "SCHEDULED" else "AWAITING_CONFIRMATION",
            externalDetail = "MIME:${mediaMimeType.ifBlank { "video/*" }}",
            updatedAtMillis = now
        )
        socialPostTaskDao.upsert(updated)
        logDao.insert(
            TaskExecutionLogEntity(
                taskId = taskId,
                taskType = "SOCIAL_${updated.platform}",
                title = "${updated.platform}: ${updated.title.ifBlank { updated.videoDisplayName }}",
                status = updated.status,
                detail = "Attached media (${updated.videoDisplayName})",
                timestampMillis = now
            )
        )
        return updated
    }

    suspend fun launchConfirmedComposer(taskId: String): Result<String> = runCatching {
        val task = socialPostTaskDao.getById(taskId)
            ?: throw IllegalStateException("Social upload task not found.")
        val platform = SocialPlatform.valueOf(task.platform)
        if (task.videoUriString.isBlank()) {
            throw IllegalStateException("Please attach a photo or video first before opening ${platform.displayName}.")
        }
        val uri = task.videoUriString.toUri()
        val resolvedMimeType = resolveMediaMimeType(uri, task)

        val combinedText = listOf(task.title, task.caption, task.description)
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinct()
            .joinToString("\n\n")

        if (combinedText.isNotBlank()) {
            val clipboard = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            clipboard?.setPrimaryClip(ClipData.newPlainText("MY AI Social Caption", combinedText))
        }

        val installedPkg = platform.primaryPackages.firstOrNull { pkg ->
            AppCatalogResolver.getPackageInstallState(appContext.packageManager, pkg) == AppInstallState.INSTALLED
        }

        val baseSendIntent = Intent(Intent.ACTION_SEND).apply {
            type = resolvedMimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            if (task.title.isNotBlank()) putExtra(Intent.EXTRA_SUBJECT, task.title)
            if (combinedText.isNotBlank()) putExtra(Intent.EXTRA_TEXT, combinedText)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (installedPkg != null) {
                setPackage(installedPkg)
            }
        }

        val mediaWord = if (resolvedMimeType.startsWith("image/")) "photo" else "video"
        val launchIntent = if (installedPkg != null &&
            baseSendIntent.resolveActivity(appContext.packageManager) != null
        ) {
            baseSendIntent.apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
        } else {
            baseSendIntent.setPackage(null)
            Intent.createChooser(baseSendIntent, "Share $mediaWord to ${platform.displayName}").apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }

        appContext.startActivity(launchIntent)
        val now = System.currentTimeMillis()
        val detail = if (installedPkg != null) {
            "Opened ${platform.displayName} $mediaWord composer (caption copied to clipboard)."
        } else {
            "${platform.displayName} package not resolved directly; opened Android $mediaWord upload chooser."
        }
        socialPostTaskDao.upsert(
            task.copy(
                status = "LAUNCHED",
                externalDetail = detail,
                updatedAtMillis = now
            )
        )
        logDao.insert(
            TaskExecutionLogEntity(
                taskId = task.id,
                taskType = "SOCIAL_${platform.name}",
                title = "${platform.displayName}: ${task.title.ifBlank { task.videoDisplayName }}",
                status = "LAUNCHED",
                detail = detail,
                timestampMillis = now
            )
        )
        detail
    }

    private fun resolveMediaMimeType(uri: Uri, task: SocialPostTaskEntity): String {
        val resolverMime = runCatching { appContext.contentResolver.getType(uri) }.getOrNull()
        if (!resolverMime.isNullOrBlank()) return resolverMime

        val detailMime = task.externalDetail.orEmpty()
        if (detailMime.contains("image/", ignoreCase = true)) return "image/*"
        if (detailMime.contains("video/", ignoreCase = true)) return "video/*"

        val nameLower = (task.videoDisplayName + " " + task.videoUriString).lowercase()
        return if (nameLower.endsWith(".jpg") || nameLower.endsWith(".jpeg") ||
            nameLower.endsWith(".png") || nameLower.endsWith(".webp") || nameLower.endsWith(".heic")
        ) {
            "image/*"
        } else {
            "video/*"
        }
    }

    suspend fun cancelSocialTask(taskId: String) {
        val task = socialPostTaskDao.getById(taskId) ?: return
        schedulerEngine.cancelTask("social_$taskId")
        val now = System.currentTimeMillis()
        socialPostTaskDao.upsert(task.copy(status = "CANCELLED", updatedAtMillis = now))
        logDao.insert(
            TaskExecutionLogEntity(
                taskId = taskId,
                taskType = "SOCIAL_${task.platform}",
                title = "${task.platform}: ${task.title.ifBlank { task.videoDisplayName }}",
                status = "CANCELLED",
                detail = "Social upload cancelled",
                timestampMillis = now
            )
        )
    }

    suspend fun deleteSocialTask(taskId: String) {
        schedulerEngine.deleteTask("social_$taskId")
        socialPostTaskDao.deleteById(taskId)
    }
}
