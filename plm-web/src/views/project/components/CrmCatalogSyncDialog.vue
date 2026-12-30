<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { isAxiosError } from 'axios'
import { t as uiText } from '@/locales'
import { useUserStore } from '@/stores/user'
import {
  findCrmProducts, getCrmDictionaries, getCrmSkuCandidates, getCrmSyncOptions, getCrmSyncStatus,
  retryCrmSkuBinding, retryCrmSync, submitCrmSync,
  type CrmCatalogAction, type CrmDictionary, type CrmOrderMode, type CrmProductCandidate, type CrmSkuCandidate, type CrmSpecField,
  type CrmSkuBindingTask, type CrmSyncInput, type CrmSyncJob, type CrmSyncOptions
} from '@/api/modules/crmCatalogSync'

const props = defineProps<{ contextId: number; modelProjectName?: string; launch?: boolean; mappingCodes?: string[] }>()
const visible = defineModel<boolean>({ required: true })
const user = useUserStore()
const options = ref<CrmSyncOptions>()
const dictionaries = ref<CrmDictionary[]>([])
const effective = ref<{ template?: CrmDictionary; codeGroups?: CrmDictionary[] } | null>(null)
const brands = ref<{ id: string; brandName: string }[]>([])
const availableSkus = ref<CrmSkuCandidate[]>([])
const candidates = ref<CrmProductCandidate[]>([])
const selectedProduct = ref('')
const keyword = ref('')
const searchPage = ref(1)
const searchTotal = ref(0)
const busy = ref(false)
const bindingRetryId = ref<number>()
const searching = ref(false)
const error = ref('')
const action = ref<CrmCatalogAction>('UPDATE')
const productMode = ref<'create' | 'bind'>('bind')
const templateId = ref('')
const source = ref('SELF_DEVELOPED')
const supplierIds = ref<string[]>([])
const tagIds = ref<string[]>([])
const hasVersion = ref(false)
const orderModes = ref<CrmOrderMode[]>()
const defaultOrderModes: CrmOrderMode[] = ['NO_PRINT', 'PC_PRINT', 'PC_PRINT_X2']
const orderModeOptions = [
  { value: 'NO_PRINT', label: '不打印', printing: false },
  { value: 'PC_PRINT', label: '打印', printing: true },
  { value: 'PC_PRINT_X2', label: '打印 PCx2', printing: true },
  { value: 'TWO_IN_ONE', label: '二合一', printing: false },
  { value: 'THREE_IN_ONE', label: '三合一', printing: false }
] as const
const productLanguages = [
  { name: 'name', nameLabel: '中文名称', description: 'descriptionZh', descriptionLabel: '中文描述' },
  { name: 'seriesNameEn', nameLabel: '英文名称', description: 'descriptionEn', descriptionLabel: '英文描述' },
  { name: 'seriesNameEs', nameLabel: '西语名称', description: 'descriptionEs', descriptionLabel: '西语描述' }
] as const
const blankProductText = {
  name: '', seriesNameEn: '', seriesNameEs: '', descriptionZh: '', descriptionEn: '', descriptionEs: ''
}
const productText = ref({ ...blankProductText })
const seriesCode = ref('')
const mainImage = ref('')
const selected = ref<number[]>([])
const mappingIds = ref<number[]>([])
const skuInputs = ref<Record<number, Omit<CrmSyncInput['skus'][number], 'skuId'>>>({})
let epoch = 0
let timer: ReturnType<typeof setTimeout> | undefined
let pendingRequest: { id: string; signature: string } | undefined
const templates = computed(() => dictionaries.value.filter(d => d.kind === 'SPEC_TEMPLATE' && d.active !== false))
const suppliers = computed(() => dictionaries.value.filter(d => d.kind === 'SUPPLIER' && d.active !== false))
const tagGroups = computed(() => dictionaries.value
  .filter(row => row.kind === 'TAG_GROUP' && row.active !== false)
  .map(row => ({ id: row.id, name: row.name, options: row.options?.filter(option => option.active !== false) ?? [] }))
  .filter(row => row.options.length > 0))
const template = computed(() => create.value ? templates.value.find(d => d.id === templateId.value)
  : effective.value?.template ?? templates.value.find(d => d.id === templateId.value))
const availableOrderModes = computed(() => orderModeOptions.filter(mode => hasVersion.value || !mode.printing))
const selectedOrderModes = computed({
  get: () => (orderModes.value ?? template.value?.sales?.orderModes ?? defaultOrderModes)
    .filter(mode => availableOrderModes.value.some(option => option.value === mode)),
  set: (modes: CrmOrderMode[]) => { orderModes.value = modes }
})
const binding = computed(() => candidates.value.find(p => p.crmProductId === selectedProduct.value))
const create = computed(() => !options.value?.link && productMode.value === 'create')
const hasSelection = computed(() => selected.value.length > 0 || mappingIds.value.length > 0)
const missingPublicationOrderMode = computed(() => create.value && action.value === 'PUBLISH'
  && !!template.value && selectedOrderModes.value.length === 0)
const bindingOnly = computed(() => action.value === 'UPDATE' && !create.value && !options.value?.link && !hasSelection.value)
const running = computed(() => options.value?.jobs.some(j => ['pending', 'running'].includes(j.state)) ?? false)
const receiptRows = computed(() => {
  const receipts = options.value?.receipts ?? []
  const tasks = options.value?.skuBindingTasks ?? []
  const receiptKey = (itemCode: string, crmSkuId: string | null) => JSON.stringify([itemCode, crmSkuId])
  const receiptsByKey = new Map(receipts.map(row => [receiptKey(row.itemCode, row.crmSkuId), row]))
  const taskKeys = new Set(tasks.map(row => receiptKey(row.itemCode, row.crmSkuId)))
  return [
    ...tasks.map(task => ({
      ...receiptsByKey.get(receiptKey(task.itemCode, task.crmSkuId)),
      ...task,
      externalSkuId: task.localSkuId == null ? null : String(task.localSkuId),
    })),
    ...receipts.filter(row => !taskKeys.has(receiptKey(row.itemCode, row.crmSkuId)))
      .map(row => ({ ...row, bindingTaskId: null, status: 'bound' as const, reason: '' }))
  ]
})
const bindingLabels: Record<CrmSkuBindingTask['status'], string> = {
  waiting: '待绑定', running: '待绑定', bound: '已绑定', pending_review: '待核对', failed: '失败'
}
const canSubmit = computed(() => {
  const current = options.value
  if (!current?.enabled || !current.canWrite || running.value || busy.value) return false
  if (action.value === 'UNPUBLISH') return current.canUnpublish && !!current.link
  if (create.value) return current.canPublish && !!template.value && !!productText.value.name.trim()
    && hasSelection.value && !missingPublicationOrderMode.value
  if (!current.link && !binding.value) return false
  return action.value === 'PUBLISH' ? current.canPublish : hasSelection.value || bindingOnly.value
})
const jobLabels: Record<string, string> = { pending: '等待同步', running: '同步中', done: '已同步', failed: '同步失败',
  PUBLISHED: 'Shop 已上架', UNPUBLISHED: 'Shop 已下架', NOT_SELLABLE: '暂无可售 SKU',
  UNKNOWN: '等待 Shop 确认', UPDATE: '商品同步', PUBLISH: '新品上架', UNPUBLISH: '商品下架',
  MODEL: '型号同步', MOLD_STATUS: '开模状态同步', BIND_PRODUCT: '绑定 CRM 商品', BOUND: '已绑定' }
const label = (value: string) => uiText(jobLabels[value] ?? value)
function message(error: unknown) {
  const detail = isAxiosError(error) ? error.response?.data?.message : undefined
  if (typeof detail === 'string' && detail.trim()) return uiText(detail)
  return error instanceof Error ? error.message : uiText('CRM 同步失败')
}

function fieldOptions(field: CrmSpecField) {
  const groups = !create.value && effective.value?.codeGroups?.length ? effective.value.codeGroups : dictionaries.value
  return (field.codeGroupId ? groups.find(d => d.id === field.codeGroupId)?.options ?? [] : field.options ?? [])
    .filter(option => option.active !== false)
}

function setSpec(skuId: number, field: string, value: unknown) {
  const row = skuInputs.value[skuId]
  if (!row) return
  row.specValues = { ...row.specValues }
  if (value === '' || value === null || value === undefined) delete row.specValues[field]
  else row.specValues[field] = value
}

async function open() {
  const current = ++epoch
  busy.value = true
  bindingRetryId.value = undefined
  error.value = ''
  options.value = undefined
  candidates.value = []
  selectedProduct.value = ''
  availableSkus.value = []
  effective.value = null
  dictionaries.value = []
  brands.value = []
  mappingIds.value = []
  selected.value = []
  skuInputs.value = {}
  pendingRequest = undefined
  templateId.value = ''
  supplierIds.value = []
  tagIds.value = []
  hasVersion.value = false
  orderModes.value = undefined
  seriesCode.value = ''
  mainImage.value = ''
  source.value = 'SELF_DEVELOPED'
  try {
    const data = await getCrmSyncOptions(props.contextId)
    if (current !== epoch) return
    options.value = data
    schedulePoll()
    action.value = props.launch && data.canPublish ? 'PUBLISH' : 'UPDATE'
    productMode.value = props.launch && data.canPublish ? 'create' : 'bind'
    keyword.value = data.product.name
    productText.value = { ...blankProductText, name: data.product.name }
    selected.value = data.skus.filter(row => row.inContext).map(row => row.sku.id)
    skuInputs.value = Object.fromEntries(data.skus.map(row => [row.sku.id, {
      moldSetIds: row.molds.length === 1 ? [row.molds[0]!.id] : row.linkedMoldSetIds.filter(id => row.molds.some(mold => mold.id === id))
    }]))
    if (props.mappingCodes?.length) {
      mappingIds.value = data.mappings.filter(row => props.mappingCodes?.includes(row.code)).map(row => row.id)
      selected.value = []
      selectMapping(mappingIds.value)
    }
    if (data.enabled) {
      const remote = await getCrmDictionaries(props.contextId)
      if (current !== epoch) return
      dictionaries.value = remote.catalog
      brands.value = remote.brands
      const savedTemplate = data.link?.catalog.templateId
      if (typeof savedTemplate === 'string') templateId.value = savedTemplate
      if (data.link && data.canWrite) await loadSkuCandidates(data.link.seriesId, current)
    }
  } catch (e) {
    if (current === epoch) error.value = message(e)
  } finally {
    if (current === epoch) busy.value = false
  }
}

async function search(page = 1) {
  searching.value = true
  const current = epoch
  try {
    const data = await findCrmProducts(props.contextId, keyword.value, page)
    if (current !== epoch) return
    const chosen = binding.value
    candidates.value = chosen && !data.records.some(p => p.crmProductId === chosen.crmProductId)
      ? [chosen, ...data.records] : data.records
    searchPage.value = page
    searchTotal.value = data.total
  } catch (e) {
    if (current === epoch) error.value = message(e)
  } finally {
    if (current === epoch) searching.value = false
  }
}

async function loadSkuCandidates(series: string, current = epoch) {
  if (!options.value?.skus.length) return
  const rows = await getCrmSkuCandidates(props.contextId, series)
  if (current === epoch && (series === options.value?.link?.seriesId || series === binding.value?.productSeriesId)) {
    availableSkus.value = rows.records
    effective.value = rows.config
  }
}

async function selectProduct() {
  for (const input of Object.values(skuInputs.value)) delete input.crmSkuId
  availableSkus.value = []
  effective.value = null
  if (!binding.value) return
  try { await loadSkuCandidates(binding.value.productSeriesId) } catch (e) { error.value = message(e) }
}

function selectMapping(ids: number[]) {
  const extra = options.value?.mappings.filter(row => ids.includes(row.id)).flatMap(row => row.skuIds) ?? []
  selected.value = [...new Set([...selected.value, ...extra])]
}

async function refresh() {
  const current = epoch
  const data = await getCrmSyncStatus(props.contextId)
  if (current !== epoch || !options.value) return
  const previousSeries = options.value.link?.seriesId
  Object.assign(options.value, data)
  if (options.value.canWrite && data.link && data.link.seriesId !== previousSeries) {
    await loadSkuCandidates(data.link.seriesId, current)
  }
}

function schedulePoll() {
  if (timer) clearTimeout(timer)
  if (!visible.value || !options.value || (!options.value.enabled && !options.value.skuBindingTasks?.length)) return
  timer = setTimeout(async () => {
    try { await refresh() } catch { /* The next poll can recover from a transient read failure. */ }
    schedulePoll()
  }, running.value ? 2500 : 8000)
}

async function submit() {
  if (!canSubmit.value || !options.value) return
  if (action.value === 'UNPUBLISH') {
    try { await ElMessageBox.confirm(uiText('确认将此商品从 CRM 下架？'), uiText('下架 CRM 商品')) }
    catch { return }
  }
  const input: CrmSyncInput = {
    requestId: '', action: action.value, createProduct: create.value,
    skus: selected.value.map(skuId => {
      const row = { ...skuInputs.value[skuId] }
      if (row.specValues && !Object.keys(row.specValues).length) delete row.specValues
      return { skuId, ...row }
    }), mappingIds: mappingIds.value
  }
  if (create.value && template.value) {
    input.catalog = { templateId: template.value.id, templateRevision: template.value.revision,
      supplierIds: supplierIds.value, source: source.value }
    for (const language of productLanguages) {
      const name = productText.value[language.name].trim()
      const description = productText.value[language.description].trim()
      if (name) input[language.name] = name
      if (description) input[language.description] = description
    }
    input.hasVersion = hasVersion.value
    if (orderModes.value !== undefined) input.catalog.sales = { orderModes: selectedOrderModes.value }
    if (tagIds.value.length) input.catalog.tagIds = tagIds.value
    if (seriesCode.value.trim()) input.seriesCode = seriesCode.value.trim()
    if (mainImage.value.trim()) input.mainImage = mainImage.value.trim()
  } else if (selectedProduct.value) input.existingCrmProductId = selectedProduct.value
  if (bindingOnly.value) input.bindProductOnly = true
  const signature = JSON.stringify(input)
  if (pendingRequest?.signature !== signature) {
    const id = Array.from(crypto.getRandomValues(new Uint8Array(16)), byte => byte.toString(16).padStart(2, '0')).join('')
    pendingRequest = { id, signature }
  }
  input.requestId = pendingRequest.id
  busy.value = true
  error.value = ''
  try {
    await submitCrmSync(props.contextId, input)
    pendingRequest = undefined
    await refresh()
    schedulePoll()
  } catch (e) {
    error.value = message(e)
  } finally {
    busy.value = false
  }
}

async function retry(job: CrmSyncJob) {
  busy.value = true
  error.value = ''
  try {
    await retryCrmSync(props.contextId, job.jobId)
    await refresh()
    schedulePoll()
  } catch (e) {
    error.value = message(e)
  } finally {
    busy.value = false
  }
}

async function retrySkuBinding(taskId: number) {
  const current = epoch
  bindingRetryId.value = taskId
  error.value = ''
  try {
    await retryCrmSkuBinding(props.contextId, taskId)
    if (current === epoch) await refresh()
  } catch (e) {
    if (current === epoch) error.value = message(e)
  } finally {
    if (current === epoch) bindingRetryId.value = undefined
  }
}

watch(() => [visible.value, props.contextId], () => {
  if (visible.value) void open()
  else { ++epoch; if (timer) clearTimeout(timer) }
}, { immediate: true })
watch(templateId, () => { orderModes.value = undefined })
watch(() => user.token, () => { visible.value = false })
onBeforeUnmount(() => { ++epoch; if (timer) clearTimeout(timer) })
</script>

<template>
  <el-dialog v-model="visible" :title="launch ? uiText('一键上架 CRM') : uiText('同步 CRM')" width="min(960px, 96vw)" append-to-body>
    <section v-loading="busy" class="crm-form">
      <el-alert v-if="error" type="error" :title="error" show-icon :closable="false"/>
      <template v-if="options">
        <dl v-if="modelProjectName" class="crm-grid crm-scope">
          <div>
            <dt>{{ uiText('所属产品') }}</dt>
            <dd>{{ options.product.name }}</dd>
          </div>
          <div>
            <dt>{{ uiText('型号项目') }}</dt>
            <dd>{{ modelProjectName }}</dd>
          </div>
        </dl>
        <h3 v-else>{{ options.product.name }}</h3>
        <el-alert v-if="!options.enabled" type="info" :title="uiText('CRM 商品同步尚未启用')" :closable="false"/>
        <div v-for="job in options.jobs" :key="job.jobId" class="crm-job">
          <div>
            <strong>{{ label(job.action) }}</strong>
            <span> · {{ label(job.action === 'BIND_PRODUCT' && job.state === 'done' ? 'BOUND' : job.result?.publication || job.state) }}</span>
            <div v-if="job.error" class="crm-error">{{ job.error }}</div>
            <div v-for="detail in [...(job.result?.errors ?? []), ...(job.result?.sellabilityErrors ?? [])]" :key="detail" class="crm-error">{{ detail }}</div>
          </div>
          <el-button v-if="job.state === 'failed' && options.canWrite && options.enabled" :disabled="busy || running" @click="retry(job)">{{ uiText('重试') }}</el-button>
        </div>
        <div v-if="options.modelSync.some(row => row.state !== 'done')" class="crm-pending">
          <span v-for="row in options.modelSync.filter(item => item.state !== 'done')" :key="row.phoneId">
            {{ row.name }} · {{ row.error || uiText('待同步正式 SKU') }}
          </span>
        </div>

        <template v-if="options.enabled && options.canWrite">
          <el-form label-position="top" :disabled="busy || running">
            <el-form-item v-if="options.canPublish || (options.canUnpublish && options.link)" :label="uiText('CRM 操作')">
              <el-radio-group v-model="action">
                <el-radio-button v-if="options.canPublish" value="PUBLISH">{{ uiText('上架') }}</el-radio-button>
                <el-radio-button value="UPDATE">{{ uiText('同步资料') }}</el-radio-button>
                <el-radio-button v-if="options.canUnpublish && options.link" value="UNPUBLISH">{{ uiText('下架') }}</el-radio-button>
              </el-radio-group>
            </el-form-item>
            <template v-if="action !== 'UNPUBLISH'">
              <el-form-item v-if="!options.link && options.canPublish" :label="uiText('CRM 商品')">
                <el-radio-group v-model="productMode">
                  <el-radio value="create">{{ uiText('新建商品') }}</el-radio>
                  <el-radio value="bind">{{ uiText('绑定已有商品') }}</el-radio>
                </el-radio-group>
              </el-form-item>
              <div v-if="create" class="crm-grid">
                <el-form-item :label="uiText('规格模板')" required><el-select v-model="templateId" filterable>
                  <el-option v-for="row in templates" :key="row.id" :label="row.name" :value="row.id"/>
                </el-select></el-form-item>
                <el-form-item :label="uiText('商品来源')"><el-select v-model="source">
                  <el-option :label="uiText('自研款')" value="SELF_DEVELOPED"/><el-option :label="uiText('贸易款')" value="EXTERNAL_PURCHASE"/>
                </el-select></el-form-item>
                <el-form-item :label="uiText('供应商')"><el-select v-model="supplierIds" multiple filterable clearable>
                  <el-option v-for="row in suppliers" :key="row.id" :label="row.name" :value="row.id"/>
                </el-select></el-form-item>
                <el-form-item :label="uiText('CRM 系列码')"><el-input v-model="seriesCode" :placeholder="uiText('留空时使用成品码的系列段')"/></el-form-item>
                <el-form-item :label="uiText('商品主图')"><el-input v-model="mainImage" :placeholder="uiText('CRM 可访问的图片地址或附件 ID')"/></el-form-item>
                <el-form-item :label="uiText('是否有版本')">
                  <el-switch v-model="hasVersion" :active-text="uiText('支持打印款')" data-test="crm-has-version"/>
                </el-form-item>
                <el-form-item :label="uiText('下单方式')"
                  :error="missingPublicationOrderMode ? uiText('上架前请启用至少一种可用下单方式') : undefined">
                  <el-select v-model="selectedOrderModes" multiple collapse-tags collapse-tags-tooltip
                    :disabled="!template" data-test="crm-order-modes">
                    <el-option v-for="mode in availableOrderModes" :key="mode.value" :label="uiText(mode.label)" :value="mode.value"/>
                  </el-select>
                </el-form-item>
                <el-form-item :label="uiText('商品标签')">
                  <el-select v-model="tagIds" multiple filterable clearable collapse-tags collapse-tags-tooltip
                    :disabled="!tagGroups.length" :placeholder="uiText(tagGroups.length ? '选填' : 'CRM 暂无可选标签')" data-test="crm-tags">
                    <el-option-group v-for="group in tagGroups" :key="group.id" :label="group.name">
                      <el-option v-for="tag in group.options" :key="tag.id" :label="tag.name" :value="tag.id"/>
                    </el-option-group>
                  </el-select>
                </el-form-item>
                <div class="crm-grid crm-product-text">
                  <div v-for="language in productLanguages" :key="language.name">
                    <el-form-item :label="uiText(language.nameLabel)" :required="language.name === 'name'">
                      <el-input v-model="productText[language.name]" :maxlength="128" :data-test="language.name"/>
                    </el-form-item>
                    <el-form-item :label="uiText(language.descriptionLabel)">
                      <el-input v-model="productText[language.description]" type="textarea" :autosize="{ minRows: 2, maxRows: 4 }"
                        :data-test="language.description"/>
                    </el-form-item>
                  </div>
                </div>
              </div>
              <el-form-item v-else-if="!options.link"
                :label="uiText(modelProjectName ? '为所属产品选择 CRM 商品' : '绑定已有 CRM 商品')">
                <div class="crm-bind">
                  <el-input v-model="keyword" :placeholder="uiText('搜索 CRM 商品')" @keyup.enter="search()"/>
                  <el-button :loading="searching" @click="search()">{{ uiText('查询') }}</el-button>
                  <el-select v-model="selectedProduct" filterable clearable :placeholder="uiText('选择对应的 CRM 商品')" @change="selectProduct">
                    <el-option v-for="row in candidates" :key="row.crmProductId"
                      :disabled="!!row.externalProductId && row.externalProductId !== String(options.product.id)"
                      :label="[row.productName || row.seriesNameZh || row.crmProductId, row.seriesCode].filter(Boolean).join(' · ')" :value="row.crmProductId"/>
                  </el-select>
                </div>
                <div v-if="modelProjectName" class="crm-scope-note">{{ uiText('同一 PLM 产品只需绑定一次') }}</div>
                <el-pagination v-if="searchTotal > 30" small :total="searchTotal" :page-size="30" :current-page="searchPage" layout="prev, pager, next" @current-change="search"/>
              </el-form-item>

              <h4>{{ uiText(modelProjectName ? '该型号的普通 SKU' : '普通 SKU') }}</h4>
              <el-empty v-if="!options.skus.length" :description="uiText(bindingOnly
                ? '可以先绑定 PLM 产品，投产确认生成正式 SKU 后再同步'
                : '待投产确认首条完整普通成品 SKU')" :image-size="48"/>
              <el-checkbox-group v-model="selected">
                <div v-for="row in options.skus" :key="row.sku.id" class="sku-row">
                  <el-checkbox :value="row.sku.id">{{ row.sku.itemCode }} · {{ row.sku.phoneName || row.sku.name }} {{ row.sku.colorName }}</el-checkbox>
                  <div v-if="selected.includes(row.sku.id) && skuInputs[row.sku.id]" class="crm-grid sku-fields">
                    <el-form-item v-if="availableSkus.some(item => item.itemCode === row.sku.itemCode) &&
                      !options.receipts.some(item => item.localSkuId === row.sku.id)" :label="uiText('绑定已有 CRM SKU')">
                      <el-select v-model="skuInputs[row.sku.id]!.crmSkuId" clearable>
                        <el-option v-for="item in availableSkus.filter(item => item.itemCode === row.sku.itemCode)"
                          :key="item.id" :label="[item.itemCode, item.modelName, item.colorNameZh, item.id].filter(Boolean).join(' · ')" :value="item.id"/>
                      </el-select>
                    </el-form-item>
                    <el-form-item v-if="row.sku.phoneCode" :label="uiText('CRM 品牌')">
                      <el-select v-model="skuInputs[row.sku.id]!.crmBrandId" filterable clearable :placeholder="row.sku.brandName">
                        <el-option v-for="item in brands" :key="item.id" :label="item.brandName" :value="item.id"/>
                      </el-select>
                    </el-form-item>
                    <el-form-item v-if="row.molds.length > 1" :label="uiText('关联实物套')">
                      <el-select v-model="skuInputs[row.sku.id]!.moldSetIds" multiple clearable>
                        <el-option v-for="mold in row.molds" :key="mold.id" :label="(mold.name || '#'+mold.id) + (mold.arrived ? ' · '+uiText('已抵墨') : '')" :value="mold.id"/>
                      </el-select>
                    </el-form-item>
                    <el-form-item v-if="template?.hasVersion" :label="uiText('版本')"><el-input v-model="skuInputs[row.sku.id]!.version"/></el-form-item>
                    <el-form-item v-if="template?.legacyCombo" :label="uiText('套餐')"><el-input v-model="skuInputs[row.sku.id]!.comboName"/></el-form-item>
                    <el-form-item v-for="field in template?.fields ?? []" :key="field.id" :label="field.name" :required="field.required">
                      <el-select v-if="fieldOptions(field).length" :model-value="skuInputs[row.sku.id]?.specValues?.[field.id] as string | undefined"
                        filterable clearable @update:model-value="setSpec(row.sku.id, field.id, $event)">
                        <el-option v-for="item in fieldOptions(field)" :key="item.id" :label="item.name" :value="item.id"/>
                      </el-select>
                      <el-input-number v-else-if="field.type === 'NUMBER'" :model-value="skuInputs[row.sku.id]?.specValues?.[field.id] as number | undefined"
                        @update:model-value="setSpec(row.sku.id, field.id, $event)"/>
                      <el-input v-else :model-value="skuInputs[row.sku.id]?.specValues?.[field.id] as string | undefined"
                        @update:model-value="setSpec(row.sku.id, field.id, $event)"/>
                    </el-form-item>
                  </div>
                </div>
              </el-checkbox-group>

              <template v-if="options.mappings.length">
                <h4>{{ uiText('CRM 共用款') }}</h4>
                <el-checkbox-group v-model="mappingIds" @change="selectMapping">
                  <el-checkbox v-for="row in options.mappings" :key="row.id" :value="row.id" :disabled="!row.moldSetIds.length">
                    {{ row.code }}
                  </el-checkbox>
                </el-checkbox-group>
              </template>
            </template>
          </el-form>
        </template>
        <template v-if="receiptRows.length">
          <h4>{{ uiText('CRM SKU 回执') }}</h4>
          <el-table :data="receiptRows" size="small">
            <el-table-column prop="itemCode" :label="uiText('CRM 完整编码')" min-width="155"/>
            <el-table-column prop="externalSkuId" label="PLM SKU ID" min-width="100" show-overflow-tooltip/>
            <el-table-column prop="crmSkuId" label="CRM SKU ID" min-width="130" show-overflow-tooltip/>
            <el-table-column :label="uiText('绑定状态')" min-width="90">
              <template #default="{ row }">
                <el-tag size="small" :type="row.status === 'bound' ? 'success' : row.status === 'failed' ? 'danger' : 'warning'">
                  {{ uiText(bindingLabels[row.status as CrmSkuBindingTask['status']]) }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column :label="uiText('开模状态')" min-width="100">
              <template #default="{ row }">{{ row.moldStatus === '1' ? uiText('已开模') : row.moldStatus === '2' ? uiText('未开模') : '—' }}</template>
            </el-table-column>
            <el-table-column :label="uiText('原因')" min-width="160" show-overflow-tooltip>
              <template #default="{ row }">{{ row.reason ? uiText(row.reason) : '—' }}</template>
            </el-table-column>
            <el-table-column v-if="options.canWrite" :label="uiText('操作')" min-width="100">
              <template #default="{ row }">
                <el-button v-if="row.bindingTaskId && ['pending_review', 'failed'].includes(row.status)"
                  link type="primary" :disabled="bindingRetryId !== undefined" :loading="bindingRetryId === row.bindingTaskId"
                  @click="retrySkuBinding(row.bindingTaskId)">{{ uiText('重新核验') }}</el-button>
              </template>
            </el-table-column>
          </el-table>
        </template>
      </template>
    </section>
    <template #footer>
      <el-button @click="visible = false">{{ uiText('关闭') }}</el-button>
      <el-button v-if="options?.enabled && options.canWrite" type="primary" :disabled="!canSubmit" :loading="busy" @click="submit">
        {{ bindingOnly ? uiText(modelProjectName ? '确认绑定所属产品' : '确认绑定商品')
          : action === 'PUBLISH' ? uiText('一键上架 CRM')
          : action === 'UNPUBLISH' ? uiText('下架 CRM 商品') : uiText('同步 CRM') }}
      </el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.crm-form{display:flex;flex-direction:column;gap:12px;min-height:56px}
h3,h4{margin:0 0 8px}
.crm-job,.sku-row{border:1px solid var(--el-border-color-light);border-radius:6px;padding:8px 12px}
.crm-job{display:flex;align-items:flex-start;justify-content:space-between;gap:12px}
.crm-error{color:var(--el-color-danger);overflow-wrap:anywhere}
.crm-pending{display:grid;gap:4px;color:var(--el-text-color-secondary)}
.crm-grid{display:grid;grid-template-columns:repeat(auto-fit,minmax(185px,1fr));column-gap:12px}
.crm-product-text{grid-column:1/-1}
.crm-scope{margin:0;row-gap:8px}
.crm-scope dt,.crm-scope-note{color:var(--el-text-color-secondary);font-size:var(--el-font-size-small)}
.crm-scope dd{margin:4px 0 0;font-weight:600}
.sku-row+.sku-row{margin-top:6px}
.sku-fields .el-form-item{margin-bottom:6px}
.crm-bind{display:grid;grid-template-columns:minmax(120px,1fr) auto minmax(180px,1fr);gap:8px;width:100%}
.crm-bind .el-select,.crm-grid .el-select{width:100%}
@media(max-width:600px){.crm-bind{grid-template-columns:minmax(0,1fr) auto}.crm-bind .el-select{grid-column:1/-1}}
</style>
