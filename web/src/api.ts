import type {
  AdminSettings,
  CleanupResponse,
  EventsResponse,
  MeasurementsResponse,
  PairingCode,
  PairingCodesResponse,
  SensorEvent,
  SensorInfo,
  SensorsResponse,
  SensorThresholdsResponse,
  SettingsResponse,
  SummaryResponse,
  TagPayload,
  TagResponse,
  TagsResponse,
  Thresholds,
} from './types'

export class ApiError extends Error {
  readonly status: number
  readonly detail: unknown

  constructor(status: number, detail: unknown, message: string) {
    super(message)
    this.name = 'ApiError'
    this.status = status
    this.detail = detail
  }

  get isUnauthorized(): boolean {
    return this.status === 401 || this.status === 403
  }
}

export class NetworkError extends Error {
  constructor(message: string) {
    super(message)
    this.name = 'NetworkError'
  }
}

function describeDetail(status: number, detail: unknown): string {
  if (typeof detail === 'string' && detail) return detail
  if (detail && typeof detail === 'object') {
    const record = detail as Record<string, unknown>
    if (Array.isArray(record.schema_errors)) {
      return `入力内容が契約に一致しません: ${record.schema_errors.join(' / ')}`
    }
    if (typeof record.message === 'string') return record.message
  }
  if (status === 401) return '管理者トークンが無効または未入力です。'
  if (status === 403) return 'この操作には管理者権限が必要です。'
  if (status === 404) return '対象が見つかりません。'
  if (status === 429) return 'リクエストが多すぎます。少し待って再試行してください。'
  return `サーバーがエラーを返しました（HTTP ${status}）。`
}

async function parseBody(response: Response): Promise<unknown> {
  const text = await response.text()
  if (!text) return null
  try {
    return JSON.parse(text)
  } catch {
    return text
  }
}

export class ApiClient {
  private readonly baseUrl: string
  private readonly tokenProvider: () => string

  constructor(tokenProvider: () => string, baseUrl = '') {
    this.tokenProvider = tokenProvider
    this.baseUrl = baseUrl.replace(/\/$/, '')
  }

  private async request(path: string, init: RequestInit = {}): Promise<Response> {
    const headers = new Headers(init.headers)
    headers.set('Accept', 'application/json')
    const token = this.tokenProvider().trim()
    if (token) headers.set('Authorization', `Bearer ${token}`)
    let response: Response
    try {
      response = await fetch(`${this.baseUrl}${path}`, { ...init, headers })
    } catch (error) {
      const detail = error instanceof Error ? error.message : String(error)
      throw new NetworkError(`サーバーに接続できません（${detail}）`)
    }
    if (!response.ok) {
      const body = await parseBody(response)
      const detailValue =
        body && typeof body === 'object' && 'detail' in body
          ? (body as { detail: unknown }).detail
          : body
      throw new ApiError(response.status, detailValue, describeDetail(response.status, detailValue))
    }
    return response
  }

  private async json<T>(path: string, init: RequestInit = {}): Promise<T> {
    const response = await this.request(path, init)
    const body = await parseBody(response)
    return body as T
  }

  getSummary(): Promise<SummaryResponse> {
    return this.json<SummaryResponse>('/api/v1/summary')
  }

  getSensors(): Promise<SensorsResponse> {
    return this.json<SensorsResponse>('/api/v1/sensors')
  }

  getSettings(): Promise<SettingsResponse> {
    return this.json<SettingsResponse>('/api/v1/admin/settings')
  }

  updateSettings(settings: Partial<AdminSettings>): Promise<SettingsResponse> {
    return this.json<SettingsResponse>('/api/v1/admin/settings', {
      method: 'PATCH',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(settings),
    })
  }

  getPairingCodes(): Promise<PairingCodesResponse> {
    return this.json<PairingCodesResponse>('/api/v1/admin/pairing-codes')
  }

  createPairingCode(ttlSeconds?: number): Promise<PairingCode> {
    return this.json<PairingCode>('/api/v1/admin/pairing-codes', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(ttlSeconds === undefined ? {} : { ttl_seconds: ttlSeconds }),
    })
  }

  revokePairingCode(code: string): Promise<{ code: string; revoked_at: string }> {
    return this.json(`/api/v1/admin/pairing-codes/${encodeURIComponent(code)}`, {
      method: 'DELETE',
    })
  }

  revokeSensor(sensorId: string): Promise<{ sensor_id: string; revoked_at: string }> {
    return this.json(`/api/v1/admin/sensors/${encodeURIComponent(sensorId)}/revoke`, {
      method: 'POST',
    })
  }

  updateSensorThresholds(sensorId: string, thresholds: Thresholds): Promise<SensorThresholdsResponse> {
    return this.json<SensorThresholdsResponse>(
      `/api/v1/admin/sensors/${encodeURIComponent(sensorId)}/thresholds`,
      {
        method: 'PATCH',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ thresholds }),
      },
    )
  }

  cleanup(): Promise<CleanupResponse> {
    return this.json<CleanupResponse>('/api/v1/admin/cleanup', { method: 'POST' })
  }

  getMeasurements(params: URLSearchParams): Promise<MeasurementsResponse> {
    return this.json<MeasurementsResponse>(`/api/v1/measurements?${params.toString()}`)
  }

  getEvents(params: URLSearchParams): Promise<EventsResponse> {
    return this.json<EventsResponse>(`/api/v1/events?${params.toString()}`)
  }

  getTags(params: URLSearchParams): Promise<TagsResponse> {
    return this.json<TagsResponse>(`/api/v1/tags?${params.toString()}`)
  }

  createTag(payload: TagPayload): Promise<TagResponse> {
    return this.json<TagResponse>('/api/v1/admin/tags', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ version: 1, ...payload }),
    })
  }

  updateTag(id: string, payload: Partial<TagPayload>): Promise<TagResponse> {
    return this.json<TagResponse>(`/api/v1/admin/tags/${encodeURIComponent(id)}`, {
      method: 'PATCH',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(payload),
    })
  }

  deleteTag(id: string): Promise<{ version: number; deleted: boolean; id: string }> {
    return this.json(`/api/v1/admin/tags/${encodeURIComponent(id)}`, { method: 'DELETE' })
  }

  /** CSV response is text/csv with the same filter params as /events and /measurements. */
  async getExportCsv(params: URLSearchParams): Promise<string> {
    const response = await this.request(`/api/v1/export.csv?${params.toString()}`)
    return response.text()
  }
}

export function isAbortError(error: unknown): boolean {
  return error instanceof DOMException && error.name === 'AbortError'
}

export type { SensorEvent, SensorInfo }
