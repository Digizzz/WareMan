package com.aberbaijan.wareman

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.SurfaceView
import android.widget.Button
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.aberbaijan.wareman.dji.DroneController
import java.net.Inet4Address
import java.net.NetworkInterface

class MainActivity : AppCompatActivity() {

    private lateinit var tvConnectionBadge: TextView
    private lateinit var tvFlightMode: TextView
    private lateinit var tvBattery: TextView
    private lateinit var tvGps: TextView
    private lateinit var tvLat: TextView
    private lateinit var tvLon: TextView
    private lateinit var tvAlt: TextView
    private lateinit var tvPitch: TextView
    private lateinit var tvRoll: TextView
    private lateinit var tvYaw: TextView
    private lateinit var tvVelX: TextView
    private lateinit var tvVelY: TextView
    private lateinit var tvVelZ: TextView
    private lateinit var tvProductType: TextView
    private lateinit var tvIsFlying: TextView
    private lateinit var tvSdkStatus: TextView
    private lateinit var tvDeviceIp: TextView

    // Camera card
    private lateinit var svCameraPreview: SurfaceView
    private lateinit var tvRecordingStatus: TextView
    private lateinit var gimbalJoystick: GimbalJoystickView
    private lateinit var tvGimbalPitch: TextView

    private val mainHandler = Handler(Looper.getMainLooper())
    private lateinit var droneController: DroneController
    private var localApiServer: LocalApiServer? = null

    // ── Gimbal velocity loop ──────────────────────────────────────────────────
    @Volatile private var gimbalPitchVel = 0f
    @Volatile private var gimbalYawVel   = 0f
    @Volatile private var gimbalLoopActive = false
    private val gimbalVelocityRunnable = object : Runnable {
        override fun run() {
            if (!gimbalLoopActive) return
            val p = gimbalPitchVel.toDouble() * GIMBAL_MAX_DEG_PER_SEC
            val y = gimbalYawVel.toDouble()   * GIMBAL_MAX_DEG_PER_SEC
            Thread { droneController.setGimbalVelocity(p, y) {} }.start()
            mainHandler.postDelayed(this, GIMBAL_INTERVAL_MS)
        }
    }

    companion object {
        private const val GIMBAL_MAX_DEG_PER_SEC = 30.0
        private const val GIMBAL_INTERVAL_MS      = 100L
    }

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            if (hasAllRequiredPermissions()) {
                attemptRegistration()
                refreshTelemetry()
            }
        }

    private val telemetryTicker = object : Runnable {
        override fun run() {
            refreshTelemetry()
            mainHandler.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        droneController = DroneController(this)
        DjiInitializer.droneController = droneController
        (application as WareManApp).droneController = droneController

        tvConnectionBadge = findViewById(R.id.tvConnectionBadge)
        tvFlightMode = findViewById(R.id.tvFlightMode)
        tvBattery = findViewById(R.id.tvBattery)
        tvGps = findViewById(R.id.tvGps)
        tvLat = findViewById(R.id.tvLat)
        tvLon = findViewById(R.id.tvLon)
        tvAlt = findViewById(R.id.tvAlt)
        tvPitch = findViewById(R.id.tvPitch)
        tvRoll = findViewById(R.id.tvRoll)
        tvYaw = findViewById(R.id.tvYaw)
        tvVelX = findViewById(R.id.tvVelX)
        tvVelY = findViewById(R.id.tvVelY)
        tvVelZ = findViewById(R.id.tvVelZ)
        tvProductType = findViewById(R.id.tvProductType)
        tvIsFlying = findViewById(R.id.tvIsFlying)
        tvSdkStatus = findViewById(R.id.tvSdkStatus)
        tvDeviceIp = findViewById(R.id.tvDeviceIp)

        // Camera card
        svCameraPreview = findViewById(R.id.svCameraPreview)
        tvRecordingStatus = findViewById(R.id.tvRecordingStatus)
        gimbalJoystick = findViewById(R.id.gimbalJoystick)
        tvGimbalPitch = findViewById(R.id.tvGimbalPitch)

        droneController.attachSurfaceAutoBinding(svCameraPreview) { msg ->
            Log.d("MainActivity", msg)
        }

        gimbalJoystick.onVelocity = { pitch, yaw ->
            gimbalPitchVel = pitch
            gimbalYawVel   = yaw
            if (!gimbalLoopActive) {
                gimbalLoopActive = true
                mainHandler.post(gimbalVelocityRunnable)
            }
        }
        gimbalJoystick.onStop = {
            gimbalLoopActive = false
            mainHandler.removeCallbacks(gimbalVelocityRunnable)
            gimbalPitchVel = 0f
            gimbalYawVel   = 0f
            Thread { droneController.setGimbalVelocity(0.0, 0.0) {} }.start()
        }

        // I bottoni WIDE/IR cambiano solo la preview locale sull'RC;
        // lo stream RTSP (e la dashboard React) rimane indipendente.
        findViewById<Button>(R.id.btnCameraWide).setOnClickListener {
            Thread {
                droneController.switchLocalPreviewCamera(
                    dji.sdk.keyvalue.value.common.ComponentIndexType.LEFT_OR_MAIN,
                    svCameraPreview
                ) { msg -> Log.d("MainActivity", msg) }
            }.start()
        }
        findViewById<Button>(R.id.btnCameraIr).setOnClickListener {
            Thread {
                droneController.switchLocalPreviewCamera(
                    dji.sdk.keyvalue.value.common.ComponentIndexType.RIGHT,
                    svCameraPreview
                ) { msg -> Log.d("MainActivity", msg) }
            }.start()
        }

        requestNeededPermissions()

        // Server HTTP/WS: singleton per processo — avviato solo la prima volta
        val app = application as WareManApp
        if (app.localApiServer == null) {
            app.localApiServer = LocalApiServer(port = 8080, droneController = droneController)
            app.localApiServer?.start()
        }
        localApiServer = app.localApiServer
        tvDeviceIp.text = getLocalIpAddress()
    }

    override fun onStart() {
        super.onStart()
        if (hasAllRequiredPermissions()) attemptRegistration()
        mainHandler.post(telemetryTicker)
    }

    override fun onStop() {
        super.onStop()
        mainHandler.removeCallbacks(telemetryTicker)
        mainHandler.removeCallbacks(gimbalVelocityRunnable)
        gimbalLoopActive = false
        droneController.unbindLiveVideo()
        droneController.unregisterMissionListeners()
    }

    override fun onDestroy() {
        super.onDestroy()
        // Ferma il server e rilascia la porta prima che il processo muoia
        (application as? WareManApp)?.localApiServer?.stop()
        (application as? WareManApp)?.localApiServer = null
    }

    private fun requestNeededPermissions() {
        val toRequest = requiredPermissions().filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (toRequest.isNotEmpty()) {
            permissionLauncher.launch(toRequest.toTypedArray())
        } else {
            attemptRegistration()
        }
    }

    private fun requiredPermissions(): List<String> {
        val permissions = mutableListOf(
            Manifest.permission.INTERNET,
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.READ_PHONE_STATE
        )
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.Q) {
            permissions.add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            permissions.add(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            permissions.add(Manifest.permission.BLUETOOTH_CONNECT)
            permissions.add(Manifest.permission.BLUETOOTH_SCAN)
        } else {
            permissions.add(Manifest.permission.BLUETOOTH)
            permissions.add(Manifest.permission.BLUETOOTH_ADMIN)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            permissions.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        return permissions
    }

    private fun hasAllRequiredPermissions(): Boolean =
        requiredPermissions().all {
            ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
        }

    private fun attemptRegistration() {
        val app = application as? WareManApp ?: return
        app.initSdkIfNeeded()
        app.registerAppIfPossible()
    }

    private fun refreshTelemetry() {
        val t = droneController.readTelemetry()

        updateConnectionBadge(t.connected)

        tvFlightMode.text = t.flightMode ?: "—"
        tvBattery.text = if (t.batteryPercent != null) "${t.batteryPercent}%" else "—"
        tvBattery.setTextColor(
            when {
                t.batteryPercent == null -> Color.parseColor("#E0E0E0")
                t.batteryPercent!! < 20  -> Color.parseColor("#FF3B30")
                t.batteryPercent!! < 50  -> Color.parseColor("#FF9500")
                else                     -> Color.parseColor("#39FF14")
            }
        )
        tvGps.text = if (t.gpsSatellites != null) "${t.gpsSatellites} sat" else "—"
        tvLat.text = t.latitude?.let  { String.format("%.5f", it) } ?: "—"
        tvLon.text = t.longitude?.let { String.format("%.5f", it) } ?: "—"
        tvAlt.text = t.altitude?.let  { String.format("%.1f", it) } ?: "—"
        tvPitch.text = t.pitch?.let   { String.format("%.1f°", it) } ?: "—"
        tvRoll.text  = t.roll?.let    { String.format("%.1f°", it) } ?: "—"
        tvYaw.text   = t.yaw?.let     { String.format("%.1f°", it) } ?: "—"
        tvVelX.text  = t.velocityX?.let { String.format("%.2f", it) } ?: "—"
        tvVelY.text  = t.velocityY?.let { String.format("%.2f", it) } ?: "—"
        tvVelZ.text  = t.velocityZ?.let { String.format("%.2f", it) } ?: "—"
        tvProductType.text = t.productType
        tvIsFlying.text = if (t.isFlying) "SÌ" else "NO"
        tvIsFlying.setTextColor(
            if (t.isFlying) Color.parseColor("#39FF14") else Color.parseColor("#E0E0E0")
        )
        tvSdkStatus.text = if (t.registered) "OK" else "—"
        tvSdkStatus.setTextColor(
            if (t.registered) Color.parseColor("#39FF14") else Color.parseColor("#6B6B6B")
        )
        tvDeviceIp.text = getLocalIpAddress()

        // Stato recording
        val isRec = droneController.missionRecordingActive
        tvRecordingStatus.text = if (isRec) "● REC" else "● STOP"
        tvRecordingStatus.setTextColor(
            if (isRec) Color.parseColor("#FF3B30") else Color.parseColor("#6B6B6B")
        )

        // Mostra angolo pitch reale del gimbal (solo quando il joystick non è attivo)
        if (!gimbalJoystick.isTracking) {
            val pitch = droneController.getCurrentGimbalPitch()
            if (pitch != null) tvGimbalPitch.text = "${pitch.toInt()}°"
        }
    }

    private fun updateConnectionBadge(connected: Boolean) {
        tvConnectionBadge.text = if (connected) "● ONLINE" else "● OFFLINE"
        tvConnectionBadge.setTextColor(
            if (connected) Color.parseColor("#39FF14") else Color.parseColor("#FF3B30")
        )
    }

    private fun getLocalIpAddress(): String {
        try {
            for (iface in NetworkInterface.getNetworkInterfaces()) {
                if (!iface.isUp || iface.isLoopback) continue
                for (addr in iface.inetAddresses) {
                    if (!addr.isLoopbackAddress && addr is Inet4Address)
                        return addr.hostAddress ?: continue
                }
            }
        } catch (_: Exception) {}
        return "127.0.0.1"
    }
}