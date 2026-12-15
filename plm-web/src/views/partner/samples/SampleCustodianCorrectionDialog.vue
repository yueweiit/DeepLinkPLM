<script setup lang="ts">
import {computed,onBeforeUnmount,onMounted,ref,watch} from 'vue'
import {t as uiText} from '@/locales'
import {useUserStore} from '@/stores/user'
import {newRequestId} from '@/api/modules/partner'
import {querySampleIdentities,sampleIdentityBulkAction} from '@/api/modules/sampleManagement'
import type {SampleBatch,SampleIdentity} from '@/types/sampleManagement'
import SampleCustodianSelect from './SampleCustodianSelect.vue'
import {useSampleSubmission} from './useSampleSubmission'

const props=defineProps<{samples:SampleIdentity[]}>()
const emit=defineEmits<{close:[];saved:[ids:number[]]}>()
const user=useUserStore(),auth=user.token
const scope=props.samples.map(sample=>sample.sampleIdentityId).sort((a,b)=>a-b).join(',')
const {busy,error,unknown,pending,submit}=useSampleSubmission(`custodian-correction:${scope}`)
interface CustodianRow {sample:SampleIdentity;batch:SampleBatch;chosen:boolean}
const loading=ref(true),rows=ref<CustodianRow[]>([]),ownerUserId=ref<number>(),ownerName=ref(''),reason=ref('')
const selectedRows=computed(()=>rows.value.filter(row=>row.chosen))
const allRowsSelected=computed(()=>rows.value.length>0&&selectedRows.value.length===rows.value.length)
const someRowsSelected=computed(()=>selectedRows.value.length>0&&!allRowsSelected.value)
const canWrite=computed(()=>!user.profile?.roleCode?.includes('mexico')&&user.hasPermission('samples:write'))
let disposed=false
function effectiveQty(batch:SampleBatch){return batch.effectiveReceivedQty??batch.receivedQty??0}
function selectAllRows(value:unknown){for(const row of rows.value)row.chosen=Boolean(value)}
function close(){if(!busy.value&&!unknown.value)emit('close')}
onMounted(async()=>{
 try{
  const {content}=await querySampleIdentities({ids:props.samples.map(sample=>sample.sampleIdentityId),details:true})
  if(disposed||auth!==user.token)return
  rows.value=content.flatMap(sample=>(sample.batches||[])
   .filter(batch=>batch.receiptStatus!=='voided'&&effectiveQty(batch)>0)
   .map(batch=>({sample,batch,chosen:false})))
  if(!rows.value.length&&!unknown.value)error.value='所选样品没有有效收样批次。'
 }catch(e){if(!disposed&&auth===user.token)error.value=e instanceof Error?e.message:'读取收样批次失败，请关闭后重试'}
 finally{if(!disposed)loading.value=false}
})
async function save(){
 if(!canWrite.value||loading.value||busy.value)return
 if(!unknown.value){
  if(!selectedRows.value.length){error.value='请选择需要更正的收样批次';return}
  if(!ownerUserId.value||!ownerName.value){error.value='请选择正确的系统保管人';return}
  if(!reason.value.trim()){error.value='请填写更正原因';return}
 }
 const pendingItems=Array.isArray(pending.value?.items)?pending.value.items as Record<string,unknown>[]:[]
 const ids=unknown.value?[...new Set(pendingItems.map(item=>Number(item.sampleIdentityId)).filter(Number.isSafeInteger))]:[...new Set(selectedRows.value.map(row=>row.sample.sampleIdentityId))]
 const result=await submit<{content:SampleIdentity[]}>(()=>{
  const grouped=new Map<number,{sample:SampleIdentity;allocations:{batchId:number;batchVersion:number}[]}>()
  for(const row of selectedRows.value){
   let item=grouped.get(row.sample.sampleIdentityId)
   if(!item){item={sample:row.sample,allocations:[]};grouped.set(row.sample.sampleIdentityId,item)}
   item.allocations.push({batchId:row.batch.id,batchVersion:row.batch.version})
  }
  return{requestId:newRequestId(),ownerUserId:ownerUserId.value,reason:reason.value.trim(),items:[...grouped.values()].sort((a,b)=>a.sample.sampleIdentityId-b.sample.sampleIdentityId).map(({sample,allocations})=>({sampleIdentityId:sample.sampleIdentityId,version:sample.version,allocations:allocations.sort((a,b)=>a.batchId-b.batchId)}))}
 },payload=>sampleIdentityBulkAction('correct_custodian',payload))
 if(result&&!disposed&&auth===user.token)emit('saved',ids)
}
watch(()=>user.token,()=>emit('close'))
onBeforeUnmount(()=>{disposed=true})
</script>

<template>
 <el-dialog class="custodian-correction-dialog" :model-value="true" :title="uiText('批量更正保管人')" width="min(900px,96vw)" append-to-body :close-on-click-modal="false" :before-close="close">
  <div class="custodian-correction-content" v-loading="loading">
   <p class="custodian-explanation">{{uiText('仅更正收样时登记的保管人并保留更正记录，不办理实物转交，也不改变数量、库存或库位。请勾选需要更正的批次。')}}</p>
   <div v-if="rows.length" class="custodian-rows">
    <div class="custodian-list-header"><el-checkbox :model-value="allRowsSelected" :indeterminate="someRowsSelected" :disabled="busy||unknown" :aria-label="uiText('全选本次列出的有效批次')" @change="selectAllRows">{{uiText('全选本次列出的有效批次')}}</el-checkbox></div>
    <article v-for="row in rows" :key="row.batch.id" class="custodian-row">
     <el-checkbox v-model="row.chosen" :disabled="busy||unknown" :aria-label="uiText('选择更正批次')+' '+row.batch.code"/>
     <div class="custodian-description">
      <strong>{{row.sample.sampleCode}} · {{row.sample.productName||row.sample.name}}</strong>
      <span>{{row.batch.phoneName||row.sample.phoneName||row.sample.specName||uiText('型号待核对')}} · {{row.batch.colorName||row.sample.colorName||uiText('颜色待核对')}}</span>
      <small>{{row.batch.receivedDate||uiText('日期待核对')}} · {{uiText('实收')}} {{effectiveQty(row.batch)}} {{uiText('件')}} · {{uiText('批次号')}} {{row.batch.code}}</small>
      <small>{{uiText('当前登记保管人')}}：{{row.batch.ownerName||uiText('未记录')}}</small>
     </div>
    </article>
   </div>
   <p v-else-if="!loading" class="empty-batches">{{uiText('没有可更正的有效收样批次。')}}</p>
   <el-form label-position="top" :disabled="loading||busy||unknown">
    <el-form-item :label="uiText('正确保管人 *')"><SampleCustodianSelect v-model="ownerUserId" v-model:name="ownerName" aria-label="正确保管人"/></el-form-item>
    <el-form-item :label="uiText('更正原因 *')"><el-input v-model="reason" type="textarea" :rows="3" maxlength="500" show-word-limit :aria-label="uiText('保管人更正原因')"/></el-form-item>
   </el-form>
   <p v-if="selectedRows.length" class="selected-count">{{uiText('已选择')}} {{selectedRows.length}} {{uiText('个收样批次')}}</p>
   <el-alert v-if="error" :title="uiText(error)" type="error" :closable="false"/>
  </div>
  <template #footer><el-button :disabled="busy||unknown" @click="close">{{uiText('取消')}}</el-button><el-button type="primary" :loading="busy" :disabled="!canWrite||loading||(!rows.length&&!unknown)" @click="save">{{uiText(unknown?'核对本次保存结果':'确认更正保管人')}}</el-button></template>
 </el-dialog>
</template>

<style scoped>
.custodian-correction-content{font-size:13px;line-height:1.6;min-width:0}.custodian-explanation{color:#62778f;margin:0 0 10px}.custodian-rows{max-height:min(48vh,520px);overflow:auto;border-top:1px solid #e3ebf3;margin-bottom:12px}.custodian-list-header{position:sticky;top:0;z-index:1;padding:8px 4px;background:var(--el-bg-color,#fff);border-bottom:1px solid #e3ebf3}.custodian-row{display:flex;align-items:flex-start;gap:10px;padding:10px 4px;border-bottom:1px solid #e3ebf3;min-width:0}.custodian-description{min-width:0;flex:1;overflow-wrap:anywhere}.custodian-description strong,.custodian-description span,.custodian-description small{display:block}.custodian-description small{color:#77899e}.empty-batches,.selected-count{color:#62778f}.custodian-correction-content :deep(.el-select){width:100%}:global(.custodian-correction-dialog){display:flex;flex-direction:column;max-height:calc(100dvh - 40px);margin-block:20px;overflow:hidden}:global(.custodian-correction-dialog>.el-dialog__body){min-height:0;overflow:auto}:global(.custodian-correction-dialog>.el-dialog__header),:global(.custodian-correction-dialog>.el-dialog__footer){flex:none}
</style>
