<script setup lang="ts">
import { ref, watch } from 'vue'
import type { Filters } from '../filters'
import type { SensorInfo } from '../types'
import { localInputToUtc, utcToLocalInput } from '../time'

const props = defineProps<{
  filters: Filters
  sensors: SensorInfo[]
  timezone: string
}>()

const emit = defineEmits<{
  (event: 'update:filters', value: Filters): void
}>()

const fromInput = ref('')
const toInput = ref('')
const rangeError = ref('')

function syncInputs(): void {
  try {
    fromInput.value = utcToLocalInput(props.filters.from, props.timezone)
    toInput.value = utcToLocalInput(props.filters.to, props.timezone)
    rangeError.value = ''
  } catch (error) {
    rangeError.value = error instanceof Error ? error.message : String(error)
  }
}

watch(
  () => [props.filters.from, props.filters.to, props.timezone],
  () => {
    syncInputs()
  },
  { immediate: true },
)

function emitFilters(next: Filters): void {
  emit('update:filters', next)
}

function apply(): void {
  rangeError.value = ''
  let from: string | null = null
  let to: string | null = null
  try {
    if (fromInput.value.trim()) from = localInputToUtc(fromInput.value, props.timezone)
    if (toInput.value.trim()) to = localInputToUtc(toInput.value, props.timezone)
  } catch (error) {
    rangeError.value = error instanceof Error ? error.message : String(error)
    return
  }
  if (from && to && Date.parse(from) >= Date.parse(to)) {
    rangeError.value = '開始時刻は終了時刻より前にしてください。'
    return
  }
  emitFilters({ from, to, sensorIds: [...props.filters.sensorIds] })
}

function clearRange(): void {
  rangeError.value = ''
  emitFilters({ from: null, to: null, sensorIds: [...props.filters.sensorIds] })
}

function toggleSensor(sensorId: string, checked: boolean): void {
  const next = new Set(props.filters.sensorIds)
  if (checked) next.add(sensorId)
  else next.delete(sensorId)
  emitFilters({ from: props.filters.from, to: props.filters.to, sensorIds: [...next] })
}
</script>

<template>
  <form class="filter-bar" novalidate @submit.prevent="apply">
    <div class="row">
      <div class="field">
        <label for="filter-from">開始（{{ timezone }}）</label>
        <input id="filter-from" v-model="fromInput" type="datetime-local" step="1" />
      </div>
      <div class="field">
        <label for="filter-to">終了（{{ timezone }}、この時刻は含まない）</label>
        <input id="filter-to" v-model="toInput" type="datetime-local" step="1" />
      </div>
      <div class="btn-row">
        <button class="btn btn-primary" type="submit">絞り込む</button>
        <button class="btn" type="button" @click="clearRange">期間を解除</button>
      </div>
    </div>
    <div class="field" style="margin-top: 10px">
      <span class="label">端末（未選択ならすべて）</span>
      <div class="sensor-picks" role="group" aria-label="対象端末">
        <label v-for="sensor in sensors" :key="sensor.sensor_id">
          <input
            type="checkbox"
            :checked="filters.sensorIds.includes(sensor.sensor_id)"
            :value="sensor.sensor_id"
            @change="toggleSensor(sensor.sensor_id, ($event.target as HTMLInputElement).checked)"
          />
          <span>{{ sensor.display_name || sensor.room }}</span>
          <span class="mono small muted">{{ sensor.sensor_id }}</span>
        </label>
        <span v-if="sensors.length === 0" class="small muted">端末がまだ登録されていません。</span>
      </div>
    </div>
    <p v-if="rangeError" class="status status-error" role="alert" style="margin-top: 8px">
      {{ rangeError }}
    </p>
    <p class="note">
      入力時刻は {{ timezone }} の壁時計として解釈し、API には UTC の半開区間 [from, to) で送ります。
      この条件はタイムライン・イベント・CSV で共通です。
    </p>
  </form>
</template>
