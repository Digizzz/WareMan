package com.aberbaijan.wareman.dji

import android.content.Context
import android.os.Environment
import android.util.Log
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import dji.sdk.keyvalue.key.BatteryKey
import dji.sdk.keyvalue.key.CameraKey
import dji.sdk.keyvalue.key.DJIKey
import dji.sdk.keyvalue.key.FlightControllerKey
import dji.sdk.keyvalue.key.KeyTools
import dji.sdk.keyvalue.key.ProductKey
import dji.sdk.keyvalue.value.camera.CameraVideoStreamSourceType
import dji.sdk.keyvalue.value.common.ComponentIndexType
import dji.sdk.keyvalue.value.common.LocationCoordinate2D
import dji.v5.common.callback.CommonCallbacks
import dji.v5.common.error.IDJIError
import dji.v5.manager.KeyManager
import dji.v5.manager.SDKManager
import dji.v5.manager.aircraft.simulator.InitializationSettings
import dji.v5.manager.aircraft.simulator.SimulatorManager
import java.io.File
import java.lang.reflect.Proxy

class DroneController(private val context: Context) {

    companion object {
        private const val TAG = "DroneController"

        // Nomi esatti verificati con javap su dji-sdk-v5-aircraft-provided-5.17.0.jar
        private const val EXECUTE_STATE_LISTENER_CLASS =
            "dji.v5.manager.aircraft.waypoint3.WaypointMissionExecuteStateListener"
        private const val WAYLINE_INFO_LISTENER_CLASS =
            "dji.v5.manager.aircraft.waypoint3.WaylineExecutingInfoListener"
    }

    private var boundSurface: Surface? = null
    private var currentMissionFileName: String? = null

    /** Indice camera usato per la preview locale (non influenza lo stream RTSP). */
    @Volatile private var localPreviewCameraIndex: ComponentIndexType = ComponentIndexType.LEFT_OR_MAIN

    // Riferimento all'ultima SurfaceView per il rebind automatico al collegamento del drone
    private var lastSurfaceView: SurfaceView? = null
    private var lastSurfaceOnLog: ((String) -> Unit) = {}
    // Ultime dimensioni note dalla callback surfaceChanged (sicure da thread DJI)
    @Volatile private var lastSurfaceWidth: Int = 0
    @Volatile private var lastSurfaceHeight: Int = 0

    // ── Stato ricevuto dai listener DJI (aggiornato dai callback, letto da getMissionStatus) ──
    @Volatile private var listenerMissionState: String? = null
    @Volatile private var listenerCurrentWaypoint: Int? = null
    @Volatile private var listenerTotalWaypoints: Int? = null
    @Volatile private var listenerMissionError: String? = null

    // Riferimenti ai proxy registrati, per poterli de-registrare in seguito
    private var registeredStateListenerProxy: Any? = null
    private var registeredWaylineListenerProxy: Any? = null

    /** True se il recording è stato avviato automaticamente dalla missione corrente. */
    @Volatile var missionRecordingActive: Boolean = false
        private set
    @Volatile private var hasSeenExecutingState = false

    fun readTelemetry(): TelemetryData {
        val sdkManager = SDKManager.getInstance()
        val keyManager = runCatching { KeyManager.getInstance() }.getOrNull()

        val registered = runCatching { sdkManager.isRegistered }.getOrDefault(false)

        val connected = runCatching {
            keyManager?.getValue(KeyTools.createKey(ProductKey.KeyConnection)) as? Boolean ?: false
        }.getOrDefault(false)

        val productType = runCatching {
            keyManager?.getValue(KeyTools.createKey(ProductKey.KeyProductType))?.toString() ?: "Nessuno"
        }.getOrDefault("Nessuno")

        val isFlying = runCatching {
            keyManager?.getValue(KeyTools.createKey(FlightControllerKey.KeyIsFlying)) as? Boolean ?: false
        }.getOrDefault(false)

        val location3d = runCatching {
            keyManager?.getValue(KeyTools.createKey(FlightControllerKey.KeyAircraftLocation3D))
        }.getOrNull()

        val attitude = runCatching {
            keyManager?.getValue(KeyTools.createKey(FlightControllerKey.KeyAircraftAttitude))
        }.getOrNull()

        val velocity = runCatching {
            keyManager?.getValue(KeyTools.createKey(FlightControllerKey.KeyAircraftVelocity))
        }.getOrNull()

        val gpsSatellites = runCatching {
            keyManager?.getValue(KeyTools.createKey(FlightControllerKey.KeyGPSSatelliteCount)) as? Int
        }.getOrNull()

        val gpsSignal = runCatching {
            keyManager?.getValue(KeyTools.createKey(FlightControllerKey.KeyGPSSignalLevel))?.toString()
        }.getOrNull()

        val flightMode = runCatching {
            keyManager?.getValue(KeyTools.createKey(FlightControllerKey.KeyFlightMode))?.toString()
        }.getOrNull()

        val batteryPercent = runCatching {
            keyManager?.getValue(KeyTools.createKey(BatteryKey.KeyChargeRemainingInPercent, 0))
                ?.let { v -> (v as? Number)?.toInt() }
        }.getOrNull()

        return TelemetryData(
            registered = registered,
            connected = connected,
            productType = productType,
            isFlying = isFlying,
            latitude = readDouble(location3d, "getLatitude"),
            longitude = readDouble(location3d, "getLongitude"),
            altitude = readDouble(location3d, "getAltitude"),
            pitch = readDouble(attitude, "getPitch"),
            roll = readDouble(attitude, "getRoll"),
            yaw = readDouble(attitude, "getYaw"),
            velocityX = readDouble(velocity, "getX"),
            velocityY = readDouble(velocity, "getY"),
            velocityZ = readDouble(velocity, "getZ"),
            gpsSatellites = gpsSatellites,
            gpsSignal = gpsSignal,
            flightMode = flightMode,
            batteryPercent = batteryPercent
        )
    }

    fun bindLiveVideo(surfaceView: SurfaceView, width: Int = surfaceView.width, height: Int = surfaceView.height): Result<Unit> = runCatching {
        val surface = surfaceView.holder.surface ?: error("Surface non disponibile")
        boundSurface = surface

        val mediaCenterClass = Class.forName("dji.v5.manager.datacenter.MediaDataCenter")
        val mediaCenter = mediaCenterClass.getMethod("getInstance").invoke(null)
            ?: error("MediaDataCenter.getInstance() ha restituito null")
        val cameraStreamManager = invokeNoArgMethod(mediaCenter, "getCameraStreamManager")

        val scaleTypeClass = Class.forName("dji.v5.manager.datacenter.camera.ICameraStreamManager\$ScaleType")
        val centerCrop = enumConstant(scaleTypeClass, listOf("CENTER_CROP", "CENTER_INSIDE", "FIT_CENTER"))
            ?: scaleTypeClass.enumConstants.firstOrNull()
            ?: error("Impossibile trovare ScaleType")

        val w = width.coerceAtLeast(1)
        val h = height.coerceAtLeast(1)
        Log.d(TAG, "addCameraStreamSurface: ${w}x${h} cameraIndex=$localPreviewCameraIndex")
        cameraStreamManager.javaClass.methods.firstOrNull {
            it.name == "addCameraStreamSurface" && it.parameterTypes.size == 5
        }?.invoke(
            cameraStreamManager,
            localPreviewCameraIndex,
            surface,
            w,
            h,
            centerCrop
        ) ?: error("Metodo addCameraStreamSurface non trovato")
    }

    /**
     * Cambia la camera mostrata nella preview locale sull'RC, SENZA toccare
     * lo stream RTSP (che rimane indipendente per la dashboard React).
     * [cameraIndex]: LEFT_OR_MAIN = wide RGB, RIGHT = termico IR (Mavic 3T).
     */
    fun switchLocalPreviewCamera(cameraIndex: ComponentIndexType, surfaceView: SurfaceView, onLog: (String) -> Unit): Result<Unit> = runCatching {
        unbindLiveVideo()
        localPreviewCameraIndex = cameraIndex
        val w = surfaceView.width.coerceAtLeast(1)
        val h = surfaceView.height.coerceAtLeast(1)
        bindLiveVideo(surfaceView, w, h).getOrThrow()
        onLog("Preview locale: ${cameraIndex.name}")
    }

    fun unbindLiveVideo(): Result<Unit> = runCatching {
        val surface = boundSurface ?: return@runCatching
        val mediaCenterClass = Class.forName("dji.v5.manager.datacenter.MediaDataCenter")
        val mediaCenter = mediaCenterClass.getMethod("getInstance").invoke(null)
            ?: error("MediaDataCenter.getInstance() ha restituito null")
        val cameraStreamManager = invokeNoArgMethod(mediaCenter, "getCameraStreamManager")
        cameraStreamManager.javaClass.getMethod("removeCameraStreamSurface", Surface::class.java)
            .invoke(cameraStreamManager, surface)
        boundSurface = null
    }

    fun uploadAndStartMission(
        kmzAbsolutePath: String,
        onLog: (String) -> Unit
    ): Result<Unit> = runCatching {
        val missionFile = File(kmzAbsolutePath)
        require(missionFile.exists()) { "File missione non trovato: $kmzAbsolutePath" }

        // Log contenuto KMZ per debug
        runCatching {
            val zip = java.util.zip.ZipFile(missionFile)
            zip.entries().asSequence().forEach { entry ->
                val text = zip.getInputStream(entry).bufferedReader().readText()
                Log.d(TAG, "KMZ[${entry.name}]:\n$text")
            }
            zip.close()
        }.onFailure { Log.w(TAG, "Impossibile leggere KMZ per debug: ${it.message}") }

        val manager = getWaypointMissionManager()
        runCatching { manager.javaClass.methods.firstOrNull { it.name == "init" && it.parameterTypes.isEmpty() }?.invoke(manager) }

        // Log tutti i metodi disponibili sul manager per verifica
        Log.d(TAG, "WaypointMissionManager methods: ${manager.javaClass.methods.map { it.name }.distinct().sorted()}")

        onLog("Upload missione: ${missionFile.name}")
        invokeWithLatch(
            target = manager,
            methodName = "pushKMZFileToAircraft",
            args = arrayOf<Any>(missionFile.absolutePath),
            onLog = onLog
        )

        // Attende 3 s per stabilizzazione GPS (necessario dopo avvio simulatore DJI)
        onLog("Attesa stabilizzazione GPS (3 s)…")
        Thread.sleep(3_000)

        // Il DJI SDK identifica il KMZ per nome senza estensione; prova prima quello,
        // poi con .kmz come fallback.
        val missionIds = listOf(missionFile.nameWithoutExtension, missionFile.name)
        var lastError: String? = null
        for (missionId in missionIds) {
            onLog("Avvio missione con id='$missionId'")
            val result = runCatching {
                invokeWithLatch(manager, "startMission", arrayOf<Any>(missionId), onLog)
            }
            if (result.isSuccess) {
                currentMissionFileName = missionFile.name
                return@runCatching
            }
            lastError = result.exceptionOrNull()?.message
            Log.w(TAG, "startMission('$missionId') fallito: $lastError")
        }
        error(lastError ?: "startMission fallito con tutti gli id")
    }

    fun pauseMission(onLog: (String) -> Unit): Result<Unit> = runCatching {
        invokeWithLatch(getWaypointMissionManager(), "pauseMission", emptyArray<Any>(), onLog)
    }

    fun resumeMission(onLog: (String) -> Unit): Result<Unit> = runCatching {
        invokeWithLatch(getWaypointMissionManager(), "resumeMission", emptyArray<Any>(), onLog)
    }

    fun stopMission(missionFileName: String, onLog: (String) -> Unit): Result<Unit> = runCatching {
        val fileName = missionFileName.ifBlank {
            currentMissionFileName ?: error("Nessuna missione corrente: passa il nome del file KMZ")
        }
        invokeWithLatch(getWaypointMissionManager(), "stopMission", arrayOf<Any>(fileName), onLog)
        if (currentMissionFileName == fileName) {
            currentMissionFileName = null
            clearListenerState()
        }
    }

    fun getCurrentMissionFileName(): String? = currentMissionFileName

    // ── Event listener missione ───────────────────────────────────────────────

    /**
     * Registra i listener DJI per lo stato e il progresso della missione waypoint.
     * Usa reflection per trovare l'interfaccia corretta a runtime tra i candidati noti.
     * Se nessun candidato corrisponde alla versione SDK installata, logga un avviso
     * e prosegue senza crash: getMissionStatus() farà polling come fallback.
     *
     * Chiamare dopo che il SDK è inizializzato (es. da onRegisterSuccess in DjiInitializer).
     */
    fun registerMissionListeners() {
        val manager = runCatching { getWaypointMissionManager() }.getOrElse {
            Log.w(TAG, "registerMissionListeners: WaypointMissionManager non disponibile — ${it.message}")
            return
        }

        // ── WaypointMissionExecuteStateListener → stato missione ──────────────
        runCatching {
            val iface = Class.forName(EXECUTE_STATE_LISTENER_CLASS)
            val proxy = Proxy.newProxyInstance(iface.classLoader, arrayOf(iface)) { _, method, args ->
                if (method.name == "onMissionStateUpdate") {
                    val raw = args?.firstOrNull()
                    listenerMissionState = (raw as? Enum<*>)?.name ?: raw?.toString()
                    Log.d(TAG, "MissionState → $listenerMissionState")

                    val stateUp = listenerMissionState?.uppercase() ?: ""

                    // Auto-start recording alla prima transizione in EXECUTING
                    if (stateUp.contains("EXECUT") && !hasSeenExecutingState) {
                        hasSeenExecutingState = true
                        missionRecordingActive = true   // impostato prima del thread per evitare race con lo stop
                        Thread { startRecordingBothCameras { msg -> Log.d(TAG, msg) } }.start()
                    }

                    // Auto-stop recording quando la missione termina
                    val isTerminal = stateUp.contains("FINISH") || stateUp.contains("COMPLET") ||
                        stateUp.contains("INTERRUPT") ||
                        (stateUp == "READY" && hasSeenExecutingState)
                    if (missionRecordingActive && isTerminal) {
                        missionRecordingActive = false
                        hasSeenExecutingState = false
                        Thread { stopRecordingBothCameras { msg -> Log.d(TAG, msg) } }.start()
                    }
                }
                null
            }
            manager.javaClass.getMethod("addWaypointMissionExecuteStateListener", iface).invoke(manager, proxy)
            registeredStateListenerProxy = proxy
            Log.d(TAG, "State listener registrato")
        }.onFailure { Log.w(TAG, "State listener fallito: ${it.message}") }

        // ── WaylineExecutingInfoListener → waypoint corrente ──────────────────
        // WaylineExecutingInfo ha: getMissionFileName(), getWaylineID(), getCurrentWaypointIndex()
        runCatching {
            val iface = Class.forName(WAYLINE_INFO_LISTENER_CLASS)
            val proxy = Proxy.newProxyInstance(iface.classLoader, arrayOf(iface)) { _, method, args ->
                when (method.name) {
                    "onWaylineExecutingInfoUpdate" -> {
                        val info = args?.firstOrNull() ?: return@newProxyInstance null
                        listenerCurrentWaypoint = runCatching {
                            info.javaClass.getMethod("getCurrentWaypointIndex").invoke(info) as? Int
                        }.getOrNull()
                        Log.d(TAG, "WaylineInfo → wp ${listenerCurrentWaypoint}")
                    }
                    "onWaylineExecutingInterruptReasonUpdate" -> {
                        listenerMissionError = args?.firstOrNull()?.toString()
                        Log.w(TAG, "WaylineInterrupted → $listenerMissionError")
                    }
                }
                null
            }
            manager.javaClass.getMethod("addWaylineExecutingInfoListener", iface).invoke(manager, proxy)
            registeredWaylineListenerProxy = proxy
            Log.d(TAG, "Wayline info listener registrato")
        }.onFailure { Log.w(TAG, "Wayline info listener fallito: ${it.message}") }
    }

    /**
     * De-registra i listener. Chiamare in onDestroy / onStop dell'Activity.
     */
    fun unregisterMissionListeners() {
        val manager = runCatching { getWaypointMissionManager() }.getOrNull() ?: return

        registeredStateListenerProxy?.let { proxy ->
            runCatching {
                val iface = Class.forName(EXECUTE_STATE_LISTENER_CLASS)
                manager.javaClass.getMethod("removeWaypointMissionExecuteStateListener", iface).invoke(manager, proxy)
            }
            registeredStateListenerProxy = null
        }

        registeredWaylineListenerProxy?.let { proxy ->
            runCatching {
                val iface = Class.forName(WAYLINE_INFO_LISTENER_CLASS)
                manager.javaClass.getMethod("removeWaylineExecutingInfoListener", iface).invoke(manager, proxy)
            }
            registeredWaylineListenerProxy = null
        }

        Log.d(TAG, "Mission listeners de-registrati")
    }

    /** Resetta lo stato interno del listener (chiamato da stopMission). */
    private fun clearListenerState() {
        listenerMissionState = null
        listenerCurrentWaypoint = null
        listenerTotalWaypoints = null
        listenerMissionError = null
    }

    /**
     * Avvia una missione cercando il file KMZ per nome nella cartella missioni.
     * Equivale a uploadAndStartMission ma non richiede il percorso assoluto.
     */
    fun startMissionByName(fileName: String, onLog: (String) -> Unit): Result<Unit> = runCatching {
        val file = File(getSuggestedMissionFolder(), fileName)
        require(file.exists()) {
            "File '$fileName' non trovato in ${getSuggestedMissionFolder().absolutePath}"
        }
        uploadAndStartMission(file.absolutePath, onLog).getOrThrow()
    }

    /**
     * Elenca i file KMZ presenti nella cartella missioni, ordinati per data (più recente prima).
     */
    fun listMissionFiles(): List<com.aberbaijan.wareman.MissionFileInfo> {
        val folder = getSuggestedMissionFolder()
        return folder.listFiles { f -> f.extension.lowercase() == "kmz" }
            ?.sortedByDescending { it.lastModified() }
            ?.map { com.aberbaijan.wareman.MissionFileInfo(it.name, it.length(), it.lastModified()) }
            ?: emptyList()
    }

    /**
     * Legge lo stato corrente della missione dal WaypointMissionManager via reflection.
     * Restituisce sempre un oggetto valido; i campi opzionali sono null se il SDK
     * non espone quel dato nella versione corrente.
     */
    fun getMissionStatus(): com.aberbaijan.wareman.MissionStatus {
        val fileName = currentMissionFileName
            ?: return com.aberbaijan.wareman.MissionStatus(
                active = false,
                fileName = null,
                state = null,
                currentWaypointIndex = null,
                totalWaypoints = null,
                progressPercent = null
            )

        // Priorità 1: dati ricevuti dai listener (push dal drone, più aggiornati)
        val stateFromListener    = listenerMissionState
        val currentWpFromListener = listenerCurrentWaypoint
        val totalWpFromListener   = listenerTotalWaypoints

        // Priorità 2: polling diretto sul WaypointMissionManager (fallback se listener non registrati)
        val statePolled = if (stateFromListener == null) runCatching {
            val manager = getWaypointMissionManager()
            val obj = manager.javaClass.methods
                .firstOrNull { it.name in listOf("getMissionState", "getWaypointMissionState", "getState") }
                ?.invoke(manager)
            (obj as? Enum<*>)?.name
        }.getOrNull() else null

        val currentWpPolled = if (currentWpFromListener == null) runCatching {
            val manager = getWaypointMissionManager()
            manager.javaClass.methods
                .firstOrNull { it.name in listOf("getCurrentWaypointIndex", "getExecutedWaypointCount", "getCurrentIndex") }
                ?.invoke(manager) as? Int
        }.getOrNull() else null

        val totalWpPolled = if (totalWpFromListener == null) runCatching {
            val manager = getWaypointMissionManager()
            manager.javaClass.methods
                .firstOrNull { it.name in listOf("getTotalWaypointCount", "getWaypointCount", "getTotalCount") }
                ?.invoke(manager) as? Int
        }.getOrNull() else null

        val finalState    = stateFromListener ?: statePolled ?: "EXECUTING"
        val finalCurrent  = currentWpFromListener ?: currentWpPolled
        val finalTotal    = totalWpFromListener ?: totalWpPolled
        val progress      = if (finalCurrent != null && finalTotal != null && finalTotal > 0)
            finalCurrent.toFloat() / finalTotal * 100f
        else null

        return com.aberbaijan.wareman.MissionStatus(
            active = true,
            fileName = fileName,
            state = finalState,
            currentWaypointIndex = finalCurrent,
            totalWaypoints = finalTotal,
            progressPercent = progress
        )
    }

    fun enableSimulator(
        lat: Double,
        lon: Double,
        satelliteCount: Int,
        onLog: (String) -> Unit
    ): Result<Unit> = runCatching {
        val settings = InitializationSettings.createInstance(
            LocationCoordinate2D(lat, lon),
            satelliteCount.coerceIn(1, 20)
        )
        val latch = java.util.concurrent.CountDownLatch(1)
        var error: String? = null
        SimulatorManager.getInstance().enableSimulator(settings, object : CommonCallbacks.CompletionCallback {
            override fun onSuccess() {
                onLog("enableSimulator: successo")
                latch.countDown()
            }
            override fun onFailure(e: IDJIError) {
                error = e.description()
                onLog("enableSimulator: errore $error")
                latch.countDown()
            }
        })
        latch.await(10, java.util.concurrent.TimeUnit.SECONDS)
        if (error != null) error("enableSimulator fallito: $error")
    }

    fun disableSimulator(onLog: (String) -> Unit): Result<Unit> = runCatching {
        val latch = java.util.concurrent.CountDownLatch(1)
        var error: String? = null
        SimulatorManager.getInstance().disableSimulator(object : CommonCallbacks.CompletionCallback {
            override fun onSuccess() {
                onLog("disableSimulator: successo")
                latch.countDown()
            }
            override fun onFailure(e: IDJIError) {
                error = e.description()
                onLog("disableSimulator: errore $error")
                latch.countDown()
            }
        })
        latch.await(10, java.util.concurrent.TimeUnit.SECONDS)
        if (error != null) error("disableSimulator fallito: $error")
    }

    fun isSimulatorEnabled(): Boolean =
        runCatching { SimulatorManager.getInstance().isSimulatorEnabled() }.getOrDefault(false)

    // ── RTSP ────────────────────────────────────────────────────────────────

    /**
     * Cerca un metodo senza parametri risalendo tutta la gerarchia di classi,
     * inclusi i metodi non pubblici. Necessario perché il DJI SDK v5 espone
     * alcune API come package-private o su classi interne.
     */
    private fun invokeNoArgMethod(target: Any, methodName: String): Any {
        var cls: Class<*>? = target.javaClass
        while (cls != null) {
            val m = cls.declaredMethods.firstOrNull {
                it.name == methodName && it.parameterTypes.isEmpty()
            }
            if (m != null) {
                m.isAccessible = true
                return m.invoke(target)
                    ?: error("$methodName ha restituito null")
            }
            cls = cls.superclass
        }
        error("Metodo $methodName non trovato su ${target.javaClass.name} né sulle sue superclassi")
    }

    private fun getLiveStreamManager(): Any {
        // DJI SDK v5: LiveStreamManager.getInstance() è disponibile direttamente
        val cls = Class.forName("dji.v5.manager.datacenter.livestream.LiveStreamManager")
        return cls.getMethod("getInstance").invoke(null)
            ?: error("LiveStreamManager.getInstance() ha restituito null")
    }

    fun startRtsp(rtspPort: Int = 8554, onLog: (String) -> Unit): Result<Unit> = runCatching {
        val manager = getLiveStreamManager()

        // 1. Costruisci RtspSettings
        val rtspBuilderClass =
            Class.forName("dji.v5.manager.datacenter.livestream.settings.RtspSettings\$Builder")
        val rtspBuilder = rtspBuilderClass.getDeclaredConstructor().newInstance()
        rtspBuilderClass.getMethod("setPort", Int::class.java).invoke(rtspBuilder, rtspPort)
        rtspBuilderClass.getMethod("setUserName", String::class.java).invoke(rtspBuilder, "admin")
        rtspBuilderClass.getMethod("setPassWord", String::class.java).invoke(rtspBuilder, "admin123")
        val rtspSettings = rtspBuilderClass.getMethod("build").invoke(rtspBuilder)
        onLog("RtspSettings costruito: port=$rtspPort")

        // 2. Trova l'enum LiveStreamType.RTSP
        val streamTypeClass = Class.forName("dji.v5.manager.datacenter.livestream.LiveStreamType")
        val rtspType = enumConstant(streamTypeClass, listOf("RTSP", "RTSP_PUSH"))
            ?: error("LiveStreamType RTSP non trovato — valori: ${streamTypeClass.enumConstants?.joinToString { (it as Enum<*>).name }}")
        onLog("LiveStreamType: ${(rtspType as Enum<*>).name}")

        // 3. Costruisci LiveStreamSettings con tipo + impostazioni RTSP
        val lsBuilderClass =
            Class.forName("dji.v5.manager.datacenter.livestream.LiveStreamSettings\$Builder")
        val lsBuilder = lsBuilderClass.getDeclaredConstructor().newInstance()
        lsBuilderClass.getMethod("setLiveStreamType", streamTypeClass).invoke(lsBuilder, rtspType)
        lsBuilderClass.getMethod("setRtspSettings", rtspSettings.javaClass).invoke(lsBuilder, rtspSettings)
        val liveSettings = lsBuilderClass.getMethod("build").invoke(lsBuilder)
        onLog("LiveStreamSettings costruito")

        // 4. Applica le impostazioni al manager
        manager.javaClass.getMethod("setLiveStreamSettings", liveSettings.javaClass)
            .invoke(manager, liveSettings)
        onLog("setLiveStreamSettings applicato")

        // 5. Imposta indice camera
        runCatching {
            val indexClass = Class.forName("dji.sdk.keyvalue.value.common.ComponentIndexType")
            val idx = enumConstant(indexClass, listOf("LEFT_OR_MAIN", "CAMERA_0", "MAIN"))
                ?: indexClass.enumConstants?.firstOrNull()
            if (idx != null)
                manager.javaClass.methods.firstOrNull { it.name == "setCameraIndex" }
                    ?.invoke(manager, idx)
            onLog("setCameraIndex: ${(idx as? Enum<*>)?.name}")
        }.onFailure { onLog("setCameraIndex non applicato: ${it.message}") }

        // 6. Avvia lo stream
        invokeWithLatch(manager, "startStream", emptyArray<Any>(), onLog)
    }

    fun stopRtsp(onLog: (String) -> Unit): Result<Unit> = runCatching {
        invokeWithLatch(getLiveStreamManager(), "stopStream", emptyArray<Any>(), onLog)
    }

    private fun defaultRtspCameraIndex(): ComponentIndexType =
        enumConstant(ComponentIndexType::class.java, listOf("LEFT_OR_MAIN", "CAMERA_0", "MAIN")) as? ComponentIndexType
            ?: ComponentIndexType.LEFT_OR_MAIN

    /** Restituisce i nomi degli enum ComponentIndexType disponibili a runtime. */
    fun availableCameraIndices(): List<String> = runCatching {
        val cls = Class.forName("dji.sdk.keyvalue.value.common.ComponentIndexType")
        cls.enumConstants?.map { (it as Enum<*>).name } ?: emptyList()
    }.getOrDefault(emptyList())

    fun availableVideoSources(): List<String> = runCatching {
        val key = KeyTools.createKey(CameraKey.KeyCameraVideoStreamSourceRange, defaultRtspCameraIndex())
        val sources = KeyManager.getInstance().getValue(key) ?: emptyList()
        sources
            .map { it.name }
            .filter { it == "WIDE_CAMERA" || it == "INFRARED_CAMERA" }
            .ifEmpty { listOf("WIDE_CAMERA", "INFRARED_CAMERA") }
    }.getOrDefault(listOf("WIDE_CAMERA", "INFRARED_CAMERA"))

    /**
     * Cambia camera sul LiveStreamManager. [indexName] è il nome enum di
     * ComponentIndexType (es. "LEFT_OR_MAIN", "RIGHT", "TOP").
     * Se lo stream è attivo lo riavvia automaticamente.
     */
    fun switchCamera(indexName: String, onLog: (String) -> Unit): Result<Unit> = runCatching {
        val manager = getLiveStreamManager()
        val indexClass = Class.forName("dji.sdk.keyvalue.value.common.ComponentIndexType")
        val idx = enumConstant(indexClass, listOf(indexName))
            ?: error("Camera index '$indexName' non trovato — disponibili: ${availableCameraIndices()}")

        val wasStreaming = isRtspStreaming()
        if (wasStreaming) {
            invokeWithLatch(manager, "stopStream", emptyArray<Any>(), onLog)
            onLog("Stream fermato per cambio camera")
        }

        manager.javaClass.methods.firstOrNull { it.name == "setCameraIndex" }
            ?.invoke(manager, idx)
            ?: error("setCameraIndex non trovato")
        onLog("Camera impostata: $indexName")

        if (wasStreaming) {
            invokeWithLatch(manager, "startStream", emptyArray<Any>(), onLog)
            onLog("Stream riavviato su camera $indexName")
        }
    }

    fun switchVideoSource(sourceName: String, onLog: (String) -> Unit): Result<Unit> = runCatching {
        val source = videoSourceFromName(sourceName)
            ?: error("Video source '$sourceName' non valida: usa WIDE_CAMERA o INFRARED_CAMERA")
        val key = KeyTools.createKey(CameraKey.KeyCameraVideoStreamSource, defaultRtspCameraIndex())
        val wasStreaming = isRtspStreaming()

        if (wasStreaming) {
            invokeWithLatch(getLiveStreamManager(), "stopStream", emptyArray<Any>(), onLog)
            onLog("Stream fermato per cambio sorgente video")
        }

        setKeyValueWithLatch(key, source, onLog)
        onLog("Sorgente video impostata: ${source.name}")

        if (wasStreaming) {
            invokeWithLatch(getLiveStreamManager(), "startStream", emptyArray<Any>(), onLog)
            onLog("Stream riavviato su sorgente ${source.name}")
        }
    }

    fun isRtspStreaming(): Boolean = runCatching {
        val manager = getLiveStreamManager()
        manager.javaClass.getMethod("isStreaming").invoke(manager) as? Boolean ?: false
    }.getOrDefault(false)

    fun getRtspCameraIndexName(): String = runCatching {
        val manager = getLiveStreamManager()
        val idx = manager.javaClass.getMethod("getCameraIndex").invoke(manager)
        (idx as? Enum<*>)?.name ?: idx?.toString() ?: "UNKNOWN"
    }.getOrDefault("UNKNOWN")

    fun getRtspVideoSourceName(): String = runCatching {
        val key = KeyTools.createKey(CameraKey.KeyCameraVideoStreamSource, defaultRtspCameraIndex())
        KeyManager.getInstance().getValue(key)?.name ?: "UNKNOWN"
    }.getOrDefault("UNKNOWN")

    // ── Fine RTSP ────────────────────────────────────────────────────────────

    fun getSuggestedMissionFolder(): File {
        val downloads = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
            ?: context.filesDir
        return File(downloads, "missions").apply { mkdirs() }
    }

    fun attachSurfaceAutoBinding(surfaceView: SurfaceView, onLog: (String) -> Unit) {
        lastSurfaceView = surfaceView
        lastSurfaceOnLog = onLog
        surfaceView.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                // Le dimensioni reali arrivano in surfaceChanged; non bindare qui
            }
            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                // Memorizza le ultime dimensioni reali (usate da rebindCamera sul thread DJI)
                lastSurfaceWidth = width
                lastSurfaceHeight = height
                // Ri-binda ogni volta che le dimensioni cambiano (include il primo layout)
                bindLiveVideo(surfaceView, width, height)
                    .onSuccess { onLog("Preview live collegata (${width}x${height})") }
                    .onFailure { onLog("Preview live non disponibile: ${it.message}") }
            }
            override fun surfaceDestroyed(holder: SurfaceHolder) {
                unbindLiveVideo()
                onLog("Preview live scollegata")
            }
        })
    }

    /**
     * Tenta di ricollegare il flusso camera alla SurfaceView memorizzata.
     * Chiamato automaticamente quando il drone si connette (onProductConnect/onRegisterSuccess).
     * Usa le ultime dimensioni note da surfaceChanged (sicure da qualsiasi thread).
     */
    fun rebindCamera() {
        val sv = lastSurfaceView ?: return
        // Usa le dimensioni memorizzate da surfaceChanged; fallback su width/height del view
        val w = if (lastSurfaceWidth > 0) lastSurfaceWidth else sv.width
        val h = if (lastSurfaceHeight > 0) lastSurfaceHeight else sv.height
        if (w <= 0 || h <= 0) {
            lastSurfaceOnLog("rebindCamera: SurfaceView non ancora misurata, skip")
            return
        }
        unbindLiveVideo()
        bindLiveVideo(sv, w, h)
            .onSuccess { lastSurfaceOnLog("Preview camera ricollegata (${w}x${h})") }
            .onFailure { lastSurfaceOnLog("Rebind camera fallito: ${it.message}") }
    }

    private fun getWaypointMissionManager(): Any {
        // DJI SDK v5: accesso diretto alla classe manager
        val candidates = listOf(
            "dji.v5.manager.aircraft.waypoint3.WaypointMissionManager",
            "dji.v5.manager.aircraft.waypoint.WaypointMissionManager",
        )
        for (className in candidates) {
            runCatching {
                val cls = Class.forName(className)
                val instance = cls.getMethod("getInstance").invoke(null)
                if (instance != null) return instance
            }
        }
        error("WaypointMissionManager non trovato (classi provate: ${candidates.joinToString()})")
    }

    private fun invokeCompletionCallback(
        target: Any,
        methodName: String,
        args: Array<Any>,
        onLog: (String) -> Unit
    ) {
        val method = target.javaClass.methods.firstOrNull {
            it.name == methodName && it.parameterTypes.size == args.size + 1
        } ?: error("Metodo $methodName non trovato")

        val callbackType = method.parameterTypes.last()
        val proxy = Proxy.newProxyInstance(
            callbackType.classLoader,
            arrayOf(callbackType)
        ) { _, invokedMethod, invokedArgs ->
            when (invokedMethod.name) {
                "onSuccess" -> onLog("$methodName: successo")
                "onFailure" -> onLog("$methodName: errore ${invokedArgs?.firstOrNull()}")
                "onProgressUpdate", "onProgress" -> onLog("$methodName: avanzamento ${invokedArgs?.joinToString()}")
            }
            null
        }

        method.invoke(target, *args, proxy)
    }

    /** Come [invokeCompletionCallback] ma blocca fino al callback (max 15 s). */
    private fun invokeWithLatch(
        target: Any,
        methodName: String,
        args: Array<Any>,
        onLog: (String) -> Unit
    ) {
        val method = target.javaClass.methods.firstOrNull {
            it.name == methodName && it.parameterTypes.size == args.size + 1
        } ?: error("Metodo $methodName non trovato")

        val callbackType = method.parameterTypes.last()
        val latch = java.util.concurrent.CountDownLatch(1)
        var errorMsg: String? = null

        val proxy = Proxy.newProxyInstance(callbackType.classLoader, arrayOf(callbackType)) { _, m, mArgs ->
            when (m.name) {
                "onSuccess" -> { onLog("$methodName: successo"); latch.countDown() }
                "onFailure" -> {
                    errorMsg = describeCallbackError(mArgs?.firstOrNull())
                    onLog("$methodName: errore $errorMsg")
                    latch.countDown()
                }
                "onProgressUpdate", "onProgress" -> onLog("$methodName: avanzamento ${mArgs?.firstOrNull()}")
            }
            null
        }
        method.invoke(target, *args, proxy)
        if (!latch.await(90, java.util.concurrent.TimeUnit.SECONDS))
            error("$methodName timeout dopo 90s")
        if (errorMsg != null) error("$methodName fallito: $errorMsg")
    }

    private fun <T> setKeyValueWithLatch(
        key: DJIKey<T>,
        value: T,
        onLog: (String) -> Unit
    ) {
        val latch = java.util.concurrent.CountDownLatch(1)
        var errorMsg: String? = null
        KeyManager.getInstance().setValue(key, value, object : CommonCallbacks.CompletionCallback {
            override fun onSuccess() {
                onLog("setValue: successo")
                latch.countDown()
            }

            override fun onFailure(e: IDJIError) {
                errorMsg = e.description()
                onLog("setValue: errore $errorMsg")
                latch.countDown()
            }
        })
        latch.await(15, java.util.concurrent.TimeUnit.SECONDS)
        if (errorMsg != null) error("setValue fallito: $errorMsg")
    }

    private fun videoSourceFromName(sourceName: String): CameraVideoStreamSourceType? =
        when (sourceName.trim().uppercase()) {
            "WIDE", "WIDE_CAMERA", "RGB", "RGB_CAMERA" -> CameraVideoStreamSourceType.WIDE_CAMERA
            "IR", "INFRARED", "THERMAL", "INFRARED_CAMERA" -> CameraVideoStreamSourceType.INFRARED_CAMERA
            else -> null
        }

    private fun describeCallbackError(error: Any?): String =
        if (error is IDJIError) error.description() else error?.toString() ?: "unknown"

    private fun enumConstant(enumClass: Class<*>, preferredNames: List<String>): Any? {
        val constants = enumClass.enumConstants ?: return null
        preferredNames.forEach { name ->
            constants.firstOrNull { (it as Enum<*>).name.equals(name, ignoreCase = true) }?.let { return it }
        }
        return null
    }

    private fun readDouble(target: Any?, methodName: String): Double? {
        if (target == null) return null
        return runCatching {
            (target.javaClass.getMethod(methodName).invoke(target) as? Number)?.toDouble()
        }.getOrNull()
    }

    // ── Recording ────────────────────────────────────────────────────────────────

    /**
     * Avvia la registrazione video su entrambe le camere del Mavic 3T:
     *   - LEFT_OR_MAIN (indice 0) = camera wide/RGB
     *   - RIGHT        (indice 1) = camera termico/IR
     * Prima imposta la modalità VIDEO su ciascuna camera, poi avvia la registrazione.
     * Errori non fatali: degradano con log senza crash.
     */
    fun startRecordingBothCameras(onLog: (String) -> Unit) {
        listOf("wide" to ComponentIndexType.LEFT_OR_MAIN, "IR" to ComponentIndexType.RIGHT)
            .forEach { (label, idx) ->
                runCatching {
                    // Assicura modalità VIDEO (fallisce silenziosamente se già impostata)
                    runCatching {
                        val camModeClass = Class.forName("dji.sdk.keyvalue.value.camera.CameraMode")
                        val videoMode = camModeClass.enumConstants
                            ?.firstOrNull { (it as Enum<*>).name.contains("VIDEO", ignoreCase = true) }
                        if (videoMode != null) {
                            val modeKey = KeyTools.createKey(CameraKey.KeyCameraMode, idx)
                            @Suppress("UNCHECKED_CAST")
                            setKeyValueWithLatch(modeKey as DJIKey<Any>, videoMode, onLog)
                        }
                    }.onFailure { onLog("Camera $label: set VIDEO mode ignorato (${it.message})") }

                    val keyInfo = findCameraKeyInfo(isStart = true)
                        ?: error("KeyInfo start recording non trovato tra i candidati noti")
                    performKeyAction(reflectCreateKey(keyInfo, idx), onLog)
                    onLog("Recording $label avviato")
                }.onFailure { onLog("Recording $label ($idx) fallito: ${it.message}") }
            }
        missionRecordingActive = true
    }

    /**
     * Ferma la registrazione video su entrambe le camere.
     */
    fun stopRecordingBothCameras(onLog: (String) -> Unit) {
        listOf("wide" to ComponentIndexType.LEFT_OR_MAIN, "IR" to ComponentIndexType.RIGHT)
            .forEach { (label, idx) ->
                runCatching {
                    val keyInfo = findCameraKeyInfo(isStart = false)
                        ?: error("KeyInfo stop recording non trovato tra i candidati noti")
                    performKeyAction(reflectCreateKey(keyInfo, idx), onLog)
                    onLog("Recording $label fermato")
                }.onFailure { onLog("Stop recording $label fallito: ${it.message}") }
            }
        missionRecordingActive = false
    }

    /**
     * Cerca il DJIKeyInfo (campo statico di CameraKey) per start o stop recording.
     * I campi di CameraKey sono DJIKeyInfo<T>/DJIActionKeyInfo<T,R>, NON DJIKey<T>:
     * bisogna passarli a KeyTools.createKey che li converte in DJIKey con componente.
     */
    private fun findCameraKeyInfo(isStart: Boolean): Any? {
        val candidates = if (isStart)
            listOf("KeyStartShootVideo", "KeyStartRecord", "KeyVideoRecordingStart", "KeyStartVideoRecord")
        else
            listOf("KeyStopShootVideo", "KeyStopRecord", "KeyVideoRecordingStop", "KeyStopVideoRecord")
        val camKeyClass = runCatching {
            Class.forName("dji.sdk.keyvalue.key.CameraKey")
        }.getOrNull() ?: return null
        return candidates.firstNotNullOfOrNull { name ->
            runCatching { camKeyClass.getField(name).get(null) }.getOrNull()
        }
    }

    /**
     * Chiama KeyTools.createKey(keyInfo, ComponentIndexType) via reflection.
     * Necessario perché i DJIKeyInfo recuperati da reflection non hanno tipo T
     * noto a compile time, impedendo l'uso diretto di KeyTools.createKey<T>().
     */
    private fun reflectCreateKey(keyInfo: Any, idx: ComponentIndexType): Any {
        val method = KeyTools::class.java.methods.firstOrNull { m ->
            m.name == "createKey" && m.parameterCount == 2 &&
            m.parameterTypes[1].isAssignableFrom(ComponentIndexType::class.java)
        } ?: error("KeyTools.createKey(DJIKeyInfo, ComponentIndexType) non trovato")
        return method.invoke(null, keyInfo, idx)
            ?: error("KeyTools.createKey ha restituito null")
    }

    /**
     * Esegue una performAction su KeyManager via reflection (blocca max 10 s).
     * Usato per chiavi-azione come start/stop recording.
     */
    private fun performKeyAction(key: Any, onLog: (String) -> Unit) {
        val km = KeyManager.getInstance()
        val method = km.javaClass.methods
            .firstOrNull { it.name == "performAction" && it.parameterCount == 3 }
            ?: error("KeyManager.performAction(3 param) non trovato")
        val callbackType = method.parameterTypes[2]
        val latch = java.util.concurrent.CountDownLatch(1)
        var errMsg: String? = null
        val proxy = Proxy.newProxyInstance(callbackType.classLoader, arrayOf(callbackType)) { _, m, mArgs ->
            when (m.name) {
                "onSuccess" -> { onLog("performAction ok"); latch.countDown() }
                "onFailure" -> { errMsg = describeCallbackError(mArgs?.firstOrNull()); latch.countDown() }
            }
            null
        }
        method.invoke(km, key, null, proxy)
        if (!latch.await(10, java.util.concurrent.TimeUnit.SECONDS)) error("performAction timeout")
        if (errMsg != null) error(errMsg!!)
    }

    // ── Gimbal ────────────────────────────────────────────────────────────────────

    /**
     * Trova il GimbalManager a runtime, provando in ordine:
     * 1. dji.v5.manager.aircraft.gimbal.GimbalManager singleton (DJI SDK v5 standard)
     * 2. MediaDataCenter.getGimbalManager() (versioni SDK che lo espongono)
     */
    private fun resolveGimbalManager(onLog: (String) -> Unit): Any {
        // Tentativo 1: singleton standalone — percorso standard DJI SDK v5
        val standaloneClasses = listOf(
            "dji.v5.manager.aircraft.gimbal.GimbalManager",
            "dji.v5.manager.acessory.GimbalManager",
        )
        for (className in standaloneClasses) {
            val inst = runCatching {
                val cls = Class.forName(className)
                // getInstance(ComponentIndexType) oppure getInstance()
                cls.methods.firstOrNull { m ->
                    m.name == "getInstance" && m.parameterCount == 1 &&
                    m.parameterTypes[0].isAssignableFrom(ComponentIndexType::class.java)
                }?.invoke(null, ComponentIndexType.LEFT_OR_MAIN)
                    ?: cls.methods.firstOrNull { m ->
                        m.name == "getInstance" && m.parameterCount == 0
                    }?.invoke(null)
            }.getOrNull()
            if (inst != null) {
                onLog("GimbalManager trovato: $className")
                return inst
            }
            onLog("$className non disponibile")
        }

        // Tentativo 2: via MediaDataCenter (SDK < 5.x o versioni con API diversa)
        runCatching {
            val mediaCenterClass = Class.forName("dji.v5.manager.datacenter.MediaDataCenter")
            val mediaCenter = mediaCenterClass.getMethod("getInstance").invoke(null)
                ?: error("MediaDataCenter null")
            val method = mediaCenter.javaClass.methods.firstOrNull { it.name == "getGimbalManager" }
            if (method != null) {
                val inst = if (method.parameterCount == 1)
                    method.invoke(mediaCenter, ComponentIndexType.LEFT_OR_MAIN)
                else
                    method.invoke(mediaCenter)
                if (inst != null) {
                    onLog("GimbalManager via MediaDataCenter: OK")
                    return inst
                }
            }
            val available = mediaCenter.javaClass.methods.map { it.name }.distinct().sorted()
            onLog("getGimbalManager non trovato su MediaDataCenter — disponibili: $available")
        }.onFailure { onLog("MediaDataCenter fallback fallito: ${it.message}") }

        error("GimbalManager non trovato in nessun percorso noto")
    }

    /**
     * Ruota il gimbal all'angolo pitch assoluto in gradi (-90 = nadir, 0 = avanti).
     * Strategia 1: GimbalManager.rotate() via reflection (singleton o MediaDataCenter).
     * Strategia 2 (fallback): KeyManager.performAction() con GimbalKey action field.
     */
    fun rotateGimbalPitch(pitchDeg: Double, onLog: (String) -> Unit): Result<Unit> = runCatching {
        val gimbalMgrResult = runCatching { resolveGimbalManager(onLog) }

        if (gimbalMgrResult.isSuccess) {
            val gimbalMgr = gimbalMgrResult.getOrThrow()
            onLog("GimbalManager: ${gimbalMgr.javaClass.simpleName}")
            val rotateMethod = gimbalMgr.javaClass.methods
                .firstOrNull { it.name == "rotate" && it.parameterCount >= 1 }
                ?: error("rotate non trovato su ${gimbalMgr.javaClass.name}")
            val rotation = buildGimbalRotation(rotateMethod.parameterTypes.first(), pitchDeg, onLog)
            onLog("Rotazione gimbal pitch=${pitchDeg}° via GimbalManager")
            invokeWithLatch(gimbalMgr, "rotate", arrayOf(rotation), onLog)
        } else {
            onLog("GimbalManager non disponibile — uso GimbalKey action fallback")
            rotateGimbalViaKey(pitchDeg, onLog)
        }
    }

    /**
     * Costruisce un oggetto GimbalRotation in modalità ABSOLUTE dato il tipo runtime.
     * Funziona sia quando il tipo è estratto dalla firma di GimbalManager.rotate()
     * sia quando è caricato direttamente come dji.sdk.keyvalue.value.gimbal.GimbalRotation.
     */
    private fun buildGimbalRotation(rotationType: Class<*>, pitchDeg: Double, onLog: (String) -> Unit): Any {
        val rotLoader = rotationType.classLoader ?: ClassLoader.getSystemClassLoader()
        val modeClass: Class<*> = runCatching {
            Class.forName("dji.sdk.keyvalue.value.gimbal.GimbalRotationMode", true, rotLoader)
        }.getOrElse {
            rotationType.declaredFields
                .firstOrNull { f -> f.type.isEnum && f.type.name.contains("Mode", ignoreCase = true) }
                ?.type
                ?: error("GimbalRotationMode non trovato")
        }
        val absoluteMode = modeClass.enumConstants
            ?.firstOrNull { (it as Enum<*>).name.contains("ABSOLUTE", ignoreCase = true) }
            ?: modeClass.enumConstants?.firstOrNull()
            ?: error("GimbalRotationMode vuoto")
        onLog("GimbalRotationMode: ${(absoluteMode as Enum<*>).name}")

        val ctors = rotationType.declaredConstructors.sortedByDescending { it.parameterCount }
        onLog("${rotationType.simpleName} costruttori: ${ctors.map { c -> "(${c.parameterTypes.joinToString { it.simpleName }})" }}")

        for (ctor in ctors) {
            ctor.isAccessible = true
            val rotation = runCatching {
                when (ctor.parameterCount) {
                    5 -> ctor.newInstance(absoluteMode, pitchDeg, 0.0, 0.0, 0.5)
                    4 -> ctor.newInstance(absoluteMode, pitchDeg, 0.0, 0.0)
                    else -> null
                }
            }.getOrNull()
            if (rotation != null) return rotation
        }
        error("${rotationType.simpleName}: nessun costruttore compatibile (${ctors.map { it.parameterCount }} param)")
    }

    /**
     * Fallback: controlla il gimbal via KeyManager.performAction() con un GimbalKey action field.
     * Questo percorso funziona anche quando GimbalManager non è esposto via classe standalone
     * o MediaDataCenter in questa versione del DJI SDK.
     */
    private fun rotateGimbalViaKey(pitchDeg: Double, onLog: (String) -> Unit) {
        // 1. Trova la classe GimbalRotation (pacchetto values, non manager)
        val rotationType = runCatching {
            Class.forName("dji.sdk.keyvalue.value.gimbal.GimbalRotation")
        }.getOrElse { error("GimbalRotation class non trovata: ${it.message}") }

        val rotation = buildGimbalRotation(rotationType, pitchDeg, onLog)

        // 2. Enumera tutti i campi di GimbalKey e logga per diagnostica
        val gimbalKeyClass = Class.forName("dji.sdk.keyvalue.key.GimbalKey")
        val allFields = gimbalKeyClass.fields.map { it.name }
        onLog("GimbalKey fields disponibili: $allFields")

        // 3. Prova candidati action key in ordine di probabilità
        val candidates = listOf(
            "KeyGimbalControlRotation",
            "KeyGimbalRotation",
            "KeyGimbalAbsoluteAngle",
            "KeyGimbalRelativeAngle",
            "KeyGimbalAngle",
        )

        for (fieldName in candidates) {
            val keyInfo = runCatching { gimbalKeyClass.getField(fieldName).get(null) }.getOrNull()
            if (keyInfo == null) { onLog("$fieldName non presente"); continue }

            val key = runCatching {
                reflectCreateKey(keyInfo, ComponentIndexType.LEFT_OR_MAIN)
            }.getOrNull()
            if (key == null) { onLog("createKey($fieldName) fallito"); continue }

            val result = runCatching { performKeyActionWithInput(key, rotation, onLog) }
            if (result.isSuccess) {
                onLog("Gimbal ruotato via key=$fieldName pitch=${pitchDeg}°")
                return
            }
            onLog("$fieldName fallito: ${result.exceptionOrNull()?.message}")
        }

        error("Nessun GimbalKey candidato ha funzionato — campi disponibili: $allFields")
    }

    /** Come [performKeyAction] ma passa un oggetto di input all'action (es. GimbalRotation). */
    private fun performKeyActionWithInput(key: Any, input: Any, onLog: (String) -> Unit) {
        val km = KeyManager.getInstance()
        val method = km.javaClass.methods
            .firstOrNull { it.name == "performAction" && it.parameterCount == 3 }
            ?: error("KeyManager.performAction(3 param) non trovato")
        val callbackType = method.parameterTypes[2]
        val latch = java.util.concurrent.CountDownLatch(1)
        var errMsg: String? = null
        val proxy = Proxy.newProxyInstance(callbackType.classLoader, arrayOf(callbackType)) { _, m, mArgs ->
            when (m.name) {
                "onSuccess" -> { onLog("performAction gimbal ok"); latch.countDown() }
                "onFailure" -> { errMsg = describeCallbackError(mArgs?.firstOrNull()); latch.countDown() }
            }
            null
        }
        method.invoke(km, key, input, proxy)
        if (!latch.await(10, java.util.concurrent.TimeUnit.SECONDS)) error("performAction timeout")
        if (errMsg != null) error(errMsg!!)
    }

    /**
     * Invia un comando di velocità al gimbal (modalità SPEED/rate control).
     * Progettato per essere chiamato ad alta frequenza (~100 ms); NON blocca.
     * @param pitchDegPerSec velocità pitch °/s (positivo = naso su, negativo = giù)
     * @param yawDegPerSec   velocità yaw   °/s (positivo = destra, negativo = sinistra)
     */
    fun setGimbalVelocity(pitchDegPerSec: Double, yawDegPerSec: Double, onLog: (String) -> Unit) {
        runCatching {
            val gimbalMgrResult = runCatching { resolveGimbalManager(onLog) }
            if (gimbalMgrResult.isSuccess) {
                val gimbalMgr = gimbalMgrResult.getOrThrow()
                val rotateMethod = gimbalMgr.javaClass.methods
                    .firstOrNull { it.name == "rotate" && it.parameterCount >= 1 }
                    ?: error("rotate non trovato su ${gimbalMgr.javaClass.name}")
                val rotation = buildGimbalRotationSpeed(
                    rotateMethod.parameterTypes.first(), pitchDegPerSec, yawDegPerSec, onLog
                )
                // Fire-and-forget: non blocca sul latch
                invokeCompletionCallback(gimbalMgr, "rotate", arrayOf(rotation), onLog)
            } else {
                setGimbalVelocityViaKey(pitchDegPerSec, yawDegPerSec, onLog)
            }
        }.onFailure { onLog("setGimbalVelocity fallito: ${it.message}") }
    }

    /**
     * Costruisce un GimbalRotation in modalità SPEED dato il tipo runtime.
     * Riutilizza la stessa logica di [buildGimbalRotation] ma cerca il modo SPEED.
     * Parametri costruttore: (mode, pitch°/s, roll°/s, yaw°/s [, time])
     */
    private fun buildGimbalRotationSpeed(
        rotationType: Class<*>,
        pitchDegPerSec: Double,
        yawDegPerSec: Double,
        onLog: (String) -> Unit
    ): Any {
        val rotLoader = rotationType.classLoader ?: ClassLoader.getSystemClassLoader()
        val modeClass: Class<*> = runCatching {
            Class.forName("dji.sdk.keyvalue.value.gimbal.GimbalRotationMode", true, rotLoader)
        }.getOrElse {
            rotationType.declaredFields
                .firstOrNull { f -> f.type.isEnum && f.type.name.contains("Mode", ignoreCase = true) }
                ?.type ?: error("GimbalRotationMode non trovato")
        }
        val speedMode = modeClass.enumConstants
            ?.firstOrNull { (it as Enum<*>).name.contains("SPEED", ignoreCase = true) }
            ?: modeClass.enumConstants?.firstOrNull()
            ?: error("GimbalRotationMode SPEED non trovato")
        onLog("GimbalRotationMode velocity: ${(speedMode as Enum<*>).name}")

        val ctors = rotationType.declaredConstructors.sortedByDescending { it.parameterCount }
        for (ctor in ctors) {
            ctor.isAccessible = true
            val rotation = runCatching {
                when (ctor.parameterCount) {
                    5 -> ctor.newInstance(speedMode, pitchDegPerSec, 0.0, yawDegPerSec, 0.5)
                    4 -> ctor.newInstance(speedMode, pitchDegPerSec, 0.0, yawDegPerSec)
                    else -> null
                }
            }.getOrNull()
            if (rotation != null) return rotation
        }
        error("${rotationType.simpleName}: nessun costruttore compatibile per SPEED")
    }

    /**
     * Fallback velocity via KeyManager — stessa logica di [rotateGimbalViaKey]
     * ma usa modalità SPEED per il GimbalRotation.
     */
    private fun setGimbalVelocityViaKey(pitchDegPerSec: Double, yawDegPerSec: Double, onLog: (String) -> Unit) {
        val rotationType = runCatching {
            Class.forName("dji.sdk.keyvalue.value.gimbal.GimbalRotation")
        }.getOrElse { error("GimbalRotation class non trovata: ${it.message}") }

        val rotation = buildGimbalRotationSpeed(rotationType, pitchDegPerSec, yawDegPerSec, onLog)

        val gimbalKeyClass = Class.forName("dji.sdk.keyvalue.key.GimbalKey")
        val candidates = listOf("KeyGimbalControlRotation", "KeyGimbalRotation", "KeyGimbalAngle")
        for (fieldName in candidates) {
            val keyInfo = runCatching { gimbalKeyClass.getField(fieldName).get(null) }.getOrNull()
                ?: continue
            val key = runCatching {
                reflectCreateKey(keyInfo, ComponentIndexType.LEFT_OR_MAIN)
            }.getOrNull() ?: continue

            val km = KeyManager.getInstance()
            val method = km.javaClass.methods
                .firstOrNull { it.name == "performAction" && it.parameterCount == 3 }
                ?: continue
            val callbackType = method.parameterTypes[2]
            val proxy = Proxy.newProxyInstance(callbackType.classLoader, arrayOf(callbackType)) { _, m, _ ->
                if (m.name == "onFailure") onLog("gimbalVelocityKey $fieldName: callback errore")
                null
            }
            runCatching { method.invoke(km, key, rotation, proxy) }.onSuccess { return }
            onLog("$fieldName velocity fallito, provo prossimo")
        }
        onLog("setGimbalVelocityViaKey: tutti i candidati falliti")
    }

    /**
     * Restituisce il pitch corrente del gimbal in gradi, o null se non disponibile.
     */
    fun getCurrentGimbalPitch(): Double? = runCatching {
        val gimbalKeyClass = Class.forName("dji.sdk.keyvalue.key.GimbalKey")
        val field = gimbalKeyClass.fields.firstOrNull {
            it.name.equals("KeyGimbalAttitude", ignoreCase = true) ||
            it.name.contains("Attitude", ignoreCase = true)
        } ?: return@runCatching null
        val keyInfo = field.get(null) ?: return@runCatching null
        val key = reflectCreateKey(keyInfo, ComponentIndexType.LEFT_OR_MAIN)
        @Suppress("UNCHECKED_CAST")
        val attitude = KeyManager.getInstance().getValue(key as DJIKey<Any>) ?: return@runCatching null
        attitude.javaClass.methods
            .firstOrNull { it.name == "getPitch" && it.parameterCount == 0 }
            ?.invoke(attitude).let { (it as? Number)?.toDouble() }
    }.getOrNull()
}
