package com.aberbaijan.wareman

import com.aberbaijan.wareman.dji.DroneController
import io.ktor.http.*
import io.ktor.http.content.*
import io.ktor.serialization.kotlinx.json.*
import io.ktor.server.application.*
import io.ktor.server.cio.*
import io.ktor.server.engine.*
import io.ktor.server.plugins.contentnegotiation.*
import io.ktor.server.plugins.cors.routing.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import io.ktor.server.websocket.*
import io.ktor.websocket.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface
import kotlin.collections.mapOf

class LocalApiServer(
    private val port: Int,
    private val droneController: DroneController
) {
    private var server: EmbeddedServer<CIOApplicationEngine, CIOApplicationEngine.Configuration>? = null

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

    fun start() {
        if (server != null) return

        server = embeddedServer(CIO, port = port, host = "0.0.0.0") {
            install(CORS) {
                anyHost()
                allowHeader(HttpHeaders.ContentType)
                allowMethod(HttpMethod.Get)
                allowMethod(HttpMethod.Post)
                allowMethod(HttpMethod.Options)
            }

            install(ContentNegotiation) {
                json()
            }

            install(WebSockets) {
                pingPeriodMillis = 20_000
                timeoutMillis = 20_000
                maxFrameSize = Long.MAX_VALUE
                masking = false
            }

            routing {
                get("/health") {
                    call.respond(mapOf("status" to "ok", "service" to "WareMan local API"))
                }

                get("/debug/sdk-methods") {
                    val result = mutableMapOf<String, String>()

                    // Metodi SDKManager
                    val sdkManager = dji.v5.manager.SDKManager.getInstance()
                    var cls: Class<*>? = sdkManager.javaClass
                    val sdkMethods = mutableListOf<String>()
                    while (cls != null) {
                        cls.declaredMethods.forEach { m ->
                            sdkMethods.add("${cls!!.simpleName}.${m.name}(${m.parameterTypes.joinToString { it.simpleName }})")
                        }
                        cls = cls.superclass
                    }
                    result["sdkManagerMethods"] = sdkMethods.sorted().joinToString("\n")

                    // Metodi LiveStreamManager
                    runCatching {
                        val mediaCenterClass = Class.forName("dji.v5.manager.datacenter.MediaDataCenter")
                        val mediaCenter = mediaCenterClass.getMethod("getInstance").invoke(null)!!
                        var lsmCls: Class<*>? = mediaCenter.javaClass
                        val mcMethods = mutableListOf<String>()
                        while (lsmCls != null) {
                            lsmCls.declaredMethods.forEach { m ->
                                mcMethods.add("${lsmCls!!.simpleName}.${m.name}(${m.parameterTypes.joinToString { it.simpleName }})")
                            }
                            lsmCls = lsmCls.superclass
                        }
                        result["mediaCenterMethods"] = mcMethods.sorted().joinToString("\n")

                        runCatching {
                            val lsm = mediaCenter.javaClass.declaredMethods
                                .firstOrNull { it.name == "getLiveStreamManager" }
                                ?.also { it.isAccessible = true }?.invoke(mediaCenter)
                            if (lsm != null) {
                                val lsmMethods2 = mutableListOf<String>()
                                var c: Class<*>? = lsm.javaClass
                                while (c != null) {
                                    c.declaredMethods.forEach { m ->
                                        lsmMethods2.add("${c!!.simpleName}.${m.name}(${m.parameterTypes.joinToString { it.simpleName }})")
                                    }
                                    c = c.superclass
                                }
                                result["liveStreamManagerMethods"] = lsmMethods2.sorted().joinToString("\n")
                            } else {
                                result["liveStreamManagerMethods"] = "null"
                            }
                        }.onFailure { result["liveStreamManagerError"] = it.message ?: "?" }
                    }.onFailure { result["mediaCenterError"] = it.message ?: "?" }

                    // Classi Settings disponibili
                    val settingsClasses = listOf(
                        "dji.v5.manager.datacenter.livestream.LiveStreamSettings\$Builder",
                        "dji.v5.manager.datacenter.livestream.settings.RtspSettings\$Builder",
                        "dji.v5.manager.datacenter.livestream.settings.RtmpSettings\$Builder"
                    )
                    for (name in settingsClasses) {
                        runCatching {
                            val c = Class.forName(name)
                            result["builder_$name"] = c.methods.map {
                                "${it.name}(${it.parameterTypes.joinToString { p -> p.simpleName }})"
                            }.sorted().joinToString("\n")
                        }.onFailure {
                            result["builder_$name"] = "NOT FOUND: ${it.message}"
                        }
                    }

                    call.respond(result)
                }

                get("/telemetry") {
                    try {
                        val t = droneController.readTelemetry()
                        val dto = TelemetryDto(
                            registered = t.registered,
                            connected = t.connected,
                            productType = t.productType,
                            isFlying = t.isFlying,
                            latitude = t.latitude,
                            longitude = t.longitude,
                            altitude = t.altitude,
                            pitch = t.pitch,
                            roll = t.roll,
                            yaw = t.yaw,
                            velocityX = t.velocityX,
                            velocityY = t.velocityY,
                            velocityZ = t.velocityZ,
                            gpsSatellites = t.gpsSatellites,
                            gpsSignal = t.gpsSignal,
                            flightMode = t.flightMode,
                            batteryPercent = t.batteryPercent
                        )
                        call.respond(dto)
                    } catch (e: Exception) {
                        call.respond(
                            HttpStatusCode.InternalServerError,
                            mapOf("error" to (e.message ?: "unknown"))
                        )
                    }
                }

                get("/battery") {
                    val t = droneController.readTelemetry()
                    call.respond(mapOf("batteryPercent" to t.batteryPercent))
                }

                post("/mission/pause") {
                    val logs = mutableListOf<String>()
                    val result = droneController.pauseMission { logs.add(it) }

                    if (result.isSuccess) {
                        call.respond(
                            SimpleResult(
                                true,
                                logs.joinToString("\n").ifBlank { "Mission paused" })
                        )
                    } else {
                        call.respond(
                            HttpStatusCode.InternalServerError,
                            SimpleResult(
                                false,
                                result.exceptionOrNull()?.message ?: "pauseMission failed"
                            )
                        )
                    }
                }

                post("/mission/resume") {
                    val logs = mutableListOf<String>()
                    val result = droneController.resumeMission { logs.add(it) }

                    if (result.isSuccess) {
                        call.respond(
                            SimpleResult(
                                true,
                                logs.joinToString("\n").ifBlank { "Mission resumed" })
                        )
                    } else {
                        call.respond(
                            HttpStatusCode.InternalServerError,
                            SimpleResult(
                                false,
                                result.exceptionOrNull()?.message ?: "resumeMission failed"
                            )
                        )
                    }
                }

                get("/mission/folder") {
                    val folder = droneController.getSuggestedMissionFolder()
                    call.respond(mapOf("path" to folder.absolutePath))
                }

                /** Stato completo della missione corrente (stato SDK, waypoint, progresso). */
                get("/mission/status") {
                    call.respond(droneController.getMissionStatus())
                }

                /** Elenco dei file KMZ presenti nella cartella missioni. */
                get("/mission/list") {
                    call.respond(droneController.listMissionFiles())
                }

                /**
                 * Avvia una missione già presente nella cartella missioni per nome.
                 * Body JSON: { "filename": "mia_missione.kmz" }
                 */
                post("/mission/start") {
                    val body = runCatching { call.receive<Map<String, String>>() }.getOrDefault(emptyMap())
                    val filename = body["filename"].orEmpty()
                    if (filename.isBlank()) {
                        call.respond(
                            HttpStatusCode.BadRequest,
                            SimpleResult(false, "Campo 'filename' obbligatorio")
                        )
                        return@post
                    }
                    val logs = mutableListOf<String>()
                    val result = droneController.startMissionByName(filename) { logs.add(it) }
                    if (result.isSuccess) {
                        call.respond(SimpleResult(true, logs.joinToString("\n").ifBlank { "Mission started: $filename" }))
                    } else {
                        call.respond(
                            HttpStatusCode.InternalServerError,
                            SimpleResult(false, result.exceptionOrNull()?.message ?: "startMissionByName failed")
                        )
                    }
                }

                post("/mission/stop") {
                    val body = runCatching { call.receive<Map<String, String>>() }.getOrDefault(emptyMap())
                    val filename = body["filename"].orEmpty()
                    val logs = mutableListOf<String>()
                    val result = droneController.stopMission(filename) { logs.add(it) }
                    if (result.isSuccess) {
                        call.respond(
                            SimpleResult(true, logs.joinToString("\n").ifBlank { "Mission stopped" })
                        )
                    } else {
                        call.respond(
                            HttpStatusCode.InternalServerError,
                            SimpleResult(false, result.exceptionOrNull()?.message ?: "stopMission failed")
                        )
                    }
                }

                post("/mission/upload") {
                    val multipart = call.receiveMultipart()
                    val missionFolder = droneController.getSuggestedMissionFolder()
                    var savedFile: File? = null
                    var partError: String? = null

                    multipart.forEachPart { part ->
                        if (part is PartData.FileItem) {
                            val name = File(part.originalFileName ?: "mission_${System.currentTimeMillis()}.kmz").name
                            val dest = File(missionFolder, name)
                            try {
                                part.streamProvider().use { input ->
                                    dest.outputStream().use { output -> input.copyTo(output) }
                                }
                                savedFile = dest
                            } catch (e: Exception) {
                                partError = e.message
                            }
                        }
                        part.dispose()
                    }

                    val file = savedFile
                    if (file == null) {
                        call.respond(
                            HttpStatusCode.BadRequest,
                            SimpleResult(false, partError ?: "No KMZ file received in multipart body")
                        )
                        return@post
                    }

                    val logs = mutableListOf<String>()
                    val result = droneController.uploadAndStartMission(file.absolutePath) { logs.add(it) }
                    if (result.isSuccess) {
                        call.respond(
                            SimpleResult(true, logs.joinToString("\n").ifBlank { "Mission uploaded and started: ${file.name}" })
                        )
                    } else {
                        call.respond(
                            HttpStatusCode.InternalServerError,
                            SimpleResult(false, result.exceptionOrNull()?.message ?: "uploadAndStartMission failed")
                        )
                    }
                }

                /**
                 * Genera automaticamente un file KMZ per una missione perimetrale
                 * attorno a un edificio e lo salva nella cartella missioni.
                 *
                 * Body JSON: MissionGenerateRequest
                 * Risposta: { filename, path, waypointCount, distanceM, durationS }
                 */
                post("/mission/generate") {
                    val req = runCatching { call.receive<MissionGenerateRequest>() }.getOrElse {
                        call.respond(
                            HttpStatusCode.BadRequest,
                            SimpleResult(false, "Body JSON non valido: ${it.message}")
                        )
                        return@post
                    }

                    if (req.name.isBlank()) {
                        call.respond(HttpStatusCode.BadRequest, SimpleResult(false, "'name' obbligatorio"))
                        return@post
                    }
                    if (req.perimeter.size < 3) {
                        call.respond(
                            HttpStatusCode.BadRequest,
                            SimpleResult(false, "Servono almeno 3 punti nel perimetro (ricevuti ${req.perimeter.size})")
                        )
                        return@post
                    }
                    if (req.altitude <= 0) {
                        call.respond(HttpStatusCode.BadRequest, SimpleResult(false, "'altitude' deve essere > 0"))
                        return@post
                    }

                    val finishAction = KmzGenerator.FinishAction.entries
                        .firstOrNull { it.wpml == req.finishAction }
                        ?: KmzGenerator.FinishAction.AUTO_LAND

                    val result = runCatching {
                        val waypoints = KmzGenerator.buildPerimeterWaypoints(
                            corners = req.perimeter.map { Pair(it.lat, it.lon) },
                            altitudeM = req.altitude,
                            offsetMeters = req.offsetMeters
                        )
                        val params = KmzGenerator.MissionParams(
                            name = req.name,
                            waypoints = waypoints,
                            speedMs = req.speed,
                            finishAction = finishAction,
                            takeOffSecurityHeightM = req.takeOffHeight,
                            droneEnumValue = req.droneEnumValue,
                            photoAtWaypoints = req.photoAtWaypoints,
                            gimbalPitchDeg = req.gimbalPitchDeg,
                            landingDescentAltM = req.landingDescentAltM
                        )
                        val folder = droneController.getSuggestedMissionFolder()
                        val file = KmzGenerator.generate(params, folder)
                        Triple(file, waypoints.size, params)
                    }

                    if (result.isSuccess) {
                        val (file, wpCount, params) = result.getOrThrow()
                        val distM = params.waypoints
                            .zipWithNext { a, b ->
                                val dlat = (a.lat - b.lat) * 111_320.0
                                val dlon = (a.lon - b.lon) * 111_320.0 * kotlin.math.cos(Math.toRadians(a.lat))
                                kotlin.math.sqrt(dlat * dlat + dlon * dlon)
                            }.sum()
                        val durS = if (params.speedMs > 0) (distM / params.speedMs).toLong() else 0L
                        call.respond(
                            mapOf(
                                "success"       to "true",
                                "filename"      to file.name,
                                "path"          to file.absolutePath,
                                "waypointCount" to wpCount.toString(),
                                "distanceM"     to "%.1f".format(distM),
                                "durationS"     to durS.toString()
                            )
                        )
                    } else {
                        call.respond(
                            HttpStatusCode.InternalServerError,
                            SimpleResult(false, result.exceptionOrNull()?.message ?: "Generazione KMZ fallita")
                        )
                    }
                }

                /**
                 * WebSocket missione: invia MissionStatus ogni secondo.
                 * Quando non c'è nessuna missione attiva manda comunque { active: false }.
                 */
                webSocket("/ws/mission") {
                    while (isActive) {
                        send(Frame.Text(Json.encodeToString(droneController.getMissionStatus())))
                        delay(1000)
                    }
                }

                webSocket("/ws/telemetry") {
                    while (isActive) {
                        val t = droneController.readTelemetry()
                        val dto = TelemetryDto(
                            registered = t.registered,
                            connected = t.connected,
                            productType = t.productType,
                            isFlying = t.isFlying,
                            latitude = t.latitude,
                            longitude = t.longitude,
                            altitude = t.altitude,
                            pitch = t.pitch,
                            roll = t.roll,
                            yaw = t.yaw,
                            velocityX = t.velocityX,
                            velocityY = t.velocityY,
                            velocityZ = t.velocityZ,
                            gpsSatellites = t.gpsSatellites,
                            gpsSignal = t.gpsSignal,
                            flightMode = t.flightMode,
                            batteryPercent = t.batteryPercent
                        )
                        send(Frame.Text(Json.encodeToString(dto)))
                        delay(500)
                    }
                }

                // ── Schedule missioni ricorrenti ──────────────────────────────

                /** Lista tutti gli schedule configurati. */
                get("/schedule/list") {
                    call.respond(MissionScheduler.getAll())
                }

                /**
                 * Crea un nuovo schedule.
                 * Body: MissionScheduleRequest
                 * Esempio DAILY:    { "missionFileName":"x.kmz", "type":"DAILY",    "timeHHMM":"06:00", "daysOfWeek":[1,2,3,4,5] }
                 * Esempio INTERVAL: { "missionFileName":"x.kmz", "type":"INTERVAL", "intervalMinutes":120 }
                 */
                post("/schedule/create") {
                    val req = runCatching { call.receive<MissionScheduleRequest>() }.getOrElse {
                        call.respond(HttpStatusCode.BadRequest,
                            SimpleResult(false, "Body non valido: ${it.message}"))
                        return@post
                    }
                    val result = MissionScheduler.create(req)
                    if (result.isSuccess) {
                        call.respond(result.getOrThrow())
                    } else {
                        call.respond(HttpStatusCode.BadRequest,
                            SimpleResult(false, result.exceptionOrNull()?.message ?: "Creazione fallita"))
                    }
                }

                /** Restituisce un singolo schedule per ID. */
                get("/schedule/{id}") {
                    val id = call.parameters["id"] ?: return@get call.respond(
                        HttpStatusCode.BadRequest, SimpleResult(false, "ID mancante"))
                    val s = MissionScheduler.get(id)
                    if (s != null) call.respond(s)
                    else call.respond(HttpStatusCode.NotFound, SimpleResult(false, "Schedule '$id' non trovato"))
                }

                /** Abilita uno schedule. */
                post("/schedule/{id}/enable") {
                    val id = call.parameters["id"] ?: return@post call.respond(
                        HttpStatusCode.BadRequest, SimpleResult(false, "ID mancante"))
                    val result = MissionScheduler.setEnabled(id, true)
                    if (result.isSuccess) call.respond(result.getOrThrow())
                    else call.respond(HttpStatusCode.NotFound,
                        SimpleResult(false, result.exceptionOrNull()?.message ?: "Errore"))
                }

                /** Disabilita uno schedule (allarme cancellato, dati mantenuti). */
                post("/schedule/{id}/disable") {
                    val id = call.parameters["id"] ?: return@post call.respond(
                        HttpStatusCode.BadRequest, SimpleResult(false, "ID mancante"))
                    val result = MissionScheduler.setEnabled(id, false)
                    if (result.isSuccess) call.respond(result.getOrThrow())
                    else call.respond(HttpStatusCode.NotFound,
                        SimpleResult(false, result.exceptionOrNull()?.message ?: "Errore"))
                }

                /** Elimina uno schedule e cancella il relativo allarme. */
                delete("/schedule/{id}") {
                    val id = call.parameters["id"] ?: return@delete call.respond(
                        HttpStatusCode.BadRequest, SimpleResult(false, "ID mancante"))
                    val result = MissionScheduler.delete(id)
                    if (result.isSuccess) call.respond(SimpleResult(true, "Schedule eliminato"))
                    else call.respond(HttpStatusCode.NotFound,
                        SimpleResult(false, result.exceptionOrNull()?.message ?: "Errore"))
                }

                // ── Fine schedule ─────────────────────────────────────────────

                /**
                 * Debug: elenca tutti i metodi del WaypointMissionManager disponibili a runtime.
                 * Utile con il drone connesso per trovare i nomi esatti dei metodi listener.
                 */
                get("/debug/mission-methods") {
                    val result = mutableMapOf<String, Any>()
                    val candidates = listOf(
                        "dji.v5.manager.aircraft.waypoint3.WaypointMissionManager",
                        "dji.v5.manager.aircraft.waypoint.WaypointMissionManager"
                    )
                    for (className in candidates) {
                        runCatching {
                            val cls = Class.forName(className)
                            val instance = cls.getMethod("getInstance").invoke(null) ?: return@runCatching
                            val methods = mutableListOf<String>()
                            var c: Class<*>? = instance.javaClass
                            while (c != null) {
                                c.declaredMethods.forEach { m ->
                                    methods.add("${c!!.simpleName}.${m.name}(${m.parameterTypes.joinToString { it.simpleName }}): ${m.returnType.simpleName}")
                                }
                                c = c.superclass
                            }
                            result[className] = methods.sorted()
                        }.onFailure { result[className] = "NOT FOUND: ${it.message}" }
                    }
                    call.respond(result)
                }

                /**
                 * Debug: espone GimbalManager dal MediaDataCenter a runtime.
                 * Utile per trovare il tipo runtime di GimbalRotation e i metodi disponibili.
                 */
                get("/debug/gimbal-methods") {
                    val lines = mutableListOf<String>()

                    // Scansiona tutti i campi di GimbalKey e il tipo valore che accettano
                    runCatching {
                        val gimbalKeyClass = Class.forName("dji.sdk.keyvalue.key.GimbalKey")
                        lines += "=== GimbalKey fields ==="
                        gimbalKeyClass.fields.sortedBy { it.name }.forEach { f ->
                            val keyInfo = runCatching { f.get(null) }.getOrNull()
                            // DJIKeyInfo<T> ha un metodo getTypeClass() o simile per ottenere T
                            val valueType = keyInfo?.let { ki ->
                                runCatching {
                                    ki.javaClass.methods
                                        .firstOrNull { m -> m.name in listOf("getValueType","getTypeClass","getType") && m.parameterCount == 0 }
                                        ?.invoke(ki)?.toString()
                                }.getOrNull()
                                ?: runCatching {
                                    ki.javaClass.declaredFields
                                        .firstOrNull { df -> df.name.contains("type", ignoreCase = true) || df.name.contains("clazz", ignoreCase = true) }
                                        ?.also { it.isAccessible = true }
                                        ?.get(ki)?.toString()
                                }.getOrNull()
                            } ?: "?"
                            lines += "${f.name} → valueType=$valueType"
                        }
                    }.onFailure { lines += "GimbalKey ERROR: ${it.message}" }

                    // Prova anche KeyManager.getValue su tutte le chiavi gimbal per vedere quali funzionano
                    runCatching {
                        val gimbalKeyClass = Class.forName("dji.sdk.keyvalue.key.GimbalKey")
                        val km = dji.v5.manager.KeyManager.getInstance()
                        val ktClass = Class.forName("dji.sdk.keyvalue.key.KeyTools")
                        val createKeyMethod = ktClass.methods.firstOrNull { m ->
                            m.name == "createKey" && m.parameterCount == 2 &&
                            m.parameterTypes[1].isAssignableFrom(dji.sdk.keyvalue.value.common.ComponentIndexType::class.java)
                        }
                        val getValueMethod = km.javaClass.methods.firstOrNull { m ->
                            m.name == "getValue" && m.parameterCount == 1
                        }
                        lines += "=== GimbalKey getValue results ==="
                        gimbalKeyClass.fields.sortedBy { it.name }.forEach { f ->
                            val keyInfo = runCatching { f.get(null) }.getOrNull() ?: return@forEach
                            runCatching {
                                val key = createKeyMethod?.invoke(null, keyInfo, dji.sdk.keyvalue.value.common.ComponentIndexType.LEFT_OR_MAIN)
                                val v = getValueMethod?.invoke(km, key)
                                lines += "${f.name} = $v (${v?.javaClass?.name})"
                            }.onFailure { lines += "${f.name} = ERROR: ${it.message}" }
                        }
                    }.onFailure { lines += "getValue scan ERROR: ${it.message}" }

                    call.respondText(lines.joinToString("\n"), ContentType.Text.Plain)
                }

                post("/dji-simulator/start") {
                    data class SimStartBody(
                        val lat: Double = 41.9028,
                        val lon: Double = 12.4964,
                        val satellites: Int = 12
                    )
                    val body = runCatching { call.receive<SimStartBody>() }.getOrDefault(SimStartBody())
                    val logs = mutableListOf<String>()
                    val result = droneController.enableSimulator(body.lat, body.lon, body.satellites) { logs.add(it) }
                    if (result.isSuccess) {
                        call.respond(SimpleResult(true, logs.joinToString("\n").ifBlank { "Simulator started" }))
                    } else {
                        call.respond(
                            HttpStatusCode.InternalServerError,
                            SimpleResult(false, result.exceptionOrNull()?.message ?: "enableSimulator failed")
                        )
                    }
                }

                post("/dji-simulator/stop") {
                    val logs = mutableListOf<String>()
                    val result = droneController.disableSimulator { logs.add(it) }
                    if (result.isSuccess) {
                        call.respond(SimpleResult(true, logs.joinToString("\n").ifBlank { "Simulator stopped" }))
                    } else {
                        call.respond(
                            HttpStatusCode.InternalServerError,
                            SimpleResult(false, result.exceptionOrNull()?.message ?: "disableSimulator failed")
                        )
                    }
                }

                get("/dji-simulator/status") {
                    call.respond(mapOf("enabled" to droneController.isSimulatorEnabled()))
                }

                post("/rtsp/start") {
                    val logs = mutableListOf<String>()
                    val result = droneController.startRtsp(8554) { logs.add(it) }
                    if (result.isSuccess) {
                        val ip = getLocalIpAddress()
                        call.respond(
                            mapOf(
                                "success" to "true",
                                "rtspUrl" to "rtsp://admin:admin123@$ip:8554/streaming/live/1",
                                "log" to logs.joinToString("\n")
                            )
                        )
                    } else {
                        call.respond(
                            HttpStatusCode.InternalServerError,
                            mapOf(
                                "success" to "false",
                                "error" to (result.exceptionOrNull()?.message ?: "startRtsp failed"),
                                "log" to logs.joinToString("\n")
                            )
                        )
                    }
                }

                post("/rtsp/stop") {
                    val logs = mutableListOf<String>()
                    val result = droneController.stopRtsp { logs.add(it) }
                    if (result.isSuccess) {
                        call.respond(mapOf("success" to "true", "message" to "RTSP stopped"))
                    } else {
                        call.respond(
                            HttpStatusCode.InternalServerError,
                            mapOf(
                                "success" to "false",
                                "error" to (result.exceptionOrNull()?.message ?: "stopRtsp failed")
                            )
                        )
                    }
                }

                get("/rtsp/status") {
                    call.respond(
                        mapOf(
                            "streaming" to droneController.isRtspStreaming().toString(),
                            "cameraIndex" to droneController.getRtspCameraIndexName(),
                            "availableCameras" to droneController.availableCameraIndices().joinToString(","),
                            "videoSource" to droneController.getRtspVideoSourceName(),
                            "availableVideoSources" to droneController.availableVideoSources().joinToString(",")
                        )
                    )
                }

                post("/rtsp/camera") {
                    val body = runCatching { call.receive<Map<String, String>>() }.getOrElse {
                        call.respond(HttpStatusCode.BadRequest, mapOf("error" to "Manca 'index' nel body"))
                        return@post
                    }
                    val index = body["index"]
                    if (index.isNullOrBlank()) {
                        call.respond(HttpStatusCode.BadRequest, mapOf("error" to "Manca 'index' nel body"))
                        return@post
                    }
                    val logs = mutableListOf<String>()
                    val result = droneController.switchCamera(index) { logs.add(it) }
                    if (result.isSuccess) {
                        call.respond(mapOf(
                            "success" to "true",
                            "camera" to index,
                            "log" to logs.joinToString("\n")
                        ))
                    } else {
                        call.respond(HttpStatusCode.InternalServerError, mapOf(
                            "success" to "false",
                            "error" to (result.exceptionOrNull()?.message ?: "switchCamera failed"),
                            "log" to logs.joinToString("\n")
                        ))
                    }
                }

                post("/rtsp/source") {
                    val body = runCatching { call.receive<Map<String, String>>() }.getOrElse {
                        call.respond(HttpStatusCode.BadRequest, mapOf("error" to "Manca 'source' nel body"))
                        return@post
                    }
                    val source = body["source"]
                    if (source.isNullOrBlank()) {
                        call.respond(HttpStatusCode.BadRequest, mapOf("error" to "Manca 'source' nel body"))
                        return@post
                    }
                    val logs = mutableListOf<String>()
                    val result = droneController.switchVideoSource(source) { logs.add(it) }
                    if (result.isSuccess) {
                        call.respond(mapOf(
                            "success" to "true",
                            "source" to droneController.getRtspVideoSourceName(),
                            "log" to logs.joinToString("\n")
                        ))
                    } else {
                        call.respond(HttpStatusCode.InternalServerError, mapOf(
                            "success" to "false",
                            "error" to (result.exceptionOrNull()?.message ?: "switchVideoSource failed"),
                            "log" to logs.joinToString("\n")
                        ))
                    }
                }
            }
        }

        // Avvia su un thread daemon dedicato con wait=true.
        // Questo isola completamente qualsiasi eccezione (BindException, ecc.) dal main thread:
        // l'eccezione viene catturata qui, non può propagarsi come RuntimeException in onCreate().
        Thread {
            runCatching {
                server?.start(wait = true)
            }.onFailure { e ->
                android.util.Log.w("LocalApiServer", "Server non avviato (porta $port già in uso?): ${e.message}")
                server = null
            }
        }.apply {
            isDaemon = true
            name = "ktor-main"
            start()
        }
    }

    fun stop() {
        runCatching { server?.stop(1000, 2000) }
        server = null
    }
}
