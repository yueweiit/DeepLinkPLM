import request, { unwrapResponse } from '@/api/request'

export type ErpSourceKind = 'INVENTORY_GROUP' | 'PRODUCT_GROUP' | 'MATERIAL' | 'FINISHED' | 'SEMI_FINISHED' | 'MOLD'
export type ErpGroupMode = 'LINK' | 'CREATE' | 'UPDATE'
export type ErpAction = 'LINK_GROUP' | 'CREATE_GROUP' | 'UPDATE_GROUP' | 'LINK_ITEM' | 'CREATE_ITEM' | 'UPDATE_ITEM'

export interface ErpGroupSource {
  key: string
  code: string
  label: string
  branch: boolean
}

export interface ErpSource {
  kind: ErpSourceKind
  id: string
  code: string
  label: string
  unit: string
  specification: string
  group?: ErpGroupSource
}

export interface ErpSourceRow {
  source: ErpSource
  erpGroup: string
}

export interface ErpGroup {
  name: string
  parent: string
  branch: boolean
}

export type ErpSourceSelection = Pick<ErpSource, 'kind' | 'id'>

export interface ErpGroupSelection {
  source: ErpSourceSelection
  mode: ErpGroupMode
  erpName: string
  parent: string
}

export interface ErpItemSelection {
  source: ErpSourceSelection
  stockUnit: string
  includeSpecification: boolean
}

export interface ErpPreviewRow {
  code: string
  label: string
  action?: ErpAction
  group: string
  parent: string
  unit: string
  specification: string
  previousKey: string
  issue: string
}

export interface ErpPreview {
  previewId?: string
  readyCount: number
  rows: ErpPreviewRow[]
}

export interface ErpJob {
  id: string
  code: string
  label: string
  action: ErpAction
  state: 'queued' | 'running' | 'succeeded' | 'review' | 'failed'
  attempts: number
  actor: string
  updatedAt: string
  result?: { erpKey: string; previousKey: string; note: string; needsItemCheck?: boolean }
}

export interface ErpPage<T> { rows: T[]; hasMore: boolean }

const path = '/erp-catalog-sync'
const inlineErrors = { suppressErrorToast: true }

export async function erpCatalogStatus(): Promise<{ enabled: boolean; configured: boolean }> {
  return unwrapResponse(await request.get(`${path}/status`, inlineErrors))
}

export async function erpCatalogSources(kind: ErpSourceKind, keyword: string, page: number): Promise<ErpPage<ErpSourceRow>> {
  return unwrapResponse(await request.get(`${path}/sources`, { params: { kind, keyword, page }, ...inlineErrors }))
}

export async function erpGroups(keyword: string, branch: boolean, page: number): Promise<{ rows: ErpGroup[]; nextPage?: number }> {
  return unwrapResponse(await request.get(`${path}/groups`, { params: { keyword, branch, page }, ...inlineErrors }))
}

export async function previewErpGroup(selection: ErpGroupSelection): Promise<ErpPreview> {
  return unwrapResponse(await request.post(`${path}/previews/groups`, selection, inlineErrors))
}

export async function previewErpItems(items: ErpItemSelection[]): Promise<ErpPreview> {
  return unwrapResponse(await request.post(`${path}/previews/items`, { items }, { ...inlineErrors, timeout: 100000 }))
}

export async function confirmErpPreview(id: string): Promise<{ submitted: number }> {
  return unwrapResponse(await request.post(`${path}/previews/${id}/confirm`, undefined, inlineErrors))
}

export async function erpCatalogJobs(page: number): Promise<ErpPage<ErpJob>> {
  return unwrapResponse(await request.get(`${path}/jobs`, { params: { page }, ...inlineErrors }))
}

export async function retryErpJob(id: string, absenceConfirmed = false): Promise<void> {
  unwrapResponse(await request.post(`${path}/jobs/${id}/retry`, { absenceConfirmed }, inlineErrors))
}
