package com.example.ai.local

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters

/**
 * WorkManager recovery worker triggered by connectivity restoration or device boot
 * to resume interrupted / waiting-for-internet offline model downloads from exact byte offset.
 */
class ModelDownloadRecoveryWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val manager = ModelDownloadManagerRegistry.getOrCreate(applicationContext)
        manager.recoverPendingDownloads(autoResumeWaiting = true)
        return Result.success()
    }

    companion object {
        private const val UNIQUE_WORK_NAME = "myai_model_download_recovery"

        fun scheduleWhenNetworkAvailable(context: Context, wifiOnly: Boolean) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(
                    if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED
                )
                .build()

            val request = OneTimeWorkRequestBuilder<ModelDownloadRecoveryWorker>()
                .setConstraints(constraints)
                .build()

            runCatching {
                WorkManager.getInstance(context.applicationContext)
                    .enqueueUniqueWork(
                        UNIQUE_WORK_NAME,
                        ExistingWorkPolicy.REPLACE,
                        request
                    )
            }
        }

        fun enqueueImmediateRecovery(context: Context) {
            val request = OneTimeWorkRequestBuilder<ModelDownloadRecoveryWorker>().build()
            runCatching {
                WorkManager.getInstance(context.applicationContext)
                    .enqueueUniqueWork(
                        "${UNIQUE_WORK_NAME}_boot",
                        ExistingWorkPolicy.REPLACE,
                        request
                    )
            }
        }
    }
}
