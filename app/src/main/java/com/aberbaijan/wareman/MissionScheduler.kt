package com.aberbaijan.wareman

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.Calendar
import java.util.UUID

/**
 * Gestisce gli schedule delle missioni ricorrenti.
 *
 * Persistenza: file JSON in context.filesDir/mission_schedules.json
 * Allarmi:     AlarmManager con setAndAllowWhileIdle — nessuna permission speciale,
 *              precisione sufficiente per sorveglianza (~1-2 min di scarto accettabile).
 *
 * Inizializzare con MissionScheduler.init(context) in WareManApp.onCreate().
 */
object MissionScheduler {

    const val ACTION_MISSION_ALARM = "com.aberbaijan.wareman.MISSION_ALARM"
    const val EXTRA_SCHEDULE_ID    = "schedule_id"

    private const val TAG           = "MissionScheduler"
    private const val SCHEDULES_FILE = "mission_schedules.json"

    private val json = Json { prettyPrint = false; ignoreUnknownKeys = true }

    private lateinit var appContext: Context
    private val schedules = mutableMapOf<String, MissionSchedule>()  // id → schedule

    // ── Init ──────────────────────────────────────────────────────────────────

    fun init(context: Context) {
        appContext = context.applicationContext
        loadFromDisk()
        // Ri-registra gli allarmi attivi (necessario dopo reboot o restart app)
        schedules.values.filter { it.enabled }.forEach { reschedule(it) }
        Log.d(TAG, "Inizializzato con ${schedules.size} schedule")
    }

    // ── CRUD ──────────────────────────────────────────────────────────────────

    fun getAll(): List<MissionSchedule> = synchronized(schedules) {
        schedules.values.toList().sortedBy { it.label.ifBlank { it.id } }
    }

    fun get(id: String): MissionSchedule? = synchronized(schedules) { schedules[id] }

    fun create(req: MissionScheduleRequest): Result<MissionSchedule> = runCatching {
        val type = ScheduleType.valueOf(req.type.uppercase())
        validateFileName(req.missionFileName)
        if (type == ScheduleType.DAILY) validateTime(req.timeHHMM)
        if (type == ScheduleType.INTERVAL) require(req.intervalMinutes >= 1) {
            "intervalMinutes deve essere >= 1"
        }

        val schedule = MissionSchedule(
            id               = UUID.randomUUID().toString(),
            missionFileName  = req.missionFileName,
            label            = req.label,
            type             = type,
            enabled          = true,
            timeHHMM         = req.timeHHMM,
            daysOfWeek       = req.daysOfWeek,
            intervalMinutes  = req.intervalMinutes,
            nextRunMs        = computeNextRun(
                type, req.timeHHMM, req.daysOfWeek, req.intervalMinutes
            )
        )

        synchronized(schedules) { schedules[schedule.id] = schedule }
        saveToDisk()
        reschedule(schedule)
        Log.d(TAG, "Schedule creato: ${schedule.id} — prossima esecuzione: ${formatMs(schedule.nextRunMs)}")
        schedule
    }

    fun setEnabled(id: String, enabled: Boolean): Result<MissionSchedule> = runCatching {
        val existing = synchronized(schedules) { schedules[id] }
            ?: error("Schedule '$id' non trovato")
        val updated = existing.copy(enabled = enabled,
            nextRunMs = if (enabled) computeNextRun(existing) else existing.nextRunMs)
        synchronized(schedules) { schedules[id] = updated }
        saveToDisk()
        if (enabled) reschedule(updated) else cancelAlarm(id)
        updated
    }

    fun delete(id: String): Result<Unit> = runCatching {
        synchronized(schedules) {
            schedules.remove(id) ?: error("Schedule '$id' non trovato")
        }
        cancelAlarm(id)
        saveToDisk()
        Log.d(TAG, "Schedule eliminato: $id")
    }

    // ── Esecuzione missione (chiamata da MissionAlarmReceiver) ────────────────

    fun onAlarmFired(id: String) {
        val schedule = synchronized(schedules) { schedules[id] } ?: run {
            Log.w(TAG, "Allarme per schedule sconosciuto: $id")
            return
        }
        if (!schedule.enabled) return

        Log.d(TAG, "Allarme scattato per schedule '${schedule.label}' — missione: ${schedule.missionFileName}")

        val droneController = (appContext as? WareManApp)?.droneController
        if (droneController == null) {
            Log.w(TAG, "DroneController non disponibile, missione non avviata")
            updateAfterRun(schedule, "ERRORE: DroneController non disponibile")
            return
        }

        val logs = mutableListOf<String>()
        val result = droneController.startMissionByName(schedule.missionFileName) { logs.add(it) }
        val resultMsg = if (result.isSuccess) "OK" else "ERRORE: ${result.exceptionOrNull()?.message}"
        Log.d(TAG, "Missione '${schedule.missionFileName}': $resultMsg")

        updateAfterRun(schedule, resultMsg)
    }

    // ── Helpers interni ───────────────────────────────────────────────────────

    private fun updateAfterRun(schedule: MissionSchedule, resultMsg: String) {
        val next = computeNextRun(schedule)
        val updated = schedule.copy(
            lastRunMs     = System.currentTimeMillis(),
            lastRunResult = resultMsg,
            nextRunMs     = next
        )
        synchronized(schedules) { schedules[schedule.id] = updated }
        saveToDisk()
        if (schedule.enabled) reschedule(updated)
    }

    private fun reschedule(schedule: MissionSchedule) {
        val alarmManager = appContext.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val intent = Intent(appContext, MissionAlarmReceiver::class.java).apply {
            action = ACTION_MISSION_ALARM
            putExtra(EXTRA_SCHEDULE_ID, schedule.id)
        }
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M)
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        else
            PendingIntent.FLAG_UPDATE_CURRENT

        val pi = PendingIntent.getBroadcast(appContext, schedule.id.hashCode(), intent, flags)
        alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, schedule.nextRunMs, pi)
        Log.d(TAG, "Allarme impostato per '${schedule.label}': ${formatMs(schedule.nextRunMs)}")
    }

    private fun cancelAlarm(id: String) {
        val alarmManager = appContext.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val intent = Intent(appContext, MissionAlarmReceiver::class.java).apply {
            action = ACTION_MISSION_ALARM
        }
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M)
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        else
            PendingIntent.FLAG_UPDATE_CURRENT

        val pi = PendingIntent.getBroadcast(appContext, id.hashCode(), intent, flags)
        alarmManager.cancel(pi)
    }

    // ── Calcolo prossima esecuzione ───────────────────────────────────────────

    private fun computeNextRun(schedule: MissionSchedule) =
        computeNextRun(schedule.type, schedule.timeHHMM, schedule.daysOfWeek, schedule.intervalMinutes)

    private fun computeNextRun(
        type: ScheduleType,
        timeHHMM: String,
        daysOfWeek: List<Int>,
        intervalMinutes: Int
    ): Long {
        val now = System.currentTimeMillis()
        return when (type) {
            ScheduleType.INTERVAL -> now + intervalMinutes * 60_000L
            ScheduleType.DAILY -> {
                val (hh, mm) = timeHHMM.split(":").map { it.trim().toInt() }
                val cal = Calendar.getInstance().apply {
                    set(Calendar.HOUR_OF_DAY, hh)
                    set(Calendar.MINUTE, mm)
                    set(Calendar.SECOND, 0)
                    set(Calendar.MILLISECOND, 0)
                }
                // Se l'orario di oggi è già passato, parti da domani
                if (cal.timeInMillis <= now) cal.add(Calendar.DAY_OF_YEAR, 1)
                // Se c'è un filtro sui giorni, avanza finché non si trova un giorno valido
                if (daysOfWeek.isNotEmpty()) {
                    var attempts = 0
                    while (cal.isoWeekday() !in daysOfWeek && attempts < 8) {
                        cal.add(Calendar.DAY_OF_YEAR, 1)
                        attempts++
                    }
                }
                cal.timeInMillis
            }
        }
    }

    /** Giorno ISO: 1=Lun, 2=Mar, … 7=Dom (Calendar usa 1=Dom, 2=Lun, …, 7=Sab) */
    private fun Calendar.isoWeekday(): Int = when (get(Calendar.DAY_OF_WEEK)) {
        Calendar.MONDAY    -> 1
        Calendar.TUESDAY   -> 2
        Calendar.WEDNESDAY -> 3
        Calendar.THURSDAY  -> 4
        Calendar.FRIDAY    -> 5
        Calendar.SATURDAY  -> 6
        Calendar.SUNDAY    -> 7
        else               -> 1
    }

    // ── Persistenza ───────────────────────────────────────────────────────────

    private fun schedulesFile() = File(appContext.filesDir, SCHEDULES_FILE)

    private fun loadFromDisk() {
        val file = schedulesFile()
        if (!file.exists()) return
        runCatching {
            val list = json.decodeFromString<List<MissionSchedule>>(file.readText())
            synchronized(schedules) {
                schedules.clear()
                list.forEach { schedules[it.id] = it }
            }
        }.onFailure { Log.w(TAG, "Errore lettura schedules: ${it.message}") }
    }

    private fun saveToDisk() {
        runCatching {
            val list = synchronized(schedules) { schedules.values.toList() }
            schedulesFile().writeText(json.encodeToString(list))
        }.onFailure { Log.w(TAG, "Errore scrittura schedules: ${it.message}") }
    }

    // ── Validazione ───────────────────────────────────────────────────────────

    private fun validateFileName(name: String) {
        require(name.isNotBlank()) { "missionFileName non può essere vuoto" }
        require(name.endsWith(".kmz", ignoreCase = true)) { "missionFileName deve terminare con .kmz" }
    }

    private fun validateTime(timeHHMM: String) {
        val parts = timeHHMM.split(":")
        require(parts.size == 2) { "timeHHMM deve essere nel formato HH:MM" }
        val hh = parts[0].trim().toIntOrNull() ?: error("Ore non valide in '$timeHHMM'")
        val mm = parts[1].trim().toIntOrNull() ?: error("Minuti non validi in '$timeHHMM'")
        require(hh in 0..23) { "Ore fuori range: $hh" }
        require(mm in 0..59) { "Minuti fuori range: $mm" }
    }

    private fun formatMs(ms: Long): String {
        if (ms == 0L) return "non impostata"
        return java.text.SimpleDateFormat("dd/MM/yyyy HH:mm", java.util.Locale.ITALY)
            .format(java.util.Date(ms))
    }
}
