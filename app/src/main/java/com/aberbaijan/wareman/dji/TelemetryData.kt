/*package com.aberbaijan.wareman.dji

data class TelemetryData(
    val registered: Boolean = false,
    val connected: Boolean = false,
    val productType: String = "Nessuno",
    val isFlying: Boolean = false,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val altitude: Double? = null,
    val pitch: Double? = null,
    val roll: Double? = null,
    val yaw: Double? = null,
    val velocityX: Double? = null,
    val velocityY: Double? = null,
    val velocityZ: Double? = null,
    val gpsSatellites: Int? = null,
    val gpsSignal: String? = null,
    val flightMode: String? = null
) {
    fun toPrettyText(): String = buildString {
        appendLine("SDK registrato: ${yesNo(registered)}")
        appendLine("Prodotto connesso: ${yesNo(connected)}")
        appendLine("Tipo prodotto: $productType")
        appendLine("In volo: ${yesNo(isFlying)}")
        appendLine("Modalità volo: ${flightMode ?: "-"}")
        appendLine("GPS satelliti: ${gpsSatellites?.toString() ?: "-"}")
        appendLine("Segnale GPS: ${gpsSignal ?: "-"}")
        appendLine("Posizione: ${format(latitude)}, ${format(longitude)}")
        appendLine("Altitudine: ${format(altitude)} m")
        appendLine("Assetto (pitch/roll/yaw): ${format(pitch)} / ${format(roll)} / ${format(yaw)}")
        appendLine("Velocità NED (x/y/z): ${format(velocityX)} / ${format(velocityY)} / ${format(velocityZ)} m/s")
    }.trim()

    private fun yesNo(value: Boolean): String = if (value) "SI" else "NO"

    private fun format(value: Double?): String =
        value?.let { String.format(java.util.Locale.US, "%.5f", it) } ?: "-"
}
*/

package com.aberbaijan.wareman.dji

data class TelemetryData(
    val registered: Boolean = false,
    val connected: Boolean = false,
    val productType: String = "Nessuno",
    val isFlying: Boolean = false,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val altitude: Double? = null,
    val pitch: Double? = null,
    val roll: Double? = null,
    val yaw: Double? = null,
    val velocityX: Double? = null,
    val velocityY: Double? = null,
    val velocityZ: Double? = null,
    val gpsSatellites: Int? = null,
    val gpsSignal: String? = null,
    val flightMode: String? = null,
    val batteryPercent: Int? = null   // ← nuovo campo batteria
)