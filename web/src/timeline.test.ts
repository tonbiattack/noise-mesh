import { describe, expect, it } from 'vitest'
import type { Measurement, SensorEvent, Tag } from './types'
import {
  buildLane,
  buildTimelineWindow,
  mergeBands,
  splitSegments,
  yDomain,
} from './timeline'

function measurement(overrides: Partial<Measurement> = {}): Measurement {
  return {
    sensor_id: 's1',
    session_id: 'sess',
    seq: 1,
    captured_at: '2026-12-27T10:00:00Z',
    received_at: '2026-12-27T10:00:01Z',
    duration_ms: 1000,
    rms_dbfs: -40,
    peak_dbfs: -25,
    quality_flags: [],
    ...overrides,
  }
}

function event(overrides: Partial<SensorEvent> = {}): SensorEvent {
  return {
    sensor_id: 's1',
    id: 'ev1',
    session_id: 'sess',
    seq: 1,
    started_at: '2026-12-27T10:00:00Z',
    ended_at: '2026-12-27T10:00:02Z',
    peak_dbfs: -10,
    threshold_dbfs: -30,
    quality_flags: [],
    received_at: '2026-12-27T10:00:03Z',
    ...overrides,
  }
}

function tag(overrides: Partial<Tag> = {}): Tag {
  return {
    id: 'tag1',
    sensor_id: null,
    label: '騒音を感じた',
    note: '',
    started_at: '2026-12-27T10:00:00Z',
    ended_at: null,
    created_at: '2026-12-27T10:00:05Z',
    updated_at: '2026-12-27T10:00:05Z',
    ...overrides,
  }
}

describe('timeline', () => {
  it('derives a window around data when no explicit range is given', () => {
    const window = buildTimelineWindow(
      null,
      null,
      [
        measurement({ captured_at: '2026-12-27T10:00:00Z' }),
        measurement({ seq: 2, captured_at: '2026-12-27T10:00:10Z' }),
      ],
      [],
      Date.parse('2026-12-27T12:00:00Z'),
    )
    expect(window.derived).toBe(true)
    expect(new Date(window.fromMs).toISOString()).toBe('2026-12-27T09:59:00.000Z')
    expect(new Date(window.toMs).toISOString()).toBe('2026-12-27T10:01:10.000Z')
  })

  it('uses the explicit UTC window unchanged', () => {
    const window = buildTimelineWindow(
      '2026-12-27T00:00:00Z',
      '2026-12-27T12:00:00Z',
      [],
      [],
      Date.parse('2026-12-27T12:00:00Z'),
    )
    expect(window.derived).toBe(false)
    expect(new Date(window.fromMs).toISOString()).toBe('2026-12-27T00:00:00.000Z')
    expect(new Date(window.toMs).toISOString()).toBe('2026-12-27T12:00:00.000Z')
  })

  it('keeps every sensor in its own lane so series are never conflated', () => {
    const window = { fromMs: Date.parse('2026-12-27T09:59:00Z'), toMs: Date.parse('2026-12-27T10:03:00Z'), derived: false }
    const measurements = [
      measurement({ sensor_id: 's1', seq: 1, captured_at: '2026-12-27T10:00:00Z' }),
      measurement({ sensor_id: 's2', seq: 1, captured_at: '2026-12-27T10:00:00Z' }),
      measurement({ sensor_id: 's1', seq: 2, captured_at: '2026-12-27T10:00:30Z' }),
      measurement({ sensor_id: 's2', seq: 2, captured_at: '2026-12-27T10:01:00Z' }),
    ]
    const events = [event({ sensor_id: 's1', id: 'e1' }), event({ sensor_id: 's2', id: 'e2', started_at: '2026-12-27T10:00:30Z' })]
    const s1 = buildLane('s1', measurements, events, window)
    const s2 = buildLane('s2', measurements, events, window)
    expect(s1.points.map((p) => p.t)).toEqual([Date.parse('2026-12-27T10:00:00Z'), Date.parse('2026-12-27T10:00:30Z')])
    expect(s2.points.map((p) => p.t)).toEqual([Date.parse('2026-12-27T10:00:00Z'), Date.parse('2026-12-27T10:01:00Z')])
    expect(s1.events.map((e) => e.id)).toEqual(['e1'])
    expect(s2.events.map((e) => e.id)).toEqual(['e2'])
  })

  it('marks no-data stretches and gap-flagged measurements as missing bands', () => {
    const window = { fromMs: Date.parse('2026-12-27T10:00:00Z'), toMs: Date.parse('2026-12-27T10:05:00Z'), derived: false }
    const measurements = [
      measurement({ seq: 1, captured_at: '2026-12-27T10:00:00Z' }),
      measurement({ seq: 2, captured_at: '2026-12-27T10:02:00Z', quality_flags: ['gap'] }),
      measurement({ seq: 3, captured_at: '2026-12-27T10:02:01Z' }),
    ]
    const lane = buildLane('s1', measurements, [], window)
    expect(lane.missing.length).toBeGreaterThanOrEqual(2)
    const gapFlagged = lane.missing.find((band) => band.reason === 'gap-flag')
    expect(gapFlagged).toBeDefined()
    expect(gapFlagged?.from).toBeLessThanOrEqual(Date.parse('2026-12-27T10:02:00Z'))
    expect(gapFlagged?.to).toBeGreaterThanOrEqual(Date.parse('2026-12-27T10:02:01Z'))
    const tail = lane.missing.find((band) => band.reason === 'no-data' && band.to === window.toMs)
    expect(tail).toBeDefined()
  })

  it('splits line segments across missing bands so the chart never bridges an outage', () => {
    const points = [
      { t: 0, rms: -30, peak: -20, flags: [] },
      { t: 1000, rms: -31, peak: -21, flags: [] },
      { t: 5000, rms: -32, peak: -22, flags: [] },
      { t: 6000, rms: -33, peak: -23, flags: [] },
    ]
    const segments = splitSegments(points, [{ from: 1500, to: 4500, reason: 'no-data' }])
    expect(segments.map((segment) => segment.length)).toEqual([2, 2])
  })

  it('merges overlapping bands', () => {
    expect(
      mergeBands([
        { from: 0, to: 10, reason: 'no-data' },
        { from: 5, to: 15, reason: 'gap-flag' },
        { from: 20, to: 25, reason: 'no-data' },
      ]),
    ).toEqual([
      { from: 0, to: 15, reason: 'gap-flag' },
      { from: 20, to: 25, reason: 'no-data' },
    ])
  })

  it('derives a y domain covering RMS, peak and event peaks', () => {
    const window = { fromMs: 0, toMs: 10000, derived: false }
    const measurements = [
      measurement({ captured_at: '1970-01-01T00:00:01Z', rms_dbfs: -45, peak_dbfs: -12 }),
    ]
    const lane = buildLane('s1', measurements, [], window)
    const domain = yDomain(lane)
    expect(domain.max).toBe(0)
    expect(domain.min).toBeLessThanOrEqual(-20)
  })

  it('places global and sensor tags on matching lanes and filters by window', () => {
    const window = {
      fromMs: Date.parse('2026-12-27T09:59:00Z'),
      toMs: Date.parse('2026-12-27T10:03:00Z'),
      derived: false,
    }
    const tags = [
      tag({ id: 'global', sensor_id: null, started_at: '2026-12-27T10:00:00Z' }),
      tag({
        id: 's1-range',
        sensor_id: 's1',
        started_at: '2026-12-27T10:01:00Z',
        ended_at: '2026-12-27T10:02:00Z',
      }),
      tag({ id: 's2-only', sensor_id: 's2', started_at: '2026-12-27T10:00:30Z' }),
      tag({ id: 'outside', sensor_id: null, started_at: '2026-12-27T09:00:00Z' }),
    ]
    const s1 = buildLane('s1', [], [], window, undefined, tags)
    const s2 = buildLane('s2', [], [], window, undefined, tags)
    expect(s1.tags.map((item) => item.id)).toEqual(['global', 's1-range'])
    expect(s2.tags.map((item) => item.id)).toEqual(['global', 's2-only'])
    expect(s1.tags[1].to).toBe(Date.parse('2026-12-27T10:02:00Z'))
  })

  it('includes tag timestamps when deriving the timeline window', () => {
    const window = buildTimelineWindow(
      null,
      null,
      [],
      [],
      Date.parse('2026-12-27T12:00:00Z'),
      [tag({ started_at: '2026-12-27T10:00:00Z', ended_at: '2026-12-27T10:05:00Z' })],
    )
    expect(window.derived).toBe(true)
    expect(new Date(window.fromMs).toISOString()).toBe('2026-12-27T09:59:00.000Z')
    expect(new Date(window.toMs).toISOString()).toBe('2026-12-27T10:06:00.000Z')
  })
})
