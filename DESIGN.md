# DESIGN.md

<!-- impeccable:design-schema 1 -->

## World

Quiet instrument panel for a home noise monitor. The interface behaves like a calm lab console: neutral paper ground, ink-green type, and restrained signal colors that only appear for state (online, warning, offline, sensor identity). No decorative gradients, glass, neon, or marketing hero.

## Palette

| Token | Value | Use |
|---|---|---|
| `--bg` | `#f4f3ee` | Page ground |
| `--surface` | `#fbfaf7` | Panels |
| `--surface-2` | `#eceae2` | Raised control surfaces / table head |
| `--ink` | `#1e2a26` | Primary text |
| `--muted` | `#5e6b66` | Secondary text |
| `--line` | `#d5d2c7` | Borders |
| `--accent` | `#1d6673` | Primary action, active nav, focus |
| `--ok` | `#2c6e49` | Online / success |
| `--warn` | `#956421` | Attention / offline |
| `--danger` | `#a23b32` | Revoked / error |
| `--sensor-1` | `#1d6673` | Series 1 |
| `--sensor-2` | `#a05a2c` | Series 2 |
| `--sensor-3` | `#5a5a9c` | Series 3 |
| `--sensor-4` | `#4f7431` | Series 4 |
| `--sensor-5` | `#8d3970` | Series 5 |
| `--sensor-6` | `#7a6418` | Series 6 |

## Type

System UI sans stack; `ui-monospace, SFMono-Regular, Consolas, monospace` for measurements and identifiers. Fixed rem scale, compact product spacing. Data uses tabular numerals.

## Layout

- Top bar: brand mark, page tabs, connection/timezone status.
- Main content max-width 1180px with 24px gutters.
- Filter bar shared by Timeline / Events / Export.
- Overview is a data table with a note column, not a card grid.
- Timeline draws one chart per sensor (small multiples) sharing the same time window so series are never conflated.
- Tables collapse to stacked rows under 720px.

## Components

- Flat panels with 1px border and subtle offset shadow (`0 1px 2px`).
- Buttons: solid accent primary, bordered secondary, text danger; consistent hover/focus/active/disabled.
- Chips for status and quality flags, with text labels (not color alone).
- SVG line charts: RMS line, peak line, missing bands, axes with unit labels.
- Inline confirmation for destructive actions; no modal unless necessary.
- Skeleton shimmer during load; explicit empty and error states with next step.

## Motion

150–200ms ease-out on focus/hover/state changes only. No page-load choreography.

## Known states

loading, empty, error (network/401), offline/missing data, revoked sensor, no admin token.
