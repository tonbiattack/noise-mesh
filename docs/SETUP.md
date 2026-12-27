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

## Server (skeleton)

```powershell
python -m pip install -e "server[dev]"
python -m pytest server -q
```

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
