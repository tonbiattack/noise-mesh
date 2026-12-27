# Noise Mesh

Turn spare Android phones into a distributed, privacy-first noise monitoring network.

余った Android スマホを騒音センサーに変え、PC に複数地点の音量・騒音イベントを集約する OSS プロジェクトです。

## 構成（モノレポ）

| ディレクトリ | 内容 |
|---|---|
| `android/` | Kotlin / Jetpack Compose のセンサーアプリ（音量計測、foreground service、登録・送信・再送） |
| `server/` | Python 3.11+ / FastAPI / SQLite (WAL) の PC サーバー（pairing、認証、時系列保存、API、CSV、TLS） |
| `web/` | Vue 3 / TypeScript / Vite の管理画面 |
| `contracts/` | JSON Schema (2020-12) と正常/異常 fixture |
| `docs/` | 仕様と運用手順 |

## 現在の実装状況

**Pre-alpha** — 基盤と Android センサーの音量計測まで実装済みです。サーバー・Web は雛形のみで、計測値の登録・送信・集約は未実装です。

- [要件定義・基本設計](docs/SPEC.md)
- [実装タスク](https://github.com/tonbiattack/noise-mesh/issues)

### Android センサー（実装済み）

- 16 kHz / mono / 16-bit PCM をメモリ内で処理し、1 秒ごとの RMS・ピークを **未校正の dBFS** として表示します（dB SPL / dBA ではありません）。
- 100 ms 短窓のピークと品質フラグ（silent / clipped / read_error など）を計算します。
- 100 ms 短窓から突発音イベントを検出します。開始/終了の閾値（既定 -35 / -45 dBFS）、最小継続時間（開始 200 ms、終了 500 ms）、結合間隔（1000 ms）、クールダウンを設定可能にし、既定値は実測で調整する暫定値です。イベントは開始/終了/ピーク/閾値/品質フラグを持ち、音源や人物を特定しません。
- ユーザーが「計測開始」を押したときだけ foreground service（microphone タイプ）を開始し、常駐通知に停止ボタンを表示します。画面消灯後も計測を継続します。
- マイク権限の拒否、マイク競合、読み取りエラー、停止状態を画面に表示します。
- 生音声 PCM は保存・送信しません。

```powershell
# ユニットテスト
.\android\gradlew.bat -p android testDebugUnitTest

# デバッグ APK のビルド
.\android\gradlew.bat -p android assembleDebug
# 出力: android\app\build\outputs\apk\debug\app-debug.apk
```

### サーバー / Web（雛形のみ）

- サーバーは `GET /health` のみ実装しています。
- Web はビルド可能な最小画面のみ実装しています。

## 開発環境（Windows）

必要なもの: Python 3.11+、Node.js 22+、Android Studio / Android SDK（compileSdk 36）、Git。

```powershell
# 契約テスト
python -m pytest contracts -q

# サーバー（雛形）
python -m pip install -e "server[dev]"
python -m pytest server -q

# Web（雛形）
npm --prefix web install
npm --prefix web run lint
npm --prefix web run typecheck
npm --prefix web run build

# Android
.\android\gradlew.bat -p android testDebugUnitTest
```

## Privacy and accuracy

録音音声は保存・送信しません。未校正のマイクの値は dBFS として扱い、法的証明や音源の特定は行いません。

## ライセンス

MIT — [LICENSE](LICENSE) を参照してください。
