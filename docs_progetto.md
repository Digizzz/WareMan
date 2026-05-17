# WareMan — Compendio tecnico del sistema

## Indice

1. [Cos'è WareMan](#1-cosè-wareman)
2. [Stack tecnologico](#2-stack-tecnologico)
3. [Architettura del sistema completo](#3-architettura-del-sistema-completo)
4. [Modalità operative](#4-modalità-operative)
5. [App Android — WareMan](#5-app-android--wareman)
   - 5.1 [Avvio e ciclo di vita](#51-avvio-e-ciclo-di-vita)
   - 5.2 [DJI SDK: integrazione e pattern reflection](#52-dji-sdk-integrazione-e-pattern-reflection)
   - 5.3 [DroneController](#53-dronecontroller)
   - 5.4 [Controllo gimbal](#54-controllo-gimbal)
   - 5.5 [GimbalJoystickView](#55-gimbaljoystickview)
   - 5.6 [LocalApiServer (Ktor)](#56-localapiserver-ktor)
   - 5.7 [Sistema missioni e KmzGenerator](#57-sistema-missioni-e-kmzgenerator)
   - 5.8 [Scheduling missioni ricorrenti](#58-scheduling-missioni-ricorrenti)
   - 5.9 [RTSP e live video](#59-rtsp-e-live-video)
   - 5.10 [Telemetria — DTO e strutture dati](#510-telemetria--dto-e-strutture-dati)
   - 5.11 [MainActivity](#511-mainactivity)
   - 5.12 [Endpoint API Android (porta 8080)](#512-endpoint-api-android-porta-8080)
   - 5.13 [Struttura file Android](#513-struttura-file-android)
6. [Server Python — wareman-server](#6-server-python--wareman-server)
   - 6.1 [Struttura e responsabilità](#61-struttura-e-responsabilità)
   - 6.2 [config.py — configurazione runtime](#62-configpy--configurazione-runtime)
   - 6.3 [WebSocket fan-out: ConnectionManager](#63-websocket-fan-out-connectionmanager)
   - 6.4 [Modalità proxy: http_proxy e ws_relay](#64-modalità-proxy-http_proxy-e-ws_relay)
   - 6.5 [Modalità simulator: drone_sim](#65-modalità-simulator-drone_sim)
   - 6.6 [go2rtc: video relay](#66-go2rtc-video-relay)
   - 6.7 [Routers FastAPI](#67-routers-fastapi)
   - 6.8 [Endpoint API Python (porta 9000)](#68-endpoint-api-python-porta-9000)
   - 6.9 [Struttura file Python](#69-struttura-file-python)
7. [Dashboard React — wareman-dashboard](#7-dashboard-react--wareman-dashboard)
   - 7.1 [App.tsx — stato globale e WebSocket](#71-apptsx--stato-globale-e-websocket)
   - 7.2 [Header.tsx](#72-headertsx)
   - 7.3 [ModeBar.tsx](#73-modebartsx)
   - 7.4 [TelemetryPanel.tsx](#74-telemetrypaneltsx)
   - 7.5 [MapView.tsx](#75-mapviewtsx)
   - 7.6 [MissionControl.tsx](#76-missioncontroltsx)
   - 7.7 [VideoPanel.tsx](#77-videopaneltsx)
   - 7.8 [SimulatorPanel.tsx](#78-simulatorpaneltsx)
   - 7.9 [Build e deployment](#79-build-e-deployment)
8. [Flussi dati end-to-end](#8-flussi-dati-end-to-end)
9. [Punti critici e limitazioni note](#9-punti-critici-e-limitazioni-note)
10. [Guida operativa — come avviare tutto](#10-guida-operativa--come-avviare-tutto)

---

## 1. Cos'è WareMan

WareMan è un **sistema distribuito su tre componenti** per il controllo automatizzato di un drone DJI orientato alla sorveglianza perimetrale di edifici.

### I tre componenti

| Componente | Tecnologia | Dove gira |
|---|---|---|
| **App Android** | Kotlin + DJI SDK v5 + Ktor | Sull'RC DJI (telecomando smart con Android integrato) |
| **Server Python** | FastAPI + Uvicorn + go2rtc | PC dell'operatore (o server di rete) |
| **Dashboard React** | React + TypeScript + Vite | Browser del PC dell'operatore |

### Come interagiscono

L'**app Android** gira direttamente sull'RC DJI (es. DJI RC Pro, RC Plus). L'RC comunica con il drone tramite il proprio link radio integrato — non serve nessun cavo USB o connessione Bluetooth esterna. L'app espone un server HTTP/WebSocket sulla porta **8080** accessibile tramite il Wi-Fi dell'RC.

Il **server Python** gira sul PC e fa da intermediario: in modalità *proxy* inoltra tutte le richieste all'app Android, in modalità *simulator* sostituisce il drone con un drone virtuale Python. Espone l'API sulla porta **9000** e gestisce il relay video tramite **go2rtc**.

La **dashboard React** gira nel browser del PC e si connette esclusivamente al server Python. Non parla mai direttamente con l'app Android.

### Caso d'uso principale

L'operatore definisce il perimetro GPS di un edificio tramite la dashboard. Il sistema genera automaticamente una missione KMZ waypoint, la carica sul drone e lo fa pattugliare il perimetro autonomamente — eventualmente scattando foto a ogni waypoint. Le missioni possono essere programmate per ripetersi (es. ogni giorno alle 06:00 nei giorni feriali).

---

## 2. Stack tecnologico

### App Android

| Componente | Tecnologia | Versione |
|---|---|---|
| Linguaggio | Kotlin | JVM target 17 |
| Android SDK | minSdk 27 (Android 8.1), targetSdk 35 | — |
| DJI SDK | DJI Mobile SDK v5 | 5.17.0 |
| Server HTTP embedded | Ktor CIO | 3.4.1 |
| Serializzazione JSON | kotlinx.serialization | 1.7.3 |
| Build | Gradle Kotlin DSL | — |
| MultiDex | androidx.multidex | 2.0.1 |
| ABI target | arm64-v8a esclusivamente | NDK 30.0.14904198 |

### Server Python

| Componente | Libreria |
|---|---|
| Web framework | FastAPI |
| ASGI server | Uvicorn |
| HTTP client async | httpx |
| WebSocket client | websockets |
| Modelli dati | Pydantic v2 |
| Video relay | go2rtc (binario esterno) |

### Dashboard React

| Componente | Libreria | Versione |
|---|---|---|
| Framework UI | React | 18.3 |
| Linguaggio | TypeScript | 5.6 |
| Build tool | Vite | 6.0 |
| Mappa | Leaflet + react-leaflet | 1.9 / 4.2 |
| Video WebRTC | API nativa browser | — |

---

## 3. Architettura del sistema completo

```
┌──────────────────────────────────────────────────────────────────────────────┐
│                              PC DELL'OPERATORE                                │
│                                                                              │
│  ┌─────────────────────────┐      ┌──────────────────────────────────────┐  │
│  │   Browser               │      │   wareman-server  (porta 9000)       │  │
│  │   Dashboard React        │      │                                      │  │
│  │                         │      │  FastAPI + Uvicorn                   │  │
│  │  App.tsx                │◄────►│   ├── routers/  (proxy o simulator) │  │
│  │  ├── Header             │ WS + │   ├── ws_manager  (fan-out 1→N)     │  │
│  │  ├── ModeBar            │ HTTP │   ├── proxy/    (httpx → Android)    │  │
│  │  ├── TelemetryPanel     │      │   ├── simulator/ (drone virtuale)   │  │
│  │  ├── MapView            │      │   └── video/    (go2rtc subprocess)  │  │
│  │  ├── MissionControl     │      │                                      │  │
│  │  ├── VideoPanel ◄───────┼──────┼── go2rtc  (WebRTC/MJPEG porta 1984)│  │
│  │  └── SimulatorPanel     │      │                                      │  │
│  └─────────────────────────┘      └──────────────────┬───────────────────┘  │
│                                                       │                      │
└───────────────────────────────────────────────────────┼──────────────────────┘
                                                        │ Wi-Fi (stessa rete)
                                          ┌─────────────┘
                                          ▼
┌─────────────────────────────────────────────────────────────────┐
│               RC DJI  (Android — app WareMan)   porta 8080       │
│                                                                 │
│  WareManApp                                                     │
│  ├── DjiInitializer      (SDK init + registerApp)               │
│  ├── MissionScheduler    (schedule JSON + AlarmManager)         │
│  ├── MissionAlarmReceiver (BroadcastReceiver)                   │
│  ├── BootReceiver        (BroadcastReceiver)                    │
│  └── MainActivity                                               │
│       ├── DroneController   (DJI SDK v5 via reflection)         │
│       │    ├── readTelemetry()       KeyManager polling          │
│       │    ├── mission methods       WaypointMissionManager      │
│       │    ├── RTSP methods          LiveStreamManager           │
│       │    ├── gimbal methods        GimbalManager / GimbalKey   │
│       │    └── event listeners  (proxy DJI callback)            │
│       ├── GimbalJoystickView (custom View touch joystick)       │
│       └── LocalApiServer (Ktor CIO)                             │
│            ├── HTTP REST   /telemetry, /mission/*, /rtsp/*, ... │
│            └── WebSocket   /ws/telemetry, /ws/mission           │
└──────────────────────────────┬──────────────────────────────────┘
                               │ RF link integrato (2.4/5.8 GHz)
                               ▼
                          Drone DJI
```

---

## 4. Modalità operative

Il sistema supporta due modalità, commutabili a runtime dalla dashboard senza riavviare nulla.

### Modalità Proxy (`WAREMAN_MODE=proxy`)

Usata con il drone fisico connesso. Tutti i dati passano dall'RC reale.

```
Drone DJI ──RF──► RC DJI (app WareMan :8080) ──Wi-Fi──► Server Python ──► Dashboard
                                                         go2rtc ← RTSP Android :8554
```

- La telemetria è reale (GPS, batteria, assetto dal DJI SDK)
- I comandi missione vengono inviati al drone vero
- Il video live viene dal sensore della fotocamera del drone

### Modalità Simulator (`WAREMAN_MODE=simulator`)

Usata per sviluppo e test senza hardware. Il server Python genera tutto localmente.

```
drone_sim.py (Python) ──manager.broadcast()──► Dashboard
go2rtc ← ffmpeg test pattern (smptebars H.264)
```

- La telemetria è simulata: interpolazione lineare lungo un percorso rettangolare predefinito
- I comandi missione ricevono risposte false ma plausibili
- Il video è un pattern di colori ffmpeg

### Cambio modalità a runtime

La dashboard invia `POST /simulator/mode { "mode": "proxy" | "simulator" }`. Il server:
1. Aggiorna `config.MODE`
2. Cancella il task di background corrente (relay o simulator)
3. Avvia il nuovo task
4. Riavvia go2rtc con la config appropriata

---

## 5. App Android — WareMan

**Percorso:** `C:\Users\digif\AndroidStudioProjects\WareMan_updated\WareMan`

### 5.1 Avvio e ciclo di vita

```
Android crea WareManApp
  └── attachBaseContext()
      ├── MultiDex.install(this)      ← necessario: DJI SDK supera 65k metodi
      └── Helper.install(this)        ← DJI: carica le librerie native arm64
  └── onCreate()
      ├── DjiInitializer.init(this)   ← SDKManager.init() + registerApp()
      └── MissionScheduler.init(this) ← carica schedules da JSON, ri-arma allarmi

Android crea MainActivity
  └── onCreate()
      ├── droneController = DroneController(this)
      ├── DjiInitializer.droneController = droneController   ← per callback SDK
      ├── (application as WareManApp).droneController = ...  ← per MissionScheduler
      ├── requestNeededPermissions()
      ├── LocalApiServer(port=8080).start()
      ├── configura GimbalJoystickView (callback onVelocity, onStop)
      └── tvDeviceIp.text = getLocalIpAddress()

Callback asincrono DJI → DjiInitializer.onRegisterSuccess()
  └── droneController.registerMissionListeners()  ← iscrive ai callback missione

MainActivity.onStart()
  └── mainHandler.post(telemetryTicker)  ← ticker 1s per UI
```

**`WareManApp`** estende `MultiDexApplication`. Espone `var droneController: DroneController?` — impostato da `MainActivity` e letto da `MissionScheduler` quando una missione schedulata deve essere eseguita (potenzialmente mentre l'Activity non è attiva).

**`DjiInitializer`** è un `object` (singleton) che gestisce l'inizializzazione dell'SDK DJI. Mantiene anche il riferimento a `droneController` per chiamare `registerMissionListeners()` nel callback `onRegisterSuccess`, che arriva in modo asincrono dal cloud DJI.

---

### 5.2 DJI SDK: integrazione e pattern reflection

#### Perché si usa la reflection

Il DJI SDK v5 è incluso come tre artefatti distinti:

| Artefatto | Tipo | Disponibile |
|---|---|---|
| `dji-sdk-v5-aircraft` | `implementation` | Compile time + runtime (classi pubbliche) |
| `dji-sdk-v5-aircraft-provided` | `compileOnly` | Solo compile time (stub jar senza implementazione) |
| `dji-sdk-v5-networkImp` | `runtimeOnly` | Solo runtime (implementazione reale) |

Le classi interne del DJI — come `WaypointMissionManager`, `LiveStreamManager`, `GimbalManager`, `MediaDataCenter` e tutte le interfacce listener — esistono come stub nel jar `compileOnly` (per compilare) ma la loro implementazione concreta è nel jar `runtimeOnly`. Usarle direttamente causerebbe problemi di linking. La soluzione è la **reflection Java**: si caricano le classi per nome a runtime, si cercano i metodi per nome e si invocano dinamicamente.

#### Pattern base

```kotlin
// 1. Carica la classe per nome
val cls = Class.forName("dji.v5.manager.aircraft.waypoint3.WaypointMissionManager")

// 2. Ottieni l'istanza singleton
val manager = cls.getMethod("getInstance").invoke(null)

// 3. Trova il metodo per nome
val method = manager.javaClass.methods.firstOrNull {
    it.name == "pauseMission" && it.parameterTypes.size == 1
}

// 4. Crea un proxy per l'interfaccia callback
val proxy = Proxy.newProxyInstance(callbackClass.classLoader, arrayOf(callbackClass)) { _, m, args ->
    when (m.name) {
        "onSuccess" -> { /* successo */ }
        "onFailure" -> { /* errore */ }
    }
    null
}

// 5. Invoca
method?.invoke(manager, proxy)
```

Ogni chiamata DJI è avvolta in `runCatching { }`: se il metodo non esiste in questa versione SDK o il drone non è connesso, il `Result` fallisce silenziosamente senza crash.

#### Pattern invokeWithLatch

I metodi DJI sono asincroni (callback-based). `DroneController` li converte in chiamate **sincrone** con `CountDownLatch`:

```kotlin
private fun invokeWithLatch(target: Any, methodName: String, args: Array<Any>, onLog: (String) -> Unit) {
    val latch = CountDownLatch(1)
    var errorMsg: String? = null

    val proxy = Proxy.newProxyInstance(...) { _, m, mArgs ->
        when (m.name) {
            "onSuccess" -> { onLog("successo"); latch.countDown() }
            "onFailure" -> { errorMsg = describeCallbackError(mArgs?.firstOrNull()); latch.countDown() }
        }
        null
    }

    method.invoke(target, *args, proxy)
    if (!latch.await(90, TimeUnit.SECONDS)) error("timeout dopo 90s")
    if (errorMsg != null) error("fallito: $errorMsg")
}
```

Il timeout di 90 secondi è generoso per consentire l'upload KMZ al drone via RF.

---

### 5.3 DroneController

`DroneController` è istanziato una volta in `MainActivity.onCreate()` e passato come dipendenza a `LocalApiServer`. Non è un singleton — se l'Activity viene distrutta e ricreata, viene ricreato anche lui.

#### readTelemetry()

Legge sincronamente tramite `KeyManager.getValue()`:

| Chiave DJI | Dato |
|---|---|
| `ProductKey.KeyConnection` | Drone connesso (Boolean) |
| `ProductKey.KeyProductType` | Tipo drone (es. "MAVIC_3_ENTERPRISE") |
| `FlightControllerKey.KeyIsFlying` | In volo |
| `FlightControllerKey.KeyAircraftLocation3D` | lat, lon, alt (oggetto reflesso) |
| `FlightControllerKey.KeyAircraftAttitude` | pitch, roll, yaw |
| `FlightControllerKey.KeyAircraftVelocity` | velocityX, Y, Z |
| `FlightControllerKey.KeyGPSSatelliteCount` | Satelliti GPS |
| `FlightControllerKey.KeyGPSSignalLevel` | Qualità segnale GPS |
| `FlightControllerKey.KeyFlightMode` | Modalità volo (WAYPOINT, GPS, ATTI...) |
| `BatteryKey.KeyChargeRemainingInPercent` | Percentuale batteria |

`location3D`, `attitude`, `velocity` sono oggetti il cui tipo concreto è nel jar `compileOnly`. I loro campi vengono letti con `readDouble(obj, "getLatitude")` ecc. tramite reflection.

#### Metodi di controllo missione

```kotlin
fun uploadAndStartMission(kmzAbsolutePath: String, onLog: (String) -> Unit): Result<Unit>
fun startMissionByName(fileName: String, onLog: (String) -> Unit): Result<Unit>
fun pauseMission(onLog: (String) -> Unit): Result<Unit>
fun resumeMission(onLog: (String) -> Unit): Result<Unit>
fun stopMission(missionFileName: String, onLog: (String) -> Unit): Result<Unit>
fun getMissionStatus(): MissionStatus
fun listMissionFiles(): List<MissionFileInfo>
```

`uploadAndStartMission` esegue in sequenza (tutti bloccanti via `invokeWithLatch`):
1. `WaypointMissionManager.init()` — reset
2. `WaypointMissionManager.pushKMZFileToAircraft(path, callback)` — trasferimento RF al drone
3. `WaypointMissionManager.startMission(fileName, callback)` — avvio missione

#### Event listener missione

`registerMissionListeners()` registra due listener via reflection per ricevere aggiornamenti push dal drone:

**State listener** — aggiorna `@Volatile var listenerMissionState: String?`:
- Prova 4 nomi candidati per l'interfaccia (`WaypointMissionStateChangeListener`, `IWaypointMissionStateListener`, ecc.)
- Gestisce callback: `onStateChanged`, `onWaypointMissionStateChanged`, `onMissionStateChanged`

**Progress listener** — aggiorna `@Volatile var listenerCurrentWaypoint` e `listenerTotalWaypoints`:
- Stesso approccio con nomi candidati per `WaypointMissionProgressListener`
- Gestisce callback: `onProgressUpdate`, `onWaypointMissionProgressChanged`

`getMissionStatus()` combina dati con questa priorità:
1. Valori listener (push dal drone, più aggiornati)
2. Polling diretto sul manager (fallback se i listener non si sono registrati)
3. Stato default "EXECUTING" se non c'è nessuna informazione

**Debug:** `GET /debug/mission-methods` dumpa tutti i metodi del `WaypointMissionManager` reale a runtime. Usarlo con il drone connesso per verificare i nomi esatti e correggere le liste `CANDIDATES` nel codice.

#### DJI SDK Simulator

Diverso dalla simulation mode software. Attiva il simulatore nel firmware del drone stesso — il drone risponde ai comandi come se fosse in volo ma rimane fisicamente a terra. Richiede l'RC fisico connesso.

```kotlin
fun enableSimulator(lat, lon, satelliteCount, onLog): Result<Unit>
fun disableSimulator(onLog): Result<Unit>
fun isSimulatorEnabled(): Boolean
```

---

### 5.4 Controllo gimbal

Il gimbal è la testa motorizzata che orienta la fotocamera. `DroneController` espone due modalità di controllo.

#### rotateGimbalPitch() — angolo assoluto

Porta il gimbal a un angolo pitch preciso (es. -30° = guarda a 30° sotto l'orizzonte, -90° = nadir/dritto verso il basso).

```kotlin
fun rotateGimbalPitch(pitchDeg: Double, onLog: (String) -> Unit): Result<Unit>
```

La funzione tenta due strategie in ordine:

**Strategia 1 — GimbalManager.rotate() via reflection:**
1. `resolveGimbalManager()` cerca il manager in due percorsi:
   - Classe standalone: `dji.v5.manager.aircraft.gimbal.GimbalManager` (singleton)
   - Via `MediaDataCenter.getGimbalManager()`
2. `buildGimbalRotation(type, pitchDeg)` costruisce un oggetto `GimbalRotation` in modalità `ABSOLUTE` — il tipo runtime viene estratto dalla firma del metodo `rotate()`
3. `invokeWithLatch(gimbalMgr, "rotate", arrayOf(rotation))` invia il comando e aspetta la conferma

**Strategia 2 (fallback) — GimbalKey action via KeyManager:**
Se `GimbalManager` non è disponibile, `rotateGimbalViaKey()`:
1. Costruisce `GimbalRotation` caricando direttamente `dji.sdk.keyvalue.value.gimbal.GimbalRotation`
2. Prova una lista di nomi candidati per la chiave action del gimbal: `KeyGimbalControlRotation`, `KeyGimbalRotation`, `KeyGimbalAbsoluteAngle`, ecc.
3. Per ogni candidato tenta `KeyManager.performAction(key, rotation)`

**Debug:** `GET /debug/gimbal-methods` scannerizza tutti i campi di `GimbalKey` e prova `KeyManager.getValue()` su ognuno — utile per trovare il nome esatto della chiave sulla versione SDK del drone in uso.

#### setGimbalVelocity() — controllo in velocità

Controlla il gimbal in modalità rate (velocità angolare), usato dal joystick fisico sull'RC.

```kotlin
fun setGimbalVelocity(pitchDegPerSec: Double, yawDegPerSec: Double, onLog: (String) -> Unit)
```

Risolve `GimbalManager` con lo stesso meccanismo di `rotateGimbalPitch()`, poi invia un `GimbalRotation` in modalità `SPEED` con i valori di velocità forniti. Se velocità = 0, il gimbal si ferma.

#### getCurrentGimbalPitch()

```kotlin
fun getCurrentGimbalPitch(): Double?
```

Legge l'angolo pitch corrente del gimbal via `KeyManager.getValue()`. Usato da `MainActivity` per aggiornare il display `tvGimbalPitch` quando il joystick non è attivo.

---

### 5.5 GimbalJoystickView

Custom `View` Android che implementa un **joystick 2D a molla** per il controllo in velocità del gimbal.

**File:** `GimbalJoystickView.kt`

#### Interfaccia

```kotlin
var onVelocity: ((pitch: Float, yaw: Float) -> Unit)? = null
// chiamato ad ogni movimento del dito; pitch e yaw normalizzati -1..+1

var onStop: (() -> Unit)? = null
// chiamato quando il dito viene sollevato

val isTracking: Boolean
// true mentre l'utente trascina
```

#### Comportamento

- **Drag verticale** → controlla il pitch (su = positivo = gimbal guarda in su, giù = negativo = nadir)
- **Drag orizzontale** → controlla lo yaw del gimbal (destra = positivo)
- **Rilascio** → il thumb torna automaticamente al centro, emette `onStop` con velocità = 0
- Il thumb è **clampato al cerchio** (non al quadrato): `sqrt(dx²+dy²) ≤ trackR - thumbR`

#### Disegno (onDraw)

Disegnato su `Canvas`:
- Cerchio sfondo scuro (`#1A1A1A`) con bordo verde neon (`#39FF14`)
- Assi X/Y in grigio (`#333333`) come riferimento
- Label "P" (pitch) in alto, "Y" (yaw) a destra
- Thumb: cerchio pieno verde con punto interno scuro (per distinguerlo dal bordo)

#### Integrazione in MainActivity

```kotlin
// In MainActivity.onCreate():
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
```

**Gimbal velocity loop:** il `gimbalVelocityRunnable` viene postato sul main handler ogni ~100ms (10 Hz). Ad ogni tick:
- Moltiplica i valori normalizzati (-1..+1) per `GIMBAL_MAX_DEG_PER_SEC`
- Chiama `droneController.setGimbalVelocity()` su un thread separato (per non bloccare il main thread)

Quando il ticker di `MainActivity` aggiorna l'UI (ogni 1s):
- Se il joystick **non è attivo** (`!gimbalJoystick.isTracking`): legge `getCurrentGimbalPitch()` e aggiorna `tvGimbalPitch`
- Se il joystick è **attivo**: non sovrascrive il display per non creare jitter visivo

---

### 5.6 LocalApiServer (Ktor)

Server HTTP/WS embedded, stesso processo Android, non richiede framework esterno.

```kotlin
embeddedServer(CIO, port = 8080, host = "0.0.0.0") {
    install(CORS) { anyHost() }             // necessario per client su macchine diverse
    install(ContentNegotiation) { json() }  // @Serializable → JSON automatico
    install(WebSockets) {
        pingPeriodMillis = 20_000
        timeoutMillis    = 20_000
        maxFrameSize     = Long.MAX_VALUE
        masking          = false
    }
    routing { ... }
}
```

Il server viene avviato su un **thread daemon dedicato** (`start(wait = true)`) — questo isola le eccezioni (`BindException` se la porta è già in uso) dal main thread di Android, evitando crash nell'`onCreate()`.

Tutti gli endpoint sono in un unico blocco `routing { }` flat. `ContentNegotiation` permette di scrivere `call.respond(oggetto)` e `call.receive<Tipo>()` senza serializzazione manuale.

#### WebSocket telemetria

```kotlin
webSocket("/ws/telemetry") {
    while (isActive) {
        val dto = droneController.readTelemetry().toDto()
        send(Frame.Text(Json.encodeToString(dto)))
        delay(500)  // push ogni 500ms
    }
}
```

#### WebSocket missione

```kotlin
webSocket("/ws/mission") {
    while (isActive) {
        send(Frame.Text(Json.encodeToString(droneController.getMissionStatus())))
        delay(1000)  // push ogni secondo
    }
}
```

Entrambi si chiudono automaticamente quando il client si disconnette (`isActive` diventa false).

---

### 5.7 Sistema missioni e KmzGenerator

#### Il formato KMZ DJI WPML 1.0.2

Un file `.kmz` è un archivio ZIP con estensione rinominata. Contiene:

```
missione.kmz (ZIP)
└── wpmz/
    ├── template.kml    ← definizione missione (namespace wpml="http://www.dji.com/wpmz/1.0.2")
    └── waylines.wpml   ← dati di esecuzione calcolati
```

Entrambi sono XML. L'ordine delle coordinate nei tag `<coordinates>` è **longitudine,latitudine** (non lat,lon — errore comune).

#### Struttura di un Placemark (waypoint)

```xml
<Placemark>
  <Point><coordinates>12.4720,41.8955</coordinates></Point>  ← lon,lat!
  <wpml:index>0</wpml:index>
  <wpml:executeHeight>30</wpml:executeHeight>    ← metri sopra il punto di decollo
  <wpml:waypointSpeed>8</wpml:waypointSpeed>     ← m/s
  <wpml:waypointHeadingParam>
    <wpml:waypointHeadingMode>followWayline</wpml:waypointHeadingMode>
  </wpml:waypointHeadingParam>
  <wpml:waypointTurnParam>
    <wpml:waypointTurnMode>coordinateTurn</wpml:waypointTurnMode>
    <wpml:waypointTurnDampingDist>0.2</wpml:waypointTurnDampingDist>
  </wpml:waypointTurnParam>
  <!-- se photoAtWaypoints = true: -->
  <wpml:actionGroup>
    <wpml:actionGroupMode>sequence</wpml:actionGroupMode>
    <wpml:actionTrigger>
      <wpml:actionTriggerType>reachPoint</wpml:actionTriggerType>
    </wpml:actionTrigger>
    <wpml:action>  <!-- azione 1: orienta gimbal -->
      <wpml:actionActuatorFunc>gimbalRotate</wpml:actionActuatorFunc>
      <wpml:actionActuatorFuncParam>
        <wpml:gimbalPitchRotateAngle>-30</wpml:gimbalPitchRotateAngle>
      </wpml:actionActuatorFuncParam>
    </wpml:action>
    <wpml:action>  <!-- azione 2: scatta foto -->
      <wpml:actionActuatorFunc>takePhoto</wpml:actionActuatorFunc>
    </wpml:action>
  </wpml:actionGroup>
</Placemark>
```

#### KmzGenerator: API pubblica

`KmzGenerator` è un `object` Kotlin (singleton). Le due funzioni principali:

```kotlin
// Crea i waypoint espandendo il perimetro dell'edificio verso l'esterno
fun buildPerimeterWaypoints(
    corners: List<Pair<Double, Double>>,  // vertici GPS dell'edificio
    altitudeM: Double,                    // altitudine di volo
    offsetMeters: Double = 0.0            // distanza dai muri
): List<Waypoint>

// Genera il file KMZ e lo scrive su disco
fun generate(params: MissionParams, outputDir: File): File
```

#### MissionParams — parametri completi

```kotlin
data class MissionParams(
    val name: String,                              // nome del file KMZ (senza estensione)
    val waypoints: List<Waypoint>,                 // lista waypoint (lat, lon, alt)
    val speedMs: Double = 8.0,                     // velocità di crociera in m/s
    val finishAction: FinishAction = FinishAction.AUTO_LAND,
    val takeOffSecurityHeightM: Double = 20.0,     // altezza di decollo sicuro (m)
    val droneEnumValue: Int = 77,                  // codice modello drone (vedi tabella)
    val photoAtWaypoints: Boolean = false,         // scatta foto a ogni waypoint
    val gimbalPitchDeg: Double = -30.0,            // angolo pitch gimbal per le foto
    val landingDescentAltM: Double = 1.0           // quota del waypoint di discesa pre-atterraggio
)
```

**`FinishAction`** (enum):
- `AUTO_LAND`: atterraggio sul posto all'ultimo waypoint
- `GO_HOME`: ritorno al punto di decollo
- `HOVER`: rimane in hovering all'ultimo waypoint

**`landingDescentAltM`**: se > 0, `KmzGenerator` aggiunge un waypoint intermedio di discesa a questa quota prima dell'atterraggio. Questo garantisce una discesa controllata e graduale invece di scendere direttamente da quota di crociera.

#### Algoritmo di espansione poligono (miter offset)

Per ogni vertice del poligono:

1. **Converti GPS → cartesiano locale** (x=Est, y=Nord in metri) usando il baricentro come origine. Questo elimina la distorsione della proiezione.
2. **Calcola l'area con segno** (formula di Shoelace). Se negativa → ordine CW → invertire la lista per avere CCW. La formula delle normali "sinistra" funziona solo su poligoni CCW.
3. Per ogni vertice, calcola le **normali esterne** dei due spigoli adiacenti.
4. La **bisettrice** delle due normali dà la direzione di spostamento del vertice.
5. La distanza di spostamento è `offset / cosAlpha` dove cosAlpha è la proiezione della bisettrice sulla normale — garantisce distanza perpendicolare costante dai muri.
6. `cosAlpha` è limitato a `[0.10, 1.0]` per evitare esplosioni su angoli quasi piatti o rientranti.
7. **Riconverti in GPS**.

```
Poligono originale:        Poligono espanso (offset = 5m):
    ┌─────────┐                ┌───────────┐
    │edificio │    ──────►     │           │  ← ogni lato
    │         │                │           │     distante 5m
    └─────────┘                └───────────┘
```

Il metodo aggiunge infine il primo waypoint alla fine della lista per chiudere il percorso (il drone torna al punto di partenza).

#### Codici drone (droneEnumValue)

| Valore | Drone |
|---|---|
| 60 | M300 RTK |
| 67 | M30 / M30T |
| 77 | Mavic 3E / Mavic 3T (default) |
| 89 | M350 RTK |

#### Cartella missioni

`DroneController.getSuggestedMissionFolder()` restituisce:
`context.getExternalFilesDir(DIRECTORY_DOWNLOADS)/missions/`

Accessibile via ADB o file manager Android senza root. L'endpoint `/mission/folder` lo espone via API.

---

### 5.8 Scheduling missioni ricorrenti

#### Componenti

| Componente | Ruolo |
|---|---|
| `MissionScheduler` | `object` singleton: CRUD schedule, calcolo orari, AlarmManager |
| `MissionAlarmReceiver` | `BroadcastReceiver`: esegue la missione quando scatta l'allarme |
| `BootReceiver` | `BroadcastReceiver`: ri-registra gli allarmi dopo un riavvio del dispositivo |

#### Persistenza

Gli schedule sono salvati in `context.filesDir/mission_schedules.json` come lista JSON. Esempio di un oggetto `MissionSchedule`:

```json
{
  "id": "550e8400-e29b-41d4-a716-446655440000",
  "missionFileName": "perimetro_nord.kmz",
  "label": "Pattuglia mattutina",
  "type": "DAILY",
  "enabled": true,
  "timeHHMM": "06:00",
  "daysOfWeek": [1, 2, 3, 4, 5],
  "intervalMinutes": 240,
  "nextRunMs": 1715500800000,
  "lastRunMs": 1715414400000,
  "lastRunResult": "OK"
}
```

Due tipi di schedule:
- **DAILY**: scatta a un'ora fissa (`timeHHMM`) nei giorni della settimana indicati (`daysOfWeek`, ISO: 1=Lun…7=Dom; vuoto = ogni giorno).
- **INTERVAL**: scatta ogni `intervalMinutes` minuti.

#### Calcolo del prossimo orario

**DAILY:**
```
1. Costruisci Calendar per oggi a HH:MM
2. Se quell'orario è già passato → +1 giorno
3. Se daysOfWeek non è vuoto → avanza finché il giorno è nella lista (max 8 iterazioni)
4. Restituisci cal.timeInMillis
```
Nota: Java `Calendar` usa 1=Dom, 2=Lun, …, 7=Sab. C'è una funzione di conversione `Calendar.isoWeekday()` per la convenzione ISO.

**INTERVAL:**
```
nextRunMs = now + intervalMinutes * 60_000
```

#### AlarmManager

```kotlin
alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, schedule.nextRunMs, pendingIntent)
```
- `RTC_WAKEUP`: usa l'orologio reale, sveglia da Doze
- `setAndAllowWhileIdle`: funziona in risparmio energetico, senza permessi speciali
- Precisione ~1-2 minuti: accettabile per sorveglianza

Ogni schedule usa `schedule.id.hashCode()` come request code del `PendingIntent` per univocità.

#### Flusso esecuzione allarme

```
AlarmManager scatta → MissionAlarmReceiver.onReceive()
    │
    ├── goAsync()              ← estende la finestra da 10s a illimitata
    └── Thread {
            MissionScheduler.onAlarmFired(scheduleId)
              ├── leggi schedule dalla mappa in memoria
              ├── verifica che enabled == true
              ├── ottieni droneController da (appContext as WareManApp).droneController
              ├── droneController.startMissionByName(fileName)   ← blocca fino a start
              ├── updateAfterRun: aggiorna lastRunMs, lastRunResult, nextRunMs
              ├── saveToDisk()
              └── reschedule()  ← imposta il prossimo allarme
        }.start()
```

**Reboot:** `BootReceiver` riceve `ACTION_BOOT_COMPLETED` → `MissionScheduler.init(context)` → ricarica JSON e ri-registra tutti gli allarmi abilitati.

---

### 5.9 RTSP e live video

#### Avvio streaming RTSP

`POST /rtsp/start` avvia lo streaming dalla camera del drone verso client RTSP esterni (VLC, ffmpeg, ecc.):

```
Client esterno → rtsp://admin:admin123@<IP_RC>:8554/streaming/live/1
                                     │
                              Android (porta 8554)
                              DJI LiveStreamManager
                                     │
                                Drone DJI (H.264/H.265)
```

La catena di operazioni via reflection in `startRtsp()`:
1. `RtspSettings.Builder` → porta, username, password
2. `LiveStreamSettings.Builder` → tipo RTSP + settings
3. `LiveStreamManager.setLiveStreamSettings(settings)`
4. `LiveStreamManager.setCameraIndex(ComponentIndexType)` → seleziona camera
5. `LiveStreamManager.startStream(callback)` via `invokeWithLatch`

#### Metodi di utilità camera

| Metodo | Descrizione |
|---|---|
| `availableCameraIndices()` | Es. `["LEFT_OR_MAIN", "RIGHT", "TOP"]` |
| `availableVideoSources()` | `["WIDE_CAMERA", "INFRARED_CAMERA"]` |
| `switchCamera(indexName)` | Cambia camera, riavvia lo stream se attivo |
| `switchVideoSource(sourceName)` | Cambia tra RGB e termico |

---

### 5.10 Telemetria — DTO e strutture dati

#### TelemetryData (interna, non serializzata)

Data class usata internamente da `DroneController`. Contiene tutti i campi nullable con i dati letti dal DJI SDK.

#### TelemetryDto (serializzata, esposta via API)

```kotlin
@Serializable
data class TelemetryDto(
    val registered: Boolean,      // SDK registrato con DJI cloud
    val connected: Boolean,       // drone fisicamente connesso all'RC
    val productType: String,      // es. "MAVIC_3_ENTERPRISE"
    val isFlying: Boolean,
    val latitude: Double?,
    val longitude: Double?,
    val altitude: Double?,        // metri sopra il punto di decollo (relativa)
    val pitch: Double?,           // gradi (positivo = muso su)
    val roll: Double?,            // gradi (positivo = ala destra giù)
    val yaw: Double?,             // gradi (0°=Nord, 90°=Est, 180°=Sud, 270°=Ovest)
    val velocityX: Double?,       // m/s verso Nord
    val velocityY: Double?,       // m/s verso Est
    val velocityZ: Double?,       // m/s verso l'alto (positivo = salita)
    val gpsSatellites: Int?,
    val gpsSignal: String?,       // es. "LEVEL_5" (0–5)
    val flightMode: String?,      // es. "WAYPOINT", "GPS", "ATTI", "ON_GROUND"
    val batteryPercent: Int?
)
```

#### MissionStatus (serializzata, esposta via API)

```kotlin
@Serializable
data class MissionStatus(
    val active: Boolean,
    val fileName: String?,
    val state: String?,              // EXECUTING, PAUSED, INTERRUPTED, FINISHED
    val currentWaypointIndex: Int?,
    val totalWaypoints: Int?,
    val progressPercent: Float?      // 0.0–100.0
)
```

#### SimpleResult

```kotlin
@Serializable
data class SimpleResult(val success: Boolean, val message: String)
```

Usato come risposta generica per tutti i comandi POST (missioni, RTSP, simulatore).

---

### 5.11 MainActivity

Unica Activity del progetto. Usa `AppCompatActivity`, niente Fragment né ViewModel.

**UI:** una serie di `TextView` aggiornati dal ticker ogni secondo. Non c'è stato React/Compose.

**Ticker:**
```kotlin
private val telemetryTicker = object : Runnable {
    override fun run() {
        refreshTelemetry()
        mainHandler.postDelayed(this, 1000)
    }
}
```
`refreshTelemetry()` chiama `droneController.readTelemetry()` sul main thread (rapido, millisecondi) e aggiorna i TextView. Se il joystick gimbal **non è in uso**, aggiorna anche `tvGimbalPitch` con l'angolo corrente letto via `getCurrentGimbalPitch()`.

**Loop velocità gimbal:**
```kotlin
private val GIMBAL_MAX_DEG_PER_SEC = 30.0  // velocità massima gimbal

@Volatile private var gimbalPitchVel = 0f
@Volatile private var gimbalYawVel   = 0f
@Volatile private var gimbalLoopActive = false

private val gimbalVelocityRunnable = object : Runnable {
    override fun run() {
        if (!gimbalLoopActive) return
        val p = gimbalPitchVel.toDouble() * GIMBAL_MAX_DEG_PER_SEC
        val y = gimbalYawVel.toDouble()   * GIMBAL_MAX_DEG_PER_SEC
        Thread { droneController.setGimbalVelocity(p, y) {} }.start()
        mainHandler.postDelayed(this, 100)  // ~10 Hz
    }
}
```

**Permessi richiesti a runtime:**
- `ACCESS_FINE_LOCATION`, `ACCESS_COARSE_LOCATION`
- `READ_PHONE_STATE` (identificazione per DJI SDK)
- `BLUETOOTH_CONNECT`, `BLUETOOTH_SCAN` (API ≥ 31) oppure `BLUETOOTH`, `BLUETOOTH_ADMIN` (API < 31)
- `POST_NOTIFICATIONS` (API ≥ 33)
- `WRITE/READ_EXTERNAL_STORAGE` (API ≤ 29/32)

**Ciclo di vita:**
- `onCreate`: crea DroneController, avvia LocalApiServer, configura joystick gimbal
- `onStart`: ticker UI, tenta registrazione DJI se i permessi ci sono
- `onStop`: rimuove ticker, ferma loop gimbal, `unbindLiveVideo()`, `unregisterMissionListeners()`

---

### 5.12 Endpoint API Android (porta 8080)

#### Sistema
| Metodo | Path | Descrizione | Risposta esempio |
|---|---|---|---|
| GET | `/health` | Liveness check | `{"status":"ok","service":"WareMan local API"}` |

#### Telemetria
| Metodo | Path | Descrizione |
|---|---|---|
| GET | `/telemetry` | Snapshot completo `TelemetryDto` |
| GET | `/battery` | Solo percentuale batteria `{"batteryPercent":72}` |
| WS | `/ws/telemetry` | Push `TelemetryDto` ogni 500ms |

#### Missioni
| Metodo | Path | Body / Descrizione |
|---|---|---|
| GET | `/mission/list` | Lista file KMZ nella cartella missions |
| GET | `/mission/folder` | Percorso assoluto cartella missions |
| GET | `/mission/status` | `MissionStatus` corrente |
| WS | `/ws/mission` | Push `MissionStatus` ogni secondo |
| POST | `/mission/generate` | Genera KMZ da perimetro GPS → `MissionGenerateRequest` |
| POST | `/mission/upload` | Upload multipart KMZ, avvio immediato |
| POST | `/mission/start` | `{"filename":"x.kmz"}` |
| POST | `/mission/pause` | Pausa missione attiva |
| POST | `/mission/resume` | Riprende missione in pausa |
| POST | `/mission/stop` | `{"filename":"x.kmz"}` |

**Esempio `POST /mission/generate`:**
```json
{
  "name": "edificio_A",
  "altitude": 30,
  "perimeter": [
    { "lat": 41.8955, "lon": 12.4720 },
    { "lat": 41.8962, "lon": 12.4720 },
    { "lat": 41.8962, "lon": 12.4733 },
    { "lat": 41.8955, "lon": 12.4733 }
  ],
  "offsetMeters": 5,
  "speed": 8,
  "finishAction": "goHome",
  "takeOffHeight": 20,
  "droneEnumValue": 77,
  "photoAtWaypoints": true,
  "gimbalPitchDeg": -30,
  "landingDescentAltM": 1.0
}
```
Risposta: `{"success":"true","filename":"edificio_A.kmz","waypointCount":"5","distanceM":"412.3","durationS":"51"}`

#### Scheduling
| Metodo | Path | Descrizione |
|---|---|---|
| GET | `/schedule/list` | Lista tutti gli schedule |
| POST | `/schedule/create` | Crea schedule (`MissionScheduleRequest`) |
| GET | `/schedule/{id}` | Singolo schedule |
| POST | `/schedule/{id}/enable` | Abilita schedule |
| POST | `/schedule/{id}/disable` | Disabilita (allarme cancellato, dati mantenuti) |
| DELETE | `/schedule/{id}` | Elimina definitivamente |

**Esempio `POST /schedule/create` DAILY:**
```json
{ "missionFileName":"edificio_A.kmz","label":"Pattuglia mattutina","type":"DAILY","timeHHMM":"06:00","daysOfWeek":[1,2,3,4,5] }
```
**Esempio INTERVAL:**
```json
{ "missionFileName":"edificio_A.kmz","label":"Ciclo 2 ore","type":"INTERVAL","intervalMinutes":120 }
```

#### RTSP / Camera
| Metodo | Path | Descrizione |
|---|---|---|
| POST | `/rtsp/start` | Avvia stream RTSP (porta 8554, user `admin`, pass `admin123`) |
| POST | `/rtsp/stop` | Ferma stream |
| GET | `/rtsp/status` | `{streaming, cameraIndex, availableCameras, videoSource, ...}` |
| POST | `/rtsp/camera` | `{"index":"LEFT_OR_MAIN"}` — cambia camera |
| POST | `/rtsp/source` | `{"source":"WIDE_CAMERA"}` — cambia sorgente video |

#### DJI Simulator (hardware richiesto)
| Metodo | Path | Descrizione |
|---|---|---|
| POST | `/dji-simulator/start` | `{"lat":41.9,"lon":12.5,"satellites":12}` |
| POST | `/dji-simulator/stop` | Disattiva simulatore DJI SDK |
| GET | `/dji-simulator/status` | `{"enabled":true/false}` |

#### Debug
| Metodo | Path | Descrizione |
|---|---|---|
| GET | `/debug/sdk-methods` | Dump metodi SDKManager, MediaDataCenter e LiveStreamManager a runtime |
| GET | `/debug/mission-methods` | Dump metodi WaypointMissionManager a runtime |
| GET | `/debug/gimbal-methods` | Scan campi GimbalKey + prova getValue su ognuno — per trovare le chiavi disponibili sull'SDK in uso |

---

### 5.13 Struttura file Android

```
app/src/main/
├── AndroidManifest.xml
│     ├── permissions: INTERNET, GPS, BT, WAKE_LOCK, VIBRATE, POST_NOTIFICATIONS,
│     │                READ_PHONE_STATE, STORAGE, RECEIVE_BOOT_COMPLETED, USE_EXACT_ALARM
│     ├── DJI API key meta-data
│     ├── DJIAoaControllerActivity (USB accessory)
│     ├── SDKManagerService
│     ├── MissionAlarmReceiver (action: com.aberbaijan.wareman.MISSION_ALARM)
│     ├── BootReceiver         (action: android.intent.action.BOOT_COMPLETED)
│     └── MainActivity         (LAUNCHER)
│
├── java/com/aberbaijan/wareman/
│   ├── WareManApp.kt              ← Application; espone droneController
│   ├── DjiInitializer.kt          ← SDK init + registerApp + chiama registerMissionListeners
│   ├── MainActivity.kt            ← UI, ticker 1s, loop gimbal, ciclo di vita
│   ├── GimbalJoystickView.kt      ← custom View joystick 2D a molla per controllo gimbal
│   ├── LocalApiServer.kt          ← tutti gli endpoint HTTP/WS Ktor
│   ├── TelemetryDto.kt            ← TelemetryDto @Serializable, SimpleResult
│   ├── MissionDto.kt              ← MissionStatus, MissionFileInfo, LatLon,
│   │                                 ScheduleType, MissionSchedule, MissionScheduleRequest,
│   │                                 MissionGenerateRequest (incl. landingDescentAltM)
│   ├── KmzGenerator.kt            ← generazione KMZ WPML 1.0.2, miter-offset polygon
│   ├── MissionScheduler.kt        ← scheduling, AlarmManager, persistenza JSON
│   ├── MissionAlarmReceiver.kt    ← BroadcastReceiver per allarmi missione
│   ├── BootReceiver.kt            ← BroadcastReceiver per reboot
│   └── dji/
│       ├── DroneController.kt     ← tutto il DJI SDK: telemetria, missioni, RTSP,
│       │                             gimbal (rotateGimbalPitch, setGimbalVelocity,
│       │                             resolveGimbalManager, buildGimbalRotation,
│       │                             rotateGimbalViaKey), listener
│       └── TelemetryData.kt       ← data class interna (non serializzata)
│
└── res/
    ├── layout/activity_main.xml   ← include GimbalJoystickView + tvGimbalPitch
    └── xml/accessory_filter.xml   ← filtro USB AOA per il DJI SDK
```

---

## 6. Server Python — wareman-server

**Percorso:** `C:\Users\digif\wareman-server`

### 6.1 Struttura e responsabilità

Il server è l'**intermediario** tra la dashboard e l'RC Android. Astrae la differenza tra drone reale e simulato: la dashboard non sa (e non deve sapere) in quale modalità si trova.

Ha anche il compito di fare **fan-out** della telemetria: un solo producer (Android o simulator) → N client React connessi. Senza il server, ogni browser dovrebbe connettersi direttamente all'RC, creando N connessioni WS parallele sull'app Android.

**`main.py`** è il punto di ingresso:
- Crea l'app FastAPI
- Al lifespan avvia il task di background (`ws_relay` o `simulator`) e `go2rtc`
- Espone `switch_mode()` (usato da `simulator_ctrl.py` per il cambio modalità a runtime)
- Serve i file statici della dashboard (`static/`) su `GET /` e `GET /dashboard`
- Espone `WS /ws/telemetry` come endpoint fan-out

---

### 6.2 config.py — configurazione runtime

```python
ANDROID_IP   = os.getenv("ANDROID_IP",   "192.168.43.1")
ANDROID_PORT = int(os.getenv("ANDROID_PORT", "8080"))
SERVER_PORT  = int(os.getenv("SERVER_PORT",  "9000"))
MODE         = os.getenv("WAREMAN_MODE",  "proxy")  # "proxy" | "simulator"

GO2RTC_BINARY    = os.getenv("GO2RTC_BINARY",    "./go2rtc/go2rtc.exe")
GO2RTC_API_PORT  = int(os.getenv("GO2RTC_API_PORT",  "1984"))
GO2RTC_RTSP_PORT = int(os.getenv("GO2RTC_RTSP_PORT", "8555"))
```

`update_android_ip(ip, port)` aggiorna le variabili globali a runtime — chiamata da `config_router.py` quando la dashboard cambia l'IP dell'RC.

Il valore default `192.168.43.1` è l'IP gateway dell'hotspot Android (l'RC in modalità hotspot assegna questo IP a sé stesso).

---

### 6.3 WebSocket fan-out: ConnectionManager

`ws_manager.py` contiene `ConnectionManager`, un broadcaster asincrono **1 sorgente → N client**:

```python
class ConnectionManager:
    def __init__(self):
        self.active_connections: Set[WebSocket] = set()
        self._lock = asyncio.Lock()

    async def connect(self, ws: WebSocket):
        await ws.accept()
        async with self._lock:
            self.active_connections.add(ws)

    async def broadcast(self, message: str):
        # copia il set per evitare race conditions durante l'iterazione
        async with self._lock:
            targets = set(self.active_connections)
        dead = set()
        for ws in targets:
            try:
                await ws.send_text(message)
            except Exception:
                dead.add(ws)   # client disconnesso → rimosso silenziosamente
        if dead:
            async with self._lock:
                self.active_connections -= dead
```

Il singleton `manager = ConnectionManager()` è importato da tutti i moduli che devono fare broadcast.

---

### 6.4 Modalità proxy: http_proxy e ws_relay

**`proxy/http_proxy.py`** — funzioni di forwarding HTTP:

```python
async def proxy_get(path: str) -> dict:
    async with httpx.AsyncClient(base_url=_base_url(), timeout=10.0) as client:
        r = await client.get(path)
        r.raise_for_status()
        return r.json()

async def proxy_post(path: str, json: dict | None = None) -> dict: ...
async def proxy_post_file(path: str, filename: str, data: bytes) -> dict: ...
```

`_base_url()` legge `config.ANDROID_IP` e `config.ANDROID_PORT` dinamicamente — quindi se l'IP cambia a runtime, le chiamate successive usano già il nuovo IP.

**`proxy/ws_relay.py`** — relay WebSocket con riconnessione automatica:

```python
async def android_ws_relay_task():
    while True:
        try:
            async with websockets.connect(config.ANDROID_WS_URL) as ws:
                async for message in ws:
                    await manager.broadcast(str(message))
        except asyncio.CancelledError:
            raise
        except Exception:
            await asyncio.sleep(2.0)  # Android non raggiungibile → riprova
```

Ogni messaggio ricevuto da Android viene immediatamente broadcastato a tutti i client React connessi.

---

### 6.5 Modalità simulator: drone_sim

**`simulator/waypoints.py`** — percorso di default:

```python
DEFAULT_WAYPOINTS = [
    (41.9028, 12.4964,  0.0),   # home / decollo
    (41.9028, 12.4964, 30.0),   # salita a 30m
    (41.9038, 12.4964, 30.0),   # tratto nord
    (41.9038, 12.4984, 30.0),   # tratto est
    (41.9028, 12.4984, 30.0),   # tratto sud
    (41.9028, 12.4964, 30.0),   # tratto ovest
    (41.9028, 12.4964,  5.0),   # discesa a 5m
    (41.9028, 12.4964,  0.0),   # atterraggio
]
CRUISE_SPEED_MS   = 8.0   # m/s orizzontale
VERTICAL_SPEED_MS = 2.0   # m/s salita/discesa
```

**`simulator/drone_sim.py`** — task asincrono:

Ogni `TICK_DT = 0.5s`:
1. Avanza `seg_progress += speed * TICK_DT` nel segmento corrente
2. Quando il segmento è completato, passa al successivo; quando l'ultimo è completato, ricomincia da capo e resetta la batteria a 95%
3. Calcola `t = seg_progress / seg_len` (fattore interpolazione 0–1)
4. Interpola lat, lon, alt linearmente
5. Calcola bearing haversine → yaw e componenti velocità
6. Scarica batteria di 1% ogni 60 secondi
7. Costruisce `TelemetryDto`, chiama `update_simulated_telemetry()` e `manager.broadcast()`

**`simulator/sim_state.py`** — stato thread-safe:

```python
_state: TelemetryDto = TelemetryDto(...)  # stato iniziale
_lock = threading.Lock()

def get_simulated_telemetry() -> TelemetryDto:
    with _lock: return _state.model_copy()

def update_simulated_telemetry(new: TelemetryDto) -> None:
    global _state
    with _lock: _state = new
```

Il `threading.Lock` (non `asyncio.Lock`) è necessario perché `GET /telemetry` viene chiamato da thread Uvicorn mentre il simulatore usa asyncio.

---

### 6.6 go2rtc: video relay

`go2rtc` è un binario Go esterno (`./go2rtc/go2rtc.exe`) che gestisce il relay video con supporto WebRTC e MJPEG. Viene avviato come subprocess da `video/go2rtc_manager.py`.

**`video/go2rtc_config.py`** genera la configurazione YAML a runtime:

In modalità **proxy** (drone reale):
```yaml
api:
  listen: ":1984"
  origin: "*"
rtsp:
  listen: ":8555"
streams:
  drone_live:
    - rtsp://admin:admin123@192.168.43.1:8554/streaming/live/1
```

In modalità **simulator** (test pattern ffmpeg):
```yaml
streams:
  drone_live:
    - exec:ffmpeg -re -f lavfi -i smptebars=size=1280x720:rate=30
             -vcodec libx264 -preset ultrafast -tune zerolatency
             -b:v 1M -f h264 pipe:1#video=h264
```

go2rtc espone:
- **Porta 1984**: API WebRTC e MJPEG (usata dalla dashboard)
- **Porta 8555**: server RTSP secondario (opzionale)

La config viene rigenerata e go2rtc riavviato ogni volta che si cambia modalità o IP Android.

---

### 6.7 Routers FastAPI

Ogni router è un `APIRouter` montato su `main.py`. Il pattern comune:

```python
@router.get("/telemetry", response_model=TelemetryDto)
async def telemetry():
    if config.MODE == "proxy":
        try:
            return await proxy_get("/telemetry")
        except Exception as e:
            return JSONResponse(status_code=502, content={"error": str(e)})
    return get_simulated_telemetry()
```

Ogni endpoint controlla `config.MODE` e sceglie tra proxy (forward verso Android) o risposta simulata.

| Router | Prefisso | Responsabilità |
|---|---|---|
| `telemetry.py` | nessuno | `/health`, `/telemetry`, `/battery` |
| `mission.py` | `/mission` | pause, resume, stop, upload, status, folder |
| `rtsp.py` | `/rtsp` | start, stop, status, camera, source |
| `simulator_ctrl.py` | nessuno | `/simulator/mode`, `/dji-simulator/*` |
| `config_router.py` | `/config` | `/config/android` (aggiorna IP RC a runtime) |

---

### 6.8 Endpoint API Python (porta 9000)

La porta 9000 espone tutti gli endpoint Android più quelli aggiuntivi del server Python. In modalità proxy li forward all'Android; in modalità simulator risponde con dati fittizi.

**Endpoint esclusivi del server Python (non esistono sull'Android):**

| Metodo | Path | Descrizione |
|---|---|---|
| GET | `/simulator/mode` | `{"mode":"proxy"}` o `{"mode":"simulator"}` |
| POST | `/simulator/mode` | `{"mode":"proxy"|"simulator"}` — cambia modalità a runtime |
| GET | `/config/android` | `{"ip":"192.168.43.1","port":8080}` |
| POST | `/config/android` | `{"ip":"...","port":8080}` — aggiorna IP Android a runtime |
| WS | `/ws/telemetry` | Fan-out: invia TelemetryDto a tutti i browser connessi |
| GET | `/` o `/dashboard` | Serve `static/index.html` (dashboard React buildata) |
| GET | `/docs` | Swagger UI con documentazione interattiva di tutti gli endpoint |

---

### 6.9 Struttura file Python

```
wareman-server/
├── main.py                 ← FastAPI app, lifespan, WS endpoint, static files
├── config.py               ← variabili globali IP, porta, modalità, percorsi go2rtc
├── models.py               ← Pydantic: TelemetryDto, SimpleResult, ModeRequest, ...
├── ws_manager.py           ← ConnectionManager (fan-out broadcaster)
├── requirements.txt        ← fastapi, uvicorn, httpx, websockets, pydantic, pyyaml
├── proxy/
│   ├── http_proxy.py       ← proxy_get, proxy_post, proxy_post_file (httpx)
│   └── ws_relay.py         ← android_ws_relay_task (riconnessione automatica)
├── simulator/
│   ├── drone_sim.py        ← simulator_broadcast_task (tick 500ms)
│   ├── sim_state.py        ← get/update_simulated_telemetry (thread-safe)
│   └── waypoints.py        ← DEFAULT_WAYPOINTS, CRUISE_SPEED_MS, VERTICAL_SPEED_MS
├── routers/
│   ├── telemetry.py        ← /health, /telemetry, /battery
│   ├── mission.py          ← /mission/* (pause, resume, stop, upload, status, folder)
│   ├── rtsp.py             ← /rtsp/* (start, stop, status, camera, source)
│   ├── simulator_ctrl.py   ← /simulator/mode, /dji-simulator/*
│   └── config_router.py    ← /config/android
├── video/
│   ├── go2rtc_manager.py   ← start_go2rtc(), stop_go2rtc() (subprocess asyncio)
│   └── go2rtc_config.py    ← generate_real_config(), generate_sim_config()
├── go2rtc/
│   └── go2rtc.exe          ← binario go2rtc (non in git, da scaricare separatamente)
└── static/                 ← build della dashboard (npm run build → dist/ → qui)
```

---

## 7. Dashboard React — wareman-dashboard

**Percorso:** `C:\Users\digif\AndroidStudioProjects\WareMan_updated\wareman-dashboard`

SPA React + TypeScript. Si connette **solo al server Python** (porta 9000), mai direttamente all'Android.

### 7.1 App.tsx — stato globale e WebSocket

`App.tsx` è il componente radice. Gestisce:
- L'IP del server Python (salvato in `localStorage`, default `127.0.0.1`)
- La connessione WebSocket a `ws://<serverIp>:9000/ws/telemetry`
- Lo stato `telemetry: TelemetryDto | null`
- Lo stato `mode: ServerMode` ("proxy" | "simulator")
- La riconnessione automatica ogni 3 secondi se il WS si chiude

```typescript
const connectWs = (ip: string) => {
  const ws = new WebSocket(`ws://${ip}:9000/ws/telemetry`)
  ws.onmessage = (e) => setTelemetry(JSON.parse(e.data))
  ws.onclose = () => {
    setWsStatus('disconnected')
    reconnectTimer.current = setTimeout(() => connectWs(ip), 3000)
  }
}
```

Tutti i componenti figli ricevono `telemetry` e `baseUrl = http://<serverIp>:9000` come props.

---

### 7.2 Header.tsx

Barra superiore con:
- Logo "WareMan" + badge modalità (PROXY / SIMULATOR)
- `productType` del drone quando connesso
- Badge `FLYING` / modalità volo / percentuale batteria
- Indicatore WS: pallino verde (LIVE), giallo (CONNECTING), rosso (OFFLINE)
- **IP RC Android** (modificabile inline → `POST /config/android` per aggiornare il server)
- **IP server Python** (modificabile inline → salva in `localStorage`, riconnette WS)

---

### 7.3 ModeBar.tsx

Barra sotto l'header con due bottoni: **Proxy → Android** e **Simulatore Python**.

Al click chiama `POST /simulator/mode { "mode": "..." }`. Il server risponde con la modalità effettiva dopo aver riavviato il task di background e go2rtc.

---

### 7.4 TelemetryPanel.tsx

Pannello sinistro con i dati di volo in tempo reale.

**`BatteryBar`:** barra di progresso colorata.
- > 50%: verde (`var(--green)`)
- > 20%: giallo (`var(--yellow)`)
- ≤ 20%: rosso (`var(--red)`)

**`AttitudeIndicator`:** orizzonte artificiale CSS.
- Un div `attitude-horizon` contiene sky (blu) e ground (marrone), divisi a metà.
- `transform: rotate(${-roll}deg) translateY(${pitchPx}px)` — il pitch è convertito in pixel: ±30° di pitch → ±30px di spostamento verticale. Il roll ruota l'orizzonte.
- Un crosshair fisso sovrapposto indica il centro dell'aereo.

**`TelemItem`:** coppia label/valore con colore opzionale (verde se ok=true, rosso se ok=false).

Sezioni: Battery, Attitude (indicator + pitch/roll/yaw), Status (registered/connected/flying/mode/GPS), Position (lat/lon/alt), Velocity (Vx/Vy/Vz).

---

### 7.5 MapView.tsx

Mappa Leaflet con traccia GPS del percorso.

**Inizializzazione:** mappa OpenStreetMap centrata su Roma (41.9028, 12.4964), zoom 15.

**Marker drone:**
```typescript
function droneIcon(yawDeg: number) {
  return L.divIcon({
    html: `<div style="transform:rotate(${yawDeg}deg)">
             <svg fill="#39FF14"><polygon points="12,2 16,20 12,16 8,20"/></svg>
           </div>`
  })
}
```
Il triangolo SVG verde punta verso nord a yaw=0° e ruota con il valore di yaw del drone.

**Traccia GPS:** `L.Polyline` verde aggiornata ad ogni messaggio di telemetria. Max 500 punti (se supera, rimuove il più vecchio con `shift()`).

**Controlli:**
- **Follow**: toggle pan automatico della mappa sulla posizione del drone
- **Traccia on/off**: abilita/disabilita la polyline e la svuota
- **Clear**: azzera i punti della traccia senza disabilitarla

---

### 7.6 MissionControl.tsx

Pannello per il controllo delle missioni.

**Upload KMZ:** `<input type="file" accept=".kmz">` + pulsante "Upload & Start" che invia `POST /mission/upload` come `multipart/form-data`. Se la risposta ha `success !== false`, salva il nome del file in `stopFilename`.

**Controllo missione:** bottoni Pausa (`POST /mission/pause`) e Riprendi (`POST /mission/resume`).

**Stop:** campo di testo pre-compilato con il nome del file corrente + pulsante "Stop" (`POST /mission/stop`).

**Log:** gli ultimi 60 messaggi di risposta, con timestamp e colore (verde=OK, rosso=errore).

In modalità `simulator` mostra un avviso che i comandi sono simulati.

---

### 7.7 VideoPanel.tsx

Pannello per il live video, il più complesso della dashboard.

**Controllo RTSP:** bottoni Start/Stop. All'avvio chiama `POST /rtsp/start` e mostra l'URL RTSP ricevuto (con bottone copia).

**Camera switcher:** appare solo quando lo stream è attivo e ci sono più sorgenti. Chiama `POST /rtsp/source { "source": "WIDE_CAMERA" | "INFRARED_CAMERA" }`.

**Player WebRTC (default):** componente `WebRTCPlayer` che implementa una connessione WebRTC nativa:

```
1. Crea RTCPeerConnection con STUN Google
2. Aggiunge transceivers video+audio in recvonly
3. Crea offer SDP locale
4. Apre WS verso go2rtc: ws://serverIp:1984/api/ws?src=drone_live
5. Invia offer: { type: "webrtc/offer", value: sdp }
6. Riceve answer: { type: "webrtc/answer", value: sdp } → setRemoteDescription
7. Scambia ICE candidates
8. ontrack → videoRef.current.srcObject = e.streams[0] → play()
```

**Player MJPEG (fallback):** `<img src="http://serverIp:1984/api/stream.mjpeg?src=drone_live">`. Più compatibile ma consuma più banda.

---

### 7.8 SimulatorPanel.tsx

Controlla il simulatore **interno al DJI SDK** (on-device, diverso dal simulator Python).

In modalità **proxy**: mostra i campi lat/lon/satelliti e i bottoni Avvia/Ferma. Chiama `POST /dji-simulator/start` e `/dji-simulator/stop` (forwarded all'Android via proxy). Il drone fisico sull'RC appare connesso in DJI Assistant 2 ma rimane a terra.

In modalità **simulator**: mostra un messaggio esplicativo. I controlli DJI SDK non sono disponibili perché non c'è un RC fisico — il "drone" è già il simulatore Python.

---

### 7.9 Build e deployment

```bash
# Sviluppo (hot reload su localhost:5173)
cd wareman-dashboard
npm install
npm run dev

# Build di produzione
npm run build       # output in dist/

# Deployment nel server Python
cp -r dist/* ../wareman-server/static/
```

Dopo la copia, la dashboard è servita direttamente dal server Python su `GET /` senza bisogno di un web server separato.

---

## 8. Flussi dati end-to-end

### Flusso 1: Telemetria in modalità proxy (dal drone al browser)

```
Drone DJI
  │  IMU, GPS, batteria via link radio 2.4/5.8 GHz
  ▼
RC DJI — DroneController.readTelemetry()
  │  KeyManager.getValue(...) per ogni chiave DJI
  ▼
RC DJI — LocalApiServer /ws/telemetry
  │  TelemetryDto serializzata JSON, push ogni 500ms
  ▼
Server Python — proxy/ws_relay.py: android_ws_relay_task
  │  riceve messaggio → manager.broadcast(message)
  ▼
ConnectionManager.active_connections (tutti i browser connessi)
  │  ws.send_text(message) per ogni client
  ▼
Browser — App.tsx: ws.onmessage → setTelemetry(JSON.parse(data))
  │
  ├─► TelemetryPanel: aggiorna BatteryBar, AttitudeIndicator, griglia valori
  └─► MapView: sposta marker drone, aggiunge punto alla traccia GPS
```

### Flusso 2: Telemetria in modalità simulator

```
Server Python — simulator/drone_sim.py: simulator_broadcast_task
  │  ogni 500ms:
  │  1. calcola posizione interpolata sui DEFAULT_WAYPOINTS
  │  2. calcola yaw, velocità, batteria
  │  3. costruisce TelemetryDto
  │  4. update_simulated_telemetry(telemetry)
  │  5. manager.broadcast(telemetry.model_dump_json())
  ▼
Browser — stessa catena del flusso 1 da ConnectionManager in poi
```

### Flusso 3: Generazione e avvio missione perimetrale

```
Browser — MissionControl: POST /mission/generate + POST /mission/start
  │
  ▼
Server Python (proxy) — forwarda entrambe le richieste all'Android
  │
  ▼
RC DJI — POST /mission/generate:
  │  1. KmzGenerator.buildPerimeterWaypoints(corners, alt, offset)
  │     └── offsetPolygon(): GPS→cartesiano, calcola miter offset, GPS←cartesiano
  │  2. KmzGenerator.generate(params, folder)
  │     ├── buildTemplateKml() → XML
  │     ├── buildWaylinesWpml() → XML
  │     └── ZipOutputStream → edificio_A.kmz
  │  Risposta: { filename, waypointCount, distanceM, durationS }
  │
  ▼
RC DJI — POST /mission/start { filename: "edificio_A.kmz" }:
  │  1. invokeWithLatch(manager, "pushKMZFileToAircraft", path)  ← upload RF al drone
  │  2. invokeWithLatch(manager, "startMission", fileName)
  │  Risposta: SimpleResult(true, ...)
  │
  ▼
Drone DJI — esegue missione autonomamente
  │  callback → DjiInitializer registeredListeners
  ▼
RC DJI — listenerMissionState = "EXECUTING"
  │  listenerCurrentWaypoint aggiornato ad ogni waypoint
  ▼
Browser — /ws/mission push ogni secondo → MissionControl log
```

### Flusso 4: Esecuzione schedule automatico

```
AlarmManager
  │  scatta a nextRunMs → ACTION_MISSION_ALARM
  ▼
MissionAlarmReceiver.onReceive()
  │  goAsync() ← estende la finestra oltre i 10s
  └── Thread {
        MissionScheduler.onAlarmFired(scheduleId)
          ├── legge schedule dalla mappa in memoria
          ├── verifica enabled == true
          ├── (appContext as WareManApp).droneController
          ├── droneController.startMissionByName(fileName)  ← blocca ~5-90s
          ├── updateAfterRun(): lastRunMs, lastRunResult, nextRunMs
          ├── saveToDisk(): riscrive mission_schedules.json
          └── reschedule(): alarmManager.setAndAllowWhileIdle(nextRunMs)
      }.start()
```

### Flusso 5: Video live dal drone al browser (modalità proxy)

```
Drone DJI (camera H.264/H.265)
  │  streaming interno al DJI SDK
  ▼
RC DJI — DJI LiveStreamManager (porta 8554 RTSP)
  │  rtsp://admin:admin123@<IP_RC>:8554/streaming/live/1
  ▼
Server Python — go2rtc (subprocess, porta 1984)
  │  sorgente RTSP → ri-encode/relay per WebRTC e MJPEG
  ▼
Browser — VideoPanel: WebRTCPlayer
  │  RTCPeerConnection ← offer/answer via WS go2rtc :1984/api/ws
  │  ontrack → <video>.srcObject = stream → play()
  ▼
Utente vede il live video nel browser
```

### Flusso 6: Controllo gimbal via joystick (sull'RC)

```
Utente trascina GimbalJoystickView (sull'RC)
  │  onVelocity(pitch, yaw)  ← valori -1..+1
  ▼
MainActivity — gimbalVelocityRunnable (loop 10 Hz)
  │  pitch * GIMBAL_MAX_DEG_PER_SEC  → pitchDegPerSec
  │  yaw   * GIMBAL_MAX_DEG_PER_SEC  → yawDegPerSec
  ▼
DroneController.setGimbalVelocity(pitchDegPerSec, yawDegPerSec)
  │  resolveGimbalManager() → GimbalManager (singleton o via MediaDataCenter)
  │  buildGimbalRotation(type, pitch, mode=SPEED)
  │  GimbalManager.rotate(rotation, callback)
  ▼
Drone DJI — gimbal si muove alla velocità indicata

Utente solleva il dito → onStop()
  │  gimbalLoopActive = false
  │  setGimbalVelocity(0.0, 0.0) → gimbal si ferma
  └── ticker 1s: getCurrentGimbalPitch() → tvGimbalPitch aggiornato
```

---

## 9. Punti critici e limitazioni note

### Listener DJI: nomi non verificati su hardware reale

I nomi delle interfacce listener e dei metodi callback nel DJI SDK v5 sono stati inferiti dalla struttura tipica dell'SDK ma **non verificati con un drone fisico**. Se i listener non si registrano, `getMissionStatus()` fa polling come fallback senza crashare, ma lo stato è meno aggiornato.

**Come verificare:** con il drone connesso, chiamare `GET /debug/mission-methods` e confrontare i nomi reali con le costanti `MISSION_STATE_LISTENER_CANDIDATES` e `MISSION_PROGRESS_LISTENER_CANDIDATES` in `DroneController.kt`. Correggere i nomi se necessario.

### Gimbal control: percorso dipende dalla versione SDK

`resolveGimbalManager()` prova più percorsi perché il modo di accedere al `GimbalManager` cambia tra versioni del DJI SDK v5. Se entrambi i percorsi falliscono, il fallback usa `rotateGimbalViaKey()` che tenta più nomi di chiave action. `GET /debug/gimbal-methods` aiuta a identificare quale chiave è disponibile sull'SDK in uso.

### readTelemetry() sul main thread

`readTelemetry()` è chiamato dal ticker di `MainActivity` sul main thread. Il metodo è normalmente rapido (DJI KeyManager risponde in pochi ms), ma potrebbe causare un ANR se l'SDK internamente blocca. Finora non verificato.

### WareManApp.droneController può essere null

Tra il boot del dispositivo e la creazione di `MainActivity`, il campo `droneController` è `null`. Se un allarme schedulato scatta in quel lasso di tempo, `MissionScheduler.onAlarmFired()` logga un warning e la missione non viene eseguita. Non è un crash, ma una missione persa.

### AlarmManager: precisione ~1–2 minuti

`setAndAllowWhileIdle` in modalità Doze può ritardare di qualche minuto. Per la sorveglianza è accettabile. Se servisse precisione al secondo: usare `setExactAndAllowWhileIdle` + permesso `SCHEDULE_EXACT_ALARM` (da concedere manualmente su Android 12+).

### Generazione KMZ: poligoni concavi

`offsetPolygon` funziona bene per edifici convessi. Per forme a L, U, T alcuni vertici rientranti potrebbero ricevere un offset superiore al previsto (il `cosAlpha` viene cappato a 0.10 per evitare valori infiniti). Soluzione: dividere il perimetro in sotto-poligoni convessi.

### Packaging exclusions Ktor + Netty

`META-INF/INDEX.LIST` e `META-INF/io.netty.versions.properties` devono restare nelle `excludes` del `build.gradle.kts`. Rimuoverle causa `DuplicateFilesException` al build perché Ktor include Netty che porta questi file.

### arm64-v8a esclusivamente

Il DJI SDK v5 ha librerie native solo per arm64-v8a. L'app non gira su emulatori x86/x86_64 e deve essere installata sull'RC DJI fisico. Per sviluppo senza hardware: usare il simulatore Python del server (modalità `simulator`).

### IP Android hardcoded a 192.168.43.1

Il default dell'IP Android nel server Python corrisponde all'hotspot Android standard. Se l'RC usa una rete Wi-Fi diversa o un IP diverso, va aggiornato dalla dashboard (Header → campo "RC: ...") o tramite la variabile d'ambiente `ANDROID_IP`.

---

## 10. Guida operativa — come avviare tutto

### Setup iniziale

**1. App Android — build e installazione sull'RC:**
```bash
cd WareMan
./gradlew assembleDebug
# connetti RC via USB al PC con ADB abilitato
./gradlew installDebug
```

**2. Server Python — prima esecuzione:**
```bash
cd wareman-server
python -m venv .venv
.venv\Scripts\activate        # Windows
pip install -r requirements.txt
# scarica il binario go2rtc da https://github.com/AlexxIT/go2rtc/releases
# e mettilo in wareman-server/go2rtc/go2rtc.exe
```

**3. Dashboard React — build:**
```bash
cd wareman-dashboard
npm install
npm run build
# copia il build nel server Python
xcopy /E /Y dist\* ..\wareman-server\static\
```

### Avvio sistema completo (modalità proxy — drone reale)

```
1. Accendi il drone DJI
2. Accendi l'RC DJI
   └── apri l'app WareMan → attendi che SDK status diventi "OK"
       └── nota l'IP dell'RC mostrato in basso nell'app
3. Connetti il PC alla rete Wi-Fi dell'RC (hotspot o rete locale)
4. Avvia il server Python:
   cd wareman-server
   .venv\Scripts\activate
   python main.py
5. Apri il browser su http://localhost:9000
   └── nella dashboard, Header → RC: imposta l'IP dell'RC se diverso da 192.168.43.1
   └── verifica che il badge mostri "PROXY" e lo stato WS sia "LIVE"
   └── la telemetria inizia ad aggiornarsi in tempo reale
```

### Avvio sistema completo (modalità simulator — senza hardware)

```
1. Avvia il server Python:
   cd wareman-server
   .venv\Scripts\activate
   set WAREMAN_MODE=simulator && python main.py   # Windows
   WAREMAN_MODE=simulator python main.py          # Linux/Mac
2. Apri il browser su http://localhost:9000
   └── il badge mostra "SIMULATOR"
   └── la telemetria mostra un drone che esegue il percorso rettangolare simulato
   └── VideoPanel → Start mostra il pattern di colori ffmpeg via WebRTC
```

### Generare e avviare una missione perimetrale

```
1. Dashboard → MissionControl → Upload & Start KMZ
   OPPURE:
   POST http://localhost:9000/mission/generate
   {
     "name": "mio_edificio",
     "altitude": 30,
     "perimeter": [
       {"lat":41.8955,"lon":12.4720},
       {"lat":41.8962,"lon":12.4720},
       {"lat":41.8962,"lon":12.4733},
       {"lat":41.8955,"lon":12.4733}
     ],
     "offsetMeters": 5,
     "photoAtWaypoints": true,
     "gimbalPitchDeg": -30,
     "landingDescentAltM": 1.0
   }

2. POST http://localhost:9000/mission/start { "filename": "mio_edificio.kmz" }

3. Monitora su MapView (traccia GPS) e MissionControl (log stato)
   OPPURE: GET http://localhost:9000/mission/status ogni secondo
```

### Creare uno schedule ricorrente

```
# Pattuglia giornaliera alle 06:00 nei giorni feriali:
POST http://localhost:9000/schedule/create
{
  "missionFileName": "mio_edificio.kmz",
  "label": "Pattuglia mattutina",
  "type": "DAILY",
  "timeHHMM": "06:00",
  "daysOfWeek": [1, 2, 3, 4, 5]
}

# Pattuglia ogni 2 ore:
POST http://localhost:9000/schedule/create
{
  "missionFileName": "mio_edificio.kmz",
  "label": "Ciclo sorveglianza",
  "type": "INTERVAL",
  "intervalMinutes": 120
}
```

Gli schedule sono persistiti su `mission_schedules.json` nell'RC e sopravvivono ai riavvii.

### Controllare il gimbal dall'RC

Il gimbal si controlla fisicamente tramite il **joystick verde** nell'UI dell'app Android sull'RC:
- **Trascina in su/giù** → pitch (su = guarda in su, giù = nadir)
- **Trascina sinistra/destra** → yaw del gimbal
- **Rilascia** → si ferma, l'angolo corrente viene mostrato accanto al joystick

Per portare il gimbal a un angolo preciso via API:
```
# Porta il gimbal a -30° (guarda 30° sotto l'orizzonte)
POST http://localhost:8080/dji-simulator/start   ← non è questo
# Non esiste un endpoint REST per rotateGimbalPitch — è solo on-device via joystick.
# Il pitch automatico nelle missioni è configurato tramite gimbalPitchDeg in /mission/generate
```
