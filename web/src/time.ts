/** UTC storage/API timestamps <-> operator-timezone display and datetime-local inputs. */

const LOCAL_INPUT_RE = /^(\d{4})-(\d{2})-(\d{2})T(\d{2}):(\d{2})(?::(\d{2}))?$/
const UTC_RE = /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(\.\d{1,6})?Z$/

function pad2(value: number): string {
  return String(value).padStart(2, '0')
}

function pad4(value: number): string {
  return String(value).padStart(4, '0')
}

export function parseUtcMs(value: string): number {
  if (!UTC_RE.test(value)) {
    throw new Error(`UTC 時刻の形式が正しくありません: ${value}`)
  }
  const ms = Date.parse(value)
  if (Number.isNaN(ms)) {
    throw new Error(`UTC 時刻を解釈できません: ${value}`)
  }
  return ms
}

interface ZonedParts {
  year: number
  month: number
  day: number
  hour: number
  minute: number
  second: number
}

function partsInZone(utcMs: number, timeZone: string): ZonedParts {
  const formatter = new Intl.DateTimeFormat('en-GB', {
    timeZone,
    hourCycle: 'h23',
    year: 'numeric',
    month: '2-digit',
    day: '2-digit',
    hour: '2-digit',
    minute: '2-digit',
    second: '2-digit',
  })
  const parts: Record<string, string> = {}
  for (const part of formatter.formatToParts(new Date(utcMs))) {
    if (part.type !== 'literal') {
      parts[part.type] = part.value
    }
  }
  return {
    year: Number(parts.year),
    month: Number(parts.month),
    day: Number(parts.day),
    hour: Number(parts.hour),
    minute: Number(parts.minute),
    second: Number(parts.second),
  }
}

function zoneOffsetMs(utcMs: number, timeZone: string): number {
  const parts = partsInZone(utcMs, timeZone)
  const wallClockAsUtc = Date.UTC(
    parts.year,
    parts.month - 1,
    parts.day,
    parts.hour,
    parts.minute,
    parts.second,
  )
  return wallClockAsUtc - Math.floor(utcMs / 1000) * 1000
}

/** Format a UTC timestamp for display in the configured IANA timezone. */
export function formatDateTime(value: string | null | undefined, timeZone: string): string {
  if (!value) return '—'
  const parts = partsInZone(parseUtcMs(value), timeZone)
  return (
    `${pad4(parts.year)}-${pad2(parts.month)}-${pad2(parts.day)} ` +
    `${pad2(parts.hour)}:${pad2(parts.minute)}:${pad2(parts.second)}`
  )
}

export function formatDate(value: string | null | undefined, timeZone: string): string {
  if (!value) return '—'
  const parts = partsInZone(parseUtcMs(value), timeZone)
  return `${pad4(parts.year)}-${pad2(parts.month)}-${pad2(parts.day)}`
}

export function formatTime(value: string | null | undefined, timeZone: string): string {
  if (!value) return '—'
  const parts = partsInZone(parseUtcMs(value), timeZone)
  return `${pad2(parts.hour)}:${pad2(parts.minute)}:${pad2(parts.second)}`
}

/** Produce a datetime-local input value (seconds precision) in the display timezone. */
export function utcToLocalInput(value: string | null | undefined, timeZone: string): string {
  if (!value) return ''
  const parts = partsInZone(parseUtcMs(value), timeZone)
  return (
    `${pad4(parts.year)}-${pad2(parts.month)}-${pad2(parts.day)}T` +
    `${pad2(parts.hour)}:${pad2(parts.minute)}:${pad2(parts.second)}`
  )
}

/** Interpret a datetime-local input as wall-clock time in `timeZone`, returning canonical UTC. */
export function localInputToUtc(value: string, timeZone: string): string {
  const match = LOCAL_INPUT_RE.exec(value.trim())
  if (!match) {
    throw new Error('日時の形式が正しくありません（例: 2026-12-27T18:00:00）')
  }
  const year = Number(match[1])
  const month = Number(match[2])
  const day = Number(match[3])
  const hour = Number(match[4])
  const minute = Number(match[5])
  const second = Number(match[6] ?? '0')
  if (hour > 23 || minute > 59 || second > 59) {
    throw new Error('時刻の範囲が正しくありません')
  }
  const wallClockAsUtc = Date.UTC(year, month - 1, day, hour, minute, second)
  const check = new Date(wallClockAsUtc)
  if (
    check.getUTCFullYear() !== year ||
    check.getUTCMonth() !== month - 1 ||
    check.getUTCDate() !== day
  ) {
    throw new Error('存在しない日付です')
  }
  const firstGuess = wallClockAsUtc - zoneOffsetMs(wallClockAsUtc, timeZone)
  const corrected = wallClockAsUtc - zoneOffsetMs(firstGuess, timeZone)
  return new Date(corrected).toISOString()
}

export function addSecondsUtc(value: string, seconds: number): string {
  return new Date(parseUtcMs(value) + seconds * 1000).toISOString()
}

export function addMinutesUtc(value: string, minutes: number): string {
  return addSecondsUtc(value, minutes * 60)
}

export function utcMs(value: string): number {
  return parseUtcMs(value)
}

export function formatDbfs(value: number | null | undefined): string {
  if (value === null || value === undefined || Number.isNaN(value)) return '—'
  return `${value.toFixed(2)} dBFS`
}

export function formatDuration(ms: number | null | undefined): string {
  if (ms === null || ms === undefined || !Number.isFinite(ms) || ms < 0) return '—'
  if (ms < 60_000) return `${(ms / 1000).toFixed(1)} 秒`
  const totalSeconds = ms / 1000
  const minutes = Math.floor(totalSeconds / 60)
  const seconds = totalSeconds - minutes * 60
  return `${minutes} 分 ${seconds.toFixed(1)} 秒`
}

export function nowUtcIso(): string {
  return new Date().toISOString()
}
