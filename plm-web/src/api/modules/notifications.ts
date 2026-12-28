import request, { unwrapResponse } from '../request'

export type NotificationAudience = 'approver' | 'applicant' | 'cc'

export interface NotificationChannelSetting {
  enabled: boolean
  recipients: NotificationAudience[]
}

export interface NotificationEventSetting {
  moduleKey: string
  sourceType: string
  eventCode: string
  eventName: string
  settings: {
    system: NotificationChannelSetting
    private: NotificationChannelSetting
    group: { enabled: boolean; groupIds: number[]; atRecipients: NotificationAudience[] }
  }
}

export interface NotificationGroupSetting {
  groupId: number
  groupName: string
  enabled: boolean
  webhookConfigured: boolean
  signSecretConfigured: boolean
  fixedAtUserIds: number[]
  webhook?: string
  signSecret?: string
  clearWebhook?: boolean
  clearSignSecret?: boolean
}

export interface NotificationAccount {
  userId: number
  name: string
  dingtalkUserId: string | null
}

export interface NotificationSettingsResponse {
  global: {
    enabled: boolean
    systemEnabled: boolean
    privateEnabled: boolean
    groupEnabled: boolean
    robotCode: string
    robotClientId: string
    robotClientSecretConfigured: boolean
    robotClientSecretMask: string
    encryptionKeyConfigured: boolean
  }
  groups: NotificationGroupSetting[]
  events: NotificationEventSetting[]
  accounts: NotificationAccount[]
  pendingLegacyGroupMigration: number
}

export async function getSystemNotificationSettings() {
  return unwrapResponse<NotificationSettingsResponse>(await request.get('/system/notifications/settings'))
}

export async function saveSystemNotificationSettings(payload: {
  enabled: boolean
  systemEnabled: boolean
  privateEnabled: boolean
  groupEnabled: boolean
  robotCode: string
  robotClientId: string
  robotClientSecret?: string
  clearRobotClientSecret?: boolean
  groups: NotificationGroupSetting[]
  events: NotificationEventSetting[]
}) {
  return unwrapResponse<NotificationSettingsResponse>(await request.put('/system/notifications/settings', payload))
}

export async function testNotificationPrivate(userId: number) {
  return unwrapResponse<{ sent: boolean; message: string }>(await request.post('/system/notifications/dingtalk/test-private', { userId }, { suppressErrorToast: true }))
}

export async function testNotificationGroup(groupId: number, atUserIds: number[] = []) {
  return unwrapResponse<{ sent: boolean; message: string }>(await request.post(`/system/notifications/dingtalk/groups/${groupId}/test`, { atUserIds }, { suppressErrorToast: true }))
}

export async function getNotificationDeliveries() {
  return unwrapResponse<{ items: Array<Record<string, unknown>> }>(await request.get('/system/notifications/deliveries'))
}

export async function retryNotificationDelivery(notificationId: number) {
  return unwrapResponse<{ queued: boolean }>(await request.post(`/system/notifications/deliveries/${notificationId}/retry`))
}

export async function getNotifications() {
  return unwrapResponse<{ items: Array<Record<string, unknown>> }>(await request.get('/notifications'))
}

export async function getUnreadNotificationCount() {
  return unwrapResponse<{ count: number }>(await request.get('/notifications/unread-count', { suppressErrorToast: true }))
}

export async function markNotificationRead(notificationId: number) {
  return unwrapResponse<{ read: boolean }>(await request.post(`/notifications/${notificationId}/read`))
}
