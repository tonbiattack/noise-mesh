<script setup lang="ts">
import { onMounted, ref, watch } from 'vue'
import type { ApiClient } from '../api'
import { ApiError } from '../api'
import type { Filters } from '../filters'
import { collectTags } from '../queries'
import type { SensorInfo, Tag } from '../types'
import { formatDateTime, localInputToUtc, nowUtcIso, utcToLocalInput } from '../time'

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
const message = ref('')
const tags = ref<Tag[]>([])
const truncated = ref(false)
const working = ref(false)
const editingId = ref<string | null>(null)
const pendingDelete = ref<string | null>(null)

const label = ref('')
const note = ref('')
const startedLocal = ref('')
const endedLocal = ref('')
const sensorId = ref('')
const formError = ref('')

function resetForm(): void {
  editingId.value = null
  label.value = ''
  note.value = ''
  startedLocal.value = utcToLocalInput(nowUtcIso(), props.timezone)
  endedLocal.value = ''
  sensorId.value = ''
  formError.value = ''
}

function sensorName(id: string | null): string {
  if (!id) return 'すべての端末'
  const sensor = props.sensors.find((item) => item.sensor_id === id)
  return sensor ? `${sensor.room}（${sensor.display_name}）` : id
}

async function load(): Promise<void> {
  loading.value = true
  error.value = ''
  try {
    const result = await collectTags(props.api, props.filters)
    tags.value = result.items
    truncated.value = result.truncated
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

function startEdit(tag: Tag): void {
  editingId.value = tag.id
  label.value = tag.label
  note.value = tag.note
  startedLocal.value = utcToLocalInput(tag.started_at, props.timezone)
  endedLocal.value = utcToLocalInput(tag.ended_at, props.timezone)
  sensorId.value = tag.sensor_id ?? ''
  formError.value = ''
  message.value = ''
}

function cancelEdit(): void {
  resetForm()
}

async function submit(): Promise<void> {
  formError.value = ''
  message.value = ''
  const trimmedLabel = label.value.trim()
  if (!trimmedLabel) {
    formError.value = 'ラベルを入力してください。'
    return
  }
  if (trimmedLabel.length > 100) {
    formError.value = 'ラベルは 100 文字以内で入力してください。'
    return
  }
  if (note.value.trim().length > 1000) {
    formError.value = 'メモは 1000 文字以内で入力してください。'
    return
  }
  if (!startedLocal.value) {
    formError.value = '開始時刻を入力してください。'
    return
  }
  let startedAt: string
  let endedAt: string | null = null
  try {
    startedAt = localInputToUtc(startedLocal.value, props.timezone)
    if (endedLocal.value) endedAt = localInputToUtc(endedLocal.value, props.timezone)
  } catch (caught) {
    formError.value = caught instanceof Error ? caught.message : String(caught)
    return
  }
  if (endedAt && Date.parse(endedAt) < Date.parse(startedAt)) {
    formError.value = '終了時刻は開始時刻以降にしてください。'
    return
  }
  working.value = true
  try {
    const payload = {
      label: trimmedLabel,
      note: note.value.trim(),
      started_at: startedAt,
      ended_at: endedAt,
      sensor_id: sensorId.value || null,
    }
    if (editingId.value) {
      await props.api.updateTag(editingId.value, payload)
      message.value = 'タグを更新しました。'
    } else {
      await props.api.createTag(payload)
      message.value = 'タグを保存しました。'
    }
    resetForm()
    await load()
  } catch (caught) {
    if (caught instanceof ApiError && caught.isUnauthorized) {
      emit('unauthorized')
      return
    }
    formError.value = caught instanceof Error ? caught.message : String(caught)
  } finally {
    working.value = false
  }
}

async function remove(tag: Tag): Promise<void> {
  if (pendingDelete.value !== tag.id) {
    pendingDelete.value = tag.id
    return
  }
  pendingDelete.value = null
  working.value = true
  error.value = ''
  message.value = ''
  try {
    await props.api.deleteTag(tag.id)
    message.value = 'タグを削除しました。'
    if (editingId.value === tag.id) resetForm()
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
  () => [props.filters.from, props.filters.to, props.filters.sensorIds.join(',')],
  () => {
    void load()
  },
)

watch(
  () => props.timezone,
  () => {
    if (!editingId.value) resetForm()
  },
)

onMounted(() => {
  resetForm()
  void load()
})

defineExpose({ reload: load })
</script>

<template>
  <section aria-labelledby="tags-title">
    <div class="section-head">
      <h2 id="tags-title">手動タグ</h2>
      <div class="btn-row">
        <button class="btn" type="button" :disabled="loading || working" @click="load">再読込</button>
      </div>
    </div>
    <p class="hint">
      騒音を感じた時間を主観的な記録として残します。タグは dB SPL / dBA の測定値ではなく、
      発生源や人物の特定には使用できません。時刻は {{ timezone }} で入力し、UTC で保存します。
    </p>

    <form class="panel" style="margin-top: 12px" novalidate @submit.prevent="submit">
      <h3>{{ editingId ? 'タグを編集' : 'タグを追加' }}</h3>
      <div class="row">
        <div class="field" style="flex: 2 1 240px">
          <label for="tag-label">ラベル（必須・100 文字以内）</label>
          <input id="tag-label" v-model="label" type="text" maxlength="100" placeholder="例: 騒音を感じた" />
        </div>
        <div class="field">
          <label for="tag-started">開始時刻（{{ timezone }}）</label>
          <input id="tag-started" v-model="startedLocal" type="datetime-local" step="1" />
        </div>
        <div class="field">
          <label for="tag-ended">終了時刻（任意・{{ timezone }}）</label>
          <input id="tag-ended" v-model="endedLocal" type="datetime-local" step="1" />
        </div>
        <div class="field">
          <label for="tag-sensor">対象端末</label>
          <select id="tag-sensor" v-model="sensorId">
            <option value="">すべての端末</option>
            <option v-for="sensor in sensors" :key="sensor.sensor_id" :value="sensor.sensor_id">
              {{ sensor.room }}（{{ sensor.display_name }}）
            </option>
          </select>
        </div>
      </div>
      <div class="row" style="margin-top: 10px">
        <div class="field" style="flex: 1 1 100%">
          <label for="tag-note">メモ（任意・1000 文字以内）</label>
          <textarea id="tag-note" v-model="note" rows="2" maxlength="1000" placeholder="例: テレビの音、夜間の話し声など"></textarea>
        </div>
      </div>
      <div class="btn-row" style="margin-top: 10px">
        <button class="btn btn-primary" type="submit" :disabled="working">
          {{ working ? '保存中…' : editingId ? 'タグを更新' : 'タグを追加' }}
        </button>
        <button v-if="editingId" class="btn" type="button" :disabled="working" @click="cancelEdit">
          編集をやめる
        </button>
      </div>
      <div v-if="formError" class="status status-error" role="alert" style="margin-top: 10px">
        {{ formError }}
      </div>
    </form>

    <div v-if="error" class="status status-error" role="alert" style="margin-top: 12px">
      {{ error }}
      <button class="btn" type="button" style="margin-left: 8px" @click="load">再試行</button>
    </div>
    <div v-if="message" class="status status-ok" role="status" style="margin-top: 12px">{{ message }}</div>
    <p v-if="truncated" class="status status-warn" role="status" style="margin-top: 12px">
      タグが多く一部のページのみ表示しています。期間を絞り込んでください。
    </p>

    <div v-if="loading" class="panel" aria-busy="true" style="margin-top: 12px">
      <div class="skeleton skeleton-row" v-for="index in 3" :key="index"></div>
      <span class="small muted">タグを読み込み中…</span>
    </div>

    <div v-else-if="tags.length === 0" class="empty-state" style="margin-top: 12px">
      <strong>この条件に一致するタグはありません</strong>
      上のフォームから、騒音を感じた時間を記録できます。
    </div>

    <div v-else class="panel table-wrap" style="margin-top: 12px">
      <table class="data">
        <thead>
          <tr>
            <th>開始</th>
            <th>終了</th>
            <th>ラベル</th>
            <th>メモ</th>
            <th>端末</th>
            <th>作成日時</th>
            <th>操作</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="tag in tags" :key="tag.id">
            <td data-label="開始" class="mono">{{ formatDateTime(tag.started_at, timezone) }}</td>
            <td data-label="終了" class="mono">{{ formatDateTime(tag.ended_at, timezone) }}</td>
            <td data-label="ラベル">{{ tag.label }}</td>
            <td data-label="メモ">{{ tag.note || '—' }}</td>
            <td data-label="端末">{{ sensorName(tag.sensor_id) }}</td>
            <td data-label="作成日時" class="mono">{{ formatDateTime(tag.created_at, timezone) }}</td>
            <td data-label="操作">
              <div class="btn-row">
                <button class="btn" type="button" :disabled="working" @click="startEdit(tag)">編集</button>
                <button class="btn btn-danger" type="button" :disabled="working" @click="remove(tag)">
                  {{ pendingDelete === tag.id ? 'もう一度押して削除' : '削除' }}
                </button>
              </div>
            </td>
          </tr>
        </tbody>
      </table>
    </div>
  </section>
</template>
