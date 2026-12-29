import request, { unwrapResponse } from '../request'
import type { UserProfile } from '@/types/common'
import { normalizeLanguage, type Language } from '@/locales/language'
import { defaultTimeZoneForRole, isSupportedTimeZone, type SupportedTimeZone } from '@/utils/timeZone'

export interface LoginRequest {
  username: string
  password: string
}

export interface ChangePasswordRequest {
  currentPassword: string
  newPassword: string
}

interface BackendCurrentUser {
  preferredLanguage?: string
  preferredTimeZone?: string
  userId: number
  username: string
  displayName: string
  allPermissions: boolean
  permissions?: string[]
  roleCode?: string
  departmentName?: string
  canMaintainEngineeringData?: boolean
}

interface BackendLoginResponse {
  token: string
  tokenType: string
  expiresInSeconds: number
  user: BackendCurrentUser
}

export interface LoginResponse {
  token: string
  tokenType: string
  expiresInSeconds: number
  profile: UserProfile
  permissions: string[]
  allPermissions: boolean
}

export interface ProfileResponse {
  profile: UserProfile
  permissions: string[]
  allPermissions: boolean
}

function toProfile(user: BackendCurrentUser): UserProfile {
  const roleCode = user.roleCode
  return {
    preferredLanguage: normalizeLanguage(user.preferredLanguage),
    preferredTimeZone: isSupportedTimeZone(user.preferredTimeZone) ? user.preferredTimeZone : defaultTimeZoneForRole(roleCode),
    userId: Number(user.userId),
    canMaintainEngineeringData: user.allPermissions || user.canMaintainEngineeringData === true,
    roleCode,
    userName: user.displayName || user.username,
    roleName: user.allPermissions ? '全部权限' : ({ domestic: '国内职责', finance: '财务', supplier: '供应商', mexico: '墨西哥' } as Record<string,string>)[user.roleCode || ''] || '工程',
    department: user.departmentName || '未分配部门'
  }
}

function toPermissions(user: BackendCurrentUser): string[] {
  // Column writes are authorised server-side; ordinary signed-in users can read the new ledger.
  return user.allPermissions ? ['*'] : user.permissions || ['collaboration:view']
}

function toSession(data: BackendLoginResponse): LoginResponse {
  return {
    token: data.token,
    tokenType: data.tokenType,
    expiresInSeconds: data.expiresInSeconds || 24 * 60 * 60,
    profile: toProfile(data.user),
    permissions: toPermissions(data.user),
    allPermissions: data.user.allPermissions
  }
}

export async function login(payload: LoginRequest): Promise<LoginResponse> {
  const response = await request.post('/auth/login', payload)
  return toSession(unwrapResponse<BackendLoginResponse>(response))
}

export const loginByPassword = login

export async function saveOwnLanguage(language: Language, originalLanguage: Language): Promise<{preferredLanguage: Language}> {
  return unwrapResponse(await request.patch('/auth/language', {language, originalLanguage}))
}

export async function saveOwnTimeZone(preferredTimeZone: SupportedTimeZone, originalPreferredTimeZone: SupportedTimeZone): Promise<{preferredTimeZone: SupportedTimeZone}> {
  return unwrapResponse(await request.patch('/auth/time-zone', { preferredTimeZone, originalPreferredTimeZone }))
}

export async function changeOwnPassword(input: ChangePasswordRequest): Promise<void> {
  unwrapResponse<void>(await request.patch('/auth/password', input))
}

export async function loginByDingTalkCode(code: string): Promise<LoginResponse> {
  return toSession(unwrapResponse<BackendLoginResponse>(await request.post('/pilot/dingtalk/login', { code })))
}

export async function getProfile(): Promise<ProfileResponse> {
  const response = await request.get('/auth/profile')
  const user = unwrapResponse<BackendCurrentUser>(response)
  return {
    profile: toProfile(user),
    permissions: toPermissions(user),
    allPermissions: user.allPermissions
  }
}

export async function getProfileByToken(_token: string): Promise<{
  profile: UserProfile
  permissions: string[]
}> {
  const session = await getProfile()
  return {
    profile: session.profile,
    permissions: session.permissions
  }
}

export async function logout(token: string): Promise<void> {
  const response = await request.post('/auth/logout', {}, {
    headers: { Authorization: `Bearer ${token}` },
    suppressErrorToast: true,
    suppressSessionExpiredNotice: true,
    isLogoutRequest: true
  })
  if (response.data?.code === 40101) return
  unwrapResponse<void>(response)
}
