<script setup lang="ts">
import { computed, defineAsyncComponent, ref } from 'vue'
import { ArrowDown, ArrowUp, Delete, Plus, Rank } from '@element-plus/icons-vue'
import { ElMessage } from 'element-plus'
import type { ProcessOperationMasterVO, ProcessRouteSavePayload } from '@/api/modules/process'
import { WorkspaceDialog } from '@/layout/workspaceOverlay'
import { t } from '@/locales'
import OperationMasterDialog from './OperationMasterDialog.vue'
import { connectSteps, hasLinkRule, insertStep, isSimpleSequence, linkKey, masterDragType, moveStep, removeStep,
  type DraftLink, type DraftStep, type Point, type RouteMode, type RuleSide } from '../routeDraftGraph'

const Canvas = defineAsyncComponent(() => import('./RouteEditCanvas.vue'))
const props = defineProps<{
  route: ProcessRouteSavePayload; masters: ProcessOperationMasterVO[]; allowCreateMaster: boolean
  makeStep: (master: ProcessOperationMasterVO) => DraftStep
}>()
const emit = defineEmits<{ masterCreated: [master: ProcessOperationMasterVO] }>()
const mode = defineModel<RouteMode>('mode', { required: true })
const selected = ref<string>(), selectedLink = ref<string>(), search = ref('')
const masterDialog = ref(false), dragging = ref<string>()
const ruleInsert = ref<{ master: ProcessOperationMasterVO; point: Point; link: DraftLink }>()
const ruleSide = ref<RuleSide>()
const step = computed(() => props.route.operations.find(node => node.nodeCode === selected.value))
const edge = computed(() => props.route.edges?.find(link => linkKey(link) === selectedLink.value))
const sequential = computed(() => isSimpleSequence(props.route))
const names = computed(() => new Map(props.route.operations.map(n => [n.nodeCode, stepLabel(n.processName, n.operationCode)])))
const duplicateNames = computed(() => {
  const codes = new Map<string,string>(), duplicates = new Set<string>()
  function include(name: string, code?: string | null) {
    if (!code) return
    if (codes.has(name) && codes.get(name) !== code) duplicates.add(name)
    codes.set(name, code)
  }
  props.masters.forEach(m => include(m.processName, m.processCode))
  props.route.operations.forEach(n => include(n.processName, n.operationCode))
  return duplicates
})
function stepLabel(name: string, code?: string | null) {
  return code && duplicateNames.value.has(name) ? name + ' · ' + code : name
}
const library = computed(() => {
  const keyword = search.value.trim().toLocaleLowerCase()
  return props.masters.filter(m => (m.processName + ' ' + m.processCode).toLocaleLowerCase().includes(keyword))
})
function select(code?: string) { selected.value = code; selectedLink.value = undefined }
function selectEdge(key: string) { selected.value = undefined; selectedLink.value = key }
function insert(master: ProcessOperationMasterVO, point?: Point, link?: DraftLink, side?: RuleSide) {
  if (point && link && hasLinkRule(link) && !side) {
    ruleSide.value = undefined
    ruleInsert.value = { master, point, link }
    return
  }
  const after = props.route.operations.indexOf(step.value!)
  const anchor = !point && after >= 0 ? after + 1 : undefined
  const newStep = props.makeStep(master)
  if (!insertStep(props.route, newStep, { point, index: anchor, onLink: link, keepRule: side })) return
  if (step.value || point) select(newStep.nodeCode)
}
function selectMaster(id: number, point?: Point, link?: DraftLink) {
  const master = props.masters.find(row => row.processId === id)
  if (master) insert(master, point, link)
}
function newMaster(master: ProcessOperationMasterVO) {
  emit('masterCreated', master)
  insert(master)
}
function finishSplit() {
  if (!ruleInsert.value || !ruleSide.value) return
  const { master, point, link } = ruleInsert.value
  insert(master, point, link, ruleSide.value)
  ruleInsert.value = undefined
}
function startMaster(event: DragEvent, id: number) {
  if (!event.dataTransfer) return
  event.dataTransfer.setData(masterDragType, String(id))
  event.dataTransfer.effectAllowed = 'copy'
}
function startRow(event: DragEvent, code: string) {
  if (!event.dataTransfer) return
  dragging.value = code
  event.dataTransfer.setData('application/x-plm-route-step', code)
  event.dataTransfer.effectAllowed = 'move'
}
function dropRow(index: number) {
  const from = props.route.operations.findIndex(n => n.nodeCode === dragging.value)
  if (from >= 0) moveStep(props.route, from, index)
  dragging.value = undefined
}
function remove(code: string) {
  removeStep(props.route, code, mode.value === 'list')
  if (selected.value === code) select()
}
function removeEdge() {
  if (!edge.value) return
  props.route.edges = props.route.edges?.filter(item => item !== edge.value)
  selectedLink.value = undefined
}
function connect(from: string, to: string) {
  const error = connectSteps(props.route, from, to)
  if (error) ElMessage.warning(t(error))
}
function position(code: string, point: Point) {
  const node = props.route.operations.find(n => n.nodeCode === code)
  if (node) { node.positionX = point.x; node.positionY = point.y }
}
function predecessors(code: string) {
  return props.route.edges?.filter(e => e.toNodeCode === code).map(e => names.value.get(e.fromNodeCode)).filter(Boolean).join('、')
}
</script>
<template>
  <section class="steps-editor">
    <header class="tools">
      <el-radio-group v-model="mode" :aria-label="t('编辑模式')" size="small">
        <el-radio-button value="list">{{ t('列表') }}</el-radio-button>
        <el-radio-button value="canvas">{{ t('画布') }}</el-radio-button>
      </el-radio-group>
      <template v-if="mode === 'list'">
        <el-select class="picker" :model-value="undefined" filterable :placeholder="t('添加工序')" :aria-label="t('添加工序')"
          :filter-method="(value:string) => search = value" @visible-change="search = ''" @change="selectMaster">
          <el-option v-for="master in library" :key="master.processId" :value="master.processId" :label="master.processName">
            <span>{{ master.processName }}</span><small>{{ master.processCode }}</small>
          </el-option>
          <template v-if="allowCreateMaster" #footer>
            <el-button link type="primary" :icon="Plus" @click="masterDialog = true">{{ t('新增标准工序') }}</el-button>
          </template>
        </el-select>
      </template>
    </header>

    <ol v-if="mode === 'list'" class="step-list" :aria-label="t('工序顺序')">
      <li v-for="(node, i) in route.operations" :key="node.nodeCode" :class="{ chosen: selected === node.nodeCode }"
        @dragover="dragging && $event.preventDefault()" @drop.prevent="dropRow(i)">
        <span class="grip" draggable="true" :title="t('拖动排序')" @dragstart="startRow($event, node.nodeCode!)" @dragend="dragging = undefined">
          <el-icon><Rank /></el-icon>
        </span>
        <span class="order">{{ i + 1 }}</span>
        <button type="button" class="step-name" :aria-pressed="selected === node.nodeCode" @click="select(selected === node.nodeCode ? undefined : node.nodeCode)"
          @keydown.alt.up.prevent="moveStep(route,i,i-1)" @keydown.alt.down.prevent="moveStep(route,i,i+1)">
          {{ stepLabel(node.processName || t('选择工序'), node.operationCode) }}
          <small v-if="!sequential && predecessors(node.nodeCode!)">{{ t('前置工序') }} · {{ predecessors(node.nodeCode!) }}</small>
        </button>
        <div class="row-actions">
          <el-button link :icon="ArrowUp" :disabled="i === 0" :aria-label="t('上移')" :title="t('上移')" @click="moveStep(route,i,i-1)"/>
          <el-button link :icon="ArrowDown" :disabled="i === route.operations.length-1" :aria-label="t('下移')" :title="t('下移')" @click="moveStep(route,i,i+1)"/>
          <el-button link :icon="Delete" :aria-label="t('移除工序')" :title="t('移除工序')" @click="remove(node.nodeCode!)"/>
        </div>
      </li>
      <li v-if="!route.operations.length" class="empty">{{ t('暂无工序') }}</li>
    </ol>
    <div v-else class="canvas-layout">
      <aside :aria-label="t('工序库')">
        <el-input v-model="search" clearable :placeholder="t('搜索工序')" :aria-label="t('搜索工序')"/>
        <div class="palette">
          <button v-for="master in library" :key="master.processId" draggable="true" type="button" :title="master.processCode"
            @dragstart="startMaster($event, master.processId)" @click="selectMaster(master.processId)">
            <el-icon><Rank/></el-icon>{{ master.processName }}<small v-if="duplicateNames.has(master.processName)">{{ master.processCode }}</small>
          </button>
        </div>
        <el-button v-if="allowCreateMaster" link type="primary" :icon="Plus" @click="masterDialog = true">{{ t('新增标准工序') }}</el-button>
      </aside>
      <Canvas :step-label="stepLabel" :route="route" :selected="selected" :selected-link="selectedLink" @select="select" @select-link="selectEdge"
        @insert="selectMaster" @connect="connect" @move="position"/>
    </div>

    <section v-if="step" class="inspector" :aria-label="t('工序详情')">
      <header><strong>{{ stepLabel(step.processName || t('工序详情'), step.operationCode) }}</strong>
        <el-button v-if="mode === 'canvas'" link :icon="Delete" @click="remove(step.nodeCode!)">{{ t('移除工序') }}</el-button>
      </header>
      <el-form label-position="top" class="fields">
        <el-form-item :label="t('工序名称')"><el-input v-model="step.processName" maxlength="100"/></el-form-item>
        <el-form-item v-if="!step.operationMasterProcessId" :label="t('工序编码')"><el-input v-model="step.operationCode" maxlength="80"/></el-form-item>
        <el-form-item :label="t('质量要求')"><el-input v-model="step.qualityRequirement" maxlength="500"/></el-form-item>
        <el-form-item :label="t('备注')"><el-input v-model="step.remark" maxlength="500"/></el-form-item>
      </el-form>
    </section>
    <section v-if="mode === 'canvas' && edge" class="edge-inspector">
      <strong>{{ names.get(edge.fromNodeCode) }} → {{ names.get(edge.toNodeCode) }}</strong>
      <span v-if="edge.label">{{ edge.label }}</span><el-button link :icon="Delete" @click="removeEdge">{{ t('移除连接') }}</el-button>
    </section>
    <OperationMasterDialog v-if="allowCreateMaster" v-model="masterDialog" @confirmed="newMaster"/>
    <WorkspaceDialog :model-value="!!ruleInsert" :title="t('原连接规则保留在哪一段？')" width="min(460px,92vw)"
      @update:model-value="!$event && (ruleInsert = undefined)">
      <el-radio-group v-if="ruleInsert" v-model="ruleSide" class="rule-options">
        <el-radio value="before">{{ names.get(ruleInsert.link.fromNodeCode) }} → {{ stepLabel(ruleInsert.master.processName, ruleInsert.master.processCode) }}</el-radio>
        <el-radio value="after">{{ stepLabel(ruleInsert.master.processName, ruleInsert.master.processCode) }} → {{ names.get(ruleInsert.link.toNodeCode) }}</el-radio>
      </el-radio-group>
      <template #footer><el-button @click="ruleInsert = undefined">{{ t('取消') }}</el-button>
        <el-button type="primary" :disabled="!ruleSide" @click="finishSplit">{{ t('插入工序') }}</el-button></template>
    </WorkspaceDialog>
  </section>
</template>
<style scoped>
.steps-editor{min-width:0}.tools,.inspector header,.edge-inspector{display:flex;gap:12px;align-items:center}
.tools{justify-content:space-between;margin:12px 0}.picker{width:min(260px,54%)}small{color:var(--el-text-color-secondary);font-size:12px}
.el-select-dropdown__item small{margin-inline-start:10px}.step-list{list-style:none;padding:0;margin:0;border:1px solid var(--el-border-color-light);border-radius:5px}
.step-list li{display:flex;align-items:center;gap:10px;min-height:43px;padding:3px 10px}.step-list li+li{border-top:1px solid var(--el-border-color-lighter)}
.step-list .chosen{background:var(--el-color-primary-light-9)}.grip,.order{color:var(--el-text-color-secondary)}.grip{cursor:grab;padding:6px}
.order{min-width:1.5em;font-variant-numeric:tabular-nums}.step-name,.palette button{background:none;border:0;font:inherit;color:var(--el-text-color-primary);text-align:start;cursor:pointer}
.step-name{flex:1;min-width:0;padding:6px 0;overflow-wrap:anywhere}.step-name small{margin-inline-start:12px}.row-actions{display:flex;gap:4px}.row-actions .el-button{margin:0;padding:4px}
.empty{justify-content:center;color:var(--el-text-color-secondary);font-size:13px}.canvas-layout{display:grid;grid-template-columns:minmax(145px,200px) minmax(0,1fr);gap:10px}
aside{display:flex;flex-direction:column;gap:8px;min-height:0;max-height:clamp(340px,48vh,590px)}.palette{overflow:auto;display:grid;align-content:start;gap:3px}.palette button{display:flex;align-items:center;gap:7px;padding:8px;border:1px solid var(--el-border-color-lighter);border-radius:4px;cursor:grab}
.palette button:hover{border-color:var(--el-color-primary)}.palette .el-icon{color:var(--el-text-color-secondary)}
.inspector,.edge-inspector{margin-top:12px;padding:12px;background:var(--el-fill-color-light);border-radius:5px}.inspector header{justify-content:space-between;margin-bottom:8px}.fields{display:grid;grid-template-columns:repeat(auto-fit,minmax(145px,1fr));gap:10px}.fields .el-form-item{margin:0}
.rule-options{display:grid;gap:8px}.edge-inspector .el-button{margin-inline-start:auto}
@media(max-width:700px){.canvas-layout{grid-template-columns:1fr}.palette{display:flex;height:auto;overflow:auto}.palette button{flex:none}.canvas-layout aside{display:grid;grid-template-columns:1fr auto}.palette{grid-row:2;grid-column:1/-1}.row-actions .el-button{min-width:28px}}
</style>
