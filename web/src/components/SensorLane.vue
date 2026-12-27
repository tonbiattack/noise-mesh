<script setup lang="ts">
import type { LaneTagMarker, TimelineLane, TimeWindow } from '../timeline'
import { splitSegments, yDomain, yTicks } from '../timeline'
import { formatDateTime, formatDbfs } from '../time'
import { qualityLabel } from '../labels'

const props = defineProps<{
  lane: TimelineLane
  window: TimeWindow
  sensorName: string
  timezone: string
}>()

const WIDTH = 960
const HEIGHT = 180
const PAD_LEFT = 46
const PAD_RIGHT = 12
const PAD_TOP = 10
const PAD_BOTTOM = 22

const patternId = `missing-hatch-${props.lane.sensorId}`

function x(t: number): number {
  const span = Math.max(1, props.window.toMs - props.window.fromMs)
  return PAD_LEFT + ((t - props.window.fromMs) / span) * (WIDTH - PAD_LEFT - PAD_RIGHT)
}

function y(value: number, min: number, max: number): number {
  const span = Math.max(1, max - min)
  return PAD_TOP + ((max - value) / span) * (HEIGHT - PAD_TOP - PAD_BOTTOM)
}

function linePath(points: Array<{ t: number; value: number }>, min: number, max: number): string {
  return points
    .map((point, index) => `${index === 0 ? 'M' : 'L'}${x(point.t).toFixed(1)},${y(point.value, min, max).toFixed(1)}`)
    .join(' ')
}

function formattedTicks(): Array<{ ms: number; label: string }> {
  const count = 5
  const span = props.window.toMs - props.window.fromMs
  const ticks: Array<{ ms: number; label: string }> = []
  for (let index = 0; index <= count; index += 1) {
    const ms = props.window.fromMs + (span * index) / count
    ticks.push({ ms, label: clockLabel(ms) })
  }
  return ticks
}

function clockLabel(ms: number): string {
  try {
    const formatter = new Intl.DateTimeFormat('ja-JP', {
      timeZone: props.timezone,
      month: '2-digit',
      day: '2-digit',
      hour: '2-digit',
      minute: '2-digit',
      hourCycle: 'h23',
    })
    return formatter.format(new Date(ms))
  } catch {
    return new Date(ms).toISOString().slice(11, 16)
  }
}

function domain(): { min: number; max: number } {
  return yDomain(props.lane)
}

function rmsSegments(): string[] {
  const { min, max } = domain()
  return splitSegments(props.lane.points, props.lane.missing).map((segment) =>
    linePath(
      segment.map((point) => ({ t: point.t, value: point.rms })),
      min,
      max,
    ),
  )
}

function peakSegments(): string[] {
  const { min, max } = domain()
  return splitSegments(props.lane.points, props.lane.missing).map((segment) =>
    linePath(
      segment.map((point) => ({ t: point.t, value: point.peak })),
      min,
      max,
    ),
  )
}

function bandX(band: { from: number; to: number }): number {
  return x(Math.max(props.window.fromMs, band.from))
}

function bandWidth(band: { from: number; to: number }): number {
  const start = x(Math.max(props.window.fromMs, band.from))
  const end = x(Math.min(props.window.toMs, band.to))
  return Math.max(1, end - start)
}

function areaHeight(): number {
  return HEIGHT - PAD_TOP - PAD_BOTTOM
}

function eventX(t: number): number {
  return x(t)
}

function eventY(peak: number): number {
  const { min, max } = domain()
  return y(peak, min, max)
}

function titleForEvent(event: { id: string; peak: number; flags: string[] }): string {
  const flags = event.flags.length > 0 ? ` / 品質: ${event.flags.map(qualityLabel).join(', ')}` : ''
  return `イベント ${event.id} / ピーク ${formatDbfs(event.peak)}${flags}`
}

function tagX(tag: LaneTagMarker): number {
  return x(Math.max(props.window.fromMs, tag.from))
}

function tagWidth(tag: LaneTagMarker): number {
  const end = tag.to ?? tag.from + 1000
  const start = x(Math.max(props.window.fromMs, tag.from))
  const stop = x(Math.min(props.window.toMs, end))
  return Math.max(2, stop - start)
}

function titleForTag(tag: LaneTagMarker): string {
  const start = formatDateTime(new Date(tag.from).toISOString(), props.timezone)
  const range =
    tag.to === null
      ? start
      : `${start} 〜 ${formatDateTime(new Date(tag.to).toISOString(), props.timezone)}`
  const note = tag.note ? ` / ${tag.note}` : ''
  return `手動タグ「${tag.label}」 / ${range}${note}（主観的な記録）`
}
</script>

<template>
  <section class="lane" :aria-label="`${sensorName} のタイムライン`">
    <div class="lane-head">
      <div class="lane-title">
        <span class="series-swatch" style="background: var(--accent)" aria-hidden="true"></span>
        <span>{{ sensorName }}</span>
        <span class="mono small muted">{{ lane.sensorId }}</span>
      </div>
      <div class="chips">
        <span class="chip chip-neutral">{{ lane.points.length }} 点</span>
        <span v-if="lane.missing.length > 0" class="chip chip-warn">
          欠測 {{ lane.missing.length }} 区間
        </span>
        <span v-if="lane.events.length > 0" class="chip chip-danger">
          イベント {{ lane.events.length }} 件
        </span>
        <span v-if="lane.tags.length > 0" class="chip chip-tag">
          タグ {{ lane.tags.length }} 件
        </span>
      </div>
    </div>
    <div v-if="lane.points.length === 0 && lane.events.length === 0 && lane.tags.length === 0" class="empty-state small">
      <strong>この期間の計測値はありません</strong>
      期間を広げるか、端末の送信状況を確認してください。
    </div>
    <template v-else>
      <svg
        class="chart"
        :viewBox="`0 0 ${WIDTH} ${HEIGHT}`"
        role="img"
        :aria-label="`${sensorName} の RMS・ピーク（dBFS、未校正）と欠測`"
      >
        <defs>
          <pattern :id="patternId" width="6" height="6" patternUnits="userSpaceOnUse" patternTransform="rotate(45)">
            <line x1="0" y1="0" x2="0" y2="6" stroke="#5e6b66" stroke-width="1" opacity="0.35" />
          </pattern>
        </defs>

        <rect
          v-for="(band, index) in lane.missing"
          :key="`band-${index}`"
          class="missing-band"
          :x="bandX(band)"
          :y="PAD_TOP"
          :fill="`url(#${patternId})`"
          :width="bandWidth(band)"
          :height="areaHeight()"
        >
          <title>{{ band.reason === 'gap-flag' ? '欠測フラグ付き区間' : 'データなしの区間' }}</title>
        </rect>

        <rect
          v-for="tag in lane.tags"
          :key="`tag-${tag.id}`"
          class="tag-band"
          :x="tagX(tag)"
          :y="PAD_TOP"
          :width="tagWidth(tag)"
          :height="areaHeight()"
        >
          <title>{{ titleForTag(tag) }}</title>
        </rect>

        <line
          v-for="tick in yTicks(domain().min, domain().max)"
          :key="`yt-${tick}`"
          class="grid-line"
          :x1="PAD_LEFT"
          :x2="WIDTH - PAD_RIGHT"
          :y1="y(tick, domain().min, domain().max)"
          :y2="y(tick, domain().min, domain().max)"
        />
        <text
          v-for="tick in yTicks(domain().min, domain().max)"
          :key="`ytl-${tick}`"
          :x="PAD_LEFT - 6"
          :y="y(tick, domain().min, domain().max) + 3"
          text-anchor="end"
        >
          {{ tick }} dBFS
        </text>

        <path v-for="(path, index) in rmsSegments()" :key="`rms-${index}`" class="rms-line" :d="path" />
        <path v-for="(path, index) in peakSegments()" :key="`peak-${index}`" class="peak-line" :d="path" />

        <circle
          v-for="event in lane.events"
          :key="event.id"
          class="event-dot"
          :cx="eventX(event.t)"
          :cy="eventY(event.peak)"
          r="3.2"
        >
          <title>{{ titleForEvent(event) }}</title>
        </circle>

        <line
          class="axis-line"
          :x1="PAD_LEFT"
          :x2="WIDTH - PAD_RIGHT"
          :y1="HEIGHT - PAD_BOTTOM"
          :y2="HEIGHT - PAD_BOTTOM"
        />
        <text
          v-for="tick in formattedTicks()"
          :key="`xt-${tick.ms}`"
          :x="x(tick.ms)"
          :y="HEIGHT - 6"
          text-anchor="middle"
        >
          {{ tick.label }}
        </text>
      </svg>
      <div class="legend">
        <span class="legend-item"><span class="legend-line" style="background: var(--accent)"></span>RMS（dBFS）</span>
        <span class="legend-item"><span class="legend-line" style="background: var(--sensor-2)"></span>ピーク（dBFS）</span>
        <span class="legend-item">
          <span class="legend-band" aria-hidden="true"></span>欠測・データなし（ハッチ）
        </span>
        <span class="legend-item">
          <span class="event-dot" style="display: inline-block; width: 7px; height: 7px; border-radius: 50%"></span>
          突発音イベント（マーカー）
        </span>
        <span class="legend-item">
          <span class="legend-tag" aria-hidden="true"></span>手動タグ（主観的な記録）
        </span>
      </div>
    </template>
  </section>
</template>
