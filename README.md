# WareMan

Android app that bridges a DJI drone to external systems over a local HTTP/WebSocket API. Runs directly on the **DJI RC** (RC Pro, RC Plus — Android-based smart controllers).

The RC communicates with the drone via its built-in radio link; the RC's Wi-Fi then exposes drone telemetry and mission control to other machines on the same network.

The primary use case is **building perimeter surveillance**: the app generates KMZ mission files from GPS perimeter coordinates and schedules recurring patrol flights around a structure.

## Requirements

- DJI RC Pro / RC Plus (Android-based smart controller)
- Android minSdk 27, targetSdk 35
- NDK `30.0.14904198` (arm64-v8a only)
- DJI Mobile SDK v5

## Build

```bash
# Debug APK
./gradlew assembleDebug

# Install on connected device
./gradlew installDebug

# Unit tests
./gradlew test
```

## Architecture

```
WareManApp (MultiDexApplication)
  ├── DjiInitializer       – DJI SDK init & registration
  ├── MissionScheduler     – schedule persistence + AlarmManager
  ├── MissionAlarmReceiver – executes scheduled missions
  ├── BootReceiver         – re-registers alarms after reboot
  └── MainActivity
        ├── DroneController  – telemetry, missions, RTSP, DJI simulator
        └── LocalApiServer   – Ktor HTTP/WS server on port 8080
```

## Local API (port 8080)

### Telemetry
| Method | Path | Description |
|--------|------|-------------|
| GET | `/telemetry` | Full telemetry snapshot |
| GET | `/battery` | Battery percent |
| WS | `/ws/telemetry` | Push telemetry every 500 ms |

### Missions
| Method | Path | Description |
|--------|------|-------------|
| GET | `/mission/list` | List KMZ files |
| GET | `/mission/status` | Mission state, waypoint index, progress |
| WS | `/ws/mission` | Push mission status every second |
| POST | `/mission/upload` | Upload KMZ (multipart) and start |
| POST | `/mission/start` | Start mission by filename |
| POST | `/mission/pause` | Pause active mission |
| POST | `/mission/resume` | Resume paused mission |
| POST | `/mission/stop` | Stop mission |
| POST | `/mission/generate` | Generate KMZ from GPS perimeter |

### Scheduling
| Method | Path | Description |
|--------|------|-------------|
| GET | `/schedule/list` | List all schedules |
| POST | `/schedule/create` | Create a schedule |
| POST | `/schedule/{id}/enable` | Enable schedule |
| POST | `/schedule/{id}/disable` | Disable schedule |
| DELETE | `/schedule/{id}` | Delete schedule |

### RTSP / Camera
| Method | Path | Description |
|--------|------|-------------|
| POST | `/rtsp/start` | Start RTSP stream (port 8554) |
| POST | `/rtsp/stop` | Stop RTSP stream |
| GET | `/rtsp/status` | Stream status |
| POST | `/rtsp/camera` | Switch camera |
| POST | `/rtsp/source` | Switch video source |

### DJI Simulator
| Method | Path | Description |
|--------|------|-------------|
| POST | `/dji-simulator/start` | Enable simulator |
| POST | `/dji-simulator/stop` | Disable simulator |
| GET | `/dji-simulator/status` | Simulator status |

## Mission Generation

`KmzGenerator` builds DJI WPML 1.0.2 KMZ files from a GPS polygon:
- Expands the perimeter outward by `offsetMeters` using miter-offset geometry
- Optionally triggers `gimbalRotate` + `takePhoto` at each waypoint

## Mission Scheduling

Two schedule types:
- **DAILY** — fires at `HH:MM` on selected days of the week
- **INTERVAL** — fires every N minutes

Schedules survive reboots via `BootReceiver` + `AlarmManager`.

## Related repos

- [wareman-server](https://github.com/Digizzz/wareman-server) — FastAPI proxy/simulator server
- [wareman-dashboard](https://github.com/Digizzz/wareman-dashboard) — React control dashboard
