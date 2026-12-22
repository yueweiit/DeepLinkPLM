<script setup lang="ts">
import { isAxiosError } from 'axios'
import { ElMessageBox } from 'element-plus'
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { confirmCrmPairing, findCrmProducts, getCrmPairingOptions, getCrmPairingStatus, previewCrmPairing,
  type CrmPairingCandidate, type CrmPairingGroup, type CrmPairingInput, type CrmPairingJob,
  type CrmProductCandidate } from '@/api/modules/crmCatalogSync'
import { t as uiText } from '@/locales'
import { useUserStore } from '@/stores/user'
import type { ProductSummary } from '@/types/product'

const props = defineProps<{ contextId: number; productName: string; skus: ProductSummary[] }>()
const visible = defineModel<boolean>({ required: true })
const user = useUserStore()

interface Choice { primary: string; samples: string[]; include: boolean }

const enabled = ref<boolean>()
const boundProduct = ref('')
const target = ref('')
const keyword = ref('')
const products = ref<CrmProductCandidate[]>([])
const productPage = ref(1)
const productTotal = ref(0)
const searching = ref(false)
const loading = ref(false)
const submitting = ref(false)
const busy = ref(false)
const checking = ref(false)
const error = ref('')
const statusError = ref('')
const job = ref<CrmPairingJob | null>(null)
const watchingJobId = ref<number>()
const pending = ref<CrmPairingInput>()
const groups = ref<CrmPairingGroup[]>([])
const unavailable = ref<number[]>([])
const choices = ref<Record<string, Choice>>({})
const page = ref(1)
const pageSize = 15
let epoch = 0
let pollTimer: ReturnType<typeof setTimeout> | undefined
let searchedKeyword = ''

const active = computed(() => job.value?.state === 'pending' || job.value?.state === 'running')
const locked = computed(() => submitting.value || !!pending.value || active.value)
const previewed = computed(() => groups.value.length > 0 || unavailable.value.length > 0)
const visibleGroups = computed(() => groups.value.slice((page.value - 1) * pageSize, page.value * pageSize))
const unavailableRows = computed(() => props.skus.filter(sku => unavailable.value.includes(sku.productId)))
const targetName = computed(() => products.value.find(row => row.crmProductId === target.value)?.productName || target.value)
const selections = computed(() => groups.value.flatMap(group => {
  const choice = choices.value[group.source.externalSkuId]
  return choice?.include && choice.primary ? [{ skuId: Number(group.source.externalSkuId), primarySkuId: choice.primary,
    sampleSkuIds: [...choice.samples], fingerprint: group.fingerprint }] : []
}))
const sampleCount = computed(() => selections.value.reduce((sum, row) => sum + row.sampleSkuIds.length, 0))
const canPreview = computed(() => enabled.value && !loading.value && !locked.value && !busy.value && !!target.value && props.skus.length > 0)

function message(cause: unknown) {
  const remote = isAxiosError(cause) ? cause.response?.data?.message : undefined
  return uiText(typeof remote === 'string' ? remote : cause instanceof Error ? cause.message : 'CRM SKU 配对失败')
}

function clearPreview() {
  groups.value = []
  unavailable.value = []
  choices.value = {}
  page.value = 1
}

async function load() {
  const current = ++epoch
  loading.value = true
  checking.value = false
  searching.value = false
  error.value = ''
  statusError.value = ''
  enabled.value = undefined
  job.value = null
  watchingJobId.value = undefined
  clearPreview()
  products.value = []
  productTotal.value = 0
  target.value = pending.value?.crmProductId ?? ''
  boundProduct.value = ''
  keyword.value = props.productName
  try {
    const data = await getCrmPairingOptions(props.contextId)
    if (current !== epoch) return
    enabled.value = data.enabled
    boundProduct.value = data.crmProductId
    if (data.crmProductId) target.value = data.crmProductId
    if (pending.value?.batchId === data.job?.batchId) pending.value = undefined
    job.value = data.job
    watchingJobId.value = data.job?.jobId
    busy.value = data.busy
    schedulePoll()
  } catch (cause) {
    if (current === epoch) error.value = message(cause)
  } finally {
    if (current === epoch) loading.value = false
  }
}

async function search(nextPage = 1) {
  if (searching.value || locked.value) return
  const current = epoch
  if (nextPage === 1) searchedKeyword = keyword.value.trim()
  searching.value = true
  error.value = ''
  try {
    const data = await findCrmProducts(props.contextId, searchedKeyword, nextPage, true)
    if (current !== epoch) return
    const chosen = products.value.find(row => row.crmProductId === target.value)
    products.value = chosen && !data.records.some(row => row.crmProductId === chosen.crmProductId)
      ? [chosen, ...data.records] : data.records
    productTotal.value = data.total
    productPage.value = nextPage
  } catch (cause) {
    if (current === epoch) error.value = message(cause)
  } finally {
    if (current === epoch) searching.value = false
  }
}

function canChoosePrimary(group: CrmPairingGroup, row: CrmPairingCandidate) {
  return row.selectable && (!group.primarySkuId || row.crmSkuId === group.primarySkuId)
    && !row.bindings.some(binding => binding.use === 'SAMPLE_ONLY')
}

function sampleCandidates(group: CrmPairingGroup, primary: string) {
  const selected = group.candidates.find(row => row.crmSkuId === primary)
  if (!selected) return []
  return group.candidates.filter(row => row.selectable && row.crmSkuId !== primary && row.sampleGroup === selected.sampleGroup
    && !row.bindings.some(binding => binding.use === 'PRIMARY'))
}

function candidateLabel(row: CrmPairingCandidate) {
  return [row.phoneName || row.phoneCode, row.colorName || row.colorCode, row.version || uiText('无版本'), row.crmSkuId]
    .filter(Boolean).join(' · ')
}

function candidateStatus(group: CrmPairingGroup, row: CrmPairingCandidate) {
  if (row.bindings.some(binding => binding.externalId !== group.source.externalSkuId)) return uiText('已关联其他 PLM SKU')
  if (row.bindings.some(binding => binding.status === 'SUSPENDED')) return uiText('关联已暂停')
  if (row.status !== 'ACTIVE' || row.phoneStatus !== 'ACTIVE') return uiText('SKU 或型号未启用')
  if (!row.selectable) return uiText('规格不一致')
  if (row.bindings.some(binding => binding.use === 'PRIMARY')) return uiText('已主绑定')
  if (row.bindings.some(binding => binding.use === 'SAMPLE_ONLY')) return uiText('已作仅收样关联')
  return ''
}

function specification(raw: string) {
  if (!raw) return ''
  try {
    const parsed: unknown = JSON.parse(raw)
    return parsed && typeof parsed === 'object' && Object.keys(parsed).length ? JSON.stringify(parsed) : ''
  } catch {
    return raw
  }
}

async function preview() {
  if (!canPreview.value) return
  const current = epoch
  const product = target.value
  loading.value = true
  error.value = ''
  try {
    const response = await previewCrmPairing(props.contextId, product, props.skus.map(row => row.productId))
    if (current !== epoch || product !== target.value) return
    choices.value = Object.fromEntries(response.groups.map(group => {
      const automatic = group.state === 'READY' && group.candidates.find(row => canChoosePrimary(group, row))
      return [group.source.externalSkuId, { primary: group.primarySkuId || (automatic ? automatic.crmSkuId : ''),
        samples: [], include: !!automatic && !group.primarySkuId }]
    }))
    groups.value = response.groups
    unavailable.value = response.unavailableSkuIds
    page.value = 1
  } catch (cause) {
    if (current === epoch) error.value = message(cause)
  } finally {
    if (current === epoch) loading.value = false
  }
}

function choosePrimary(group: CrmPairingGroup, value: string) {
  const choice = choices.value[group.source.externalSkuId]!
  choice.samples = []
  choice.include = !!value
}

function chooseSamples(group: CrmPairingGroup, values: string[]) {
  choices.value[group.source.externalSkuId]!.include = values.length > 0 || !group.primarySkuId
}

async function save() {
  if (locked.value || busy.value || loading.value || !selections.value.length) return
  const current = epoch
  const rows = selections.value
  const product = target.value
  try {
    await ElMessageBox.confirm(uiText('将 {count} 条 PLM SKU 配对到 {product}，其中有 {samples} 条仅收样关联。',
      { count: rows.length, product: targetName.value, samples: sampleCount.value }), uiText('确认配对'),
    { confirmButtonText: uiText('确认提交'), cancelButtonText: uiText('取消'), type: 'warning' })
  } catch {
    return
  }
  if (current !== epoch || locked.value || busy.value || product !== target.value) return
  const batchId = Array.from(crypto.getRandomValues(new Uint8Array(16)), byte => byte.toString(16).padStart(2, '0')).join('')
  pending.value = { batchId, crmProductId: product, selections: rows }
  await submit()
}

async function submit() {
  const input = pending.value
  if (!input || submitting.value) return
  const current = epoch
  submitting.value = true
  error.value = ''
  try {
    const receipt = await confirmCrmPairing(props.contextId, input)
    if (current !== epoch) return
    pending.value = undefined
    watchingJobId.value = receipt.jobId
    job.value = { jobId: receipt.jobId, batchId: input.batchId, state: 'pending' }
    busy.value = true
    clearPreview()
    await refreshStatus()
  } catch (cause) {
    if (current !== epoch) return
    const http = isAxiosError(cause) ? cause.response?.status : undefined
    const uncertain = isAxiosError(cause) && (!http || http === 408 || http >= 500)
    if (!uncertain) pending.value = undefined
    error.value = uncertain ? uiText('提交结果待确认，请重试本批提交。') : message(cause)
  } finally {
    if (current === epoch) submitting.value = false
  }
}

function schedulePoll() {
  clearTimeout(pollTimer)
  if (visible.value && (active.value || busy.value)) pollTimer = setTimeout(() => void refreshStatus(), 2000)
}

async function refreshStatus() {
  if (checking.value) return
  const current = epoch
  const jobId = watchingJobId.value
  checking.value = true
  statusError.value = ''
  try {
    const status = await getCrmPairingStatus(props.contextId, jobId)
    if (current !== epoch || jobId !== watchingJobId.value) return
    busy.value = status.busy
    if (jobId != null && !status.job) {
      statusError.value = uiText('当前批次的回执暂不可见，请重新查询。')
      return
    }
    job.value = status.job
    watchingJobId.value = status.job?.jobId
    if (status.job?.result?.crmProductId) boundProduct.value = target.value = status.job.result.crmProductId
    schedulePoll()
  } catch (cause) {
    if (current === epoch) statusError.value = message(cause)
  } finally {
    if (current === epoch) checking.value = false
  }
}

watch(visible, open => {
  if (open) void load()
  else { epoch++; clearTimeout(pollTimer); submitting.value = false }
}, { immediate: true })
watch(() => user.token, () => { pending.value = undefined; visible.value = false })
onBeforeUnmount(() => { epoch++; clearTimeout(pollTimer) })
</script>

<template>
  <el-dialog v-model="visible" :title="uiText('批量配对 CRM SKU')" width="min(1000px, calc(100vw - 24px))"
    :close-on-click-modal="false" :close-on-press-escape="!submitting" :show-close="!submitting">
    <div class="pairing-dialog" v-loading="loading">
      <div class="pairing-summary">
        <strong>{{ productName }}</strong>
        <span>{{ uiText('已选 {count} 条 PLM SKU', { count: skus.length }) }}</span>
      </div>
      <el-alert v-if="error" type="error" :title="error" :closable="false" show-icon />
      <el-alert v-if="enabled === false" type="info" :title="uiText('CRM 商品同步尚未启用')" :closable="false" show-icon />
      <template v-if="enabled">
        <div v-if="boundProduct" class="pairing-summary">
          <span>{{ uiText('已绑定 CRM 商品') }}</span><strong>{{ targetName }}</strong>
        </div>
        <div v-else-if="skus.length" class="pairing-product">
          <el-input v-model="keyword" :aria-label="uiText('搜索 CRM 商品')" :placeholder="uiText('搜索 CRM 商品')"
            :maxlength="120" :disabled="locked || loading" clearable @keyup.enter="search()" />
          <el-button :loading="searching" :disabled="locked || loading" @click="search()">{{ uiText('查询') }}</el-button>
          <el-select v-model="target" :aria-label="uiText('选择对应的 CRM 商品')" :placeholder="uiText('选择对应的 CRM 商品')"
            :disabled="locked || loading" filterable clearable @change="clearPreview">
            <el-option v-for="product in products" :key="product.crmProductId" :value="product.crmProductId"
              :disabled="!!product.externalProductId && product.externalProductId !== String(contextId)"
              :label="[product.productName || product.seriesNameZh || product.crmProductId, product.seriesCode].filter(Boolean).join(' · ')" />
          </el-select>
          <el-pagination v-if="productTotal > 30" small :total="productTotal" :page-size="30" :current-page="productPage"
            :disabled="searching || locked" :pager-count="5" layout="prev, pager, next" @current-change="search" />
        </div>
        <p v-if="!skus.length" class="pairing-muted">{{ uiText('在历史 SKU 列表勾选要配对的记录。') }}</p>
        <section v-if="job || busy || statusError" class="pairing-status" aria-live="polite">
          <div class="pairing-summary">
            <strong v-if="active || (busy && !job)">{{ uiText('正在处理 CRM 配对或同步') }}</strong>
            <strong v-else-if="job?.state === 'failed'">{{ uiText('配对未完成') }}</strong>
            <strong v-else-if="job?.state === 'done'">{{ uiText('配对完成') }}</strong>
            <el-button v-if="active || busy || statusError" link type="primary" :loading="checking" @click="refreshStatus">
              {{ uiText('刷新回执') }}
            </el-button>
          </div>
          <p v-if="statusError || job?.error" class="pairing-muted">{{ statusError || uiText(job?.error || '') }}</p>
          <details v-if="job?.state === 'done' && job.result?.mappings.length">
            <summary>{{ uiText('查看 {count} 条配对记录', { count: job.result.mappings.length }) }}</summary>
            <ul class="pairing-rows">
              <li v-for="row in job.result.mappings" :key="row.externalSkuId">
                <strong>{{ row.itemCode }}</strong> · {{ uiText('主绑定') }} {{ row.primarySkuId }}
                <template v-if="row.sampleSkuIds.length"> · {{ uiText('仅收样关联') }} {{ row.sampleSkuIds.join('、') }}</template>
              </li>
            </ul>
          </details>
        </section>
        <template v-if="previewed">
          <details v-if="unavailableRows.length" class="pairing-status">
            <summary>{{ uiText('{count} 条 PLM SKU 当前不可配对', { count: unavailableRows.length }) }}</summary>
            <ul class="pairing-rows">
              <li v-for="row in unavailableRows" :key="row.productId">{{ row.finishedProductCode || row.productCode }} · {{ row.productName }}</li>
            </ul>
          </details>
          <div v-if="visibleGroups.length" class="pairing-rows">
            <section v-for="group in visibleGroups" :key="group.source.externalSkuId" class="pairing-row">
              <div class="pairing-source">
                <strong>{{ group.source.itemCode }}</strong>
                <span>{{ [group.source.phoneName, group.source.phoneCode, group.source.colorName, group.source.colorCode].filter(Boolean).join(' · ') }}</span>
                <span>{{ group.source.version || uiText('PLM 未提供版本') }}</span>
              </div>
              <div class="pairing-choice">
                <p v-if="group.state === 'NOT_FOUND'" class="pairing-muted">{{ uiText('该 CRM 商品下找不到同编码 SKU') }}</p>
                <p v-else-if="group.state === 'CONFLICT'" class="pairing-muted">{{ uiText('规格或已有绑定冲突，已跳过') }}</p>
                <template v-else-if="choices[group.source.externalSkuId]">
                  <label>{{ uiText('主绑定') }}
                    <el-select v-model="choices[group.source.externalSkuId]!.primary" :disabled="locked || loading || !!group.primarySkuId"
                      :placeholder="uiText('选择主绑定 SKU')" clearable @change="(value: string) => choosePrimary(group, value)">
                      <el-option v-for="row in group.candidates.filter(row => canChoosePrimary(group, row))"
                        :key="row.crmSkuId" :label="candidateLabel(row)" :value="row.crmSkuId" />
                    </el-select>
                  </label>
                  <label v-if="sampleCandidates(group, choices[group.source.externalSkuId]!.primary).length">{{ uiText('仅收样关联') }}
                    <el-select v-model="choices[group.source.externalSkuId]!.samples" :disabled="locked || loading"
                      multiple :multiple-limit="100" collapse-tags collapse-tags-tooltip :placeholder="uiText('选择同规格 CRM SKU')"
                      @change="(values: string[]) => chooseSamples(group, values)">
                      <el-option v-for="row in sampleCandidates(group, choices[group.source.externalSkuId]!.primary)"
                        :key="row.crmSkuId" :label="candidateLabel(row)" :value="row.crmSkuId" />
                    </el-select>
                  </label>
                  <el-checkbox v-model="choices[group.source.externalSkuId]!.include"
                    :disabled="locked || loading || !choices[group.source.externalSkuId]!.primary"
                    :aria-label="uiText('提交 {code} 的配对', { code: group.source.itemCode })">{{ uiText('本批提交') }}</el-checkbox>
                </template>
                <details v-if="group.state !== 'READY' && group.candidates.length">
                  <summary>{{ uiText('查看 {count} 条 CRM 候选', { count: group.candidates.length }) }}</summary>
                  <ul class="pairing-rows">
                    <li v-for="row in group.candidates" :key="row.crmSkuId">
                      <span>{{ candidateLabel(row) }}</span>
                      <small class="pairing-muted">{{ [row.phoneCode, row.colorCode, row.styleId, row.comboName, specification(row.specs), candidateStatus(group, row)].filter(Boolean).join(' · ') }}</small>
                    </li>
                  </ul>
                </details>
              </div>
            </section>
            <el-pagination v-if="groups.length > pageSize" v-model:current-page="page" small :total="groups.length"
              :page-size="pageSize" :pager-count="5" layout="total, prev, pager, next" />
          </div>
        </template>
      </template>
    </div>
    <template #footer>
      <div class="pairing-footer">
        <span v-if="previewed" class="pairing-muted">{{ uiText('本批 {count} 条 PLM SKU · 仅收样关联 {samples} 条', { count: selections.length, samples: sampleCount }) }}</span>
        <div class="pairing-footer__actions">
          <el-button :disabled="submitting" @click="visible = false">{{ uiText('关闭') }}</el-button>
          <el-button v-if="pending" type="primary" :loading="submitting" @click="submit">{{ uiText('重试本批提交') }}</el-button>
          <template v-else-if="enabled && skus.length">
            <el-button :type="previewed ? 'default' : 'primary'" :loading="loading" :disabled="!canPreview" @click="preview">
              {{ uiText(previewed ? '重新预览' : '预览配对') }}
            </el-button>
            <el-button v-if="previewed" type="primary" :disabled="locked || busy || loading || !selections.length" @click="save">
              {{ uiText('确认配对') }}
            </el-button>
          </template>
          <el-button v-else-if="enabled === undefined && error" :loading="loading" @click="load">{{ uiText('重试') }}</el-button>
        </div>
      </div>
    </template>
  </el-dialog>
</template>

<style scoped>
.pairing-dialog { display: grid; gap: 12px; min-height: 64px; max-height: 62vh; overflow: auto; padding: 2px; }
.pairing-summary, .pairing-footer, .pairing-footer__actions { display: flex; align-items: center; flex-wrap: wrap; gap: 8px; }
.pairing-footer { justify-content: space-between; }
.pairing-footer__actions { margin-inline-start: auto; }
.pairing-footer__actions .el-button + .el-button { margin-left: 0; }
.pairing-muted, .pairing-summary span { color: var(--el-text-color-secondary); }
.pairing-product { display: grid; grid-template-columns: minmax(0, 1fr) max-content minmax(0, 1.5fr); gap: 8px; }
.pairing-status, .pairing-row { padding: 10px 12px; border: 1px solid var(--el-border-color-lighter); border-radius: 6px; min-width: 0; }
.pairing-rows { display: grid; gap: 6px; margin: 0; min-width: 0; }
.pairing-row { display: grid; grid-template-columns: minmax(0, 1fr) minmax(0, 2fr); gap: 10px; }
.pairing-source, .pairing-choice { display: grid; align-content: start; gap: 4px; min-width: 0; overflow-wrap: anywhere; }
.pairing-source span, .pairing-choice small { display: block; font-size: 12px; }
.pairing-choice label .el-select { margin-top: 3px; }
.pairing-dialog p { margin: 0; }
.pairing-dialog summary { cursor: pointer; width: fit-content; }
.pairing-dialog :deep(.el-pagination) { grid-column: 1 / -1; flex-wrap: wrap; }
@media (max-width: 640px) {
  .pairing-product { grid-template-columns: minmax(0, 1fr) max-content; }
  .pairing-product .el-select { grid-column: 1 / -1; }
  .pairing-row { grid-template-columns: minmax(0, 1fr); }
}
</style>
