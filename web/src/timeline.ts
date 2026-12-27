import type { Measurement, SensorEvent, Tag } from './types'
import { parseUtcMs } from './time'

export interface TimeWindow {
  fromMs: number
  toMs: number
  /** True when the window was derived from data instead of explicit filters. */
  derived: boolean
}

export interface LanePoint {
  t: number
  rms: number
  peak: number
  flags: string[]
}

export interface MissingBand {
  from: number
  to: number
  reason: 'no-data' | 'gap-flag'
}

export interface LaneEventMarker {
  t: number
  peak: number
  endedAt: number | null
  id: string
  flags: string[]
}

export interface LaneTagMarker {
  id: string
  label: string
  note: string
  from: number
  to: number | null
  sensorId: string | null
}

export interface TimelineLane {
  sensorId: string
  points: LanePoint[]
  missing: MissingBand[]
  events: LaneEventMarker[]
  tags: LaneTagMarker[]
}

export const DEFAULT_GAP_THRESHOLD_MS = 30_000

export function buildTimelineWindow(
  from: string | null,
  to: string | null,
  measurements: Measurement[],
  events: SensorEvent[],
  nowMs: number,
  tags: Tag[] = [],
): TimeWindow {
  const timestamps: number[] = []
  for (const item of measurements) timestamps.push(parseUtcMs(item.captured_at))
  for (const item of events) timestamps.push(parseUtcMs(item.started_at))
  for (const item of tags) {
    timestamps.push(parseUtcMs(item.started_at))
    if (item.ended_at) timestamps.push(parseUtcMs(item.ended_at))
  }
  let fromMs = from ? parseUtcMs(from) : null
  let toMs = to ? parseUtcMs(to) : null
  let derived = false
  if (fromMs === null) {
    derived = true
    const minData = timestamps.length > 0 ? Math.min(...timestamps) : nowMs - 3_600_000
    fromMs = Math.min(minData, (toMs ?? nowMs) - 60_000) - 60_000
  }
  if (toMs === null) {
    derived = true
    const maxData = timestamps.length > 0 ? Math.max(...timestamps) : nowMs
    toMs = Math.max(maxData, fromMs + 60_000) + 60_000
  }
  if (toMs <= fromMs) {
    toMs = fromMs + 60_000
  }
  return { fromMs, toMs, derived }
}

export function mergeBands(bands: MissingBand[]): MissingBand[] {
  const sorted = [...bands].sort((a, b) => a.from - b.from || a.to - b.to)
  const merged: MissingBand[] = []
  for (const band of sorted) {
    if (band.to <= band.from) continue
    const last = merged[merged.length - 1]
    if (last && band.from <= last.to) {
      last.to = Math.max(last.to, band.to)
      if (last.reason !== band.reason) {
        // Keep flagged gaps as their own signal when possible; a tracked gap stays 'gap-flag'.
        last.reason = last.reason === 'gap-flag' || band.reason === 'gap-flag' ? 'gap-flag' : 'no-data'
      }
    } else {
      merged.push({ ...band })
    }
  }
  return merged
}

export function buildLane(
  sensorId: string,
  measurements: Measurement[],
  events: SensorEvent[],
  window: TimeWindow,
  gapThresholdMs = DEFAULT_GAP_THRESHOLD_MS,
  tags: Tag[] = [],
): TimelineLane {
  const points: LanePoint[] = []
  const bands: MissingBand[] = []
  const sensorMeasurements = measurements
    .filter((item) => item.sensor_id === sensorId)
    .map((item) => ({
      t: parseUtcMs(item.captured_at),
      durationMs: item.duration_ms,
      rms: item.rms_dbfs,
      peak: item.peak_dbfs,
      flags: item.quality_flags,
    }))
    .filter((item) => item.t >= window.fromMs && item.t < window.toMs)
    .sort((a, b) => a.t - b.t)

  let cursor = window.fromMs
  for (const item of sensorMeasurements) {
    const coveredEnd = item.t + Math.max(0, item.durationMs)
    if (item.t - cursor > gapThresholdMs) {
      bands.push({ from: cursor, to: item.t, reason: 'no-data' })
    }
    if (item.flags.includes('gap')) {
      bands.push({ from: item.t, to: Math.max(coveredEnd, item.t + 1), reason: 'gap-flag' })
    }
    points.push({ t: item.t, rms: item.rms, peak: item.peak, flags: item.flags })
    cursor = Math.max(cursor, coveredEnd)
  }
  if (window.toMs - cursor > gapThresholdMs) {
    bands.push({ from: cursor, to: window.toMs, reason: 'no-data' })
  }

  const markers: LaneEventMarker[] = events
    .filter((item) => item.sensor_id === sensorId)
    .map((item) => ({
      t: parseUtcMs(item.started_at),
      peak: item.peak_dbfs,
      endedAt: item.ended_at ? parseUtcMs(item.ended_at) : null,
      id: item.id,
      flags: item.quality_flags,
    }))
    .filter((item) => item.t >= window.fromMs && item.t < window.toMs)
    .sort((a, b) => a.t - b.t)

  const tagMarkers: LaneTagMarker[] = tags
    .filter((item) => item.sensor_id === null || item.sensor_id === sensorId)
    .map((item) => ({
      id: item.id,
      label: item.label,
      note: item.note,
      from: parseUtcMs(item.started_at),
      to: item.ended_at ? parseUtcMs(item.ended_at) : null,
      sensorId: item.sensor_id,
    }))
    .filter((item) =>
      item.from < window.toMs &&
      (item.to === null ? item.from >= window.fromMs : item.to >= window.fromMs),
    )
    .sort((a, b) => a.from - b.from)

  return {
    sensorId,
    points,
    missing: mergeBands(bands),
    events: markers,
    tags: tagMarkers,
  }
}

/** Split points at any missing band so the line never bridges an outage. */
export function splitSegments(points: LanePoint[], missing: MissingBand[]): LanePoint[][] {
  if (points.length === 0) return []
  const segments: LanePoint[][] = []
  let current: LanePoint[] = [points[0]]
  for (let index = 1; index < points.length; index += 1) {
    const previous = points[index - 1]
    const point = points[index]
    const bridged = missing.some(
      (band) => band.to > previous.t && band.from < point.t && band.to - band.from > 0,
    )
    if (bridged) {
      segments.push(current)
      current = [point]
    } else {
      current.push(point)
    }
  }
  segments.push(current)
  return segments
}

export function yDomain(lane: TimelineLane): { min: number; max: number } {
  const values: number[] = []
  for (const point of lane.points) values.push(point.rms, point.peak)
  for (const marker of lane.events) values.push(marker.peak)
  const lowest = values.length > 0 ? Math.min(...values) : -60
  const max = 0
  let min = Math.min(-30, Math.floor(lowest / 10) * 10 - 10)
  min = Math.max(-120, min)
  return { min, max }
}

export function yTicks(min: number, max: number): number[] {
  const span = max - min
  const step = span > 80 ? 20 : span > 40 ? 10 : 5
  const ticks: number[] = []
  for (let value = max; value >= min; value -= step) ticks.push(value)
  if (ticks[ticks.length - 1] !== min) ticks.push(min)
  return ticks
}
