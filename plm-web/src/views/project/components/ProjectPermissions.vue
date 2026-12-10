<script setup lang="ts">
import { ref } from 'vue'
import { ElMessage } from 'element-plus'
import { t } from '@/locales'
import request, { unwrapResponse } from '@/api/request'
import { rolePermissionError } from '@/api/modules/rolePermissions'

interface Member { userId: number; displayName: string; departmentName: string; active: boolean }
interface Members { version: number; members: Member[] }
const props = defineProps<{ projectId: number; menuTrigger?: boolean }>()
const visible = ref(false)
const loading = ref(false)
const saving = ref(false)
const error = ref('')
const members = ref<Members>()
const candidates = ref<Member[]>([])
const selected = ref<number[]>([])
const removed = ref<number[]>([])
const config = { suppressErrorToast: true }
const api = () => `/projects/${props.projectId}/permissions`
let queryVersion = 0

async function open() {
  visible.value = true
  await loadMembers()
}
async function loadMembers() {
  const projectId = props.projectId
  loading.value = true
  error.value = ''
  try {
    const data = unwrapResponse<Members>(await request.get(`${api()}/members`, config))
    if (projectId !== props.projectId) return
    members.value = data
    removed.value = []
    selected.value = []
    await options('')
  } catch (cause) {
    if (projectId === props.projectId) error.value = rolePermissionError(cause, t('项目成员加载失败'))
  } finally {
    if (projectId === props.projectId) loading.value = false
  }
}
async function options(keyword: string) {
  const version = ++queryVersion
  const projectId = props.projectId
  try {
    const result = unwrapResponse<Member[]>(await request.get(`${api()}/member-options`, { ...config, params: { keyword } }))
    if (version === queryVersion && projectId === props.projectId) candidates.value = result
  } catch (cause) {
    if (version === queryVersion && projectId === props.projectId) error.value = rolePermissionError(cause, t('可添加成员查询失败'))
  }
}
async function saveMembers() {
  const before = members.value
  if (!before || saving.value) return
  const userIds = [...before.members.map(member => member.userId).filter(id => !removed.value.includes(id)), ...selected.value]
  saving.value = true
  error.value = ''
  try {
    await request.put(`${api()}/members`, { beforeVersion: before.version, userIds }, config)
    await loadMembers()
    ElMessage.success(t('项目成员已保存'))
  } catch (cause) {
    error.value = rolePermissionError(cause, t('项目成员保存失败'))
  } finally {
    saving.value = false
  }
}
defineExpose({ open })
</script>

<template>
  <el-button v-if="!menuTrigger" @click="open">{{ t('项目成员') }}</el-button>
  <el-dialog v-model="visible" :title="t('项目成员')" width="min(760px, 95vw)" :close-on-click-modal="false">
    <div v-loading="loading" class="project-permission-panel">
      <el-alert v-if="error" :title="error" type="error" :closable="false" />
      <p>{{ t('按成员的角色权限查看项目资料和附件。') }}</p>
      <el-select v-model="selected" multiple filterable remote :remote-method="options" :placeholder="t('选择内部账号')">
        <el-option v-for="member in candidates" :key="member.userId" :value="member.userId"
          :label="member.displayName + (member.departmentName ? ' · ' + member.departmentName : '')" />
      </el-select>
      <el-table v-if="members" :data="members.members" border row-key="userId"
        @selection-change="(rows: Member[]) => removed = rows.map(row => row.userId)">
        <el-table-column type="selection" width="42" />
        <el-table-column prop="displayName" :label="t('姓名')" min-width="140" />
        <el-table-column prop="departmentName" :label="t('部门 / 公司')" min-width="130" />
        <el-table-column :label="t('启用状态')" width="95"><template #default="{ row }">{{ t(row.active ? '启用' : '停用') }}</template></el-table-column>
      </el-table>
      <div class="project-permission-actions">
        <el-button :disabled="!members || !removed.length" :loading="saving" @click="saveMembers">{{ t('移除勾选成员并保存') }}</el-button>
        <el-button type="primary" :disabled="!members || !selected.length || !!removed.length" :loading="saving" @click="saveMembers">{{ t('添加成员') }}</el-button>
      </div>
    </div>
  </el-dialog>
</template>

<style scoped>
.project-permission-panel { display: grid; gap: 12px; min-height: 160px; }
.project-permission-panel p { margin: 0; color: var(--el-text-color-regular); }
.project-permission-actions { display: flex; justify-content: flex-end; flex-wrap: wrap; gap: 8px; }
.project-permission-actions .el-button { margin-left: 0; }
</style>
