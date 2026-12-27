# Contributing to Noise Mesh

Noise Mesh へのコントリビュートを歓迎します。バグ報告、機能提案、ドキュメントの改善、コードの修正など、どのような形でも歓迎です。

## 行動規範

- お互いを尊重し、建設的なフィードバックを心がけてください。
- 個人の測定データ、トークン、秘密鍵、録音音声を共有しないでください。
- セキュリティ上の問題を見つけた場合は、公開 Issue に詳細を書かず、メンテナーへ非公開で連絡してください。

## 開発の流れ

1. **Issue を作成する**（既存の Issue があればそれを使う）
   - 目的、受入条件、影響範囲（Android / server / web / contracts / docs）を書く
   - 仕様の変更を伴う場合は [docs/SPEC.md](docs/SPEC.md) の変更理由・影響・受入条件も書く
2. **ブランチを切る**
   - `feature/<issue>-<slug>`（機能追加）
   - `fix/<issue>-<slug>`（バグ修正）
   - `docs/<issue>-<slug>`（ドキュメント）
   - `test/<issue>-<slug>`（テスト）
   - 例: `feature/20-manual-tags`
3. **実装する**
   - 既存の構造・命名・スタイルに合わせる
   - 仕様の変更は `docs/SPEC.md` に記録する
   - ユーザー向けの変更は `README.md` / `docs/USAGE.md` に反映する
4. **テストする**
   - 変更した領域のテストを追加・更新する
   - 下記のテストコマンドを実行し、CI を通す
5. **PR を作成する**
   - 対応 Issue をリンクする（`Closes #<issue>`）
   - 変更内容、検証結果、未検証の点（実機未検証、24 時間試験未実施など）を書く
   - UI の変更にはスクリーンショットを添付する
6. **レビューを受ける**
   - 指摘に対応し、解決したスレッドを resolve する
   - CI が通ることを確認する
7. **マージ**
   - メンテナーがマージします。main への直接 push と自動マージは行いません

## テスト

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

CI（[`.github/workflows/ci.yml`](.github/workflows/ci.yml)）は contracts / server / web / android の 4 ジョブを実行します。

## コードスタイル

- **Python**: PEP 8 に従い、既存の型ヒントと命名に合わせる
- **TypeScript / Vue**: `npm --prefix web run lint` と `npm --prefix web run typecheck` を通す
- **Kotlin**: 既存のスタイルに合わせ、`testDebugUnitTest` を通す
- 無関係な整形やリネームを同じ PR に混ぜない

## セキュリティとプライバシー

- 録音音声（PCM）を保存・送信・ログ出力しない
- 未校正の値を dB SPL / dBA と表記しない
- 発生源や人物を断定しない
- 認証・TLS 検証・保持/削除・欠測表示を省略しない
- トークン、秘密鍵、証明書、`.env`、実測データ、録音をコミットしない
- `.gitignore` は `.env*`、`*.db*`、`*.pem`、`*.key`、`*.jks`、APK、ビルド成果物を除外している
- テストには合成データを使う

## ドキュメント

- 仕様変更: `docs/SPEC.md`（理由・影響・受入条件を記録）
- 使い方の変更: `README.md` / `docs/USAGE.md`
- セットアップ・検証手順の変更: `docs/SETUP.md`
- 実装済みの機能だけを README に利用手順として記載する

## ライセンス

コントリビュートは MIT ライセンスの下で提供されます。詳細は [LICENSE](LICENSE) を参照してください。
