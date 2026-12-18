<script setup lang="ts">
import {ref, computed, onBeforeUnmount, onMounted, watch} from 'vue'
import {ElMessage,ElMessageBox} from 'element-plus'
import {newRequestId} from '@/api/modules/partner'
import {useUserStore} from '@/stores/user'
import {t} from '@/locales'
import {querySampleIdentities,dispatchSalesSamples} from '@/api/modules/sampleManagement'
import {sampleLocationLabel} from '@/utils/sampleLocation'
import type {SampleIdentity,SamplePosition} from '@/types/sampleManagement'
import {useSampleSubmission} from './useSampleSubmission'

const props=defineProps<{samples:SampleIdentity[]; departments:{id:string;name:string}[]}>()
const emit=defineEmits<{close:[];saved:[]}>()
interface Row {identityId:number;batchId:number;name:string;code:string;position:SamplePosition;qty:number}
const rows=ref<Row[]>([]),loading=ref(true),confirming=ref(false)
const department=ref(''),site=ref('CN'),tracking=ref('')
const day=ref(new Date(Date.now()-new Date().getTimezoneOffset()*60000).toISOString().slice(0,10))
const selected=computed(()=>rows.value.filter(r=>r.qty>0))
const total=computed(()=>selected.value.reduce((sum,r)=>sum+r.qty,0))
const cross=computed(()=>selected.value.some(r=>r.position.site!==site.value))
const user=useUserStore(),session=user.token
const ids=props.samples.map(s=>s.sampleIdentityId).sort((a,b)=>a-b)
const {busy:saving,error,unknown,pending,submit}=useSampleSubmission('sales-transfer:'+ids.join(','))
const busy=computed(()=>loading.value||saving.value||confirming.value)
const canWrite=computed(()=>session===user.token&&user.hasPermission('samples:write')&&!user.profile?.roleCode?.includes('mexico'))
const ready=computed(()=>canWrite.value&&!busy.value&&(unknown.value||(
  !!department.value&&total.value>0&&selected.value.length<=100&&(!cross.value||!!tracking.value.trim())&&
  !selected.value.some(r=>r.position.site==='MX'&&site.value==='CN'))))
let disposed=false
watch(()=>user.token,()=>emit('close'))
onBeforeUnmount(()=>{disposed=true})

onMounted(async()=>{
  try{
    if(pending.value){
      department.value=String(pending.value.department)
      site.value=String(pending.value.site)
      day.value=String(pending.value.date)
      tracking.value=String(pending.value.tracking||'')
      error.value=t('上次实际记录的保存结果待核对，请先核对，避免重复办理。')
      return
    }
    const {content}=await querySampleIdentities({ids,details:true})
    if(disposed||!canWrite.value)return
    for(const detail of content){
      if(detail.ledgerReadOnly)continue
      for(const batch of detail.batches||[])for(const position of batch.balances.positions||batch.positions||[]){
        if(position.available>0&&position.site&&position.positionKey)
          rows.value.push({identityId:detail.sampleIdentityId,batchId:batch.id,name:detail.name,code:batch.code,position,qty:0})
      }
    }
    if(!rows.value.length)error.value=t('本地暂无可办理的库存')
    else if(rows.value.every(r=>r.position.site==='MX'))site.value='MX'
  }catch(e){if(!disposed&&session===user.token)error.value=e instanceof Error?e.message:t('读取样品详情失败')}
  finally{loading.value=false}
})
async function save(){
  if(!ready.value||disposed)return
  if(!unknown.value){
    const target=props.departments.find(d=>d.id===department.value)
    if(!target)return
    confirming.value=true
    try{
      await ElMessageBox.confirm(target.name+' · '+site.value+' · '+total.value+' '+t('件')+'。'+t('发出后将扣减本地可用库存，由销售部门签收。'),t('调拨给销售部门'))
    }catch{return}
    finally{confirming.value=false}
    if(disposed||!ready.value)return
  }
  const result=await submit(()=>({
    requestId:newRequestId(),department:department.value,site:site.value,date:day.value,tracking:tracking.value.trim(),
    items:selected.value.map(r=>({identityId:r.identityId,batchId:r.batchId,positionKey:r.position.positionKey,qty:r.qty}))
  }),dispatchSalesSamples)
  if(result&&!disposed&&session===user.token){
    ElMessage.success(t('已发出，等待销售部门签收'))
    emit('saved')
  }
}
</script>
<template>
  <el-dialog :model-value="true" :title="t('调拨给销售部门')" width="min(760px,96vw)" append-to-body :show-close="!busy" :close-on-press-escape="!busy" :close-on-click-modal="false" @close="emit('close')">
    <el-form :disabled="busy||unknown" label-position="top">
      <div class="fields">
        <el-form-item :label="t('接收部门')"><el-select v-model="department" filterable><el-option v-for="d in departments" :key="d.id" :label="d.name" :value="d.id"/></el-select></el-form-item>
        <el-form-item :label="t('目的站点')"><el-select v-model="site"><el-option value="CN" :label="t('中国')"/><el-option value="MX" :label="t('墨西哥')"/></el-select></el-form-item>
        <el-form-item :label="t('发出日期')"><el-date-picker v-model="day" value-format="YYYY-MM-DD" :clearable="false"/></el-form-item>
        <el-form-item :label="t('物流单号')" :required="cross"><el-input v-model="tracking"/></el-form-item>
      </div>
      <el-table v-loading="busy" :data="rows" max-height="360">
        <el-table-column :label="t('样品')" min-width="140"><template #default="{row}">{{row.name}}<br>{{row.code}}</template></el-table-column>
        <el-table-column :label="t('库位')" min-width="140"><template #default="{row}">{{row.position.site}} · {{sampleLocationLabel(row.position)}}</template></el-table-column>
        <el-table-column :label="t('可用')" prop="position.available" width="75"/>
        <el-table-column :label="t('调拨数量')" width="154"><template #default="{row}"><el-input-number v-model="row.qty" :min="0" :max="row.position.available" :precision="0" size="small"/></template></el-table-column>
      </el-table>
      <el-alert v-if="error||selected.length>100" type="error" :title="error||t('一次最多调拨 100 个批次或库位')" :closable="false"/>
    </el-form>
    <template #footer>
      <el-button :disabled="busy" @click="emit('close')">{{t('取消')}}</el-button>
      <el-button type="primary" :loading="busy" :disabled="!ready" @click="save">{{pending?t('核对本次保存结果'):t('确认发出')+' · '+total}}</el-button>
    </template>
  </el-dialog>
</template>
<style scoped>.fields{display:grid;grid-template-columns:repeat(auto-fit,minmax(210px,1fr));gap:0 16px}</style>
