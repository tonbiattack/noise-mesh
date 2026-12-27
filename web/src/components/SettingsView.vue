<script setup lang="ts">
import { onMounted, ref, watch } from 'vue'
import type { ApiClient } from '../api'
import { ApiError } from '../api'
import type { AdminSettings } from '../types'
import SettingsGeneral from './SettingsGeneral.vue'
import SettingsPairing from './SettingsPairing.vue'
import SettingsSensors from './SettingsSensors.vue'

const props = defineProps<{
  api: ApiClient
  timezone: string
}>()

const emit = defineEmits<{
  (event: 'unauthorized'): void
  (event: 'settings-updated', settings: AdminSettings): void
}>()

const loading = ref(true)
const error = ref('')
const settings = ref<AdminSettings | null>(null)

async function load(): Promise<void> {
  loading.value = true
  error.value = ''
  try {
    const response = await props.api.getSettings()
    settings.value = response.settings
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

function settingsUpdated(next: AdminSettings): void {
  settings.value = next
  emit('settings-updated', next)
}

watch(
  () => props.api,
  () => {
    void load()
  },
)

onMounted(load)
</script>

<template>
  <section aria-labelledby="settings-title">
    <div class="section-head">
      <h2 id="settings-title">設定</h2>
      <button class="btn" type="button" :disabled="loading" @click="load">再読込</button>
    </div>
    <div v-if="error" class="status status-error" role="alert" style="margin-bottom: 12px">
      {{ error }}
    </div>
    <div class="stack">
      <SettingsGeneral :api="api" :timezone="timezone" @unauthorized="emit('unauthorized')" @settings-updated="settingsUpdated" />
      <SettingsPairing :api="api" :timezone="timezone" @unauthorized="emit('unauthorized')" />
      <SettingsSensors :api="api" :timezone="timezone" @unauthorized="emit('unauthorized')" />
    </div>
    <p class="note">
      端末の認証トークンを失効すると、その端末は再登録するまで送信できなくなります。失効した端末の過去データは保持期間に従い残ります。
    </p>
  </section>
</template>
