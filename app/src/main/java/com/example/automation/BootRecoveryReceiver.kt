package com.example.automation

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.example.ai.local.ModelDownloadRecoveryWorker
import com.example.data.local.MyAiDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class BootRecoveryReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) {
            return
        }

        val pendingResult = goAsync()
        val appContext = context.applicationContext
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope.launch {
            try {
                val db = MyAiDatabase.getInstance(appContext)
                TaskSchedulerEngine(appContext, db).rescheduleAllPending()
                ModelDownloadRecoveryWorker.enqueueImmediateRecovery(appContext)
            } finally {
                pendingResult.finish()
            }
        }
    }
}
