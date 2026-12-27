<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import type { ApiClient } from '../api'
import { ApiError } from '../api'
import { buildFilterParams, queryTargets, type Filters } from '../filters'
import type { SensorEvent, SensorInfo } from '../types'
import { classLabel, qualityLabel } from '../labels'
import { formatDateTime, formatDbfs, formatDuration, parseUtcMs } from '../time'

const props = defineProps<{
  api: ApiClient
  filters: Filters
  sensors: SensorInfo[]
  timezone: string
}>()

const emit = defineEmits<{
  (event: 'unauthorized'): void
}>()

const PAGE_SIZE = 100

interface SensorCursor {
  sensorId: string | null
  cursor: string | null
}

interface LoadedPage {
  key: string
  events: SensorEvent[]
  nextCursors: SensorCursor[]
}

const loading = ref(true)
const error = ref('')
const loaded = ref(false)
const pages = ref<LoadedPage[]>([])
const pageIndex = ref(0)

const currentPage = computed<LoadedPage | null>(() => pages.value[pageIndex.value] ?? null)
const events = computed<SensorEvent[]>(() => currentPage.value?.events ?? [])
const hasNext = computed(() => (currentPage.value?.nextCursors.length ?? 0) > 0)
const hasPrev = computed(() => pageIndex.value > 0)

const filterKey = computed(
  () => `${props.filters.from ?? ''}|${props.filters.to ?? ''}|${props.filters.sensorIds.join(',')}`,
)

const sensorLabel = (sensorId: string): string => {
  const sensor = props.sensors.find((item) => item.sensor_id === sensorId)
  if (!sensor) return sensorId
  return `${sensor.room}（${sensor.display_name}）`
}

function durationText(event: SensorEvent): string {
  if (!event.ended_at) return '継続中 / 終了時刻なし'
  const duration = parseUtcMs(event.ended_at) - parseUtcMs(event.started_at)
  return formatDuration(duration)
}

async function fetchPage(cursors: SensorCursor[]): Promise<LoadedPage> {
  const targets = cursors.length > 0 ? cursors : queryTargets(props.filters).map((sensorId) => ({ sensorId, cursor: null }))
  const collectedEvents: SensorEvent[] = []
  const nextCursors: SensorCursor[] = []
  for (const target of targets) {
    const params = buildFilterParams(props.filters, {
      sensorId: target.sensorId,
      limit: PAGE_SIZE,
      cursor: target.cursor,
    })
    const response = await props.api.getEvents(params)
    collectedEvents.push(...response.events)
    if (response.next_cursor) {
      nextCursors.push({ sensorId: target.sensorId, cursor: response.next_cursor })
    }
  }
  collectedEvents.sort((a, b) => parseUtcMs(b.started_at) - parseUtcMs(a.started_at))
  return { key: `${filterKey.value}|${cursors.map((item) => `${item.sensorId ?? '*'}:${item.cursor ?? ''}`).join(';')}`, events: collectedEvents, nextCursors }
}

async function loadFirstPage(): Promise<void> {
  loading.value = true
  error.value = ''
  try {
    const first = await fetchPage([])
    pages.value = [first]
    pageIndex.value = 0
    loaded.value = true
  } catch (caught) {
    if (caught instanceof ApiError && caught.isUnauthorized) {
      emit('unauthorized')
      return
    }
    error.value = caught instanceof Error ? caught.message : String(caught)
  } finally {
    loading.value = false
  }
}

async function loadNext(): Promise<void> {
  const page = currentPage.value
  if (!page || page.nextCursors.length === 0) return
  loading.value = true
  error.value = ''
  try {
    const next = await fetchPage(page.nextCursors)
    pages.value = [...pages.value, next]
    pageIndex.value = pages.value.length - 1
  } catch (caught) {
    if (caught instanceof ApiError && caught.isUnauthorized) {
      emit('unauthorized')
      return
    }
    error.value = caught instanceof Error ? caught.message : String(caught)
  } finally {
    loading.value = false
  }
}

function loadPrev(): void {
  if (pageIndex.value > 0) pageIndex.value -= 1
}

function reload(): void {
  void loadFirstPage()
}

const rangeSummary = computed(() => {
  const from = props.filters.from ? formatDateTime(props.filters.from, props.timezone) : '制限なし'
  const to = props.filters.to ? formatDateTime(props.filters.to, props.timezone) : '制限なし'
  return `${from} 〜 ${to}`
})

watch(
  () => props.filters.from,
  () => {
    void loadFirstPage()
  },
)
watch(
  () => props.filters.to,
  () => {
    void loadFirstPage()
  },
)
watch(
  () => props.filters.sensorIds.join(','),
  () => {
    void loadFirstPage()
  },
)

onMounted(loadFirstPage)

defineExpose({ reload })
</script>

<template>
  <section aria-labelledby="events-title">
    <div class="section-head">
      <h2 id="events-title">Events</h2>
      <div class="btn-row">
        <span class="small muted">期間: {{ rangeSummary }}（{{ timezone }}）</span>
        <button class="btn" type="button" :disabled="loading" @click="reload">再読込</button>
      </div>
    </div>

    <div v-if="error" class="status status-error" role="alert" style="margin-bottom: 12px">
      {{ error }} <button class="btn" type="button" style="margin-left: 8px" @click="reload">再試行</button>
    </div>

    <div v-if="loading" class="panel" aria-busy="true">
      <div class="skeleton skeleton-row" v-for="index in 4" :key="index"></div>
      <span class="small muted">イベントを読み込み中…</span>
    </div>

    <div v-else-if="loaded && events.length === 0" class="empty-state">
      <strong>この条件に一致するイベントはありません</strong>
      突発音が検出されない期間、または端末が送信していない期間が考えられます。
      未検出と「静かだったこと」は区別できないため、タイムラインの欠測も確認してください。
    </div>

    <template v-else-if="loaded">
      <div class="table-wrap panel" style="padding: 0">
        <table class="data">
          <thead>
            <tr>
              <th>開始（{{ timezone }}）</th>
              <th>端末</th>
              <th class="num">ピーク</th>
              <th class="num">閾値</th>
              <th>継続時間</th>
              <th>品質</th>
              <th>候補分類</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="event in events" :key="`${event.sensor_id}:${event.id}`">
              <td data-label="開始">
                <span class="mono">{{ formatDateTime(event.started_at, timezone) }}</span>
                <div v-if="event.ended_at" class="small muted">
                  終了: <span class="mono">{{ formatDateTime(event.ended_at, timezone) }}</span>
                </div>
              </td>
              <td data-label="端末">
                <div>{{ sensorLabel(event.sensor_id) }}</div>
                <div class="mono small muted">{{ event.sensor_id }}</div>
              </td>
              <td data-label="ピーク" class="num">{{ formatDbfs(event.peak_dbfs) }}</td>
              <td data-label="閾値" class="num">{{ formatDbfs(event.threshold_dbfs) }}</td>
              <td data-label="継続時間" class="small">{{ durationText(event) }}</td>
              <td data-label="品質">
                <div class="chips">
                  <span
                    v-for="flag in event.quality_flags"
                    :key="flag"
                    class="chip chip-neutral"
                  >
                    {{ qualityLabel(flag) }}
                  </span>
                  <span v-if="event.quality_flags.length === 0" class="muted small">—</span>
                </div>
              </td>
              <td data-label="候補分類" class="small">
                {{ classLabel(event.class_label) }}
                <span v-if="event.confidence !== undefined" class="muted">
                  / 信頼度 {{ (event.confidence * 100).toFixed(0) }}%
                </span>
              </td>
            </tr>
          </tbody>
        </table>
      </div>
      <div class="table-foot">
        <span>ページ {{ pageIndex + 1 }} / {{ events.length }} 件表示（最大 {{ PAGE_SIZE }} 件/端末）</span>
        <div class="btn-row">
          <button class="btn" type="button" :disabled="!hasPrev || loading" @click="loadPrev">前へ</button>
          <button class="btn" type="button" :disabled="!hasNext || loading" @click="loadNext">次へ</button>
        </div>
      </div>
    </template>
    <p class="note">
      警告は騒音の検出を示すもので、違反や法的な証明を意味しません。値は dBFS（未校正）です。
    </p>
  </section>
</template>
