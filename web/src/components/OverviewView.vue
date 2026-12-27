<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import type { ApiClient } from '../api'
import { ApiError } from '../api'
import type { SummaryResponse } from '../types'
import SensorTable from './SensorTable.vue'

const props = defineProps<{
  api: ApiClient
  timezone: string
  reloadKey: number
}>()

const emit = defineEmits<{
  (event: 'unauthorized'): void
}>()

const summary = ref<SummaryResponse | null>(null)
const loading = ref(true)
const error = ref('')

async function load(): Promise<void> {
  loading.value = true
  error.value = ''
  try {
    summary.value = await props.api.getSummary()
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

const onlineCount = computed(() => {
  if (!summary.value) return 0
  return summary.value.sensors.filter((sensor) => !sensor.revoked_at && sensor.status === 'online').length
})

const totalCount = computed(() => summary.value?.sensors.length ?? 0)

watch(
  () => props.reloadKey,
  () => {
    void load()
  },
)

onMounted(load)

defineExpose({ reload: load })
</script>

<template>
  <section aria-labelledby="overview-title">
    <div class="section-head">
      <h2 id="overview-title">Overview</h2>
      <div class="btn-row">
        <span v-if="summary" class="small muted">
          {{ onlineCount }} / {{ totalCount }} 台オンライン
        </span>
        <button class="btn" type="button" :disabled="loading" @click="load">更新</button>
      </div>
    </div>

    <div v-if="error" class="status status-error" role="alert" style="margin-bottom: 12px">
      {{ error }} <button class="btn" type="button" style="margin-left: 8px" @click="load">再試行</button>
    </div>

    <div v-if="loading" class="panel" aria-busy="true">
      <div class="skeleton skeleton-row" v-for="index in 3" :key="index"></div>
      <span class="small muted">読み込み中…</span>
    </div>
    <SensorTable
      v-else-if="summary"
      :sensors="summary.sensors"
      :server-time="summary.server_time"
      :timezone="timezone"
    />
    <p class="note">
      値はすべて dBFS（未校正の相対デジタルレベル）です。dB SPL / dBA ではなく、音源や人物の特定には使えません。
      「オンライン」は最終受信から 3 分以内を示します。
    </p>
  </section>
</template>
