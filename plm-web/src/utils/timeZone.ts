export type SupportedTimeZone =
  | 'Asia/Shanghai'
  | 'America/Mexico_City'
  | 'America/Tijuana'
  | 'America/Cancun'

export const DEFAULT_TIME_ZONE: SupportedTimeZone = 'Asia/Shanghai'

export const TIME_ZONE_OPTIONS: { value: SupportedTimeZone; label: string }[] = [
  { value: 'Asia/Shanghai', label: '中国标准时间（上海）' },
  { value: 'America/Mexico_City', label: '墨西哥城时间' },
  { value: 'America/Tijuana', label: '蒂华纳时间' },
  { value: 'America/Cancun', label: '坎昆时间' },
]

export function defaultTimeZoneForRole(roleCode?: string): SupportedTimeZone {
  return roleCode === 'mexico' ? 'America/Mexico_City' : DEFAULT_TIME_ZONE
}

export function isSupportedTimeZone(value: unknown): value is SupportedTimeZone {
  return TIME_ZONE_OPTIONS.some(option => option.value === value)
}

export function getStoredTimeZone(): SupportedTimeZone {
  if (typeof localStorage === 'undefined') return DEFAULT_TIME_ZONE
  const value = localStorage.getItem('plm_preferred_time_zone')
  return isSupportedTimeZone(value) ? value : DEFAULT_TIME_ZONE
}

export function setStoredTimeZone(value: string | undefined, roleCode?: string) {
  if (typeof localStorage === 'undefined') return
  localStorage.setItem('plm_preferred_time_zone', isSupportedTimeZone(value) ? value : defaultTimeZoneForRole(roleCode))
}

export function timeZoneLabel(value: string | undefined, roleCode?: string) {
  const zone = isSupportedTimeZone(value) ? value : defaultTimeZoneForRole(roleCode)
  return TIME_ZONE_OPTIONS.find(option => option.value === zone)?.label || zone
}
