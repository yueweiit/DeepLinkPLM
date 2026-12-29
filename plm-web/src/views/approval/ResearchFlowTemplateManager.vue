<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { ArrowDown, ArrowUp, Check, CopyDocument, Plus, VideoPlay, View } from '@element-plus/icons-vue'
import { t as uiText } from '@/locales'
import {
  copyResearchFlowTemplate,
  getResearchFlowTemplateOptions,
  getResearchFlowTemplatesAdmin,
  migrateLegacyResearchFlowTemplate,
  publishResearchFlowTemplate,
  saveResearchFlowTemplate,
  setDefaultResearchFlowTemplate,
  simulateResearchFlowTemplate,
  type ResearchFlowTemplateAdmin,
  type ResearchFlowTemplateAdminOptions,
  type ResearchFlowTemplateNode
} from '@/api/modules/productResearch'
import { copyWorkflowTemplate, getWorkflowTemplates } from '@/api/modules/approval'
import type { WorkflowTemplate } from '@/types/common'
import { useUserStore } from '@/stores/user'
import { formatDateTime } from '@/utils/format'

const loading = ref(false)
const saving = ref(false)
const drawer = ref(false)
const editingId = ref<number>()
const readOnly = ref(false)
const templates = ref<ResearchFlowTemplateAdmin[]>([])
const legacyTemplates = ref<WorkflowTemplate[]>([])
const legacySelected = ref<WorkflowTemplate>()
const legacyDrawer = ref(false)
const simulationVisible = ref(false)
const simulation = ref<any>()
const simulationCurrentStep = ref(1)
const simulationStatus = ref('pending')
const user = useUserStore()
const canWrite = computed(() => user.hasPermission('approval:write'))

const options = reactive<ResearchFlowTemplateAdminOptions>({ owners: [], nodeTypes: [], systemActions: [], legacyStages: [] })
const form = reactive<{ templateName: string; description: string; nodes: ResearchFlowTemplateNode[] }>({
  templateName: '',
  description: '',
  nodes: []
})

function newNode(stepNo: number): ResearchFlowTemplateNode {
  return {
    stepNo,
    nodeCode: `NODE_${stepNo}`,
    name: '新研发节点',
    nodeType: 'MANUAL',
    systemAction: '',
    legacyStages: [],
    description: '',
    ownerUserId: null,
    requiredMaterials: []
  }
}

async function reload() {
  loading.value = true
  try {
    const [rows, choice, legacy] = await Promise.all([
      getResearchFlowTemplatesAdmin(),
      canWrite.value ? getResearchFlowTemplateOptions() : Promise.resolve(options),
      getWorkflowTemplates()
    ])
    templates.value = rows
    Object.assign(options, choice)
    legacyTemplates.value = legacy
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : uiText('研发流程模板加载失败'))
  } finally {
    loading.value = false
  }
}

function newTemplate() {
  if (!canWrite.value) return
  editingId.value = undefined
  readOnly.value = false
  Object.assign(form, { templateName: '新品研发流程', description: '', nodes: [] })
  drawer.value = true
}

function edit(row: ResearchFlowTemplateAdmin) {
  if (!canWrite.value) return
  editingId.value = row.templateId
  readOnly.value = false
  Object.assign(form, JSON.parse(JSON.stringify(row)))
  drawer.value = true
}

function view(row: ResearchFlowTemplateAdmin) {
  editingId.value = row.templateId
  readOnly.value = true
  Object.assign(form, JSON.parse(JSON.stringify(row)))
  drawer.value = true
}

function move(index: number, delta: number) {
  const target = index + delta
  if (target < 0 || target >= form.nodes.length) return
  const [node] = form.nodes.splice(index, 1)
  form.nodes.splice(target, 0, node!)
  form.nodes.forEach((value, position) => { value.stepNo = position + 1 })
}

function addNode() {
  form.nodes.push(newNode(form.nodes.length + 1))
}

function removeNode(index: number) {
  form.nodes.splice(index, 1)
  form.nodes.forEach((value, position) => { value.stepNo = position + 1 })
}

async function save() {
  if (!canWrite.value) return
  if (saving.value) return
  if (!form.templateName.trim()) {
    ElMessage.warning(uiText('请填写流程名称'))
    return
  }
  if (form.nodes.length < 1) {
    ElMessage.warning(uiText('至少保留一个流程节点'))
    return
  }
  for (const node of form.nodes) {
    node.nodeCode = node.nodeCode.trim().toUpperCase().replace(/[^A-Z0-9_]/g, '_')
    if (!node.name.trim()) {
      ElMessage.warning(uiText('请填写全部节点名称'))
      return
    }
    if (node.nodeType === 'SYSTEM' && !node.systemAction) {
      ElMessage.warning(uiText('请选择系统节点对应的研发能力'))
      return
    }
  }
  saving.value = true
  try {
    const response = await saveResearchFlowTemplate({
      templateName: form.templateName,
      description: form.description,
      nodes: form.nodes.map((node, index) => ({
        ...node,
        stepNo: index + 1,
        requiredMaterials: (node.requiredMaterials || []).map(value => value.trim()).filter(Boolean)
      }))
    }, editingId.value)
    editingId.value = response.templateId
    ElMessage.success(uiText('新品研发流程草稿已保存'))
    await reload()
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : uiText('流程模板保存失败'))
  } finally {
    saving.value = false
  }
}

async function publish(row: ResearchFlowTemplateAdmin) {
  if (!canWrite.value) return
  try {
    await ElMessageBox.confirm(uiText('发布后，新建项目可选择该流程。已有项目继续使用保存的流程快照。'), uiText('发布研发流程'))
    await publishResearchFlowTemplate(row.templateId)
    ElMessage.success(uiText('研发流程已发布'))
    drawer.value = false
    await reload()
  } catch (error) {
    if (error !== 'cancel' && error !== 'close') ElMessage.error(error instanceof Error ? error.message : uiText('流程发布失败'))
  }
}

async function setDefault(row: ResearchFlowTemplateAdmin) {
  if (!canWrite.value) return
  try {
    await ElMessageBox.confirm(uiText('设为默认后，新建新品页面会优先选中该流程。'), uiText('设为默认流程'))
    await setDefaultResearchFlowTemplate(row.templateId)
    ElMessage.success(uiText('默认研发流程已更新'))
    await reload()
  } catch (error) {
    if (error !== 'cancel' && error !== 'close') ElMessage.error(error instanceof Error ? error.message : uiText('默认流程更新失败'))
  }
}

async function copy(row: ResearchFlowTemplateAdmin) {
  if (!canWrite.value) return
  try {
    const draft = await copyResearchFlowTemplate(row.templateId)
    await reload()
    edit(draft)
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : uiText('流程复制失败'))
  }
}

async function simulate(row: ResearchFlowTemplateAdmin) {
  try {
    simulation.value = await simulateResearchFlowTemplate(row.templateId)
    resetSimulation()
    simulationVisible.value = true
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : uiText('流程模拟失败'))
  }
}

function viewLegacy(row: WorkflowTemplate) {
  legacySelected.value = row
  legacyDrawer.value = true
}

async function copyLegacy(row: WorkflowTemplate) {
  if (!canWrite.value || !row.workflowTemplateId) return
  try {
    await copyWorkflowTemplate(row.workflowTemplateId, row.flowType)
    ElMessage.success(uiText('旧版兼容模板已复制'))
    await reload()
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : uiText('旧版模板复制失败'))
  }
}

async function migrateLegacy(row: WorkflowTemplate) {
  if (!canWrite.value || !row.workflowTemplateId) return
  try {
    await ElMessageBox.confirm(uiText('迁移会创建一条新的五阶段新品研发流程，旧模板和历史项目保持不变。'), uiText('迁移旧研发模板'))
    const migrated = await migrateLegacyResearchFlowTemplate(row.workflowTemplateId)
    ElMessage.success(uiText('已创建新品研发流程草稿'))
    await reload()
    edit(migrated)
  } catch (error) {
    if (error !== 'cancel' && error !== 'close') ElMessage.error(error instanceof Error ? error.message : uiText('旧版模板迁移失败'))
  }
}

const simulationSteps = computed(() => Array.isArray(simulation.value?.simulation?.steps) ? simulation.value.simulation.steps : [])

function approveSimulation() {
  if (simulationCurrentStep.value < simulationSteps.value.length) simulationCurrentStep.value += 1
  else simulationStatus.value = 'approved'
}

function rejectSimulation() {
  simulationStatus.value = 'rejected'
}

function resetSimulation() {
  simulationCurrentStep.value = 1
  simulationStatus.value = 'pending'
}

onMounted(reload)
</script>

<template>
  <section class="research-flow-manager" v-loading="loading">
    <header class="actions">
      <div>
        <h2>{{ uiText('新品研发流程模板') }}</h2>
        <p>{{ uiText('配置新品开发阶段。项目创建时选择已发布模板，并固定保存所选版本。旧研发时间线模板在下方兼容展示。') }}</p>
      </div>
      <el-button v-if="canWrite" type="primary" :icon="Plus" @click="newTemplate">{{ uiText('新建流程') }}</el-button>
    </header>
    <el-table :data="templates" border>
      <el-table-column prop="templateName" :label='uiText("流程名称")' min-width="220" />
      <el-table-column prop="versionNo" :label='uiText("版本")' width="80" />
      <el-table-column :label='uiText("节点")' width="80"><template #default="scope">{{ scope.row.nodes?.length || 0 }}</template></el-table-column>
      <el-table-column :label='uiText("状态")' width="120"><template #default="scope"><el-tag :type="scope.row.status === 'published' ? 'success' : 'info'">{{ scope.row.status === 'published' ? uiText('已发布') : uiText('草稿') }}</el-tag><el-tag v-if="scope.row.defaultFlag" type="warning" class="default">{{ uiText('默认') }}</el-tag></template></el-table-column>
      <el-table-column :label='uiText("更新时间")' min-width="170"><template #default="scope">{{ formatDateTime(scope.row.updatedAt) }}</template></el-table-column>
      <el-table-column :label='uiText("操作")' width="370" fixed="right">
        <template #default="scope">
          <el-button link type="primary" :icon="View" @click="view(scope.row)">{{ uiText('查看') }}</el-button>
          <el-button v-if="canWrite && scope.row.status === 'draft'" link @click="edit(scope.row)">{{ uiText('编辑') }}</el-button>
          <el-button v-if="canWrite" link :icon="CopyDocument" @click="copy(scope.row)">{{ uiText('复制并编辑') }}</el-button>
          <el-button v-if="canWrite && scope.row.status === 'draft'" link type="success" :icon="Check" @click="publish(scope.row)">{{ uiText('发布') }}</el-button>
          <el-button v-if="canWrite && scope.row.status === 'published' && !scope.row.defaultFlag" link type="warning" @click="setDefault(scope.row)">{{ uiText('设为默认') }}</el-button>
          <el-button link :icon="VideoPlay" @click="simulate(scope.row)">{{ uiText('模拟流程') }}</el-button>
        </template>
      </el-table-column>
    </el-table>
    <section class="legacy-section">
      <header class="section-heading">
        <div>
          <h3>{{ uiText('旧版研发时间线模板（兼容）') }}</h3>
          <p>{{ uiText('旧模板和历史项目继续保留原数据。新项目请使用上方新品研发流程。') }}</p>
        </div>
      </header>
      <el-table :data="legacyTemplates" border>
        <el-table-column prop="templateName" :label='uiText("模板名称")' min-width="220" />
        <el-table-column prop="flowTypeName" :label='uiText("流程线")' min-width="120">
          <template #default="scope">{{ scope.row.flowType === 'product_line' ? uiText('新产品线') : uiText('新型号线') }}</template>
        </el-table-column>
        <el-table-column prop="versionNo" :label='uiText("版本")' width="90" />
        <el-table-column :label='uiText("节点")' width="80"><template #default="scope">{{ scope.row.nodes?.length || 0 }}</template></el-table-column>
        <el-table-column :label='uiText("状态")' width="120"><template #default="scope"><el-tag type="info">{{ uiText('兼容模板') }}</el-tag></template></el-table-column>
        <el-table-column :label='uiText("操作")' width="300" fixed="right">
          <template #default="scope">
            <el-button link type="primary" :icon="View" @click="viewLegacy(scope.row)">{{ uiText('查看') }}</el-button>
            <el-button v-if="canWrite" link :icon="CopyDocument" @click="copyLegacy(scope.row)">{{ uiText('复制旧模板') }}</el-button>
            <el-button v-if="canWrite" link type="success" @click="migrateLegacy(scope.row)">{{ uiText('迁移为新品流程') }}</el-button>
          </template>
        </el-table-column>
      </el-table>
    </section>
  </section>

  <el-drawer v-model="drawer" :title="readOnly ? uiText('查看新品研发流程') : editingId ? uiText('编辑新品研发流程') : uiText('新建新品研发流程')" size="min(980px,96vw)" :close-on-click-modal="false">
    <el-form label-position="top" :disabled="readOnly">
      <div class="grid"><el-form-item :label='uiText("流程名称")'><el-input v-model="form.templateName" maxlength="128" /></el-form-item><el-form-item :label='uiText("说明")'><el-input v-model="form.description" maxlength="1000" /></el-form-item></div>
      <header class="node-heading"><h3>{{ uiText('开发节点配置') }}</h3><el-button v-if="!readOnly" :icon="Plus" @click="addNode">{{ uiText('添加节点') }}</el-button></header>
      <el-empty v-if="!form.nodes.length" :description='uiText("暂无节点，请添加开发节点")' />
      <article v-for="(node,index) in form.nodes" :key="node.nodeCode + '-' + index" class="node-card">
        <header><strong>{{ uiText('节点') }} {{ index + 1 }}</strong><div v-if="!readOnly"><el-button link :icon="ArrowUp" :disabled="index === 0" @click="move(index,-1)" /><el-button link :icon="ArrowDown" :disabled="index === form.nodes.length - 1" @click="move(index,1)" /><el-button link type="danger" @click="removeNode(index)">{{ uiText('删除') }}</el-button></div></header>
        <div class="grid"><el-form-item :label='uiText("节点名称")' required><el-input v-model="node.name" maxlength="128" /></el-form-item><el-form-item :label='uiText("节点编码")' required><el-input v-model="node.nodeCode" maxlength="96" /></el-form-item><el-form-item :label='uiText("节点类型")'><el-select v-model="node.nodeType" @change="node.systemAction='' "><el-option v-for="item in options.nodeTypes" :key="item.value" :label="item.label" :value="item.value" /></el-select></el-form-item><el-form-item v-if="node.nodeType === 'SYSTEM'" :label='uiText("系统研发办理能力")' required><el-select v-model="node.systemAction"><el-option v-for="item in options.systemActions" :key="item.value" :label="item.label" :value="item.value" /></el-select></el-form-item><el-form-item :label='uiText("负责人")'><el-select v-model="node.ownerUserId" clearable filterable><el-option v-for="item in options.owners" :key="item.userId" :label="item.name" :value="item.userId" /></el-select></el-form-item><el-form-item :label='uiText("对应的系统研发阶段")' required><el-select v-model="node.legacyStages" multiple collapse-tags><el-option v-for="stage in options.legacyStages" :key="stage.value" :label="stage.label" :value="stage.value" /></el-select></el-form-item><el-form-item class="wide" :label='uiText("节点说明")'><el-input v-model="node.description" maxlength="1000" /></el-form-item><el-form-item class="wide" :label='uiText("必需资料，使用逗号分隔")'><el-input :model-value="node.requiredMaterials.join('，')" @update:model-value="(value: unknown) => node.requiredMaterials = String(value || '').split(/[，,]/).map((item: string) => item.trim()).filter(Boolean)" /></el-form-item></div>
      </article>
      <el-alert :title='uiText("每个节点须关联至少一个现有研发阶段，所有八项研发能力需要被流程完整覆盖。人工节点会在对应资料完成后由负责人登记完成。")' type="info" :closable="false" />
    </el-form>
    <template #footer><el-button @click="drawer = false">{{ uiText(readOnly ? '关闭' : '取消') }}</el-button><el-button v-if="!readOnly" :loading="saving" @click="save">{{ uiText('保存草稿') }}</el-button></template>
  </el-drawer>

  <el-dialog v-model="simulationVisible" :title='uiText("新品研发流程模拟")' width="min(760px,94vw)">
    <template v-if="simulation">
      <el-alert :type="simulationStatus === 'approved' ? 'success' : simulationStatus === 'rejected' ? 'error' : 'info'" :closable="false" :title="simulationStatus === 'approved' ? uiText('模拟流程已完成') : simulationStatus === 'rejected' ? uiText('模拟流程已退回') : `${uiText('当前模拟节点')} ${simulationCurrentStep}`" />
      <el-timeline class="simulation-timeline"><el-timeline-item v-for="(step,index) in simulationSteps" :key="step.nodeCode" :type="index + 1 < simulationCurrentStep || simulationStatus === 'approved' ? 'success' : index + 1 === simulationCurrentStep ? 'primary' : 'info'"><strong>{{ step.name }}</strong><p>{{ step.nodeType === 'MANUAL' ? uiText('人工完成节点') : step.systemAction }}</p><small>{{ (step.requiredMaterials || []).join('、') || uiText('无必需资料') }}</small></el-timeline-item></el-timeline>
    </template>
    <template #footer><el-button @click="simulationVisible = false">{{ uiText('关闭') }}</el-button><el-button v-if="simulationStatus === 'pending'" type="danger" @click="rejectSimulation">{{ uiText('模拟退回') }}</el-button><el-button v-if="simulationStatus === 'pending'" type="primary" @click="approveSimulation">{{ simulationCurrentStep < simulationSteps.length ? uiText('模拟完成当前节点') : uiText('模拟完成流程') }}</el-button></template>
  </el-dialog>

  <el-drawer v-model="legacyDrawer" :title='uiText("查看旧版研发时间线模板")' size="min(980px,96vw)">
    <template v-if="legacySelected">
      <el-descriptions border :column="1">
        <el-descriptions-item :label='uiText("模板名称")'>{{ legacySelected.templateName }}</el-descriptions-item>
        <el-descriptions-item :label='uiText("流程线")'>{{ legacySelected.flowType === 'product_line' ? uiText('新产品线') : uiText('新型号线') }}</el-descriptions-item>
        <el-descriptions-item :label='uiText("版本")'>{{ legacySelected.versionNo }}</el-descriptions-item>
        <el-descriptions-item :label='uiText("说明")'>{{ legacySelected.description || uiText('暂无说明') }}</el-descriptions-item>
      </el-descriptions>
      <el-table :data="legacySelected.nodes" border class="legacy-nodes">
        <el-table-column prop="stepNo" :label='uiText("顺序")' width="80" />
        <el-table-column prop="nodeCode" :label='uiText("节点编码")' min-width="220" />
        <el-table-column prop="nodeName" :label='uiText("节点名称")' min-width="180" />
        <el-table-column prop="stageName" :label='uiText("阶段")' min-width="160" />
        <el-table-column prop="requiredFileCategory" :label='uiText("必传资料")' min-width="140" />
      </el-table>
    </template>
  </el-drawer>
</template>

<style scoped>
.research-flow-manager{display:flex;flex-direction:column;gap:12px}.actions,.node-heading,.node-card>header,.section-heading{display:flex;align-items:center;justify-content:space-between;gap:12px}.actions h2,.section-heading h3{margin:0;font-size:18px}.actions p,.section-heading p{margin:4px 0;color:var(--el-text-color-secondary)}.default{margin-left:6px}.grid{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:0 16px}.wide{grid-column:1/-1}.node-heading{margin:6px 0}.node-heading h3{margin:0}.node-card{padding:12px;margin:10px 0;border:1px solid var(--el-border-color-light);border-radius:6px}.node-card>header{margin-bottom:8px}.simulation-timeline{margin:18px 0 4px}.legacy-section{display:flex;flex-direction:column;gap:8px;margin-top:20px;padding-top:18px;border-top:1px solid var(--el-border-color-light)}.legacy-nodes{margin-top:16px}@media(max-width:700px){.grid{grid-template-columns:1fr}.wide{grid-column:auto}.actions,.section-heading{align-items:flex-start;flex-direction:column}}
</style>
