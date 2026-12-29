<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import PageContainer from '@/components/PageContainer/index.vue'
import {
  getNotificationDeliveries,
  getSystemNotificationSettings,
  retryNotificationDelivery,
  saveSystemNotificationSettings,
  testNotificationGroup,
  testNotificationPrivate,
  type NotificationAccount,
  type NotificationAudience,
  type NotificationEventSetting,
  type NotificationGroupSetting,
  type NotificationSettingsResponse
} from '@/api/modules/notifications'
import { formatDateTime } from '@/utils/format'

const loading = ref(false)
const saving = ref(false)
const credentialsUnlocked = ref(false)
const groupEditorVisible = ref(false)
const testUserId = ref<number>()
const pendingLegacyGroupMigration = ref(0)
const deliveries = ref<Array<Record<string, unknown>>>([])
const accounts = ref<NotificationAccount[]>([])
const groups = ref<NotificationGroupSetting[]>([])
const events = ref<NotificationEventSetting[]>([])
const groupDraft = reactive<NotificationGroupSetting>({
  groupId: -1,
  groupName: '',
  enabled: true,
  webhookConfigured: false,
  signSecretConfigured: false,
  fixedAtUserIds: [],
  webhook: '',
  signSecret: ''
})
type NotificationGlobalForm = NotificationSettingsResponse['global'] & {
  robotClientSecret: string
  clearRobotClientSecret: boolean
}
const settings = reactive<NotificationGlobalForm>({
  enabled: true,
  systemEnabled: true,
  privateEnabled: false,
  groupEnabled: false,
  robotCode: '',
  robotClientId: '',
  robotClientSecretConfigured: false,
  robotClientSecretMask: '',
  encryptionKeyConfigured: false,
  robotClientSecret: '',
  clearRobotClientSecret: false
})

const accountOptions = computed(() => accounts.value.map(account => ({
  ...account,
  label: `${account.name}${account.dingtalkUserId ? '' : '（未绑定钉钉 UserID）'}`
})))
const sources = [
  { moduleKey: 'mold_approval', code: 'model', name: '型号研发开模申请' },
  { moduleKey: 'mold_approval', code: 'research', name: '新品研发开模申请' }
]
const additionalSources = computed(() => {
  const values = new Map<string, { moduleKey: string; code: string; name: string }>()
  for (const event of events.value) {
    if (event.moduleKey === 'mold_approval') continue
    const key = `${event.moduleKey}:${event.sourceType}`
    if (!values.has(key)) values.set(key, {
      moduleKey: event.moduleKey,
      code: event.sourceType,
      name: event.sourceType ? `${event.moduleKey} · ${event.sourceType}` : event.moduleKey
    })
  }
  return [...values.values()]
})
const audiences: Array<{ value: NotificationAudience; label: string }> = [
  { value: 'approver', label: '当前审批人' },
  { value: 'applicant', label: '申请人' },
  { value: 'cc', label: '当前抄送人' }
]

function eventRows(moduleKey: string, sourceType: string) {
  return events.value.filter(event => event.moduleKey === moduleKey && event.sourceType === sourceType)
}

function resetGroupDraft(group?: NotificationGroupSetting) {
  Object.assign(groupDraft, group ? {
    ...group,
    fixedAtUserIds: [...group.fixedAtUserIds],
    webhook: '',
    signSecret: '',
    clearWebhook: false,
    clearSignSecret: false
  } : {
    groupId: -Date.now(),
    groupName: '',
    enabled: true,
    webhookConfigured: false,
    signSecretConfigured: false,
    fixedAtUserIds: [],
    webhook: '',
    signSecret: '',
    clearWebhook: false,
    clearSignSecret: false
  })
  groupEditorVisible.value = true
}

function applyGroupDraft() {
  if (!groupDraft.groupName.trim()) {
    ElMessage.warning('请填写群配置名称')
    return
  }
  if (groupDraft.groupId <= 0 && !groupDraft.webhook?.trim()) {
    ElMessage.warning('新建群配置需要填写机器人 Webhook')
    return
  }
  const value = { ...groupDraft, fixedAtUserIds: [...groupDraft.fixedAtUserIds] }
  const index = groups.value.findIndex(group => group.groupId === value.groupId && value.groupId > 0)
  if (index >= 0) groups.value.splice(index, 1, value)
  else groups.value.push(value)
  groupEditorVisible.value = false
}

function removeGroup(group: NotificationGroupSetting) {
  groups.value = groups.value.filter(item => item.groupId !== group.groupId)
  for (const event of events.value) {
    event.settings.group.groupIds = event.settings.group.groupIds.filter(id => id !== group.groupId)
    if (event.settings.group.groupIds.length === 0) event.settings.group.enabled = false
  }
}

function eventPayload() {
  return events.value.map(event => ({
    ...event,
    settings: {
      system: { enabled: event.settings.system.enabled, recipients: [...event.settings.system.recipients] },
      private: { enabled: event.settings.private.enabled, recipients: [...event.settings.private.recipients] },
      group: {
        enabled: event.settings.group.enabled,
        groupIds: [...event.settings.group.groupIds],
        atRecipients: [...event.settings.group.atRecipients]
      }
    }
  }))
}

function unlockCredentials() {
  credentialsUnlocked.value = true
}

function apiErrorMessage(error: unknown, fallback: string) {
  const responseMessage = (error as { response?: { data?: { message?: unknown } } })?.response?.data?.message
  return typeof responseMessage === 'string' && responseMessage.trim()
    ? responseMessage
    : error instanceof Error ? error.message : fallback
}

async function reload() {
  loading.value = true
  credentialsUnlocked.value = false
  try {
    const [result, logs] = await Promise.all([getSystemNotificationSettings(), getNotificationDeliveries()])
    Object.assign(settings, result.global)
    groups.value = result.groups.map(group => ({ ...group, fixedAtUserIds: group.fixedAtUserIds || [] }))
    events.value = result.events
    accounts.value = result.accounts
    pendingLegacyGroupMigration.value = result.pendingLegacyGroupMigration
    deliveries.value = logs.items
    if (!testUserId.value) testUserId.value = accountOptions.value.find(item => item.dingtalkUserId)?.userId
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '通知设置加载失败')
  } finally {
    loading.value = false
  }
}

async function save() {
  if (saving.value) return
  saving.value = true
  try {
    const saved = await saveSystemNotificationSettings({
      enabled: settings.enabled,
      systemEnabled: settings.systemEnabled,
      privateEnabled: settings.privateEnabled,
      groupEnabled: settings.groupEnabled,
      robotCode: settings.robotCode,
      robotClientId: settings.robotClientId,
      robotClientSecret: settings.robotClientSecret || undefined,
      clearRobotClientSecret: settings.clearRobotClientSecret,
      groups: groups.value,
      events: eventPayload()
    })
    Object.assign(settings, saved.global, { robotClientSecret: '', clearRobotClientSecret: false })
    groups.value = saved.groups
    events.value = saved.events
    accounts.value = saved.accounts
    ElMessage.success('全局通知设置已保存')
    await reload()
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '通知设置保存失败')
  } finally {
    saving.value = false
  }
}

async function testPrivate() {
  if (!testUserId.value) {
    ElMessage.warning('请先选择已绑定钉钉 UserID 的接收账号')
    return
  }
  try {
    const result = await testNotificationPrivate(testUserId.value)
    ElMessage.success(result.message)
    await reload()
  } catch (error) {
    ElMessage.error(apiErrorMessage(error, '机器人私信测试失败'))
    await reload()
  }
}

async function testGroup(group: NotificationGroupSetting) {
  if (!group.groupId) {
    ElMessage.warning('请先保存群配置，再发送测试消息')
    return
  }
  try {
    const result = await testNotificationGroup(group.groupId)
    ElMessage.success(result.message)
    await reload()
  } catch (error) {
    ElMessage.error(apiErrorMessage(error, '群机器人测试失败'))
    await reload()
  }
}

async function retry(row: Record<string, unknown>) {
  try {
    await retryNotificationDelivery(Number(row.notificationId))
    ElMessage.success('通知已加入重试队列')
    await reload()
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '通知重试失败')
  }
}

onMounted(reload)
</script>

<template>
  <PageContainer title="全局通知设置" description="管理 PLM 系统通知、钉钉机器人凭证和审批事件通知规则。">
    <main class="notification-settings" v-loading="loading">
      <el-card shadow="never">
        <template #header><strong>全局渠道</strong></template>
        <div class="switch-grid">
          <el-form-item label="通知总开关"><el-switch v-model="settings.enabled" /></el-form-item>
          <el-form-item label="PLM 系统消息"><el-switch v-model="settings.systemEnabled" /></el-form-item>
          <el-form-item label="钉钉机器人私信"><el-switch v-model="settings.privateEnabled" /></el-form-item>
          <el-form-item label="钉钉群机器人"><el-switch v-model="settings.groupEnabled" /></el-form-item>
        </div>
      </el-card>

      <el-card shadow="never">
        <template #header><strong>钉钉机器人私信</strong></template>
        <el-alert v-if="!settings.encryptionKeyConfigured" type="warning" :closable="false" show-icon title="服务端尚未配置 APP_NOTIFICATION_ENCRYPTION_KEY。机器人凭证不会以明文保存。" />
        <el-form class="credential-form" autocomplete="off" @submit.prevent>
          <div class="credential-autofill-trap" aria-hidden="true">
            <input tabindex="-1" type="text" name="username" autocomplete="username" />
            <input tabindex="-1" type="password" name="password" autocomplete="current-password" />
          </div>
          <div class="credential-grid">
            <el-form-item label="RobotCode"><el-input v-model="settings.robotCode" name="plm-notification-robot-code" autocomplete="off" :readonly="!credentialsUnlocked" @focus="unlockCredentials" /></el-form-item>
            <el-form-item label="Client ID"><el-input v-model="settings.robotClientId" name="plm-notification-client-id" autocomplete="off" :readonly="!credentialsUnlocked" @focus="unlockCredentials" /></el-form-item>
            <el-form-item label="Client Secret">
              <el-input v-model="settings.robotClientSecret" name="plm-notification-client-secret" type="password" show-password autocomplete="new-password" :readonly="!credentialsUnlocked" @focus="unlockCredentials" :placeholder="settings.robotClientSecretConfigured ? settings.robotClientSecretMask : '填写机器人 Client Secret'" />
            </el-form-item>
            <el-form-item label="测试接收账号">
              <el-select v-model="testUserId" filterable placeholder="选择组织账号">
                <el-option v-for="account in accountOptions" :key="account.userId" :value="account.userId" :label="account.label" :disabled="!account.dingtalkUserId" />
              </el-select>
            </el-form-item>
          </div>
        </el-form>
        <div class="button-row">
          <el-checkbox v-if="settings.robotClientSecretConfigured" v-model="settings.clearRobotClientSecret">清除已保存的 Client Secret</el-checkbox>
          <el-button :disabled="!settings.encryptionKeyConfigured" @click="testPrivate">测试机器人私信</el-button>
        </div>
      </el-card>

      <el-alert v-if="pendingLegacyGroupMigration > 0" type="warning" :closable="false" show-icon>
        <template #title>有 {{ pendingLegacyGroupMigration }} 条历史审批群通知配置等待迁入全局群配置。配置 APP_NOTIFICATION_ENCRYPTION_KEY 并重启 PLM 后重新读取设置，会自动迁入。</template>
        <el-button link type="primary" @click="reload">重新读取设置</el-button>
      </el-alert>

      <el-card shadow="never">
        <template #header>
          <div class="card-heading"><strong>群机器人</strong><el-button type="primary" @click="resetGroupDraft()">添加群</el-button></div>
        </template>
        <el-table :data="groups" border>
          <el-table-column prop="groupName" label="群配置" min-width="160" />
          <el-table-column label="状态" width="110"><template #default="scope"><el-switch v-model="scope.row.enabled" /></template></el-table-column>
          <el-table-column label="Webhook" width="130"><template #default="scope">{{ scope.row.webhookConfigured ? '已加密保存' : '未配置' }}</template></el-table-column>
          <el-table-column label="加签密钥" width="130"><template #default="scope">{{ scope.row.signSecretConfigured ? '已加密保存' : '未配置' }}</template></el-table-column>
          <el-table-column label="固定 @ 人员" min-width="220"><template #default="scope">{{scope.row.fixedAtUserIds.map((id:number)=>accounts.find(user=>user.userId===id)?.name||`账号#${id}`).join('、')||'无'}}</template></el-table-column>
          <el-table-column label="操作" width="190" fixed="right"><template #default="scope"><el-button link type="primary" @click="resetGroupDraft(scope.row)">编辑</el-button><el-button link :disabled="scope.row.groupId <= 0" @click="testGroup(scope.row)">测试群消息</el-button><el-button link type="danger" @click="removeGroup(scope.row)">删除</el-button></template></el-table-column>
        </el-table>
        <p class="hint">Webhook 与加签密钥在服务端加密保存，接口只返回是否已配置。固定 @ 人员使用组织账号中的钉钉 UserID。</p>
      </el-card>

      <el-card v-for="source in [...sources, ...additionalSources]" :key="`${source.moduleKey}:${source.code}`" shadow="never">
        <template #header><strong>{{ source.name }}事件规则</strong></template>
        <el-table :data="eventRows(source.moduleKey, source.code)" border>
          <el-table-column prop="eventName" label="事件" width="140" />
          <el-table-column label="PLM 系统消息" min-width="210">
            <template #default="scope"><div class="event-channel"><el-switch v-model="scope.row.settings.system.enabled" /><el-checkbox-group v-model="scope.row.settings.system.recipients"><el-checkbox v-for="audience in audiences" :key="audience.value" :label="audience.value">{{audience.label}}</el-checkbox></el-checkbox-group></div></template>
          </el-table-column>
          <el-table-column label="钉钉机器人私信" min-width="210">
            <template #default="scope"><div class="event-channel"><el-switch v-model="scope.row.settings.private.enabled" /><el-checkbox-group v-model="scope.row.settings.private.recipients"><el-checkbox v-for="audience in audiences" :key="audience.value" :label="audience.value">{{audience.label}}</el-checkbox></el-checkbox-group></div></template>
          </el-table-column>
          <el-table-column label="群聊与 @" min-width="340">
            <template #default="scope"><div class="event-channel"><el-switch v-model="scope.row.settings.group.enabled" /><el-select v-model="scope.row.settings.group.groupIds" multiple collapse-tags placeholder="选择目标群"><el-option v-for="group in groups" :key="group.groupId" :value="group.groupId" :label="group.groupName" :disabled="!group.enabled" /></el-select><el-checkbox-group v-model="scope.row.settings.group.atRecipients"><el-checkbox v-for="audience in audiences" :key="audience.value" :label="audience.value">@{{audience.label}}</el-checkbox></el-checkbox-group></div></template>
          </el-table-column>
        </el-table>
      </el-card>

      <el-card shadow="never">
        <template #header><strong>最近钉钉投递记录</strong></template>
        <el-table :data="deliveries" border>
          <el-table-column prop="title" label="通知" min-width="170" />
          <el-table-column prop="recipientName" label="接收人" width="130" />
          <el-table-column prop="groupName" label="通知群" width="150" />
          <el-table-column prop="channel" label="渠道" width="150" />
          <el-table-column prop="status" label="状态" width="120" />
          <el-table-column prop="lastError" label="结果或错误" min-width="230" show-overflow-tooltip />
          <el-table-column label="时间" min-width="170"><template #default="scope">{{ formatDateTime(String(scope.row.createdAt || '')) }}</template></el-table-column>
          <el-table-column label="操作" width="85"><template #default="scope"><el-button v-if="scope.row.recordKind==='event' && ['failed','pending_review'].includes(String(scope.row.status))" link type="primary" @click="retry(scope.row)">重试</el-button></template></el-table-column>
        </el-table>
      </el-card>
      <footer><el-button type="primary" :loading="saving" @click="save">保存全局通知设置</el-button></footer>
    </main>

    <el-dialog v-model="groupEditorVisible" :title="groupDraft.groupId ? '编辑群机器人' : '添加群机器人'" width="620px" destroy-on-close>
      <el-form label-position="top">
        <el-form-item label="群配置名称"><el-input v-model="groupDraft.groupName" name="plm-notification-group-name" autocomplete="off" /></el-form-item>
        <el-form-item label="Webhook"><el-input v-model="groupDraft.webhook" name="plm-notification-group-webhook" type="password" show-password autocomplete="new-password" :placeholder="groupDraft.webhookConfigured ? '已保存，留空则保持不变' : '钉钉群机器人 Webhook'" /></el-form-item>
        <el-form-item label="加签密钥"><el-input v-model="groupDraft.signSecret" name="plm-notification-group-sign-secret" type="password" show-password autocomplete="new-password" :placeholder="groupDraft.signSecretConfigured ? '已保存，留空则保持不变' : '未启用加签时可留空'" /></el-form-item>
        <el-checkbox v-if="groupDraft.webhookConfigured" v-model="groupDraft.clearWebhook">清除已保存的 Webhook</el-checkbox>
        <el-checkbox v-if="groupDraft.signSecretConfigured" v-model="groupDraft.clearSignSecret">清除已保存的加签密钥</el-checkbox>
        <el-form-item label="固定 @ 人员"><el-select v-model="groupDraft.fixedAtUserIds" multiple filterable><el-option v-for="account in accountOptions" :key="account.userId" :label="account.label" :value="account.userId" :disabled="!account.dingtalkUserId" /></el-select></el-form-item>
        <el-form-item label="启用"><el-switch v-model="groupDraft.enabled" /></el-form-item>
      </el-form>
      <template #footer><el-button @click="groupEditorVisible=false">取消</el-button><el-button type="primary" @click="applyGroupDraft">应用</el-button></template>
    </el-dialog>
  </PageContainer>
</template>

<style scoped>
.notification-settings{display:flex;flex-direction:column;gap:14px}.switch-grid,.credential-grid{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:0 18px}.credential-form{position:relative}.credential-autofill-trap{position:absolute;left:-10000px;top:-10000px;width:1px;height:1px;overflow:hidden;opacity:0;pointer-events:none}.card-heading,.button-row{display:flex;align-items:center;justify-content:space-between;gap:12px}.button-row{justify-content:flex-start;margin-top:8px}.event-channel{display:flex;flex-direction:column;align-items:flex-start;gap:7px}.event-channel :deep(.el-checkbox-group){display:flex;flex-wrap:wrap}.event-channel :deep(.el-select){width:100%}.hint{margin:12px 0 0;color:var(--el-text-color-secondary)}footer{display:flex;justify-content:flex-end}@media(max-width:760px){.switch-grid,.credential-grid{grid-template-columns:1fr}}
</style>
