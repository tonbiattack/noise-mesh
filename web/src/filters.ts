/** Shared sensor + time-window filters for Timeline, Events and Export. */

export interface Filters {
  /** UTC ISO timestamp from the API, or null when unbounded. */
  from: string | null
  /** UTC ISO timestamp to the API, or null when unbounded. */
  to: string | null
  /** Empty array means all sensors. */
  sensorIds: string[]
}

export const EMPTY_FILTERS: Filters = { from: null, to: null, sensorIds: [] }

export function cloneFilters(filters: Filters): Filters {
  return { from: filters.from, to: filters.to, sensorIds: [...filters.sensorIds] }
}

export function validateFilters(filters: Filters): string | null {
  if (filters.from && filters.to) {
    if (Date.parse(filters.from) >= Date.parse(filters.to)) {
      return '開始時刻は終了時刻より前にしてください。'
    }
  }
  return null
}

export interface FilterParamOptions {
  sensorId?: string | null
  limit?: number
  cursor?: string | null
  from?: string | null
  to?: string | null
}

/**
 * Build query parameters for /measurements, /events and /export.csv.
 * The token is never part of a URL; it always travels in the Authorization header.
 */
export function buildFilterParams(filters: Filters, options: FilterParamOptions = {}): URLSearchParams {
  const params = new URLSearchParams()
  if (options.sensorId) params.set('sensor_id', options.sensorId)
  const from = options.from ?? filters.from
  const to = options.to ?? filters.to
  if (from) params.set('from', from)
  if (to) params.set('to', to)
  if (options.cursor) params.set('cursor', options.cursor)
  if (options.limit !== undefined) params.set('limit', String(options.limit))
  return params
}

/** Sensor targets to query: selected sensors, or a single request without sensor_id. */
export function queryTargets(filters: Filters): Array<string | null> {
  const unique = [...new Set(filters.sensorIds)]
  return unique.length > 0 ? unique : [null]
}
