# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## What is WareMan

WareMan is an Android app (minSdk 27, targetSdk 35) that bridges a DJI drone (via DJI Mobile SDK v5) to external systems over a local HTTP/WebSocket API. The app runs **directly on the DJI RC** (e.g. DJI RC Pro, RC Plus — Android-based smart controllers). The RC communicates with the drone via its built-in radio link; the RC's Wi-Fi then exposes drone telemetry and mission control to other machines on the same network.

The primary use case is **building perimeter surveillance**: the app generates KMZ mission files from GPS perimeter coordinates and schedules recurring patrol flights around a structure.

## Build commands

```bash
# Assemble debug APK
./gradlew assembleDebug

# Install on connected device
./gradlew installDebug

# Run unit tests
./gradlew test

# Run instrumented tests (requires connected device)
./gradlew connectedAndroidTest
```

The project targets `arm64-v8a` only — the DJI SDK native libs are arm64. NDK version `30.0.14904198` is required.

## Architecture

```
WareManApp (MultiDexApplication)
  ├── DjiInitializer          – singleton; SDKManager.init() + registerApp()
  │                             calls DroneController.registerMissionListeners()
  │                             on onRegisterSuccess()
  ├── MissionScheduler        – singleton; persists schedules to JSON file,
  │                             manages AlarmManager, re-arms alarms on boot
  ├── MissionAlarmReceiver    – BroadcastReceiver; fires scheduled missions
  ├── BootReceiver            – BroadcastReceiver; re-registers alarms after reboot
  └── MainActivity            – single activity, no fragments
        ├── DroneController   – all DJI interaction: telemetry, missions,
        │                       live video, RTSP, DJI simulator, event listeners
        └── LocalApiServer    – Ktor CIO HTTP/WS server on port 8080
```

**Data flow:**
1. `DjiInitializer` registers the app with DJI cloud. On `onRegisterSuccess` it calls `DroneController.registerMissionListeners()`.
2. `DroneController.readTelemetry()` polls DJI `KeyManager` synchronously on every call (no cache).
3. Mission event listeners (registered via reflection) push state/progress updates into `@Volatile` fields on `DroneController`; `getMissionStatus()` reads those fields first, then falls back to polling.
4. `MainActivity` has a 1-second `Handler` ticker that refreshes the UI `TextView`s.
5. `LocalApiServer` serves all HTTP REST + WebSocket endpoints, delegating to `DroneController` and `MissionScheduler`.
6. `MissionScheduler` stores schedules in `filesDir/mission_schedules.json`. `AlarmManager` fires `MissionAlarmReceiver` at the scheduled time; the receiver calls `DroneController.startMissionByName()` on a background thread via `goAsync()`.

**DJI SDK integration quirks:**
- Many DJI v5 API classes are `compileOnly` stubs. The real implementation comes from `dji-sdk-v5-networkImp` at runtime. All calls to internal types (`WaypointMissionManager`, `LiveStreamManager`, `MediaDataCenter`, listener interfaces) are made via **reflection** in `DroneController`.
- `Helper.install(application)` from `com.cySdkyc.clx` must be called in `attachBaseContext`.
- The DJI API key is in `AndroidManifest.xml` under `com.dji.sdk.API_KEY`.
- Mission listener interface names are unknown at compile time: `DroneController` tries multiple candidate class names and logs a warning if none match.

## Key files

| File | Purpose |
|------|---------|
| `dji/DroneController.kt` | All drone interaction. Telemetry, missions, RTSP, DJI simulator, event listeners |
| `LocalApiServer.kt` | Ktor server — all HTTP/WS routes |
| `DjiInitializer.kt` | DJI SDK init + registration singleton |
| `MissionScheduler.kt` | Schedule persistence + AlarmManager management |
| `MissionAlarmReceiver.kt` | BroadcastReceiver — executes a scheduled mission |
| `BootReceiver.kt` | BroadcastReceiver — re-registers alarms after device reboot |
| `KmzGenerator.kt` | Generates DJI WPML 1.0.2 KMZ files from GPS perimeter coordinates |
| `MissionDto.kt` | All mission-related `@Serializable` DTOs: MissionStatus, MissionFileInfo, MissionSchedule, MissionGenerateRequest, etc. |
| `TelemetryDto.kt` | `@Serializable` telemetry DTO + `SimpleResult` |
| `dji/TelemetryData.kt` | Internal (non-serialized) telemetry data class |
| `WareManApp.kt` | Application class; exposes `droneController` var for BroadcastReceivers |
| `AndroidManifest.xml` | USB AOA filter, DJI API key, permissions, receiver declarations |

## Local API endpoints (port 8080)

### System
| Method | Path | Description |
|--------|------|-------------|
| GET | `/health` | Liveness check |

### Telemetry
| Method | Path | Description |
|--------|------|-------------|
| GET | `/telemetry` | Full `TelemetryDto` snapshot |
| GET | `/battery` | Battery percent only |
| WS | `/ws/telemetry` | Push `TelemetryDto` every 500 ms |

### Missions
| Method | Path | Description |
|--------|------|-------------|
| GET | `/mission/list` | List KMZ files in missions folder |
| GET | `/mission/folder` | Absolute path of missions folder |
| GET | `/mission/status` | Full `MissionStatus` (state, waypoint index, progress) |
| WS | `/ws/mission` | Push `MissionStatus` every second |
| POST | `/mission/upload` | Upload KMZ (multipart) and start immediately |
| POST | `/mission/start` | Start mission by filename `{ "filename": "x.kmz" }` |
| POST | `/mission/pause` | Pause active mission |
| POST | `/mission/resume` | Resume paused mission |
| POST | `/mission/stop` | Stop mission `{ "filename": "x.kmz" }` |
| POST | `/mission/generate` | Generate KMZ from GPS perimeter (see `MissionGenerateRequest`) |

### Scheduling
| Method | Path | Description |
|--------|------|-------------|
| GET | `/schedule/list` | List all schedules |
| POST | `/schedule/create` | Create a schedule (see `MissionScheduleRequest`) |
| GET | `/schedule/{id}` | Get single schedule |
| POST | `/schedule/{id}/enable` | Enable schedule |
| POST | `/schedule/{id}/disable` | Disable schedule (alarm cancelled, data kept) |
| DELETE | `/schedule/{id}` | Delete schedule permanently |

### RTSP / Camera
| Method | Path | Description |
|--------|------|-------------|
| POST | `/rtsp/start` | Start RTSP stream (port 8554, user `admin`, pass `admin123`) |
| POST | `/rtsp/stop` | Stop RTSP stream |
| GET | `/rtsp/status` | Stream status, camera index, available sources |
| POST | `/rtsp/camera` | Switch camera `{ "index": "LEFT_OR_MAIN" }` |
| POST | `/rtsp/source` | Switch video source `{ "source": "WIDE_CAMERA" }` |

### DJI Simulator (hardware required)
| Method | Path | Description |
|--------|------|-------------|
| POST | `/dji-simulator/start` | Enable DJI SDK simulator `{ "lat", "lon", "satellites" }` |
| POST | `/dji-simulator/stop` | Disable DJI SDK simulator |
| GET | `/dji-simulator/status` | `{ "enabled": true/false }` |

### Debug
| Method | Path | Description |
|--------|------|-------------|
| GET | `/debug/sdk-methods` | Dump SDKManager + LiveStreamManager methods at runtime |
| GET | `/debug/mission-methods` | Dump WaypointMissionManager methods at runtime |

## Mission generation: KmzGenerator

`KmzGenerator.buildPerimeterWaypoints(corners, altitude, offsetMeters)` expands a GPS polygon outward by `offsetMeters` using miter-offset geometry, then appends the first point to close the loop.

`KmzGenerator.generate(params, outputDir)` writes a valid DJI WPML 1.0.2 KMZ containing:
- `wpmz/template.kml` — mission definition
- `wpmz/waylines.wpml` — execution data

If `MissionParams.photoAtWaypoints = true`, each `<Placemark>` includes an `<wpml:actionGroup>` that runs `gimbalRotate` (to `gimbalPitchDeg`) then `takePhoto` on arrival.

`droneEnumValue` map: 77 = Mavic 3E/3T, 67 = M30/M30T, 89 = M350 RTK, 60 = M300 RTK.

## Mission scheduling: MissionScheduler

Schedules are stored in `context.filesDir/mission_schedules.json` (kotlinx.serialization JSON). Each schedule has a UUID `id`.

Two types:
- `DAILY`: fires at `timeHHMM` on `daysOfWeek` (ISO: 1=Mon…7=Sun; empty = every day).
- `INTERVAL`: fires every `intervalMinutes` minutes.

`AlarmManager.setAndAllowWhileIdle()` is used — no `SCHEDULE_EXACT_ALARM` permission required, precision ~1–2 min acceptable for surveillance.

`BootReceiver` re-registers all enabled alarms on `BOOT_COMPLETED`.

## Important constraints

- **No ViewModel / no Jetpack Compose** — classic View-based UI, `findViewById` throughout.
- **Single module** — only the `app` module.
- **Packaging exclusions** — `META-INF/INDEX.LIST` and `io.netty.versions.properties` must remain in `excludes` (Netty/Ktor conflict).
- **multiDexEnabled = true** — required by DJI SDK method count.
- **Reflection pattern** — all DJI internal API calls use `runCatching { ... }` so failures degrade gracefully without crashing the app.
- **`WareManApp.droneController`** — set by `MainActivity.onCreate()`; read by `MissionScheduler.onAlarmFired()` and `BootReceiver` path. Will be null before the Activity is created.
