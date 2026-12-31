import request, { unwrapResponse } from '../request'
import type { BusinessData, PartnerPage, PartnerRow } from '@/types/partner'
import type { PhoneObjectPage, ObjectPhoneGroup } from '@/components/PhoneObjectSelect/types'
import type { CatalogListingOptions, CatalogListingRequest, ListedCatalogRow } from '@/types/partnerLifecycle'
import type { CrmListingCapabilities, CrmListingPushOptions, CrmListingPushItem, CrmListingSync, CrmListingTarget, CrmListingTargetDetails } from '@/types/partnerLifecycle'
import type { CrmDictionary, CrmProductCandidate } from './crmCatalogSync'

export type OperationKind = 'supplier_quote' | 'sample_fee' | 'inspection' | 'fulfilment' | 'listing'
export interface OperationCapabilities { engineering: boolean; costs: boolean; listing: boolean; delivery: boolean; externalListingConnected: boolean }
const root = '/partner-operations'
export async function operationCapabilities(): Promise<OperationCapabilities> { const { canReadCost, ...data } = unwrapResponse<Omit<OperationCapabilities, 'costs'> & { canReadCost: boolean }>(await request.get(root + '/capabilities')); return { ...data, costs: canReadCost } }
export const operationPage = async (kind: OperationKind, params: BusinessData = {}) => unwrapResponse<PartnerPage>(await request.get(`${root}/${kind}`, { params }))
export const operationDetail = async (kind: OperationKind, id: number) => unwrapResponse<PartnerRow>(await request.get(`${root}/${kind}/${id}`))
export const createOperation = async (kind: OperationKind, data: BusinessData) => unwrapResponse<PartnerRow>(await request.post(`${root}/${kind}`, data))
export const createBatchInspection = async (data: BusinessData) => unwrapResponse<PartnerRow>(await request.post(`${root}/inspection/batch`, data))
export const operationAction = async (kind: OperationKind, id: number, action: string, data: BusinessData) => unwrapResponse<PartnerRow>(await request.post(`${root}/${kind}/${id}/actions/${action}`, data))
export const confirmPartnerListing = async (id: number, data: BusinessData) => unwrapResponse<PartnerRow>(await request.post(`${root}/products/${id}/listing-confirmations`, data))
export const catalogListingOptions = async (selectionId:number,selectionRowId:string) => unwrapResponse<CatalogListingOptions>(await request.get(`${root}/catalog/listing-options`,{params:{selectionId,selectionRowId}}))
export const catalogListingModelCandidates = async (selectionId:number,selectionRowId:string,keyword:string,page=1) => unwrapResponse<{records:Record<string,unknown>[];total:number}>(await request.get(`${root}/catalog/listing-model-candidates`,{params:{selectionId,selectionRowId,keyword,page}}))
export const catalogListingPairOptions = async (selectionId:number,selectionRowId:string,phoneModelIds:number[]) => unwrapResponse<Pick<CatalogListingOptions,'pairs'|'colors'|'selectedPhoneModelIds'|'availablePhoneModels'|'qualityEvidenceMode'>>(await request.get(`${root}/catalog/listing-pair-options`,{params:{selectionId,selectionRowId,phoneModelIds}}))
export const confirmCatalogListing = async (data:CatalogListingRequest) => unwrapResponse<PartnerRow>(await request.post(`${root}/catalog/listing-confirmations`,data))
export const supplementCatalogListingModels = async (listingId:number,phoneModelIds:number[],requestId:string) => unwrapResponse<PartnerRow & { blockedPairs?: { specName:string; reason:string }[] }>(await request.post(`${root}/catalog/listings/${listingId}/supplement-models`,{phoneModelIds,requestId}))
export const supplementCatalogListingModelCandidates = async (listingId:number,keyword:string,page=1) => unwrapResponse<{records:Record<string,unknown>[];total:number}>(await request.get(`${root}/catalog/listings/${listingId}/model-candidates`,{params:{keyword,page}}))
export const supplementCatalogListingPairOptions = async (listingId:number,phoneModelIds:number[]) => unwrapResponse<Pick<CatalogListingOptions,'pairs'|'colors'|'selectedPhoneModelIds'>>(await request.get(`${root}/catalog/listings/${listingId}/model-pair-options`,{params:{phoneModelIds}}))
export const listedCatalogPage = async (params:{status:'listed'|'pending'|'unlisted'|'all';keyword?:string;page:number;size:number}) => unwrapResponse<PartnerPage & {content:ListedCatalogRow[]}>(await request.get(`${root}/catalog/listings`,{params}))
export const operationTasks = async () => unwrapResponse<PartnerRow[]>(await request.get(root + '/tasks'))
const crmListingRoot = root + '/catalog/listings'
export const crmListingCapabilities = async () => unwrapResponse<CrmListingCapabilities>(await request.get(`${crmListingRoot}/crm-capabilities`))
export const crmListingPushOptions = async (id:number) => unwrapResponse<CrmListingPushOptions>(await request.get(`${crmListingRoot}/${id}/crm-push-options`))
export const crmListingPublicationCatalog = async () => unwrapResponse<CrmDictionary[]>(await request.get(`${crmListingRoot}/crm-publication-catalog`))
export const crmListingProductCandidates = async (id:number,keyword:string,page:number) => unwrapResponse<{records:CrmProductCandidate[];total:number}>(await request.get(`${crmListingRoot}/${id}/crm-product-candidates`,{params:{keyword,page}}))
export async function crmListingPublicationTarget(id:number,target?:CrmListingTarget):Promise<CrmListingTargetDetails|undefined> {
  const result=unwrapResponse<CrmListingTargetDetails|{crmProductId?:never}>(await request.get(`${crmListingRoot}/${id}/crm-publication-target`,{params:target}))
  return result.crmProductId ? result : undefined
}
export const pushCrmListings = async (requestId:string,items:CrmListingPushItem[]) => unwrapResponse<{taskIds:number[];status?:string;replayed?:boolean}>(await request.post(`${crmListingRoot}/crm-pushes`,{requestId,items}))
export const crmListingSync = async (id:number) => unwrapResponse<CrmListingSync>(await request.get(`${crmListingRoot}/${id}/crm-sync`))
export const retryCrmListing = async (id:number,taskId:number,requestId:string) => unwrapResponse<{taskIds:number[]}>(await request.post(`${crmListingRoot}/${id}/crm-retries`,{taskId,requestId}))
export interface PlmPartnerCatalogTemplate { id:string;supplierCode:string;revision:number;name:string;nameEn?:string;nameEs?:string;definition:Record<string,any>;codingRule:Record<string,any>;sales:Record<string,any>;active:boolean }
export const listPartnerCatalogTemplates = async (supplierCode?:string) => unwrapResponse<PlmPartnerCatalogTemplate[]>(await request.get('/partner-catalog-templates',{params:supplierCode?{supplierCode}:undefined}))
export const savePartnerCatalogTemplate = async (data:Record<string,any>) => unwrapResponse<PlmPartnerCatalogTemplate>(await request.post('/partner-catalog-templates',data))
export const operationSpecOptions = async (params: BusinessData) => unwrapResponse<PartnerPage & PhoneObjectPage<BusinessData>>(await request.get(root + '/spec-options', { params }))
export const operationSpecPhones = async (params: BusinessData) => unwrapResponse<PhoneObjectPage<ObjectPhoneGroup> & { unlinkedCount: number }>(await request.get(root + '/spec-options/phones', { params }))
export async function uploadOperationFile(kind: OperationKind, id: number, file: File, purpose = 'material') {
  const data = new FormData(); data.append('file', file); data.append('purpose', purpose)
  return unwrapResponse<{ attachmentId: number; fileName: string; versionNo: string }>(await request.post(`${root}/${kind}/${id}/files`, data))
}
export function operationTarget(kind: OperationKind, id: number, from?: string) {
  return { path: `/partner-operations/${kind}/${id}`, query: from ? { from } : {} }
}
