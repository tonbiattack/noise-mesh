<script setup lang="ts">
import { onMounted, ref, watch } from 'vue'
import type { ApiClient } from '../api'
import { ApiError } from '../api'
import type { SensorInfo, Thresholds } from '../types'
import { formatDateTime } from '../time'

const props = defineProps<{
  api: ApiClient
  timezone: string
}>()

const emit = defineEmits<{
  (event: 'unauthorized'): void
  (event: 'sensors-changed'): void
}>()

interface ThresholdDraft {
  sensorId: string
  name: string
  start_dbfs: number | null
  end_dbfs: number | null
  start_hold_ms: number | null
  end_hold_ms: number | null
  merge_gap_ms: number | null
  cooldown_ms: number | null
  dirty: boolean
  saving: boolean
  saved: string
  error: string
}

const sensors = ref<SensorInfo[]>([])
const drafts = ref<Record<string, ThresholdDraft>>({})
const loading = ref(true)
const error = ref('')
const pendingRevoke = ref<string | null>(null)
const working = ref(false)
const message = ref('')

function toDraft(sensor: SensorInfo): ThresholdDraft {
  const current = drafts.value[sensor.sensor_id]
  return {
    sensorId: sensor.sensor_id,
    name: `${sensor.room}（${sensor.display_name}）`,
    start_dbfs: current && current.dirty ? current.start_dbfs : sensor.thresholds.start_dbfs,
    end_dbfs: current && current.dirty ? current.end_dbfs : sensor.thresholds.end_dbfs,
    start_hold_ms: current && current.dirty ? current.start_hold_ms : sensor.thresholds.start_hold_ms,
    end_hold_ms: current && current.dirty ? current.end_hold_ms : sensor.thresholds.end_hold_ms,
    merge_gap_ms: current && current.dirty ? current.merge_gap_ms : sensor.thresholds.merge_gap_ms,
    cooldown_ms: current && current.dirty ? current.cooldown_ms : sensor.thresholds.cooldown_ms,
    dirty: current?.dirty ?? false,
    saving: false,
    saved: '',
    error: '',
  }
}

async function load(): Promise<void> {
  loading.value = true
  error.value = ''
  try {
    const response = await props.api.getSensors()
    sensors.value = response.sensors
    const next: Record<string, ThresholdDraft> = {}
    for (const sensor of response.sensors) next[sensor.sensor_id] = toDraft(sensor)
    drafts.value = next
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

function isRevoked(sensor: SensorInfo): boolean {
  return sensor.revoked_at !== null
}

function markDirty(sensorId: string): void {
  const draft = drafts.value[sensorId]
  if (draft) {
    draft.dirty = true
    draft.saved = ''
    draft.error = ''
  }
}

const NUMERIC_FIELDS = [
  ['start_dbfs', '開始閾値 (-160〜0 dBFS)', 0.01],
  ['end_dbfs', '終了閾値 (-160〜0 dBFS)', 0.01],
  ['start_hold_ms', '開始の継続 (0〜60000 ms)', 1],
  ['end_hold_ms', '終了の継続 (0〜600000 ms)', 1],
  ['merge_gap_ms', '結合の間隔 (0〜600000 ms)', 1],
  ['cooldown_ms', 'クールダウン (0〜600000 ms)', 1],
] as const

const INTEGER_FIELDS = new Set(['start_hold_ms', 'end_hold_ms', 'merge_gap_ms', 'cooldown_ms'])

function validateDraft(draft: ThresholdDraft): string | null {
  const values: Record<string, number | null> = {
    start_dbfs: draft.start_dbfs,
    end_dbfs: draft.end_dbfs,
    start_hold_ms: draft.start_hold_ms,
    end_hold_ms: draft.end_hold_ms,
    merge_gap_ms: draft.merge_gap_ms,
    cooldown_ms: draft.cooldown_ms,
  }
  for (const [key, label] of NUMERIC_FIELDS) {
    const value = values[key]
    if (value === null || !Number.isFinite(value)) return `${label} を数値で入力してください。`
    if (INTEGER_FIELDS.has(key) && !Number.isInteger(value)) {
      return `${label} は整数で入力してください。`
    }
  }
  if ((draft.start_dbfs as number) < -160 || (draft.start_dbfs as number) > 0) {
    return '開始閾値は -160〜0 dBFS の範囲で入力してください。'
  }
  if ((draft.end_dbfs as number) < -160 || (draft.end_dbfs as number) > 0) {
    return '終了閾値は -160〜0 dBFS の範囲で入力してください。'
  }
  if ((draft.end_dbfs as number) > (draft.start_dbfs as number)) {
    return '終了閾値は開始閾値以下にしてください。'
  }
  if ((draft.start_hold_ms as number) < 0 || (draft.start_hold_ms as number) > 60000) {
    return '開始の継続は 0〜60000 ms で入力してください。'
  }
  for (const key of ['end_hold_ms', 'merge_gap_ms', 'cooldown_ms'] as const) {
    const value = draft[key] as number
    if (value < 0 || value > 600000) {
      return `${NUMERIC_FIELDS.find(([field]) => field === key)?.[1] ?? key} は 0〜600000 ms で入力してください。`
    }
  }
  return null
}

async function saveThresholds(sensorId: string): Promise<void> {
  const draft = drafts.value[sensorId]
  if (!draft) return
  draft.error = validateDraft(draft) ?? ''
  draft.saved = ''
  if (draft.error) return
  draft.saving = true
  const payload: Thresholds = {
    start_dbfs: draft.start_dbfs as number,
    end_dbfs: draft.end_dbfs as number,
    start_hold_ms: draft.start_hold_ms as number,
    end_hold_ms: draft.end_hold_ms as number,
    merge_gap_ms: draft.merge_gap_ms as number,
    cooldown_ms: draft.cooldown_ms as number,
  }
  try {
    const response = await props.api.updateSensorThresholds(sensorId, payload)
    const sensor = sensors.value.find((item) => item.sensor_id === sensorId)
    if (sensor) sensor.thresholds = response.thresholds
    draft.dirty = false
    draft.saved = '閾値を保存しました。'
  } catch (caught) {
    if (caught instanceof ApiError && caught.isUnauthorized) {
      emit('unauthorized')
      return
    }
    draft.error = caught instanceof Error ? caught.message : String(caught)
  } finally {
    draft.saving = false
  }
}

async function revokeSensor(sensorId: string): Promise<void> {
  if (pendingRevoke.value !== sensorId) {
    pendingRevoke.value = sensorId
    return
  }
  pendingRevoke.value = null
  working.value = true
  error.value = ''
  message.value = ''
  try {
    await props.api.revokeSensor(sensorId)
    message.value = `端末 ${sensorId} の認証トークンを失効しました。端末は再登録が必要です。`
    emit('sensors-changed')
    await load()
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

async function cleanup(): Promise<void> {
  working.value = true
  error.value = ''
  message.value = ''
  try {
    const response = await props.api.cleanup()
    message.value = `クリーンアップを実行しました（計測値 ${response.deleted_measurements} 件、イベント ${response.deleted_events} 件を削除）。`
    emit('sensors-changed')
    await load()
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
  () => props.api,
  () => {
    void load()
  },
)

onMounted(load)

defineExpose({ reload: load })
</script>

<template>
  <section class="panel" aria-labelledby="sensors-title">
    <div class="section-head" style="margin-bottom: 8px">
      <h3 id="sensors-title" style="margin: 0">端末・失効・閾値</h3>
      <div class="btn-row">
        <button class="btn" type="button" :disabled="loading || working" @click="load">再読込</button>
      </div>
    </div>
    <p class="hint">
      閾値は端末ごとに dBFS（未校正）で設定します。開始閾値を超え続け、終了閾値を下回るでイベントを区切ります。
      閾値を変更しても、次回取得時に端末へ反映されます。
    </p>

    <div v-if="error" class="status status-error" role="alert" style="margin-top: 10px">{{ error }}</div>
    <div v-if="message" class="status status-ok" role="status" style="margin-top: 10px">{{ message }}</div>

    <div v-if="loading" aria-busy="true">
      <div class="skeleton skeleton-row" v-for="index in 3" :key="index" style="margin-top: 8px"></div>
      <span class="small muted">端末を読み込み中…</span>
    </div>

    <div v-if="!loading && sensors.length === 0" class="empty-state" style="margin-top: 12px">
      <strong>登録された端末がありません</strong>
      上の「端末の登録コード」を発行して Android 端末を登録してください。
    </div>

    <div
      v-for="sensor in sensors"
      :key="sensor.sensor_id"
      class="lane"
      style="margin-top: 12px"
    >
      <div class="lane-head">
        <div class="lane-title">
          <span>{{ sensor.room }}（{{ sensor.display_name }}）</span>
          <span class="mono small muted">{{ sensor.sensor_id }}</span>
        </div>
        <div class="chips">
          <span class="chip" :class="sensor.revoked_at ? 'chip-danger' : sensor.status === 'online' ? 'chip-ok' : 'chip-warn'">
            {{ sensor.revoked_at ? '失効' : sensor.status === 'online' ? 'オンライン' : 'オフライン' }}
          </span>
          <span class="chip chip-neutral">最終受信 {{ formatDateTime(sensor.last_seen_at, timezone) }}</span>
        </div>
      </div>
      <dl class="kv" style="margin: 6px 0 8px">
        <dt>登録日時</dt>
        <dd class="mono">{{ formatDateTime(sensor.paired_at, timezone) }}</dd>
        <dt>アプリ / 端末</dt>
        <dd>{{ sensor.app_version ?? '—' }} / {{ sensor.device_model ?? '—' }}</dd>
        <dt>音源設定</dt>
        <dd v-if="sensor.audio_config" class="mono small">
          {{ sensor.audio_config.source }} / {{ sensor.audio_config.sample_rate_hz }} Hz /
          {{ sensor.audio_config.channel_count }} ch / {{ sensor.audio_config.encoding }} /
          {{ sensor.audio_config.input_processing }}
        </dd>
        <dd v-else class="muted">未報告</dd>
        <dt>失効日時</dt>
        <dd class="mono">{{ formatDateTime(sensor.revoked_at, timezone) }}</dd>
      </dl>

      <form
        v-if="drafts[sensor.sensor_id]"
        class="row"
        novalidate
        @submit.prevent="saveThresholds(sensor.sensor_id)"
      >
        <div
          v-for="[key, label, step] in NUMERIC_FIELDS"
          :key="key"
          class="field"
          style="min-width: 150px"
        >
          <label :for="`${sensor.sensor_id}-${key}`">{{ label }}</label>
          <input
            :id="`${sensor.sensor_id}-${key}`"
            v-model.number="(drafts[sensor.sensor_id] as ThresholdDraft)[key]"
            type="number"
            :step="step"
            :disabled="isRevoked(sensor)"
            @input="markDirty(sensor.sensor_id)"
          />
        </div>
        <div class="btn-row">
          <button
            class="btn btn-primary"
            type="submit"
            :disabled="!drafts[sensor.sensor_id].dirty || drafts[sensor.sensor_id].saving || working"
          >
            {{ drafts[sensor.sensor_id].saving ? '保存中…' : '閾値を保存' }}
          </button>
          <button
            class="btn btn-danger"
            type="button"
            :disabled="working"
            @click="revokeSensor(sensor.sensor_id)"
          >
            {{ pendingRevoke === sensor.sensor_id ? 'もう一度押して失効' : '端末を失効' }}
          </button>
        </div>
      </form>
      <div v-if="drafts[sensor.sensor_id]?.error" class="status status-error" role="alert" style="margin-top: 8px">
        {{ drafts[sensor.sensor_id].error }}
      </div>
      <div v-if="drafts[sensor.sensor_id]?.saved" class="status status-ok" role="status" style="margin-top: 8px">
        {{ drafts[sensor.sensor_id].saved }}
      </div>
    </div>

    <div class="btn-row" style="margin-top: 16px">
      <button class="btn" type="button" :disabled="working || loading" @click="cleanup">
        {{ working ? '処理中…' : '今すぐ保持期限を適用' }}
      </button>
      <span class="small muted">保持期間を過ぎた計測値・イベントを削除します（設定タブの保持日数を使用）。</span>
    </div>
  </section>
</template>
