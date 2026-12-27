<script setup lang="ts">
import { computed } from 'vue'
import type { SummarySensor } from '../types'
import { formatDateTime, formatDbfs, formatDuration } from '../time'
import { classLabel, qualityLabel } from '../labels'

const props = defineProps<{
  sensors: SummarySensor[]
  serverTime: string
  timezone: string
}>()

const rows = computed(() => props.sensors)

function statusChip(sensor: SummarySensor): string {
  if (sensor.revoked_at) return 'chip-danger'
  return sensor.status === 'online' ? 'chip-ok' : 'chip-warn'
}

function statusText(sensor: SummarySensor): string {
  if (sensor.revoked_at) return '失効'
  return sensor.status === 'online' ? 'オンライン' : 'オフライン'
}
</script>

<template>
  <div v-if="rows.length === 0" class="empty-state">
    <strong>登録された端末がありません</strong>
    「設定」タブでペアリングコードを発行し、Android 端末から登録してください。
  </div>
  <div v-else class="table-wrap">
    <table class="data">
      <caption class="small muted" style="text-align: left; padding: 0 0 8px">
        最終更新: {{ formatDateTime(serverTime, timezone) }}（{{ timezone }}） /
        3 分以上受信が無い端末はオフライン表示
      </caption>
      <thead>
        <tr>
          <th>部屋 / 端末</th>
          <th>接続</th>
          <th>最終受信</th>
          <th class="num">最新 RMS</th>
          <th class="num">最新ピーク</th>
          <th>品質</th>
          <th class="num">計測 / イベント</th>
        </tr>
      </thead>
      <tbody>
        <tr v-for="sensor in rows" :key="sensor.sensor_id">
          <td data-label="部屋 / 端末">
            <div><strong>{{ sensor.room }}</strong> <span class="muted small">{{ sensor.display_name }}</span></div>
            <div class="mono small muted">{{ sensor.sensor_id }}</div>
          </td>
          <td data-label="接続">
            <span class="chip" :class="statusChip(sensor)">{{ statusText(sensor) }}</span>
          </td>
          <td data-label="最終受信" class="small">
            <span class="mono">{{ formatDateTime(sensor.last_seen_at, timezone) }}</span>
            <div v-if="!sensor.last_seen_at" class="muted">まだ受信していません</div>
          </td>
          <td data-label="最新 RMS" class="num">
            {{ formatDbfs(sensor.latest_measurement?.rms_dbfs) }}
            <div v-if="sensor.latest_measurement" class="small muted">
              {{ formatDateTime(sensor.latest_measurement.captured_at, timezone) }}
            </div>
          </td>
          <td data-label="最新ピーク" class="num">
            {{ formatDbfs(sensor.latest_measurement?.peak_dbfs) }}
            <div v-if="sensor.latest_measurement" class="small muted">
              {{ formatDuration(sensor.latest_measurement.duration_ms) }}
            </div>
          </td>
          <td data-label="品質">
            <div class="chips">
              <span
                v-for="flag in sensor.latest_measurement?.quality_flags ?? []"
                :key="flag"
                class="chip"
                :class="flag === 'gap' || flag === 'clipped' ? 'chip-warn' : 'chip-neutral'"
              >
                {{ qualityLabel(flag) }}
              </span>
              <span v-if="!(sensor.latest_measurement?.quality_flags ?? []).length" class="muted small">—</span>
            </div>
            <div v-if="sensor.latest_event" class="small muted" style="margin-top: 4px">
              最新イベント: {{ formatDbfs(sensor.latest_event.peak_dbfs) }}
              / {{ formatDateTime(sensor.latest_event.started_at, timezone) }}
              <template v-if="sensor.latest_event.quality_flags.length > 0">
                / {{ sensor.latest_event.quality_flags.map(qualityLabel).join(', ') }}
              </template>
              <template v-if="'class_label' in sensor.latest_event && sensor.latest_event.class_label">
                / 候補: {{ classLabel((sensor.latest_event as { class_label?: string }).class_label) }}
              </template>
            </div>
          </td>
          <td data-label="計測 / イベント" class="num">
            {{ sensor.measurement_count }} / {{ sensor.event_count }}
          </td>
        </tr>
      </tbody>
    </table>
  </div>
</template>
