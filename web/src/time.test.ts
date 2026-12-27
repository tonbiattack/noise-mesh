import { describe, expect, it } from 'vitest'
import {
  addMinutesUtc,
  formatDate,
  formatDateTime,
  formatDbfs,
  formatDuration,
  formatTime,
  localInputToUtc,
  parseUtcMs,
  utcToLocalInput,
} from './time'

describe('time helpers', () => {
  it('formats UTC timestamps in the configured timezone (Asia/Tokyo)', () => {
    expect(formatDateTime('2026-12-27T12:34:56Z', 'Asia/Tokyo')).toBe('2026-12-27 21:34:56')
    expect(formatDate('2026-12-27T12:34:56Z', 'Asia/Tokyo')).toBe('2026-12-27')
    expect(formatTime('2026-12-27T12:34:56Z', 'Asia/Tokyo')).toBe('21:34:56')
    expect(formatDateTime('2026-12-27T16:00:00Z', 'Asia/Tokyo')).toBe('2026-12-28 01:00:00')
  })

  it('formats in another timezone and handles null', () => {
    expect(formatDateTime('2026-12-27T12:34:56Z', 'UTC')).toBe('2026-12-27 12:34:56')
    expect(formatDateTime('2026-12-27T12:34:56Z', 'America/New_York')).toBe('2026-12-27 07:34:56')
    expect(formatDateTime(null, 'Asia/Tokyo')).toBe('—')
  })

  it('round-trips datetime-local inputs through the display timezone', () => {
    const local = utcToLocalInput('2026-12-27T12:00:00Z', 'Asia/Tokyo')
    expect(local).toBe('2026-12-27T21:00:00')
    expect(localInputToUtc(local, 'Asia/Tokyo')).toBe('2026-12-27T12:00:00.000Z')
  })

  it('handles DST transitions in a DST timezone', () => {
    // 2026-03-08 02:00 America/New_York springs forward to 03:00.
    expect(localInputToUtc('2026-03-07T12:00:00', 'America/New_York')).toBe('2026-03-07T17:00:00.000Z')
    expect(localInputToUtc('2026-03-09T12:00:00', 'America/New_York')).toBe('2026-03-09T16:00:00.000Z')
  })

  it('rejects malformed and impossible local inputs', () => {
    expect(() => localInputToUtc('2026-12-27 21:00', 'Asia/Tokyo')).toThrow()
    expect(() => localInputToUtc('2026-02-30T10:00:00', 'Asia/Tokyo')).toThrow()
    expect(() => localInputToUtc('2026-12-27T25:00:00', 'Asia/Tokyo')).toThrow()
  })

  it('rejects non-canonical UTC strings', () => {
    expect(() => parseUtcMs('2026-12-27T12:00:00')).toThrow()
    expect(parseUtcMs('2026-12-27T12:00:00Z')).toBe(Date.UTC(2026, 11, 27, 12, 0, 0))
  })

  it('adds minutes in UTC', () => {
    expect(addMinutesUtc('2026-12-27T12:00:00Z', 90)).toBe('2026-12-27T13:30:00.000Z')
  })

  it('formats dBFS and durations', () => {
    expect(formatDbfs(-42.345)).toBe('-42.34 dBFS')
    expect(formatDbfs(-42.346)).toBe('-42.35 dBFS')
    expect(formatDbfs(null)).toBe('—')
    expect(formatDuration(1500)).toBe('1.5 秒')
    expect(formatDuration(90000)).toBe('1 分 30.0 秒')
    expect(formatDuration(null)).toBe('—')
  })
})
