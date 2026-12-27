<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import type { ApiClient } from '../api'
import { ApiError } from '../api'
import type { Filters } from '../filters'
import { collectEvents, collectMeasurements, collectTags } from '../queries'
import type { SensorInfo } from '../types'
import { buildLane, buildTimelineWindow, type TimelineLane } from '../timeline'
import { formatDateTime, nowUtcIso } from '../time'
import SensorLane from './SensorLane.vue'

const props = defineProps<{
  api: ApiClient
  filters: Filters
  sensors: SensorInfo[]
  timezone: string
}>()

const emit = defineEmits<{
  (event: 'unauthorized'): void
}>()

const loading = ref(true)
const error = ref('')
const loaded = ref(false)
const truncated = ref(false)
const lanes = ref<TimelineLane[]>([])
const windowFrom = ref('')
const windowTo = ref('')
const derivedWindow = ref(false)

const sensorName = (sensorId: string): string => {
  if (sensorId === '') return 'すべての端末'
  const sensor = props.sensors.find((item) => item.sensor_id === sensorId)
  if (!sensor) return sensorId
  return `${sensor.room}（${sensor.display_name}）`
}

async function load(): Promise<void> {
  loading.value = true
  error.value = ''
  try {
    const [measurements, events, tags] = await Promise.all([
      collectMeasurements(props.api, props.filters),
      collectEvents(props.api, props.filters),
      collectTags(props.api, props.filters),
    ])
    truncated.value = measurements.truncated || events.truncated || tags.truncated
    const nowMs = Date.parse(nowUtcIso())
    const timeWindow = buildTimelineWindow(
      props.filters.from,
      props.filters.to,
      measurements.items,
      events.items,
      nowMs,
      tags.items,
    )
    windowFrom.value = new Date(timeWindow.fromMs).toISOString()
    windowTo.value = new Date(timeWindow.toMs).toISOString()
    derivedWindow.value = timeWindow.derived

    const presentIds = new Set<string>()
    for (const item of measurements.items) presentIds.add(item.sensor_id)
    for (const item of events.items) presentIds.add(item.sensor_id)
    for (const item of tags.items) {
      if (item.sensor_id) presentIds.add(item.sensor_id)
    }
    let targetIds =
      props.filters.sensorIds.length > 0
        ? [...new Set(props.filters.sensorIds)]
        : [...presentIds].sort()
    if (targetIds.length === 0 && tags.items.length > 0) {
      targetIds = ['']
    }

    lanes.value = targetIds.map((sensorId) =>
      buildLane(sensorId, measurements.items, events.items, timeWindow, undefined, tags.items),
    )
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

const hasData = computed(() =>
  lanes.value.some(
    (lane) => lane.points.length > 0 || lane.events.length > 0 || lane.tags.length > 0,
  ),
)

const windowMs = computed(() => ({
  fromMs: Date.parse(windowFrom.value),
  toMs: Date.parse(windowTo.value),
  derived: derivedWindow.value,
}))

function reload(): void {
  void load()
}

watch(
  () => [props.filters.from, props.filters.to, props.filters.sensorIds.join(',')],
  () => {
    void load()
  },
)

onMounted(load)

defineExpose({ reload })
</script>

<template>
  <section aria-labelledby="timeline-title">
    <div class="section-head">
      <h2 id="timeline-title">Timeline</h2>
      <div class="btn-row">
        <span v-if="loaded" class="small muted">
          表示期間: {{ formatDateTime(windowFrom, timezone) }} 〜 {{ formatDateTime(windowTo, timezone) }}
          （{{ timezone }}<template v-if="derivedWindow">、データから自動設定</template>）
        </span>
        <button class="btn" type="button" :disabled="loading" @click="reload">再読込</button>
      </div>
    </div>

    <div v-if="error" class="status status-error" role="alert">
      {{ error }} <button class="btn" type="button" style="margin-left: 8px" @click="reload">再試行</button>
    </div>
    <p v-if="truncated" class="status status-warn" role="status">
      データが多く一部のページのみ表示しています。期間を絞り込んでください。
    </p>

    <div v-if="loading" class="panel" aria-busy="true">
      <div class="skeleton" style="height: 120px"></div>
      <span class="small muted">計測値を読み込み中…</span>
    </div>

    <div v-else-if="loaded && lanes.length === 0" class="empty-state">
      <strong>表示できる端末がありません</strong>
      期間内に計測値・イベント・タグがある端末がまだありません。端末の接続と送信を確認してください。
    </div>

    <div v-else-if="loaded && !hasData" class="empty-state">
      <strong>この条件に一致する計測値・イベント・タグはありません</strong>
      期間を広げるか、端末の選択を外してください。
    </div>

    <div v-else-if="loaded" class="timeline-lanes">
      <SensorLane
        v-for="lane in lanes"
        :key="lane.sensorId"
        :lane="lane"
        :window="windowMs"
        :sensor-name="sensorName(lane.sensorId)"
        :timezone="timezone"
      />
      <p class="note">
        各端末の系列は別レーンに描画され、系列を混在させません。時間軸は共通で、UTC 保存の時刻を
        {{ timezone }} で表示しています。値は dBFS（未校正の相対値）です。手動タグは主観的な記録であり、
        測定値や発生源の特定ではありません。
      </p>
    </div>
  </section>
</template>
