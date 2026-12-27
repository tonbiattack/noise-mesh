# Noise Mesh 使い方ガイド

このガイドでは、Noise Mesh を初めて使う人向けに「サーバー起動 → ダッシュボード → 端末登録 → 計測 → 確認 → タグ → CSV 出力」の流れを説明します。仕様の詳細は [SPEC.md](SPEC.md)、開発環境のセットアップは [SETUP.md](SETUP.md) を参照してください。

## 全体の流れ

1. PC でサーバーを起動する
2. Web ダッシュボードを開き、管理者トークンを入力する
3. ダッシュボードでペアリングコードを発行する
4. Android アプリをインストールし、ペアリングコードで端末を登録する
5. Android アプリで「計測開始」を押す
6. ダッシュボードで計測値・イベントを確認する
7. 必要に応じて手動タグを付け、CSV を出力する
8. 計測を停止し、必要なら端末を失効させる

## 用語

| 用語 | 意味 |
|---|---|
| センサー | 登録された Android 端末。`sensor_id` で識別されます |
| 計測値 | 1 秒ごとの RMS とピーク。単位は未校正の dBFS |
| イベント | 100 ms 短窓から検出した突発音。開始/終了時刻、ピーク、閾値、品質フラグを持ちます |
| セッション | 「計測開始」から「計測停止」までの 1 回の計測。`session_id` で識別されます |
| 品質フラグ | `silent` / `clipped` / `mic_error` / `read_error` / `gap` / `incomplete` / `time_uncertain` など |
| 手動タグ | ユーザーが「騒音を感じた時間」に付ける主観的な記録。測定値ではありません |
| ペアリングコード | 端末登録用の一時コード（`XXXX-XXXX`、既定 10 分有効） |
| 管理者トークン | ダッシュボードと管理 API の認証用トークン |

## 1. サーバーを起動する

### インストール

```powershell
python -m pip install -e "server[dev]"
```

### 起動

```powershell
python -m noise_mesh
```

既定では `http://127.0.0.1:8080` で起動します。主なオプション:

```powershell
# ポートを変える
python -m noise_mesh --port 8081

# データディレクトリを変える（環境変数）
$env:NOISE_MESH_DATA_DIR = "$env:TEMP\nm-data"
python -m noise_mesh

# 管理者トークンを明示する（16 文字以上）
$env:NOISE_MESH_ADMIN_TOKEN = "your-admin-token-0123456789"
python -m noise_mesh
```

### 管理者トークンを確認する

初回起動時に、データディレクトリの `admin-token.txt` に管理者トークンが自動生成されます。

- Windows: `%LOCALAPPDATA%\NoiseMesh\admin-token.txt`
- Linux: `$XDG_DATA_HOME/noise-mesh/admin-token.txt`（未設定なら `~/.local/share/noise-mesh/admin-token.txt`）

```powershell
Get-Content "$env:LOCALAPPDATA\NoiseMesh\admin-token.txt"
```

`NOISE_MESH_ADMIN_TOKEN` を設定した場合は、そちらが優先されます。

### 動作確認

```powershell
Invoke-RestMethod http://127.0.0.1:8080/health
```

## 2. ダッシュボードを開く

### ビルド

```powershell
npm --prefix web install
npm --prefix web run build
```

`web/dist` が生成されます。サーバーは起動時に `web/dist` を同一オリジンで配信します。別のディレクトリを配信する場合は `--web-dir` を指定してください。

```powershell
python -m noise_mesh --web-dir path\to\web\dist
```

### ログイン

1. ブラウザで `http://127.0.0.1:8080/` を開く
2. 管理者トークンを入力して「開く」
3. トークンはタブの `sessionStorage` にのみ保存されます（ブラウザを閉じると消えます）

### タブ

| タブ | 内容 |
|---|---|
| Overview | 端末一覧、最新 RMS/ピーク（未校正 dBFS）、接続状態、最終更新、品質フラグ、計測/イベント件数 |
| Timeline | 期間・端末フィルターで計測値とイベントを端末ごとの別レーンで表示。欠測・`gap` 区間をハッチ、手動タグを帯で表示 |
| Events | 同じフィルターのイベント一覧（ピーク、閾値、継続時間、品質、候補分類） |
| タグ | 騒音を感じた時間の手動タグの作成・編集・削除 |
| 設定 | 表示タイムゾーン、保持日数、ペアリングコード、端末の失効、端末別閾値、保持期限の即時適用 |
| Export | 期間・端末条件で CSV を生成し、選択端末ごとに 1 ファイルで保存 |

## 3. センサーを登録する

### ペアリングコードを発行する

ダッシュボードの「設定」→「ペアリングコード」→「発行」を押します。`XXXX-XXXX` 形式のコードが表示されます（既定 10 分有効）。

API で発行する場合:

```powershell
$h = @{ Authorization = "Bearer <admin-token>" }
(Invoke-RestMethod -Uri http://127.0.0.1:8080/api/v1/admin/pairing-codes -Method Post -Headers $h -ContentType 'application/json' -Body '{}').code
```

### Android アプリをビルド・インストールする

```powershell
.\android\gradlew.bat -p android assembleDebug
adb install -r android\app\build\outputs\apk\debug\app-debug.apk
```

エミュレータ / 実機から PC のローカルサーバーへ接続する場合:

```powershell
adb reverse tcp:8080 tcp:8080
```

> `http://` は `localhost` / `127.0.0.1` のみ許可されます。LAN のサーバーへ接続する場合は HTTPS と、端末が信頼する証明書が必要です（[LAN / TLS で使う](#10-lan--tls-で使う)）。

### アプリで登録する

1. アプリを開く
2. サーバー URL を入力（例: `http://127.0.0.1:8080`）
3. 部屋（例: `Bedroom`）と表示名（例: `Reno7A`）を入力
4. ペアリングコードを入力
5. 「登録」を押す

登録に成功すると、センサー ID とサーバー配信の閾値が表示されます。トークンは端末の Keystore に保存されます。

### 権限

- マイク権限（`RECORD_AUDIO`）: 計測に必要です。拒否した場合はサービスを開始せず、画面に「マイク権限が必要です」と表示されます。
- 通知権限（Android 13+）: foreground service の常駐通知に必要です。

## 4. 計測を開始する

1. アプリの「計測開始」を押す
2. foreground service（microphone タイプ）が起動し、常駐通知に停止ボタンが表示される
3. 1 秒ごとの RMS・ピークが未校正 dBFS で表示される
4. 画面を消灯しても計測は継続する

### 停止

- 常駐通知の停止ボタン、またはアプリの「計測停止」を押します。
- 停止後は 3 分以上受信がないとダッシュボードで `offline` 表示になります。
- 再度「計測開始」を押すと新しいセッションとして計測を再開します。

### 注意

- 計測値は未校正の dBFS です。dB SPL / dBA ではありません。
- 端末の省電力設定（バッテリー最適化）によっては、長時間の計測が中断されることがあります。24 時間計測を行う場合は、充電しながら画面消灯で運用し、端末の省電力設定を確認してください。
- 他のアプリがマイクを使用している場合、端末によってはマイク競合エラーが表示されます。

## 5. ダッシュボードで確認する

### Overview

- 端末ごとに、部屋・表示名・センサー ID、接続状態（`オンライン` / `オフライン` / `失効`）、最終受信、最新 RMS/ピーク（未校正 dBFS）、品質フラグ、計測/イベント件数を表示します。
- 3 分以上受信がない端末は `オフライン` になります。
- 失効した端末は `失効` と表示されます。

### Timeline

- 期間（開始・終了、表示タイムゾーンで入力）と端末を選んで「絞り込む」を押します。
- 端末ごとに別レーンでグラフ表示され、系列は混在しません。
- 欠測や `gap` フラグ区間はハッチで表示されます。
- 手動タグは該当レーンに帯で表示されます。
- 期間・端末の条件は Events / Export と共通です。

### Events

- 同じ期間・端末条件のイベント一覧を表示します。
- ピーク、閾値、継続時間、品質フラグ、候補分類（実装済みの場合）を確認できます。
- 端末ごとにページングされます。

### タグ

- 騒音を感じた時間の開始/終了時刻（表示タイムゾーンで入力）、ラベル、メモ、対象端末（任意）を入力して作成します。
- 一覧から編集・削除（2 回押しで確定）できます。
- タグは主観的な記録であり、dB SPL / dBA の測定値ではなく、発生源や人物の特定には使用できません。

### 設定

- 表示タイムゾーン（IANA、既定 `Asia/Tokyo`）
- 計測値の保持日数（1〜3650、既定 30 日）
- イベントの保持日数（1〜3650、既定 90 日）
- ペアリングコードの発行 / 失効
- 端末の失効
- 端末別の突発音閾値（開始/終了 dBFS、開始/終了保持 ms、結合間隔 ms、クールダウン ms）
- 保持期限の即時適用（`POST /api/v1/admin/cleanup`）

### Export

- 期間・端末を選び、選択端末ごとに 1 ファイルをダウンロードします。
- 内容は計測値・イベント・タグ、日時は UTC、単位は未校正 dBFS（タグ行は主観的な記録である旨を単位列に明記）です。
- CSV 式インジェクション対策済みです。

## 6. 手動タグを付ける

1. 「タグ」タブを開く
2. 開始時刻・終了時刻（表示タイムゾーンで入力）を設定する
3. ラベル（1〜100 文字）とメモ（1000 文字以内）を入力する
4. 対象端末を選ぶ（未選択なら全端末向けのタグ）
5. 「作成」を押す

作成したタグは Timeline の該当レーンに帯で表示され、CSV には `record_type=tag` 行として出力されます。タグは主観的な記録であり、測定値ではありません。

## 7. CSV をエクスポートする

1. 「Export」タブを開く
2. 期間と端末を選ぶ（Timeline / Events と同じ条件）
3. 「CSV をダウンロード」を押す

選択端末ごとに 1 ファイルがダウンロードされます。ファイル名は `noise-mesh-export-<sensor_id>-<timestamp>.csv` です。内容は計測値・イベント・タグで、日時は UTC、単位は未校正 dBFS です。

## 8. センサーを失効・再登録する

### 失効

ダッシュボードの「設定」→ 端末一覧 →「失効」を押します。失効した端末からの `POST /api/v1/ingest` は `403 sensor token revoked` で拒否されます。

### 再登録

失効した端末を再び使う場合は、新しいペアリングコードを発行し、アプリで再度登録します。アプリはトークン失効を検知すると再登録を促します。

### ペアリングコードの失効

「設定」→ ペアリングコード一覧 →「失効」で、未使用のコードを無効にできます。

## 9. 設定を変更する

### 表示タイムゾーンと保持日数

ダッシュボードの「設定」で変更するか、API を使います:

```powershell
$h = @{ Authorization = "Bearer <admin-token>" }
Invoke-RestMethod -Uri http://127.0.0.1:8080/api/v1/admin/settings -Headers $h
Invoke-RestMethod -Uri http://127.0.0.1:8080/api/v1/admin/settings -Method Patch -Headers $h -ContentType 'application/json' -Body '{"timezone":"Asia/Tokyo","retention_measurements_days":30,"retention_events_days":90}'
```

### 端末別の閾値

```powershell
$body = '{"start_dbfs":-30.0,"end_dbfs":-36.0,"start_hold_ms":200,"end_hold_ms":1000,"merge_gap_ms":500,"cooldown_ms":2000}'
Invoke-RestMethod -Uri http://127.0.0.1:8080/api/v1/admin/sensors/<sensor_id>/thresholds -Method Patch -Headers $h -ContentType 'application/json' -Body $body
```

変更は端末の次回の送信応答で反映されます。

### 保持期限の即時適用

```powershell
Invoke-RestMethod -Uri http://127.0.0.1:8080/api/v1/admin/cleanup -Method Post -Headers $h -ContentType 'application/json' -Body '{}'
```

## 10. LAN / TLS で使う

HTTP はループバック（`127.0.0.1` / `localhost`）のみ許可されます。LAN に公開する場合は TLS が必須です。

```powershell
python -m noise_mesh --host 0.0.0.0 --port 8080 --ssl-certfile cert.pem --ssl-keyfile key.pem
```

- 証明書はローカル CA や `openssl` などで生成します。
- Android 端末に CA 証明書をインストールし、アプリのサーバー URL を `https://<PCのIP>:8080` にしてください。
- 証明書検証を無効にしないでください。

## 11. オフライン・再送の挙動

- サーバー停止中やネットワーク断の間、未送信データは端末内キュー（JSONL、24 時間保持、最大 50,000 件）に保存されます。
- 30 秒ごと・最大 300 件 / 1 MiB のバッチで送信し、失敗時は指数バックオフ＋ジッタで再試行します。
- 60 秒ごとにハートビート（バッテリー、充電、計測状態、キュー件数）を送信します。
- 復旧後は `sensor_id + session_id + seq` により重複保存されずに再送されます。
- アプリ画面に未送信キュー件数、接続状態、連続失敗回数が表示されます。
- トークンが失効した場合は再登録が必要です。

## 12. データの保存場所とバックアップ

- SQLite DB: データディレクトリの `noise_mesh.db`（WAL モード）
- 管理者トークン: データディレクトリの `admin-token.txt`
- データディレクトリ: `NOISE_MESH_DATA_DIR`、または Windows は `%LOCALAPPDATA%\NoiseMesh`、Linux は `$XDG_DATA_HOME/noise-mesh`

バックアップする場合はサーバーを停止してから、`noise_mesh.db`（必要なら `-wal` / `-shm` も）をコピーしてください。管理者トークンや DB を Git にコミットしないでください。

## 13. よくある質問 / トラブルシューティング

| 症状 | 確認すること |
|---|---|
| ダッシュボードで 401 / 403 | 管理者トークンを確認。`%LOCALAPPDATA%\NoiseMesh\admin-token.txt` または `NOISE_MESH_ADMIN_TOKEN` |
| Web が表示されない | `npm --prefix web run build` を実行し、`web/dist` があることを確認。`--web-dir` で指定も可 |
| Android から接続できない | エミュレータ / 実機で `adb reverse tcp:8080 tcp:8080`。HTTP は localhost / 127.0.0.1 のみ。LAN は HTTPS と端末が信頼する証明書が必要 |
| マイク権限エラー | 端末設定で `RECORD_AUDIO` を許可。拒否時はサービスを開始しない |
| 端末が offline 表示 | 3 分以上受信がないと offline。計測中か、サーバーに届いているか確認 |
| 送信エラー / 未送信キュー | サーバー停止中はキューに保存され、復旧後に再送。トークン失効時は再登録が必要 |
| ポートが使用中 | `--port` で変更 |
| ペアリングコードが期限切れ | 既定 10 分有効。新しく発行する |
| 端末が失効した | 新しいペアリングコードで再登録する |

## 14. アンインストール / クリーンアップ

- サーバーを停止し、データディレクトリ（`noise_mesh.db`、`admin-token.txt`）を削除します。
- Android アプリをアンインストールします（`adb uninstall com.tonbiattack.noisemesh`）。
- `adb reverse` の設定は端末を再接続すると解除されます。
