import request,{unwrapResponse,type ApiResponse} from '@/api/request'
export interface CostBasis {sourceStyleName:string;sourceSheet:string|null;sourceRow:number|null;sourceKind?:string;referenceOnly?:boolean;unknownFields?:string[];moldManufacturing:string;weightKg:string|null;freightPerKg:string|null;freight:string;customs:string;fuelPerKg:string|null;fuel:string;landedTotal:string;referenceSellingPrice:string;referenceUnitProductionCost:string}
export interface ActualCostAmounts {manufacturingCost:number;freightCost:number;customsCost:number;otherCost:number}
export interface ActualMoldCost extends ActualCostAmounts {totalCost:number;currency:'CNY';updatedBy:string;updatedAt:string}
export interface MoldCost {currency:string;totalCost:number;perUnitCost:number|null;breakEvenUnits:number|null;remainingUnits:number|null;referenceCoverage:number|null;costSets:number;basis:CostBasis|null;source?:'actual'|'budget';actual?:ActualMoldCost;budgetTotalCost?:number}
export interface MoldCostEditor {groupId:number;itemIds:number[];styleName:string;modelNames:string[];version:number;groupToken:string;canWrite:boolean;actual:ActualMoldCost|null;budget:MoldCost|null;history:{version:number;amounts:ActualMoldCost;reason:string;actorName:string;changedAt:string}[]}
export interface SaveMoldCost {version:number;groupToken:string;amounts:ActualCostAmounts;reason:string}
export interface ProductionTotals {orderQuantity:number|null;manualPcTotal:number|null;manualTpuTotal:number|null;manualFinishedTotal:number|null;pcTotal:number|null;tpuTotal:number|null;finishedTotal:number|null}
export interface ProductionRecord {itemId:number;modelName:string;pcTotal:number|null;tpuTotal:number|null;finishedTotal:number|null;productionNotes:string|null}
export interface SalesAlias {phoneCode:string;sourceNames:string[];reason:string;targetItemId:number}
export interface SalesSourceBreakdown {eccount:number;crm:number}
export interface SalesArchiveStatus {imported:boolean;sourceHash?:string;detailRows?:number;masterRows?:number;pre2025Rows?:number;reviewRows?:number;importedAt?:string|null;sourceLabel?:string;sourceFileCount?:number;companies?:string[]}
export interface SalesArchiveSource {file:string;sha256:string;rows:number;detailRows:number;masterRows:number;pre2025DetailRows:number;companies:string[];cutoff:string;prepared:boolean;sourceFileCount:number;imported:boolean;message?:string}
export interface UnmatchedSales {repairType?:'self'|'purchased';missingEvidence?:string[];repairEntries?:{label:string;path:string}[];sourceItemCodes?:string[];localSkuIds?:number[];partnerSpecIds?:number[];productLineIds?:number[];codeItemIds?:number[];styleCode:string;phoneCode:string;quantity:number;lines:number;names?:string[];websiteNames?:string[];candidateLabels?:string[];candidateIds?:number[];reviewReason?:string}
export type SalesModelKind='single'|'shared'|'unresolved'
export type MoldSalesSort='phoneCodeDesc'|'openedDateDesc'|'quantityDesc'
export type MoldSalesSortDirection = 'asc' | 'desc'
export interface MoldSalesMatrixOrder {
  sort: MoldSalesSort
  direction: MoldSalesSortDirection
  productKey?: string
}
export interface MoldOpeningDate {openedDate?:string|null;openedDateSource?:'recorded'|'first_order'|null}
export interface MoldSalesGroup extends MoldOpeningDate {sourceGroupKey?:string;productKey?:string;readonly?:boolean;sourceOnly?:boolean;productName?:string;canonicalModelNames?:string[];brandIds?:number[];brandNames?:string[];phoneModelIds?:number[];modelKind?:SalesModelKind;coverageState?:string;coverageLabel?:string;delivery?:{pendingQuantity:number|null;partialOrderQuantity:number|null};salesAliases?:SalesAlias[];production?:ProductionTotals;productionRecords?:ProductionRecord[];groupId:number|null;itemIds:number[];productLineId:number|null;styleName:string;styleCode:string;phoneCodes:string[];modelNames:string[];physicalSets:number|null;salesQuantity:number|null;sourceBreakdown?:SalesSourceBreakdown;hasCostBasis:boolean;unmapped:boolean;cost?:MoldCost;costConflict?:boolean;canWriteCost?:boolean}
export interface SyncJob {id?:string;status:'idle'|'running'|'completed'|'failed';message?:string;kind?:'archive'|'crm'|'historyReview';sourceHash?:string;resultUnknown?:boolean}
export interface SalesStatus {connected:boolean;periodStart?:string;periodEnd?:string;canSync:boolean;canRecalculate?:boolean;canImportArchive?:boolean;canReadHistoryReview?:boolean;historyReview?:HistoryReviewState;canReadCost:boolean;canWriteCost?:boolean;capturedAt:string|null;sourceHash:string|null;sourceRows?:number;sourceSummary?:{quantitiesByEligibility:Record<string,number>};archive?:SalesArchiveStatus;job?:SyncJob}
export interface SalesPage {content:MoldSalesGroup[];page:number;size:number;totalElements:number;totalPages:number;totalSalesQuantity:number|null;totalOrderQuantity?:number|null;unassignedQuantity?:number;ignoredQuantity?:number;status:SalesStatus}
export interface SalesProductOption {productKey?:string;historical?:boolean;productLineId:number|null;productName:string;productCode?:string|null;styleCode?:string|null;status?:string|null;masterDataStatus?:string|null}
export interface SalesBrandOption {brandId:number;brandName:string}
export interface MoldSalesOptions {products:SalesProductOption[];brands:SalesBrandOption[];defaultProductLineIds?:number[];defaultProductKeys?:string[]}
export interface MatrixSalesGroup {sourceGroupKey?:string;groupId:number|null;modelNames:string[];phoneCodes:string[];salesQuantity:number|null}
export interface MoldSalesMatrixCell extends MoldOpeningDate {productKey?:string;sourceGroupKeys?:string[];productLineId:number|null;salesQuantity:number|null;state:string;stateLabel:string;groupIds:number[];applicationIds:number[];itemIds:number[];registeredSets:number;groups?:MatrixSalesGroup[]}
export interface MoldSalesMatrixRow extends MoldOpeningDate {rowKey:string;brandIds:number[];brandNames:string[];phoneModelIds:number[];modelKind:SalesModelKind;modelNames:string[];phoneCodes:string[];totalSalesQuantity:number|null;cells:MoldSalesMatrixCell[]}
export interface MoldSalesMatrixPage {content:MoldSalesMatrixRow[];page:number;size:number;totalElements:number;totalPages:number;totalSalesQuantity:number|null;totalOrderQuantity?:number|null;productTotals:{productKey?:string;productLineId:number|null;salesQuantity:number|null}[];unassignedQuantity?:number;ignoredQuantity?:number;status:SalesStatus}
export interface SalesOrder {sourceId:string;orderId:string;orderNo:string;orderStatus:string;itemCode:string;phoneCode:string;quantity:number|null;eligibility:string;name:string;originalProductName?:string;specification:string;date:string;businessDate?:string|null;orderDate:string|null;source?:'eccount'|'crm';company?:'YW'|'Lemos'|'UV'|null;unit?:string|null;sourceFile?:string|null;sourceSheet?:string|null;sourceRow?:number|null}
export interface SalesDetail {phoneSales?:{phoneCode:string;quantity:number;modelName:string;historicalAlias?:boolean;originalModelName?:string;targetPhoneCode?:string;associationReason?:string}[];group:MoldSalesGroup;orders:SalesOrder[];totalElements:number;page:number;size:number;status:SalesStatus}
export const getMoldSales=async(params:Record<string,unknown>)=>unwrapResponse(await request.get<ApiResponse<SalesPage>>('/mold-sales',{params}))
export const getMoldSalesOptions=async()=>unwrapResponse(await request.get<ApiResponse<MoldSalesOptions>>('/mold-sales/options'))
export const getMoldSalesMatrix=async(params:Record<string,unknown>)=>unwrapResponse(await request.get<ApiResponse<MoldSalesMatrixPage>>('/mold-sales/matrix',{params}))
export const getMoldSalesDetail=async(id:number,page=1,view:'sales'|'production'='sales')=>unwrapResponse(await request.get<ApiResponse<SalesDetail>>(`/mold-sales/groups/${id}`,{params:{page,size:20,view}}))
export const getMoldSalesSourceDetail=async(key:string,page=1,view:'sales'|'production'='sales')=>unwrapResponse(await request.get<ApiResponse<SalesDetail>>(`/mold-sales/source-groups/${encodeURIComponent(key)}`,{params:{page,size:20,view}}))
export const recalculateMoldSales=async()=>unwrapResponse(await request.post<ApiResponse<unknown>>('/mold-sales/recalculate'))
export const syncMoldSales=async()=>unwrapResponse(await request.post<ApiResponse<SyncJob>>('/mold-sales/sync'))
export const getMoldSalesJob=async()=>unwrapResponse(await request.get<ApiResponse<SyncJob>>('/mold-sales/sync'))
export const getSalesArchiveSources=async()=>unwrapResponse(await request.get<ApiResponse<SalesArchiveSource[]>>('/mold-sales/archive-sources'))
export const importSalesArchive=async(input:{file:string;sha256:string})=>unwrapResponse(await request.post<ApiResponse<SyncJob>>('/mold-sales/archive-import',input))
export const getMoldSalesHistory=async()=>unwrapResponse(await request.get<ApiResponse<{id:string;capturedAt:string;sourceHash:string;costs:{rows:CostBasis[]}}[]>>('/mold-sales/history'))
export const getUnmatchedMoldSales=async(view:'sales'|'production'='sales')=>unwrapResponse(await request.get<ApiResponse<UnmatchedSales[]>>('/mold-sales/unmatched',{params:{view}}))
export const getMoldCost=async(id:number)=>unwrapResponse(await request.get<ApiResponse<MoldCostEditor>>(`/mold-sales/groups/${id}/cost`))
export const saveMoldCost=async(id:number,input:SaveMoldCost)=>unwrapResponse(await request.put<ApiResponse<MoldCostEditor>>(`/mold-sales/groups/${id}/cost`,input))
export type HistoryClassification='coded_history'|'purchased'|'pending'|'named_history'|'historical_reference'
export interface HistoryReviewSummary {groups:number;rows:number;quantity:number|string;categories:Record<Exclude<HistoryClassification,'named_history'|'historical_reference'>,{groups:number;rows:number;quantity:number|string}>&Partial<Record<'named_history'|'historical_reference',{groups:number;rows:number;quantity:number|string}>>}
export interface HistoryReviewState {applied:boolean;batchId?:string;policyHash?:string;sourceHash?:string;appliedAt?:string;appliedBy?:string;summary?:HistoryReviewSummary;liveSummary?:HistoryReviewSummary;initialSummary?:HistoryReviewSummary}
export interface HistoryReviewSource {file:string;sha256:string;applied:boolean;summary:HistoryReviewSummary;approvalText:string;originalValuesPreserved:boolean;physicalMoldsAndCostsUnchanged:boolean}
export interface HistoryReviewGroup {sourceGroupKey?:string;productKey?:string;productName?:string;resolutionReason?:string;styleCode:string;phoneCode:string;classification:HistoryClassification;quantity:number;lineCount:number;evidence:{styleName:string;phoneName:string;sourceMoldCodes:string[];originalNamesWithQuantity:string;originalMoldCodes:string;originalItemCodes:string[];nameReview:string;nameCandidates:string;codeConflict:boolean;recommendation?:string;existingEvidence:string;missingEvidence:string}}
export interface HistoryReviewPage extends HistoryReviewState {content:HistoryReviewGroup[];page:number;size:number;totalElements:number;totalPages:number}
export interface HistoricalReviewOrder {sourceId:string;orderNo:string;orderDate:string;company:string;itemCode:string;phoneCode:string;quantity:number;unit:string;originalName:string;displayPhoneCode:string|null;displayName:string|null;mappingReason:string|null;originalProductName?:string;sourceFile:string;sourceSheet:string;sourceRow:string}
export interface HistoryReviewDetail {group:{classification:HistoryClassification;quantity:number;lineCount:number;evidence:HistoryReviewGroup['evidence']};orders:HistoricalReviewOrder[];page:number;size:number;totalElements:number;sourceLabel:string;mappingScope:'display_only'}
export const getHistoryReviewSources=async()=>unwrapResponse(await request.get<ApiResponse<HistoryReviewSource[]>>('/mold-sales/history-review/sources'))
export const previewHistoryReview=async(input:{file:string;sha256:string})=>unwrapResponse(await request.post<ApiResponse<HistoryReviewSource>>('/mold-sales/history-review/preview',input))
export const applyHistoryReview=async(input:{file:string;sha256:string;reason:string})=>unwrapResponse(await request.post<ApiResponse<SyncJob>>('/mold-sales/history-review/apply',input))
export const getHistoryReview=async(params:{page:number;size:number;keyword:string;classification:string})=>unwrapResponse(await request.get<ApiResponse<HistoryReviewPage>>('/mold-sales/history-review',{params}))
export const getHistoryReviewOrders=async(params:{styleCode:string;phoneCode:string;sourceGroupKey?:string;page:number;size:number})=>unwrapResponse(await request.get<ApiResponse<HistoryReviewDetail>>('/mold-sales/history-review/orders',{params}))
