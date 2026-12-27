/** Domain types shared by the Noise Mesh web dashboard (API v1 contract). */

export type ConnectionStatus = 'online' | 'offline'

export interface Thresholds {
  start_dbfs: number
  end_dbfs: number
  start_hold_ms: number
  end_hold_ms: number
  merge_gap_ms: number
  cooldown_ms: number
}

export interface AudioConfig {
  source: string
  sample_rate_hz: number
  channel_count: number
  encoding: string
  input_processing: string
}

export interface SensorInfo {
  sensor_id: string
  display_name: string
  room: string
  app_version: string | null
  device_model: string | null
  audio_config: AudioConfig | null
  last_seen_at: string | null
  paired_at: string
  revoked_at: string | null
  thresholds: Thresholds
  status: ConnectionStatus
}

export interface Measurement {
  sensor_id: string
  session_id: string
  seq: number
  captured_at: string
  received_at: string
  duration_ms: number
  rms_dbfs: number
  peak_dbfs: number
  quality_flags: string[]
}

export interface SummaryMeasurement {
  sensor_id: string
  session_id: string
  seq: number
  captured_at: string
  duration_ms: number
  rms_dbfs: number
  peak_dbfs: number
  quality_flags: string[]
}

export interface SensorEvent {
  sensor_id: string
  id: string
  session_id: string
  seq: number
  started_at: string
  ended_at: string | null
  peak_dbfs: number
  threshold_dbfs: number
  class_label?: 'impact' | 'footstep' | 'other' | 'unknown'
  confidence?: number
  quality_flags: string[]
  received_at: string
}

export interface SummaryEvent {
  sensor_id: string
  id: string
  session_id: string
  seq: number
  started_at: string
  ended_at: string | null
  peak_dbfs: number
  threshold_dbfs: number
  quality_flags: string[]
}

export interface SummarySensor {
  sensor_id: string
  display_name: string
  room: string
  status: ConnectionStatus
  last_seen_at: string | null
  revoked_at: string | null
  measurement_count: number
  event_count: number
  latest_measurement: SummaryMeasurement | null
  latest_event: SummaryEvent | null
}

export interface SummaryResponse {
  version: number
  server_time: string
  sensors: SummarySensor[]
}

export interface SensorsResponse {
  version: number
  server_time: string
  sensors: SensorInfo[]
}

export interface AdminSettings {
  timezone: string
  retention_measurements_days: number
  retention_events_days: number
}

export interface SettingsResponse {
  version: number
  server_time: string
  settings: AdminSettings
}

export interface PairingCode {
  code: string
  created_at: string
  expires_at: string
  used_at?: string | null
  revoked_at?: string | null
}

export interface PairingCodesResponse {
  version: number
  server_time: string
  codes: PairingCode[]
}

export interface MeasurementsResponse {
  version: number
  server_time: string
  measurements: Measurement[]
  next_cursor: string | null
  unit: string
}

export interface EventsResponse {
  version: number
  server_time: string
  events: SensorEvent[]
  next_cursor: string | null
  unit: string
}

export interface SensorThresholdsResponse {
  version: number
  server_time: string
  sensor_id: string
  thresholds: Thresholds
}

export interface CleanupResponse {
  version: number
  deleted_measurements: number
  deleted_events: number
}

/** A subjective manual tag recorded by the operator (not a measurement). */
export interface Tag {
  id: string
  sensor_id: string | null
  label: string
  note: string
  started_at: string
  ended_at: string | null
  created_at: string
  updated_at: string
}

export interface TagsResponse {
  version: number
  server_time: string
  tags: Tag[]
  next_cursor: string | null
}

export interface TagResponse {
  version: number
  tag: Tag
}

export interface TagPayload {
  label: string
  note?: string
  started_at: string
  ended_at?: string | null
  sensor_id?: string | null
}
