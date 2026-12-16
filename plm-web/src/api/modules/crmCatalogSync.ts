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
export interface CrmSyncStatus {
  jobs: CrmSyncJob[]
  receipts: { externalSkuId: string; localSkuId?: number; mappingId?: number; crmSkuId: string; itemCode: string; moldStatus?: '1' | '2' | null }[]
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
export interface CrmDictionaryOption { id: string; name: string; active?: boolean }
export type CrmOrderMode = 'NO_PRINT' | 'PC_PRINT' | 'PC_PRINT_X2' | 'TWO_IN_ONE' | 'THREE_IN_ONE'
export interface CrmSpecField {
  id: string
  name: string
  type: string
  codeGroupId?: string
  required?: boolean
  options?: CrmDictionaryOption[]
}
export interface CrmDictionary extends CrmDictionaryOption {
  kind: 'SPEC_TEMPLATE' | 'SUPPLIER' | 'TAG_GROUP' | 'CODE_GROUP' | 'CODE_RULE'
  revision?: number
  fields?: CrmSpecField[]
  options?: CrmDictionaryOption[]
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
export async function getCrmSyncOptions(id: number): Promise<CrmSyncOptions> {
  return unwrapResponse(await request.get(base(id)))
}
export async function getCrmSyncStatus(id: number): Promise<CrmSyncStatus> {
  return unwrapResponse(await request.get(base(id) + '/status'))
}
export async function getCrmDictionaries(id: number): Promise<{ catalog: CrmDictionary[]; brands: { id: string; brandName: string }[] }> {
  return unwrapResponse(await request.get(base(id) + '/catalog'))
}
export async function findCrmProducts(id: number, keyword: string, page: number): Promise<{ records: CrmProductCandidate[]; total: number }> {
  return unwrapResponse(await request.get(base(id) + '/product-candidates', { params: { keyword, page } }))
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
