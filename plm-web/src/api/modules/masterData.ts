import request, { unwrapPage, unwrapResponse } from '../request'
import type { ProductionStatus } from '@/types/production'

export interface MasterDataStatus {enabled:boolean;ready:boolean;administrator:boolean;mesBomRefreshEnabled?:boolean;batch?:{sourceHash:string;committedAt:string}}
export interface CurrentSku {
  masterDataStatus?:'active'|'inactive';
  sourceId:string;objectId:number;objectType:'product'|'partner';phoneModelId:number;itemCode:string;seriesCode:string;seriesName:string;
  productName:string;brandId:string;brandName:string;modelName:string;modelCode:string;colorShortCode:string;colorNameZh:string;
  colorNameEn?:string;colorNameEs?:string;commercialVersion?:string;listingStatus:'listed'|'unlisted';sourceStatus:string;
  productionStatus:ProductionStatus;phoneProductionStatus:ProductionStatus;salesStatus:string;developmentStatus:string;observedAt:string;
  purchased:boolean;sameItemCount:number;basePrice?:string;currency?:null;
}
export interface CatalogSeries {masterDataStatus?:'active'|'inactive';code:string;name:string;objectId:number;objectType:'product'|'partner';skuCount:number;mes?:{product_name_cn:string;product_name_en?:string;product_name_es?:string;product_type:string;status:string;description_zh?:string;description_en?:string;description_es?:string}}
export interface CatalogOptions {series:CatalogSeries[];brands:{id:string;name:string}[];total:number;listed:number;purchased:number}
export interface CatalogQuery {page:number;size:number;keyword?:string;seriesCode?:string;brandId?:string;listingStatus?:string;productionStatus?:string}
export interface RouteNode {id:number;nodeCode:string;localNodeCode?:string;name:string;stepNo:number;operationId?:number|null;operationCode:string;x?:number;y?:number;config?:Record<string,unknown>}
export interface RouteEdge {id:number;fromNodeId:number;toNodeId:number;edgeNo:number;relationType:string;label?:string;condition?:unknown}
export interface ScopedMaterial {id:number;lineNo:number;inventoryId:number;childCode:string;childName:string;quantity:string;unit:string|null;unitRaw?:string;unitCn?:string;unitEs?:string;componentRowId?:string;nodeId:number;nodeCode:string;nodeName:string;operationCode:string;articleSpecific:boolean;unitPrice?:string;currency?:string;stockUnit?:string;mesEffectiveUnit?:string;unitProjection?:unknown}
export interface ScopedRecipe {skuScoped?:boolean;skuState?:'draft'|'confirmed'|'history';displayVersion?:string;engineeringState?:EngineeringState;bomId:number;projectId:number;bomCode:string;internalBomCode:string;outputQty:string;parentCode:string;parentName:string;specification?:string;sourceVersion:string;versionNo:string;status:string;confirmedBy?:string;confirmedAt?:string;bomRouteId:number;processId:number;routeCode:string;routeName:string;items:ScopedMaterial[];graph:{nodes:RouteNode[];edges:RouteEdge[]}}
export type EngineeringState = 'pending' | 'released' | 'history' | 'conflict'
export type BomCatalogColor = Pick<CurrentSku,'sourceId'|'objectId'|'objectType'|'itemCode'|'seriesCode'|'seriesName'|'modelName'|'modelCode'|'colorShortCode'|'colorNameZh'|'colorNameEs'|'commercialVersion'> & {
  matched?:boolean; colorCode?:string; seriesNameEs?:string; productionStatus?:ProductionStatus; projectId?:number
  recipes: {bomId:number; bomRouteId:number; routeCode:string; version:string; state:EngineeringState; skuState?:string}[]
}
export interface BomCatalogProduct {key:string; seriesCode:string; seriesName:string; seriesNameEs?:string; modelCount:number}
export interface CatalogModelActions {productId?:number;name?:string;canCreate:boolean;canApply:boolean}
export async function getCatalogModelActions(productKey:string) {
  return unwrapResponse<CatalogModelActions>(await request.get('/products/current-catalog/model-actions',{params:{productKey}}))
}
export async function getSkuBomEdit(sourceId:string,bomId:number,routeId:number) {
  return unwrapResponse<{recipe:ScopedRecipe;revision:string}>(await request.get(`/products/current-catalog/${encodeURIComponent(sourceId)}/bom-edit`,{params:{bomId,routeId}}))
}
export interface SkuBomLine {itemId?:number;inventoryId?:number;nodeId:number;quantity:string}
export async function saveSkuBom(sourceId:string,input:{bomId:number;routeId:number;revision:string;requestId:string;items:SkuBomLine[]}) {
  return unwrapResponse<{bomId:number;routeId:number}>(await request.put(`/products/current-catalog/${encodeURIComponent(sourceId)}/bom-edit`,input))
}
export async function confirmSkuBom(sourceId:string,bomId:number,routeId:number,revision:string) {
  return unwrapResponse<boolean>(await request.post(`/products/current-catalog/${encodeURIComponent(sourceId)}/bom-confirm`,null,{params:{bomId,routeId,revision}}))
}
export interface BomCatalogGroup {key:string; colors:BomCatalogColor[]}
export interface BomScopeArticle {code:string;model?:string}
export interface BomConfirmationScope {revision:string;count:number;articles:BomScopeArticle[];removedCount:number;removedArticles:BomScopeArticle[];previousVersions:string[]}
export async function getCurrentBomProducts(query:CatalogQuery){return unwrapPage<BomCatalogProduct>(await request.get('/products/current-catalog/bom-products',{params:query}))}
export async function getCurrentBomGroups(query:CatalogQuery & {productKey:string}){return unwrapPage<BomCatalogGroup>(await request.get('/products/current-catalog/bom-groups',{params:query}))}
export async function getBomConfirmationScope(sourceId:string,bomId:number,routeId:number) {
  return unwrapResponse<BomConfirmationScope>(await request.get(`/products/current-catalog/${encodeURIComponent(sourceId)}/bom-scope`,{params:{bomId,routeId}}))
}
export interface CurrentSkuDetail {source:Record<string,unknown>;objectType:'product'|'partner';objectId:number;manufacturing:ScopedRecipe[]}
export async function getMasterDataStatus(){return unwrapResponse<MasterDataStatus>(await request.get('/master-data/status'))}
export interface MesBomRefreshResult {
  sourceVersions: number; newVersions: number; retiredSources: number
  newCandidateBoms?: number; newCandidateRoutes?: number; candidateBoms?: number; missingRoutes?: string[]
}
export interface MesBomProductResult {
  productId: number; productName: string; seriesCode: string; result?: MesBomRefreshResult | null; error?: string | null
}
export async function refreshAllMesBoms() {
  return unwrapResponse<MesBomProductResult[]>(await request.post('/products/boms/refresh-mes', null, { timeout: 130000 }))
}
export async function refreshMesBoms(productId: number) {
  return unwrapResponse<MesBomRefreshResult>(
    await request.post('/products/' + productId + '/boms/refresh-mes', null, { timeout: 65000 })
  )
}
export async function getCurrentCatalog(query:CatalogQuery){return unwrapPage<CurrentSku>(await request.get('/products/current-catalog',{params:query}))}
export async function getCurrentCatalogOptions(){return unwrapResponse<CatalogOptions>(await request.get('/products/current-catalog/options'))}
export async function getCurrentSku(id:string,versions=false){return unwrapResponse<CurrentSkuDetail>(await request.get(`/products/current-catalog/${encodeURIComponent(id)}`,{params:versions?{versions:true}:undefined}))}
export async function getCurrentBomDetails(id:string,forceRefresh=false){return unwrapResponse<CurrentSkuDetail>(await request.get(`/products/current-catalog/${encodeURIComponent(id)}/bom-details`,forceRefresh?{headers:{'Cache-Control':'no-cache'}}:undefined))}
export async function getLocalSnapshots(){return unwrapResponse<Array<{name:string;hash:string;capturedAt:string}>>(await request.get('/master-data/snapshots'))}
export interface ImportPreview {importId:string;sourceHash:string;originalHash:string;seriesCodes:string[];skuCount:number;listedCount:number;unlistedCount:number;purchasedCount:number;warnings:unknown[];gaps:unknown[];remoteBusinessWrites:number}
export async function previewLocalSnapshot(snapshotName:string){return unwrapResponse<ImportPreview>(await request.post('/master-data/preview',{snapshotName}))}
export async function commitLocalSnapshot(preview:ImportPreview,reason:string){return unwrapResponse<unknown>(await request.post('/master-data/commit',{importId:preview.importId,sourceHash:preview.sourceHash,originalHash:preview.originalHash,reason},{timeout:180000}))}
