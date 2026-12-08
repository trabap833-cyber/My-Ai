package com.example.automation

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.example.data.local.MyAiDatabase

/**
 * WorkManager worker that executes queued autonomous tasks once device constraints
 * (such as internet connectivity restoration) are satisfied.
 */
class AutonomousTaskWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val taskId = inputData.getString(EXTRA_TASK_ID)
        val db = MyAiDatabase.getInstance(applicationContext)
        val executor = AutonomousTaskExecutor(applicationContext, db)
        return if (!taskId.isNullOrBlank()) {
            val outcome = executor.executeStoredTaskById(taskId, fromUserTap = false)
            if (outcome.status == AutonomousExecutionStatus.PENDING) {
                Result.retry()
            } else {
                Result.success()
            }
        } else {
            executor.retryWaitingInternetTasks()
            Result.success()
        }
    }

    companion object {
        const val EXTRA_TASK_ID = "extra_autonomous_task_id"
    }
}
