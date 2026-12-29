<script setup lang="ts">
import { useUserStore } from '@/stores/user'
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { t as uiText } from '@/locales'
import { formatDateTime } from '@/utils/format'
import ErpGroupPicker from './ErpGroupPicker.vue'
import {
  confirmErpPreview, erpCatalogJobs, erpCatalogSources, erpCatalogStatus, previewErpGroup, previewErpItems, retryErpJob,
  type ErpAction, type ErpGroupMode, type ErpItemSelection, type ErpJob,
  type ErpPreview, type ErpSourceKind, type ErpSourceRow,
} from '@/api/modules/erpCatalogSync'

const itemKinds: { value: ErpSourceKind; label: string }[] = [
  { value: 'MATERIAL', label: '库存物料' },
  { value: 'FINISHED', label: '已发布成品' },
  { value: 'SEMI_FINISHED', label: '已确认半成品' },
  { value: 'MOLD', label: '模具编码' },
]
const groupKinds: { value: ErpSourceKind; label: string }[] = [
  { value: 'INVENTORY_GROUP', label: '库存物料组' },
  { value: 'MATERIAL', label: '库存物料组（按物料查找）' },
  { value: 'PRODUCT_GROUP', label: '产品父组' },
  { value: 'FINISHED', label: '成品工序组（按成品查找）' },
  { value: 'SEMI_FINISHED', label: '半成品工序组（按半成品查找）' },
  { value: 'MOLD', label: '模具材质组（按模具查找）' },
]
const actions: Record<ErpAction, string> = {
  LINK_GROUP: '关联已有物料组', CREATE_GROUP: '新建物料组', UPDATE_GROUP: '修改物料组',
  LINK_ITEM: '关联已有物料', CREATE_ITEM: '新建物料', UPDATE_ITEM: '按 PLM 资料修正 ERP 物料',
}
const states: Record<ErpJob['state'], string> = {
  queued: '待发送', running: '发送中', succeeded: '已核对回执', review: '待核对', failed: '失败待重试',
}
const flow = ref<'items' | 'groups'>('items')
const kind = ref<ErpSourceKind>('MATERIAL')
const query = ref('')
const submittedQuery = ref('')
const sourcePage = ref(1)
const sources = ref<ErpSourceRow[]>([])
const moreSources = ref(false)
const sourceBusy = ref(false)
const selection = ref<ErpSourceRow[]>([])
const itemEdits = ref<Record<string, { stockUnit: string; includeSpecification: boolean }>>({})
const groupSource = ref<ErpSourceRow>()
const groupMode = ref<ErpGroupMode>('LINK')
const groupName = ref('')
const groupParent = ref('')
const connection = ref<{ enabled: boolean; configured: boolean }>()
const preview = ref<ErpPreview>()
const formBusy = ref(false)
const formError = ref('')
const jobs = ref<ErpJob[]>([])
const jobPage = ref(1)
const moreJobs = ref(false)
const jobBusy = ref(false)
const jobError = ref('')
const retrying = ref('')
let sourceRequest = 0
let jobRequest = 0
let formRevision = 0
let poll: number | undefined

const enabled = computed(() => !!connection.value?.enabled && connection.value.configured)
const availableKinds = computed(() => flow.value === 'items' ? itemKinds : groupKinds)
const chosenGroup = computed(() => groupSource.value?.source.group)
const user = useUserStore()
const canWrite = computed(() => user.hasPermission('integration:write'))
const canPreview = computed(() => canWrite.value && !formBusy.value && enabled.value && (flow.value === 'items'
  ? selection.value.length > 0 && selection.value.length <= 10
  : !!chosenGroup.value && (groupMode.value !== 'UPDATE' || !!groupSource.value?.erpGroup)))

function errorMessage(error: unknown, fallback: string) {
  return error instanceof Error ? error.message : uiText(fallback)
}

function invalidatePreview() {
  ++formRevision
  preview.value = undefined
  formError.value = ''
}

watch([selection, itemEdits, groupSource, groupMode, groupName, groupParent], invalidatePreview, { deep: true, flush: 'sync' })

function rowId(row: ErpSourceRow) {
  return `${row.source.kind}:${row.source.id}`
}

function selectItems(rows: ErpSourceRow[]) {
  selection.value = rows
  itemEdits.value = Object.fromEntries(rows.map(row => {
    const key = rowId(row)
    return [key, itemEdits.value[key] || { stockUnit: row.source.unit, includeSpecification: false }]
  }))
}

async function loadSources(page = 1, keepGroup = false) {
  const requestId = ++sourceRequest
  sourcePage.value = page
  sources.value = []
  moreSources.value = false
  selectItems([])
  if (!keepGroup) groupSource.value = undefined
  invalidatePreview()
  sourceBusy.value = true
  try {
    const result = await erpCatalogSources(kind.value, submittedQuery.value, page)
    if (requestId === sourceRequest) {
      sources.value = result.rows
      moreSources.value = result.hasMore
    }
  } catch (error) {
    if (requestId === sourceRequest) formError.value = errorMessage(error, '读取 PLM 资料失败')
  } finally {
    if (requestId === sourceRequest) sourceBusy.value = false
  }
}

function search() {
  submittedQuery.value = query.value.trim()
  void loadSources()
}

function changeFlow() {
  kind.value = flow.value === 'items' ? 'MATERIAL' : 'INVENTORY_GROUP'
  changeKind()
}

function changeKind() {
  query.value = ''
  search()
}

function selectGroup(row: ErpSourceRow) {
  groupSource.value = row
  groupMode.value = 'LINK'
  setGroupMode()
}

function configureGroup(row: ErpSourceRow) {
  flow.value = 'groups'
  kind.value = row.source.kind
  query.value = row.source.code
  submittedQuery.value = query.value
  selectGroup(row)
  void loadSources(1, true)
}

function setGroupMode() {
  const group = chosenGroup.value
  groupParent.value = ''
  groupName.value = groupMode.value === 'LINK' ? groupSource.value?.erpGroup || ''
    : groupMode.value === 'CREATE' && group ? `${group.code} ${group.label}`.trim() : ''
}

async function check() {
  if (!canPreview.value) return
  invalidatePreview()
  const revision = formRevision
  formBusy.value = true
  try {
    let result: ErpPreview
    if (flow.value === 'groups' && groupSource.value) {
      const { kind, id } = groupSource.value.source
      result = await previewErpGroup({ source: { kind, id }, mode: groupMode.value,
        erpName: groupName.value || '', parent: groupParent.value || '' })
    } else {
      const items: ErpItemSelection[] = selection.value.map(row => {
        const { kind, id } = row.source
        return { source: { kind, id }, ...itemEdits.value[rowId(row)] }
      })
      result = await previewErpItems(items)
    }
    if (revision === formRevision) preview.value = result
  } catch (error) {
    if (revision === formRevision) formError.value = errorMessage(error, 'ERP 同步预览失败')
  } finally {
    formBusy.value = false
  }
}

async function submit() {
  const previewId = preview.value?.previewId
  if (!previewId || formBusy.value || !enabled.value) return
  formBusy.value = true
  try {
    const result = await confirmErpPreview(previewId)
    ElMessage.success(`${uiText('已提交 ERP 同步任务')} ${result.submitted}`)
    invalidatePreview()
    await loadJobs(1)
  } catch (error) {
    formError.value = errorMessage(error, '提交 ERP 同步失败')
  } finally {
    formBusy.value = false
  }
}

async function loadJobs(page = jobPage.value) {
  const requestId = ++jobRequest
  jobBusy.value = true
  jobError.value = ''
  try {
    const result = await erpCatalogJobs(page)
    if (requestId !== jobRequest) return
    jobs.value = result.rows
    moreJobs.value = result.hasMore
    jobPage.value = page
  } catch (error) {
    if (requestId === jobRequest) jobError.value = errorMessage(error, '查询 ERP 同步任务失败')
  } finally {
    if (requestId === jobRequest) jobBusy.value = false
  }
}

async function retry(row: ErpJob, absenceConfirmed = false) {
  if (retrying.value) return
  retrying.value = row.id
  try {
    if (absenceConfirmed) {
      try {
        await ElMessageBox.confirm(
          uiText('请先在 ERP 核对本次请求的实际建档结果。站点使用自动编号时，也要检查新生成的编码。'),
          uiText('确认 ERP 未建档'),
          { type: 'warning', confirmButtonText: uiText('确认未建档并重发'), cancelButtonText: uiText('取消') },
        )
      } catch {
        return
      }
    }
    await retryErpJob(row.id, absenceConfirmed)
    await loadJobs()
  } catch (error) {
    jobError.value = errorMessage(error, '重试 ERP 同步失败')
  } finally {
    retrying.value = ''
  }
}

onMounted(async () => {
  void loadSources()
  void loadJobs()
  poll = window.setInterval(() => {
    if (!jobBusy.value && jobPage.value === 1 && jobs.value.some(row => row.state === 'queued' || row.state === 'running')) void loadJobs()
  }, 5000)
  try {
    connection.value = await erpCatalogStatus()
  } catch (error) {
    formError.value = errorMessage(error, '读取 ERP 同步配置失败')
  }
})
onBeforeUnmount(() => window.clearInterval(poll))
</script>

<template>
  <section class="erp-page">
    <header class="section-heading">
      <h2>{{ uiText('ERP 主数据同步') }}</h2>
      <el-tag v-if="enabled" type="success">{{ uiText('已启用') }}</el-tag>
    </header>
    <el-alert v-if="connection && !enabled" type="warning" :closable="false"
      :title="uiText(connection.enabled ? 'ERPNext 连接配置不完整' : 'ERP 主数据同步未启用')" />
    <div class="erp-section">
      <el-radio-group v-model="flow" :disabled="formBusy" @change="changeFlow">
        <el-radio-button value="items">{{ uiText('物料与模具') }}</el-radio-button>
        <el-radio-button value="groups">{{ uiText('物料组') }}</el-radio-button>
      </el-radio-group>
      <form class="toolbar" @submit.prevent="search">
        <el-select v-model="kind" :disabled="formBusy" :aria-label="uiText('资料类型')" @change="changeKind">
          <el-option v-for="entry in availableKinds" :key="entry.value" :value="entry.value" :label="uiText(entry.label)" />
        </el-select>
        <el-input v-model="query" maxlength="140" clearable :disabled="formBusy" :placeholder="uiText('输入编码或名称搜索')" />
        <el-button native-type="submit" :disabled="formBusy" :loading="sourceBusy">{{ uiText('查询') }}</el-button>
      </form>
      <el-table :key="flow" v-loading="sourceBusy" :data="sources" :row-key="rowId" border @selection-change="selectItems">
        <el-table-column v-if="flow === 'items'" type="selection" width="46" :selectable="() => !formBusy" />
        <el-table-column :label="uiText('PLM 编码')" min-width="145">
          <template #default="{ row }">{{ (flow === 'groups' ? row.source.group?.code : row.source.code) || '—' }}</template>
        </el-table-column>
        <el-table-column :label="uiText('名称')" min-width="215">
          <template #default="{ row }">{{ row.source.label }}</template>
        </el-table-column>
        <el-table-column :label="uiText('ERP 物料组')" min-width="185">
          <template #default="{ row }">{{ row.erpGroup || (row.source.group ? uiText('待关联') : uiText('缺少物料组')) }}</template>
        </el-table-column>
        <el-table-column :label="uiText('操作')" width="100">
          <template #default="{ row }">
            <el-button v-if="flow === 'groups'" link type="primary" :disabled="!row.source.group || formBusy" @click="selectGroup(row)">
              {{ uiText('选取') }}
            </el-button>
            <el-button v-else-if="row.source.group && !row.erpGroup" link type="primary" :disabled="formBusy" @click="configureGroup(row)">
              {{ uiText('关联分组') }}
            </el-button>
          </template>
        </el-table-column>
      </el-table>
      <div v-if="sourcePage > 1 || moreSources" class="paging">
        <el-button :disabled="sourcePage === 1 || sourceBusy || formBusy" @click="loadSources(sourcePage - 1)">{{ uiText('上一页') }}</el-button>
        <span>{{ sourcePage }}</span>
        <el-button :disabled="!moreSources || sourceBusy || formBusy" @click="loadSources(sourcePage + 1)">{{ uiText('下一页') }}</el-button>
      </div>
      <div v-if="flow === 'groups' && chosenGroup" class="erp-form">
        <h3>{{ chosenGroup.code }} · {{ chosenGroup.label }}</h3>
        <el-form label-position="top" :disabled="formBusy || !enabled">
          <el-form-item :label="uiText('办理方式')">
            <el-radio-group v-model="groupMode" @change="setGroupMode">
              <el-radio value="LINK">{{ uiText('关联已有') }}</el-radio>
              <el-radio value="CREATE" :disabled="!!groupSource?.erpGroup">{{ uiText('新建') }}</el-radio>
              <el-radio value="UPDATE" :disabled="!groupSource?.erpGroup">{{ uiText('改名或换父组') }}</el-radio>
            </el-radio-group>
          </el-form-item>
          <el-form-item :label="uiText(groupMode === 'UPDATE' ? '新组名（可选）' : 'ERP 物料组')">
            <ErpGroupPicker v-if="groupMode === 'LINK'" v-model="groupName" :branch="chosenGroup.branch" :hint="chosenGroup.code" :disabled="formBusy || !enabled" />
            <el-input v-else v-model="groupName" maxlength="140" :placeholder="groupSource?.erpGroup" />
          </el-form-item>
          <el-form-item v-if="groupMode !== 'LINK'" :label="uiText(groupMode === 'UPDATE' ? '新父组（可选）' : '上级物料组')">
            <ErpGroupPicker v-model="groupParent" :branch="true" :disabled="formBusy || !enabled" />
          </el-form-item>
        </el-form>
      </div>
      <div v-if="flow === 'items' && selection.length" class="erp-form">
        <h3>{{ uiText('本批物料') }} · {{ selection.length }}</h3>
        <el-alert v-if="selection.length > 10" :title="uiText('每批最多预览 10 条物料')" type="warning" :closable="false" />
        <div v-for="row in selection.slice(0, 10)" :key="rowId(row)" class="item-edit">
          <strong>{{ row.source.code }}</strong>
          <el-input v-model="itemEdits[rowId(row)].stockUnit" maxlength="140" :disabled="formBusy"
            :aria-label="uiText('ERP 库存单位')" :placeholder="uiText('ERP 库存单位')" />
          <el-checkbox v-if="row.source.specification" v-model="itemEdits[rowId(row)].includeSpecification" :disabled="formBusy">
            {{ uiText('同步规格') }}
          </el-checkbox>
        </div>
      </div>
      <el-alert v-if="formError" :title="formError" type="error" :closable="false" />
      <div class="toolbar">
        <el-button :disabled="!canPreview" :loading="formBusy && !preview" @click="check">{{ uiText('预览同步') }}</el-button>
        <el-button v-if="canWrite && preview?.previewId" type="primary" :disabled="formBusy || !enabled" :loading="formBusy"
          @click="submit">{{ uiText('确认提交') }} ({{ preview.readyCount }})</el-button>
      </div>
      <el-table v-if="preview" :data="preview.rows" border>
        <el-table-column prop="code" :label="uiText('PLM 编码')" min-width="145" />
        <el-table-column :label="uiText('同步操作')" min-width="165">
          <template #default="{ row }">{{ uiText(row.action ? actions[row.action as ErpAction] : '待核对') }}</template>
        </el-table-column>
        <el-table-column :label="uiText('ERP 物料组')" min-width="185">
          <template #default="{ row }">{{ row.previousKey && row.previousKey !== row.group ? row.previousKey + ' → ' : '' }}{{ row.group }}</template>
        </el-table-column>
        <el-table-column prop="parent" :label="uiText('上级物料组')" min-width="145" />
        <el-table-column prop="unit" :label="uiText('ERP 库存单位')" min-width="130" />
        <el-table-column prop="specification" :label="uiText('规格')" min-width="100" />
        <el-table-column prop="issue" :label="uiText('核对说明')" min-width="190" />
      </el-table>
    </div>
    <div class="erp-section">
      <header class="section-heading">
        <h3>{{ uiText('同步任务与回执') }}</h3>
        <el-button :loading="jobBusy" @click="loadJobs()">{{ uiText('刷新') }}</el-button>
      </header>
      <el-alert v-if="jobError" :title="jobError" type="error" :closable="false" />
      <el-table v-loading="jobBusy" :data="jobs" border>
        <el-table-column prop="code" :label="uiText('PLM 编码')" min-width="145" />
        <el-table-column :label="uiText('同步操作')" width="150">
          <template #default="{ row }">{{ uiText(actions[row.action as ErpAction]) }}</template>
        </el-table-column>
        <el-table-column :label="uiText('状态')" width="110">
          <template #default="{ row }">{{ uiText(states[row.state as ErpJob['state']]) }}</template>
        </el-table-column>
        <el-table-column :label="uiText('ERP 主键')" min-width="155">
          <template #default="{ row }">
            {{ row.result?.previousKey && row.result.previousKey !== row.result.erpKey ? row.result.previousKey + ' → ' : '' }}{{ row.result?.erpKey || '' }}
          </template>
        </el-table-column>
        <el-table-column prop="result.note" :label="uiText('核对说明')" min-width="245" />
        <el-table-column prop="actor" :label="uiText('提交人')" width="110" />
        <el-table-column :label="uiText('更新时间')" width="155">
          <template #default="{ row }">{{ formatDateTime(row.updatedAt) }}</template>
        </el-table-column>
        <el-table-column :label="uiText('操作')" width="185">
          <template #default="{ row }">
            <template v-if="canWrite && row.state === 'failed'">
              <el-button link type="primary" :loading="retrying === row.id" :disabled="!enabled" @click="retry(row)">
                {{ uiText(row.result?.needsItemCheck ? '核对结果' : '重试') }}
              </el-button>
              <el-button v-if="row.result?.needsItemCheck" link type="warning" :disabled="!enabled || !!retrying"
                @click="retry(row, true)">{{ uiText('确认后重发') }}</el-button>
            </template>
          </template>
        </el-table-column>
      </el-table>
      <div v-if="jobPage > 1 || moreJobs" class="paging">
        <el-button :disabled="jobPage === 1 || jobBusy" @click="loadJobs(jobPage - 1)">{{ uiText('上一页') }}</el-button>
        <span>{{ jobPage }}</span>
        <el-button :disabled="!moreJobs || jobBusy" @click="loadJobs(jobPage + 1)">{{ uiText('下一页') }}</el-button>
      </div>
    </div>
  </section>
</template>

<style scoped>
.erp-page, .erp-section, .erp-form { display: grid; gap: 14px; min-width: 0; }
.erp-section { padding: 16px; border: 1px solid var(--el-border-color-light); border-radius: 8px; background: var(--el-bg-color); }
.section-heading, .toolbar, .paging, .item-edit { display: flex; flex-wrap: wrap; align-items: center; gap: 10px; }
.section-heading h2, .section-heading h3, .erp-form h3 { margin: 0; }
.toolbar > .el-select { width: min(240px, 100%); }
.toolbar > .el-input { width: min(320px, 100%); }
.erp-form { padding: 12px; background: var(--el-fill-color-light); border-radius: 6px; }
.erp-form .el-form { max-width: 540px; }
.item-edit strong { min-width: 145px; overflow-wrap: anywhere; }
.item-edit .el-input { width: min(220px, 100%); }
@media (max-width: 767px) {
  .erp-section { padding: 10px; }
  .toolbar > .el-select, .toolbar > .el-input { width: 100%; }
}
</style>
