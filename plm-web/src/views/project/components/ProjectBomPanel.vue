<script setup lang="ts">
import { t as uiText } from '@/locales'

import { Delete, DocumentCopy, Download, Plus, Promotion, Refresh, Upload } from '@element-plus/icons-vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { computed, reactive, ref, watch } from 'vue'

import {
  copyBomVersion,
  cancelCurrentBomConfirmation,
  confirmCurrentBomVersion as confirmCurrentBomVersionApi,
  createProjectBom,
  deleteBomVersion,
  downloadBomImportTemplate,
  getBomWorkbench,
  getProjectBoms,
  updateBom,
  recalculateBomCosts,
  saveBomRoutes,
  submitBomReview,
  type ProductBomVO
} from '@/api/modules/bom'
import { getProjectProcessRoutes, type ProcessRouteVO } from '@/api/modules/process'
import { getProductDetail } from '@/api/modules/product'
import type { BomRoute, BomWorkbench } from '@/types/bom'
import type { ProductDetail } from '@/types/product'
import { useUserStore } from '@/stores/user'
import { useRoute,useRouter } from 'vue-router'
import { launchStage, legacyResearchStep } from '@/constants/productResearch'
import { researchBusinessRoute } from '@/utils/researchNavigation'
import { saveBlob } from '@/utils/file'

import BomImportDialog from './BomImportDialog.vue'
import BomRouteEditor from './BomRouteEditor.vue'
import ProjectProcessRoutePanel from './ProjectProcessRoutePanel.vue'

const props = defineProps<{
  projectId: number
  initialBomId?: number
  startAction?: 'edit' | 'template'
  templateBomIds?: number[]
}>()
const emit = defineEmits<{
  (event: 'changed'): void
}>()
const user = useUserStore()
const currentPage=useRoute(),router=useRouter()

const loading = ref(false)
const actionLoading = ref(false)
const loadError = ref('')
const boms = ref<ProductBomVO[]>([])
const processRoutes = ref<ProcessRouteVO[]>([])
const selectedBomId = ref<number | null>(null)
const workbench = ref<BomWorkbench | null>(null)
const importVisible = ref(false)
const routeEditorVisible = ref(false)
const routeTemplateLoading = ref(false)
const routeTemplateProject = ref<ProductDetail['basicInfo']>()
const routeTemplateSourceCode = ref<string>()
const routeTemplateProductType = computed(() => {
  const type = routeTemplateProject.value?.productType
  return type === 'product_line' || type === 'model_variant' || type === 'sku' ? type : undefined
})
const createVisible = ref(false)
const templateVisible = ref(false)
const templateLocked = ref(false)
const templateId = ref<number>()
const templateVersion = ref('')
const downloadingTemplate = ref(false)
const createForm = reactive({
  bomName: '',
  bomType: 'mbom',
  versionNo: '',
  processId: null as number | null,
  remark: ''
})

const candidateBoms = computed(() => boms.value.filter((bom) => bom.bomType !== 'test' && bom.status !== 'archived'))
const selectedBom = computed(() => boms.value.find((bom) => bom.productBomId === selectedBomId.value) || null)
const isEngineeringFormat = computed(() => Boolean(selectedBom.value?.sourceType?.startsWith('mes_') || selectedBom.value?.sourceType === 'engineering_graph'))
const masterFields=reactive({outputQty:'',parentCode:'',parentName:'',customBomSpecification:''})
watch(selectedBom,b=>{masterFields.outputQty=b?.outputQty==null?'':String(b.outputQty);masterFields.parentCode=b?.parentCode||'';masterFields.parentName=b?.parentName||'';masterFields.customBomSpecification=b?.customBomSpecification||''})
async function saveMaster(){const b=selectedBom.value;if(!b)return;try{await updateBom(b.productBomId,{originalHash:workbench.value?.routes[0]?.originalHash,bomName:b.bomName,bomType:b.bomType,versionNo:b.versionNo,remark:b.remark||undefined,outputQty:masterFields.outputQty||undefined,parentCode:masterFields.parentCode,parentName:masterFields.parentName,customBomSpecification:masterFields.customBomSpecification});await load(b.productBomId);emit('changed');ElMessage.success(uiText('BOM 主档已保存'))}catch(e){ElMessage.error(errorMessage(e))}}
const selectedStatus = computed(() => selectedBom.value?.status || workbench.value?.status)
const isReadOnly = computed(() => ['released','frozen','archived'].includes(selectedStatus.value || ''))
const canWriteBom = computed(() => user.hasPermission('bom:write'))
const canApplyProcessTemplate = computed(() => canWriteBom.value && user.hasPermission('process:view'))
const templateBoms = computed(() => candidateBoms.value.filter(bom =>
  (bom.status === 'released' || (bom.status === 'frozen' && /^(mes_|engineering_graph)/.test(bom.sourceType || '')))
  && (props.templateBomIds === undefined || props.templateBomIds.includes(bom.productBomId))))
const canReadMoney = computed(() => user.hasPermission('finance:read'))
const canWriteMoney = computed(() => canReadMoney.value && user.hasPermission('finance:write'))
const canReviewBom = computed(() => canWriteBom.value && selectedStatus.value === 'draft')
const blocksDeletionStatus = computed(() => ['frozen', 'released', 'archived'].includes(selectedBom.value?.status || ''))
const bomRiskSummary = computed(() => {
  const items = workbench.value?.routes.flatMap(route => route.items) || []
  return {
    manualRows: items.filter(item => item.materialSource === 'manual' || item.unmatchedFlag === 1).length,
    supplierMissing: items.filter(item => !item.supplierName).length,
    costMissing: items.filter(item => item.unitCost == null || item.lineCost == null).length
  }
})
const hasBomRisks = computed(() =>
  bomRiskSummary.value.manualRows > 0
  || bomRiskSummary.value.supplierMissing > 0
  || (canReadMoney.value && bomRiskSummary.value.costMissing > 0)
)
const canConfirmCurrentBom = computed(() =>
  Boolean(
    selectedBomId.value
    && workbench.value?.routes.length
    && workbench.value.routes.every(route => route.colors.length && route.items.length)
    && ['reviewing','frozen'].includes(selectedStatus.value || '') && user.hasPermission('bom:publish')
    && selectedBom.value?.currentMesBaseline !== false
    && !selectedBom.value?.currentFormal
  )
)
const canCancelCurrentBom = computed(() =>
  Boolean(selectedBom.value?.currentFormal && !isReadOnly.value && canWriteBom.value)
)
const canDeleteSelectedBom = computed(() =>
  Boolean(selectedBom.value && !blocksDeletionStatus.value && !selectedBom.value.currentFormal && canWriteBom.value)
)

function errorMessage(error: unknown) {
  return error instanceof Error ? error.message : 'BOM 数据加载失败'
}

async function load(preferredBomId: number|undefined=props.initialBomId) {
  loading.value = true
  loadError.value = ''
  try {
    const [projectBoms, routes] = await Promise.all([
      getProjectBoms(props.projectId),
      getProjectProcessRoutes(props.projectId)
    ])
    boms.value = projectBoms
    processRoutes.value = routes
    const candidates = projectBoms.filter((bom) => bom.bomType !== 'test')
    selectedBomId.value = candidates.some((bom) => bom.productBomId === preferredBomId)
      ? preferredBomId || null
      : candidates[0]?.productBomId || null
    workbench.value = selectedBomId.value ? await getBomWorkbench(selectedBomId.value) : null
  } catch (error) {
    loadError.value = errorMessage(error)
  } finally {
    loading.value = false
  }
}

async function changeVersion() {
  workbench.value = selectedBomId.value ? await getBomWorkbench(selectedBomId.value) : null
}

function selectBom(row: ProductBomVO) {
  selectedBomId.value = row.productBomId
  void changeVersion()
}

function openCreateBom() {
  if (!canWriteBom.value) return
  const next = candidateBoms.value.length + 1
  createForm.bomName = `候选 BOM V${next}`
  createForm.versionNo = `V${next}`
  createForm.bomType = 'mbom'
  createForm.processId = null
  createForm.remark = '工作台新建候选 BOM'
  createVisible.value = true
}

async function submitCreateBom() {
  if (!createForm.processId) {
    ElMessage.warning(uiText('请选择关联工艺路线'))
    return
  }
  actionLoading.value = true
  try {
    const result = await createProjectBom(props.projectId, {
      bomName: createForm.bomName,
      bomType: createForm.bomType,
      versionNo: createForm.versionNo,
      processId: createForm.processId,
      remark: createForm.remark
    })
    createVisible.value = false
    await load(result.productBomId)
    emit('changed')
    ElMessage.success(uiText('候选 BOM 已创建'))
  } finally {
    actionLoading.value = false
  }
}

async function saveRoutes(routes: BomRoute[]) {
  if (!selectedBomId.value || isReadOnly.value || !canWriteBom.value) return
  actionLoading.value = true
  try {
    await saveBomRoutes(selectedBomId.value, routes, { moneyEditable: canWriteMoney.value })
    routeEditorVisible.value = false
    await changeVersion()
    emit('changed')
    ElMessage.success(uiText('工艺路线与 BOM 已保存'))
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    actionLoading.value = false
  }
}

async function openProcessTemplate(sourceRouteCode?: string) {
  if (!canApplyProcessTemplate.value || routeTemplateLoading.value) return
  routeTemplateLoading.value = true
  try {
    const projectId = props.projectId
    const { basicInfo } = await getProductDetail(projectId)
    if (projectId === props.projectId && routeEditorVisible.value) {
      routeTemplateSourceCode.value = sourceRouteCode
      routeTemplateProject.value = basicInfo
    }
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    routeTemplateLoading.value = false
  }
}

function addProcessTemplateRoute(process: ProcessRouteVO) {
  processRoutes.value = [...processRoutes.value.filter(route => route.processId !== process.processId), process]
}

function selectTemplate(id?: number) {
  templateId.value=id
  const source=templateBoms.value.find(bom=>bom.productBomId===id)
  if(!source){templateVersion.value='';return}
  const base=source.versionNo.replace(/[^A-Za-z0-9_.-]/g,'').replace(/^[^A-Za-z0-9]+/,'').slice(0,23) || 'V'
  let next=1
  while(boms.value.some(bom=>bom.versionNo===base+'-D'+next)) next++
  templateVersion.value=base+'-D'+next
}

function openTemplate(bomId?: number) {
  if(!canWriteBom.value)return
  templateLocked.value=bomId!==undefined
  const source=templateBoms.value.find(bom=>bom.productBomId===(bomId??selectedBomId.value))
  selectTemplate(source?.productBomId ?? (templateLocked.value?undefined:templateBoms.value[0]?.productBomId))
  templateVisible.value=true
}

async function applyTemplate() {
  const id=templateId.value
  const version=templateVersion.value.trim()
  if(!canWriteBom.value || actionLoading.value || id===undefined)return
  if(!/^[A-Za-z0-9][A-Za-z0-9_.-]{0,31}$/.test(version) || boms.value.some(bom=>bom.versionNo===version)) {
    ElMessage.warning(uiText('请填写未使用的版本号，最多 32 位'))
    return
  }
  actionLoading.value=true
  try {
    const source=workbench.value?.productBomId===id ? workbench.value : await getBomWorkbench(id)
    const selectedColors=[...new Set(source.routes.flatMap(route=>route.colors))]
    const draft=await copyBomVersion(id,{versionNo:version,selectedColors})
    templateVisible.value=false
    emit('changed')
    await load(draft.productBomId)
    if(!loadError.value && selectedBomId.value===draft.productBomId) routeEditorVisible.value=true
    ElMessage.success(uiText('BOM 草稿已创建'))
  } catch(error) { ElMessage.error(errorMessage(error)) }
  finally { actionLoading.value=false }
}

async function downloadTemplate() {
  downloadingTemplate.value=true
  try { saveBlob(await downloadBomImportTemplate(),'BOM-import-template.xlsx') }
  catch(error) { ElMessage.error(errorMessage(error)) }
  finally { downloadingTemplate.value=false }
}

async function lifecycle(action: 'cost' | 'review') {
  if (!selectedBomId.value || !workbench.value) return
  if (!canWriteBom.value || isReadOnly.value || (action === 'review' && !canReviewBom.value)) return
  if (action === 'cost' && !canWriteMoney.value) return
  actionLoading.value = true
  try {
    if (action === 'cost') await recalculateBomCosts(selectedBomId.value, workbench.value.routes)
    if (action === 'review') await submitBomReview(selectedBomId.value)
    await load(selectedBomId.value)
    emit('changed')
    ElMessage.success(action === 'review' ? (isEngineeringFormat.value ? uiText('资料校验完成，等待国内工程确认指定版本') : uiText('已提交审核，尚未正式发布或推送 ERP')) : uiText('BOM 成本已更新'))
  } finally {
    actionLoading.value = false
  }
}

async function deleteSelectedBomVersion() {
  if (!selectedBom.value || !canDeleteSelectedBom.value) return
  await ElMessageBox.confirm(
    uiText('确认删除 BOM {value0}（{value1}）吗？删除后仅做软删除，不再出现在当前版本列表中。',{value0:(selectedBom.value.bomCode),value1:(selectedBom.value.versionNo)}),
    uiText('删除 BOM 版本'),
    {
      confirmButtonText: uiText('删除'),
      cancelButtonText: uiText('取消'),
      type: 'warning'
    }
  )
  actionLoading.value = true
  try {
    await deleteBomVersion(selectedBom.value.productBomId)
    await load()
    emit('changed')
    ElMessage.success(uiText('BOM 版本已删除'))
  } finally {
    actionLoading.value = false
  }
}

async function confirmCurrentBomVersion() {
  if (!canConfirmCurrentBom.value || !selectedBomId.value) {
    ElMessage.warning(uiText('请先提交审核，并选择已完整维护路线、颜色和明细的待发布 BOM'))
    return
  }
  const confirmed = await ElMessageBox.confirm(isEngineeringFormat.value ? uiText('由国内工程确认当前 BOM 和关联工艺版本，无需额外审批。确认后只读，变更需复制新版本；本次不向 MES／ERP 外发。') : uiText('正式发布后资料不可原地编辑，变更必须复制新版本。正式 BOM 会进入 ERP 同步队列，入队不代表 ERP 已接收。'),isEngineeringFormat.value ? uiText('工程确认指定版本') : uiText('发布并确认当前 BOM'),{confirmButtonText:isEngineeringFormat.value ? uiText('工程确认') : uiText('确认正式发布'),cancelButtonText:uiText('返回核对')}).catch(() => false)
  if (!confirmed) return
  actionLoading.value = true
  try {
    await confirmCurrentBomVersionApi(selectedBomId.value)
    await load(selectedBomId.value)
    emit('changed')
    ElMessage.success(isEngineeringFormat.value ? uiText('工程已确认当前 BOM 和工艺版本，未向 MES／ERP 外发') : uiText('当前 BOM 已正式确认；请在集成监控核对 ERP 同步结果'))
  } finally {
    actionLoading.value = false
  }
}

async function cancelCurrentBomVersion() {
  if (!selectedBomId.value || !selectedBom.value?.currentFormal) return
  await ElMessageBox.confirm(
    uiText('确认取消 BOM {value0}（{value1}）的当前正式确认吗？',{value0:(selectedBom.value.bomCode),value1:(selectedBom.value.versionNo)}),
    uiText('取消确认'),
    {
      confirmButtonText: uiText('取消确认'),
      cancelButtonText: uiText('返回'),
      type: 'warning'
    }
  )
  actionLoading.value = true
  try {
    await cancelCurrentBomConfirmation(selectedBomId.value)
    await load(selectedBomId.value)
    emit('changed')
    ElMessage.success(uiText('当前 BOM 版本已取消确认'))
  } finally {
    actionLoading.value = false
  }
}

watch(() => [props.projectId,props.initialBomId] as const, async () => {
  await load()
  if(loadError.value || !canWriteBom.value)return
  if(props.startAction==='template')openTemplate()
  if(props.startAction==='edit' && props.initialBomId===selectedBomId.value) {
    if(isReadOnly.value)openTemplate(props.initialBomId)
    else if(workbench.value)routeEditorVisible.value=true
  }
}, { immediate: true })
</script>

<template>
  <section class="bom-workbench" v-loading="loading">
    <header class="bom-workbench__header">
      <div>
        <h4>{{ uiText("BOM 工作台") }}</h4>
      </div>
      <div class="command-row">
        <el-tooltip :content='uiText("刷新")'><el-button :icon="Refresh" circle @click="load(selectedBomId || undefined)" /></el-tooltip>
        <el-button v-if="canWriteBom" data-test="bom-template" :icon="DocumentCopy" @click="openTemplate()">{{ uiText("BOM 模板") }}</el-button>
        <el-button v-if="canWriteBom" data-test="bom-create" type="primary" :icon="Plus" @click="openCreateBom">{{ uiText("新建 BOM") }}</el-button>
      </div>
    </header>

    <el-alert v-if="loadError" type="error" :title="loadError" show-icon :closable="false" />

    <div v-if="candidateBoms.length" class="mode-panel">
      <div class="formal-toolbar">
        <el-select v-model="selectedBomId" :aria-label='uiText("选择候选 BOM 版本")' @change="changeVersion">
          <el-option v-for="bom in candidateBoms" :key="bom.productBomId" :label="`${bom.versionNo} - ${bom.bomName}`" :value="bom.productBomId" />
        </el-select>
        <el-tag v-if="selectedBom?.currentFormal" type="success" effect="light">{{ uiText("当前正式") }}</el-tag>
        <el-tag v-else effect="light">{{ uiText("候选") }}</el-tag>
        <el-tag v-if="selectedBom?.routeName" effect="plain">{{ selectedBom.routeName }}</el-tag>
        <div class="command-row command-row--push">
          <el-button v-if="!isEngineeringFormat" :icon="Upload" :disabled="!selectedBomId || isReadOnly || !canWriteBom" @click="importVisible = true">{{ uiText("导入 XLSX") }}</el-button>
          <el-button data-test="bom-edit" :disabled="!selectedBomId || isReadOnly || !canWriteBom" @click="routeEditorVisible = true">{{ uiText("维护 BOM 明细") }}</el-button>
          <el-button
            v-if="selectedBom?.currentFormal && !isReadOnly"
            data-test="bom-cancel-confirmation"
            type="warning"
            plain
            :loading="actionLoading"
            :disabled="!canCancelCurrentBom"
            @click="cancelCurrentBomVersion"
          >{{ uiText(" 取消确认 ") }}</el-button>
          <el-button
            v-else-if="!['released','archived'].includes(selectedStatus || '')"
            data-test="bom-confirm-current"
            type="primary"
            :loading="actionLoading"
            :disabled="!canConfirmCurrentBom"
            @click="confirmCurrentBomVersion"
          >
            {{isEngineeringFormat?uiText('工程确认当前版本'):uiText('发布并确认当前 BOM')}}
          </el-button>
        </div>
      </div>

      <p class="selected-bom-identity">{{selectedBom?.versionNo}} · {{selectedBom?.bomName}}</p>
      <el-alert v-if="hasBomRisks" :key="canReadMoney ? 'financial-risk-summary' : 'engineering-risk-summary'" class="bom-risk-alert" type="warning" show-icon :closable="false">
        <template #title>
          <span>{{ uiText("候选 BOM 仍有待确认项：") }}</span>
          <el-tag size="small" type="warning">{{ uiText("人工物料 ") }}{{ bomRiskSummary.manualRows }}</el-tag>
          <el-tag size="small" type="danger">{{ uiText("供应商缺失 ") }}{{ bomRiskSummary.supplierMissing }}</el-tag>
          <el-tag v-if="canReadMoney" size="small" type="danger">{{ uiText("成本缺失 ") }}{{ bomRiskSummary.costMissing }}</el-tag>
        </template>
      </el-alert>

      <details v-if="selectedBom?.sourceType?.startsWith('mes_')||selectedBom?.sourceType==='engineering_graph'" class="bom-master-fields"><summary>{{ uiText("主档：基准产量、主件与配方说明（MES 同义字段）") }}</summary><div><label>{{ uiText("基准产量 output_qty") }}<el-input v-model="masterFields.outputQty" :readonly="isReadOnly" :placeholder='uiText("未知留空，不默认1")'/></label><label>{{ uiText("主件编码 parent_code") }}<el-input v-model="masterFields.parentCode" :readonly="isReadOnly" :placeholder='uiText("明确制造主件码，不猜测")'/></label><label>{{ uiText("主件名称 parent_name") }}<el-input v-model="masterFields.parentName" :readonly="isReadOnly"/></label><label>{{ uiText("配方说明 custom_bom_specification") }}<el-input v-model="masterFields.customBomSpecification" :readonly="isReadOnly"/></label><el-button v-if="!isReadOnly&&canWriteBom" size="small" @click="saveMaster">{{ uiText("保存主档") }}</el-button></div></details>
      <details v-if="workbench && canReadMoney" class="bom-secondary"><summary>{{ uiText("成本参考（不代替工程确认，未知不填零）") }}</summary><div class="cost-metric-grid">
        <div><span>{{ uiText("研发总成本") }}</span><strong>{{ workbench.rdTotalCost ?? '--' }}</strong></div>
        <div><span>{{ uiText("正式版本平均单个成本") }}</span><strong>{{ workbench.formalAverageUnitCost ?? '--' }}</strong></div>
        <div><span>{{ uiText("该 BOM 单个 SKU 成本") }}</span><strong>{{ workbench.currentBomSkuUnitCost ?? '--' }}</strong></div>
      </div></details>

      <details class="bom-secondary"><summary>{{ uiText("版本历史与其他配方 · ") }}{{candidateBoms.length}}{{ uiText(" 条（当前版本在上方选择）") }}</summary>
        <div class="candidate-table"><article v-for="row in candidateBoms" :key="row.productBomId" tabindex="0" role="button" :aria-label="uiText('选择 {value0} {value1}',{value0:(row.versionNo),value1:(row.bomName)})" @click="selectBom(row)" @keydown.enter="selectBom(row)"><div><strong>{{row.versionNo}}</strong><span>{{row.bomName}}</span></div><div><small>{{ uiText("关联工艺路线") }}</small><span>{{row.routeName||uiText('未关联')}}</span></div><div><span>{{({draft:uiText('草稿'),reviewing:uiText('待确认'),released:uiText('已确认'),frozen:uiText('冻结基线'),archived:uiText('已归档')} as Record<string,string>)[row.candidateStatus||row.status]||row.status}}</span><small>{{ uiText("物料数 ") }}{{row.materialCount??row.items?.length??0}} · {{row.currentFormal?uiText('当前正式'):uiText('候选')}}</small><small v-if="canReadMoney">{{ uiText("试算成本 ") }}{{row.totalCost??uiText('未知')}}</small></div></article></div>
      </details>

      <div v-if="workbench?.routes.length" class="route-list">
        <article v-for="route in workbench.routes" :key="route.productBomRouteId || route.routeVariantNo" class="route-row">
          <div class="route-row__identity"><strong>{{ route.variantName || route.routeName }}</strong><code>{{ route.routeCode }} / {{ route.routeVariantNo || 'BASE' }}</code></div>
          <div class="color-list"><el-tag v-for="color in route.colors" :key="color" size="small">{{ color }}</el-tag></div>
          <span>{{ route.items.length }}{{ uiText(" 项物料") }}</span>
          <strong v-if="canReadMoney">{{ route.costSnapshot ? `${route.costSnapshot.currencyCode} ${route.skuUnitCost ?? route.costSnapshot.totalCost}` : uiText('待计算') }}</strong>
        </article>
      </div>
      <el-empty v-else :description='uiText("当前候选 BOM 尚未维护工艺路线明细")' />

      <footer class="lifecycle-bar">
        <el-button v-if="canReadMoney && currentPage.path.startsWith('/product-research')" @click="router.push(researchBusinessRoute('cost',projectId,launchStage(currentPage.query.step??legacyResearchStep(currentPage.query.stage)).step))">{{ uiText("单件成本核算") }}</el-button>
        <el-button v-if="canReadMoney" data-test="bom-refresh-cost" :loading="actionLoading" :disabled="isReadOnly || !canWriteBom || !canWriteMoney" @click="lifecycle('cost')">{{ uiText("刷新成本") }}</el-button>
        <el-button data-test="bom-submit-review" :icon="Promotion" :disabled="!canReviewBom" @click="lifecycle('review')">{{isEngineeringFormat?(selectedStatus==='reviewing'?uiText('待工程确认'):uiText('校验并提交工程确认')):(selectedStatus==='reviewing'?uiText('审核中（未发布）'):uiText('提交审核'))}}</el-button>
        <el-button v-if="selectedBom && templateBoms.includes(selectedBom)" data-test="bom-copy-version" :icon="DocumentCopy" :disabled="!canWriteBom" @click="openTemplate(selectedBom.productBomId)">{{ uiText("复制为新版本") }}</el-button>
        <el-button type="danger" plain :icon="Delete" :disabled="!canDeleteSelectedBom" @click="deleteSelectedBomVersion">{{ uiText("删除版本") }}</el-button>
      </footer>
    </div>
    <el-empty v-else :description='uiText("当前项目还没有 BOM")' />

    <el-dialog v-model="createVisible" :title='uiText("新建候选 BOM")' width="520px" destroy-on-close>
      <p class="create-dialog__hint">{{ uiText("关联工艺路线决定这份候选 BOM 后续在哪条路线下参与成本试算和正式敲定。") }}</p>
      <el-form label-width="110px">
        <el-form-item :label='uiText("BOM 名称")'>
          <el-input v-model="createForm.bomName" :placeholder='uiText("例如：候选 BOM V1")' />
        </el-form-item>
        <el-form-item :label='uiText("BOM 类型")'>
          <el-select v-model="createForm.bomType">
            <el-option label="MBOM" value="mbom" />
            <el-option label="EBOM" value="ebom" />
            <el-option :label='uiText("包装 BOM")' value="pack" />
          </el-select>
        </el-form-item>
        <el-form-item :label='uiText("版本号")'>
          <el-input v-model="createForm.versionNo" :placeholder='uiText("例如：V1")' />
        </el-form-item>
        <el-form-item :label='uiText("关联工艺路线")' required>
          <el-select data-test="bom-route-select" v-model="createForm.processId" :placeholder='uiText("请选择关联工艺路线")' filterable>
            <el-option v-for="route in processRoutes" :key="route.processId" :label="route.processName" :value="route.processId" />
          </el-select>
        </el-form-item>
        <el-form-item :label='uiText("备注")'>
          <el-input v-model="createForm.remark" type="textarea" :rows="2" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="createVisible = false">{{ uiText("取消") }}</el-button>
        <el-button data-test="bom-create-submit" type="primary" :loading="actionLoading" @click="submitCreateBom">{{ uiText("保存候选 BOM") }}</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="templateVisible" append-to-body destroy-on-close :title="templateLocked ? uiText('复制为新版本') : uiText('BOM 模板')" width="min(500px,94vw)">
      <el-form v-if="templateBoms.length" label-position="top">
        <el-form-item :label="uiText('来源 BOM')">
          <el-select :model-value="templateId" :disabled="templateLocked" :placeholder="uiText('选择已有 BOM')" filterable @change="selectTemplate">
            <el-option v-for="bom in templateBoms" :key="bom.productBomId" :value="bom.productBomId" :label="bom.versionNo+' · '+bom.bomName"/>
          </el-select>
        </el-form-item>
        <el-form-item :label="uiText('新版本号')">
          <el-input v-model="templateVersion" maxlength="32" data-test="bom-template-version"/>
        </el-form-item>
      </el-form>
      <el-empty v-else :description="uiText('暂无可套用的 BOM')" :image-size="56"/>
      <template #footer>
        <el-button v-if="!templateLocked" :icon="Download" :loading="downloadingTemplate" @click="downloadTemplate">{{ uiText('下载 Excel 模板') }}</el-button>
        <el-button @click="templateVisible=false">{{ uiText('取消') }}</el-button>
        <el-button v-if="templateId" data-test="bom-template-apply" type="primary" :loading="actionLoading" @click="applyTemplate">{{ uiText('创建草稿') }}</el-button>
      </template>
    </el-dialog>

    <BomImportDialog v-model="importVisible" :product-id="projectId" :bom-id="selectedBomId" @committed="load(selectedBomId || undefined);emit('changed')" />
    <BomRouteEditor
      v-if="routeEditorVisible && workbench"
      v-model="routeEditorVisible"
      :routes="workbench.routes"
      :process-routes="processRoutes"
      :loading="actionLoading"
      :money-readable="canReadMoney"
      :money-editable="canWriteMoney"
      :structured="isEngineeringFormat"
      :source-scoped="['mes_derivative', 'mes_candidate'].includes(selectedBom?.sourceType || '')"
      :process-template-available="canApplyProcessTemplate"
      :process-template-loading="routeTemplateLoading"
      @save="saveRoutes"
      @process-template="openProcessTemplate"
    />
    <ProjectProcessRoutePanel v-if="routeTemplateProject && routeEditorVisible"
      :project-id="projectId"
      :product-code="routeTemplateProject.productCode"
      :product-name="routeTemplateProject.productName"
      :product-type="routeTemplateProductType"
      :template-requires-graph="isEngineeringFormat"
      :template-source-route-code="routeTemplateSourceCode"
      :product-specific-code="routeTemplateProject.productSpecificCode || undefined"
      :phone-model-code="routeTemplateProject.phoneModelCode || undefined"
      :color-code="routeTemplateProject.colorCode || undefined"
      auto-create template-dialog-only
      @route-created="addProcessTemplateRoute"
      @template-closed="routeTemplateProject = undefined"
    />
  </section>
</template>

<style scoped>
.bom-workbench { min-width: 0;container-type:inline-size }.bom-master-fields{margin:8px 0}.bom-master-fields>div{display:grid;grid-template-columns:repeat(auto-fit,minmax(min(100%,220px),1fr));gap:8px;padding:8px 0}.bom-master-fields label{display:grid;gap:4px;font-size:12px;overflow-wrap:anywhere}
.bom-workbench__header, .formal-toolbar, .command-row, .lifecycle-bar { display: flex; align-items: center; gap: 10px; }
.bom-workbench__header { justify-content: space-between; margin-bottom: 14px; }
.bom-workbench__header h4, .bom-workbench__header p { margin: 0; }
.bom-workbench__header p { color: var(--plm-color-text-secondary); font-size: 13px; }
.mode-panel { margin-top: 14px; }
.formal-toolbar { flex-wrap: wrap; margin-bottom: 12px; }
.formal-toolbar :deep(.el-select) { width: 260px; }
.command-row--push { margin-left: auto; }
.bom-risk-alert { margin-bottom: 12px; }
.selected-bom-identity{margin:6px 0;font-size:13px;overflow-wrap:anywhere}
.bom-risk-alert :deep(.el-alert__title) { display: flex; flex-wrap: wrap; align-items: center; gap: 6px; }
.cost-metric-grid { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 10px; margin-bottom: 12px; }
.cost-metric-grid > div { display: grid; gap: 4px; padding: 10px; border: 1px solid var(--el-border-color-lighter); background: var(--el-fill-color-lighter); }
.cost-metric-grid span { color: var(--plm-color-text-secondary); font-size: 12px; }
.bom-secondary{margin:8px 0;font-size:13px}.bom-secondary summary{cursor:pointer;color:var(--el-text-color-secondary)}.candidate-table { margin:8px 0 14px;max-height:340px;overflow:auto; }.candidate-table article{display:grid;grid-template-columns:minmax(0,1fr) minmax(0,1.7fr) minmax(0,1fr);gap:10px;padding:8px;border-bottom:1px solid var(--el-border-color-lighter);cursor:pointer}.candidate-table article:hover{background:var(--el-fill-color-light)}.candidate-table article>div{min-width:0;display:grid;align-content:start;gap:4px;overflow-wrap:anywhere}.candidate-table small{color:var(--el-text-color-secondary)}
.create-dialog__hint { margin: 0 0 12px; color: var(--plm-color-text-secondary); font-size: 13px; }
.route-list { border-top: 1px solid var(--el-border-color-lighter); }
.route-row { display: grid; grid-template-columns: minmax(170px, 1.2fr) minmax(180px, 1fr) 100px 110px; align-items: center; gap: 12px; min-height: 58px; border-bottom: 1px solid var(--el-border-color-lighter); }
.route-row__identity { display: grid; gap: 3px; }
.route-row code { color: var(--plm-color-text-secondary); font-size: 12px; }
.color-list { display: flex; flex-wrap: wrap; gap: 5px; }
.lifecycle-bar { justify-content: flex-end; flex-wrap: wrap; margin-top: 14px; }
@media (max-width: 760px) {
  .bom-workbench__header { align-items: flex-start; flex-direction: column; }
  .route-row { grid-template-columns: 1fr; padding: 10px 0; }
  .command-row--push { width: 100%; margin-left: 0; flex-wrap: wrap; }
}
</style>
