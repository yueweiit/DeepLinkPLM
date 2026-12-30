import request, { unwrapResponse } from '@/api/request'

export type CrmCatalogAction = 'UPDATE' | 'PUBLISH' | 'UNPUBLISH'
export interface CrmSyncSku {
  id: number
  parentId: number
  name: string
  itemCode: string
  phoneCode?: string
  phoneName?: string
  brandName?: string
  colorCode?: string
  colorName?: string
}
export interface CrmSyncMapping {
  id: number
  code: string
  colorCode: string
  holeType: string
  referencePhoneCode: string
  skuIds: number[]
  moldSetIds: number[]
}
export interface CrmSyncMold { id: number; name: string; arrived: boolean }
export interface CrmSyncJob {
  jobId: number
  action: CrmCatalogAction | 'MODEL' | 'MOLD_STATUS' | 'BIND_PRODUCT'
  state: 'pending' | 'running' | 'done' | 'failed'
  step: string
  error?: string
  result?: { publication?: string; syncStatus?: string; errors?: string[]; sellabilityErrors?: string[] }
}
export interface CrmSkuBindingTask {
  bindingTaskId: number
  itemCode: string
  crmSkuId: string | null
  localSkuId: number | null
  status: 'waiting' | 'running' | 'bound' | 'pending_review' | 'failed'
  reason: string
}
export interface CrmSyncStatus {
  jobs: CrmSyncJob[]
  receipts: { externalSkuId: string; localSkuId?: number; mappingId?: number; crmSkuId: string; itemCode: string;
    moldStatus?: '1' | '2' | null; relatedCrmSkuIds?: string[] }[]
  skuBindingTasks: CrmSkuBindingTask[]
  modelSync: { phoneId: number; name: string; state: string; error?: string }[]
  link: { crmProductId: string; seriesId: string; catalog: Record<string, unknown> } | null
}
export interface CrmSyncOptions extends CrmSyncStatus {
  enabled: boolean
  canWrite: boolean
  canPublish: boolean
  canUnpublish: boolean
  product: { id: number; name: string; launched: boolean; onSale: boolean }
  skus: { sku: CrmSyncSku; molds: CrmSyncMold[]; linkedMoldSetIds: number[]; inContext: boolean }[]
  mappings: CrmSyncMapping[]
}
export interface CrmDictionaryOption { id: string; name: string; code?: string; active?: boolean }
export type CrmOrderMode = 'NO_PRINT' | 'PC_PRINT' | 'PC_PRINT_X2' | 'TWO_IN_ONE' | 'THREE_IN_ONE'
export interface CrmSpecField {
  id: string
  name: string
  type: string
  codeGroupId?: string
  valueSource?: string
  groupable?: boolean
  displayAsSwatch?: boolean
  required?: boolean
  options?: CrmDictionaryOption[]
}
export interface CrmDictionary extends CrmDictionaryOption {
  kind: 'SPEC_TEMPLATE' | 'SUPPLIER' | 'TAG_GROUP' | 'CODE_GROUP' | 'CODE_RULE'
  revision?: number
  fields?: CrmSpecField[]
  options?: CrmDictionaryOption[]
  masterSource?: string
  codingMode?: string
  codingRuleId?: string
  codeBindings?: Record<string, string>
  seriesCodeParts?: string[]
  parts?: { id: string; source: string; codeGroupId?: string; fieldId?: string; literal?: string }[]
  separator?: string
  legacyPhone?: boolean
  hasVersion?: boolean
  legacyCombo?: boolean
  sales?: { orderModes?: CrmOrderMode[] | null; mold?: boolean; production?: boolean }
}
export interface CrmProductCandidate {
  crmProductId: string
  productSeriesId: string
  productName?: string
  seriesNameZh?: string
  seriesCode?: string
  externalProductId?: string
}
export interface CrmSkuCandidate { id: string; itemCode: string; modelName?: string; colorNameZh?: string }
export const CRM_PAIRING_LIMIT = 1000
export interface CrmPairingSku {
  externalSkuId: string
  itemCode: string
  phoneCode: string
  phoneName: string
  colorCode: string
  colorName: string
  version: string
}
export interface CrmPairingCandidate extends Omit<CrmPairingSku, 'externalSkuId'> {
  crmSkuId: string
  styleId: string
  comboName: string
  specs: string
  status: string
  phoneStatus: string
  productIds: string[]
  productNames: string[]
  bindings: { externalId: string; status: string; use: 'PRIMARY' | 'RELATED' }[]
  selectable: boolean
  sampleGroup: number
  reviewRequired: boolean
  reviewReason: string
}
export interface CrmPairingGroup {
  source: CrmPairingSku
  candidates: CrmPairingCandidate[]
  state: 'READY' | 'MANUAL' | 'NOT_FOUND' | 'CONFLICT'
  primarySkuId: string
  fingerprint: string
}
export interface CrmPairingSelection {
  skuId: number
  primarySkuId: string
  sampleSkuIds?: string[]
  relatedSkuIds: string[]
  fingerprint: string
}
export interface CrmPairingInput {
  crmProductId: string
  primaryCrmProductId: string
  relatedCrmProductIds: string[]
  batchId: string
  selections: CrmPairingSelection[]
}
export interface CrmPairingJob {
  jobId: number
  batchId: string
  state: 'pending' | 'running' | 'done' | 'failed'
  error?: string | null
  result?: {
    crmProductId: string
    primaryCrmProductId?: string
    relatedCrmProductIds?: string[]
    reconciliationStatus?: 'REVIEW_REQUIRED'
    reconciliationReason?: string
    mappings: { externalSkuId: string; itemCode: string; primarySkuId: string; sampleSkuIds: string[]; relatedSkuIds?: string[] }[]
  } | null
}
export interface CrmPairingStatus {
  job: CrmPairingJob | null
  busy: boolean
}
export interface CrmPairingOptions extends CrmPairingStatus {
  enabled: boolean
  crmProductId: string
  primaryCrmProductId?: string
  relatedCrmProductIds?: string[]
}
export interface CrmSyncInput {
  requestId: string
  action: CrmCatalogAction
  createProduct: boolean
  bindProductOnly?: boolean
  existingCrmProductId?: string
  name?: string
  seriesNameEn?: string
  seriesNameEs?: string
  descriptionZh?: string
  descriptionEn?: string
  descriptionEs?: string
  hasVersion?: boolean
  seriesCode?: string
  mainImage?: string
  catalog?: {
    templateId: string
    templateRevision?: number
    supplierIds: string[]
    source: string
    tagIds?: string[]
    sales?: { orderModes: CrmOrderMode[] }
  }
  skus: { skuId: number; crmSkuId?: string; crmBrandId?: string; version?: string; comboName?: string
    specValues?: Record<string, unknown>; moldSetIds?: number[] }[]
  mappingIds: number[]
}

const base = (id: number) => '/crm-product-sync/' + id
const pairing = (id: number) => base(id) + '/sku-pairing'

export async function getCrmPairingOptions(id: number): Promise<CrmPairingOptions> {
  return unwrapResponse(await request.get(pairing(id), { suppressErrorToast: true }))
}
export async function previewCrmPairing(id: number, primaryCrmProductId: string, relatedCrmProductIds: string[], skuIds: number[]): Promise<{
  groups: CrmPairingGroup[]; unavailableSkuIds: number[]
}> {
  return unwrapResponse(await request.post(pairing(id) + '/preview', {
    crmProductId: primaryCrmProductId, primaryCrmProductId, relatedCrmProductIds, skuIds
  }, { suppressErrorToast: true }))
}
export async function confirmCrmPairing(id: number, input: CrmPairingInput): Promise<{ jobId: number }> {
  return unwrapResponse(await request.post(pairing(id), input, { suppressErrorToast: true }))
}
export async function getCrmPairingStatus(id: number, jobId?: number): Promise<CrmPairingStatus> {
  return unwrapResponse(await request.get(pairing(id) + '/status', { params: { jobId }, suppressErrorToast: true }))
}
export async function getCrmSyncOptions(id: number): Promise<CrmSyncOptions> {
  return unwrapResponse(await request.get(base(id)))
}
export async function getCrmSyncStatus(id: number): Promise<CrmSyncStatus> {
  return unwrapResponse(await request.get(base(id) + '/status'))
}
export async function getCrmDictionaries(id: number): Promise<{ catalog: CrmDictionary[]; brands: { id: string; brandName: string }[] }> {
  return unwrapResponse(await request.get(base(id) + '/catalog'))
}
export async function findCrmProducts(id: number, keyword: string, page: number, suppressErrorToast = false): Promise<{ records: CrmProductCandidate[]; total: number }> {
  return unwrapResponse(await request.get(base(id) + '/product-candidates', { params: { keyword, page }, suppressErrorToast }))
}
export async function getCrmSkuCandidates(id: number, seriesId: string): Promise<{
  records: CrmSkuCandidate[]; config: { template?: CrmDictionary; codeGroups?: CrmDictionary[] } | null
}> {
  return unwrapResponse(await request.get(base(id) + '/sku-candidates', { params: { seriesId } }))
}
export async function submitCrmSync(id: number, input: CrmSyncInput): Promise<{ jobId: number }> {
  return unwrapResponse(await request.post(base(id) + '/jobs', input))
}
export async function retryCrmSync(id: number, job: number): Promise<{ jobId: number }> {
  return unwrapResponse(await request.post(base(id) + '/jobs/' + job + '/retry', {}))
}
export async function retryCrmSkuBinding(id: number, taskId: number): Promise<{ bindingTaskId: number }> {
  return unwrapResponse(await request.post(`${base(id)}/sku-binding-tasks/${taskId}/retry`, {}))
}
