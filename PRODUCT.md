# Product

<!-- impeccable:product-schema 1 -->

## Platform

web

## Users

自宅 LAN で余った Android 端末を騒音センサーとして運用する個人（PC 管理者）。離れた部屋の計測状況を確認し、事後に騒音傾向・突発音・欠測を振り返る。

## Product Purpose

Windows PC 上のローカルサーバーに複数地点の未校正音量（dBFS）と突発音イベントを集約し、管理画面で端末状態・時系列・イベント・CSV を一貫して確認できるようにする。法的な騒音証明や発生源の特定は目的外。

## Positioning

クラウドや専用計測器を必須にせず、手持ちの Android 端末とローカル PC だけで完結するプライバシー重視の観測ネットワーク。生音声を残さず、計測値とイベントのみを扱う。

## Operating Context

- Windows PC でサーバーを起動し、ブラウザは同一オリジンの管理画面を利用する。
- 画面は操作系（Overview / Timeline / Events / Settings / Export）で、日常的に素早く状態を確認し、必要時に CSV を取得する。
- 表示タイムゾーンは設定可能（初期値 Asia/Tokyo）。保存・通信は UTC。
- 3 分無受信の端末は offline として扱う。

## Capabilities and Constraints

- 端末一覧・最新値・接続状態・最終更新・品質フラグ・欠測表示。
- 期間と端末で絞り込んだタイムライン、イベント一覧、CSV 出力（同じフィルターを共有）。
- ペアリングコード発行・失効、端末トークン失効、端末別閾値、保持期間・タイムゾーン設定。
- 未校正の値は常に dBFS として表示し、dB SPL / dBA と表現しない。
- 発生源や人物を断定しない。分類ラベルは候補として扱う。
- 生音声を保存・送信しない。

## Brand Commitments

Noise Mesh。落ち着いた運用コンソールで、数値と状態を読み間違えないことを優先する。

## Evidence on Hand

`docs/SPEC.md`（要件定義・基本設計）、`server/` の API 実装と pytest、`contracts/` の JSON Schema / fixtures。

## Product Principles

1. 状態を一目で区別する（online / offline / revoked、欠測、品質フラグ）。
2. 未校正値の意味を常に添える（dBFS と注記）。
3. フィルターは画面間で共有し、グラフ・イベント・CSV の対象を一致させる。
4. 監査できる管理操作（発行・失効・保持設定）を同じ画面に置く。

## Accessibility & Inclusion

本文・補助テキストのコントラストを確保し、キーボード操作とフォーカス表示を維持する。色だけに依存せず、状態テキストと形状を併用する。

---

Assumptions (since no interactive product interview was available in this implementation round): the above platform, audience, and constraints are inferred directly from `docs/SPEC.md` and Issue #6.
