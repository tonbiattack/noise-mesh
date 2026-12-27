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

**Pre-alpha** — 基盤、Android センサーの音量計測、PC サーバーの基本的な登録・保存・API まで実装済みです。Web は雛形のみです。

- [要件定義・基本設計](docs/SPEC.md)
- [実装タスク](https://github.com/tonbiattack/noise-mesh/issues)

### Android センサー（実装済み）

- 16 kHz / mono / 16-bit PCM をメモリ内で処理し、1 秒ごとの RMS・ピークを **未校正の dBFS** として表示します（dB SPL / dBA ではありません）。
- 100 ms 短窓のピークと品質フラグ（silent / clipped / read_error など）を計算します。
- 100 ms 短窓から突発音イベントを検出します。開始/終了の閾値（既定 -35 / -45 dBFS）、最小継続時間（開始 200 ms、終了 500 ms）、結合間隔（1000 ms）、クールダウンを設定可能にし、既定値は実測で調整する暫定値です。イベントは開始/終了/ピーク/閾値/品質フラグを持ち、音源や人物を特定しません。
- ユーザーが「計測開始」を押したときだけ foreground service（microphone タイプ）を開始し、常駐通知に停止ボタンを表示します。画面消灯後も計測を継続します。
- マイク権限の拒否、マイク競合、読み取りエラー、停止状態を画面に表示します。
- 管理画面で発行した登録コード（`XXXX-XXXX`）とサーバー URL から、センサーを登録（`POST /api/v1/pair`）してトークンを Keystore に保存します。登録後は `POST /api/v1/ingest` へ計測値・イベント・ハートビートを送信します（TLS 必須、`http://` は localhost デバッグ時のみ）。
- 送信は 30 秒ごと・1 リクエスト最大 300 件/1 MiB にまとめ、60 秒ごとに状態ハートビート（バッテリー・充電・計測状態・キュー件数）を送ります。失敗時は指数バックオフ＋ジッタで再試行します。
- 未送信データは端末内のキュー（JSONL、24 時間保持、最大 50,000 件）に保存し、アプリ再起動後も再送します。古いものから破棄した件数と継続失敗によるオフライン状態を画面に表示し、トークン失効時は再登録を促します。音声 PCM は送信しません。
- 生音声 PCM は保存・送信しません。

```powershell
# ユニットテスト
.\android\gradlew.bat -p android testDebugUnitTest

# デバッグ APK のビルド
.\android\gradlew.bat -p android assembleDebug
# 出力: android\app\build\outputs\apk\debug\app-debug.apk
```

### サーバー（実装済み） / Web（雛形のみ）

- FastAPI + SQLite (WAL) で、登録コードの発行・失効、センサー専用トークンの発行（サーバーには SHA-256 ハッシュのみ保存）と失効、センサー認証による `POST /api/v1/ingest` を実装しています。
- `POST /api/v1/ingest` は JSON Schema 検証、最大 300 件・1 MiB 上限、sensor ごとの rate limit（120 回/分）、`sensor_id` の権限照合、`sensor_id + session_id + seq` による冪等保存、UTC 時刻と受信時刻の記録、時刻異常の `time_uncertain` 付与を行います。
- 管理者認証（`Authorization: Bearer <admin token>`）で `GET /api/v1/sensors`、`GET /api/v1/measurements`、`GET /api/v1/events`、`GET /api/v1/summary`、`GET /api/v1/export.csv`（`sensor_id` / `from` / `to` / `cursor` / `limit`、UTC 半開区間、CSV 式インジェクション対策、単位は未校正 dBFS）を提供します。
- 保持期間は計測値 30 日・イベント 90 日で、`POST /api/v1/admin/cleanup` で削除できます。`GET /health` は個人情報・計測値を含みません。
- 管理者 token は `NOISE_MESH_ADMIN_TOKEN` か、データディレクトリの `admin-token.txt`（初回起動時に自動生成）から読み込みます。
- HTTP はループバックのみ許可し、LAN へ公開する場合は `--ssl-certfile` / `--ssl-keyfile` による TLS が必須です（HTTP のまま LAN バインドしようとすると起動を拒否します）。
- Web はビルド可能な最小画面のみ実装しています。

```powershell
# サーバー起動（既定は 127.0.0.1:8080）
python -m pip install -e "server[dev]"
python -m noise_mesh

# LAN に TLS で公開する場合
python -m noise_mesh --host 0.0.0.0 --port 8080 --ssl-certfile <cert.pem> --ssl-keyfile <key.pem>
```

## 開発環境（Windows）

必要なもの: Python 3.11+、Node.js 22+、Android Studio / Android SDK（compileSdk 36）、Git。

```powershell
# 契約テスト
python -m pytest contracts -q

# サーバー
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
