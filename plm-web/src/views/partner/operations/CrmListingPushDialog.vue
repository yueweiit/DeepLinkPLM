<script setup lang="ts">
import {computed,onBeforeUnmount,ref} from 'vue'
import {ElMessage} from 'element-plus'
import {Refresh,Upload} from '@element-plus/icons-vue'
import {crmListingPublicationCatalog,crmListingPublicationTarget,crmListingPushOptions,pushCrmListings,retryCrmListing} from '@/api/modules/partnerOperations'
import {newRequestId} from '@/api/modules/partner'
import type {CrmDictionary} from '@/api/modules/crmCatalogSync'
import type {CrmListingPublication,CrmListingPushOptions,CrmListingTargetDetails,ListedCatalogRow,CrmListingSyncStatus} from '@/types/partnerLifecycle'
import {partnerError} from '@/utils/partnerError'
import PartnerPhoto from '../PartnerPhoto.vue'
import CrmListingPublicationForm from './CrmListingPublicationForm.vue'

const props=defineProps<{rows:ListedCatalogRow[];readonly?:boolean}>()
const emit=defineEmits<{close:[];saved:[]}>()
const options=ref<CrmListingPushOptions[]>([]),loading=ref(false),saving=ref(false),error=ref('')
const dictionaries=ref<CrmDictionary[]>([]), targets=ref<Record<number,CrmListingTargetDetails>>({})
const publications=ref<Record<number,CrmListingPublication|null>>({})
const formReady=ref(false)
const syncLabels:Record<CrmListingSyncStatus,string>={not_submitted:'未提交',pending:'等待推送',processing:'推送中',partial:'部分失败',synced:'已同步 CRM',failed:'推送失败'}
const listingLabels:Record<string,string>={not_listed:'未上架',listing:'上架中',listed:'已上架',listing_failed:'上架失败',off_shelf:'已下架'}
const running=(option:CrmListingPushOptions)=>['pending','processing'].includes(option.sync.status)
const canConfigure=(option:CrmListingPushOptions)=>option.canSubmit&&!option.reasons.length&&!running(option)
const skuForResult=(option:CrmListingPushOptions, result:{specId?:number;internalSkuId?:number})=>option.skus.find(sku=>
 result.specId?sku.specId===result.specId:sku.internalSkuId===result.internalSkuId)
let generation=0,requestId='',requestBody='',retryRequestId='',retryTaskId=0
async function load(){
 const serial=++generation;loading.value=true;error.value='';options.value=[];formReady.value=false;publications.value={};targets.value={}
 try{
  const data=await Promise.all(props.rows.map(row=>crmListingPushOptions(row.listingId!)))
  if(serial!==generation)return
  options.value=data;requestId='';requestBody=''
  const eligible=data.filter(canConfigure)
  if(props.readonly||!eligible.length)return
  const [catalog,linked]=await Promise.all([crmListingPublicationCatalog(),Promise.all(eligible.map(async option=>
    [option.listingId,await crmListingPublicationTarget(option.listingId)] as const))])
  if(serial!==generation)return
  dictionaries.value=catalog
  for(const [id,target] of linked)if(target?.crmProductId)targets.value[id]=target
  formReady.value=true
 }
 catch(e){if(serial===generation)error.value=partnerError(e)}finally{if(serial===generation)loading.value=false}
}
onBeforeUnmount(()=>{generation++})
void load()
const canSubmit=computed(()=>!props.readonly&&formReady.value&&!loading.value&&!saving.value&&options.value.length>0&&options.value.length===props.rows.length&&options.value.every(o=>canConfigure(o)&&!!publications.value[o.listingId]))
async function submit(){
 if(!canSubmit.value)return
 const items=options.value.map(o=>{
   const publication=publications.value[o.listingId]!
   return {listingId:o.listingId,snapshotVersion:o.snapshotVersion,specIds:Object.keys(publication.skus).map(Number).sort((a,b)=>a-b),publication}
 })
 const body=JSON.stringify(items);if(body!==requestBody){requestId=newRequestId();requestBody=body}
 saving.value=true;error.value=''
 try{await pushCrmListings(requestId,items);ElMessage.success('已提交 CRM 上架任务');emit('saved');emit('close')}
 catch(e){error.value=partnerError(e)}finally{saving.value=false}
}
async function retry(option:CrmListingPushOptions){
 if(!option.canSubmit||!option.sync.taskId||saving.value)return
 if(retryTaskId!==option.sync.taskId){retryTaskId=option.sync.taskId;retryRequestId=newRequestId()}
 saving.value=true;error.value=''
 try{await retryCrmListing(option.listingId,option.sync.taskId,retryRequestId);ElMessage.success('已提交重试');emit('saved');await load()}
 catch(e){error.value=partnerError(e)}finally{saving.value=false}
}
</script>
<template>
 <el-dialog :model-value="true" :title="readonly?'CRM 同步结果':'一键上架 CRM'" width="min(900px, calc(100vw - 24px))" :close-on-click-modal="false" @close="!saving&&emit('close')">
  <div v-loading="loading" class="crm-push-content">
   <el-alert v-if="error" :title="error" type="error" :closable="false"/>
   <section v-for="option in options" :key="option.listingId" class="crm-push-product">
    <div class="crm-product-head"><PartnerPhoto v-if="option.product.photos[0]" :id="option.product.photos[0].id"/><div><strong>{{option.product.name}}</strong><div>{{option.product.catalogStyleCode||option.product.productCode}}</div></div><el-tag>{{syncLabels[option.sync.status]}}</el-tag></div>
    <el-alert v-if="!option.canSubmit&&!readonly" :title="option.reason" type="warning" :closable="false"/>
    <el-alert v-else-if="!readonly&&running(option)" title="该商品的 CRM 任务正在处理，可查看同步结果" type="info" :closable="false"/>
    <el-alert v-for="reason in option.reasons" :key="reason" :title="reason" type="warning" :closable="false"/>
    <p v-if="option.sync.errorMessage" class="crm-error">{{option.sync.errorMessage}}</p>
    <CrmListingPublicationForm v-if="!readonly && formReady && canConfigure(option)"
      :option="option" :dictionaries="dictionaries" :linked="targets[option.listingId]" :saving="saving"
      @change="publications[option.listingId]=$event" />
    <div v-if="readonly" class="crm-sync-rows">
      <div v-for="sku in option.sync.skus" :key="sku.specId||sku.internalSkuId" class="crm-sync-row">
        <span>
          {{skuForResult(option,sku)?.skuCode||skuForResult(option,sku)?.specName||sku.specId||sku.internalSkuId}}
          <small v-if="sku.status==='synced'&&skuForResult(option,sku)?.crmItemCode&&!skuForResult(option,sku)?.crmItemCode?.startsWith('PS-')">
            CRM 货号 {{skuForResult(option,sku)?.crmItemCode}}
          </small>
        </span>
        <span>{{sku.status==='synced'?'已同步 CRM':sku.status==='failed'?'推送失败':'等待推送'}}</span>
        <span>{{listingLabels[sku.listingStatus]||'未上架'}}</span>
        <small v-if="sku.errorMessage" class="crm-error">{{sku.errorMessage}}</small>
      </div>
    </div>
    <el-button v-if="readonly&&['failed','partial'].includes(option.sync.status)" :icon="Refresh" :disabled="!option.canSubmit||saving" @click="retry(option)">重试失败项</el-button>
   </section>
  </div>
  <template #footer><div class="crm-push-actions"><el-button :icon="Refresh" :disabled="loading||saving" @click="load">刷新</el-button><el-button :disabled="saving" @click="emit('close')">关闭</el-button><el-button v-if="!readonly" type="primary" :icon="Upload" :loading="saving" :disabled="!canSubmit" @click="submit">确认上架 CRM</el-button></div></template>
 </el-dialog>
</template>
<style scoped>
.crm-push-actions{display:flex;flex-wrap:wrap;justify-content:flex-end;gap:8px}.crm-push-actions .el-button{margin-left:0}
.crm-push-content{min-height:100px;max-height:65vh;overflow:auto}.crm-push-product{border-bottom:1px solid var(--el-border-color-lighter);padding:12px 0}.crm-product-head{display:flex;align-items:center;gap:12px;flex-wrap:wrap;margin-bottom:10px}.crm-product-head :deep(.partner-photo){width:48px;height:48px}.crm-product-head>div{min-width:0;overflow-wrap:anywhere;flex:1}.crm-push-product .el-alert{margin:8px 0}.crm-sku-row,.crm-sync-row{display:grid;grid-template-columns:minmax(0,1.5fr) minmax(0,1fr) minmax(0,1fr) minmax(0,.7fr);gap:6px;align-items:center;border-top:1px solid var(--el-border-color-lighter);padding:8px 0;overflow-wrap:anywhere}.crm-sku-row :deep(.el-checkbox){max-width:100%;height:auto;white-space:normal}.crm-sku-row :deep(.el-checkbox__label){min-width:0;white-space:normal;overflow-wrap:anywhere}.crm-error{color:var(--el-color-danger);grid-column:1/-1;margin:4px 0}.crm-sync-row{font-size:13px;grid-template-columns:repeat(3,minmax(0,1fr))}@media(max-width:600px){.crm-sku-row{grid-template-columns:repeat(2,minmax(0,1fr))}.crm-product-head strong{font-size:15px}}
</style>
