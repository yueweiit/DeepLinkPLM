import request, { unwrapResponse } from '../request'
import type { Language } from '@/locales/language'
import type { SupportedTimeZone } from '@/utils/timeZone'

export type AccountType = 'internal' | 'supplier' | 'mexico' | 'overseas_sales'
export type ScopeMode = 'all' | 'assigned' | 'own' | 'selected'
export type ScopeObjectType = keyof typeof scopeObjectNames
export type AccountStatus = 'active' | 'inactive'

export interface RoleScope {
  mode: ScopeMode
  objects: { entityType: ScopeObjectType; entityId: number }[]
}
export interface RoleDefinition {
  roleId: number
  name: string
  accountType: AccountType | 'administrator'
  builtInCode: string | null
  permissions: string[]
  responsibilities: string[]
  dataScope: RoleScope
  moduleScopes: Record<string, RoleScope>
  version: number
}
export interface PermissionModule {
  key: string
  navigation: string
  name: string
  actions: string[]
  objects: ScopeObjectType[]
}
export interface RoleCatalog {
  modules: PermissionModule[]
  actions: Record<AccountType, string[]>
  responsibilities: Record<AccountType, string[]>
}
export interface AccountIdentity {
  username: string
  displayName: string
  departmentName: string
  status: AccountStatus
  dingtalkUserId: string | null
  accountType: AccountType
  preferredTimeZone?: SupportedTimeZone
}
export interface OrganizationAccount extends AccountIdentity {
  userId: number
  allPermissions?: boolean
  preferredLanguage?: Language
  preferredTimeZone?: SupportedTimeZone
  version: number
  roles: Pick<RoleDefinition, 'roleId' | 'name'>[]
}
export interface RoleAssignment { roleId: number; scope: RoleScope | null }
export interface AccountRoles {
  userId: number
  version: number
  assignments: RoleAssignment[]
}
export interface AccountConfiguration {
  beforeVersion: number | null
  account: (AccountIdentity & { password: string }) | null
  roles: Pick<AccountRoles, 'assignments'> | null
  preferredTimeZone?: SupportedTimeZone
}
export interface RoleMember {
  userId: number
  username: string
  displayName: string
  departmentName: string
  status: AccountStatus
  scope: RoleScope | null
}
export interface RoleMembers { role: RoleDefinition; members: RoleMember[] }

const base = '/pilot/role-permissions'
const config = { suppressErrorToast: true }

export async function getRoleCatalog(): Promise<RoleCatalog> {
  return unwrapResponse(await request.get(`${base}/catalog`, config))
}
export async function getRoleDefinitions(): Promise<RoleDefinition[]> {
  return unwrapResponse(await request.get(`${base}/roles`, config))
}
export async function saveRoleDefinition(roleId: number | null, data: Pick<RoleDefinition,
  'name' | 'accountType' | 'permissions' | 'responsibilities' | 'dataScope' | 'moduleScopes'> & { beforeVersion: number | null }): Promise<RoleDefinition> {
  return unwrapResponse(roleId == null ? await request.post(`${base}/roles`, data, config)
    : await request.put(`${base}/roles/${roleId}`, data, config))
}
export async function deleteRoleDefinition(roleId: number, beforeVersion: number): Promise<void> {
  unwrapResponse(await request.delete(`${base}/roles/${roleId}`, { ...config, params: { beforeVersion } }))
}
export async function getOrganizationAccounts(): Promise<OrganizationAccount[]> {
  return unwrapResponse(await request.get(`${base}/accounts`, config))
}
export async function saveAccountConfiguration(userId: number | null, data: AccountConfiguration): Promise<{ userId: number }> {
  return unwrapResponse(userId == null ? await request.post(`${base}/accounts/configuration`, data, config)
    : await request.put(`${base}/accounts/${userId}/configuration`, data, config))
}
export async function getAccountRoles(userId: number): Promise<AccountRoles> {
  return unwrapResponse(await request.get(`${base}/accounts/${userId}/roles`, config))
}
export async function getRoleMembers(roleId: number): Promise<RoleMembers> {
  return unwrapResponse(await request.get(`${base}/roles/${roleId}/members`, config))
}
export async function saveRoleMembers(roleId: number, data: {
  beforeVersion: number; upsert: { userId: number; scope: RoleScope | null }[]; remove: number[]
}): Promise<RoleMembers> {
  return unwrapResponse(await request.put(`${base}/roles/${roleId}/members`, data, config))
}
export async function searchRoleScope(type: ScopeObjectType, keyword: string): Promise<{ id: number; label: string }[]> {
  return unwrapResponse(await request.get(`${base}/scope-options`, { ...config, params: { type, keyword } }))
}

export const accountTypeNames: Record<AccountType | 'administrator', string> = {
  internal: '内部账号', supplier: '供应商账号', mexico: '墨西哥账号',
  overseas_sales: '海外销售账号', administrator: '管理员'
}
export const systemPermissionNames: Record<string, string> = {
  'pilot:admin': '维护组织账号及角色权限',
  'admin:log': '查看系统日志',
  'admin:import': '管理数据导入导出',
  'approval:view': '查看审批流程',
  'approval:write': '编辑与启用审批流程',
  'integration:view': '查看系统对接',
  'integration:write': '维护系统对接与重试同步',
  'trial:manage': '配置试点范围',
  'sales-archive:manage': '同步订单与核对历史销售归档',
  'mold:correct-engraving': '更正已确认刻码的录入错误',
}
export function isProtectedRole(role: RoleDefinition) {
  return role.accountType === 'administrator' || role.builtInCode === 'crm_openapi'
    || role.builtInCode === 'mes_openapi' || role.permissions.some(action => action in systemPermissionNames)
}
export function isProtectedAccount(account: OrganizationAccount, definitions: RoleDefinition[]) {
  return !!account.allPermissions || definitions.some(role => isProtectedRole(role)
    && account.roles.some(assignment => assignment.roleId === role.roleId))
}
export const scopeNames: Record<ScopeMode, string> = {
  all: '全部数据', assigned: '已分配数据', own: '本人负责或创建', selected: '指定业务对象'
}
export const scopeObjectNames = {
  product: '产品项目或型号', product_line: '产品平台', item: '协作档案', mold: '模具套',
  file: '文件附件', partner: '合作业务记录', customer: '客户', supplier_profile: '供应商',
  inventory: '库存物料', material_group: '物料分组'
}
export const responsibilityNames: Record<string, string> = {
  market: '市场', engineering: '工程', logistics: '物流', mexico: '墨西哥', production: '产量'
}
export function assignedScope(): RoleScope { return { mode: 'assigned', objects: [] } }
export function rolePermissionError(error: unknown, fallback: string) {
  const response = (error as { response?: { data?: { message?: string } } } | null)?.response
  return response?.data?.message || (error instanceof Error ? error.message : fallback)
}
