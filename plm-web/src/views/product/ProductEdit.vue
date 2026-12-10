<script setup lang="ts">
import { t as uiText } from '@/locales'

import { computed, nextTick, onMounted, reactive, ref, toRaw, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, type FormInstance } from 'element-plus'

import { createProduct, getBomTemplateMaterials, getProductBomTemplateOptions, getProductDetail, getProductPage, updateProduct, updateProductBasicInfo, type ProductBomTemplateOption } from '@/api/modules/product'
import { getCollaborationItem, linkCollaborationProjects } from '@/api/modules/collaboration'
import { useWorkspace } from '@/stores/workspace'
import { useUserStore } from '@/stores/user'
import { useCollaborationWorkspace } from '@/stores/collaborationWorkspace'
import { getSalesCatalog } from '@/api/modules/productionMetadata'
import { getProductSpecificCodeStatus } from '@/api/modules/productIdentity'
import PageContainer from '@/components/PageContainer/index.vue'
import type { MoldAction } from '@/types/common'
import type { ProcessTemplateOption } from '@/types/process'
import type { ProductFormPayload, ProductSummary, ProductTestItem } from '@/types/product'
import { toArchivedProductRoute, toInProgressProjectRoute } from '@/utils/projectRoute'
import { rules } from '@/utils/validate'
import { archiveModelName, archivePlatformName } from '@/utils/collaboration'
import SharedCompatiblePhoneSelector from '@/views/mold/components/SharedCompatiblePhoneSelector.vue'
import { getPhoneCompatibleMolds, getProjectPhoneCode, type PhoneCompatibleMold } from '@/api/modules/phoneReference'
import type { CompatiblePhone } from '@/types/molds'
import { phoneMemberName } from '@/utils/phoneMembers'
import { decimalLabel, groupProductTemplates } from '@/views/bom/catalogPresentation'
import BomTemplateMaterialsTable from '@/views/bom/components/BomTemplateMaterialsTable.vue'
import { useCachedRequest } from '@/composables/useCachedRequest'
import { launchStage, legacyResearchStep } from '@/constants/productResearch'

const route = useRoute()
const router = useRouter()
const user = useUserStore()
const workspace = useCollaborationWorkspace()
const collaborationItemId = computed(() => Number(route.query.collaborationItemId || 0))
const createdCollaborationProjectId = ref<number | null>(null)
const createdCollaborationItemId = ref<number | null>(null)
const createdCollaborationBomDraftId = ref<number | null>(null)
const selectedPhoneIds = ref<number[]>([])
const selectedPhone = ref<CompatiblePhone>()
const compatibleMolds = ref<PhoneCompatibleMold[]>([])
const selectedMoldSetId = ref<number | null>(null)
const selectedMold = computed(() => compatibleMolds.value.find(m => m.moldSetId === selectedMoldSetId.value))
const effectiveItemId = computed(() => createdCollaborationItemId.value || selectedMold.value?.itemId || collaborationItemId.value)
let compatibleRequest = 0
async function loadCompatibleMolds() {
  const epoch=++compatibleRequest,token=user.token
  compatibleMolds.value=[];selectedMoldSetId.value=null
  if(isEdit.value||!isModelVariant.value||!form.parentProductId||!selectedPhone.value||catalogCreate.value&&!user.hasPermission('collaboration:view'))return
  try {const next=await getPhoneCompatibleMolds(selectedPhone.value.phoneModelId,form.parentProductId);if(epoch===compatibleRequest&&token===user.token)compatibleMolds.value=next}catch {if(epoch===compatibleRequest&&token===user.token)ElMessage.warning(uiText('已确认共模资料读取失败，请重试核对'))}
}
const codePending=ref(false),codeError=ref('')
let codeRequest=0
async function verifyCode() {
  const request=++codeRequest,phone=selectedPhone.value
  form.phoneModelCode=null;codeError.value='';codePending.value=!!phone
  if(!phone)return
  try{const code=await getProjectPhoneCode(phone.phoneModelId);if(request===codeRequest)form.phoneModelCode=code}
  catch(e){if(request===codeRequest)codeError.value=e instanceof Error?e.message:uiText('机型编码读取失败')}
  finally{if(request===codeRequest)codePending.value=false}
}
function selectStandardPhone(rows:CompatiblePhone[]) {
  if(isEdit.value)return
  if(rows.length>1){selectedPhoneIds.value=selectedPhone.value?[selectedPhone.value.phoneModelId]:[];ElMessage.warning(uiText('一个型号项目请选择一款标准手机；共模组在模具详情维护'));return}
  const previousName=selectedPhone.value && [parentProduct.value?.productName,phoneMemberName(selectedPhone.value)].filter(Boolean).join(' · ')
  selectedPhone.value=rows[0]
  form.phoneModelId=rows[0]?.phoneModelId??null
  form.model=rows[0]?phoneMemberName(rows[0]):''
  form.phoneModelCode=rows[0]?.phoneModelCode || null
  if(catalogCreate.value && (!form.productName || form.productName===previousName))
    form.productName=rows[0]?[parentProduct.value?.productName,form.model].filter(Boolean).join(' · '):''
  if(catalogCreate.value)void verifyCode()
  void loadCompatibleMolds()
}

const formRef = ref<FormInstance>()
const loading = ref(false)
const submitting = ref(false)
type ParentOption = Pick<ProductSummary,'productId'|'productName'|'productCode'|'status'|'seriesName'|'material'|'customerName'>
const productOptions = ref<ParentOption[]>([])
const onSaleProductIds = ref(new Set<number>())
const salesLabels = ref<Record<number,string>>({})
let optionRequest=0
const detailStatus = ref<ProductSummary['status'] | null>(null)
const originalProductSpecificCode = ref('')
const productSpecificCodeEditable = ref(false)
const productSpecificCodeStatusReason = ref('')
const identitySaving = ref(false)

const productId = computed(() => Number(route.params.id || 0))
const isEdit = computed(() => Boolean(productId.value))
const identityOnly = computed(() => isEdit.value && route.query.source === 'research')
const catalogCreate = computed(() => !isEdit.value && !!route.params.parentProductId)
const requestedParent = computed(() => Number(route.params.parentProductId || route.query.templateProduct))
const tabs = useWorkspace()
const isModelVariant = computed(() => form.productType === 'model_variant')
const isProductLine = computed(() => form.productType === 'product_line')
const isReleasedBasicInfoEdit = computed(() => isEdit.value && ['released', 'archived'].includes(detailStatus.value || ''))
const canSelectBomTemplate = computed(() => !isEdit.value && isModelVariant.value && user.hasPermission('bom:write')
  && (user.hasPermission('*') || user.profile?.canMaintainEngineeringData === true))
const bomTemplates = ref<ProductBomTemplateOption[]>([])
const bomTemplatesLoading = ref(false)
const bomTemplatesFailed = ref(false)
const bomProcessTemplates = computed(() => groupProductTemplates(bomTemplates.value))
const recipeOptions = computed(() => bomProcessTemplates.value.find(p => p.processId === form.bomTemplateProcessId)?.options || [])
function selectProcessTemplate(id?: number) {
  form.bomTemplateProcessId = id
  form.bomTemplateId = (recipeOptions.value.find(option => option.defaultForRoute) || (recipeOptions.value.length===1?recipeOptions.value[0]:undefined))?.bomId
}
let bomTemplateRequest = 0

const lineStageOptions = [
  '产品立项（含立项说明书）',
  '确认立项',
  '画图查看',
  '供应商确认外观图纸',
  '申请开模',
  '制作模具',
  '测试模具',
  '签样确认',
  '加工艺（工艺分类）',
  '敲定工序',
  '确认组件',
  '确认组件成品',
  '最终外观确认样',
  '红样测试',
  '整理生产资料（SIP/SOP）',
  '黄样',
  '小批量测试',
  '运模（选择物流）',
  'MX 验收',
  '测试验证（品质、数量）',
  'MX 小批量测试',
  '根据结果决定投产或继续优化'
]

const variantStageOptions = [
  '新型号需求确认',
  'Product 子版本建立',
  '图纸与外观差异确认',
  '开模/改模申请',
  '制作/修改模具',
  '测试模具',
  '组件与工艺差异确认',
  '样品确认',
  '差异测试验证',
  '生产资料整理',
  '小批量测试',
  '运模',
  'MX 验收',
  '墨西哥小批量生产验证',
  '版本冻结',
  '正式发布'
]

const defaultLineTests: ProductTestItem[] = [
  { name: '跌落测试', method: '1.2m 六面各两次', owner: '质量', frequency: '红样', result: '待执行', dueDate: '2026-06-20' },
  { name: '酒精测试', method: '95% 酒精 500 次', owner: '质量', frequency: '红样', result: '待执行', dueDate: '2026-06-21' },
  { name: '百格测试', method: '标准百格与胶带剥离', owner: '质量', frequency: '红样', result: '待执行', dueDate: '2026-06-22' },
  { name: '小批量跑线验证', method: '100-300 件产线节拍验证', owner: '工程 / 生产', frequency: '小批量', result: '待执行', dueDate: '2026-06-24' }
]

const defaultVariantTests: ProductTestItem[] = [
  { name: '孔位匹配验证', method: '新机型治具试装确认', owner: '工程 / 质量', frequency: '差异测试', result: '待执行', dueDate: '2026-06-20' },
  { name: '按键手感验证', method: '按键回弹和压力确认', owner: '质量', frequency: '差异测试', result: '待执行', dueDate: '2026-06-21' },
  { name: '颜色外观验证', method: '色板比对与外观确认', owner: '工程', frequency: '样品确认', result: '待执行', dueDate: '2026-06-22' }
]

const moldActionOptions: Array<{ label: string; value: MoldAction }> = [
  { label: '改模', value: 'modify' },
  { label: '新开模', value: 'new' },
  { label: '无需模具变更', value: 'none' }
]

const processTemplates: ProcessTemplateOption[] = []

const form = reactive<ProductFormPayload>({
  parentProductId: null,
  productCode: '',
  productName: '',
  productSpecificCode: null,
  phoneModelCode: null,
  colorCode: null,
  finishedProductCode: null,
  importShortCode: null,
  seriesName: '',
  productType: 'product_line',
  ownerUserName: '',
  versionNo: 'A',
  material: '',
  packageType: '',
  surfaceProcess: '',
  coreProcess: '',
  composition: '',
  customerName: '',
  currentStage: lineStageOptions[0],
  currentStepNo: 1,
  expectedReleaseDate: '',
  expectedArrivalAt: null,
  actualArrivalAt: null,
  networkType: null,
  holeType: null,
  mobileFunction: null,
  tipo: null,
  priority: null,
  manufacturingLocation: null,
  moldMarking: null,
  referenceUrl: null,
  requirementType: null,
  customerRequirement: null,
  model: '--',
  color: '--',
  estimatedCost: 0,
  estimatedCostCurrency: 'CNY',
  actualCost: 0,
  rdCost: 0,
  productCost: 0,
  totalCost: 0,
  moldAction: null,
  costBreakdown: [
    { category: '研发成本', amount: 0, ratio: 0, note: '模具、打样、测试等一次性投入' },
    { category: '成品成本', amount: 0, ratio: 0, note: 'BOM、工艺和包装汇总口径' },
    { category: '包装成本', amount: 0, ratio: 0, note: '彩盒、标签、说明书' },
    { category: '工艺损耗', amount: 0, ratio: 0, note: '加工损耗和过程检验成本' }
  ],
  testItems: structuredClone(defaultLineTests)
})

const processTemplateKey = ref('magnetic-case-standard')
const processNotes = ref('')
const differenceProcessNotes = ref('')

const parentProduct = computed(() => productOptions.value.find((item) => item.productId === form.parentProductId) || null)
const selectedTemplate = computed(() => processTemplates.find((item) => item.templateKey === processTemplateKey.value) || null)
const currentStageOptions = computed(() => (isProductLine.value ? lineStageOptions : variantStageOptions))

const formRules = {
  productCode: [rules.required('产品编码')],
  productName: [rules.required('产品名称')],
  seriesName: [rules.required('系列名称')],
  productType: [rules.required('产品类型', 'change')],
  ownerUserName: [rules.required('负责人', 'change')],
  versionNo: [rules.required('版本号'), rules.versionNo()],
  currentStage: [rules.required('当前阶段', 'change')],
  estimatedCost: [rules.required('预计成本', 'change')]
}

const totalCost = computed(() => form.costBreakdown.reduce((sum, item) => sum + Number(item.amount || 0), 0))

function syncStageStep() {
  const index = currentStageOptions.value.findIndex((item) => item === form.currentStage)
  form.currentStepNo = index >= 0 ? index + 1 : 1
}

function syncCostBreakdown() {
  const total = totalCost.value
  form.estimatedCost = Number(total.toFixed(2))
  form.totalCost = Number(total.toFixed(2))
  form.rdCost = Number((form.costBreakdown[0]?.amount || 0).toFixed(2))
  form.productCost = Number(
    ((form.costBreakdown[1]?.amount || 0) + (form.costBreakdown[2]?.amount || 0) + (form.costBreakdown[3]?.amount || 0)).toFixed(2)
  )
  form.actualCost = Number((form.rdCost + form.productCost).toFixed(2))

  const denominator = total || 1
  form.costBreakdown.forEach((item) => {
    item.ratio = Number((Number(item.amount || 0) / denominator).toFixed(4))
  })
}

function applyModeDefaults(force = false) {
  if (isProductLine.value) {
    form.parentProductId = null
    form.model = '--'
    form.color = '--'
    form.moldAction = null
    form.currentStage = lineStageOptions[0]
    processTemplateKey.value = 'magnetic-case-standard'
    if (force) {
      form.testItems = structuredClone(defaultLineTests)
      form.surfaceProcess = '按模板生成后补充表面工艺'
      form.coreProcess = '按标准模板生成完整工艺路线'
      form.costBreakdown = [
        { category: '研发成本', amount: 0, ratio: 0, note: '模具、打样、测试等一次性投入' },
        { category: '成品成本', amount: 0, ratio: 0, note: 'BOM、工艺和包装汇总口径' },
        { category: '包装成本', amount: 0, ratio: 0, note: '彩盒、标签、说明书' },
        { category: '工艺损耗', amount: 0, ratio: 0, note: '加工损耗和过程检验成本' }
      ]
      syncCostBreakdown()
    }
    syncStageStep()
    return
  }

  form.currentStage = variantStageOptions[0]
  form.model = form.model === '--' ? '' : form.model
  form.color = form.color === '--' ? '' : form.color
  form.moldAction = form.moldAction || 'modify'
  if (force) {
    form.testItems = structuredClone(defaultVariantTests)
    form.surfaceProcess = catalogCreate.value ? '' : '继承父产品表面工艺，仅补充差异说明'
    form.coreProcess = catalogCreate.value ? '' : '继承父产品工艺路线，仅记录差异工序'
    form.costBreakdown = [
      { category: '差异研发成本', amount: 0, ratio: 0, note: '改模、差异样、差异测试投入' },
      { category: '差异物料成本', amount: 0, ratio: 0, note: '新机型或新颜色带来的替代料成本' },
      { category: '差异包装成本', amount: 0, ratio: 0, note: '渠道包装和版本标签增量成本' },
      { category: '差异工艺损耗', amount: 0, ratio: 0, note: '新增工艺和差异检验损耗' }
    ]
    syncCostBreakdown()
  }
  syncStageStep()
}

watch(
  () => form.productType,
  (value, oldValue) => {
    if (value !== oldValue) applyModeDefaults(true)
  }
)

watch(
  () => form.currentStage,
  () => syncStageStep()
)

watch(
  () => form.parentProductId,
  () => {
    void loadCompatibleMolds()
    if (!isModelVariant.value || !parentProduct.value) return
    form.seriesName = parentProduct.value.seriesName
    form.material = form.material || parentProduct.value.material
    form.customerName = form.customerName || parentProduct.value.customerName
    if (catalogCreate.value) return
    differenceProcessNotes.value =
      differenceProcessNotes.value ||
      `继承 ${parentProduct.value.productName} 的基础工艺、BOM 和测试框架，只补充新机型/颜色的差异工序。`
  }
)

async function loadOptions() {
  const epoch=++optionRequest,token=user.token
  try {
    const [page, catalog] = await Promise.all([getProductPage({ productType: 'product_line', page: 1, size: 100 }), getSalesCatalog()])
    if(epoch!==optionRequest||token!==user.token)return
    const onSale = new Set(catalog.filter(row => row.salesStatus === 'on_sale').map(row => row.id))
    const rows: ParentOption[] = [...page.content]
    const requested = requestedParent.value
    if (onSale.has(requested) && !rows.some(p => p.productId === requested)) {
      const detail = await getProductDetail(requested)
      if (epoch !== optionRequest || token !== user.token) return
      if (detail.basicInfo.productType === 'product_line') rows.push({ ...detail.basicInfo, productId: requested })
    }
    onSaleProductIds.value=onSale
    salesLabels.value=Object.fromEntries(catalog.map(row=>[row.id,row.salesStatus==='off_sale'?'已停售':row.salesStatus==='on_sale'?'':'在售状态待确认']))
    productOptions.value = rows.filter(row => isEdit.value || onSale.has(row.productId) || row.productId===form.parentProductId)
  } catch {
    if(epoch!==optionRequest||token!==user.token)return
    productOptions.value = []
    onSaleProductIds.value=new Set()
  }
}
watch(()=>workspace.revision,()=>{if(!submitting.value)void loadOptions()})

async function loadDetail() {
  if (!isEdit.value) {
    applyModeDefaults(true)
    return
  }

  loading.value = true
  try {
    const detail = await getProductDetail(productId.value)
    detailStatus.value = detail.basicInfo.status
    form.productCode = detail.basicInfo.productCode
    form.productName = detail.basicInfo.productName
    form.productSpecificCode = detail.basicInfo.productSpecificCode
    originalProductSpecificCode.value = detail.basicInfo.productSpecificCode?.trim() || ''
    form.phoneModelCode = detail.basicInfo.phoneModelCode
    form.phoneModelId = detail.basicInfo.phoneModelId ?? null
    form.colorCode = detail.basicInfo.colorCode
    form.finishedProductCode = detail.basicInfo.finishedProductCode
    form.importShortCode = detail.basicInfo.importShortCode
    form.seriesName = detail.basicInfo.seriesName
    form.productType = detail.basicInfo.productFlowMode === 'new_model_variant' ? 'model_variant' : 'product_line'
    if (form.productType === 'product_line') {
      try {
        const codeStatus = await getProductSpecificCodeStatus(productId.value)
        productSpecificCodeEditable.value = codeStatus.editable
        productSpecificCodeStatusReason.value = codeStatus.reason
      } catch {
        productSpecificCodeEditable.value = false
        productSpecificCodeStatusReason.value = uiText('产品编码状态读取失败，请刷新后重试')
      }
    }
    form.ownerUserName = detail.basicInfo.ownerUserName
    form.versionNo = detail.basicInfo.versionNo
    form.material = detail.basicInfo.material
    form.packageType = detail.basicInfo.packageType
    form.surfaceProcess = detail.basicInfo.surfaceProcess
    form.coreProcess = detail.basicInfo.coreProcess
    form.composition = detail.basicInfo.composition
    form.customerName = detail.basicInfo.customerName
    form.currentStage = detail.basicInfo.currentStage
    form.currentStepNo = detail.basicInfo.currentStepNo || 1
    form.expectedReleaseDate = detail.basicInfo.expectedReleaseDate || ''
    form.expectedArrivalAt = detail.basicInfo.expectedArrivalAt || null
    form.actualArrivalAt = detail.basicInfo.actualArrivalAt || null
    form.networkType = detail.basicInfo.networkType || null
    form.holeType = detail.basicInfo.holeType || null
    form.mobileFunction = detail.basicInfo.mobileFunction || null
    form.tipo = detail.basicInfo.tipo || null
    form.priority = detail.basicInfo.priority || null
    form.manufacturingLocation = detail.basicInfo.manufacturingLocation || null
    form.moldMarking = detail.basicInfo.moldMarking || null
    form.referenceUrl = detail.basicInfo.referenceUrl || null
    form.requirementType = detail.basicInfo.requirementType || null
    form.customerRequirement = detail.basicInfo.customerRequirement || null
    form.model = detail.basicInfo.model
    form.color = detail.basicInfo.color
    form.estimatedCost = detail.basicInfo.estimatedCost
    form.estimatedCostCurrency = detail.basicInfo.estimatedCostCurrency
    form.actualCost = detail.basicInfo.actualCost || 0
    form.rdCost = detail.basicInfo.rdCost || 0
    form.productCost = detail.basicInfo.productCost || 0
    form.totalCost = detail.basicInfo.totalCost || 0
    form.moldAction = detail.basicInfo.moldAction || null
    form.costBreakdown = structuredClone(detail.costBreakdown)
    form.testItems = structuredClone(detail.testItems)
    form.parentProductId = productOptions.value.find((item) => item.productName === detail.basicInfo.parentProductName)?.productId || null

    if (form.productType === 'product_line') {
      processNotes.value = detail.basicInfo.coreProcess
    } else {
      differenceProcessNotes.value = detail.basicInfo.inheritedSummary || detail.basicInfo.coreProcess
    }

    syncStageStep()
    syncCostBreakdown()
  } catch (error) {
    ElMessage.info(error instanceof Error ? error.message : uiText('产品详情接口未接入'))
    router.replace('/products')
  } finally {
    loading.value = false
  }
}

function addTestItem() {
  form.testItems.push({
    name: '',
    method: '',
    owner: isModelVariant.value ? '工程 / 质量' : '质量',
    frequency: isModelVariant.value ? '差异验证' : '发布前',
    result: '待执行',
    dueDate: ''
  })
}

function removeTestItem(index: number) {
  form.testItems.splice(index, 1)
}

async function loadBomTemplates() {
  const requestId = ++bomTemplateRequest
  const parentId = form.parentProductId
  form.bomTemplateId = undefined
  form.bomTemplateProcessId = undefined
  bomTemplates.value = []
  bomTemplatesFailed.value = false
  bomTemplatesLoading.value = false
  if (!canSelectBomTemplate.value || !parentId) return
  bomTemplatesLoading.value = true
  try {
    const options = await getProductBomTemplateOptions(parentId)
    if (requestId !== bomTemplateRequest) return
    bomTemplates.value = options
    const requested = parentId === requestedParent.value ? Number(route.query.templateBom) : 0
    const requestedProcess = Number(route.query.templateProcess)
    const pick = requested
      ? options.find(bom => bom.bomId === requested && bom.processId === requestedProcess)
      : catalogCreate.value && bomProcessTemplates.value.length>1 ? undefined
      : options.find(bom => bom.defaultForProduct) || (options.length===1?options[0]:undefined)
    if (requested && !pick) ElMessage.warning(uiText('所选配方已不可用，请重新选择'))
    form.bomTemplateProcessId = pick?.processId
    form.bomTemplateId = pick?.bomId
  } catch {
    if (requestId === bomTemplateRequest) bomTemplatesFailed.value = true
  } finally {
    if (requestId === bomTemplateRequest) bomTemplatesLoading.value = false
  }
}

function openCreatedProject(projectId: number, bomId?: number | null) {
  if(catalogCreate.value) {
    const tab=route.path
    return router.replace(toInProgressProjectRoute({productId:String(projectId),...(bomId?{section:'bom',bomId:String(bomId)}:{})}))
      .then(failure=>{if(!failure)tabs.remove(tab)})
  }
  if (bomId) {
    return router.replace(toInProgressProjectRoute({ productId: String(projectId), section: 'bom', bomId: String(bomId) }))
  }
  if (effectiveItemId.value) {
    return router.replace({ path: '/market-watch', query: { itemId: effectiveItemId.value, panel: 'market-data' } })
  }
  return router.replace(toArchivedProductRoute(projectId))
}

function bomTemplateLabel(bom: ProductBomTemplateOption) {
  if (catalogCreate.value) {
    const name=(option:ProductBomTemplateOption)=>[option.templateName,option.colors].filter(Boolean).join(' · ') || option.name
    if (recipeOptions.value.filter(option=>name(option)===name(bom)).length===1) return name(bom)
  }
  if (bom.templateName) return [bom.templateName, bom.colors, bom.versionNo].filter(Boolean).join(' · ')
  const name = bom.routeName?.includes(bom.name) ? undefined : bom.name
  return [bom.colors, bom.routeName, name, bom.versionNo].filter(Boolean).join(' · ')
}

watch([canSelectBomTemplate, () => form.parentProductId, () => user.token], loadBomTemplates)

const materialSelection = computed(() => {
  const { parentProductId, bomTemplateId, bomTemplateProcessId } = form
  if (catalogCreate.value && canSelectBomTemplate.value && parentProductId && bomTemplateId && bomTemplateProcessId)
    return { parentProductId, bomTemplateId, bomTemplateProcessId, session: user.token }
})
const { data: materialPreview, hasCurrentData, loading: materialsLoading, error: materialsError, execute: fetchMaterials, invalidate: invalidateMaterials } =
  useCachedRequest((q: NonNullable<typeof materialSelection.value>) =>
    getBomTemplateMaterials(q.parentProductId, q.bomTemplateId, q.bomTemplateProcessId))
watch(materialSelection, selection => selection ? fetchMaterials(selection) : invalidateMaterials(), { immediate: true })

const templateRequiredFromLink = computed(() => !!route.query.templateBom &&
  requestedParent.value === form.parentProductId)
const templateNotReady = computed(() => !createdCollaborationProjectId.value && canSelectBomTemplate.value &&
  !!form.parentProductId && (bomTemplatesLoading.value || bomTemplatesFailed.value ||
    (templateRequiredFromLink.value && !form.bomTemplateId)))
async function handleSubmit() {
  if (templateNotReady.value || submitting.value) return
  if(catalogCreate.value && (!selectedPhone.value || !form.phoneModelCode || !form.parentProductId || requestedParent.value!==form.parentProductId)){
    ElMessage.warning(uiText('请选择当前产品的标准手机型号'));return
  }
  if(identityOnly.value){await saveProductIdentity();return}
  syncStageStep()
  syncCostBreakdown()
  const valid = await formRef.value?.validate().catch(() => false)
  if (!valid) return

  if (isModelVariant.value && !form.parentProductId) {
    ElMessage.warning(uiText('新型号线必须先选择父产品线。'))
    return
  }
  if(!isEdit.value&&!createdCollaborationProjectId.value&&isModelVariant.value&&!onSaleProductIds.value.has(form.parentProductId!)){ElMessage.warning(uiText('所选产品已停售或在售状态待确认，请改选在售产品；填写内容已保留'));return}
  if (!isEdit.value && !createdCollaborationProjectId.value && isModelVariant.value
    && parentProduct.value?.status === 'archived' && !form.bomTemplateId) {
    ElMessage.warning(uiText('请为已归档产品选择 BOM 模板'))
    return
  }
  if(!isEdit.value&&selectedPhone.value&&!selectedPhone.value.phoneModelCode){ElMessage.warning(uiText('所选手机编码尚待分配，不能猜码立项；请先核对原编码'));return}
  if(!isEdit.value&&selectedMold.value)form.moldAction='none'

  if (!catalogCreate.value) form.coreProcess = isProductLine.value
    ? `${selectedTemplate.value?.templateName || '标准工艺模板'}；${processNotes.value || '按模板生成完整工艺路线。'}`
    : `继承父产品基础工艺；${differenceProcessNotes.value || '只管理差异工序和差异测试。'}`

  submitting.value = true
  try {
    if (createdCollaborationProjectId.value) {
      const item = await getCollaborationItem(effectiveItemId.value)
      await linkCollaborationProjects(item.itemId, [createdCollaborationProjectId.value], true, undefined, true)
      workspace.changed()
      openCreatedProject(createdCollaborationProjectId.value, createdCollaborationBomDraftId.value)
      return
    }
    if (isEdit.value) {
      if (isReleasedBasicInfoEdit.value) {
        await updateProductBasicInfo(productId.value, structuredClone(toRaw(form)))
        ElMessage.success(uiText('项目基础信息已更新'))
      } else {
        await updateProduct(productId.value, structuredClone(toRaw(form)))
        ElMessage.success(uiText('产品已更新'))
      }
      workspace.changed()
      router.push(toArchivedProductRoute(productId.value))
      return
    }

    const values=structuredClone(toRaw(form))
    const created = await createProduct(catalogCreate.value ? {...values,ownerUserId:user.profile?.userId} : values)
    workspace.changed()
    if (effectiveItemId.value) {
      createdCollaborationProjectId.value = created.productId
      createdCollaborationItemId.value = effectiveItemId.value
      createdCollaborationBomDraftId.value = created.bomDraftId ?? null
      try {
        const item = await getCollaborationItem(effectiveItemId.value)
        await linkCollaborationProjects(item.itemId, [created.productId], true, undefined, true)
        workspace.changed()
        ElMessage.success(uiText('项目已按原有校验创建，并关联协作档案'))
        openCreatedProject(created.productId, created.bomDraftId)
      } catch {
        ElMessage.warning(uiText('项目已创建，关联尚未完成。再次提交只重试关联，不会重复创建项目。'))
      }
      return
    }
    ElMessage.success(uiText('产品已创建'))
    openCreatedProject(created.productId, created.bomDraftId)
  } finally {
    submitting.value = false
  }
}

async function saveProductIdentity() {
  if (!isEdit.value || !isProductLine.value || !productSpecificCodeEditable.value || identitySaving.value) return
  const code = form.productSpecificCode?.trim() || ''
  if (!/^[A-Z]{2}$/.test(code)) { ElMessage.warning(uiText('请填写两位大写英文字母的产品特定编码')); return }
  identitySaving.value = true
  try {
    // Reuse the product writer without applying legacy stage/cost defaults to a research project.
    await updateProduct(productId.value, { productSpecificCode: code })
    originalProductSpecificCode.value = code
    form.productSpecificCode = code
    workspace.changed()
    ElMessage.success(uiText('产品特定编码已保存，尚未被业务引用前可以调整'))
    if (route.query.source === 'research') {
      const step = launchStage(route.query.step ?? legacyResearchStep(route.query.stage))
      await router.push({ path: '/product-research', query: { productId: String(productId.value), step: step.key } })
    }
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : uiText('保存产品特定编码失败'))
  } finally { identitySaving.value = false }
}

onMounted(async () => {
  await loadOptions()
  await loadDetail()
  if (!isEdit.value && !collaborationItemId.value && requestedParent.value) {
    const parent = requestedParent.value
    form.productType = 'model_variant'
    if(catalogCreate.value)form.ownerUserName = user.profile?.userName || ''
    await nextTick()
    if (onSaleProductIds.value.has(parent) && productOptions.value.some(p => p.productId === parent)) {
      form.parentProductId = parent
    } else ElMessage.warning(uiText('该产品当前不可新建型号'))
  }
  if (!isEdit.value && collaborationItemId.value) {
    try {
      const item = await getCollaborationItem(collaborationItemId.value)
      form.productType = 'model_variant'
      await nextTick()
      form.parentProductId = item.productLineId
      form.productName = `${archivePlatformName(item)} ${archiveModelName(item)}`.slice(0, 255)
      form.model = archiveModelName(item)
      form.phoneModelCode = item.linkedPhoneModelCode || item.phoneModelCode
      form.productCode = '保存后由系统生成'
      form.ownerUserName = useUserStore().profile?.userName || ''
      form.moldAction = 'new'
      form.referenceUrl = item.referenceUrl
    } catch { ElMessage.error(uiText('协作档案读取失败，请返回协作计划核对')) }
  }
})
</script>

<template>
  <PageContainer
    :title="catalogCreate?uiText('新建型号'):identityOnly?uiText('维护产品编码'):isEdit ? uiText('编辑产品') : uiText('新建产品')"
    :description="catalogCreate?'':identityOnly?uiText('补齐当前研发产品的正式编码；其余研发资料保留在原办理页，不重复维护。'):isReleasedBasicInfoEdit ? uiText('已发布 / 已归档项目仅开放基础信息维护，版本成果物请走变更流程。') : uiText('把新产品线和新型号线分开建档，并把工艺配置改成模板继承与差异配置的业务入口。')"
  >
    <section class="page-panel" v-loading="loading">
      <el-form ref="formRef" :model="form" :rules="formRules" label-width="120px">
        <h3 v-if="identityOnly">{{form.productName}}</h3>
        <section v-if="!identityOnly" :class="catalogCreate?'catalog-model':'mode-panel'">
          <template v-if="!catalogCreate"><div class="toolbar-row">
            <div>
              <h3 class="section-title">{{ uiText("流程模式") }}</h3>
              <p class="page-panel-desc">
                {{ isProductLine ? uiText('新产品线走完整研发流程。') : uiText('新型号线继承父产品资产，只管理差异工序和差异测试。') }}
              </p>
            </div>
            <el-tag effect="light">{{ isProductLine ? uiText('新产品线') : uiText('新型号线') }}</el-tag>
          </div>

          <el-form-item :label='uiText("产品类型")' prop="productType">
            <el-segmented
              v-model="form.productType"
              :disabled="isReleasedBasicInfoEdit"
              :options="[
                { label: '新产品线', value: 'product_line' },
                { label: '新型号线', value: 'model_variant' }
              ]"
            />
          </el-form-item>

          <div class="mode-grid">
            <div class="guide-card">
              <strong>{{ uiText("新产品线录入重点") }}</strong>
              <ul>
                <li>{{ uiText("立项说明、目标机型、预期工艺和成本边界") }}</li>
                <li>{{ uiText("完整 22 步开发流程与关键门禁") }}</li>
                <li>{{ uiText("工艺模板、完整测试套件和生产资料准备") }}</li>
              </ul>
            </div>
            <div class="guide-card">
              <strong>{{ uiText("新型号线录入重点") }}</strong>
              <ul>
                <li>{{ uiText("父产品继承边界、机型与颜色差异") }}</li>
                <li>{{ uiText("改模 / 新开模 / 无需模具变更三分支") }}</li>
                <li>{{ uiText("差异工艺、差异 BOM、差异测试与版本冻结") }}</li>
              </ul>
            </div>
          </div>

          </template>
          <template v-if="catalogCreate">
            <el-form-item :label="uiText('产品')"><strong>{{parentProduct?.productName}}</strong></el-form-item>
            <el-form-item :label="uiText('手机型号')" required>
              <SharedCompatiblePhoneSelector v-model="selectedPhoneIds" :multiple="false" :allow-manage="user.hasPermission('*')" @selected="selectStandardPhone"/>
            </el-form-item>
            <el-form-item v-if="selectedPhone" :label="uiText('机型编码')"><span v-if="codeError" role="alert">{{codeError}} <el-button link @click="verifyCode">{{uiText('重试')}}</el-button></span><span v-else>{{form.phoneModelCode || (codePending?'…':uiText('待分配'))}}</span></el-form-item>
            <el-form-item :label="uiText('项目名称')" prop="productName"><el-input v-model="form.productName"/></el-form-item>
          </template>
          <el-form-item v-else-if="isModelVariant" :label='uiText("父产品线")' required>
            <el-select
              v-model="form.parentProductId"
              filterable
              :placeholder='uiText("先选择父产品线")'
              popper-class="product-line-select-popper"
              style="width: 100%"
            >
              <el-option
                v-for="item in productOptions"
                :key="item.productId"
                :label="`${item.productName} / ${item.productCode}${salesLabels[item.productId]?' · '+salesLabels[item.productId]:''}`"
                :disabled="!isEdit && (!onSaleProductIds.has(item.productId) || (item.status === 'archived' && !canSelectBomTemplate))"
                :value="item.productId"
              >
                <div class="product-line-option" :title="`${item.productName} / ${item.productCode}`">
                  <span class="product-line-option__name">{{ item.productName }}</span>
                  <span class="product-line-option__code">{{ item.productCode }}</span>
                  <span v-if="salesLabels[item.productId]">{{salesLabels[item.productId]}}</span>
                </div>
              </el-option>
            </el-select>
          </el-form-item>

          <el-form-item v-if="canSelectBomTemplate && form.parentProductId" :label='uiText("BOM 模板")' :required="parentProduct?.status === 'archived'">
            <el-select :model-value="form.bomTemplateProcessId" clearable filterable :aria-label="uiText('工艺模板')"
              :loading="bomTemplatesLoading" :disabled="submitting || !!createdCollaborationProjectId || bomTemplatesFailed"
              :placeholder="uiText('工艺模板')" @change="selectProcessTemplate">
              <el-option v-for="group in bomProcessTemplates" :key="group.processId" :label="group.label" :value="group.processId" />
            </el-select>
            <el-select
              v-model="form.bomTemplateId"
              clearable
              filterable
              :aria-label='uiText("配方")'
              :placeholder='uiText("配方")'
              :loading="bomTemplatesLoading"
              :disabled="submitting || !!createdCollaborationProjectId || bomTemplatesFailed"
              :no-data-text='uiText("暂无可套用的 BOM")'
              style="width: 100%"
            >
              <el-option v-for="bom in recipeOptions" :key="bom.bomId" :label="bomTemplateLabel(bom)" :value="bom.bomId" />
            </el-select>
            <el-button v-if="bomTemplatesFailed" link type="primary" @click="loadBomTemplates">{{ uiText("重试") }}</el-button>
          </el-form-item>

          <div v-if="materialSelection" class="catalog-materials">
            <div v-if="materialsError" role="alert">{{ uiText(materialsError) }}
              <el-button link @click="fetchMaterials(materialSelection, true)">{{ uiText('重试') }}</el-button>
            </div>
            <template v-else>
              <span v-if="hasCurrentData && materialPreview?.outputQuantity && decimalLabel(materialPreview.outputQuantity) !== '1'">{{ uiText('基准产量') }} {{ decimalLabel(materialPreview.outputQuantity) }}</span>
              <BomTemplateMaterialsTable v-loading="materialsLoading" compact :items="hasCurrentData ? materialPreview?.items || [] : []" />
            </template>
          </div>
          <el-form-item v-if="isModelVariant && !catalogCreate" :label='uiText("模具策略")'>
            <el-radio-group v-model="form.moldAction">
              <el-radio-button v-for="item in moldActionOptions" :key="item.value" :value="item.value">
                {{ uiText(String((item.label) ?? '')) }}
              </el-radio-button>
            </el-radio-group>
          </el-form-item>

        </section>

        <template v-if="!catalogCreate">
        <div class="detail-grid">
          <div>
            <el-form-item :label='uiText("产品编码")' prop="productCode">
              <el-input v-model="form.productCode" :disabled="isEdit" :placeholder='uiText("例如 PRD-SC30-0001")' />
            </el-form-item>
            <el-form-item v-if="isEdit&&isProductLine" :label='uiText("两位产品特定编码")'>
              <el-input v-model="form.productSpecificCode" :aria-label='uiText("两位产品特定编码")' :readonly="!productSpecificCodeEditable" :disabled="identitySaving" maxlength="2" :placeholder='uiText("例如 BA")'/>
              <p class="page-panel-desc">{{productSpecificCodeEditable?(originalProductSpecificCode?uiText('该编码尚未被业务引用，可以调整。首次用于模具、SKU、审批或其他业务后将锁定。'):uiText('产品线尚未登记产品特定编码，可以补填。首次用于业务后将锁定。')):productSpecificCodeStatusReason}}</p>
              <el-button v-if="productSpecificCodeEditable" type="primary" :loading="identitySaving" :disabled="submitting" @click="saveProductIdentity">{{ uiText("保存产品特定编码") }}</el-button>
            </el-form-item>
            <template v-if="!identityOnly"><el-form-item :label='uiText("产品名称")' prop="productName">
              <el-input v-model="form.productName" />
            </el-form-item>
            <el-form-item :label='uiText("系列名称")' prop="seriesName">
              <el-input v-model="form.seriesName" :disabled="isModelVariant && !!parentProduct" />
            </el-form-item>
            <el-form-item :label='uiText("负责人")' prop="ownerUserName">
              <el-input v-model="form.ownerUserName" :placeholder='uiText("填写项目负责人")' />
            </el-form-item>
            <el-form-item :label='uiText("版本号")' prop="versionNo">
              <el-input v-model="form.versionNo" :disabled="isReleasedBasicInfoEdit" />
            </el-form-item>
            <el-form-item :label='uiText("客户来源")'>
              <el-input v-model="form.customerName" />
            </el-form-item></template>
          </div>

          <div v-if="!identityOnly">
            <el-form-item :label='uiText("当前阶段")' prop="currentStage">
              <el-select v-model="form.currentStage" :disabled="isReleasedBasicInfoEdit" style="width: 100%">
                <el-option v-for="item in currentStageOptions" :key="item" :label="item" :value="item" />
              </el-select>
            </el-form-item>
            <el-form-item :label='uiText("当前步序")'>
              <el-input :model-value="String(form.currentStepNo || 1)" disabled />
            </el-form-item>
            <el-form-item :label="isModelVariant ? uiText('适配机型') : uiText('目标机型')">
              <SharedCompatiblePhoneSelector v-if="isModelVariant && !isEdit" v-model="selectedPhoneIds" :multiple="false" :disabled="!!createdCollaborationProjectId" :allow-manage="user.hasPermission('*')" @selected="selectStandardPhone" />
              <el-input v-model="form.model" :readonly="isEdit && !!form.phoneModelId" :disabled="!isModelVariant || (!isEdit && !!selectedPhone)" :placeholder='uiText("旧资料原名称保留；新型号优先选择标准成员")' />
              <small v-if="isEdit && form.phoneModelId">{{ uiText("已关联标准手机，保留项目原型号快照；不能在基础编辑中换手机。") }}</small>
              <small v-if="selectedPhone">{{ uiText("手机原编码 ") }}{{ selectedPhone.phoneModelCode || uiText('待分配') }}{{ uiText("，不会替换模具刻码。") }}</small>
            </el-form-item>
            <el-form-item v-if="isModelVariant && !isEdit && compatibleMolds.length" :label='uiText("已确认共模套")'>
              <el-select v-model="selectedMoldSetId" clearable :disabled="!!createdCollaborationProjectId" :placeholder='uiText("明确选择后关联原档案，不新增实物套")' style="width:100%">
                <el-option v-for="mold in compatibleMolds" :key="mold.moldSetId" :value="mold.moldSetId" :label="uiText('{value0} · 原刻码 {value1} · {value2}',{value0:(mold.moldName || mold.styleName),value1:(mold.engravedCode || '待核对'),value2:(mold.physicalCode)})" />
              </el-select>
              <small v-if="selectedMold">{{ uiText("复用 ") }}{{ selectedMold.parts.map(part => part.code).join(' / ') }}{{ uiText("，保留原套与费用。") }}</small>
            </el-form-item>
            <el-form-item :label="isModelVariant ? uiText('适配颜色') : uiText('主颜色')">
              <el-input v-model="form.color" :disabled="!isModelVariant" :placeholder='uiText("例如 黑色")' />
            </el-form-item>
            <el-form-item :label='uiText("材料")'>
              <el-input v-model="form.material" />
            </el-form-item>
            <el-form-item :label='uiText("包装方式")'>
              <el-input v-model="form.packageType" />
            </el-form-item>
            <el-form-item :label='uiText("预计发布时间")'>
              <el-date-picker v-model="form.expectedReleaseDate" type="date" value-format="YYYY-MM-DD" style="width: 100%" />
            </el-form-item>
            <el-form-item :label='uiText("预计到达时间")'>
              <el-date-picker v-model="form.expectedArrivalAt" type="datetime" value-format="YYYY-MM-DDTHH:mm:ss" style="width: 100%" />
            </el-form-item>
            <el-form-item :label='uiText("实际到达时间")'>
              <el-date-picker v-model="form.actualArrivalAt" type="datetime" value-format="YYYY-MM-DDTHH:mm:ss" style="width: 100%" />
            </el-form-item>
          </div>
        </div>

        <section v-if="isModelVariant&&!identityOnly" class="form-block">
          <div class="toolbar-row">
            <div>
              <h3 class="section-title">{{ uiText("新型号需求信息") }}</h3>
            </div>
          </div>
          <div class="detail-grid">
            <div>
              <el-form-item label="4G/5G">
                <el-input v-model="form.networkType" />
              </el-form-item>
              <el-form-item :label='uiText("大孔或精孔")'>
                <el-input v-model="form.holeType" />
              </el-form-item>
              <el-form-item :label='uiText("Tipo 类型")'>
                <el-input v-model="form.tipo" />
              </el-form-item>
              <el-form-item :label='uiText("紧急度")'>
                <el-input v-model="form.priority" />
              </el-form-item>
              <el-form-item :label='uiText("制造地")'>
                <el-input v-model="form.manufacturingLocation" />
              </el-form-item>
            </div>
            <div>
              <el-form-item :label='uiText("模具印字")'>
                <el-input v-model="form.moldMarking" />
              </el-form-item>
              <el-form-item :label='uiText("订单类型")'>
                <el-select v-model="form.requirementType" clearable style="width: 100%">
                  <el-option :label='uiText("客户订单")' value="customer_requirement" />
                  <el-option :label='uiText("市场需求")' value="market_requirement" />
                </el-select>
              </el-form-item>
              <el-form-item :label='uiText("钉钉链接")'>
                <el-input v-model="form.referenceUrl" />
              </el-form-item>
              <el-form-item :label='uiText("手机功能")'>
                <el-input v-model="form.mobileFunction" type="textarea" :rows="3" />
              </el-form-item>
              <el-form-item :label='uiText("客户要求")'>
                <el-input v-model="form.customerRequirement" type="textarea" :rows="3" />
              </el-form-item>
            </div>
          </div>
        </section>

        <section v-if="!identityOnly" class="form-block">
          <div class="toolbar-row">
            <div>
              <h3 class="section-title">{{ uiText("工艺配置") }}</h3>
              <p class="page-panel-desc">
                {{ isProductLine ? uiText('新产品线先选标准模板，再补充工艺说明。') : uiText('新型号线显示父工艺继承摘要，并只录入差异工艺说明。') }}
              </p>
            </div>
            <el-button type="primary" plain @click="router.push('/processes')">{{ uiText("查看工艺路线中心") }}</el-button>
          </div>

          <div v-if="isProductLine" class="page-stack">
            <el-form-item :label='uiText("工艺模板")'>
              <el-select v-model="processTemplateKey" style="width: 100%">
                <el-option
                  v-for="item in processTemplates"
                  :key="item.templateKey"
                  :label="`${item.templateName} / ${item.category}`"
                  :value="item.templateKey"
                />
              </el-select>
            </el-form-item>

            <div class="template-card" v-if="selectedTemplate">
              <div class="toolbar-row">
                <strong>{{ selectedTemplate.templateName }}</strong>
                <el-tag effect="light">{{ selectedTemplate.operationCount }}{{ uiText(" 道工序") }}</el-tag>
              </div>
              <p class="page-panel-desc">{{ selectedTemplate.summary }}</p>
              <div class="tag-wrap">
                <el-tag v-for="step in selectedTemplate.highlightedSteps" :key="step" effect="light">{{ step }}</el-tag>
              </div>
            </div>

            <el-form-item :label='uiText("工艺补充说明")'>
              <el-input v-model="processNotes" type="textarea" :rows="4" :placeholder='uiText("补充模板之外的工艺约束、风险点和关键参数说明")' />
            </el-form-item>
          </div>

          <div v-else class="page-stack">
            <div class="template-card">
              <div class="toolbar-row">
                <strong>{{ parentProduct ? uiText('{value0} 工艺基线',{value0:(parentProduct.productName)}) : uiText('待选择父产品线') }}</strong>
                <el-tag effect="light">{{ form.moldAction === 'modify' ? uiText('改模分支') : form.moldAction === 'new' ? uiText('新开模分支') : uiText('无需模具变更') }}</el-tag>
              </div>
              <p class="page-panel-desc">
                {{ parentProduct ? uiText('默认继承父产品标准工艺、SOP/SIP 和测试框架，只在当前子版本补录差异工序。') : uiText('先选择父产品线后，再录入差异工艺说明。') }}
              </p>
            </div>

            <el-form-item :label='uiText("差异工艺说明")'>
              <el-input
                v-model="differenceProcessNotes"
                type="textarea"
                :rows="5"
                :placeholder='uiText("例如：iPhone18 孔位调整、黑色色母差异、改模判断、只需执行的差异测试等")'
              />
            </el-form-item>
          </div>

          <div class="detail-grid">
            <div>
              <el-form-item :label='uiText("表面工艺")'>
                <el-input v-model="form.surfaceProcess" />
              </el-form-item>
              <el-form-item :label='uiText("核心工艺摘要")'>
                <el-input v-model="form.coreProcess" type="textarea" :rows="4" />
              </el-form-item>
            </div>
            <div>
              <el-form-item :label='uiText("组成说明")'>
                <el-input v-model="form.composition" type="textarea" :rows="6" />
              </el-form-item>
            </div>
          </div>
        </section>

        <section v-if="!identityOnly" class="form-block">
          <div class="toolbar-row">
            <div>
              <h3 class="section-title">{{ uiText("成本结构") }}</h3>
              <p class="page-panel-desc">
                {{ isModelVariant ? uiText('新型号线只强调差异成本和增量投入。') : uiText('新产品线记录完整研发成本和成品成本基线。') }}
              </p>
            </div>
            <el-tag effect="light">{{ form.estimatedCostCurrency }}</el-tag>
          </div>

          <div class="cost-grid">
            <div v-for="item in form.costBreakdown" :key="item.category" class="cost-card">
              <strong>{{ item.category }}</strong>
              <el-input-number
                v-model="item.amount"
                :min="0"
                :precision="2"
                :step="0.5"
                style="width: 100%"
                @change="syncCostBreakdown"
              />
              <el-input v-model="item.note" :placeholder='uiText("补充说明")' />
              <div class="subtle-text">{{ uiText("占比 ") }}{{ Math.round(item.ratio * 100) }}%</div>
            </div>
          </div>

          <div class="cost-summary-grid">
            <div class="summary-pill">
              <span class="subtle-text">{{ uiText("预计成本") }}</span>
              <strong>{{ totalCost.toFixed(2) }} {{ form.estimatedCostCurrency }}</strong>
            </div>
            <div class="summary-pill">
              <span class="subtle-text">{{ uiText("研发成本") }}</span>
              <strong>{{ form.rdCost?.toFixed(2) || '0.00' }} {{ form.estimatedCostCurrency }}</strong>
            </div>
            <div class="summary-pill">
              <span class="subtle-text">{{ uiText("成品成本") }}</span>
              <strong>{{ form.productCost?.toFixed(2) || '0.00' }} {{ form.estimatedCostCurrency }}</strong>
            </div>
          </div>
        </section>

        <section v-if="!identityOnly" class="form-block">
          <div class="toolbar-row">
            <div>
              <h3 class="section-title">{{ isModelVariant ? uiText('差异测试配置') : uiText('完整测试配置') }}</h3>
              <p class="page-panel-desc">
                {{ isModelVariant ? uiText('新型号线只保留变化部分的测试计划。') : uiText('新产品线保留完整测试套件和量产前验证计划。') }}
              </p>
            </div>
            <el-button type="primary" plain @click="addTestItem">{{ uiText("新增测试项") }}</el-button>
          </div>

          <div class="page-stack">
            <div v-for="(item, index) in form.testItems" :key="`${item.name}-${index}`" class="test-card">
              <div class="test-card__grid">
                <el-input v-model="item.name" :placeholder='uiText("测试项名称")' />
                <el-input v-model="item.method" :placeholder='uiText("测试方法")' />
                <el-input v-model="item.owner" :placeholder='uiText("负责人")' />
                <el-input v-model="item.frequency" :placeholder='uiText("阶段")' />
                <el-input v-model="item.result" :placeholder='uiText("结果状态")' />
                <el-date-picker v-model="item.dueDate" type="date" value-format="YYYY-MM-DD" :placeholder='uiText("计划完成日")' />
              </div>
              <div class="test-card__actions">
                <el-button text type="danger" @click="removeTestItem(index)">{{ uiText("删除") }}</el-button>
              </div>
            </div>
          </div>
        </section>

        </template>
        <div class="toolbar-actions">
          <el-button @click="router.back()">{{ uiText("取消") }}</el-button>
          <el-button v-if="!identityOnly" type="primary" :loading="submitting" :disabled="templateNotReady || (catalogCreate && (!form.phoneModelCode || codePending))" @click="handleSubmit">{{ uiText("保存") }}</el-button>
        </div>
      </el-form>
    </section>
  </PageContainer>
</template>

<style scoped>
.catalog-model{max-width:720px}.catalog-model :deep(.el-form-item__content){gap:6px}
.mode-panel {
  margin-bottom: 24px;
}

.mode-grid,
.cost-grid,
.test-card__grid,
.cost-summary-grid {
  display: grid;
  gap: 16px;
}

.mode-grid {
  grid-template-columns: repeat(2, minmax(0, 1fr));
  margin-bottom: 16px;
}

.guide-card,
.template-card,
.cost-card,
.test-card {
  padding: 14px;
  border: 1px solid var(--plm-color-border-light);
  border-radius: var(--plm-radius-base);
  background: #fff;
}

.guide-card ul {
  margin: 10px 0 0;
  padding-left: 18px;
  color: var(--plm-color-text-secondary);
  line-height: 1.7;
}

.form-block {
  margin-top: 24px;
  padding-top: 20px;
  border-top: 1px solid var(--plm-color-border-light);
}

.cost-grid {
  grid-template-columns: repeat(4, minmax(0, 1fr));
}

.cost-card {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.cost-summary-grid {
  grid-template-columns: repeat(3, minmax(0, 1fr));
  margin-top: 16px;
}

.summary-pill {
  display: flex;
  flex-direction: column;
  gap: 6px;
  padding: 12px;
  border: 1px solid var(--plm-color-border-light);
  border-radius: var(--plm-radius-base);
  background: rgba(248, 250, 252, 0.9);
}

.test-card__grid {
  grid-template-columns: repeat(3, minmax(0, 1fr));
}

.test-card__actions {
  display: flex;
  justify-content: flex-end;
  margin-top: 8px;
}

.tag-wrap {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin-top: 10px;
}

.product-line-option {
  display: grid;
  gap: 2px;
  padding: 3px 0;
  white-space: normal;
  line-height: 1.35;
}

.product-line-option__name {
  color: #0f172a;
  font-weight: 600;
  overflow-wrap: anywhere;
}

.product-line-option__code {
  color: #64748b;
  font-size: 12px;
}

:global(.product-line-select-popper .el-select-dropdown__item) {
  height: auto;
  min-height: 36px;
  padding-top: 5px;
  padding-bottom: 5px;
}

@media (max-width: 1200px) {
  .mode-grid,
  .cost-grid,
  .test-card__grid,
  .cost-summary-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}

@media (max-width: 768px) {
  .mode-grid,
  .cost-grid,
  .test-card__grid,
  .cost-summary-grid {
    grid-template-columns: 1fr;
  }
}
</style>
