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

**Pre-alpha** — 基盤、Android センサーの音量計測、PC サーバーの登録・保存・API と Web ダッシュボードまで実装済みです。Android エミュレータでの統合検証（登録・計測・送信・オフライン再送・失効・ダッシュボード表示）に加え、実機（OPPO Reno7 A / Android 12）で登録・計測・送信・10 分ネット断・権限拒否・失効・2 台識別・画面消灯継続を確認済みです。24 時間 soak test は 2026-12-28 00:04 JST に開始し、結果は未確定です。

- [要件定義・基本設計](docs/SPEC.md)
- [セットアップ・統合検証手順](docs/SETUP.md)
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

### サーバー（実装済み） / Web（実装済み）

- FastAPI + SQLite (WAL) で、登録コードの発行・失効、センサー専用トークンの発行（サーバーには SHA-256 ハッシュのみ保存）と失効、センサー認証による `POST /api/v1/ingest` を実装しています。
- `POST /api/v1/ingest` は JSON Schema 検証、最大 300 件・1 MiB 上限、sensor ごとの rate limit（120 回/分）、`sensor_id` の権限照合、`sensor_id + session_id + seq` による冪等保存、UTC 時刻と受信時刻の記録、時刻異常の `time_uncertain` 付与を行います。
- 管理者認証（`Authorization: Bearer <admin token>`）で `GET /api/v1/sensors`、`GET /api/v1/measurements`、`GET /api/v1/events`、`GET /api/v1/summary`、`GET /api/v1/tags`、`GET /api/v1/export.csv`（`sensor_id` / `from` / `to` / `cursor` / `limit`、UTC 半開区間、CSV 式インジェクション対策、単位は未校正 dBFS）を提供します。
- 手動タグ API（`POST /api/v1/admin/tags`、`PATCH /api/v1/admin/tags/{tag_id}`、`DELETE /api/v1/admin/tags/{tag_id}`）で、騒音を感じた時間をラベル・メモ・任意の対象端末付きで記録できます。タグは主観的な記録であり、dB SPL / dBA の測定値や発生源・人物の特定ではありません。CSV には `record_type=tag` 行として出力されます。
- `GET/PATCH /api/v1/admin/settings` で表示タイムゾーン（IANA）と計測値・イベントの保持日数（1〜3650日、初期値 30日 / 90日）を取得・変更できます。変更は SQLite に保存され、`POST /api/v1/admin/cleanup` の保持期限適用に反映されます。
- `PATCH /api/v1/admin/sensors/{sensor_id}/thresholds` で端末ごとの閾値（開始/終了 dBFS、開始/終了の継続時間、結合間隔、クールダウン）を更新できます。
- 管理者 token は `NOISE_MESH_ADMIN_TOKEN` か、データディレクトリの `admin-token.txt`（初回起動時に自動生成）から読み込みます。
- HTTP はループバックのみ許可し、LAN へ公開する場合は `--ssl-certfile` / `--ssl-keyfile` による TLS が必須です（HTTP のまま LAN バインドしようとすると起動を拒否します）。
- Web（`web/dist` をビルド済みなら同一オリジンで配信）は Overview / Timeline / Events / タグ / 設定 / Export を提供します。管理者トークンを入力すると sessionStorage にのみ保持し、API 呼び出しは `Authorization` ヘッダで送ります。
  - Overview: 端末一覧・最新 RMS/ピーク（未校正 dBFS）・接続状態（3 分無受信で offline）・最終更新・品質フラグ・計測/イベント件数。
  - Timeline: 期間・端末フィルターで計測値とイベントを取得し、端末ごとに別レーンでグラフ表示（系列を混在させない）、欠測・`gap` フラグ区間をハッチ表示。手動タグは該当レーンに帯で表示します。
  - Events: 同じフィルターのイベント一覧（ピーク、閾値、継続時間、品質、候補分類）と端末ごとのページング。
  - タグ: 騒音を感じた時間を開始/終了時刻（表示タイムゾーンで入力し UTC 保存）・ラベル・メモ・対象端末付きで作成・編集・削除。期間・端末フィルターに連動し、主観的な記録であることを明示します。
  - 設定: 表示タイムゾーン・保持日数、ペアリングコードの発行/失効、端末の失効、端末別閾値、保持期限の即時適用。
  - Export: タイムライン・イベント・タグと同じ期間・端末条件で CSV を生成し、ブラウザで保存（選択端末ごとに 1 ファイル）。内容は計測値・イベント・タグ、日時は UTC、単位は未校正 dBFS（タグ行は主観的な記録である旨を単位列に明記）。
  - 各画面は読み込み中・空データ・通信エラー・欠測・認証エラー（401/403）の状態表示を持ちます。

```powershell
# サーバー起動（既定は 127.0.0.1:8080）。web/dist があれば同一オリジンで配信されます
python -m pip install -e "server[dev]"
python -m noise_mesh

# 別のディレクトリの Web ビルドを配信する場合
python -m noise_mesh --web-dir path\to\web\dist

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

# Web（ダッシュボード）
npm --prefix web install
npm --prefix web run lint
npm --prefix web run typecheck
npm --prefix web test
npm --prefix web run build

# Android
.\android\gradlew.bat -p android testDebugUnitTest
```

## Privacy and accuracy

録音音声は保存・送信しません。未校正のマイクの値は dBFS として扱い、法的証明や音源の特定は行いません。

## ライセンス

MIT — [LICENSE](LICENSE) を参照してください。
