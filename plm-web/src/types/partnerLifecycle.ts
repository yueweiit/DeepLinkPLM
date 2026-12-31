import type { PartnerFile, PartnerRow } from './partner'
import type { CrmDictionary, CrmOrderMode } from '@/api/modules/crmCatalogSync'

export interface CatalogListingPair { phoneModelId:number;colorId:number;colorName:string;specName:string;catalogSpecKey:string;eligible:boolean;reason?:string;inspectionId?:number;sampleId?:number }
export interface CatalogListingOptions { catalogStyleId:number;catalogStyleCode:string;catalogStyleLabel?:string;name:string;supplierCode:string;selectionId:number;selectionRowId:string;selectionVersion:number;selectionRowVersion:number;photos:Pick<PartnerFile,'id'|'name'|'version'>[];pairs:CatalogListingPair[];colors?:{colorId:number;colorName:string;colorSnapshot?:Record<string,unknown>}[];samplePhoneModelIds?:number[];selectedPhoneModelIds?:number[];sourcePhoneModelIds?:number[];availablePhoneModels?:Record<string,unknown>[];qualityEvidenceMode?:string;externalListingConnected:boolean;plmTemplate?:CrmListingDynamicTemplate;plmTemplates?:CrmListingDynamicTemplate[];templateHash?:string }
export interface CatalogListingRequest { selectionId:number;selectionRowId:string;selectionVersion:number;selectionRowVersion:number;selectedPairs:{phoneModelId:number;colorId:number;specValues?:Record<string,unknown>;specValueLabels?:Record<string,Record<string,string>>}[];productLinkMode:'create'|'existing';updateExistingTranslations?:boolean;existingProductId?:number;existingProductVersion?:number;specLinks?:{phoneModelId:number;colorId:number;specId?:number;configurationConfirmed?:boolean;createNew?:boolean}[];plmTemplateId?:string;plmTemplateRevision?:number;name:string;nameEn:string;nameEs:string;introduction:string;descriptionEn:string;descriptionEs:string;refs:{id:number;type:string;name:string;version:string}[];requestId:string }
export interface ListedCatalogRow extends PartnerRow { productId?:number;listingId?:number;legacyProduct?:boolean;catalogStyleCode?:string;catalogStyleLabel?:string;phones?:{modelName?:string;phoneModelCode?:string}[];color?:string;photoId?:number;integrationStatus?:string;channel?:string }

export interface CrmListingCapabilities { enabled:boolean;adapterReady:boolean;authorized:boolean;canSubmit:boolean;reason:string }
export interface CrmListingSku { specId:number;specName:string;internalSkuId?:number;skuCode?:string;crmItemCode?:string;itemCode?:string;specValues?:Record<string,string>;specValueLabels?:Record<string,Record<string,string>>;supplierName?:string;supplierShortCode?:string;supplierStyleNumber?:string;skuName?:string;phoneModelName?:string;phoneModelCode?:string;color?:string;colorCode?:string;colorNameZh?:string;colorNameEn?:string;colorNameEs?:string;supplierCode:string;eligible:boolean;reason:string }
export type CrmListingSyncStatus = 'not_submitted'|'pending'|'processing'|'partial'|'synced'|'failed'
export interface CrmListingSync { listingId:number;taskId?:number;status:CrmListingSyncStatus;publishing?:boolean;crmProductId?:string;errorCode?:string;errorMessage?:string;skus:{specId?:number;internalSkuId?:number;status:string;listingStatus:string;crmSkuId?:string;errorMessage?:string}[] }
export interface CrmListingDynamicTemplate { id:string; supplierCode?:string; revision:number; name:string; nameEn?:string; nameEs?:string; definition?:Record<string,any>; codingRule?:Record<string,any>; sales?:Record<string,any>; active?:boolean }
export interface CrmListingPushOptions extends CrmListingCapabilities { listingId:number;snapshotVersion:string;templateHash?:string;catalogMode?:string;plmTemplate?:CrmListingDynamicTemplate;plmTemplates?:CrmListingDynamicTemplate[];product:{productId:number;productCode:string;name:string;nameEn?:string;nameEs?:string;catalogStyleCode:string;introduction:string;descriptionZh?:string;descriptionEn?:string;descriptionEs?:string;photos:{id:number;version:string}[]};reasons:string[];skus:CrmListingSku[];publishedSpecIds?:number[];sync:CrmListingSync }

export type CrmListingSource = 'SELF_DEVELOPED' | 'EXTERNAL_PURCHASE'
export interface CrmListingTarget {
  crmProductId:string
  productSeriesId:string
  productName:string
}
export interface CrmListingSkuPublication {
  basePrice?:number
  version?:string
  comboName?:string
  moldStatus?:'1'|'2'
  specValues:Record<string,string>
  specValueLabels?:Record<string,Record<string,string>>
  itemCode?:string
  codeGroupValues?:Record<string,{code:string;name:string}>
}
export interface CrmListingTargetDetails extends CrmListingTarget {
  catalog:{ template?:CrmDictionary;codeGroups?:CrmDictionary[];source?:CrmListingSource;supplierIds?:string[];tagIds?:string[];sales?:CrmDictionary['sales'] }
  hasVersion:boolean
  skus:(CrmListingSkuPublication & { itemCode:string })[]
}
export interface CrmListingPublication {
  target?:CrmListingTarget
  updateProductTranslations?:boolean
  catalogMode?:'CRM'|'PLM_DYNAMIC'
  templateId:string
  templateRevision:number
  templateHash?:string
  templateDefinition?:Record<string,any>
  codingRule?:Record<string,any>
  source:CrmListingSource
  hasVersion:boolean
  supplierIds:string[]
  tagIds:string[]
  sales:{ mold:boolean;production:boolean;orderModes:CrmOrderMode[] }
  skus:Record<number,CrmListingSkuPublication>
}
export interface CrmListingPushItem { listingId:number;snapshotVersion:string;specIds:number[];publication?:CrmListingPublication }
