export const QUALITY_FLAG_LABELS: Record<string, string> = {
  silent: '無音',
  clipped: 'クリップ',
  mic_error: 'マイクエラー',
  read_error: '読取エラー',
  gap: '欠測',
  incomplete: '不完全',
  time_uncertain: '時刻不確実',
}

export const STATUS_LABELS: Record<string, string> = {
  online: 'オンライン',
  offline: 'オフライン',
  revoked: '失効',
}

export const CLASS_LABELS: Record<string, string> = {
  impact: '衝撃音（候補）',
  footstep: '足音（候補）',
  other: 'その他（候補）',
  unknown: '不明（候補）',
}

export function qualityLabel(flag: string): string {
  return QUALITY_FLAG_LABELS[flag] ?? flag
}

export function classLabel(value: string | undefined | null): string {
  if (!value) return '—'
  return CLASS_LABELS[value] ?? value
}
