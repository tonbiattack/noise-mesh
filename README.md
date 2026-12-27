# Noise Mesh

Turn spare Android phones into a distributed, privacy-first noise monitoring network.

余った Android スマホを騒音センサーに変え、PC に複数地点の音量・騒音イベントを集約する OSS プロジェクトです。

## Planned features
- Android 端末で画面消灯中もユーザーが開始した計測を実施
- 端末別の相対音量、突発音、オンライン状態、欠測を可視化
- オフライン時の再送、CSV エクスポート
- 将来的に音響分類、複数地点の同時イベント照合、AI 連携

## Architecture
Android (Kotlin) → LAN / HTTPS → FastAPI + SQLite → Vue Dashboard

## Status
**Planning / pre-alpha** — 実装前です。現時点で利用できる APK やサーバーはありません。

- [要件定義・基本設計](docs/SPEC.md)
- [実装タスク](https://github.com/tonbiattack/noise-mesh/issues)

## Privacy and accuracy
録音音声は保存・送信しません。未校正のマイクの値は dBFS として扱い、法的証明や音源の特定は行いません。
