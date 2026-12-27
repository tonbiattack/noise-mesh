<script setup lang="ts">
import { onMounted, ref, watch } from 'vue'
import type { ApiClient } from '../api'
import { ApiError } from '../api'
import type { PairingCode } from '../types'
import { formatDateTime } from '../time'

const props = defineProps<{
  api: ApiClient
  timezone: string
}>()

const emit = defineEmits<{
  (event: 'unauthorized'): void
}>()

const codes = ref<PairingCode[]>([])
const loading = ref(true)
const error = ref('')
const message = ref('')
const working = ref(false)
const ttlInput = ref<number>(900)
const created = ref<PairingCode | null>(null)
const pendingRevoke = ref<string | null>(null)

async function load(): Promise<void> {
  loading.value = true
  error.value = ''
  try {
    const response = await props.api.getPairingCodes()
    codes.value = response.codes
    created.value = null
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

async function create(): Promise<void> {
  message.value = ''
  error.value = ''
  const ttl = ttlInput.value
  if (!Number.isInteger(ttl) || ttl < 1 || ttl > 86400) {
    error.value = '有効時間は 1〜86400 秒の整数で入力してください。'
    return
  }
  working.value = true
  try {
    const code = await props.api.createPairingCode(ttl)
    created.value = code
    codes.value = [...codes.value, code]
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

async function revoke(code: string): Promise<void> {
  if (pendingRevoke.value !== code) {
    pendingRevoke.value = code
    return
  }
  pendingRevoke.value = null
  working.value = true
  error.value = ''
  message.value = ''
  try {
    await props.api.revokePairingCode(code)
    codes.value = codes.value.filter((item) => item.code !== code)
    if (created.value?.code === code) created.value = null
    message.value = '登録コードを失効しました。'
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
  <section class="panel" aria-labelledby="pairing-title">
    <h3 id="pairing-title">端末の登録コード</h3>
    <p class="hint">
      一回限りの短時間有効なコードを発行します。Android アプリに入力し、サーバー URL と部屋名を設定して登録します。
      コードは紛失しないよう扱い、失効したコードは再使用できません。
    </p>

    <div v-if="error" class="status status-error" role="alert" style="margin-top: 10px">{{ error }}</div>
    <div v-if="message" class="status status-ok" role="status" style="margin-top: 10px">{{ message }}</div>

    <form class="row" style="margin-top: 12px" novalidate @submit.prevent="create">
      <div class="field" style="max-width: 220px">
        <label for="pairing-ttl">有効時間（秒、1〜86400）</label>
        <input id="pairing-ttl" v-model.number="ttlInput" type="number" min="1" max="86400" step="1" />
      </div>
      <div class="btn-row">
        <button class="btn btn-primary" type="submit" :disabled="working">
          {{ working ? '処理中…' : '登録コードを発行' }}
        </button>
      </div>
    </form>

    <div v-if="created" class="status status-warn" style="margin-top: 12px">
      発行したコード:
      <strong class="mono" style="font-size: 1.15rem; letter-spacing: 0.06em">{{ created.code }}</strong>
      （{{ formatDateTime(created.expires_at, timezone) }} に失効。一回限り）
    </div>

    <div v-if="loading" class="panel" style="margin-top: 12px" aria-busy="true">
      <div class="skeleton skeleton-row"></div>
      <span class="small muted">登録コードを読み込み中…</span>
    </div>
    <div v-else-if="codes.length === 0" class="empty-state" style="margin-top: 12px">
      <strong>有効な登録コードはありません</strong>
      コードを発行すると、ここに有効期限付きで表示されます。
    </div>
    <div v-else class="table-wrap" style="margin-top: 12px">
      <table class="data">
        <thead>
          <tr>
            <th>コード</th>
            <th>発行（{{ timezone }}）</th>
            <th>有効期限</th>
            <th></th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="code in codes" :key="code.code">
            <td data-label="コード" class="mono"><strong>{{ code.code }}</strong></td>
            <td data-label="発行" class="mono small">{{ formatDateTime(code.created_at, timezone) }}</td>
            <td data-label="有効期限" class="mono small">{{ formatDateTime(code.expires_at, timezone) }}</td>
            <td data-label="操作">
              <button
                class="btn btn-danger"
                type="button"
                :disabled="working"
                @click="revoke(code.code)"
              >
                {{ pendingRevoke === code.code ? 'もう一度押して失効' : '失効' }}
              </button>
            </td>
          </tr>
        </tbody>
      </table>
    </div>
  </section>
</template>
