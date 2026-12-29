import dayjs from 'dayjs'
import utc from 'dayjs/plugin/utc'
import timezone from 'dayjs/plugin/timezone'
import { currentLanguage } from '@/locales'
import { getStoredTimeZone } from './timeZone'

const SERVER_TIME_ZONE = 'Asia/Shanghai'

dayjs.extend(utc)
dayjs.extend(timezone)

function businessTime(value: string | Date) {
  const timeZone = getStoredTimeZone()
  if (value instanceof Date) {
    return dayjs(value).tz(timeZone)
  }

  if (/^\d{10,13}$/.test(value)) {
    const timestamp = Number(value) * (value.length === 10 ? 1000 : 1)
    return dayjs(timestamp).tz(timeZone)
  }

  if (/(?:Z|[+-]\d{2}:?\d{2})$/i.test(value)) {
    return dayjs(value).tz(timeZone)
  }

  // LocalDateTime values from the PLM API have historically been written in
  // the server's Shanghai time. Date-only business fields keep their date
  // semantics and are never shifted by the viewer's time zone.
  if (/^\d{4}-\d{2}-\d{2}$/.test(value)) {
    return dayjs(value)
  }
  return dayjs.tz(value, SERVER_TIME_ZONE).tz(timeZone)
}

export function formatDate(value: string | Date | null | undefined, pattern = 'YYYY-MM-DD') {
  if (!value) {
    return '--'
  }

  const parsed = businessTime(value)
  return parsed.isValid() ? parsed.format(pattern) : '--'
}

export function formatDateTime(value: string | Date | null | undefined) {
  if (!value) {
    return '--'
  }

  const parsed = businessTime(value)
  return parsed.isValid() ? parsed.format('YYYY-MM-DD HH:mm') : '--'
}

export function formatAmount(amount: number | null | undefined, currency = 'CNY') {
  if (amount == null) {
    return '--'
  }

  return new Intl.NumberFormat(currentLanguage.value === 'es' ? 'es-MX' : 'zh-CN', {
    style: 'currency',
    currency,
    minimumFractionDigits: 2
  }).format(amount)
}

export function formatRate(rate: number | null | undefined) {
  if (rate == null) {
    return '--'
  }

  return `${(rate * 100).toFixed(0)}%`
}

export function formatFileSize(bytes: number) {
  if (bytes < 1024) {
    return `${bytes} B`
  }

  if (bytes < 1024 * 1024) {
    return `${(bytes / 1024).toFixed(1)} KB`
  }

  return `${(bytes / (1024 * 1024)).toFixed(1)} MB`
}
