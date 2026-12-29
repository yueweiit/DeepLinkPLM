<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { languages, normalizeLanguage, t } from '@/locales'
import { useUserStore } from '@/stores/user'
import PageContainer from '@/components/PageContainer/index.vue'
import RoleScopePicker from './RoleScopePicker.vue'
import { saveUserLanguage } from '@/api/modules/pilot'
import {
  accountTypeNames, assignedScope, getAccountRoles, getOrganizationAccounts, getRoleDefinitions,
  isProtectedAccount, isProtectedRole, rolePermissionError, saveAccountConfiguration, type AccountIdentity, type AccountRoles,
  type AccountType, type OrganizationAccount, type RoleDefinition, type RoleScope,
} from '@/api/modules/rolePermissions'
import { defaultTimeZoneForRole, TIME_ZONE_OPTIONS, timeZoneLabel, type SupportedTimeZone } from '@/utils/timeZone'

const userStore = useUserStore()
const accounts = ref<OrganizationAccount[]>([])
const roles = ref<RoleDefinition[]>([])
const keyword = ref('')
const department = ref('')
const loading = ref(false)
const saving = ref(false)
const error = ref('')
const editError = ref('')
const rolesError = ref('')
const drawerOpen = ref(false)
const editing = ref<OrganizationAccount>()
const password = ref('')
const languageSaving = ref<number>()
const rolesLoading = ref(false)
const form = ref<AccountIdentity>(accountFields())
const grants = ref<AccountRoles>()
const selectedRoles = ref<number[]>([])
const roleScopes = ref<Record<number, RoleScope>>({})
const accountTypes: AccountType[] = ['internal', 'supplier', 'mexico', 'overseas_sales']
let rolesRequest = 0

const departments = computed(() => [...new Set(accounts.value.map(account => account.departmentName).filter(Boolean))].sort((a, b) => a.localeCompare(b)))
const filtered = computed(() => {
  const query = keyword.value.trim().toLowerCase()
  return accounts.value.filter(account => (!department.value || account.departmentName === department.value)
    && [account.username, account.displayName, account.departmentName].some(value => value?.toLowerCase().includes(query)))
})
const availableRoles = computed(() => roles.value.filter(role => (userStore.hasPermission('*') || !isProtectedRole(role))
  && (role.accountType === form.value.accountType || (role.accountType === 'administrator' && form.value.accountType === 'internal'))))
const scopedRoles = computed(() => availableRoles.value.filter(role => role.accountType !== 'administrator'
  && selectedRoles.value.includes(role.roleId)))
const roleVersionConflict = computed(() => !!editing.value && !!grants.value && editing.value.version !== grants.value.version)
const editorReady = computed(() => !editing.value || (!!grants.value && !roleVersionConflict.value))

function accountFields(account?: OrganizationAccount): AccountIdentity {
  const accountType = account?.accountType ?? 'internal'
  return {
    username: account?.username ?? '', displayName: account?.displayName ?? '', departmentName: account?.departmentName ?? '',
    status: account?.status ?? 'active', dingtalkUserId: account?.dingtalkUserId ?? '', accountType,
    preferredTimeZone: account?.preferredTimeZone ?? defaultTimeZoneForRole(accountType === 'mexico' ? 'mexico' : undefined),
  }
}
async function load() {
  loading.value = true
  error.value = ''
  try {
    const [currentAccounts, currentRoles] = await Promise.all([getOrganizationAccounts(), getRoleDefinitions()])
    accounts.value = currentAccounts
    roles.value = currentRoles
  } catch (cause) {
    error.value = rolePermissionError(cause, t('组织账号加载失败'))
  } finally {
    loading.value = false
  }
}
function openEditor(account?: OrganizationAccount) {
  editing.value = account
  form.value = accountFields(account)
  password.value = ''
  editError.value = ''
  rolesError.value = ''
  rolesRequest++
  rolesLoading.value = false
  grants.value = undefined
  selectedRoles.value = []
  roleScopes.value = {}
  drawerOpen.value = true
  if (account) void loadRoles()
}
async function loadRoles() {
  const account = editing.value
  if (!account || grants.value || rolesLoading.value) return
  const request = ++rolesRequest
  rolesLoading.value = true
  rolesError.value = ''
  try {
    const current = await getAccountRoles(account.userId)
    if (!drawerOpen.value || request !== rolesRequest) return
    grants.value = current
    selectedRoles.value = current.assignments.map(assignment => assignment.roleId)
    for (const { roleId, scope } of current.assignments) {
      if (scope) roleScopes.value[roleId] = scope
    }
  } catch (cause) {
    if (drawerOpen.value && request === rolesRequest) {
      rolesError.value = rolePermissionError(cause, t('账号角色加载失败'))
    }
  } finally {
    if (request === rolesRequest) rolesLoading.value = false
  }
}
function toggleNarrowing(roleId: number, enabled: boolean) {
  if (enabled) roleScopes.value[roleId] = assignedScope()
  else delete roleScopes.value[roleId]
}
async function saveEditor() {
  if (saving.value || !editorReady.value) return
  const account = editing.value
  const values = form.value
  const identityValues = {
    username: values.username,
    displayName: values.displayName,
    departmentName: values.departmentName,
    status: values.status,
    dingtalkUserId: values.dingtalkUserId,
    accountType: values.accountType,
  }
  const currentIdentity = accountFields(account)
  const currentIdentityValues = {
    username: currentIdentity.username,
    displayName: currentIdentity.displayName,
    departmentName: currentIdentity.departmentName,
    status: currentIdentity.status,
    dingtalkUserId: currentIdentity.dingtalkUserId,
    accountType: currentIdentity.accountType,
  }
  const identityChanged = !account || password.value !== '' || JSON.stringify(identityValues) !== JSON.stringify(currentIdentityValues)
  const defaultForAccount = defaultTimeZoneForRole(values.accountType === 'mexico' ? 'mexico' : undefined)
  const currentTimeZone = account?.preferredTimeZone ?? defaultForAccount
  const timeZoneChanged = values.preferredTimeZone !== currentTimeZone
  if (identityChanged && (!values.username.trim() || !values.displayName.trim() || !values.departmentName.trim())) {
    editError.value = t('请填写账号、姓名和部门')
    return
  }
  if ((!account || password.value) && password.value.length < 12) {
    editError.value = t('新密码须至少12位')
    return
  }
  const assignments = selectedRoles.value.map(roleId => ({ roleId, scope: roleScopes.value[roleId] ?? null }))
  const before = grants.value
  const previous = new Map(before?.assignments.map(assignment => [assignment.roleId, assignment.scope]))
  const rolesChanged = assignments.length !== previous.size
    || assignments.some(assignment => JSON.stringify(assignment.scope) !== JSON.stringify(previous.get(assignment.roleId)))
  if (!identityChanged && !rolesChanged) {
    drawerOpen.value = false
    return
  }
  saving.value = true
  editError.value = ''
  try {
    const payload = {
      beforeVersion: account?.version ?? null,
      account: identityChanged ? { ...identityValues, username: values.username.trim(), password: password.value } : null,
      roles: rolesChanged ? { assignments } : null,
    } as Parameters<typeof saveAccountConfiguration>[1]
    if (timeZoneChanged) payload.preferredTimeZone = values.preferredTimeZone as SupportedTimeZone
    const { userId } = await saveAccountConfiguration(account?.userId ?? null, payload)
    drawerOpen.value = false
    ElMessage.success(t('账号已保存'))
    await Promise.allSettled([
      load(),
      userStore.profile?.userId === userId && values.status === 'active' ? userStore.restore() : undefined,
    ])
  } catch (cause) {
    editError.value = rolePermissionError(cause, t('账号保存失败'))
  } finally {
    saving.value = false
  }
}
async function changeLanguage(account: OrganizationAccount, event: Event) {
  const select = event.target as HTMLSelectElement
  const before = normalizeLanguage(account.preferredLanguage)
  const next = normalizeLanguage(select.value)
  select.value = before
  if (before === next) return
  languageSaving.value = account.userId
  try {
    const saved = await saveUserLanguage(account.userId, next, before)
    account.preferredLanguage = saved.preferredLanguage
    select.value = saved.preferredLanguage
    if (userStore.profile?.userId === account.userId) await userStore.restore()
    ElMessage.success(t('language.saved'))
  } catch {
    ElMessage.error(t('language.saveFailed'))
  } finally {
    languageSaving.value = undefined
  }
}

watch(() => userStore.profile?.preferredLanguage, language => {
  const current = accounts.value.find(account => account.userId === userStore.profile?.userId)
  if (current) current.preferredLanguage = normalizeLanguage(language)
})
watch(() => form.value.accountType, () => {
  if (editing.value) return
  selectedRoles.value = []
  roleScopes.value = {}
})
watch(drawerOpen, open => {
  if (!open) password.value = ''
})
onMounted(load)
</script>

<template>
  <PageContainer :title="t('组织账号')">
    <template #actions>
      <el-button :loading="loading" @click="load">{{ t('刷新') }}</el-button>
      <el-button type="primary" @click="openEditor()">{{ t('新增账号') }}</el-button>
    </template>
    <el-alert v-if="error" :title="error" type="error" :closable="false" />
    <div class="accounts-filters">
      <el-input v-model="keyword" :placeholder="t('搜索账号、姓名或部门')" clearable />
      <el-select v-model="department" :placeholder="t('全部部门')" :aria-label="t('部门')" clearable filterable>
        <el-option v-for="name in departments" :key="name" :label="name" :value="name" />
      </el-select>
    </div>
    <el-table v-loading="loading" :data="filtered" row-key="userId" border>
      <el-table-column prop="username" :label="t('登录账号')" min-width="120" />
      <el-table-column prop="displayName" :label="t('姓名')" min-width="120" />
      <el-table-column prop="departmentName" :label="t('部门 / 公司')" min-width="130" />
      <el-table-column :label="t('账号类型')" min-width="114">
        <template #default="{ row }">{{ t(accountTypeNames[row.accountType as AccountType]) }}</template>
      </el-table-column>
      <el-table-column :label="t('角色')" min-width="225">
        <template #default="{ row }">
          <div class="account-roles">
            <el-tag v-for="role in row.roles" :key="role.roleId" effect="plain">{{ t(role.name) }}</el-tag>
            <span v-if="!row.roles.length" class="quiet">{{ t('未分配角色') }}</span>
          </div>
        </template>
      </el-table-column>
      <el-table-column :label="t('启用状态')" width="85">
        <template #default="{ row }"><el-tag :type="row.status === 'active' ? 'success' : 'info'">{{ t(row.status === 'active' ? '启用' : '停用') }}</el-tag></template>
      </el-table-column>
      <el-table-column :label="t('language.default')" width="104">
        <template #default="{ row }">
          <select :value="normalizeLanguage(row.preferredLanguage)" :disabled="(!userStore.hasPermission('*') && isProtectedAccount(row, roles)) || languageSaving === row.userId"
            :aria-label="t('language.default') + ' ' + row.displayName" @change="changeLanguage(row, $event)">
            <option v-for="language in languages" :key="language.value" :value="language.value">{{ language.label }}</option>
          </select>
        </template>
      </el-table-column>
      <el-table-column :label="t('默认时区')" min-width="170">
        <template #default="{ row }">
          <span>{{ t(timeZoneLabel(row.preferredTimeZone, row.accountType === 'mexico' ? 'mexico' : undefined)) }}</span>
        </template>
      </el-table-column>
      <el-table-column :label="t('操作')" width="76" fixed="right">
        <template #default="{ row }">
          <el-button v-if="userStore.hasPermission('*') || !isProtectedAccount(row, roles)" type="primary" link @click="openEditor(row)">{{ t('编辑') }}</el-button>
        </template>
      </el-table-column>
    </el-table>

    <el-drawer v-model="drawerOpen" size="min(780px, 100vw)"
      :close-on-click-modal="false" :close-on-press-escape="!saving" :show-close="!saving" destroy-on-close
      :title="t(editing ? '编辑账号' : '新增账号')">
      <el-alert v-if="editError" :title="editError" type="error" :closable="false" class="form-alert" />
      <el-form class="account-editor" label-position="top" :disabled="saving" @submit.prevent="saveEditor">
        <el-form-item :label="t('登录账号')" required>
          <el-input v-model="form.username" :disabled="!!editing" autocomplete="off" />
        </el-form-item>
        <el-form-item :label="t('姓名')" required><el-input v-model="form.displayName" /></el-form-item>
        <el-form-item :label="t('部门 / 公司')" required><el-input v-model="form.departmentName" /></el-form-item>
        <el-form-item :label="t('账号类型')">
          <el-select v-model="form.accountType" :disabled="!!editing">
            <el-option v-for="type in accountTypes" :key="type" :value="type" :label="t(accountTypeNames[type])" />
          </el-select>
        </el-form-item>
        <el-form-item :label="t('启用状态')">
          <el-radio-group v-model="form.status"><el-radio value="active">{{ t('启用') }}</el-radio><el-radio value="inactive">{{ t('停用') }}</el-radio></el-radio-group>
        </el-form-item>
        <el-form-item :label="t('钉钉 UserID')"><el-input v-model="form.dingtalkUserId" /></el-form-item>
        <el-form-item :label="t('默认时区')">
          <el-select v-model="form.preferredTimeZone" filterable>
            <el-option v-for="zone in TIME_ZONE_OPTIONS" :key="zone.value" :label="t(zone.label)" :value="zone.value" />
          </el-select>
        </el-form-item>
        <el-form-item :label="t(editing ? '重设密码（留空不修改）' : '初始密码（至少12位）')" :required="!editing">
          <el-input v-model="password" type="password" show-password autocomplete="new-password" />
        </el-form-item>
        <el-form-item :label="t('角色')">
          <el-select v-if="editorReady" v-model="selectedRoles" multiple filterable :placeholder="t('选择一个或多个角色')" :aria-label="t('角色')">
            <el-option v-for="role in availableRoles" :key="role.roleId" :value="role.roleId" :label="t(role.name)" />
          </el-select>
          <span v-else-if="rolesLoading" class="quiet">{{ t('正在加载角色') }}</span>
          <el-alert v-else-if="roleVersionConflict" :title="t('配置已被修改，请刷新后重试')" type="warning" :closable="false" />
          <div v-else-if="rolesError" class="role-load-error">
            <el-alert :title="rolesError" type="error" :closable="false" />
            <el-button @click="loadRoles">{{ t('重试') }}</el-button>
          </div>
        </el-form-item>
        <div v-if="editorReady && scopedRoles.length" class="assignment-form">
          <div v-for="role in scopedRoles" :key="role.roleId" class="assignment-row">
            <strong>{{ t(role.name) }}</strong>
            <el-checkbox :model-value="!!roleScopes[role.roleId]"
              @update:model-value="(value: boolean) => toggleNarrowing(role.roleId, value)">{{ t('缩小此账号的数据范围') }}</el-checkbox>
            <RoleScopePicker v-if="roleScopes[role.roleId]" v-model="roleScopes[role.roleId]" :disabled="saving" />
          </div>
        </div>
      </el-form>
      <template #footer>
        <el-button :disabled="saving" @click="drawerOpen = false">{{ t('关闭') }}</el-button>
        <el-button type="primary" :disabled="!editorReady" :loading="saving" @click="saveEditor">{{ t('保存') }}</el-button>
      </template>
    </el-drawer>
  </PageContainer>
</template>

<style scoped>
.accounts-filters { display: flex; flex-wrap: wrap; gap: 10px; margin-bottom: 14px; }
.accounts-filters .el-input { width: min(100%, 360px); }
.accounts-filters .el-select { width: 200px; }
.account-roles { display: flex; align-items: center; flex-wrap: wrap; gap: 5px; padding: 2px 0; }
.quiet { color: var(--el-text-color-secondary); }
.account-editor { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); column-gap: 16px; }
.account-editor .el-select { width: 100%; }
.role-load-error { display: flex; gap: 8px; width: 100%; align-items: center; }
.assignment-form { grid-column: 1 / -1; display: grid; gap: 10px; }
.assignment-row { border: 1px solid var(--el-border-color-lighter); border-radius: 6px; padding: 10px 14px; }
.assignment-row > strong { display: block; }
.form-alert { margin-bottom: 12px; }
select { max-width: 100%; border: 1px solid var(--el-border-color); border-radius: 4px; color: inherit; padding: 2px 4px; background: var(--el-bg-color); }
@media (max-width: 620px) {
  .account-editor { grid-template-columns: minmax(0, 1fr); }
}
</style>
