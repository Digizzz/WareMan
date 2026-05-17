package com.aberbaijan.wareman

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * Riceve il broadcast dell'AlarmManager quando uno schedule è pronto per l'esecuzione.
 * goAsync() mantiene il processo vivo mentre la missione viene avviata in background.
 */
class MissionAlarmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != MissionScheduler.ACTION_MISSION_ALARM) return

        val scheduleId = intent.getStringExtra(MissionScheduler.EXTRA_SCHEDULE_ID) ?: run {
            Log.w("MissionAlarmReceiver", "Ricevuto allarme senza schedule_id")
            return
        }

        val pendingResult = goAsync()
        Thread {
            try {
                MissionScheduler.onAlarmFired(scheduleId)
            } finally {
                pendingResult.finish()
            }
        }.apply {
            name = "alarm-mission-$scheduleId"
            isDaemon = true
            start()
        }
    }
}
