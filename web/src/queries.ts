import type { ApiClient } from './api'
import { buildFilterParams, queryTargets, type Filters } from './filters'
import type { Measurement, SensorEvent, Tag } from './types'

const PAGE_LIMIT = 500
const MAX_PAGES = 40

export interface Collected<T> {
  items: T[]
  truncated: boolean
}

async function collectPages<T>(
  filters: Filters,
  fetchPage: (params: URLSearchParams) => Promise<{ items: T[]; nextCursor: string | null }>,
): Promise<Collected<T>> {
  const items: T[] = []
  let truncated = false
  for (const sensorId of queryTargets(filters)) {
    let cursor: string | null = null
    for (let page = 0; page < MAX_PAGES; page += 1) {
      const params = buildFilterParams(filters, {
        sensorId,
        limit: PAGE_LIMIT,
        cursor,
      })
      const result = await fetchPage(params)
      items.push(...result.items)
      if (!result.nextCursor) break
      cursor = result.nextCursor
      if (page === MAX_PAGES - 1) truncated = true
    }
  }
  return { items, truncated }
}

export function collectMeasurements(client: ApiClient, filters: Filters): Promise<Collected<Measurement>> {
  return collectPages<Measurement>(filters, async (params) => {
    const response = await client.getMeasurements(params)
    return { items: response.measurements, nextCursor: response.next_cursor }
  })
}

export function collectEvents(client: ApiClient, filters: Filters): Promise<Collected<SensorEvent>> {
  return collectPages<SensorEvent>(filters, async (params) => {
    const response = await client.getEvents(params)
    return { items: response.events, nextCursor: response.next_cursor }
  })
}

/**
 * Tags are fetched without a sensor_id filter so that tags recorded for "all
 * sensors" (sensor_id = null) are not lost; sensor selection is applied here.
 */
export async function collectTags(client: ApiClient, filters: Filters): Promise<Collected<Tag>> {
  const items: Tag[] = []
  let truncated = false
  let cursor: string | null = null
  for (let page = 0; page < MAX_PAGES; page += 1) {
    const params = buildFilterParams(filters, { sensorId: null, limit: PAGE_LIMIT, cursor })
    const response = await client.getTags(params)
    items.push(...response.tags)
    if (!response.next_cursor) break
    cursor = response.next_cursor
    if (page === MAX_PAGES - 1) truncated = true
  }
  const selected = new Set(filters.sensorIds)
  const filtered =
    selected.size > 0
      ? items.filter((tag) => tag.sensor_id === null || selected.has(tag.sensor_id))
      : items
  return { items: filtered, truncated }
}

/**
 * CSV export supports only one sensor_id per request. When no sensor is
 * selected Query stays at null, meaning the whole export is unfiltered;
 * when several sensors are selected the UI downloads one CSV per sensor.
 */
export function exportSensorTargets(filters: Filters): Array<string | null> {
  return queryTargets(filters)
}

export function buildExportParams(filters: Filters, sensorId: string | null = null): URLSearchParams {
  return buildFilterParams(filters, { sensorId })
}
