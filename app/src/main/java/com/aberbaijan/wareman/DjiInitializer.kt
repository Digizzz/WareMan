package com.aberbaijan.wareman

import android.content.Context
import android.util.Log
import com.aberbaijan.wareman.dji.DroneController
import com.cySdkyc.clx.Helper
import dji.v5.common.error.IDJIError
import dji.v5.common.register.DJISDKInitEvent
import dji.v5.manager.SDKManager
import dji.v5.manager.interfaces.SDKManagerCallback

object DjiInitializer {
    private const val TAG = "DJI_SDK"

    // Riferimento al DroneController da notificare quando il SDK è pronto
    var droneController: DroneController? = null

    fun init(context: Context) {
        Helper.install(context as android.app.Application)
        SDKManager.getInstance().init(context, object : SDKManagerCallback {
            override fun onInitProcess(event: DJISDKInitEvent, totalProcess: Int) {
                Log.d(TAG, "Init: $event $totalProcess")
                if (event == DJISDKInitEvent.INITIALIZE_COMPLETE) {
                    SDKManager.getInstance().registerApp()
                }
            }
            override fun onRegisterSuccess() {
                Log.d(TAG, "Register OK")
                // SDK pronto: registra i listener missione e tenta rebind camera
                droneController?.registerMissionListeners()
                droneController?.rebindCamera()
            }
            override fun onRegisterFailure(error: IDJIError) { Log.e(TAG, "Register FAIL: ${error.description()}") }
            override fun onProductConnect(productId: Int) {
                Log.d(TAG, "ProductConnect: $productId")
                // Drone collegato: la camera stream è ora disponibile, rebind la preview
                droneController?.rebindCamera()
            }
            override fun onProductDisconnect(productId: Int) {
                Log.d(TAG, "ProductDisconnect: $productId")
            }
            override fun onProductChanged(productId: Int) {}
            override fun onDatabaseDownloadProgress(current: Long, total: Long) {}
        })
    }

    fun registerIfPossible(): Boolean {
        val manager = SDKManager.getInstance()
        if (manager.isRegistered) return true
        manager.registerApp()
        return true
    }
}