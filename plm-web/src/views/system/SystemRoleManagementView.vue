<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Plus, Search } from '@element-plus/icons-vue'
import { t } from '@/locales'
import PageContainer from '@/components/PageContainer/index.vue'
import { useUserStore } from '@/stores/user'
import RoleScopePicker from './RoleScopePicker.vue'
import { pilotPermissionNames } from '@/types/pilot'
import {
  accountTypeNames, assignedScope, deleteRoleDefinition, getOrganizationAccounts, getRoleCatalog, getRoleDefinitions, getRoleMembers,
  isProtectedAccount, isProtectedRole, responsibilityNames, rolePermissionError, saveRoleDefinition, saveRoleMembers,
  scopeNames, systemPermissionNames,
  type AccountType, type OrganizationAccount, type PermissionModule, type RoleCatalog, type RoleDefinition,
  type RoleMember, type RoleMembers, type RoleScope,
} from '@/api/modules/rolePermissions'

const user = useUserStore()
const catalog = ref<RoleCatalog>()
const roles = ref<RoleDefinition[]>([])
const accounts = ref<OrganizationAccount[]>([])
const selectedId = ref<number>()
const draft = ref<RoleDefinition>()
const source = ref<RoleDefinition>()
const members = ref<RoleMembers>()
const tab = ref<'permissions' | 'members'>('permissions')
const keyword = ref('')
const memberKeyword = ref('')
const additions = ref<number[]>([])
const removals = ref<RoleMember[]>([])
const editingMember = ref<RoleMember>()
const memberScope = ref<RoleScope | null>(null)
const loading = ref(false)
const membersLoading = ref(false)
const saving = ref(false)
const error = ref('')
const memberError = ref('')
const moduleScopesOpen = ref(false)
const types: AccountType[] = ['internal', 'supplier', 'mexico', 'overseas_sales']
const actionLabels: Record<string, string> = {
  ...pilotPermissionNames,
  'product:write': '维护产品资料与编码',
  'project:write': '创建与编辑项目',
  'project:publish': '冻结与发布项目',
  'bom:view': '查看 BOM',
  'process:write': '维护工艺路线与工序',
  'mold:write': '维护模具与共模关系',
  'inventory:write': '维护物料与分组',
  'supplier:write': '维护供应商资料',
  'market-watch:view': '查看市场机型',
  'market-watch:write': '维护市场机型与来源',
  'market-watch:export': '导出市场机型',
  ...systemPermissionNames,
}
const administratorRole = computed(() => draft.value?.accountType === 'administrator')
const protectedReadOnly = computed(() => !!source.value && isProtectedRole(source.value) && !user.hasPermission('*'))
const locked = computed(() => administratorRole.value || protectedReadOnly.value)
const dirty = computed(() => !!draft.value && JSON.stringify(draft.value) !== JSON.stringify(source.value))
const selectedActions = computed(() => new Set(draft.value?.permissions))
const allowed = computed(() => {
  const accountType = draft.value?.accountType
  return new Set(accountType && accountType !== 'administrator' ? catalog.value?.actions[accountType] ?? [] : [])
})
const responsibilities = computed(() => {
  const type = draft.value?.accountType
  return type && type !== 'administrator' ? catalog.value?.responsibilities[type] ?? [] : Object.keys(responsibilityNames)
})
const groups = computed(() => {
  const result = new Map<string, PermissionModule[]>()
  for (const module of catalog.value?.modules ?? []) {
    if (!result.has(module.navigation)) result.set(module.navigation, [])
    result.get(module.navigation)?.push(module)
  }
  return Array.from(result, ([name, modules]) => ({ name, modules }))
})
const moduleSelections = computed(() => new Map((catalog.value?.modules ?? []).map(module => {
  const editable = module.actions.filter(action => allowed.value.has(action))
  const actions = locked.value ? module.actions : editable
  const checked = actions.filter(action => selectedActions.value.has(action)).length
  return [module.key, {
    all: administratorRole.value || (actions.length > 0 && checked === actions.length),
    some: !administratorRole.value && checked > 0 && checked < actions.length,
    disabled: locked.value || editable.length === 0,
  }]
})))
const scopedModules = computed(() => (catalog.value?.modules ?? [])
  .filter(module => module.objects.length && module.actions.some(action => allowed.value.has(action))))
const filteredRoles = computed(() => roles.value.filter(role => t(role.name).toLowerCase().includes(keyword.value.trim().toLowerCase())))
const filteredMembers = computed(() => {
  const query = memberKeyword.value.trim().toLowerCase()
  return (members.value?.members ?? []).filter(member => [member.username, member.displayName, member.departmentName]
    .some(value => value?.toLowerCase().includes(query)))
})
const possibleMembers = computed(() => {
  const role = members.value?.role
  const present = new Set(members.value?.members.map(member => member.userId))
  if (!role) return []
  return accounts.value.filter(account => !present.has(account.userId) && canManageAccount(account)
    && account.accountType === (role.accountType === 'administrator' ? 'internal' : role.accountType))
})
const memberDrawer = computed({
  get: () => !!editingMember.value,
  set: (open: boolean) => { if (!open) editingMember.value = undefined },
})

function copy<T>(value: T): T { return JSON.parse(JSON.stringify(value)) as T }
function setRole(role?: RoleDefinition) {
  selectedId.value = role?.roleId || undefined
  source.value = role && copy(role)
  draft.value = role && copy(role)
  moduleScopesOpen.value = false
  members.value = undefined
  additions.value = []
  removals.value = []
  memberKeyword.value = ''
  error.value = ''
  memberError.value = ''
}
async function confirmDiscard() {
  if (!dirty.value) return true
  try {
    await ElMessageBox.confirm(t('当前角色有尚未保存的更改。放弃更改并继续？'), t('未保存的更改'), { type: 'warning' })
    return true
  } catch { return false }
}
async function load() {
  if (!(await confirmDiscard())) return
  error.value = ''
  loading.value = true
  try {
    const [definitions, registry] = await Promise.all([getRoleDefinitions(), getRoleCatalog()])
    roles.value = definitions
    catalog.value = registry
    const role = definitions.find(value => value.roleId === selectedId.value) ?? definitions[0]
    setRole(role)
    if (tab.value === 'members') await loadMembers()
  } catch (cause) {
    error.value = rolePermissionError(cause, t('角色权限加载失败'))
  } finally {
    loading.value = false
  }
}
async function choose(role: RoleDefinition) {
  if (saving.value || role.roleId === selectedId.value || !(await confirmDiscard())) return
  setRole(role)
  if (tab.value === 'members') await loadMembers()
}
async function newRole(duplicate = false) {
  if (saving.value || !(await confirmDiscard())) return
  const seed = duplicate && draft.value && !locked.value ? copy(source.value) : undefined
  setRole({
    roleId: 0, builtInCode: null, name: seed ? `${seed.name}副本` : '', accountType: seed?.accountType ?? 'internal',
    dataScope: seed?.dataScope ?? assignedScope(), permissions: seed?.permissions ?? [], version: 0,
    responsibilities: seed?.responsibilities ?? [], moduleScopes: seed?.moduleScopes ?? {},
  })
  tab.value = 'permissions'
}
function changeType() {
  if (!draft.value) return
  draft.value.permissions = draft.value.permissions.filter(action => allowed.value.has(action))
  draft.value.responsibilities = draft.value.responsibilities.filter(group => responsibilities.value.includes(group))
  if (draft.value.accountType !== 'internal' && draft.value.dataScope.mode === 'all') draft.value.dataScope = assignedScope()
  for (const [key, scope] of Object.entries(draft.value.moduleScopes)) {
    if (!scopedModules.value.some(module => module.key === key) || (scope.mode === 'all' && draft.value.accountType !== 'internal')) {
      delete draft.value.moduleScopes[key]
    }
  }
}
function canManageAccount(account: OrganizationAccount) {
  return user.hasPermission('*') || !isProtectedAccount(account, roles.value)
}
function canManageMember(member: RoleMember) {
  return user.hasPermission('*') || accounts.value.some(account => account.userId === member.userId && canManageAccount(account))
}
function covers(action: string) { return administratorRole.value || selectedActions.value.has(action) }
function toggle(actions: string[], checked: boolean) {
  if (!draft.value || locked.value) return
  const values = new Set(draft.value.permissions)
  for (const action of actions.filter(value => allowed.value.has(value))) {
    if (checked) values.add(action)
    else values.delete(action)
  }
  draft.value.permissions = [...values]
}
function overrideScope(module: PermissionModule, enabled: boolean) {
  if (!draft.value) return
  if (enabled) draft.value.moduleScopes[module.key] = assignedScope()
  else delete draft.value.moduleScopes[module.key]
}
async function savePermissions() {
  const value = draft.value
  if (!value || locked.value || saving.value) return
  if (!value.name.trim()) { error.value = t('请填写角色名称'); return }
  saving.value = true
  error.value = ''
  try {
    const saved = await saveRoleDefinition(selectedId.value ?? null, {
      name: value.name.trim(), accountType: value.accountType, permissions: value.permissions, responsibilities: value.responsibilities,
      dataScope: value.dataScope, moduleScopes: value.moduleScopes, beforeVersion: selectedId.value ? value.version : null,
    })
    roles.value = [...roles.value.filter(role => role.roleId !== saved.roleId), saved].sort((a, b) => a.roleId - b.roleId)
    setRole(saved)
    ElMessage.success(t('角色权限已保存'))
  } catch (cause) {
    error.value = rolePermissionError(cause, t('角色权限保存失败'))
  } finally {
    saving.value = false
  }
}
async function removeRole() {
  const role = source.value
  if (!role?.roleId || locked.value || saving.value) return
  saving.value = true
  try {
    try {
      await ElMessageBox.confirm(t('确定删除角色「{value0}」？', { value0: t(role.name) }), t('删除角色'), { type: 'warning' })
    } catch { return }
    await deleteRoleDefinition(role.roleId, role.version)
    roles.value = roles.value.filter(item => item.roleId !== role.roleId)
    tab.value = 'permissions'
    setRole(roles.value[0])
    ElMessage.success(t('角色已删除'))
  } catch (cause) {
    error.value = rolePermissionError(cause, t('角色删除失败'))
  } finally {
    saving.value = false
  }
}
let memberRequest = 0
async function loadMembers() {
  const id = selectedId.value
  if (id == null) return
  const request = ++memberRequest
  membersLoading.value = true
  memberError.value = ''
  try {
    const [data, currentAccounts] = await Promise.all([getRoleMembers(id), getOrganizationAccounts()])
    if (request !== memberRequest || selectedId.value !== id) return
    if (!dirty.value && data.role.version !== source.value?.version) setRole(data.role)
    members.value = data
    accounts.value = currentAccounts
  } catch (cause) {
    if (request === memberRequest && selectedId.value === id) memberError.value = rolePermissionError(cause, t('角色成员加载失败'))
  } finally {
    if (request === memberRequest) membersLoading.value = false
  }
}
function editMember(member: RoleMember) {
  editingMember.value = member
  memberScope.value = copy(member.scope)
  memberError.value = ''
}
async function updateMembers(upsert: { userId: number; scope: RoleScope | null }[], remove: number[]) {
  if (!members.value || saving.value) return
  const role = members.value.role
  if (dirty.value) {
    const discard = await confirmDiscard()
    if (!discard) return
    draft.value = copy(source.value)
  }
  saving.value = true
  memberError.value = ''
  try {
    const updated = await saveRoleMembers(role.roleId, { beforeVersion: role.version, upsert, remove })
    roles.value = roles.value.map(value => value.roleId === updated.role.roleId ? updated.role : value)
    setRole(updated.role)
    members.value = updated
    editingMember.value = undefined
    ElMessage.success(t('角色成员已保存'))
  } catch (cause) {
    memberError.value = rolePermissionError(cause, t('角色成员保存失败'))
  } finally {
    saving.value = false
  }
}
async function removeMembers() {
  if (!removals.value.length) return
  try {
    await ElMessageBox.confirm(t('从此角色移除所选成员？'), t('移除成员'), { type: 'warning' })
  } catch { return }
  await updateMembers([], removals.value.map(member => member.userId))
}
watch(tab, value => { if (value === 'members' && !members.value) void loadMembers() })
onMounted(load)
</script>

<template>
  <PageContainer :title="t('角色权限')">
    <template #actions><el-button :disabled="saving" :loading="loading" @click="load">{{ t('刷新') }}</el-button></template>
    <div class="role-workspace" v-loading="loading">
      <aside class="role-list" :aria-label="t('角色')">
        <div class="role-toolbar">
          <el-input v-model="keyword" :prefix-icon="Search" :placeholder="t('搜索角色')" clearable />
          <el-button :icon="Plus" :disabled="!catalog || saving" :title="t('新增角色')" :aria-label="t('新增角色')" @click="newRole()" />
        </div>
        <button v-for="role in filteredRoles" :key="role.roleId" type="button" class="role-list__item"
          :class="{ current: role.roleId === selectedId }" :aria-pressed="role.roleId === selectedId" @click="choose(role)">
          {{ t(role.name) }}
        </button>
        <button v-if="draft && !selectedId" type="button" class="role-list__item current" aria-pressed="true">
          {{ draft.name || t('新增角色') }}
        </button>
        <span v-if="!filteredRoles.length && selectedId" class="muted">{{ t('未找到角色') }}</span>
      </aside>
      <section class="role-content">
        <el-alert v-if="error" type="error" :title="error" :closable="false" />
        <template v-if="draft">
          <header class="role-heading">
            <div><h2>{{ t(source?.name || '新增角色') }}</h2><span>{{ t(accountTypeNames[draft.accountType]) }}</span></div>
            <div v-if="selectedId && !locked" class="role-heading__actions">
              <el-button :disabled="saving" @click="newRole(true)">{{ t('复制角色') }}</el-button>
              <el-button type="danger" plain :disabled="saving" @click="removeRole">{{ t('删除角色') }}</el-button>
            </div>
          </header>
          <el-tabs v-model="tab">
            <el-tab-pane :label="t('权限')" name="permissions">
              <el-form label-position="top" class="role-form">
                <div v-if="!locked" class="role-metadata">
                  <el-form-item :label="t('角色名称')" required><el-input v-model="draft.name" maxlength="80" /></el-form-item>
                  <el-form-item :label="t('适用账号')" required>
                    <el-select v-model="draft.accountType" :disabled="selectedId != null" @change="changeType">
                      <el-option v-for="type in types" :key="type" :label="t(accountTypeNames[type])" :value="type" />
                    </el-select>
                  </el-form-item>
                </div>
                <section class="permission-section">
                  <h3>{{ t('数据权限') }}</h3>
                  <RoleScopePicker :key="selectedId ?? 0" v-model="draft.dataScope" :allow-all="draft.accountType === 'internal' || administratorRole" :disabled="locked" />
                  <p v-if="draft.dataScope.mode === 'assigned'" class="muted module-help">{{ t('按项目成员、负责人及关联业务记录确定范围。') }}</p>
                  <details v-if="!locked && scopedModules.length" class="module-overrides" :open="moduleScopesOpen"
                    @toggle="moduleScopesOpen = ($event.currentTarget as HTMLDetailsElement).open">
                    <summary>{{ t('按模块单独设置数据范围') }}</summary>
                    <template v-if="moduleScopesOpen">
                      <p class="muted module-help">{{ t('各模块默认沿用上方数据范围。勾选后可为该模块设置单独的范围。') }}</p>
                      <div v-for="module in scopedModules" :key="module.key" class="module-override">
                        <el-checkbox :model-value="!!draft.moduleScopes[module.key]" @update:model-value="(value: boolean) => overrideScope(module, value)">
                          {{ t(module.name) }}
                        </el-checkbox>
                        <RoleScopePicker v-if="draft.moduleScopes[module.key]" v-model="draft.moduleScopes[module.key]"
                          :object-types="module.objects" :allow-all="draft.accountType === 'internal'" />
                      </div>
                    </template>
                  </details>
                </section>
                <section class="permission-section">
                  <h3>{{ t('功能权限') }}</h3>
                  <div class="permission-table-scroll">
                  <table class="permission-table">
                    <colgroup><col class="matrix-navigation" /><col class="matrix-module" /><col /><col class="matrix-control" /></colgroup>
                    <thead><tr><th>{{ t('模块') }}</th><th>{{ t('操作对象') }}</th><th>{{ t('权限') }}</th><th>{{ t('全选') }}</th></tr></thead>
                    <tbody v-for="group in groups" :key="group.name">
                      <tr v-for="(module, index) in group.modules" :key="module.key">
                        <th v-if="index === 0" scope="rowgroup" :rowspan="group.modules.length">{{ t(group.name) }}</th>
                        <th scope="row">{{ t(module.name) }}</th>
                        <td>
                          <div class="matrix-actions">
                            <label v-for="action in module.actions" :key="action" class="matrix-check">
                              <input type="checkbox" :checked="covers(action)" :disabled="locked || !allowed.has(action)"
                                @change="toggle([action], ($event.target as HTMLInputElement).checked)" />
                              <span>{{ t(actionLabels[action] || action) }}</span>
                            </label>
                          </div>
                        </td>
                        <td class="matrix-select">
                          <input type="checkbox" :checked="moduleSelections.get(module.key)?.all"
                            :indeterminate.prop="moduleSelections.get(module.key)?.some"
                            :disabled="moduleSelections.get(module.key)?.disabled" :aria-label="t('全选') + ' ' + t(module.name)"
                            @change="toggle(module.actions, ($event.target as HTMLInputElement).checked)" />
                        </td>
                      </tr>
                    </tbody>
                  </table>
                  </div>
                </section>
                <section v-if="responsibilities.length" class="permission-section">
                  <h3>{{ t('字段填写职责') }}</h3>
                  <el-checkbox-group v-model="draft.responsibilities" :disabled="locked">
                    <el-checkbox v-for="group in responsibilities" :key="group" :value="group">{{ t(responsibilityNames[group]) }}</el-checkbox>
                  </el-checkbox-group>
                </section>
              </el-form>
              <footer v-if="!locked" class="role-footer">
                <el-button :disabled="!dirty || saving" @click="draft = copy(source)">{{ t('撤销更改') }}</el-button>
                <el-button type="primary" :disabled="!!selectedId && !dirty" :loading="saving" @click="savePermissions">{{ t('保存权限') }}</el-button>
              </footer>
            </el-tab-pane>

            <el-tab-pane :label="t('成员')" name="members" :disabled="selectedId == null">
              <div v-loading="membersLoading" class="members-pane">
                <el-alert v-if="memberError" :title="memberError" type="error" :closable="false" />
                <div v-if="members && !protectedReadOnly" class="members-actions">
                  <el-input v-model="memberKeyword" :placeholder="t('搜索账号、姓名或部门')" clearable />
                  <el-select v-model="additions" multiple filterable collapse-tags :placeholder="t('选择账号')" :aria-label="t('添加成员')">
                    <el-option v-for="account in possibleMembers" :key="account.userId" :value="account.userId" :label="`${account.displayName} · ${account.username}`" />
                  </el-select>
                  <el-button type="primary" :disabled="!additions.length" :loading="saving"
                    @click="updateMembers(additions.map(userId => ({ userId, scope: null })), [])">{{ t('添加成员') }}</el-button>
                  <el-button :disabled="!removals.length || saving" @click="removeMembers">{{ t('移除成员') }}</el-button>
                </div>
                <el-table v-if="members" :data="filteredMembers" row-key="userId" border @selection-change="removals = $event">
                  <el-table-column v-if="!protectedReadOnly" type="selection" :selectable="canManageMember" :reserve-selection="false" width="42" />
                  <el-table-column prop="username" :label="t('登录账号')" min-width="110" />
                  <el-table-column prop="displayName" :label="t('姓名')" min-width="100" />
                  <el-table-column prop="departmentName" :label="t('部门 / 公司')" min-width="120" />
                  <el-table-column :label="t('数据范围')" min-width="130">
                    <template #default="{ row }">{{ t(row.scope ? scopeNames[(row as RoleMember).scope!.mode] : '沿用角色范围') }}</template>
                  </el-table-column>
                  <el-table-column v-if="!locked" :label="t('操作')" width="108">
                    <template #default="{ row }"><el-button v-if="canManageMember(row)" type="primary" link @click="editMember(row)">{{ t('设置范围') }}</el-button></template>
                  </el-table-column>
                </el-table>
              </div>
            </el-tab-pane>
          </el-tabs>
        </template>
      </section>
    </div>
    <el-drawer v-model="memberDrawer" size="min(700px, 100vw)" :close-on-click-modal="false" :title="t('设置成员数据范围')">
      <h3>{{ editingMember?.displayName }}</h3>
      <el-alert v-if="memberError" :title="memberError" type="error" :closable="false" />
      <el-checkbox :model-value="!!memberScope" @update:model-value="(value: boolean) => memberScope = value ? assignedScope() : null">
        {{ t('缩小此账号的数据范围') }}
      </el-checkbox>
      <RoleScopePicker v-if="memberScope" v-model="memberScope" />
      <template #footer>
        <el-button @click="editingMember = undefined">{{ t('取消') }}</el-button>
        <el-button type="primary" :loading="saving" @click="editingMember && updateMembers([{ userId: editingMember.userId, scope: memberScope }], [])">{{ t('保存') }}</el-button>
      </template>
    </el-drawer>
  </PageContainer>
</template>

<style scoped>
.role-workspace { display: grid; grid-template-columns: minmax(190px, 240px) minmax(0, 1fr); min-height: 520px; border: 1px solid var(--el-border-color-lighter); border-radius: 8px; background: var(--el-bg-color); }
.role-list { padding: 14px 12px; border-right: 1px solid var(--el-border-color-lighter); }
.role-toolbar { display: flex; gap: 6px; margin-bottom: 10px; }
.role-list__item { display: block; width: 100%; text-align: left; overflow-wrap: anywhere; padding: 9px 10px; margin-bottom: 3px; border: 0; background: transparent; color: var(--el-text-color-regular); border-radius: 5px; cursor: pointer; font: inherit; }
.role-list__item:hover { background: var(--el-fill-color-light); }
.role-list__item.current { color: var(--el-color-primary); background: var(--el-color-primary-light-9); font-weight: 600; }
.role-content { min-width: 0; padding: 14px 18px 0; }
.role-heading { display: flex; justify-content: space-between; align-items: center; gap: 10px; margin-bottom: 8px; }
.role-heading__actions { display: flex; flex-wrap: wrap; justify-content: flex-end; gap: 8px; }
.role-heading__actions .el-button { margin-left: 0; }
.role-heading h2 { font-size: 18px; margin: 2px 0 5px; }
.role-heading span, .muted { color: var(--el-text-color-secondary); font-size: 13px; }
.role-metadata { display: grid; grid-template-columns: minmax(0, 340px) minmax(0, 220px); gap: 12px; }
.role-metadata .el-select { width: 100%; }
.permission-section { margin-bottom: 16px; }
.permission-section h3 { margin: 0 0 8px; font-size: 14px; }
.module-overrides { margin-top: 6px; border-top: 1px solid var(--el-border-color-lighter); padding-top: 10px; }
.module-overrides summary { color: var(--el-text-color-regular); cursor: pointer; }
.module-override { padding: 4px 0; }
.module-help { margin: 8px 0 4px; }
.permission-table-scroll { overflow-x: auto; }
.permission-table { width: 100%; min-width: 520px; table-layout: fixed; border-collapse: collapse; font-size: 13px; }
.matrix-navigation { width: 80px; }
.matrix-module { width: 166px; }
.matrix-control { width: 52px; }
.permission-table th, .permission-table td { text-align: left; border: 1px solid var(--el-border-color-lighter); padding: 6px 10px; }
.permission-table thead, .permission-table th[scope="rowgroup"] { background: var(--el-fill-color-light); }
.permission-table th[scope="row"] { font-weight: 500; }
.permission-table .matrix-select { text-align: center; }
.matrix-actions { display: flex; flex-wrap: wrap; column-gap: 12px; }
.matrix-check { display: inline-flex; align-items: center; gap: 6px; min-height: 30px; }
.permission-table input[type="checkbox"] { width: 14px; height: 14px; margin: 0; accent-color: var(--el-color-primary); cursor: pointer; }
.permission-table input:disabled { cursor: default; }
.matrix-check input:checked:not(:disabled) + span { color: var(--el-color-primary); }
.matrix-check input:disabled + span { color: var(--el-text-color-disabled); }
.role-footer { display: flex; justify-content: flex-end; position: sticky; bottom: 0; z-index: 1; padding: 10px 0; background: var(--el-bg-color); border-top: 1px solid var(--el-border-color-lighter); }
.members-pane { min-height: 100px; }
.members-actions { display: flex; flex-wrap: wrap; gap: 8px; margin-bottom: 10px; }
.members-actions .el-input, .members-actions .el-select { width: min(100%, 240px); }
.members-actions .el-button { margin-left: 0; }
@media (max-width: 780px) {
  .role-workspace { grid-template-columns: minmax(0, 1fr); }
  .role-list { border-right: 0; border-bottom: 1px solid var(--el-border-color-lighter); }
  .role-list__item { display: inline-block; width: auto; margin-right: 4px; }
}
</style>
