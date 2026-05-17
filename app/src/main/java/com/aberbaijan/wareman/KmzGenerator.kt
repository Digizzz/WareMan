package com.aberbaijan.wareman

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.*

/**
 * Genera file KMZ compatibili con il formato DJI WPML 1.0.2.
 *
 * Il KMZ prodotto contiene:
 *   wpmz/template.kml   – definizione della missione (letta da DJI Pilot 2 / SDK)
 *   wpmz/waylines.wpml  – dati di esecuzione calcolati (percorso effettivo)
 *
 * Struttura supportata: missione waypoint GPS con altezza relativa al punto di decollo.
 */
object KmzGenerator {

    // ── Tipi pubblici ─────────────────────────────────────────────────────────

    data class Waypoint(val lat: Double, val lon: Double, val altitudeM: Double)

    enum class FinishAction(val wpml: String) {
        GO_HOME("goHome"),
        HOVER("hover"),
        AUTO_LAND("autoLand")
    }

    data class MissionParams(
        val name: String,
        val waypoints: List<Waypoint>,
        val speedMs: Double = 8.0,
        val finishAction: FinishAction = FinishAction.AUTO_LAND,
        val takeOffSecurityHeightM: Double = 20.0,
        val droneEnumValue: Int = 77,
        /** Scatta una foto all'arrivo di ogni waypoint. */
        val photoAtWaypoints: Boolean = false,
        /**
         * Angolo del gimbal in gradi prima di scattare (-90 = nadir/giù,
         * 0 = orizzontale/verso l'edificio, -30 default per ispezione facciata).
         * Ignorato se [photoAtWaypoints] è false.
         */
        val gimbalPitchDeg: Double = -30.0,
        /**
         * Se > 0, aggiunge un waypoint di discesa all'ultima posizione a questa quota
         * (relativa al punto di decollo) prima dell'azione finale. Utile sui firmware DJI
         * che ignorano "autoLand" e fanno RTH: il drone scende durante la missione invece
         * di salire all'altitudine RTH del controller. Default 5.0 m.
         */
        val landingDescentAltM: Double = 1.0
    )

    // ── API pubblica ──────────────────────────────────────────────────────────

    /**
     * Ricava i waypoint di una missione perimetrale dato il contorno di un edificio.
     *
     * I [corners] devono essere i vertici del perimetro in ordine (orario o antiorario);
     * non serve chiudere il poligono. L'ultimo waypoint coincide con il primo per
     * completare il giro.
     *
     * Se [offsetMeters] > 0 il poligono viene espanso verso l'esterno di quella distanza,
     * così il drone vola a [offsetMeters] metri dalle pareti invece che esattamente sopra
     * i vertici forniti.
     */
    fun buildPerimeterWaypoints(
        corners: List<Pair<Double, Double>>,
        altitudeM: Double,
        offsetMeters: Double = 0.0
    ): List<Waypoint> {
        require(corners.size >= 3) { "Servono almeno 3 vertici per definire un perimetro" }
        val polygon = if (offsetMeters > 0.0) offsetPolygon(corners, offsetMeters) else corners
        // Chiude il percorso sul punto di partenza
        return (polygon + polygon.first()).map { (lat, lon) -> Waypoint(lat, lon, altitudeM) }
    }

    /**
     * Genera il file KMZ in [outputDir] e restituisce il [File] creato.
     * Il nome del file è derivato da [MissionParams.name] (caratteri speciali rimossi).
     */
    fun generate(params: MissionParams, outputDir: File): File {
        require(params.waypoints.size >= 2) { "Servono almeno 2 waypoint" }

        // Se richiesto, aggiunge un waypoint di discesa: stessa posizione dell'ultimo WP
        // ma alla quota landingDescentAltM. Serve sui firmware DJI (es. Mavic 3T) che
        // ignorano "autoLand" e scatenano RTH: scendere prima evita la salita improvvisa.
        val effectiveParams = if (params.landingDescentAltM > 0.0) {
            // Sostituisce il closing waypoint (ultimo, stessa posizione di WP0 ma a quota
            // missione) con la quota di discesa finale. Evita il doppio stop alla stessa
            // posizione: il drone scende direttamente durante il rientro verso WP0.
            val mutableWaypoints = params.waypoints.toMutableList()
            mutableWaypoints[mutableWaypoints.lastIndex] =
                mutableWaypoints.last().copy(altitudeM = params.landingDescentAltM)
            params.copy(waypoints = mutableWaypoints)
        } else params

        val safeName = params.name.replace(Regex("[^a-zA-Z0-9_\\-]"), "_")
        val outFile = File(outputDir, "$safeName.kmz")
        val now = System.currentTimeMillis()

        ZipOutputStream(outFile.outputStream().buffered()).use { zip ->
            zip.putNextEntry(ZipEntry("wpmz/template.kml"))
            zip.write(buildTemplateKml(effectiveParams, now).toByteArray(Charsets.UTF_8))
            zip.closeEntry()

            zip.putNextEntry(ZipEntry("wpmz/waylines.wpml"))
            zip.write(buildWaylinesWpml(effectiveParams, now).toByteArray(Charsets.UTF_8))
            zip.closeEntry()
        }
        return outFile
    }

    // ── Generatori XML ────────────────────────────────────────────────────────

    private fun buildTemplateKml(p: MissionParams, ts: Long): String {
        val indent = "      "
        val placemarks = p.waypoints.mapIndexed { i, wp ->
            waypointPlacemark(i, wp, p.speedMs, indent,
                photo = p.photoAtWaypoints, gimbalPitch = p.gimbalPitchDeg)
        }.joinToString("\n")

        return """<?xml version="1.0" encoding="UTF-8"?>
<kml xmlns="http://www.opengis.net/kml/2.2"
     xmlns:wpml="http://www.dji.com/wpmz/1.0.4">
  <Document>
    <wpml:author>WareMan</wpml:author>
    <wpml:createTime>$ts</wpml:createTime>
    <wpml:updateTime>$ts</wpml:updateTime>
    <wpml:missionConfig>
      <wpml:flyToWaylineMode>safely</wpml:flyToWaylineMode>
      <wpml:finishAction>${p.finishAction.wpml}</wpml:finishAction>
      <wpml:exitOnRCLost>goContinue</wpml:exitOnRCLost>
      <wpml:takeOffSecurityHeight>${p.takeOffSecurityHeightM}</wpml:takeOffSecurityHeight>
      <wpml:globalTransitionalSpeed>${p.speedMs}</wpml:globalTransitionalSpeed>
      <wpml:droneInfo>
        <wpml:droneEnumValue>${p.droneEnumValue}</wpml:droneEnumValue>
        <wpml:droneSubEnumValue>0</wpml:droneSubEnumValue>
      </wpml:droneInfo>
    </wpml:missionConfig>
    <Folder>
      <wpml:templateType>waypoint</wpml:templateType>
      <wpml:templateId>0</wpml:templateId>
      <wpml:waylineCoordinateSysParam>
        <wpml:coordinateMode>WGS84</wpml:coordinateMode>
        <wpml:heightMode>relativeToStartPoint</wpml:heightMode>
      </wpml:waylineCoordinateSysParam>
      <wpml:autoFlightSpeed>${p.speedMs}</wpml:autoFlightSpeed>
      <wpml:globalWaypointTurnMode>toPointAndStopWithDiscontinuityCurvature</wpml:globalWaypointTurnMode>
      <wpml:globalUseStraightLine>1</wpml:globalUseStraightLine>
$placemarks
    </Folder>
  </Document>
</kml>"""
    }

    private fun buildWaylinesWpml(p: MissionParams, ts: Long): String {
        val totalDist = totalDistanceM(p.waypoints)
        val durationS = if (p.speedMs > 0) (totalDist / p.speedMs).toLong() else 0L
        val indent = "      "
        val placemarks = p.waypoints.mapIndexed { i, wp ->
            waypointPlacemark(i, wp, p.speedMs, indent, includeRisky = true,
                photo = p.photoAtWaypoints, gimbalPitch = p.gimbalPitchDeg)
        }.joinToString("\n")

        return """<?xml version="1.0" encoding="UTF-8"?>
<kml xmlns="http://www.opengis.net/kml/2.2"
     xmlns:wpml="http://www.dji.com/wpmz/1.0.4">
  <Document>
    <wpml:missionConfig>
      <wpml:flyToWaylineMode>safely</wpml:flyToWaylineMode>
      <wpml:finishAction>${p.finishAction.wpml}</wpml:finishAction>
      <wpml:exitOnRCLost>goContinue</wpml:exitOnRCLost>
      <wpml:takeOffSecurityHeight>${p.takeOffSecurityHeightM}</wpml:takeOffSecurityHeight>
      <wpml:globalTransitionalSpeed>${p.speedMs}</wpml:globalTransitionalSpeed>
      <wpml:droneInfo>
        <wpml:droneEnumValue>${p.droneEnumValue}</wpml:droneEnumValue>
        <wpml:droneSubEnumValue>0</wpml:droneSubEnumValue>
      </wpml:droneInfo>
    </wpml:missionConfig>
    <Folder>
      <wpml:templateId>0</wpml:templateId>
      <wpml:executeHeightMode>relativeToStartPoint</wpml:executeHeightMode>
      <wpml:waylineId>0</wpml:waylineId>
      <wpml:distance>${"%.1f".format(totalDist)}</wpml:distance>
      <wpml:duration>$durationS</wpml:duration>
      <wpml:autoFlightSpeed>${p.speedMs}</wpml:autoFlightSpeed>
$placemarks
    </Folder>
  </Document>
</kml>"""
    }

    private fun waypointPlacemark(
        index: Int,
        wp: Waypoint,
        speedMs: Double,
        indent: String,
        includeRisky: Boolean = false,
        photo: Boolean = false,
        gimbalPitch: Double = -30.0
    ): String {
        val risky = if (includeRisky) "\n$indent  <wpml:isRisky>0</wpml:isRisky>" else ""
        val actionGroup = if (photo) photoActionGroup(index, gimbalPitch, indent) else ""
        return """$indent<Placemark>
$indent  <Point><coordinates>${wp.lon},${wp.lat}</coordinates></Point>
$indent  <wpml:index>$index</wpml:index>
$indent  <wpml:executeHeight>${wp.altitudeM}</wpml:executeHeight>
$indent  <wpml:waypointSpeed>$speedMs</wpml:waypointSpeed>
$indent  <wpml:waypointHeadingParam>
$indent    <wpml:waypointHeadingMode>followWayline</wpml:waypointHeadingMode>
$indent    <wpml:waypointHeadingAngle>0</wpml:waypointHeadingAngle>
$indent    <wpml:waypointPoiPoint>0.000000,0.000000,0</wpml:waypointPoiPoint>
$indent    <wpml:waypointHeadingAngleEnable>0</wpml:waypointHeadingAngleEnable>
$indent    <wpml:waypointHeadingPathMode>followBadArc</wpml:waypointHeadingPathMode>
$indent    <wpml:waypointHeadingPoiIndex>0</wpml:waypointHeadingPoiIndex>
$indent  </wpml:waypointHeadingParam>
$indent  <wpml:waypointTurnParam>
$indent    <wpml:waypointTurnMode>toPointAndStopWithDiscontinuityCurvature</wpml:waypointTurnMode>
$indent    <wpml:waypointTurnDampingDist>0.5</wpml:waypointTurnDampingDist>
$indent  </wpml:waypointTurnParam>
$indent  <wpml:useStraightLine>1</wpml:useStraightLine>$risky$actionGroup
$indent</Placemark>"""
    }

    /**
     * Genera il blocco actionGroup DJI WPML che:
     *   1. Ruota il gimbal all'angolo [pitchDeg] (0 = orizzontale, -90 = nadir)
     *   2. Scatta una foto
     *
     * Entrambe le azioni vengono eseguite in sequenza al raggiungimento del waypoint.
     * [groupId] deve essere unico per waypoint: si usa l'indice del waypoint.
     */
    private fun photoActionGroup(groupId: Int, pitchDeg: Double, indent: String): String {
        val i = "$indent  "   // un livello di indent extra rispetto al Placemark
        return """
$i<wpml:actionGroup>
$i  <wpml:actionGroupId>$groupId</wpml:actionGroupId>
$i  <wpml:actionGroupStartIndex>$groupId</wpml:actionGroupStartIndex>
$i  <wpml:actionGroupEndIndex>$groupId</wpml:actionGroupEndIndex>
$i  <wpml:actionGroupMode>sequence</wpml:actionGroupMode>
$i  <wpml:actionTrigger>
$i    <wpml:actionTriggerType>reachPoint</wpml:actionTriggerType>
$i  </wpml:actionTrigger>
$i  <wpml:action>
$i    <wpml:actionId>0</wpml:actionId>
$i    <wpml:actionActuatorFunc>gimbalRotate</wpml:actionActuatorFunc>
$i    <wpml:actionActuatorFuncParam>
$i      <wpml:gimbalHeadingYawBase>aircraft</wpml:gimbalHeadingYawBase>
$i      <wpml:gimbalRotateMode>absoluteAngle</wpml:gimbalRotateMode>
$i      <wpml:gimbalPitchRotateEnable>1</wpml:gimbalPitchRotateEnable>
$i      <wpml:gimbalPitchRotateAngle>$pitchDeg</wpml:gimbalPitchRotateAngle>
$i      <wpml:gimbalRollRotateEnable>0</wpml:gimbalRollRotateEnable>
$i      <wpml:gimbalRollRotateAngle>0</wpml:gimbalRollRotateAngle>
$i      <wpml:gimbalYawRotateEnable>0</wpml:gimbalYawRotateEnable>
$i      <wpml:gimbalYawRotateAngle>0</wpml:gimbalYawRotateAngle>
$i      <wpml:gimbalRotateTimeEnable>0</wpml:gimbalRotateTimeEnable>
$i      <wpml:gimbalRotateTime>0</wpml:gimbalRotateTime>
$i      <wpml:payloadPositionIndex>0</wpml:payloadPositionIndex>
$i    </wpml:actionActuatorFuncParam>
$i  </wpml:action>
$i  <wpml:action>
$i    <wpml:actionId>1</wpml:actionId>
$i    <wpml:actionActuatorFunc>takePhoto</wpml:actionActuatorFunc>
$i    <wpml:actionActuatorFuncParam>
$i      <wpml:fileSuffix></wpml:fileSuffix>
$i      <wpml:payloadPositionIndex>0</wpml:payloadPositionIndex>
$i    </wpml:actionActuatorFuncParam>
$i  </wpml:action>
$i</wpml:actionGroup>"""
    }

    // ── Geometria ─────────────────────────────────────────────────────────────

    /**
     * Espande il poligono verso l'esterno di [offsetMeters] metri usando il metodo
     * della bisettrice alle normali degli spigoli adiacenti (miter offset).
     *
     * Funziona correttamente per poligoni convessi. Per poligoni fortemente concavi
     * alcuni vertici rientranti potrebbero risultare sovra-espansi; in quel caso
     * ridurre l'offset o suddividere il perimetro.
     */
    private fun offsetPolygon(
        corners: List<Pair<Double, Double>>,
        offsetMeters: Double
    ): List<Pair<Double, Double>> {
        val n = corners.size
        val refLat = corners.map { it.first }.average()
        val refLon = corners.map { it.second }.average()

        // Fattori di conversione gradi → metri per la zona del perimetro
        val mpdLat = 111_320.0
        val mpdLon = 111_320.0 * cos(Math.toRadians(refLat))

        // Converti in coordinate cartesiane locali (x = Est, y = Nord) in metri
        val local: List<DoubleArray> = corners.map { (lat, lon) ->
            doubleArrayOf((lon - refLon) * mpdLon, (lat - refLat) * mpdLat)
        }

        // Area con segno: positiva = CCW, negativa = CW
        val signedArea2 = (0 until n).sumOf { i ->
            val j = (i + 1) % n
            local[i][0] * local[j][1] - local[j][0] * local[i][1]
        }
        // Normalizza a CCW (la formula delle normali "sinistra" funziona su CCW)
        val pts = if (signedArea2 < 0) local.reversed() else local

        fun unit(dx: Double, dy: Double): DoubleArray {
            val len = sqrt(dx * dx + dy * dy).coerceAtLeast(1e-10)
            return doubleArrayOf(dx / len, dy / len)
        }

        val result = (0 until n).map { i ->
            val prev = pts[(i - 1 + n) % n]
            val curr = pts[i]
            val next = pts[(i + 1) % n]

            // Direzioni dei due spigoli che si incontrano in curr
            val e1 = unit(curr[0] - prev[0], curr[1] - prev[1])
            val e2 = unit(next[0] - curr[0], next[1] - curr[1])

            // Normali verso l'esterno (ruota a sinistra per poligono CCW)
            val n1 = doubleArrayOf(-e1[1], e1[0])
            val n2 = doubleArrayOf(-e2[1], e2[0])

            // Bisettrice delle due normali (direzione di spostamento del vertice)
            val bx = n1[0] + n2[0]
            val by = n1[1] + n2[1]
            val bLen = sqrt(bx * bx + by * by).coerceAtLeast(1e-10)
            val bdx = bx / bLen; val bdy = by / bLen

            // Distanza lungo la bisettrice per mantenere offset perpendicolare costante.
            // cosAlpha = proiezione della bisettrice sulla normale → cappata a [0.1, 1]
            // per evitare esplosioni su angoli quasi piatti o concavi.
            val cosAlpha = (bdx * n1[0] + bdy * n1[1]).coerceIn(0.10, 1.0)
            val dist = offsetMeters / cosAlpha

            // Nuovo vertice in coordinate locali
            val ox = curr[0] + bdx * dist
            val oy = curr[1] + bdy * dist

            // Riconverti in lat/lon
            Pair(oy / mpdLat + refLat, ox / mpdLon + refLon)
        }

        return result
    }

    // ── Utilità ───────────────────────────────────────────────────────────────

    private fun totalDistanceM(waypoints: List<Waypoint>): Double =
        waypoints.zipWithNext { a, b -> haversineM(a.lat, a.lon, b.lat, b.lon) }.sum()

    private fun haversineM(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6_371_000.0
        val phi1 = Math.toRadians(lat1); val phi2 = Math.toRadians(lat2)
        val dPhi = Math.toRadians(lat2 - lat1)
        val dLam = Math.toRadians(lon2 - lon1)
        val a = sin(dPhi / 2).pow(2) + cos(phi1) * cos(phi2) * sin(dLam / 2).pow(2)
        return r * 2 * atan2(sqrt(a), sqrt(1 - a))
    }
}
