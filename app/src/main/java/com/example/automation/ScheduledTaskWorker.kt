package com.example.automation

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.example.data.local.MyAiDatabase

class ScheduledTaskWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val taskId = inputData.getString(ScheduledTaskAlarmReceiver.EXTRA_TASK_ID) ?: return Result.success()
        val db = MyAiDatabase.getInstance(applicationContext)
        val task = db.scheduledTaskDao().getById(taskId) ?: return Result.success()

        // Avoid double-running if AlarmManager already completed or re-scheduled it into the future
        val now = System.currentTimeMillis()
        if (task.status != "PENDING" || task.triggerAtMillis > now + 3_000L) {
            return Result.success()
        }

        val engine = TaskSchedulerEngine(applicationContext, db)
        engine.runTaskById(taskId, fromUserTap = false)
        return Result.success()
    }
}
