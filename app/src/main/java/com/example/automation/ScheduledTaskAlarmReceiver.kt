package com.example.automation

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.example.data.local.MyAiDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class ScheduledTaskAlarmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val taskId = intent.getStringExtra(EXTRA_TASK_ID) ?: return
        if (intent.action == ACTION_DISMISS_NOTIFICATION) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            nm?.cancel(taskId.hashCode())
            return
        }

        val pendingResult = goAsync()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope.launch {
            try {
                val db = MyAiDatabase.getInstance(context.applicationContext)
                val engine = TaskSchedulerEngine(context.applicationContext, db)
                engine.runTaskById(taskId, fromUserTap = false)
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        const val ACTION_EXECUTE_TASK = "com.example.automation.ACTION_EXECUTE_TASK"
        const val ACTION_DISMISS_NOTIFICATION = "com.example.automation.ACTION_DISMISS_NOTIFICATION"
        const val EXTRA_TASK_ID = "extra_task_id"
    }
}
