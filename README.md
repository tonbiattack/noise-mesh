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

**Planning / pre-alpha** — 実装前です。現時点で利用できる APK やサーバーはありません。

- [要件定義・基本設計](docs/SPEC.md)
- [実装タスク](https://github.com/tonbiattack/noise-mesh/issues)

## 開発環境（Windows）

必要なもの: Python 3.11+、Node.js 22+、Android Studio / Android SDK（compileSdk 36）、Git。

```powershell
# 契約テスト
python -m pytest contracts -q

# サーバー（実装後に追記）
# pip install -e server
# python -m pytest server -q

# Web（実装後に追記）
# npm --prefix web install
# npm --prefix web run lint
# npm --prefix web run typecheck
# npm --prefix web run build

# Android（実装後に追記）
# .\android\gradlew.bat -p android testDebugUnitTest
```

## Privacy and accuracy

録音音声は保存・送信しません。未校正のマイクの値は dBFS として扱い、法的証明や音源の特定は行いません。

## ライセンス

MIT — [LICENSE](LICENSE) を参照してください。
