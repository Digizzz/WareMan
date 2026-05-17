package com.aberbaijan.wareman

import kotlinx.serialization.Serializable

@Serializable
data class TelemetryDto(
    val registered: Boolean,
    val connected: Boolean,
    val productType: String,
    val isFlying: Boolean,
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
    val batteryPercent: Int? = null
)

@Serializable
data class SimpleResult(
    val success: Boolean,
    val message: String
)