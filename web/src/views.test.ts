import { flushPromises, mount } from '@vue/test-utils'
import { afterEach, describe, expect, it, vi } from 'vitest'
import OverviewView from './components/OverviewView.vue'
import TimelineView from './components/TimelineView.vue'
import EventsView from './components/EventsView.vue'
import TagsView from './components/TagsView.vue'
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
      getTags: vi.fn().mockResolvedValue({ tags: [], next_cursor: null }),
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
      getTags: vi.fn().mockResolvedValue({ tags: [], next_cursor: null }),
    } as unknown as ApiClient
    const wrapper = mount(TimelineView, {
      props: { api, filters, sensors: [], timezone: 'Asia/Tokyo' },
    })
    await flushPromises()
    expect(wrapper.text()).toContain('表示できる端末がありません')

    const unauthorized = {
      getMeasurements: vi.fn().mockRejectedValue(new ApiError(401, 'invalid', '管理者トークンが無効')),
      getEvents: vi.fn().mockResolvedValue({ events: [], next_cursor: null }),
      getTags: vi.fn().mockResolvedValue({ tags: [], next_cursor: null }),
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

describe('TagsView states', () => {
  const tag = {
    id: 'tag-1',
    sensor_id: null,
    label: '騒音を感じた',
    note: 'テレビの音',
    started_at: '2026-12-27T10:00:00Z',
    ended_at: '2026-12-27T10:05:00Z',
    created_at: '2026-12-27T10:06:00Z',
    updated_at: '2026-12-27T10:06:00Z',
  }

  it('lists tags with the subjective disclaimer and creates a tag', async () => {
    const createTag = vi.fn().mockResolvedValue({ version: 1, tag })
    const api = {
      getTags: vi.fn().mockResolvedValue({ tags: [tag], next_cursor: null }),
      createTag,
    } as unknown as ApiClient
    const wrapper = mount(TagsView, {
      props: { api, filters, sensors: [], timezone: 'Asia/Tokyo' },
    })
    expect(wrapper.text()).toContain('タグを読み込み中')
    await flushPromises()
    expect(wrapper.text()).toContain('騒音を感じた')
    expect(wrapper.text()).toContain('dB SPL / dBA の測定値ではなく')
    expect(wrapper.text()).toContain('すべての端末')

    await wrapper.get('#tag-label').setValue('夜間の話し声')
    await wrapper.get('#tag-note').setValue('隣室から')
    await wrapper.get('#tag-started').setValue('2026-12-27T19:00')
    await wrapper.get('form').trigger('submit')
    await flushPromises()
    expect(createTag).toHaveBeenCalledTimes(1)
    const payload = createTag.mock.calls[0][0]
    expect(payload.label).toBe('夜間の話し声')
    expect(payload.note).toBe('隣室から')
    expect(payload.started_at).toBe('2026-12-27T10:00:00.000Z')
    expect(payload.ended_at).toBeNull()
    expect(payload.sensor_id).toBeNull()
    expect(wrapper.text()).toContain('タグを保存しました')
  })

  it('validates the label and shows empty and unauthorized states', async () => {
    const api = {
      getTags: vi.fn().mockResolvedValue({ tags: [], next_cursor: null }),
      createTag: vi.fn(),
    } as unknown as ApiClient
    const wrapper = mount(TagsView, {
      props: { api, filters, sensors: [], timezone: 'Asia/Tokyo' },
    })
    await flushPromises()
    expect(wrapper.text()).toContain('この条件に一致するタグはありません')
    await wrapper.get('form').trigger('submit')
    expect(wrapper.text()).toContain('ラベルを入力してください')
    expect(api.createTag).not.toHaveBeenCalled()

    const unauthorized = {
      getTags: vi.fn().mockRejectedValue(new ApiError(401, 'invalid', '管理者トークンが無効')),
    } as unknown as ApiClient
    const second = mount(TagsView, {
      props: { api: unauthorized, filters, sensors: [], timezone: 'Asia/Tokyo' },
    })
    await flushPromises()
    expect(second.emitted('unauthorized')).toBeTruthy()
  })

  it('requires a second press before deleting a tag', async () => {
    const deleteTag = vi.fn().mockResolvedValue({ version: 1, deleted: true, id: tag.id })
    const api = {
      getTags: vi.fn().mockResolvedValue({ tags: [tag], next_cursor: null }),
      deleteTag,
    } as unknown as ApiClient
    const wrapper = mount(TagsView, {
      props: { api, filters, sensors: [], timezone: 'Asia/Tokyo' },
    })
    await flushPromises()
    const deleteButton = wrapper.findAll('button').find((button) => button.text() === '削除')
    expect(deleteButton).toBeDefined()
    await deleteButton!.trigger('click')
    expect(deleteTag).not.toHaveBeenCalled()
    expect(wrapper.text()).toContain('もう一度押して削除')
    await wrapper.findAll('button').find((button) => button.text() === 'もう一度押して削除')!.trigger('click')
    await flushPromises()
    expect(deleteTag).toHaveBeenCalledWith(tag.id)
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
