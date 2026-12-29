<script setup lang="ts">
import { onMounted, ref, watch } from 'vue'
import { getProductCodeLedger, type ProductCodeLedgerRow } from '@/api/modules/productIdentity'
import { useUserStore } from '@/stores/user'
import { formatDateTime } from '@/utils/format'

const user=useUserStore()
const rows=ref<ProductCodeLedgerRow[]>([])
const loading=ref(false)
const error=ref('')
const keyword=ref('')
const page=ref(1)
const size=ref(50)
const total=ref(0)
let generation=0

async function load(){
  const token=user.token,request=++generation
  loading.value=true;error.value=''
  try{
    const result=await getProductCodeLedger({keyword:keyword.value.trim()||undefined,page:page.value,size:size.value})
    if(token!==user.token||request!==generation)return
    rows.value=result.content;total.value=result.totalElements
  }catch(failure){
    if(token===user.token&&request===generation)error.value=failure instanceof Error?failure.message:'产品编码台账读取失败'
  }finally{
    if(token===user.token&&request===generation)loading.value=false
  }
}

function search(){page.value=1;void load()}
function metadataText(value:ProductCodeLedgerRow['metadata']){
  if(typeof value==='string'){
    try{return JSON.stringify(JSON.parse(value),null,2)}catch{return value}
  }
  return JSON.stringify(value||{},null,2)
}
function objectValue(value:unknown):Record<string,unknown>{
  if(typeof value==='string'){
    try{const parsed:unknown=JSON.parse(value);return parsed&&typeof parsed==='object'&&!Array.isArray(parsed)?parsed as Record<string,unknown>:{}}
    catch{return {}}
  }
  return value&&typeof value==='object'&&!Array.isArray(value)?value as Record<string,unknown>:{}
}
function conflictRows(value:ProductCodeLedgerRow['conflictDetails']):Array<{type:string;details?:unknown}>{
  if(typeof value==='string'){
    try{const parsed:unknown=JSON.parse(value);return Array.isArray(parsed)?parsed as Array<{type:string;details?:unknown}>:[]}
    catch{return []}
  }
  return Array.isArray(value)?value as Array<{type:string;details?:unknown}>:[]
}
const conflictLabels:Record<string,string>={
  duplicate_product_specific_code:'PLM 中产品特定码重复',
  product_specific_code_multiple_products:'同一产品特定码对应多个产品',
  product_name_multiple_specific_codes:'同名产品对应多个产品特定码'
}
function historySummary(row:ProductCodeLedgerRow){
  const conflicts=conflictRows(row.conflictDetails).map(item=>conflictLabels[item.type]||item.type.replace(/_/g,' '))
  if(conflicts.length)return [...new Set(conflicts)].join('；')
  if(row.conflicts)return row.conflicts.replace(/_/g,' ')
  const metadata=objectValue(row.metadata)
  const sources=Array.isArray(metadata.historySources)?metadata.historySources:[]
  if(sources.length)return `已导入 ${sources.length} 条历史来源`
  const source=[metadata.sourceTable,metadata.sourceKey].filter(Boolean).join(' · ')
  return source||metadataText(row.metadata)
}
function historyDetails(row:ProductCodeLedgerRow){
  const lines:string[]=[]
  for(const conflict of conflictRows(row.conflictDetails)){
    const label=conflictLabels[conflict.type]||conflict.type.replace(/_/g,' ')
    lines.push(`${label}\n${JSON.stringify(conflict.details??{},null,2)}`)
  }
  if(!lines.length&&row.conflicts)lines.push(row.conflicts.replace(/_/g,' '))
  const metadata=objectValue(row.metadata)
  const sources=Array.isArray(metadata.historySources)?metadata.historySources as Array<Record<string,unknown>>:[]
  for(const source of sources){
    const identity=[source.sourceDatabase,source.sourceTable,source.sourceKey].filter(Boolean).join(' · ')
    const name=source.sourceName?` · ${String(source.sourceName)}`:''
    const code=source.sourceCode?` · 原编码 ${String(source.sourceCode)}`:''
    lines.push(`导入历史：${identity}${name}${code}`)
  }
  if(metadata.sourceTable||metadata.sourceKey){
    lines.push(`历史来源：${[row.sourceSystem,metadata.sourceTable,metadata.sourceKey].filter(Boolean).join(' · ')}`)
  }
  if(metadata.sourceCode)lines.push(`来源原编码：${String(metadata.sourceCode)}`)
  if(!lines.length)lines.push(metadataText(row.metadata))
  return lines.join('\n\n')
}
function stateLabel(state:ProductCodeLedgerRow['state']){
  return ({reserved:'已预留',referenced:'已引用',released:'已释放',proposed:'拟定中',confirmed:'已确认',invalid_held:'失效保留',historical:'历史记录',conflict:'存在冲突'} as const)[state]
}
function stateType(state:ProductCodeLedgerRow['state']){
  return state==='conflict'?'danger':state==='referenced'||state==='confirmed'?'success':state==='released'?'info':state==='historical'?'':'warning'
}

watch(()=>user.token,()=>{rows.value=[];void load()})
onMounted(()=>void load())
</script>

<template>
  <main class="product-code-ledger">
    <header><div><h2>产品特定编码台账</h2><p>产品两位字母码的预留、引用和历史变更记录</p></div><span>共 {{total}} 条</span></header>
    <div class="toolbar"><el-input v-model="keyword" clearable placeholder="搜索产品、编码或来源记录" @keyup.enter="search"/><el-button type="primary" @click="search">查询</el-button></div>
    <el-alert v-if="error" :title="error" type="error" :closable="false" show-icon/>
    <el-table v-loading="loading" :data="rows" height="100%" row-key="rowKey">
      <el-table-column prop="specificCode" label="产品特定码" width="120"/>
      <el-table-column prop="productName" label="产品线" min-width="180"/>
      <el-table-column prop="productCode" label="产品编码" min-width="150"/>
      <el-table-column label="编码前缀" width="150"><template #default="{row}">{{row.nPrefix||'—'}} / {{row.mPrefix||'—'}}</template></el-table-column>
      <el-table-column label="状态" width="110"><template #default="{row}"><el-tag :type="stateType(row.state)">{{stateLabel(row.state)}}</el-tag></template></el-table-column>
      <el-table-column label="引用锁定" width="100"><template #default="{row}">{{row.referenced?'是':'否'}}</template></el-table-column>
      <el-table-column prop="reservedBy" label="预留人" width="130"/>
      <el-table-column label="预留时间" min-width="170"><template #default="{ row }">{{ formatDateTime(row.reservedAt) }}</template></el-table-column>
      <el-table-column label="来源" min-width="180"><template #default="{row}">{{row.sourceSystem}} · {{row.sourceRecordId||'—'}}</template></el-table-column>
      <el-table-column label="冲突与历史" min-width="220"><template #default="{row}"><el-tooltip v-if="row.conflicts||row.conflictDetails||row.metadata" placement="top-start" :content="historyDetails(row)" :raw-content="false"><span class="history" :class="{conflicted:row.state==='conflict'}">{{historySummary(row)||'查看详情'}}</span></el-tooltip><span v-else>—</span></template></el-table-column>
    </el-table>
    <el-pagination v-model:current-page="page" v-model:page-size="size" :page-sizes="[20,50,100,200]" :total="total" layout="total,sizes,prev,pager,next" @current-change="load" @size-change="search"/>
  </main>
</template>

<style scoped>
.product-code-ledger{height:100%;min-height:0;display:flex;flex-direction:column;gap:12px;padding:16px;box-sizing:border-box}
header{display:flex;align-items:center;gap:12px;flex:none}header h2{margin:0;font-size:18px}header p{margin:5px 0 0;color:var(--el-text-color-secondary)}header>span{margin-left:auto;color:var(--el-text-color-secondary)}
.toolbar{display:flex;gap:8px;max-width:560px;flex:none}.toolbar .el-input{flex:1}
.el-table{flex:1;min-height:0}.history{display:block;max-width:320px;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}.history.conflicted{color:var(--el-color-danger)}.el-pagination{justify-content:flex-end;flex:none}
</style>
