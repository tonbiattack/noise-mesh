import { flushPromises, mount } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import App from './App.vue'
import ExportView from './components/ExportView.vue'
import { ApiClient } from './api'

function jsonResponse(body: unknown): Response {
  return new Response(JSON.stringify(body), {
    status: 200,
    headers: { 'Content-Type': 'application/json' },
  })
}

describe('App token gate', () => {
  beforeEach(() => {
    sessionStorage.clear()
  })

  afterEach(() => {
    vi.restoreAllMocks()
    sessionStorage.clear()
  })

  it('requires an admin token before calling the API', async () => {
    const fetchMock = vi.fn()
    vi.stubGlobal('fetch', fetchMock)
    const wrapper = mount(App)
    await flushPromises()
    expect(wrapper.text()).toContain('管理者トークン')
    expect(fetchMock).not.toHaveBeenCalled()
  })

  it('boots settings, sensors and tabs after token entry', async () => {
    const fetchMock = vi.fn(async (url: string, init?: RequestInit) => {
      void init
      if (url.endsWith('/api/v1/admin/settings')) {
        return jsonResponse({
          version: 1,
          settings: {
            timezone: 'Asia/Tokyo',
            retention_measurements_days: 30,
            retention_events_days: 90,
          },
        })
      }
      if (url.endsWith('/api/v1/sensors')) {
        return jsonResponse({ version: 1, server_time: '2026-12-27T12:00:00Z', sensors: [] })
      }
      if (url.endsWith('/api/v1/summary')) {
        return jsonResponse({
          version: 1,
          server_time: '2026-12-27T12:00:00Z',
          online_threshold_seconds: 180,
          sensors: [],
        })
      }
      return new Response('not found', { status: 404 })
    })
    vi.stubGlobal('fetch', fetchMock)
    const wrapper = mount(App)
    await flushPromises()
    await wrapper.get('#admin-token').setValue('secret-token')
    await wrapper.get('form').trigger('submit')
    await flushPromises()
    expect(sessionStorage.getItem('noise-mesh-admin-token')).toBe('secret-token')
    expect(wrapper.text()).toContain('Overview')
    expect(wrapper.text()).toContain('設定')
    expect(wrapper.text()).toContain('Export')
    expect(wrapper.findAll('.brand svg[aria-hidden="true"]')).toHaveLength(1)
    expect(wrapper.findAll('.tab svg[aria-hidden="true"]')).toHaveLength(6)
    const authHeaders = fetchMock.mock.calls.map(([, init]) => new Headers(init?.headers).get('Authorization'))
    expect(authHeaders.every((header) => header === 'Bearer secret-token')).toBe(true)
    const urls = fetchMock.mock.calls.map(([url]) => String(url))
    expect(urls.some((url) => url.includes('token'))).toBe(false)
  })
})

describe('ExportView', () => {
  const api = {
    getExportCsv: vi.fn(),
  } as unknown as ApiClient

  beforeEach(() => {
    ;(api.getExportCsv as ReturnType<typeof vi.fn>).mockClear()
    vi.stubGlobal('URL', {
      ...URL,
      createObjectURL: vi.fn(() => 'blob:mock-csv'),
      revokeObjectURL: vi.fn(),
    })
  })

  afterEach(() => {
    vi.restoreAllMocks()
    vi.unstubAllGlobals()
  })

  it('generates a CSV download link after the button press and previews the rows', async () => {
    const csv = 'record_type,sensor_id\nmeasurement,s1\nevent,s1\n'
    ;(api.getExportCsv as ReturnType<typeof vi.fn>).mockResolvedValue(csv)
    const wrapper = mount(ExportView, {
      props: {
        api,
        filters: { from: '2026-12-27T00:00:00Z', to: null, sensorIds: ['s1'] },
        sensors: [],
        timezone: 'Asia/Tokyo',
      },
    })
    expect(wrapper.find('a[download]').exists()).toBe(false)
    expect(wrapper.text()).toContain('dBFS')
    expect(wrapper.text()).not.toContain('dBA で表示')
    await wrapper.get('button').trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('データ行 2 行')
    expect(wrapper.find('a[download]').attributes('href')).toBe('blob:mock-csv')
  })

  it('downloads one CSV per selected sensor because export accepts one sensor_id', async () => {
    ;(api.getExportCsv as ReturnType<typeof vi.fn>).mockResolvedValue('record_type,sensor_id\nmeasurement,s1\n')
    const wrapper = mount(ExportView, {
      props: {
        api,
        filters: { from: null, to: null, sensorIds: ['s1', 's2'] },
        sensors: [],
        timezone: 'Asia/Tokyo',
      },
    })
    await wrapper.get('button').trigger('click')
    await flushPromises()
    expect(api.getExportCsv).toHaveBeenCalledTimes(2)
    const ids = (api.getExportCsv as ReturnType<typeof vi.fn>).mock.calls.map(
      ([params]) => (params as URLSearchParams).get('sensor_id'),
    )
    expect(ids).toEqual(['s1', 's2'])
    expect(wrapper.findAll('a[download]')).toHaveLength(2)
  })
})
