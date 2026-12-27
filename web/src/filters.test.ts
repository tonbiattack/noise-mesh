import { describe, expect, it } from 'vitest'
import { buildFilterParams, EMPTY_FILTERS, queryTargets, validateFilters } from './filters'

describe('filters', () => {
  it('builds one shared query for selected sensors and the UTC half-open window', () => {
    const filters = {
      from: '2026-12-27T00:00:00.000Z',
      to: '2026-12-27T12:00:00.000Z',
      sensorIds: ['s1', 's1', 's2'],
    }
    expect(queryTargets(filters)).toEqual(['s1', 's2'])
    const params = buildFilterParams(filters, { sensorId: 's1', limit: 100, cursor: 'abc' })
    expect(params.get('sensor_id')).toBe('s1')
    expect(params.get('from')).toBe(filters.from)
    expect(params.get('to')).toBe(filters.to)
    expect(params.get('limit')).toBe('100')
    expect(params.get('cursor')).toBe('abc')
  })

  it('queries all sensors with a single request when none are selected', () => {
    expect(queryTargets(EMPTY_FILTERS)).toEqual([null])
    const params = buildFilterParams(EMPTY_FILTERS)
    expect([...params.keys()]).toEqual([])
  })

  it('never includes a token in query parameters', () => {
    const params = buildFilterParams(
      { from: '2026-12-27T00:00:00.000Z', to: null, sensorIds: ['s1'] },
      { sensorId: 's1' },
    )
    expect(params.toString()).not.toMatch(/token|bearer/i)
  })

  it('rejects an inverted or equal range', () => {
    expect(
      validateFilters({
        from: '2026-12-27T12:00:00Z',
        to: '2026-12-27T12:00:00Z',
        sensorIds: [],
      }),
    ).not.toBeNull()
    expect(
      validateFilters({
        from: '2026-12-27T00:00:00Z',
        to: '2026-12-27T12:00:00Z',
        sensorIds: [],
      }),
    ).toBeNull()
  })
})
