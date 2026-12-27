# Noise Mesh

Turn spare Android phones into a distributed, privacy-first noise monitoring network.

余った Android スマホを騒音センサーに変え、PC に複数地点の音量・騒音イベントを集約する OSS プロジェクトです。

[![CI](https://github.com/tonbiattack/noise-mesh/actions/workflows/ci.yml/badge.svg)](https://github.com/tonbiattack/noise-mesh/actions/workflows/ci.yml)
[![License: MIT](https://img.shields.io/badge/License-MIT-yellow.svg)](LICENSE)
![Python 3.11+](https://img.shields.io/badge/Python-3.11%2B-3776AB?logo=python&logoColor=white)
![Node.js 22+](https://img.shields.io/badge/Node.js-22%2B-339933?logo=node.js&logoColor=white)
![Android 10+](https://img.shields.io/badge/Android-10%2B%20(API%2029%2B)-3DDC84?logo=android&logoColor=white)

![Noise Mesh dashboard overview](docs/images/dashboard-overview.png)

## 目次

- [概要](#概要)
- [主な機能](#主な機能)
- [アーキテクチャ](#アーキテクチャ)
- [Quick Start](#quick-start)
- [使い方](#使い方)
- [設定](#設定)
- [API 概要](#api-概要)
- [開発](#開発)
- [プロジェクト構成](#プロジェクト構成)
- [プライバシーと精度](#プライバシーと精度)
- [トラブルシューティング](#トラブルシューティング)
- [ドキュメント](#ドキュメント)
- [コントリビュート](#コントリビュート)
- [ライセンス](#ライセンス)

## 概要

Noise Mesh は、Android 端末のマイクで 1 秒ごとの音量（**未校正の dBFS**）と突発音イベントを計測し、PC 上のサーバーに集約して Web ダッシュボードで確認するためのシステムです。録音音声そのものは保存・送信しません。

- 計測値は未校正の dBFS であり、**dB SPL / dBA ではありません**。
- 発生源や人物の特定は行いません。
- 手動タグは「騒音を感じた時間」の主観的な記録であり、測定値ではありません。

現在は **Pre-alpha** です。Android エミュレータでの統合検証に加え、実機（OPPO Reno7 A / Android 12）で登録・計測・送信・10 分ネット断・権限拒否・失効・2 台識別・画面消灯継続を確認済みです。24 時間 soak test は 2026-12-28 00:04 JST に開始し、結果は未確定です。

## 主な機能

### Android センサー

- 16 kHz / mono / 16-bit PCM をメモリ内で処理し、1 秒ごとの RMS・ピークを未校正 dBFS として表示
- 100 ms 短窓のピークと品質フラグ（`silent` / `clipped` / `read_error` など）を計算
- 100 ms 短窓から突発音イベントを検出（開始/終了閾値、保持時間、結合間隔、クールダウンを設定可能）
- ユーザーが「計測開始」を押したときだけ foreground service（microphone タイプ）を開始し、常駐通知に停止ボタンを表示
- マイク権限の拒否、マイク競合、読み取りエラー、停止状態を画面に表示
- 管理画面で発行した登録コード（`XXXX-XXXX`）とサーバー URL から端末を登録し、トークンを Keystore に保存
- 30 秒ごと・1 リクエスト最大 300 件 / 1 MiB のバッチで送信し、60 秒ごとにハートビートを送信
- 失敗時は指数バックオフ＋ジッタで再試行。未送信データは端末内キュー（JSONL、24 時間保持、最大 50,000 件）に保存し、アプリ再起動後も再送
- トークン失効時は再登録を促し、古いデータの破棄件数とオフライン状態を画面に表示

### サーバー

- FastAPI + SQLite (WAL)
- 登録コードの発行・失効、センサー専用トークンの発行（サーバーには SHA-256 ハッシュのみ保存）と失効
- `POST /api/v1/ingest` の JSON Schema 検証、最大 300 件 / 1 MiB 上限、sensor ごとの rate limit（120 回/分）、`sensor_id` の権限照合、`sensor_id + session_id + seq` による冪等保存
- UTC 時刻と受信時刻の記録、時刻異常の `time_uncertain` 付与
- 管理者認証（`Authorization: Bearer <admin token>`）で端末一覧・計測値・イベント・タグ・概要・CSV を提供
- 手動タグ API（作成・更新・削除・一覧）と CSV への `record_type=tag` 行出力
- 表示タイムゾーン（IANA）と保持日数（計測値・イベント）の取得・変更、保持期限の即時適用
- 端末ごとの突発音閾値の更新
- HTTP はループバックのみ許可し、LAN へ公開する場合は TLS が必須

### Web ダッシュボード

- Overview / Timeline / Events / タグ / 設定 / Export の 6 タブ
- 管理者トークンを入力すると `sessionStorage` にのみ保持し、API 呼び出しは `Authorization` ヘッダで送信
- Overview: 端末一覧・最新 RMS/ピーク（未校正 dBFS）・接続状態（3 分無受信で offline）・最終更新・品質フラグ・計測/イベント件数
- Timeline: 期間・端末フィルターで計測値とイベントを取得し、端末ごとに別レーンでグラフ表示（系列を混在させない）。欠測・`gap` フラグ区間をハッチ表示し、手動タグを帯で表示
- Events: 同じフィルターのイベント一覧（ピーク、閾値、継続時間、品質、候補分類）と端末ごとのページング
- タグ: 騒音を感じた時間を開始/終了時刻（表示タイムゾーンで入力し UTC 保存）・ラベル・メモ・対象端末付きで作成・編集・削除
- 設定: 表示タイムゾーン・保持日数、ペアリングコードの発行/失効、端末の失効、端末別閾値、保持期限の即時適用
- Export: タイムライン・イベント・タグと同じ期間・端末条件で CSV を生成し、選択端末ごとに 1 ファイルで保存
- 各画面は読み込み中・空データ・通信エラー・欠測・認証エラー（401/403）の状態表示を持つ

## アーキテクチャ

```mermaid
flowchart LR
    subgraph Device["Android 端末"]
        A["Noise Mesh アプリ<br/>Kotlin / Jetpack Compose"]
        Q[("未送信キュー<br/>JSONL")]
        A -.->|保存| Q
        Q -.->|再送| A
    end

    subgraph PC["PC"]
        S["FastAPI サーバー<br/>SQLite (WAL)"]
        W["Web ダッシュボード<br/>Vue 3 / TypeScript"]
        S -->|同一オリジンで配信| W
    end

    A -->|POST /api/v1/pair| S
    A -->|POST /api/v1/ingest<br/>計測値・イベント・ハートビート| S
    W -->|GET /api/v1/*<br/>Bearer admin token| S
    S -->|GET /api/v1/export.csv| C[("CSV")]
```

- 端末は音声 PCM を保存・送信せず、1 秒ごとの RMS/ピークとイベントだけを送ります。
- サーバーは `web/dist` があれば同一オリジンでダッシュボードを配信します。
- 通信は TLS を前提とし、`http://` は localhost デバッグ時のみ許可します。

## Quick Start

### 必要なもの

- Python 3.11+（3.13 で検証）
- Node.js 22+（26 で検証）と npm
- JDK 21、Android SDK platform 36（compileSdk 36）、Android Studio（任意）
- Git / GitHub CLI（コントリビュート時）

### 1. サーバーを起動する

```powershell
python -m pip install -e "server[dev]"
python -m noise_mesh
```

- 既定では `http://127.0.0.1:8080` で起動します。
- 初回起動時に管理者トークンがデータディレクトリの `admin-token.txt` に生成されます（Windows は `%LOCALAPPDATA%\NoiseMesh\admin-token.txt`）。
- 管理者トークンは `NOISE_MESH_ADMIN_TOKEN` でも指定できます（16 文字以上）。
- データディレクトリは `NOISE_MESH_DATA_DIR` で変更できます。

動作確認:

```powershell
Invoke-RestMethod http://127.0.0.1:8080/health
```

### 2. Web ダッシュボードをビルドして開く

```powershell
npm --prefix web install
npm --prefix web run build
```

サーバーを起動（または再起動）して `http://127.0.0.1:8080/` を開き、管理者トークンを入力します。`web/dist` があればサーバーが同一オリジンで配信します。別のビルドを配信する場合は `--web-dir` を指定してください。

### 3. ペアリングコードを発行する

ダッシュボードの「設定」→「ペアリングコード」→「発行」、または API:

```powershell
$h = @{ Authorization = "Bearer <admin-token>" }
(Invoke-RestMethod -Uri http://127.0.0.1:8080/api/v1/admin/pairing-codes -Method Post -Headers $h -ContentType 'application/json' -Body '{}').code
```

`XXXX-XXXX` 形式のコードが表示されます（既定 10 分有効）。

### 4. Android アプリをビルド・インストールする

```powershell
.\android\gradlew.bat -p android assembleDebug
adb install -r android\app\build\outputs\apk\debug\app-debug.apk
```

エミュレータ / 実機からローカルサーバーへ接続する場合:

```powershell
adb reverse tcp:8080 tcp:8080
```

> `http://` は `localhost` / `127.0.0.1` のみ許可されます。LAN のサーバーへ接続する場合は HTTPS と、端末が信頼する証明書が必要です。

### 5. 端末を登録して計測を開始する

1. アプリを開く
2. サーバー URL（例: `http://127.0.0.1:8080`）、部屋、表示名、ペアリングコードを入力して「登録」
3. マイク権限と通知権限を許可する
4. 「計測開始」を押す

登録後はセンサー ID とサーバー配信の閾値が表示されます。計測中は foreground service が起動し、常駐通知に停止ボタンが表示されます。画面を消灯しても計測は継続します。

### 6. ダッシュボードで確認する

Overview に端末が表示され、約 30 秒後に計測値が届きます。Timeline / Events / タグ / Export で確認できます。

## 使い方

詳細な手順は [docs/USAGE.md](docs/USAGE.md) を参照してください。概要:

| やりたいこと | 場所 |
|---|---|
| 計測の開始・停止 | Android アプリの「計測開始」/ 常駐通知の停止ボタン |
| 端末の登録 | ダッシュボード「設定」でペアリングコード発行 → アプリで登録 |
| 現在の状態を見る | ダッシュボード「Overview」 |
| 時系列グラフを見る | ダッシュボード「Timeline」 |
| イベント一覧を見る | ダッシュボード「Events」 |
| 騒音を感じた時間を記録する | ダッシュボード「タグ」 |
| CSV を出力する | ダッシュボード「Export」 |
| タイムゾーン・保持日数・閾値を変える | ダッシュボード「設定」 |
| 端末を失効させる | ダッシュボード「設定」→ 端末の失効 |
| LAN / TLS で使う | [docs/USAGE.md の LAN / TLS](docs/USAGE.md#10-lan--tls-で使う) |

### 計測の停止と再開

- 常駐通知の停止ボタン、またはアプリの「計測停止」で停止します。
- 停止後は 3 分以上受信がないとダッシュボードで `offline` 表示になります。
- 再度「計測開始」を押すと新しいセッションとして計測を再開します。

### オフライン・再送

- サーバー停止中やネットワーク断の間、未送信データは端末内キューに保存されます。
- 復旧後は指数バックオフ＋ジッタで再送され、`sensor_id + session_id + seq` により重複保存されません。
- アプリ画面に未送信キュー件数、接続状態、連続失敗回数が表示されます。
- トークンが失効した場合は再登録が必要です。

### 手動タグ

- 「タグ」タブで、騒音を感じた時間の開始/終了時刻（表示タイムゾーンで入力）、ラベル、メモ、対象端末（任意）を入力して作成します。
- タグは Timeline の該当レーンに帯で表示され、CSV には `record_type=tag` 行として出力されます。
- タグは主観的な記録であり、dB SPL / dBA の測定値ではなく、発生源や人物の特定には使用できません。

### CSV エクスポート

- 「Export」タブで期間・端末を選び、選択端末ごとに 1 ファイルをダウンロードします。
- 内容は計測値・イベント・タグ、日時は UTC、単位は未校正 dBFS（タグ行は主観的な記録である旨を単位列に明記）です。
- CSV 式インジェクション対策済みです。

## 設定

### 環境変数

| 変数 | 既定 | 説明 |
|---|---|---|
| `NOISE_MESH_DATA_DIR` | Windows: `%LOCALAPPDATA%\NoiseMesh` / Linux: `$XDG_DATA_HOME/noise-mesh` | SQLite DB と `admin-token.txt` の保存先 |
| `NOISE_MESH_ADMIN_TOKEN` | 自動生成 | 管理者トークン（16 文字以上） |

### サーバー CLI

| オプション | 既定 | 説明 |
|---|---|---|
| `--host` | `127.0.0.1` | バインド先。非ループバックは TLS 必須 |
| `--port` | `8080` | ポート |
| `--db` | `<data-dir>/noise_mesh.db` | SQLite ファイル |
| `--web-dir` | `web/dist` | 配信する Web ビルド |
| `--ssl-certfile` / `--ssl-keyfile` | なし | TLS 証明書 / 秘密鍵（両方必要） |
| `--admin-token` | なし | 管理者トークン（環境変数より優先） |

### ダッシュボード設定（設定タブ / API）

- 表示タイムゾーン（IANA、既定 `Asia/Tokyo`）
- 計測値の保持日数（1〜3650、既定 30 日）
- イベントの保持日数（1〜3650、既定 90 日）
- 端末別の突発音閾値（開始/終了 dBFS、開始/終了保持 ms、結合間隔 ms、クールダウン ms）
- ペアリングコードの発行/失効、端末の失効、保持期限の即時適用

### 突発音イベントの既定値

| 設定 | サーバー配信の既定値（登録後に端末へ反映） | 端末ローカルの初期値（未登録時） |
|---|---|---|
| 開始閾値 | -30 dBFS | -35 dBFS |
| 終了閾値 | -36 dBFS | -45 dBFS |
| 開始保持 | 200 ms | 200 ms |
| 終了保持 | 1000 ms | 500 ms |
| 結合間隔 | 500 ms | 1000 ms |
| クールダウン | 2000 ms | 0 ms |

これらは暫定値です。実測で調整してください。

### オフラインキュー

- 未送信データは JSONL で端末内に保存（24 時間保持、最大 50,000 件）
- 30 秒ごと・最大 300 件 / 1 MiB のバッチで送信
- 失敗時は指数バックオフ＋ジッタで再試行
- 60 秒ごとにハートビート（バッテリー、充電、計測状態、キュー件数）を送信

## API 概要

Base URL: `http://127.0.0.1:8080`（TLS 時は `https://`）。認証: 管理者は `Authorization: Bearer <admin token>`、センサーは `Authorization: Bearer <sensor token>`。

| Method | Path | 認証 | 説明 |
|---|---|---|---|
| GET | `/health` | なし | ヘルスチェック |
| POST | `/api/v1/pair` | ペアリングコード | 端末登録、センサートークン発行 |
| POST | `/api/v1/ingest` | センサー | 計測値・イベント・ハートビート送信（最大 300 件 / 1 MiB） |
| GET | `/api/v1/sensors` | 管理者 | 端末一覧 |
| GET | `/api/v1/measurements` | 管理者 | 計測値（`sensor_id` / `from` / `to` / `cursor` / `limit`） |
| GET | `/api/v1/events` | 管理者 | イベント |
| GET | `/api/v1/tags` | 管理者 | 手動タグ |
| GET | `/api/v1/summary` | 管理者 | 概要（オンライン状態・件数・最新値） |
| GET | `/api/v1/export.csv` | 管理者 | CSV エクスポート |
| POST / GET | `/api/v1/admin/pairing-codes` | 管理者 | ペアリングコード発行 / 一覧 |
| DELETE | `/api/v1/admin/pairing-codes/{code}` | 管理者 | ペアリングコード失効 |
| POST | `/api/v1/admin/sensors/{sensor_id}/revoke` | 管理者 | 端末失効 |
| PATCH | `/api/v1/admin/sensors/{sensor_id}/thresholds` | 管理者 | 端末別閾値更新 |
| GET / PATCH | `/api/v1/admin/settings` | 管理者 | タイムゾーン・保持日数 |
| POST | `/api/v1/admin/cleanup` | 管理者 | 保持期限の即時適用 |
| POST | `/api/v1/admin/tags` | 管理者 | 手動タグ作成 |
| PATCH / DELETE | `/api/v1/admin/tags/{tag_id}` | 管理者 | 手動タグ更新 / 削除 |

詳細なスキーマは [docs/SPEC.md](docs/SPEC.md) と [contracts/](contracts/) を参照してください。

## 開発

### テスト

```powershell
# 契約テスト
python -m pip install jsonschema pytest tzdata
python -m pytest contracts -q

# サーバー
python -m pip install -e "server[dev]"
python -m pytest server -q

# Web
npm --prefix web install
npm --prefix web run lint
npm --prefix web run typecheck
npm --prefix web test
npm --prefix web run build

# Android
.\android\gradlew.bat -p android testDebugUnitTest
.\android\gradlew.bat -p android assembleDebug
```

CI は [`.github/workflows/ci.yml`](.github/workflows/ci.yml) で contracts / server / web / android の 4 ジョブを実行します。

### 開発環境の詳細

Android SDK のパス設定（`android/local.properties`）、エミュレータでの統合検証手順、TLS の設定、実機検証の記録は [docs/SETUP.md](docs/SETUP.md) を参照してください。

## プロジェクト構成

```
android/    Kotlin / Jetpack Compose のセンサーアプリ
server/     Python / FastAPI / SQLite のサーバー
web/        Vue 3 / TypeScript / Vite のダッシュボード
contracts/  JSON Schema (2020-12) と正常/異常 fixture
docs/       SPEC.md / SETUP.md / USAGE.md / images
```

## プライバシーと精度

- 録音音声（PCM）は保存・送信しません。端末内で 1 秒ごとの RMS/ピークとイベントだけを計算します。
- 計測値は未校正の dBFS です。**dB SPL / dBA として扱わないでください。**
- 発生源や人物の特定、法的証明には使用できません。
- 手動タグは主観的な記録であり、測定値ではありません。
- センサートークンはサーバーに SHA-256 ハッシュのみ保存します。管理者トークン、秘密鍵、実測データをコミットしないでください。

## トラブルシューティング

| 症状 | 確認すること |
|---|---|
| ダッシュボードで 401 / 403 | 管理者トークンを確認。`%LOCALAPPDATA%\NoiseMesh\admin-token.txt` または `NOISE_MESH_ADMIN_TOKEN` |
| Web が表示されない | `npm --prefix web run build` を実行し、`web/dist` があることを確認。`--web-dir` で指定も可 |
| Android から接続できない | エミュレータ / 実機で `adb reverse tcp:8080 tcp:8080`。HTTP は localhost / 127.0.0.1 のみ。LAN は HTTPS と端末が信頼する証明書が必要 |
| マイク権限エラー | 端末設定で `RECORD_AUDIO` を許可。拒否時はサービスを開始しない |
| 端末が offline 表示 | 3 分以上受信がないと offline。計測中か、サーバーに届いているか確認 |
| 送信エラー / 未送信キュー | サーバー停止中はキューに保存され、復旧後に再送。トークン失効時は再登録が必要 |
| ポートが使用中 | `--port` で変更 |
| 24 時間試験の状態 | [docs/SETUP.md](docs/SETUP.md#24-hour-soak-test-in-progress) を参照 |

## ドキュメント

- [docs/SPEC.md](docs/SPEC.md) — 要件定義・基本設計・API 仕様
- [docs/USAGE.md](docs/USAGE.md) — 使い方ガイド
- [docs/SETUP.md](docs/SETUP.md) — セットアップ・検証手順
- [CONTRIBUTING.md](CONTRIBUTING.md) — コントリビュートガイド
- [SECURITY.md](SECURITY.md) — セキュリティポリシー

## コントリビュート

Issue を作成し、Issue ごとにブランチを切って PR を出してください。詳細は [CONTRIBUTING.md](CONTRIBUTING.md) を参照してください。main への直接 push と自動マージは行いません。

## ライセンス

MIT — [LICENSE](LICENSE) を参照してください。
