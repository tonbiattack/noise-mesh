# Noise Mesh — 要件定義・基本設計 v0.1

## 目的
余った Android スマートフォンを自宅内の分散型騒音センサーとして再利用し、PC で一元的に騒音傾向・突発音・稼働状況を把握する。専用騒音計の購入、クラウド契約、録音データの蓄積を必須にしない。集合住宅の生活騒音を客観的に振り返るための補助ツールであり、法的な騒音証明や発生源の特定は目的外。

## 利用シナリオ
1. Windows PC 上でサーバーを起動し、管理画面からセンサー用の登録トークンを生成する。
2. Android に APK を導入し、サーバー URL、トークン、部屋名を設定する。
3. マイク利用許可を付与し、アプリ画面から計測開始。画面消灯後も通知で計測中と分かり、停止できる。
4. センサーを寝室・リビングなどに設置。PC で最新の音量・イベント・欠測・接続状況を確認する。
5. 日付・センサー・時間帯で絞り込み、CSV / 将来的な PDF で振り返る。
6. ネットワーク断から復帰した場合、保持期間内の未送信データを再送する。

## 要件と優先度
| ID | 優先度 | 要件 |
|---|---|---|
| F01 | P0 | Android でユーザーが明示的に開始/停止するマイク計測、持続通知、権限・エラー表示 |
| F02 | P0 | 1 秒単位の相対音量・ピーク・品質フラグ、端末ごとの閾値による突発音検出 |
| F03 | P0 | 端末 ID、部屋名、認証トークンによる登録と失効、PC へのバッチ送信 |
| F04 | P0 | SQLite に時系列・イベントを保存、重複排除、オフラインキューと再送、端末稼働監視 |
| F05 | P0 | ブラウザで端末一覧・最新値・時系列・イベント履歴・欠測・CSV 出力 |
| F06 | P0 | Windows / Android 実機でセットアップ手順、テスト、長時間計測検証 |
| F07 | P1 | 端末別ベースライン、ヒステリシス、適応閾値、周波数帯の分析と校正ワークフロー |
| F08 | P1 | 複数端末の時刻差を考慮したイベント照合（同時発生候補のみ、発生源・住人の断定禁止） |
| F09 | P1 | オンデバイス音響分類（衝撃音・足音候補・その他・不明）、信頼度と誤検出評価 |
| F10 | P1 | 日次/週次集計、夜間設定、PDF レポート、通知 |
| F11 | P2 | 外部エージェント向け読み取り専用 API / CLI、センサー自動発見、専用騒音計連携 |

## アーキテクチャ
```mermaid
flowchart LR
  A[Android sensor A] -->|metrics / events| S[FastAPI]
  B[Android sensor B] -->|metrics / events| S
  S --> D[(SQLite)]
  S --> W[Vue dashboard]
  S --> E[Read-only API / CLI]
```
- モノレポ: android/ (Kotlin, Jetpack Compose, Gradle), server/ (Python 3.11+, FastAPI, SQLite), web/ (Vue 3, TypeScript, Vite), contracts/ (JSON Schema / API fixtures), docs/。
- Windows ネイティブ PC を初期サポート。Docker / WSL2 / Raspberry Pi は追加対象。サーバーと UI を同一オリジンで提供する。
- 初期対象は Android 10 以上を目標とし、所有端末で動作確認後に確定する。compile/target SDK は実装時点の安定版を採用し、バージョン固定する。
- LAN 内で明示的に接続を設定。UI/API は既定でループバック接続、センサー接続用の LAN 公開は管理者の明示設定。インターネット公開・UPnP・ポート開放は禁止（初期仕様）。
- センサー同士は直接通信しない。mesh は複数地点の観測を意味し、P2P メッシュルーティングではない。

## Android 計測
- AudioRecord / PCM 16-bit mono、まず 16 kHz。対応端末では UNPROCESSED を試す。非対応時は代替音源を使用し、実際の音源設定、サンプリングレート、処理可否を記録する。AGC/ノイズ抑制等の影響を完全に除去できるとはみなさない。
- RMS の 20 log10(rms/full_scale) と最大絶対値の dBFS を計算。無音時は下限値と silent フラグ、クリップ・マイク障害・読み取り失敗は品質フラグ。1 秒窓、イベント検出用の短窓（100ms を初期値）を区別。
- 端末ごとの閾値を設定できる。初期は閾値超過が連続したら開始、低い終了閾値を一定時間下回ったら終了、短い間隔のイベントを結合する。閾値、継続時間、クールダウンを可変とし、デフォルトは実測で調整。
- 未校正表示は dBFS（デジタル信号の相対音量）であり dB SPL / dBA ではない。異機種の絶対値比較・規制値適合判定・音圧推定を行わない。
- Android の foreground service（microphone）を利用。RECORD_AUDIO、必要な foreground service 権限・通知、ユーザーの明示操作、停止ボタンを実装する。OS 仕様の開始制限に従い、再起動後は再開を案内するが無断で録音を開始しない。端末強制停止、通話/マイク競合、バッテリー最適化、画面消灯の影響を検証。
- PCM はメモリ内で短時間処理後破棄、録音・文字起こし・音声送信なし。P1 の分類も原則端末内推論で、ラベル/信頼度のみ送る。音源の種類は候補表示とし、人や住居を識別しない。

## API / データ契約
全日時は UTC ISO 8601、表示はユーザー設定タイムゾーン（初期は Asia/Tokyo）。JSON UTF-8 / version=1。
- POST /api/v1/pair: 一回限りの短時間有効な登録コードから sensor_id / センサー専用トークンを発行。トークンはサーバーでハッシュ保存、端末で Keystore 保護。管理者が失効可能。
- POST /api/v1/ingest: Bearer token、最大 300 件の batch。client-generated session UUID + seq + sensor_id で一意・冪等。受理済み ID を返す（再送でも成功）。スキーマ検証、最大サイズ、rate limit、時刻異常フラグ。権限で sensor_id を強制。
- GET /api/v1/sensors, /measurements, /events, /summary: 管理者認証、sensor_id / from / to / cursor / limit で照会、UTC 期間は半開区間。
- GET /api/v1/export.csv: 同じフィルターで CSV、単位と品質フラグを含む。CSV 式インジェクション対策。手動タグも `record_type=tag` 行として同じ期間・端末フィルターで出力する。
- GET /api/v1/tags: 管理者認証、sensor_id / from / to / cursor / limit で手動タグを照会。POST /api/v1/admin/tags、PATCH /api/v1/admin/tags/{tag_id}、DELETE /api/v1/admin/tags/{tag_id} で作成・更新・削除。タグは主観的な記録（開始/終了時刻、ラベル、メモ、任意の対象端末）であり、dB SPL / dBA の測定値や発生源・人物の特定ではない。
- GET /health: 個人情報なしで生存確認。
- TLS は LAN 通信でも必須（ローカル CA を端末に明示登録・証明書検証、または信頼済み証明書）。HTTP はデバッグ時にループバックのみ許可。センサーと管理 UI/API の認証を分離し、無効証明書の許容・シークレットのログ出力は禁止。

| Entity | 主な項目 |
|---|---|
| Sensor | id, display_name, room, app_version, audio_config, last_seen_at, token_hash, revoked_at |
| Measurement | sensor_id, session_id, seq, captured_at, received_at, duration_ms, rms_dbfs, peak_dbfs, quality_flags |
| Event | id, sensor_id, started_at, ended_at, peak_dbfs, threshold_dbfs, class_label?, confidence?, quality_flags |
| Heartbeat | sensor_id, captured_at, battery_pct, charging, sampling_state, queue_size, app_version |
| Tag | id, sensor_id?, label, note, started_at, ended_at?, created_at, updated_at (手動・主観的な記録) |
| Calibration | sensor_id, method, reference, measured_at, offset_db, uncertainty, notes (P1) |

## 保存・通信・障害
- 初期値は 1 秒集計を 30 秒ごとに送信、センサー死活は 60 秒間隔、3 分未受信で offline 表示。送信/再送キューは永続化、最大 24 時間を初期値、指数バックオフとジッター、上限超過・欠測を明示する。
- 生音声はディスク/DB/ネットワークに残さない。サーバーの計測値保持期間は初期 30 日、イベント 90 日。設定変更、削除・エクスポート、SQLite WAL・索引・定期クリーンアップ。ログに位置情報、音声、トークンを残さない。
- 複数端末の照合候補は時計ずれ・受信遅延を考慮し、UTC 誤差が大きい端末は照合対象から外す。未検出や通信断は静かだったことと区別する。
- CPU・温度・バッテリー・ネットワーク負荷を実測し、充電中や放熱可能な安全な設置位置で試験。膨張・異常発熱した端末は使用しない。

## UI
- センサー設定画面（URL、登録、部屋名、計測開始/停止、現在値、権限、接続・送信失敗、キュー）。
- PC の Overview（端末別最新値/単位、接続、更新時刻）、Timeline（時間範囲・端末、欠測、手動タグ）、Events（時間、ピーク、継続時間、品質、候補分類）、タグ（騒音を感じた時間の作成・編集・削除）、Settings（登録/失効、閾値、保持、タイムゾーン）、Export。
- dBFS と校正済み推定音圧を明確に区別。複数端末のグラフを並べる場合も相対値である注記。警告は騒音検出であって違反を意味しない。

## MVP 受入基準
- 少なくとも Android 実機 1 台から Windows PC へ接続し、画面消灯を含む 24 時間の計測を試験。2 台接続時に独立した系列が識別できる。対象 OS / 機種、消費電力、欠測率、例外を記録する（24 時間完走を目標、OS 制約による中断は可視化）。
- オフライン 10 分後のネット復帰でキュー再送、同一 batch を複数回送っても重複しない。停止/権限拒否/マイク競合/サーバー停止でダッシュボードから状態が分かり、再開手順を提示する。
- 合成 PCM で RMS/ピーク、閾値・無音・クリップ検証。合成イベントや家庭内の許可済みテスト音でイベント検出の性能を記録する。
- 不正トークン拒否、別端末 ID 偽装拒否、認証失効、証明書検証。実データを公開 GitHub に含めず、通信・ファイルを検査して生音声が残らないことを確認。
- README からセットアップ・計測・CSV 出力まで再現でき、Android の JVM テスト、server pytest、web lint/typecheck/build を CI で実行。

## 非目標
防音工事の診断、法定測定器の代替、隣室の会話録音/認識、人物識別、侵入監視、音源位置の断定、常時クラウド転送。

## 参考
- Android foreground service types: https://developer.android.com/develop/background-work/services/fgs/service-types
- Android AudioRecord: https://developer.android.com/reference/android/media/AudioRecord
- 仕様の数値は MVP の暫定設計値。実機の特性・通信負荷・誤検出に基づいて改訂する。
