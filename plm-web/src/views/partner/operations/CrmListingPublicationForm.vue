<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import type { CrmDictionary, CrmOrderMode, CrmProductCandidate, CrmSpecField } from '@/api/modules/crmCatalogSync'
import { crmListingProductCandidates, crmListingPublicationTarget } from '@/api/modules/partnerOperations'
import type { CrmListingPublication, CrmListingPushOptions, CrmListingSku, CrmListingSkuPublication, CrmListingSource,
  CrmListingTarget, CrmListingTargetDetails } from '@/types/partnerLifecycle'
import { partnerError } from '@/utils/partnerError'

const props = defineProps<{ option: CrmListingPushOptions; dictionaries: CrmDictionary[]; linked?: CrmListingTargetDetails; saving: boolean }>()
const emit = defineEmits<{ change: [CrmListingPublication | null] }>()
const drafts = ref<Record<number, CrmListingSkuPublication>>({})
const selected = ref<number[]>([])
const mode = ref<'create' | 'bind'>(props.linked ? 'bind' : 'create')
const target = ref<CrmListingTargetDetails | undefined>(props.linked)
const targetId = ref(props.linked?.crmProductId ?? '')
const keyword = ref(props.option.product.name)
const candidates = ref<CrmProductCandidate[]>([])
const candidateTotal = ref(0), candidatePage = ref(0)
const searching = ref(false), resolving = ref(false), error = ref('')
let searchEpoch = 0, targetEpoch = 0
onBeforeUnmount(() => { searchEpoch++; targetEpoch++ })

const source = ref<CrmListingSource>(props.linked?.catalog.source || 'EXTERNAL_PURCHASE')
const templateId = ref(props.option.plmTemplate?.id || '')
const hasVersion = ref(props.linked?.hasVersion ?? false)
const supplierIds = ref<string[]>([...(props.linked?.catalog.supplierIds ?? [])])
const tagIds = ref<string[]>([...(props.linked?.catalog.tagIds ?? [])])
const mold = ref(props.linked?.catalog.sales?.mold ?? false)
const production = ref(props.linked?.catalog.sales?.production ?? false)
const orderModes = ref<CrmOrderMode[]>([...(props.linked?.catalog.sales?.orderModes ?? ['NO_PRINT'])])
const updateProductTranslations = ref(false)

const dynamicTemplate = computed(() => props.option.plmTemplate ? ({
  id: props.option.plmTemplate.id, kind: 'SPEC_TEMPLATE', name: props.option.plmTemplate.name,
  nameEn: props.option.plmTemplate.nameEn, nameEs: props.option.plmTemplate.nameEs,
  revision: props.option.plmTemplate.revision, active: true, codingMode: 'NONE', legacyPhone: false,
  mode: 'PLM_DYNAMIC', templateOrigin: 'PLM', codeGeneration: 'PLM_SUPPLIED',
  fields: props.option.plmTemplate.definition?.fields ?? [], sales: props.option.plmTemplate.sales ?? {}
} as CrmDictionary) : undefined)
const templates = computed(() => [...(dynamicTemplate.value ? [dynamicTemplate.value] : []), ...props.dictionaries.filter(row => row.kind === 'SPEC_TEMPLATE' && row.active !== false)])
const dynamic = computed(() => !!props.option.plmTemplate)
const suppliers = computed(() => props.dictionaries.filter(row => row.kind === 'SUPPLIER' && row.active !== false))
const tagGroups = computed(() => props.dictionaries.filter(row => row.kind === 'TAG_GROUP' && row.active !== false)
  .map(group => ({ ...group, options: (group.options ?? []).filter(option => option.active !== false) })))
const template = computed(() => dynamic.value
  ? dynamicTemplate.value
  : mode.value === 'create'
    ? templates.value.find(row => row.id === templateId.value)
    : target.value?.catalog.template)
const phoneFields = new Set(['brandName', 'modelName', 'phoneModelId', 'phoneBrandId', 'colorCode', 'colorShortCode',
  'colorNameZh', 'colorNameEn', 'colorNameEs', 'comboName', 'version', 'moldStatus'])
const partnerCodeParts = computed(() => {
  if (dynamic.value) return [{ groupId: '', fieldId: '', index: 0 }, { groupId: '', fieldId: '', index: 1 }, { groupId: '', fieldId: '', index: 2 }, { groupId: '', fieldId: '', index: 3 }]
  const chosen = template.value
  if (!chosen || chosen.legacyPhone || chosen.codingMode !== 'AUTO' || !chosen.codingRuleId) return []
  const rule = props.dictionaries.find(row => row.kind === 'CODE_RULE' && row.id === chosen.codingRuleId)
  const parts = rule?.parts ?? []
  if (rule?.separator || parts.length !== 4 || parts.some(part => part.source !== 'CODE_GROUP' || !part.codeGroupId)) return []
  const groups = target.value?.catalog.codeGroups ?? props.dictionaries.filter(row => row.kind === 'CODE_GROUP')
  const sources = parts.map(part => groups.find(group => group.id === part.codeGroupId)?.masterSource ?? '')
  if (sources[0] || sources[1] || sources[2] !== 'PHONE_MODEL' || sources[3] !== 'COLOR_ENCODING') return []
  const fields = parts.map(part => chosen.codeBindings?.[part.id])
  if (parts.some((part, index) => index < 2
    ? !chosen.seriesCodeParts?.includes(part.id) || !!fields[index]
    : chosen.seriesCodeParts?.includes(part.id) || !fields[index]
      || !chosen.fields?.some(field => field.id === fields[index] && field.codeGroupId === part.codeGroupId))) return []
  const modelField = chosen.fields?.find(field => field.id === fields[2])
  const colorField = chosen.fields?.find(field => field.id === fields[3])
  const brandFields = chosen.fields?.filter(field => field.valueSource === 'PHONE_BRAND') ?? []
  if (modelField?.type !== 'SELECT' || !modelField.groupable
    || colorField?.type !== 'SELECT' || !colorField.displayAsSwatch
    || brandFields.length !== 1 || brandFields[0].type !== 'TEXT' || !brandFields[0].required || !brandFields[0].groupable) return []
  return parts.map((part, index) => ({ groupId: part.codeGroupId!, fieldId: fields[index] || '', index }))
})
const extraFields = computed(() => dynamic.value ? [] : (template.value?.fields ?? []).filter(field =>
  field.valueSource !== 'PHONE_BRAND'
  && (!template.value?.legacyPhone || !phoneFields.has(field.id))
  && !partnerCodeParts.value.some(part => part.fieldId === field.id)))
const alreadyListed = computed(() => new Set(props.option.publishedSpecIds ?? []))
const allowedSkus = computed(() => new Set(props.option.skus.filter(sku => sku.eligible && !alreadyListed.value.has(sku.specId)
  && (!template.value?.legacyPhone || !!sku.phoneModelCode)).map(sku => sku.specId)))
const orderChoices: { value: CrmOrderMode; label: string; needsVersion?: boolean }[] = [
  { value: 'NO_PRINT', label: '不印刷' }, { value: 'PC_PRINT', label: 'PC 印刷', needsVersion: true },
  { value: 'PC_PRINT_X2', label: 'PC 双片印刷', needsVersion: true }, { value: 'TWO_IN_ONE', label: '二合一' },
  { value: 'THREE_IN_ONE', label: '三合一' },
]
const availableOrders = computed(() => orderChoices.filter(item => !item.needsVersion || hasVersion.value))
const restrictedTemplate = computed(() => mode.value === 'create' && template.value?.legacyCombo)
const formDisabled = computed(() => props.saving || !props.option.canSubmit || !!props.option.reasons.length)

function fieldOptions(field: CrmSpecField) {
  const groups = target.value?.catalog.codeGroups ?? props.dictionaries
  return (field.codeGroupId ? groups.find(row => row.id === field.codeGroupId)?.options ?? [] : field.options ?? [])
    .filter(option => option.active !== false)
}

function savedSku(sku: CrmListingSku) {
  const codes = new Set([sku.skuCode, sku.crmItemCode].map(value => value?.trim().toUpperCase()).filter(Boolean))
  const matches = (target.value?.skus ?? []).filter(row => codes.has(row.itemCode.trim().toUpperCase()))
  return matches.length === 1 ? matches[0] : undefined
}

function initializeSku(sku: CrmListingSku) {
  const saved = savedSku(sku)
  drafts.value[sku.specId] = { basePrice: saved?.basePrice, version: saved?.version, comboName: saved?.comboName,
    moldStatus: saved?.moldStatus === '1' || saved?.moldStatus === '2' ? saved.moldStatus : undefined,
    specValues: { ...saved?.specValues } }
}

function resetSkuInputs() {
  drafts.value = {}
  for (const sku of props.option.skus) if (selected.value.includes(sku.specId)) initializeSku(sku)
}

function setSpec(id: number, field: string, value: string | number | null | undefined) {
  if (value == null || value === '') delete drafts.value[id].specValues[field]
  else drafts.value[id].specValues[field] = String(value)
}

function partnerCodeValues(sku: CrmListingSku) {
  if (!partnerCodeParts.value.length) return undefined
  const parts = [
    { code: sku.supplierShortCode, name: sku.supplierName },
    { code: sku.supplierStyleNumber, name: props.option.product.name },
    { code: sku.phoneModelCode, name: sku.phoneModelName || sku.phoneModelCode },
    { code: sku.colorCode, name: sku.colorNameEs || sku.color || sku.colorCode },
  ]
  if (parts.some(part => !part.code?.trim() || !part.name?.trim())) return undefined
  return Object.fromEntries(partnerCodeParts.value.map((part, index) => [part.groupId,
    { code: parts[index].code!.trim(), name: parts[index].name!.trim() }])) as Record<string, { code: string; name: string }>
}

function partnerCodePreview(sku: CrmListingSku) {
  if (dynamic.value) return sku.itemCode || ''
  const values = partnerCodeValues(sku)
  return values ? Object.values(values).map(value => value.code.toUpperCase()).join('') : ''
}

function setTemplate() {
  const selectedTemplate = template.value
  hasVersion.value = selectedTemplate?.hasVersion ?? false
  mold.value = source.value === 'SELF_DEVELOPED' && !!selectedTemplate?.sales?.mold
  production.value = source.value === 'SELF_DEVELOPED' && !!selectedTemplate?.sales?.production
  orderModes.value = [...(selectedTemplate?.sales?.orderModes ?? ['NO_PRINT'])]
  resetSkuInputs()
}

function changeMode() {
  targetEpoch++
  target.value = undefined
  targetId.value = ''
  resolving.value = false
  error.value = ''
  source.value = 'EXTERNAL_PURCHASE'
  updateProductTranslations.value = false
  supplierIds.value = []
  tagIds.value = []
  setTemplate()
}

async function search(append = false) {
  const epoch = ++searchEpoch
  const page = append ? candidatePage.value + 1 : 1
  searching.value = true
  error.value = ''
  try {
    const found = await crmListingProductCandidates(props.option.listingId, keyword.value.trim(), page)
    if (epoch !== searchEpoch) return
    candidates.value = append ? [...candidates.value, ...found.records] : found.records
    candidateTotal.value = found.total
    candidatePage.value = page
  } catch (failure) {
    if (epoch === searchEpoch) error.value = partnerError(failure)
  } finally {
    if (epoch === searchEpoch) searching.value = false
  }
}

async function chooseTarget(id: string) {
  const epoch = ++targetEpoch
  const choice = candidates.value.find(item => item.crmProductId === id)
  target.value = undefined
  error.value = ''
  resolving.value = !!choice
  if (!choice) return
  const selectedTarget: CrmListingTarget = { crmProductId: choice.crmProductId, productSeriesId: choice.productSeriesId,
    productName: choice.productName || choice.seriesNameZh || choice.crmProductId }
  try {
    const info = await crmListingPublicationTarget(props.option.listingId, selectedTarget)
    if (epoch !== targetEpoch) return
    if (!info?.crmProductId) throw new Error('CRM 未返回商品规格')
    target.value = { ...info, productName: selectedTarget.productName }
    const saved = info.catalog
    source.value = saved.source || 'EXTERNAL_PURCHASE'
    hasVersion.value = info.hasVersion
    supplierIds.value = [...(saved.supplierIds ?? [])]
    tagIds.value = [...(saved.tagIds ?? [])]
    mold.value = saved.sales?.mold ?? false
    production.value = saved.sales?.production ?? false
    orderModes.value = [...(saved.sales?.orderModes ?? ['NO_PRINT'])]
    resetSkuInputs()
  } catch (failure) {
    if (epoch === targetEpoch) error.value = partnerError(failure)
  } finally {
    if (epoch === targetEpoch) resolving.value = false
  }
}

watch(availableOrders, options => { orderModes.value = orderModes.value.filter(mode => options.some(item => item.value === mode)) })
watch(allowedSkus, allowed => { selected.value = selected.value.filter(id => allowed.has(id)) })
watch(selected, ids => {
  for (const sku of props.option.skus) if (ids.includes(sku.specId) && !drafts.value[sku.specId]) initializeSku(sku)
}, { flush: 'sync' })

const publication = computed<CrmListingPublication | null>(() => {
  const chosenTemplate = template.value
    if (!dynamic.value && partnerCodeParts.value.length !== 4) return null
  if (!chosenTemplate?.revision || restrictedTemplate.value || resolving.value || !selected.value.length || !orderModes.value.length) return null
  if (mode.value === 'bind' && !target.value) return null
  const skus: Record<number, CrmListingSkuPublication> = {}
  for (const id of selected.value) {
    const sku = drafts.value[id]
    if (!sku || !allowedSkus.value.has(id) || sku.basePrice == null || !Number.isFinite(sku.basePrice) || sku.basePrice < 0
      || mold.value && !sku.moldStatus || chosenTemplate.legacyCombo && !sku.comboName?.trim()
      || chosenTemplate.legacyPhone && chosenTemplate.fields?.some(field => field.id === 'version' && field.required) && !sku.version?.trim()) return null
    const specValues: Record<string, string> = {}
    const sourceSku = props.option.skus.find(option => option.specId === id)
    const codeGroupValues = dynamic.value ? undefined : (sourceSku ? partnerCodeValues(sourceSku) : undefined)
    if (!dynamic.value && partnerCodeParts.value.length && !codeGroupValues) return null
    for (const field of extraFields.value) {
      const value = sku.specValues[field.id]?.trim()
      if (!value && field.required) return null
      if (value) specValues[field.id] = value
    }
    if (dynamic.value && sourceSku?.specValues) Object.assign(specValues, sourceSku.specValues)
    const original = sourceSku
    const savedPrice = original ? savedSku(original)?.basePrice : undefined
    skus[id] = { ...sku, basePrice: sku.basePrice === savedPrice ? undefined : sku.basePrice, specValues,
      itemCode: dynamic.value ? sourceSku?.itemCode : undefined,
      specValueLabels: dynamic.value ? sourceSku?.specValueLabels : undefined, codeGroupValues }
  }
  const bound = target.value
  return { target: bound ? { crmProductId: bound.crmProductId, productSeriesId: bound.productSeriesId,
    productName: bound.productName || bound.crmProductId } : undefined, templateId: chosenTemplate.id,
     updateProductTranslations: dynamic.value && !!bound && updateProductTranslations.value,
     catalogMode: dynamic.value ? 'PLM_DYNAMIC' : 'CRM', templateRevision: chosenTemplate.revision,
     templateHash: dynamic.value ? props.option.templateHash : undefined,
     templateDefinition: dynamic.value ? ({
       id: props.option.plmTemplate?.id, kind: 'SPEC_TEMPLATE',
       name: props.option.plmTemplate?.name, nameEn: props.option.plmTemplate?.nameEn,
       nameEs: props.option.plmTemplate?.nameEs, revision: props.option.plmTemplate?.revision,
        active: true, mode: 'PLM_DYNAMIC', templateOrigin: 'PLM', codeGeneration: 'PLM_SUPPLIED',
        codingMode: 'NONE', legacyPhone: false, legacyCombo: false,
       fields: props.option.plmTemplate?.definition?.fields ?? [],
       sales: props.option.plmTemplate?.sales ?? {}
     }) : undefined,
     codingRule: dynamic.value ? (props.option.plmTemplate?.codingRule ?? {}) : undefined,
     source: source.value, hasVersion: hasVersion.value,
    supplierIds: [...supplierIds.value], tagIds: [...tagIds.value], sales: { mold: mold.value,
      production: source.value === 'SELF_DEVELOPED' && production.value, orderModes: [...orderModes.value] }, skus }
})
watch(publication, value => emit('change', value), { immediate: true })
</script>

<template>
  <el-form label-position="top" :disabled="formDisabled" class="publication-form">
    <el-alert v-if="error" :title="error" type="error" :closable="false" />
    <el-form-item v-if="linked" label="已绑定 CRM 商品"><strong>{{ linked.productName || linked.crmProductId }}</strong></el-form-item>
    <el-form-item v-else label="CRM 商品">
      <el-radio-group v-model="mode" @change="changeMode"><el-radio value="create">新建商品</el-radio><el-radio value="bind">绑定已有商品</el-radio></el-radio-group>
    </el-form-item>
    <div v-if="!linked && mode === 'bind'" class="publication-search">
      <el-input v-model="keyword" placeholder="搜索 CRM 商品名称或系列码" @keyup.enter="search()" />
      <el-button :loading="searching" @click="search()">查询</el-button>
      <el-select v-model="targetId" filterable clearable :loading="resolving" placeholder="选择已有 CRM 商品" @change="chooseTarget">
        <el-option v-for="item in candidates" :key="item.crmProductId" :value="item.crmProductId"
          :label="[item.productName || item.seriesNameZh || item.crmProductId, item.seriesCode].filter(Boolean).join(' · ')"
          :disabled="!!item.externalProductId && item.externalProductId !== `partner-${option.product.productId}`" />
      </el-select>
      <el-button v-if="candidates.length < candidateTotal" :loading="searching" @click="search(true)">更多商品</el-button>
    </div>
    <div class="publication-settings">
      <el-form-item v-if="dynamic && target" label="已有 CRM 商品的多语言资料">
        <el-checkbox v-model="updateProductTranslations">同步更新中文、英文、西语名称和描述</el-checkbox>
        <small>默认保留 CRM 原商品资料，勾选后使用 PLM 中已确认的六个字段更新。</small>
      </el-form-item>
      <el-form-item label="规格模板" required>
       <el-select v-if="mode === 'create'" v-model="templateId" filterable :disabled="dynamic" data-test="publication-template" :placeholder="dynamic ? 'PLM 合作规格模板' : '选择 CRM 规格模板'" @change="setTemplate">
          <el-option v-for="item in templates" :key="item.id" :label="item.name" :value="item.id" />
        </el-select>
        <span v-else>{{ template?.name || '等待选择商品或在 CRM 设置规格模板' }}</span>
      </el-form-item>
       <el-alert v-if="template && !dynamic && partnerCodeParts.length !== 4"
        title="合作产品模板需要供应商简码和款式顺序号只用于货号，品牌和型号启用分组，颜色启用色板，并绑定四段自动编码规则。请先完善 CRM 配置后再上架。"
        type="warning" :closable="false" />
      <el-form-item label="商品来源" required>
        <el-select v-model="source" data-test="publication-source"><el-option label="贸易款" value="EXTERNAL_PURCHASE" /><el-option label="自研款" value="SELF_DEVELOPED" /></el-select>
      </el-form-item>
      <el-form-item label="CRM 供应商">
        <el-select v-model="supplierIds" multiple filterable clearable placeholder="选填">
          <el-option v-for="item in suppliers" :key="item.id" :label="item.name" :value="item.id" />
        </el-select>
      </el-form-item>
      <el-form-item label="商品标签">
        <el-select v-model="tagIds" multiple filterable clearable placeholder="选填">
          <el-option-group v-for="group in tagGroups" :key="group.id" :label="group.name">
            <el-option v-for="item in group.options" :key="item.id" :label="item.name" :value="item.id" />
          </el-option-group>
        </el-select>
      </el-form-item>
      <el-form-item label="下单方式" required>
        <el-select v-model="orderModes" multiple :disabled="!template" placeholder="选择可用下单方式">
          <el-option v-for="item in availableOrders" :key="item.value" :label="item.label" :value="item.value" />
        </el-select>
      </el-form-item>
      <el-form-item label="商品规则">
        <el-checkbox v-model="hasVersion">支持打印款</el-checkbox>
        <el-checkbox v-model="mold">记录开模状态</el-checkbox>
        <el-checkbox v-if="source === 'SELF_DEVELOPED'" v-model="production">启用生产流程</el-checkbox>
      </el-form-item>
    </div>
    <el-alert v-if="restrictedTemplate" title="请先在 CRM 配好套餐，再绑定该商品上架" type="warning" :closable="false" />
    <el-checkbox-group v-model="selected" class="publication-skus">
      <section v-for="sku in option.skus" :key="sku.specId" class="publication-sku">
        <el-checkbox :value="sku.specId" :disabled="!allowedSkus.has(sku.specId)">
          {{ sku.skuCode || sku.specName }}{{ sku.skuName ? ` · ${sku.skuName}` : '' }}
        </el-checkbox>
        <small v-if="sku.phoneModelName || sku.color" class="publication-sku-details">
          {{ [sku.phoneModelName, sku.phoneModelCode, sku.color, sku.colorCode].filter(Boolean).join(' · ') }}
        </small>
        <span v-if="alreadyListed.has(sku.specId)">已上架</span>
        <small v-else-if="!sku.eligible" class="publication-error">{{ sku.reason }}</small>
        <small v-else-if="template?.legacyPhone && !sku.phoneModelCode" class="publication-error">所选模板需要已关联的手机型号</small>
        <div v-if="selected.includes(sku.specId) && drafts[sku.specId]" class="publication-settings">
          <el-form-item v-if="partnerCodeParts.length" label="合作产品货号">
            <el-input :model-value="partnerCodePreview(sku)" readonly />
          </el-form-item>
          <el-form-item label="销售价" required>
            <el-input-number v-model="drafts[sku.specId].basePrice" :min="0" :precision="4" :controls="false" placeholder="本次销售价" data-test="publication-price" />
          </el-form-item>
          <el-form-item v-if="template?.legacyPhone && hasVersion" label="版本">
            <el-input v-model="drafts[sku.specId].version" maxlength="50" />
          </el-form-item>
          <el-form-item v-if="template?.legacyCombo" label="套餐名称" required>
            <el-input v-model="drafts[sku.specId].comboName" maxlength="128" />
          </el-form-item>
          <el-form-item v-if="mold" label="开模状态" required>
            <el-select v-model="drafts[sku.specId].moldStatus" placeholder="选择状态">
              <el-option label="已开模" value="1" /><el-option label="未开模" value="2" />
            </el-select>
          </el-form-item>
          <el-form-item v-for="field in extraFields" :key="field.id" :label="field.name" :required="field.required">
            <el-select v-if="field.type === 'SELECT'" :model-value="drafts[sku.specId].specValues[field.id]" filterable clearable
              @update:model-value="setSpec(sku.specId, field.id, $event)">
              <el-option v-for="entry in fieldOptions(field)" :key="entry.id" :label="entry.name" :value="entry.id" />
            </el-select>
            <el-input-number v-else-if="field.type === 'NUMBER'" :controls="false"
              :model-value="drafts[sku.specId].specValues[field.id] ? Number(drafts[sku.specId].specValues[field.id]) : undefined"
              @update:model-value="setSpec(sku.specId, field.id, $event)" />
            <el-input v-else :model-value="drafts[sku.specId].specValues[field.id]" maxlength="500"
              @update:model-value="setSpec(sku.specId, field.id, $event)" />
          </el-form-item>
        </div>
      </section>
    </el-checkbox-group>
  </el-form>
</template>

<style scoped>
.publication-settings,.publication-search{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:0 14px}
.publication-search{align-items:center;gap:8px;margin-bottom:12px}
.publication-search .el-button{justify-self:start}
.publication-skus{display:block}
.publication-sku{padding:6px 0;border-top:1px solid var(--el-border-color-lighter)}
.publication-sku .el-checkbox{max-width:100%;height:auto;min-height:28px}
.publication-sku :deep(.el-checkbox__label){white-space:normal;overflow-wrap:anywhere}
.publication-sku>span,.publication-error{margin-left:8px}
.publication-sku-details{margin-left:8px;color:var(--el-text-color-secondary)}
.publication-error{color:var(--el-color-danger)}
@media(max-width:620px){.publication-settings,.publication-search{grid-template-columns:minmax(0,1fr)}}
</style>
