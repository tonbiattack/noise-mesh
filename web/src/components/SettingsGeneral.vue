<script setup lang="ts">
import { onMounted, ref, watch } from 'vue'
import type { ApiClient } from '../api'
import { ApiError } from '../api'
import type { AdminSettings } from '../types'

const props = defineProps<{
  api: ApiClient
  timezone: string
}>()

const emit = defineEmits<{
  (event: 'unauthorized'): void
  (event: 'settings-updated', settings: AdminSettings): void
}>()

const current = ref<AdminSettings | null>(null)
const timezoneInput = ref('')
const measurementsDays = ref<number | null>(null)
const eventsDays = ref<number | null>(null)
const loading = ref(true)
const saving = ref(false)
const error = ref('')
const saved = ref('')

async function load(): Promise<void> {
  loading.value = true
  error.value = ''
  try {
    const response = await props.api.getSettings()
    current.value = response.settings
    timezoneInput.value = response.settings.timezone
    measurementsDays.value = response.settings.retention_measurements_days
    eventsDays.value = response.settings.retention_events_days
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

function validate(): string | null {
  const zone = timezoneInput.value.trim()
  if (!zone) return 'タイムゾーンを入力してください（IANA 名、例: Asia/Tokyo）。'
  try {
    new Intl.DateTimeFormat('en-US', { timeZone: zone })
  } catch {
    return `IANA タイムゾーンとして認識できません: ${zone}`
  }
  for (const [name, value] of [
    ['計測値の保持日数', measurementsDays.value],
    ['イベントの保持日数', eventsDays.value],
  ] as Array<[string, number | null]>) {
    if (value === null || !Number.isInteger(value) || value < 1 || value > 3650) {
      return `${name}は 1〜3650 の整数で入力してください。`
    }
  }
  return null
}

async function save(): Promise<void> {
  saved.value = ''
  error.value = validate() ?? ''
  if (error.value) return
  saving.value = true
  try {
    const response = await props.api.updateSettings({
      timezone: timezoneInput.value.trim(),
      retention_measurements_days: measurementsDays.value as number,
      retention_events_days: eventsDays.value as number,
    })
    current.value = response.settings
    timezoneInput.value = response.settings.timezone
    measurementsDays.value = response.settings.retention_measurements_days
    eventsDays.value = response.settings.retention_events_days
    saved.value = '設定を保存しました。'
    emit('settings-updated', response.settings)
  } catch (caught) {
    if (caught instanceof ApiError && caught.isUnauthorized) {
      emit('unauthorized')
      return
    }
    error.value = caught instanceof Error ? caught.message : String(caught)
  } finally {
    saving.value = false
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
  <section class="panel" aria-labelledby="general-settings-title">
    <h3 id="general-settings-title">保持期間とタイムゾーン</h3>
    <p class="hint">
      保存は UTC、表示だけをここで設定したタイムゾーンで行います。保持日数を変えると、次回の定期クリーンアップまたは
      「今すぐ削除」で古い記録が消えます。
    </p>

    <div v-if="error" class="status status-error" role="alert" style="margin-top: 10px">
      {{ error }}
    </div>
    <div v-if="saved" class="status status-ok" role="status" style="margin-top: 10px">{{ saved }}</div>

    <div v-if="loading" class="panel" style="margin-top: 10px" aria-busy="true">
      <div class="skeleton skeleton-row"></div>
      <span class="small muted">設定を読み込み中…</span>
    </div>
    <form v-else class="row" style="margin-top: 12px" novalidate @submit.prevent="save">
      <div class="field">
        <label for="setting-timezone">表示タイムゾーン（IANA）</label>
        <input id="setting-timezone" v-model="timezoneInput" type="text" placeholder="Asia/Tokyo" />
      </div>
      <div class="field">
        <label for="setting-measurements">計測値の保持日数（1〜3650）</label>
        <input
          id="setting-measurements"
          v-model.number="measurementsDays"
          type="number"
          min="1"
          max="3650"
          step="1"
        />
      </div>
      <div class="field">
        <label for="setting-events">イベントの保持日数（1〜3650）</label>
        <input id="setting-events" v-model.number="eventsDays" type="number" min="1" max="3650" step="1" />
      </div>
      <div class="btn-row">
        <button class="btn btn-primary" type="submit" :disabled="saving">
          {{ saving ? '保存中…' : '設定を保存' }}
        </button>
        <button class="btn" type="button" :disabled="saving" @click="load">再読込</button>
      </div>
    </form>
    <p class="note">
      現在の表示タイムゾーン: <span class="mono">{{ current?.timezone ?? timezone }}</span>
      / 計測 {{ current?.retention_measurements_days ?? '—' }} 日、イベント
      {{ current?.retention_events_days ?? '—' }} 日
    </p>
  </section>
</template>
