package com.aberbaijan.wareman

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * Ri-registra gli allarmi dopo un riavvio del dispositivo.
 * Gli allarmi dell'AlarmManager vengono cancellati ad ogni reboot:
 * questo receiver li ripristina non appena il sistema è pronto.
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        Log.d("BootReceiver", "Boot completato — ripristino schedule missioni")
        // MissionScheduler.init() ri-registra tutti gli allarmi attivi
        MissionScheduler.init(context)
    }
}
