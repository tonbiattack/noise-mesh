import { flushPromises, mount } from '@vue/test-utils'
import { afterEach, describe, expect, it, vi } from 'vitest'
import OverviewView from './components/OverviewView.vue'
import TimelineView from './components/TimelineView.vue'
import EventsView from './components/EventsView.vue'
import ExportView from './components/ExportView.vue'
import { ApiClient, ApiError } from './api'
import type { Filters } from './filters'
import type { SummarySensor } from './types'

const filters: Filters = { from: null, to: null, sensorIds: [] }

function summarySensor(overrides: Partial<SummarySensor> = {}): SummarySensor {
  return {
    sensor_id: 's1',
    display_name: 'リビング',
    room: 'Living',
    status: 'online',
    last_seen_at: '2026-12-27T12:00:00Z',
    revoked_at: null,
    measurement_count: 10,
    event_count: 2,
    latest_measurement: {
      sensor_id: 's1',
      session_id: 'sess',
      seq: 1,
      captured_at: '2026-12-27T12:00:00Z',
      duration_ms: 1000,
      rms_dbfs: -42.3,
      peak_dbfs: -18.5,
      quality_flags: [],
    },
    latest_event: null,
    ...overrides,
  }
}

afterEach(() => {
  vi.restoreAllMocks()
})

describe('OverviewView states', () => {
  it('shows online and offline sensors separately without mixing series', async () => {
    const api = {
      getSummary: vi.fn().mockResolvedValue({
        version: 1,
        server_time: '2026-12-27T12:03:01Z',
        sensors: [
          summarySensor(),
          summarySensor({
            sensor_id: 's2',
            room: 'Bedroom',
            display_name: '寝室',
            status: 'offline',
            last_seen_at: '2026-12-27T11:59:00Z',
            latest_measurement: {
              sensor_id: 's2',
              session_id: 'sess2',
              seq: 1,
              captured_at: '2026-12-27T11:59:00Z',
              duration_ms: 1000,
              rms_dbfs: -51.0,
              peak_dbfs: -22.0,
              quality_flags: ['gap'],
            },
          }),
        ],
      }),
    } as unknown as ApiClient
    const wrapper = mount(OverviewView, {
      props: { api, timezone: 'Asia/Tokyo', reloadKey: 0 },
    })
    expect(wrapper.text()).toContain('読み込み中')
    await flushPromises()
    expect(wrapper.text()).toContain('1 / 2 台オンライン')
    expect(wrapper.text()).toContain('オンライン')
    expect(wrapper.text()).toContain('オフライン')
    expect(wrapper.text()).toContain('Living')
    expect(wrapper.text()).toContain('Bedroom')
    expect(wrapper.text()).toContain('欠測')
    expect(wrapper.text()).toContain('dBFS')
    expect(wrapper.text()).not.toMatch(/dBA\s*[-−]?\d/)
    expect(wrapper.text()).toContain('dB SPL / dBA ではなく')
  })

  it('shows an empty state when no sensors are registered', async () => {
    const api = {
      getSummary: vi.fn().mockResolvedValue({
        version: 1,
        server_time: '2026-12-27T12:03:01Z',
        sensors: [],
      }),
    } as unknown as ApiClient
    const wrapper = mount(OverviewView, {
      props: { api, timezone: 'Asia/Tokyo', reloadKey: 0 },
    })
    await flushPromises()
    expect(wrapper.text()).toContain('登録された端末がありません')
  })

  it('shows an error and retries on reload-key change', async () => {
    const getSummary = vi
      .fn()
      .mockRejectedValueOnce(new Error('サーバーに接続できません'))
      .mockResolvedValue({ version: 1, server_time: '2026-12-27T12:03:01Z', sensors: [] })
    const api = { getSummary } as unknown as ApiClient
    const wrapper = mount(OverviewView, {
      props: { api, timezone: 'Asia/Tokyo', reloadKey: 0 },
    })
    await flushPromises()
    expect(wrapper.text()).toContain('サーバーに接続できません')
    await wrapper.setProps({ reloadKey: 1 })
    await flushPromises()
    expect(getSummary).toHaveBeenCalledTimes(2)
    expect(wrapper.text()).toContain('登録された端末がありません')
  })

  it('emits unauthorized on 403', async () => {
    const api = {
      getSummary: vi.fn().mockRejectedValue(new ApiError(403, 'forbidden', 'この操作には管理者権限が必要です。')),
    } as unknown as ApiClient
    const wrapper = mount(OverviewView, {
      props: { api, timezone: 'Asia/Tokyo', reloadKey: 0 },
    })
    await flushPromises()
    expect(wrapper.emitted('unauthorized')).toBeTruthy()
  })
})

describe('TimelineView states', () => {
  it('renders one lane per sensor and keeps series apart', async () => {
    const api = {
      getMeasurements: vi.fn().mockResolvedValue({
        measurements: [
          {
            sensor_id: 's1',
            session_id: 'a',
            seq: 1,
            captured_at: '2026-12-27T10:00:00Z',
            received_at: '2026-12-27T10:00:01Z',
            duration_ms: 1000,
            rms_dbfs: -40,
            peak_dbfs: -20,
            quality_flags: [],
          },
          {
            sensor_id: 's2',
            session_id: 'b',
            seq: 1,
            captured_at: '2026-12-27T10:00:00Z',
            received_at: '2026-12-27T10:00:01Z',
            duration_ms: 1000,
            rms_dbfs: -50,
            peak_dbfs: -30,
            quality_flags: [],
          },
        ],
        next_cursor: null,
      }),
      getEvents: vi.fn().mockResolvedValue({ events: [], next_cursor: null }),
    } as unknown as ApiClient
    const sensors = [
      { sensor_id: 's1', room: 'Living', display_name: 'リビング' },
      { sensor_id: 's2', room: 'Bedroom', display_name: '寝室' },
    ] as never
    const wrapper = mount(TimelineView, {
      props: { api, filters, sensors, timezone: 'Asia/Tokyo' },
    })
    expect(wrapper.text()).toContain('計測値を読み込み中')
    await flushPromises()
    expect(wrapper.findAll('svg.chart')).toHaveLength(2)
    expect(wrapper.text()).toContain('Living')
    expect(wrapper.text()).toContain('Bedroom')
    expect(wrapper.text()).not.toContain('dB SPL / dBA で表示')
  })

  it('shows empty state when the window has no data and emits unauthorized on 401', async () => {
    const api = {
      getMeasurements: vi.fn().mockResolvedValue({ measurements: [], next_cursor: null }),
      getEvents: vi.fn().mockResolvedValue({ events: [], next_cursor: null }),
    } as unknown as ApiClient
    const wrapper = mount(TimelineView, {
      props: { api, filters, sensors: [], timezone: 'Asia/Tokyo' },
    })
    await flushPromises()
    expect(wrapper.text()).toContain('表示できる端末がありません')

    const unauthorized = {
      getMeasurements: vi.fn().mockRejectedValue(new ApiError(401, 'invalid', '管理者トークンが無効')),
      getEvents: vi.fn().mockResolvedValue({ events: [], next_cursor: null }),
    } as unknown as ApiClient
    const second = mount(TimelineView, {
      props: { api: unauthorized, filters, sensors: [], timezone: 'Asia/Tokyo' },
    })
    await flushPromises()
    expect(second.emitted('unauthorized')).toBeTruthy()
  })
})

describe('EventsView states', () => {
  it('shows loading, empty and unauthorized states', async () => {
    const api = {
      getEvents: vi.fn().mockResolvedValue({ events: [], next_cursor: null }),
    } as unknown as ApiClient
    const wrapper = mount(EventsView, {
      props: { api, filters, sensors: [], timezone: 'Asia/Tokyo' },
    })
    expect(wrapper.text()).toContain('イベントを読み込み中')
    await flushPromises()
    expect(wrapper.text()).toContain('一致するイベントはありません')

    const failing = {
      getEvents: vi.fn().mockRejectedValue(new ApiError(401, 'invalid', '管理者トークンが無効')),
    } as unknown as ApiClient
    const second = mount(EventsView, {
      props: { api: failing, filters, sensors: [], timezone: 'Asia/Tokyo' },
    })
    await flushPromises()
    expect(second.emitted('unauthorized')).toBeTruthy()
  })
})

describe('ExportView states', () => {
  it('surfaces CSV API errors and unauthorized responses', async () => {
    const api = {
      getExportCsv: vi.fn().mockRejectedValue(new Error('サーバーがエラーを返しました（HTTP 500）。')),
    } as unknown as ApiClient
    const wrapper = mount(ExportView, {
      props: { api, filters, sensors: [], timezone: 'Asia/Tokyo' },
    })
    await wrapper.get('button').trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('サーバーがエラーを返しました')

    const unauthorized = {
      getExportCsv: vi.fn().mockRejectedValue(new ApiError(403, 'forbidden', 'この操作には管理者権限が必要です。')),
    } as unknown as ApiClient
    const second = mount(ExportView, {
      props: { api: unauthorized, filters, sensors: [], timezone: 'Asia/Tokyo' },
    })
    await second.get('button').trigger('click')
    await flushPromises()
    expect(second.emitted('unauthorized')).toBeTruthy()
  })
})
