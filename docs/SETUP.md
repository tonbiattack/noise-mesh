# Noise Mesh setup (Windows)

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

## Web (skeleton)

```powershell
npm --prefix web install
npm --prefix web run lint
npm --prefix web run typecheck
npm --prefix web run build
```

## Android (skeleton)

Create `android/local.properties` (or set `ANDROID_HOME`) pointing to your SDK if Gradle cannot find it:

```properties
sdk.dir=C:\\Users\\<you>\\AppData\\Local\\Android\\Sdk
```

Then run:

```powershell
.\android\gradlew.bat -p android testDebugUnitTest
```

## Secrets and private data

- Never commit tokens, keystores, certificates/private keys, `.env` files or real measurements/recordings.
- `.gitignore` excludes `.env*`, `*.db*`, `*.pem`, `*.key`, `*.jks`, APKs and build outputs.
- Debug APKs are generated locally (`android/app/build/outputs/apk/debug/`) and are ignored by Git.
