<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import type { ApiClient } from '../api'
import { ApiError } from '../api'
import { exportSensorTargets, buildExportParams } from '../queries'
import type { Filters } from '../filters'
import type { SensorInfo } from '../types'
import { formatDateTime, nowUtcIso } from '../time'

interface CsvDownload {
  url: string
  name: string
  rows: number
  text: string
}

const props = defineProps<{
  api: ApiClient
  filters: Filters
  sensors: SensorInfo[]
  timezone: string
}>()

const emit = defineEmits<{
  (event: 'unauthorized'): void
}>()

const working = ref(false)
const error = ref('')
const done = ref('')
const downloads = ref<CsvDownload[]>([])

const sensorLabels = computed(() => {
  if (props.filters.sensorIds.length === 0) return 'すべての端末'
  return props.filters.sensorIds
    .map((id) => {
      const sensor = props.sensors.find((item) => item.sensor_id === id)
      return sensor ? `${sensor.room}（${sensor.display_name} / ${id}）` : id
    })
    .join('、')
})

const rangeLabels = computed(() => ({
  from: props.filters.from ? formatDateTime(props.filters.from, props.timezone) : '制限なし',
  to: props.filters.to ? formatDateTime(props.filters.to, props.timezone) : '制限なし',
}))

const preview = computed(() => {
  const first = downloads.value[0]
  if (!first) return ''
  const lines = first.text.split(/\r?\n/).filter((line) => line.trim().length > 0)
  return lines.slice(0, 6).join('\n')
})

const totalRows = computed(() => downloads.value.reduce((sum, item) => sum + item.rows, 0))

function releaseAll(): void {
  for (const item of downloads.value) URL.revokeObjectURL(item.url)
  downloads.value = []
}

async function generate(): Promise<void> {
  working.value = true
  error.value = ''
  done.value = ''
  const stamp = nowUtcIso().replace(/[:.]/g, '-')
  try {
    const targets = exportSensorTargets(props.filters)
    const next: CsvDownload[] = []
    try {
      for (const sensorId of targets) {
        const csv = await props.api.getExportCsv(buildExportParams(props.filters, sensorId))
        const lines = csv.split(/\r?\n/).filter((line) => line.trim().length > 0)
        next.push({
          url: URL.createObjectURL(new Blob([csv], { type: 'text/csv;charset=utf-8' })),
          name: `noise-mesh-export-${sensorId ?? 'all'}-${stamp}.csv`,
          rows: Math.max(0, lines.length - 1),
          text: csv,
        })
      }
    } catch (inner) {
      for (const item of next) URL.revokeObjectURL(item.url)
      throw inner
    }
    releaseAll()
    downloads.value = next
    done.value = `CSV を生成しました（${next.length} ファイル、合計データ行 ${totalRows.value} 行）。下のリンクから保存できます。`
  } catch (caught) {
    if (caught instanceof ApiError && caught.isUnauthorized) {
      emit('unauthorized')
      return
    }
    error.value = caught instanceof Error ? caught.message : String(caught)
  } finally {
    working.value = false
  }
}

watch(
  () => [props.filters.from, props.filters.to, props.filters.sensorIds.join(',')],
  () => {
    done.value = ''
    error.value = ''
    releaseAll()
  },
)

onBeforeUnmount(releaseAll)
</script>

<template>
  <section aria-labelledby="export-title">
    <div class="section-head">
      <h2 id="export-title">Export</h2>
    </div>
    <div class="panel">
      <h3>CSV 出力の条件</h3>
      <p class="hint">
        タイムライン・イベントと同じ絞り込み条件で出力します。画面上で条件を変更したら、ここで再生成してください。
      </p>
      <dl class="kv" style="margin: 12px 0">
        <dt>期間（{{ timezone }}）</dt>
        <dd>{{ rangeLabels.from }} 〜 {{ rangeLabels.to }}</dd>
        <dt>期間（API / UTC）</dt>
        <dd class="mono small">{{ filters.from ?? '制限なし' }} 〜 {{ filters.to ?? '制限なし' }}</dd>
        <dt>端末</dt>
        <dd>{{ sensorLabels }}</dd>
        <dt>列</dt>
        <dd class="mono small">
          record_type, sensor_id, session_id, seq, id, captured_at, started_at, ended_at, duration_ms,
          rms_dbfs, peak_dbfs, threshold_dbfs, quality_flags, unit
        </dd>
        <dt>単位</dt>
        <dd class="small">dBFS（未校正の相対デジタルレベル。dB SPL / dBA ではありません）</dd>
      </dl>
      <div class="btn-row">
        <button class="btn btn-primary" type="button" :disabled="working" @click="generate">
          {{ working ? '生成中…' : 'CSV を生成' }}
        </button>
      </div>
      <div v-if="error" class="status status-error" role="alert" style="margin-top: 10px">{{ error }}</div>
      <div v-if="done" class="status status-ok" role="status" style="margin-top: 10px">{{ done }}</div>
      <ul v-if="downloads.length > 0" class="download-list">
        <li v-for="item in downloads" :key="item.name">
          <a class="btn" :href="item.url" :download="item.name">{{ item.name }}</a>
          <span class="small muted">{{ item.rows }} 行</span>
        </li>
      </ul>
    </div>

    <div v-if="preview" class="panel">
      <h3>プレビュー（{{ downloads[0]?.name }} の先頭行）</h3>
      <pre class="mono small" style="overflow-x: auto; margin: 0; white-space: pre">{{ preview }}</pre>
      <p class="note">
        CSV は UTF-8 で、日時は UTC（ISO 8601）のまま出力されます。セル先頭が = + - @ の文字列には
        単一引用符を付けて数式インジェクションを防ぎます（負の数値はそのまま）。
      </p>
    </div>
    <p class="note">
      出力には計測値とイベントが含まれ、生音声・トークン・位置情報は含まれません。値は未校正の dBFS です。
    </p>
  </section>
</template>
