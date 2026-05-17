package com.aberbaijan.wareman

import kotlinx.serialization.Serializable

@Serializable
data class MissionStatus(
    val active: Boolean,
    val fileName: String?,
    /** Valore enum del SDK: EXECUTING, PAUSED, INTERRUPTED, FINISHED, ecc. */
    val state: String?,
    val currentWaypointIndex: Int?,
    val totalWaypoints: Int?,
    /** 0.0–100.0, null se non disponibile */
    val progressPercent: Float?
)

@Serializable
data class MissionFileInfo(
    val name: String,
    val sizeBytes: Long,
    val lastModifiedMs: Long
)

@Serializable
data class LatLon(val lat: Double, val lon: Double)

// ── Scheduling ────────────────────────────────────────────────────────────────

@Serializable
enum class ScheduleType { DAILY, INTERVAL }

/**
 * Rappresenta uno schedule persistito su disco.
 * Non modificare direttamente: usare MissionScheduler.
 */
@Serializable
data class MissionSchedule(
    val id: String,
    val missionFileName: String,
    /** Etichetta leggibile (es. "Pattuglia notturna"). */
    val label: String = "",
    val type: ScheduleType,
    val enabled: Boolean = true,
    /** Solo per DAILY: orario nel formato "HH:MM". */
    val timeHHMM: String = "06:00",
    /** Solo per DAILY: giorni della settimana ISO (1=Lun … 7=Dom). Vuoto = ogni giorno. */
    val daysOfWeek: List<Int> = emptyList(),
    /** Solo per INTERVAL: minuti tra un'esecuzione e la successiva. */
    val intervalMinutes: Int = 240,
    val nextRunMs: Long = 0L,
    val lastRunMs: Long = 0L,
    val lastRunResult: String = ""
)

/** Corpo della richiesta POST /schedule/create. */
@Serializable
data class MissionScheduleRequest(
    val missionFileName: String,
    val label: String = "",
    /** "DAILY" oppure "INTERVAL". */
    val type: String = "DAILY",
    val timeHHMM: String = "06:00",
    val daysOfWeek: List<Int> = emptyList(),
    val intervalMinutes: Int = 240
)

/**
 * Corpo della richiesta POST /mission/generate.
 *
 * [perimeter]      Vertici del perimetro dell'edificio in ordine (orario o antiorario).
 *                  Almeno 3 punti. Non serve chiudere il poligono (l'ultimo punto si
 *                  ricollega automaticamente al primo).
 * [altitude]       Altezza di volo in metri, relativa al punto di decollo.
 * [offsetMeters]   Distanza dal muro in metri. 0 = vola esattamente sui vertici forniti.
 * [speed]          Velocità di crociera m/s (default 8).
 * [finishAction]      Cosa fare alla fine: "goHome" | "hover" | "autoLand" (default "autoLand").
 * [takeOffHeight]     Altezza di sicurezza per il decollo/transito tra waypoint (default 20 m).
 * [droneEnumValue]    Codice drone DJI: 77 = Mavic 3E/3T, 67 = M30/M30T, 89 = M350 RTK,
 *                     60 = M300 RTK. Il drone accetta la missione anche con valore errato,
 *                     ma alcune animazioni nell'app DJI potrebbero essere sbagliate.
 * [landingDescentAltM] Se > 0, aggiunge un waypoint di discesa alla quota indicata (in metri
 *                     relativi al punto di decollo) prima dell'azione finale. Utile sui droni
 *                     DJI che ignorano "autoLand" e usano RTH: scendendo a bassa quota durante
 *                     la missione si evita la salita improvvisa alla fine. Default 5.0 m.
 */
@Serializable
data class MissionGenerateRequest(
    val name: String,
    val altitude: Double,
    val perimeter: List<LatLon>,
    val offsetMeters: Double = 5.0,
    val speed: Double = 8.0,
    val finishAction: String = "autoLand",
    val takeOffHeight: Double = 20.0,
    val droneEnumValue: Int = 77,
    /**
     * Se true, scatta una foto all'arrivo di ogni waypoint.
     * La camera viene prima orientata a [gimbalPitchDeg] gradi.
     */
    val photoAtWaypoints: Boolean = false,
    /**
     * Angolo del gimbal prima di scattare.
     * 0 = orizzontale (guarda la facciata), -90 = nadir (guarda giù),
     * -30 = default consigliato per ispezione facciata edificio.
     */
    val gimbalPitchDeg: Double = -30.0,
    /** Quota (m) del waypoint di discesa finale. 0 = disabilitato. */
    val landingDescentAltM: Double = 1.0
)
