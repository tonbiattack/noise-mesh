<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { ApiClient } from './api'
import { ApiError } from './api'
import { EMPTY_FILTERS, cloneFilters, validateFilters, type Filters } from './filters'
import type { AdminSettings, SensorInfo } from './types'
import OverviewView from './components/OverviewView.vue'
import TimelineView from './components/TimelineView.vue'
import EventsView from './components/EventsView.vue'
import TagsView from './components/TagsView.vue'
import SettingsView from './components/SettingsView.vue'
import ExportView from './components/ExportView.vue'
import TimeRangeFilter from './components/TimeRangeFilter.vue'
import AppIcon from './components/AppIcon.vue'
import type { IconName } from './icons'
import { formatDateTime } from './time'

type TabId = 'overview' | 'timeline' | 'events' | 'tags' | 'settings' | 'export'

const TABS: Array<{ id: TabId; label: string; icon: IconName }> = [
  { id: 'overview', label: 'Overview', icon: 'overview' },
  { id: 'timeline', label: 'Timeline', icon: 'timeline' },
  { id: 'events', label: 'Events', icon: 'events' },
  { id: 'tags', label: 'タグ', icon: 'tags' },
  { id: 'settings', label: '設定', icon: 'settings' },
  { id: 'export', label: 'Export', icon: 'export' },
]

const TOKEN_KEY = 'noise-mesh-admin-token'

const token = ref(sessionStorage.getItem(TOKEN_KEY) ?? '')
const tokenInput = ref(token.value)
const tokenStatus = ref('')
const activeTab = ref<TabId>('overview')
const filters = ref<Filters>(cloneFilters(EMPTY_FILTERS))
const sensors = ref<SensorInfo[]>([])
const timezone = ref<string>('Asia/Tokyo')
const defaultTimezone = ref<string>('Asia/Tokyo')
const serverTime = ref<string>('')
const bootError = ref('')
const bootLoading = ref(false)
const unauthorized = ref(false)
const reloadKey = ref(0)

const api = computed(() => new ApiClient(() => token.value))

const authenticated = computed(() => token.value.trim().length > 0)

const filterError = computed(() => validateFilters(filters.value))

function handleUnauthorized(): void {
  unauthorized.value = true
  tokenStatus.value = '管理者トークンが無効または期限切れです。トークンを再入力してください。'
}

function applyToken(): void {
  unauthorized.value = false
  bootError.value = ''
  const value = tokenInput.value.trim()
  token.value = value
  if (value) sessionStorage.setItem(TOKEN_KEY, value)
  else sessionStorage.removeItem(TOKEN_KEY)
  routerReset()
}

function clearToken(): void {
  tokenInput.value = ''
  applyToken()
}

function routerReset(): void {
  reloadKey.value += 1
  if (!token.value) {
    sensors.value = []
    return
  }
  void boot()
}

async function boot(): Promise<void> {
  bootLoading.value = true
  bootError.value = ''
  try {
    const settings = await api.value.getSettings()
    timezone.value = settings.settings.timezone
    const sensorResponse = await api.value.getSensors()
    sensors.value = sensorResponse.sensors
    serverTime.value = sensorResponse.server_time
  } catch (caught) {
    if (caught instanceof ApiError && caught.isUnauthorized) {
      handleUnauthorized()
      return
    }
    bootError.value = caught instanceof Error ? caught.message : String(caught)
  } finally {
    bootLoading.value = false
  }
}

function onFilters(next: Filters): void {
  filters.value = next
}

function onSettingsUpdated(next: AdminSettings): void {
  timezone.value = next.timezone
  defaultTimezone.value = next.timezone
}

function switchTab(tab: TabId): void {
  activeTab.value = tab
}

onMounted(() => {
  if (authenticated.value) {
    void boot()
  }
})
</script>

<template>
  <div class="app-shell">
    <header class="topbar">
      <div class="brand">
        <AppIcon name="brand" :size="22" class="brand-mark" />
        <span class="brand-name">Noise Mesh</span>
        <span class="brand-sub">未校正 dBFS・ローカル計測</span>
      </div>
      <nav class="tabs" role="tablist" aria-label="メインビュー">
        <button
          v-for="tab in TABS"
          :key="tab.id"
          class="tab"
          type="button"
          role="tab"
          :aria-selected="activeTab === tab.id"
          @click="switchTab(tab.id)"
        >
          <AppIcon :name="tab.icon" :size="17" />
          <span>{{ tab.label }}</span>
        </button>
      </nav>
      <div class="topbar-meta">
        <span>表示 TZ: <span class="mono">{{ timezone }}</span></span>
        <span v-if="serverTime">サーバー時刻: <span class="mono">{{ formatDateTime(serverTime, timezone) }}</span></span>
        <span v-if="authenticated" class="chip" :class="unauthorized ? 'chip-danger' : 'chip-ok'">
          {{ unauthorized ? '認証エラー' : '管理者' }}
        </span>
      </div>
    </header>

    <main v-if="!authenticated" class="main">
      <section class="panel token-gate" aria-labelledby="token-title">
        <h2 id="token-title">管理者トークン</h2>
        <p class="hint">
          PC サーバーの起動時に表示される管理者トークンを入力してください。トークンはこのタブの
          sessionStorage にのみ保存され、URL・ログには残りません。
        </p>
        <form class="row" style="margin-top: 14px" novalidate @submit.prevent="applyToken">
          <div class="field">
            <label for="admin-token">管理者トークン</label>
            <input
              id="admin-token"
              v-model="tokenInput"
              type="password"
              autocomplete="off"
              spellcheck="false"
              placeholder="管理トークン"
            />
          </div>
          <div class="btn-row">
            <button class="btn btn-primary" type="submit">接続</button>
          </div>
        </form>
        <p class="note">
          サーバーは既定でループバック（http://127.0.0.1:8080）のみ待ち受けます。LAN 公開は管理者の明示設定です。
        </p>
      </section>
    </main>

    <main v-else class="main">
      <div v-if="unauthorized" class="panel token-gate" style="margin-top: 8px" role="alert">
        <h2>再認証が必要です</h2>
        <p class="hint">{{ tokenStatus }}</p>
        <form class="row" style="margin-top: 12px" novalidate @submit.prevent="applyToken">
          <div class="field">
            <label for="admin-token-retry">管理者トークン</label>
            <input id="admin-token-retry" v-model="tokenInput" type="password" autocomplete="off" />
          </div>
          <div class="btn-row">
            <button class="btn btn-primary" type="submit">再接続</button>
            <button class="btn" type="button" @click="clearToken">トークンを消去</button>
          </div>
        </form>
      </div>

      <template v-else>
        <div v-if="bootError" class="status status-error" role="alert" style="margin-bottom: 12px">
          {{ bootError }}
          <button class="btn" type="button" style="margin-left: 8px" @click="boot">再試行</button>
        </div>
        <div
          v-if="bootLoading"
          class="panel"
          style="margin-bottom: 12px"
          aria-busy="true"
        >
          <span class="small muted">初期データを読み込み中…</span>
        </div>
        <div v-else-if="filterError" class="status status-error" role="alert" style="margin-bottom: 12px">
          {{ filterError }}
        </div>

        <TimeRangeFilter
          v-if="activeTab !== 'overview' && activeTab !== 'settings'"
          :filters="filters"
          :sensors="sensors"
          :timezone="timezone"
          @update:filters="onFilters"
        />

        <OverviewView
          v-if="activeTab === 'overview'"
          :api="api"
          :timezone="timezone"
          :reload-key="reloadKey"
          @unauthorized="handleUnauthorized"
        />
        <TimelineView
          v-else-if="activeTab === 'timeline'"
          :api="api"
          :filters="filters"
          :sensors="sensors"
          :timezone="timezone"
          @unauthorized="handleUnauthorized"
        />
        <EventsView
          v-else-if="activeTab === 'events'"
          :api="api"
          :filters="filters"
          :sensors="sensors"
          :timezone="timezone"
          @unauthorized="handleUnauthorized"
        />
        <TagsView
          v-else-if="activeTab === 'tags'"
          :api="api"
          :filters="filters"
          :sensors="sensors"
          :timezone="timezone"
          @unauthorized="handleUnauthorized"
        />
        <SettingsView
          v-else-if="activeTab === 'settings'"
          :api="api"
          :timezone="timezone"
          @unauthorized="handleUnauthorized"
          @settings-updated="onSettingsUpdated"
        />
        <ExportView
          v-else
          :api="api"
          :filters="filters"
          :sensors="sensors"
          :timezone="timezone"
          @unauthorized="handleUnauthorized"
        />
      </template>
    </main>

    <footer class="app-foot">
      値は dBFS（未校正）であり dB SPL / dBA ではありません。生音声は保存・送信しません。
      発生源や人物の特定には使用できません。
    </footer>
  </div>
</template>
