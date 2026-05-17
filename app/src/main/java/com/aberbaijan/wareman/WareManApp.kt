package com.aberbaijan.wareman

import android.content.Context
import android.util.Log
import androidx.multidex.MultiDex
import androidx.multidex.MultiDexApplication
import com.aberbaijan.wareman.dji.DroneController
import com.cySdkyc.clx.Helper

class WareManApp : MultiDexApplication() {

    /** Impostato da MainActivity dopo la creazione del DroneController. */
    var droneController: DroneController? = null

    /** Server HTTP/WS — singleton per processo, avviato da MainActivity la prima volta. */
    var localApiServer: LocalApiServer? = null

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        MultiDex.install(this)
        Helper.install(this)
    }

    override fun onCreate() {
        super.onCreate()
        installBindExceptionHandler()
        DjiInitializer.init(this)
        MissionScheduler.init(this)
    }

    /**
     * Intercetta le BindException non gestite che Ktor propaga su DefaultDispatcher
     * quando la porta 8080 è già occupata (es. reinstallazione APK a caldo).
     * Tutte le altre eccezioni vengono reindirizzate all'handler di default (crash normale).
     */
    private fun installBindExceptionHandler() {
        val defaultHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            val root = generateSequence(throwable, Throwable::cause).lastOrNull()
            if (root is java.net.BindException) {
                Log.w(TAG, "Porta server già in uso, app continua senza API server: ${root.message}")
            } else {
                defaultHandler?.uncaughtException(thread, throwable)
            }
        }
    }

    companion object {
        private const val TAG = "WareManApp"
    }

    fun initSdkIfNeeded() {
        DjiInitializer.init(this)
    }

    fun registerAppIfPossible(): Boolean {
        return DjiInitializer.registerIfPossible()
    }
}