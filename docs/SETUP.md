# Noise Mesh setup (Windows)

> 最短の起動手順は [README の Quick Start](../README.md#quick-start)、日常の使い方は [docs/USAGE.md](USAGE.md) を参照してください。このファイルは開発環境のセットアップと検証手順の記録です。

## Requirements

- Python 3.11+ (tested with 3.13)
- Node.js 22+ (tested with 26) and npm
- JDK 21 and Android SDK with platform 36 (compileSdk 36)
- Git and GitHub CLI (`gh`) for issue / PR workflow

## Contract tests

```powershell
python -m pip install jsonschema pytest tzdata
python -m pytest contracts -q
```

## Server

```powershell
python -m pip install -e "server[dev]"
python -m pytest server -q

# Run on loopback (default 127.0.0.1:8080)
python -m noise_mesh

# Publish to LAN with TLS (both files required; plain HTTP on LAN is rejected)
python -m noise_mesh --host 0.0.0.0 --port 8080 --ssl-certfile cert.pem --ssl-keyfile key.pem
```

The admin token is read from `NOISE_MESH_ADMIN_TOKEN` or generated on first start into the data directory (`%LOCALAPPDATA%\NoiseMesh\admin-token.txt` on Windows). Do not commit it.

If `web/dist` exists, the server serves the dashboard on the same origin. Use `--web-dir` to point at another build directory.

## Web (dashboard)

```powershell
npm --prefix web install
npm --prefix web run lint
npm --prefix web run typecheck
npm --prefix web test
npm --prefix web run build
```

Open `http://127.0.0.1:8080/` after starting the server and enter the admin token. The token is kept in the tab's `sessionStorage` only.

## Android (sensor app)

Create `android/local.properties` (or set `ANDROID_HOME`) pointing to your SDK if Gradle cannot find it:

```properties
sdk.dir=C:\\Users\\<you>\\AppData\\Local\\Android\\Sdk
```

Then run:

```powershell
.\android\gradlew.bat -p android testDebugUnitTest
.\android\gradlew.bat -p android assembleDebug
# APK: android\app\build\outputs\apk\debug\app-debug.apk
```

Cleartext HTTP is allowed only for `localhost` / `127.0.0.1` (debug loopback via `adb reverse`). LAN servers must use HTTPS with a certificate the device trusts.

## Integration verification (emulator)

The following procedure was used to verify the MVP on an Android emulator (not a physical device):

```powershell
# 1. Start the server with a throwaway data directory and a known admin token
$env:NOISE_MESH_DATA_DIR = "$env:TEMP\nm-e2e"
$env:NOISE_MESH_ADMIN_TOKEN = "<test-admin-token>"
$env:PYTHONPATH = "C:\apps\noise-mesh\server"
python -m noise_mesh --host 127.0.0.1 --port 8080

# 2. Start an emulator and forward loopback
adb -s emulator-5554 reverse tcp:8080 tcp:8080
adb -s emulator-5554 install -r android\app\build\outputs\apk\debug\app-debug.apk
adb -s emulator-5554 shell pm grant com.tonbiattack.noisemesh android.permission.RECORD_AUDIO
adb -s emulator-5554 shell pm grant com.tonbiattack.noisemesh android.permission.POST_NOTIFICATIONS

# 3. Issue a pairing code (admin token required)
$h = @{ Authorization = "Bearer <test-admin-token>" }
(Invoke-RestMethod -Uri http://127.0.0.1:8080/api/v1/admin/pairing-codes -Method Post -Headers $h -ContentType 'application/json' -Body '{}').code

# 4. In the app: enter server URL http://127.0.0.1:8080, room, display name, pairing code, tap 登録
# 5. Tap 計測開始, wait ~35 s, then check:
Invoke-RestMethod -Uri http://127.0.0.1:8080/api/v1/summary -Headers $h
Invoke-RestMethod -Uri "http://127.0.0.1:8080/api/v1/measurements?sensor_id=<sensor-id>" -Headers $h
```

Checks performed in this verification:

- Pairing creates a sensor; the app shows 登録済み and the sensor ID.
- Measurement starts a foreground service with a persistent notification and stop action; 1-second RMS/peak values are shown as uncalibrated dBFS.
- Batches arrive at `POST /api/v1/ingest`; `GET /api/v1/summary` shows the sensor online and measurement counts increasing.
- Stopping the server for ~70 s makes the app queue unsent items; restarting the server drains the queue with no duplicate `seq` values.
- A second sensor registered via the API with a synthetic event appears as a separate lane in the dashboard; revoking it rejects further ingest with 403.
- The dashboard (Overview / Timeline / Events / 設定 / Export) renders real data, keeps sensors in separate lanes, and labels values as uncalibrated dBFS.
- Stopping measurement and waiting 3 minutes marks the sensor offline in the dashboard.

## TLS for LAN use

Plain HTTP is rejected on non-loopback binds. Generate a certificate (for example with a local CA or `openssl`) and pass both files:

```powershell
python -m noise_mesh --host 0.0.0.0 --port 8080 --ssl-certfile cert.pem --ssl-keyfile key.pem
```

Install the CA certificate on the Android device so the app's platform TLS verification succeeds. Do not disable certificate verification.

## Physical-device verification (OPPO Reno7 A, Android 12)

Executed on 2026-12-27/28 JST with the debug APK (versionName 0.1.0) against the local server (`127.0.0.1:8080`, `adb reverse tcp:8080 tcp:8080`):

- Pairing and registration: code issued from the dashboard, `POST /api/v1/pair` succeeded (sensor-e7d45271, Bedroom / Reno7A, device_model `OPPO A201OP`, audio_config `UNPROCESSED / 16000 Hz / mono / pcm_16bit`).
- Measurement and upload: foreground service (microphone) and persistent notification confirmed; 1-second values reached `POST /api/v1/ingest` in 30-second batches; `GET /api/v1/summary` showed online status and increasing counts.
- 10-minute network disconnect: server stopped for 10 minutes; the app showed 694 queued items and `オフライン（送信を再試行しています）`; after restart all 1410 items were sent with no duplicates (session 1: 670, session 2: 740).
- Permission denial: revoking `RECORD_AUDIO` via system settings showed `マイク権限が必要です`; tapping start showed the system permission dialog and denial was handled without starting the service.
- Revocation: revoking a sensor returned 403 `sensor token revoked` on the next ingest.
- Two sensors: a second sensor (Living Room / SyntheticSensor) was registered via API; Overview, Timeline (separate lanes), Events and CSV identified both sensors by `sensor_id`.
- Screen off: with the screen off (Dozing) and USB charging, measurements continued (1957 → 2078 in about 2 minutes).
- Mic contention: starting the OPPO sound recorder while measuring did not produce a mic error on this device; the OS allowed concurrent capture and Noise Mesh continued measuring. The mic-error path is covered by unit tests.
- Secrets: the database stores only the sensor token hash; no raw token, admin token, or audio was found in the database or server logs.

## 24-hour soak test (in progress)

Started on 2026-12-28 00:04 JST on OPPO Reno7 A (Android 12, USB charging, screen off). The MVP acceptance requires at least one physical Android device measuring for 24 hours with the screen off. Record the following in the issue/PR when performed:

- Device model, Android version, app version, server version
- Battery level at start/end, charging state, power settings
- Screen-off duration and whether the foreground service stayed alive
- Measurement count, missing intervals, quality flags, event count
- Any OS interruptions (Doze, battery optimization, permission revocation, mic contention) and how they appeared in the dashboard
- Server/device logs with tokens and raw audio removed

Until the 24-hour run completes, report the integration status as "emulator and physical-device functional verification done, 24 h soak test in progress".

## Secrets and private data

- Never commit tokens, keystores, certificates/private keys, `.env` files or real measurements/recordings.
- `.gitignore` excludes `.env*`, `*.db*`, `*.pem`, `*.key`, `*.jks`, APKs and build outputs.
- Debug APKs are generated locally (`android/app/build/outputs/apk/debug/`) and are ignored by Git.
