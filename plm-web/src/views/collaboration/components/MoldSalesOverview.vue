<script setup lang="ts">
import { t as uiText } from '@/locales'

import {computed,nextTick,onMounted,onBeforeUnmount,ref,watch} from 'vue'
import {useRoute,useRouter} from 'vue-router'
import {ElMessage,ElMessageBox} from 'element-plus'
import {Filter,Search} from '@element-plus/icons-vue'
import {useUserStore} from '@/stores/user'
import * as api from '@/api/modules/moldSales'
import {useCollaborationWorkspace} from '@/stores/collaborationWorkspace'
import {useMoldSalesPreferences,moldSalesProductKey as productKey,type MoldSalesView} from '@/composables/useMoldSalesPreferences'
import MoldSalesMatrix from './MoldSalesMatrix.vue'
import MoldCostEditor from './MoldCostEditor.vue'
import MoldSalesHistoryReview from './MoldSalesHistoryReview.vue'
import { formatDate, formatDateTime } from '@/utils/format'
const props=withDefaults(defineProps<{mode?:'sales'|'production'}>(),{mode:'sales'})
const emit=defineEmits<{maintain:[itemId?:number]}>()
const production=computed(()=>props.mode==='production'),workspace=useCollaborationWorkspace()
const route=useRoute(),router=useRouter(),user=useUserStore()
const data=ref<api.SalesPage>(),matrix=ref<api.MoldSalesMatrixPage>(),keyword=ref(''),filter=ref('all'),brandId=ref<number>(),page=ref(1),size=ref(50),loading=ref(false),recalculating=ref(false),error=ref(''),mobileFiltersExpanded=ref(false)
const salesDateRange=ref<string[]>([]),salesStartDate=computed(()=>salesDateRange.value?.[0]||undefined),salesEndDate=computed(()=>salesDateRange.value?.[1]||undefined)
const preferences=useMoldSalesPreferences(props.mode),presentation=computed(()=>production.value?'detail':preferences.view.value)
const metadata=ref<api.MoldSalesOptions>({products:[],brands:[]}),ready=ref(false),productSearch=ref(''),productsOpen=ref(false)
const options=computed(()=>metadata.value.products),brands=computed(()=>metadata.value.brands)
const defaultKeys=computed(()=>production.value?options.value.map(productKey):(metadata.value.defaultProductKeys??(metadata.value.defaultProductLineIds?options.value.filter(p=>p.productLineId!=null&&metadata.value.defaultProductLineIds!.includes(p.productLineId)).map(productKey):options.value.slice(0,4).map(productKey))))
const selectedKeys=computed(()=>(preferences.savedProductKeys.value??(preferences.savedProductLineIds.value===undefined?defaultKeys.value:options.value.filter(p=>p.productLineId!=null&&preferences.savedProductLineIds.value!.includes(p.productLineId)).map(productKey))).filter(key=>options.value.some(p=>productKey(p)===key)))
const selectedProductScopeChanged=computed(()=>{const selected=[...selectedKeys.value].sort(),defaults=[...defaultKeys.value].sort();return selected.length!==defaults.length||selected.some((key,index)=>key!==defaults[index])})
const selectedProducts=computed(()=>selectedKeys.value.map(key=>options.value.find(p=>productKey(p)===key)!).filter(Boolean))
const selectedIds=computed(()=>selectedProducts.value.flatMap(p=>p.productLineId==null?[]:[p.productLineId]))
const matrixOrder=computed<api.MoldSalesMatrixOrder>(()=>{
 const order=preferences.matrixOrder.value
 if(!order)return {sort:preferences.sort.value,direction:'desc'}
 return !order.productKey||selectedKeys.value.includes(order.productKey)?order:{sort:'phoneCodeDesc',direction:'desc'}
})
const sortKey=computed(()=>presentation.value==='matrix'?(matrixOrder.value.productKey??matrixOrder.value.sort):preferences.sort.value)
const sortDirection=computed(()=>presentation.value==='matrix'?matrixOrder.value.direction:'desc')
const activeMobileFilterCount=computed(()=>Number(sortKey.value!=='phoneCodeDesc'||sortDirection.value==='asc')+Number(brandId.value!=null)+Number(filter.value!=='all')+Number(selectedProductScopeChanged.value)+Number(Boolean(salesStartDate.value||salesEndDate.value)))
const baseSortOptions=computed<{value:api.MoldSalesSort;label:string}[]>(()=>presentation.value==='matrix'
 ? [{value:'phoneCodeDesc',label:uiText('型号编码')},{value:'openedDateDesc',label:uiText('开模日期')},{value:'quantityDesc',label:uiText('已选产品合计')}]
 : [{value:'phoneCodeDesc',label:uiText('型号编码：新到旧')},{value:'openedDateDesc',label:uiText('开模日期：新到旧')},{value:'quantityDesc',label:production.value?uiText('累计产量：多到少'):uiText('累计订单：多到少')}])
function sortLabel(key:string,label:string){
 return presentation.value==='matrix'&&key===sortKey.value?label+(sortDirection.value==='asc'?' ↑':' ↓'):label
}
function chooseSort(key:string,toggle=false){
 const base=baseSortOptions.value.find(option=>option.value===key)
 if(presentation.value!=='matrix'){
  if(base)preferences.chooseSort(base.value)
  return
 }
 if(!base&&!selectedKeys.value.includes(key))return
 const direction=toggle&&key===sortKey.value&&sortDirection.value==='desc'?'asc':'desc'
 preferences.chooseMatrixOrder(base?{sort:base.value,direction}:{sort:'phoneCodeDesc',productKey:key,direction})
}
const filteredProducts=computed(()=>options.value.filter(p=>`${p.productName} ${p.productCode||''} ${p.styleCode||''}`.toLowerCase().includes(productSearch.value.trim().toLowerCase())))
const current=computed(()=>presentation.value==='matrix'?matrix.value:data.value)
const choiceOpen=ref(false),choiceRows=ref<{groupId?:number;sourceGroupKey?:string;applicationId?:number;itemId?:number;productName:string;modelNames:string[];phoneCodes:string[];salesQuantity?:number|null}[]>([])
function chooseProducts(keys:string[]){preferences.chooseProductKeys(keys,options.value.filter(p=>keys.includes(productKey(p))).flatMap(p=>p.productLineId==null?[]:[p.productLineId]))}
function toggleProduct(key:string,checked:boolean){chooseProducts(checked?[...selectedKeys.value,key]:selectedKeys.value.filter(value=>value!==key))}
function chooseView(value:MoldSalesView){preferences.chooseView(value)}
function brandNames(row:api.MoldSalesGroup){return row.brandNames?.join(' / ')||'未登记品牌'}
const detailTarget=ref<number|string>(),job=ref<api.SyncJob>(),detail=ref<api.SalesDetail>(),detailOpen=ref(false),detailPage=ref(1),detailTab=ref('orders'),detailLoading=ref(false),detailError=ref('')
const historyOpen=ref(false),history=ref<Awaited<ReturnType<typeof api.getMoldSalesHistory>>>([]),unmatchedOpen=ref(false),historyClassification=ref<api.HistoryClassification|'all'>('all')
const costOpen=ref(false),costGroupId=ref<number>(),costWritable=ref(false)
const archiveOpen=ref(false),archiveSources=ref<api.SalesArchiveSource[]>([]),archiveHash=ref(''),archiveLoading=ref(false),archiveSaving=ref(false),archiveError=ref(''),archiveUnknown=ref(false)
const archiveSource=computed(()=>archiveSources.value.find(source=>source.sha256===archiveHash.value))
let epoch=0,detailEpoch=0,optionsEpoch=0,archiveEpoch=0,readyAuth='',readyOwner:number|undefined,autoSyncAuth='',autoSyncOwner:number|undefined,timer:ReturnType<typeof setTimeout>|undefined,poll:ReturnType<typeof setTimeout>|undefined,disposed=false
const status=computed(()=>current.value?.status),isRunning=computed(()=>job.value?.status==='running')
const qty=(n:number|null|undefined)=>n==null?'—':new Intl.NumberFormat('zh-CN',{maximumFractionDigits:0}).format(n)
const money=(n:number|null|undefined)=>n==null?'—':new Intl.NumberFormat('zh-CN',{minimumFractionDigits:2,maximumFractionDigits:4}).format(n)
const date=(s:string|null|undefined)=>{
 if(!s)return '尚未更新'
 if(/^\d{4}-\d{2}-\d{2}$/.test(s))return formatDate(s)
 if(/^\d{10,13}$/.test(s))return formatDate(s,'YYYY/M/D')
 const formatted=formatDateTime(s)
 return formatted==='--'?'日期待核对':formatted
}
const canMaintainCost=computed(()=>status.value?.canReadCost===true&&status.value.canWriteCost===true)
const costLabel=(cost:api.MoldCost,row?:api.MoldSalesGroup)=>cost.source==='actual'?'实际成本':row?.sourceOnly?'单套参考':'预算参考'
const sourceBreakdown=(sources:api.SalesSourceBreakdown|undefined)=>sources?`eccount ${qty(sources.eccount)} · crm ${qty(sources.crm)}`:''
const sourceLabel=(order:api.SalesOrder)=>order.source==='eccount'?'数据来自 eccount':'数据来自 crm'
function orderQuantity(order:api.SalesOrder){return order.quantity==null?'数量未填写':`${new Intl.NumberFormat('zh-CN',{maximumFractionDigits:20}).format(order.quantity)}${order.unit?.trim()?' '+order.unit:' · 单位未填写'}`}
function breakEvenIssue(cost:api.MoldCost){
 if(cost.basis?.unknownFields?.some(field=>['referenceSellingPrice','referenceUnitProductionCost'].includes(field)))return '待补参考售价和单件生产成本，暂不计算回本销量'
 if(cost.breakEvenUnits!=null)return ''
 const price=cost.basis?.referenceSellingPrice?.trim(),unitCost=cost.basis?.referenceUnitProductionCost?.trim()
 if(!price||!unitCost||!Number.isFinite(Number(price))||!Number.isFinite(Number(unitCost)))return '待补参考售价和单件生产成本，暂不计算回本销量'
 return Number(price)<=Number(unitCost)?'参考售价未覆盖单件生产成本，暂不计算回本销量':'回本依据待核对'
}
function componentDifference(row:api.MoldSalesGroup){const p=row.production;if(!p)return '';return [['PC',p.pcTotal],['TPU',p.tpuTotal]].filter(([,value])=>value!==p.finishedTotal).map(([label,value])=>`${label} ${qty(value as number|null)}`).join(' · ')}
const canMaintainRowCost=(row:api.MoldSalesGroup)=>canMaintainCost.value&&!row.readonly&&row.groupId!=null&&row.canWriteCost===true&&!row.costConflict
function editCost(row:api.MoldSalesGroup){if(!status.value?.canReadCost||row.readonly||row.groupId==null)return;costWritable.value=canMaintainRowCost(row);costGroupId.value=row.groupId;costOpen.value=true}
async function costSaved(){await load();if(detailOpen.value&&detail.value)await loadDetail()}
const eligibility:Record<string,string>={eligible:'计入销量',not_finished_stage:'半成品／非最终工序，不计入',not_finished_code:'商品编码待核对',cancelled:'已取消，不计入',deleted:'来源已删除，不计入',quantity_review:'数量待核对',missing_quantity:'数量未填写',identity_conflict:'商品身份待核对',unit_review:'单位待核对',company_review:'公司归属待核对',source_conflict:'来源资料待核对',status_review:'正式订单状态待核对',cancellation_review:'备注有取消疑义，待核对',header_record:'订单主表，明细另计',crm_period_reference:'同期 Excel 仅用于核对 CRM',missing_master:'缺少订单主表',outside_period:'不在本次来源日期范围'}
const orderStates:Record<string,string>={closed:'已完成',deal:'生产中',fully_shipped:'全部发货',partial_shipped:'部分发货',cancelled:'已取消',pending:'待审核',confirmed:'已确认',confirmed_deposit_push_production:'定金确认，已下推生产',sales_confirmed_pending_finance:'销售已确认，待财务',production_completed_pending_final_payment:'生产完成，待尾款',pending_shipment:'待发货',partial_arrived:'部分到货',fully_arrived:'全部到货'}
async function load(){
 if(!ready.value||readyAuth!==user.token||readyOwner!==user.profile?.userId)return
 const ticket=++epoch,auth=user.token,isMatrix=presentation.value==='matrix'
 loading.value=true;error.value=''
 const params={page:page.value,size:size.value,keyword:keyword.value.trim(),filter:filter.value,brandId:brandId.value,
  ...(options.value.some(p=>p.productKey)?{productKeys:selectedKeys.value.join(',')}:{productLineIds:selectedIds.value.join(',')}),
  ...(!production.value?{startDate:salesStartDate.value,endDate:salesEndDate.value}:{})}
 try{
  const result=isMatrix
   ? await api.getMoldSalesMatrix({...params,sort:matrixOrder.value.sort,sortDirection:matrixOrder.value.direction,sortProductKey:matrixOrder.value.productKey})
   : await api.getMoldSales({...params,sort:preferences.sort.value,itemId:Number(route.query.itemId)||undefined,...(production.value?{view:'production'}:{})})
  if(ticket!==epoch||auth!==user.token||readyOwner!==user.profile?.userId)return
  if(isMatrix)matrix.value=result as api.MoldSalesMatrixPage
  else data.value=result as api.SalesPage
  job.value=result.status.job;if(job.value?.status==='running')schedulePoll()
 }catch(e){
  if(ticket===epoch&&auth===user.token&&readyOwner===user.profile?.userId){
   if(isMatrix)matrix.value=undefined
   error.value=e instanceof Error?e.message:'读取失败，请重试'
  }
 }finally{if(ticket===epoch)loading.value=false}
}
async function refresh(){
 const ticket=++optionsEpoch,auth=user.token,owner=user.profile?.userId
 ready.value=false;loading.value=true
 try{
  const value=await api.getMoldSalesOptions()
  if(ticket!==optionsEpoch||auth!==user.token||owner!==user.profile?.userId)return
  metadata.value=value
  if(preferences.savedProductKeys.value===undefined&&preferences.savedProductLineIds.value===undefined)chooseProducts(defaultKeys.value)
  if(brandId.value&&!value.brands.some(b=>b.brandId===Number(brandId.value)))brandId.value=undefined
  // Let changed selections reset the page while the option refresh still owns the request.
  await nextTick()
  if(ticket!==optionsEpoch||auth!==user.token||owner!==user.profile?.userId)return
  readyAuth=auth;readyOwner=owner;ready.value=true
  await load()
  await autoSyncIfDue()
 }catch(e){
  if(ticket===optionsEpoch&&auth===user.token&&owner===user.profile?.userId){
   error.value=e instanceof Error?e.message:'产品与品牌读取失败，请重试';loading.value=false
  }
 }
}
async function autoSyncIfDue(){
 if(!production.value||!status.value?.canSync)return
 const auth=user.token,owner=user.profile?.userId
 if(autoSyncAuth===auth&&autoSyncOwner===owner)return
 autoSyncAuth=auth;autoSyncOwner=owner
 try{
  const next=await api.syncMoldSalesIfDue()
  if(disposed||auth!==user.token||owner!==user.profile?.userId)return
  if(next.status==='running'){job.value=next;schedulePoll()}
  else if(next.status==='skipped'&&next.message?.includes('未成功'))error.value=next.message
 }catch(e){
  if(!disposed&&auth===user.token&&owner===user.profile?.userId)error.value=e instanceof Error?`自动更新 CRM 订单失败，仍显示上次数据。${e.message}`:'自动更新 CRM 订单失败，仍显示上次数据。可手动更新。'
 }
}
async function refreshStatistics(){
 if(recalculating.value||isRunning.value)return
 const auth=user.token;recalculating.value=true;error.value=''
 try{if(status.value?.canRecalculate)await api.recalculateMoldSales();if(auth===user.token)await refresh()}
 catch(e){if(auth===user.token)error.value=e instanceof Error?e.message:'刷新统计失败，请重试'}
 finally{if(auth===user.token)recalculating.value=false}
}
function reset(){page.value=1;void load()}
watch(keyword,()=>{clearTimeout(timer);timer=setTimeout(reset,300)})
watch(salesDateRange,()=>{reset();if(detailOpen.value)void loadDetail()})
watch(()=>workspace.revision,()=>{void refresh();if(detailOpen.value&&detail.value)void loadDetail()});
watch([filter,brandId,size,presentation,sortKey,sortDirection,()=>selectedKeys.value.join(','),()=>route.query.itemId],reset)
function openGroup(target:number|string,tab='orders'){detailTarget.value=target;detail.value=undefined;detailOpen.value=true;detailPage.value=1;detailTab.value=tab;return loadDetail(target)}
function matrixChoices(cell:api.MoldSalesMatrixCell,row:api.MoldSalesMatrixRow){
 const productName=options.value.find(p=>productKey(p)===productKey(cell))?.productName||'产品'
 const keys=cell.sourceGroupKeys?.length?cell.sourceGroupKeys:cell.groupIds.map(id=>`item:${id}`)
 return keys.map(key=>{const group=cell.groups?.find(g=>g.sourceGroupKey===key||g.groupId!=null&&key===`item:${g.groupId}`);const groupId=group?.groupId??(cell.sourceGroupKeys?.length?undefined:cell.groupIds.find(id=>key===`item:${id}`));return {sourceGroupKey:key,groupId:groupId??undefined,productName,modelNames:group?.modelNames||row.modelNames,phoneCodes:group?.phoneCodes||row.phoneCodes,salesQuantity:group?.salesQuantity}})
}
function openMatrix(cell:api.MoldSalesMatrixCell,row:api.MoldSalesMatrixRow){
 const groups=matrixChoices(cell,row)
 if(groups.length===1&&!cell.applicationIds.length){chooseEvidence(groups[0]!);return}
 if(!groups.length&&cell.applicationIds.length===1){void router.push({path:'/mold-applications',query:{applicationId:String(cell.applicationIds[0])}});return}
 if(!groups.length&&!cell.applicationIds.length&&cell.itemIds?.length){
  if(cell.itemIds.length===1){moldItem(cell.itemIds[0]!);return}
  choiceRows.value=cell.itemIds.map(itemId=>({itemId,productName:options.value.find(p=>productKey(p)===productKey(cell))?.productName||'产品',modelNames:row.modelNames,phoneCodes:row.phoneCodes}));choiceOpen.value=true;return
 }
 const productName=options.value.find(p=>productKey(p)===productKey(cell))?.productName||'产品'
 choiceRows.value=[...groups,...cell.applicationIds.map(applicationId=>({applicationId,productName,modelNames:row.modelNames,phoneCodes:row.phoneCodes}))];choiceOpen.value=true
}
function openMatrixTotal(row:api.MoldSalesMatrixRow){const cells=row.cells.filter(c=>c.groupIds.length||c.sourceGroupKeys?.length);if(cells.length===1){openMatrix(cells[0]!,row);return}choiceRows.value=cells.flatMap(cell=>matrixChoices(cell,row));choiceOpen.value=true}
function chooseEvidence(value:typeof choiceRows.value[number]){choiceOpen.value=false;if(value.groupId!=null)void openGroup(value.groupId);else if(value.sourceGroupKey)void openGroup(value.sourceGroupKey);else if(value.applicationId)void router.push({path:'/mold-applications',query:{applicationId:String(value.applicationId)}});else if(value.itemId)moldItem(value.itemId)}
async function pollJob(){const auth=user.token;try{const r=await api.getMoldSalesJob();if(disposed||auth!==user.token)return;job.value=r;if(r.status==='running')schedulePoll();else if(r.status==='completed'){workspace.changed();ElMessage.success(r.kind==='archive'?uiText('历史订单已导入'):r.kind==='historyReview'?uiText('历史分类和型号对照已保存'):uiText('CRM 订单已更新'))}else if(r.status==='failed')error.value=r.message||'更新失败，原数据保留'}catch(e){if(auth===user.token)error.value=e instanceof Error?e.message:'读取更新进度失败，请刷新'}}
function schedulePoll(){clearTimeout(poll);poll=setTimeout(()=>void pollJob(),2500)}
async function sync(){const auth=user.token;try{await ElMessageBox.confirm(uiText('只读更新 CRM 销售订单，取消订单将从有效销量中排除。原有生产数量和模具资料保留。'),uiText('更新 CRM 订单'),{confirmButtonText:uiText('开始更新'),cancelButtonText:uiText('取消')});if(auth!==user.token)return;job.value=await api.syncMoldSales();schedulePoll()}catch(e){if(auth===user.token&&e!=='cancel'&&e!=='close')error.value=e instanceof Error?e.message:'更新未开始'}}
async function open(row:api.MoldSalesGroup,tab='orders'){const target=row.groupId??row.sourceGroupKey;if(target!=null)await openGroup(target,tab)}
async function loadDetail(id=detailTarget.value){
 if(id==null||!detailOpen.value)return
 const ticket=++detailEpoch,auth=user.token;detailLoading.value=true;detailError.value=''
 try{const dates=production.value?{}:{startDate:salesStartDate.value,endDate:salesEndDate.value};const hasDate=Boolean(dates.startDate||dates.endDate);const next=await (typeof id==='string'?hasDate?api.getMoldSalesSourceDetail(id,detailPage.value,props.mode,dates):api.getMoldSalesSourceDetail(id,detailPage.value,props.mode):production.value?api.getMoldSalesDetail(id,detailPage.value,'production'):hasDate?api.getMoldSalesDetail(id,detailPage.value,'sales',dates):api.getMoldSalesDetail(id,detailPage.value));if(ticket===detailEpoch&&auth===user.token)detail.value=next}
 catch(e){if(ticket===detailEpoch&&auth===user.token){const code=(e as {code?:string})?.code;detailError.value=code==='ECONNABORTED'||code==='ETIMEDOUT'||e instanceof Error&&/^timeout of \d+ms exceeded$/i.test(e.message)?'明细读取超时，请重试':'明细读取失败，请重试'}}
 finally{if(ticket===detailEpoch)detailLoading.value=false}
}
watch(detailOpen,opened=>{if(!opened){++detailEpoch;detail.value=undefined;detailTarget.value=undefined;detailLoading.value=false;detailError.value=''}},{flush:'sync'})
async function openHistory(){const auth=user.token;try{const next=await api.getMoldSalesHistory();if(auth===user.token){history.value=next;historyOpen.value=true}}catch(e){error.value=e instanceof Error?e.message:'读取历史失败'}}
function openUnmatched(classification:api.HistoryClassification|'all'='all'){historyClassification.value=classification;unmatchedOpen.value=true}
function refreshOnEntry(){autoSyncAuth='';autoSyncOwner=undefined;void refresh()}
async function loadArchiveSources(){
 const ticket=++archiveEpoch,auth=user.token;archiveLoading.value=true;archiveError.value=''
 try{const sources=await api.getSalesArchiveSources();if(disposed||ticket!==archiveEpoch||auth!==user.token||!archiveOpen.value)return;archiveSources.value=sources;if(!sources.some(source=>source.sha256===archiveHash.value))archiveHash.value=(sources.find(source=>source.prepared&&!source.imported)||sources[0])?.sha256||''}
 catch(e){if(ticket===archiveEpoch&&auth===user.token)archiveError.value=e instanceof Error?e.message:'历史资料读取失败，请重试'}
 finally{if(ticket===archiveEpoch)archiveLoading.value=false}
}
function openArchiveImport(){if(isRunning.value)return;archiveOpen.value=true;archiveUnknown.value=false;archiveSources.value=[];archiveHash.value='';void loadArchiveSources()}
async function checkArchiveState(){
 const auth=user.token;await Promise.all([loadArchiveSources(),refresh()]);if(disposed||auth!==user.token)return
 if(archiveSource.value?.imported||job.value?.status==='running'||job.value?.status==='failed')archiveUnknown.value=false
}
async function importArchive(){
 const source=archiveSource.value;if(!source||!source.prepared||source.imported||archiveLoading.value||archiveSaving.value||archiveUnknown.value||isRunning.value)return
 const auth=user.token,ticket=++archiveEpoch;archiveSaving.value=true;archiveError.value=''
 try{const result=await api.importSalesArchive({file:source.file,sha256:source.sha256});if(disposed||ticket!==archiveEpoch||auth!==user.token)return;job.value=result;archiveOpen.value=false;if(result.status==='running')schedulePoll();else if(result.status==='completed'){workspace.changed();ElMessage.success(uiText('历史订单已导入'))}else if(result.status==='failed')error.value=result.message||'历史订单未导入，原资料保留'}
 catch(e){if(ticket===archiveEpoch&&auth===user.token){archiveUnknown.value=true;archiveError.value=`${e instanceof Error?e.message:'导入请求未确认'}。请刷新状态核对，暂不重复提交。`}}
 finally{if(ticket===archiveEpoch)archiveSaving.value=false}
}
function maintain(id?:number){detailOpen.value=false;emit('maintain',id)}
function moldItem(itemId:number){void router.push({path:'/molds',query:{itemId}})}
function mold(row:api.MoldSalesGroup){if(!row.readonly&&row.groupId!=null)moldItem(row.groupId)}
watch(()=>user.token,()=>{++epoch;++detailEpoch;++optionsEpoch;++archiveEpoch;clearTimeout(poll);clearTimeout(timer);ready.value=false;data.value=undefined;matrix.value=undefined;metadata.value={products:[],brands:[]};detail.value=undefined;detailTarget.value=undefined;detailOpen.value=false;history.value=[];historyOpen.value=false;unmatchedOpen.value=false;choiceRows.value=[];choiceOpen.value=false;productsOpen.value=false;brandId.value=undefined;job.value=undefined;recalculating.value=false;error.value='';loading.value=false;detailLoading.value=false;costOpen.value=false;costGroupId.value=undefined;archiveOpen.value=false;archiveSources.value=[];archiveHash.value='';archiveError.value='';archiveUnknown.value=false;archiveLoading.value=false;archiveSaving.value=false})
watch(()=>user.profile?.userId,(next,previous)=>{if(next&&next!==previous&&user.token)void refresh()})
defineExpose({refresh,refreshOnEntry})
onMounted(()=>void refresh())
onBeforeUnmount(()=>{disposed=true;++epoch;++detailEpoch;++optionsEpoch;++archiveEpoch;clearTimeout(timer);clearTimeout(poll)})
</script>
<template>
 <section class="mold-sales">
  <header class="sales-titlebar"><h2>{{production?uiText('累计产量'):uiText('模具销量与成本')}}</h2><div v-if="!production" class="view-switch" role="tablist" :aria-label='uiText("销量展示视图")'><button :class="{selected:presentation==='detail'}" role="tab" :aria-selected="presentation==='detail'" @click="chooseView('detail')">{{ uiText("产品明细") }}</button><button :class="{selected:presentation==='matrix'}" role="tab" :aria-selected="presentation==='matrix'" @click="chooseView('matrix')">{{ uiText("型号总览") }}</button></div><div class="tools"><slot name="tools"/><span class="source-date">{{ uiText("CRM 更新：") }}{{date(status?.capturedAt)}}</span><el-button size="small" :loading="recalculating" :disabled="isRunning" @click="refreshStatistics">{{ uiText("刷新统计") }}</el-button><el-button v-if="!production&&(status?.canImportArchive??status?.canSync)" size="small" :disabled="isRunning" @click="openArchiveImport">{{ uiText("导入历史订单") }}</el-button><el-button v-if="status?.canSync" size="small" type="primary" :loading="isRunning" @click="sync">{{ uiText("更新 CRM 订单") }}</el-button><el-button v-if="!production&&status?.canSync&&status.canReadCost" size="small" text @click="openHistory">{{ uiText("取数与成本历史") }}</el-button><el-popover placement="bottom-end" :width="340" trigger="click"><template #reference><el-button size="small" text :aria-label='uiText("销量及资料说明")'>{{ uiText("资料说明") }}</el-button></template><p class="notice">{{ uiText("销量及订单累计依据不代表模具实物或手机适配已经确认。") }}</p><p class="notice">{{ uiText("历史型号、适配等资料缺项不在每个单元格重复显示。点击数量或模具资料可查看原始依据，也可按“型号关联待核对”单独筛选。") }}</p><p v-if="current?.ignoredQuantity" class="notice">{{ uiText("另有 ") }}{{qty(current.ignoredQuantity)}}{{ uiText(" 件历史订单在下单系统未找到对应款式／机型，本次暂不处理，原订单保留。") }}</p></el-popover></div></header>
  <div class="filters" :class="{'mobile-filters-open':mobileFiltersExpanded}">
   <el-input v-model="keyword" :aria-label="production?uiText('搜索累计产量'):uiText('搜索模具销量')" size="small" clearable :placeholder='uiText("搜索品牌、产品、手机型号或编码")'/>
   <el-button class="mobile-filter-search" type="primary" :icon="Search" :aria-label='uiText("查询")' :title='uiText("查询")' @click="reset"/>
   <el-button class="mobile-filter-toggle" :type="mobileFiltersExpanded||activeMobileFilterCount?'primary':'default'" :icon="Filter" :aria-label='uiText("更多筛选")' :title='uiText("更多筛选")' :aria-expanded="mobileFiltersExpanded" @click="mobileFiltersExpanded=!mobileFiltersExpanded"><span v-if="activeMobileFilterCount" class="mobile-filter-count">{{activeMobileFilterCount}}</span></el-button>
   <div class="filters__advanced">
    <el-date-picker v-if="!production" v-model="salesDateRange" type="daterange" value-format="YYYY-MM-DD" :range-separator='uiText("至")' :start-placeholder='uiText("开始日期")' :end-placeholder='uiText("结束日期")' :aria-label='uiText("销量订单日期范围")' size="small" clearable unlink-panels/>
   <el-select :model-value="sortKey" :aria-label='uiText("排序方式")' size="small" @update:model-value="chooseSort">
    <el-option v-for="option in baseSortOptions" :key="option.value" :value="option.value" :label="sortLabel(option.value,option.label)"/>
    <el-option v-for="product in presentation==='matrix'?selectedProducts:[]" :key="productKey(product)" :value="productKey(product)" :label="sortLabel(productKey(product),product.productName)"/>
   </el-select>
   <el-select v-model="brandId" :aria-label='uiText("品牌筛选")' size="small" clearable :placeholder='uiText("全部品牌")'><el-option v-for="b in brands" :key="b.brandId" :value="b.brandId" :label="b.brandName"/></el-select>
   <el-popover v-model:visible="productsOpen" placement="bottom-start" :width="330" trigger="click" @show="refresh"><template #reference><el-button class="product-picker" size="small">{{presentation==='matrix'?uiText('产品列'):uiText('产品筛选')}}{{ uiText(" · 已选 ") }}{{selectedKeys.length}} <span aria-hidden="true">⌄</span></el-button></template><div class="product-choices"><strong>{{ uiText("产品与历史分类") }}</strong><el-input v-model="productSearch" size="small" clearable :placeholder='uiText("搜索产品名称或编码")' :aria-label='uiText("搜索产品列")'/><div class="choice-tools"><el-button size="small" link type="primary" @click="chooseProducts(defaultKeys)">{{ uiText("常用") }}</el-button><el-button size="small" link type="primary" @click="chooseProducts(options.map(productKey))">{{ uiText("全选") }}</el-button><el-button size="small" link @click="chooseProducts([])">{{ uiText("清空") }}</el-button></div><div class="product-options"><label v-for="p in filteredProducts" :key="productKey(p)"><input type="checkbox" :checked="selectedKeys.includes(productKey(p))" @change="toggleProduct(productKey(p),($event.target as HTMLInputElement).checked)"/><span>{{p.productName}}<small v-if="p.productCode||p.styleCode">{{p.productCode||p.styleCode}}</small></span><small v-if="p.historical" class="draft-label">{{ uiText("历史分类") }}</small><small v-else-if="p.status==='draft'||p.masterDataStatus==='draft'" class="draft-label">{{ uiText("草稿") }}</small></label><p v-if="!filteredProducts.length" class="notice">{{ uiText("暂无符合条件的产品或分类") }}</p></div><p class="notice">{{ uiText("新增产品会进入此清单，已保存的选择保持不变。") }}</p><p v-if="!preferences.storageAvailable.value" class="notice">{{ uiText("浏览器未能保存偏好，本次选择仍有效。") }}</p></div></el-popover>
   <el-select v-model="filter" :aria-label="production?uiText('产量筛选'):uiText('销量筛选')" size="small"><el-option value="all" :label='uiText("全部模具组")'/><template v-if="production"><el-option value="withProduction" :label='uiText("有产量依据")'/><el-option value="missingProduction" :label='uiText("待核对产量")'/></template><template v-else><el-option value="withSales" :label='uiText("有销量")'/><el-option value="missingCost" :label='uiText("成本待补")'/></template><el-option value="unmapped" :label='uiText("型号关联待核对")'/></el-select>
   </div>
   <span class="totals">{{ uiText("当前筛选 ") }}{{qty(current?.totalElements)}} {{presentation==='matrix'?uiText('款型号'):uiText('组')}} · {{production?uiText('有效订单'):uiText('已选产品销量')}} {{qty(production?current?.totalOrderQuantity:current?.totalSalesQuantity)}}{{ uiText(" 件") }}</span>
  </div>
  <p v-if="presentation!=='matrix'||status?.archive&&!status.archive.imported" class="source-scope"><template v-if="presentation!=='matrix'">{{ uiText("2025年前：数据来自 eccount；2025年起：数据来自 crm。三家公司按订单量合计。") }}</template><span v-if="status?.archive&&!status.archive.imported">{{ uiText("历史订单尚未导入。") }}</span></p>
  <p v-if="!production&&(salesStartDate||salesEndDate)" class="source-scope">{{ uiText("销量与订单明细按所选业务日期筛选；模具成本、每件分摊和回本销量仍按全周期销量计算。") }}</p>
  <el-alert v-if="error" :title="error" type="error" :closable="false"><el-button text @click="refresh">{{ uiText("重试") }}</el-button></el-alert>
  <p v-if="isRunning" class="notice" role="status">{{job?.message||uiText('正在只读更新 CRM 订单，完成前仍显示上次成功数据。')}}</p>
  <div v-if="status?.canReadHistoryReview" class="reconciliation-notices"><p class="notice"><el-button link type="primary" @click="openUnmatched()">{{ uiText("历史资料") }}</el-button><el-button v-if="status.historyReview?.applied" link type="primary" @click="openUnmatched('pending')">{{ uiText("当前待补 ") }}{{qty(Number(status.historyReview.summary?.categories.pending.quantity||0))}}{{ uiText(" 件") }}</el-button><span v-else-if="current?.unassignedQuantity"> · {{qty(current.unassignedQuantity)}}{{ uiText(" 件待核对，原单原码保留") }}</span></p></div>
  <MoldSalesMatrix v-if="presentation==='matrix'" :data="matrix" :products="selectedProducts" :sort-key="sortKey" :sort-direction="sortDirection" :aria-busy="loading" v-loading="loading" @sort="chooseSort($event,true)" @open="openMatrix" @total="openMatrixTotal"/>
  <div v-else class="sales-list" role="table" :aria-label="production?uiText('模具累计产量列表'):uiText('模具销量与成本列表')" v-loading="loading">
   <div class="sales-row column-head" :class="{'without-cost':production||!status?.canReadCost}" role="row"><span>{{ uiText("品牌") }}</span><span>{{ uiText("产品") }}</span><span>{{ uiText("手机型号 / 编码") }}</span><span>{{ uiText("开模日期") }}</span><span>{{production?uiText('累计产量'):uiText('有效订单件数')}}</span><template v-if="!production&&status?.canReadCost"><span>{{ uiText("模具成本") }}</span><span>{{ uiText("每件分摊") }}</span><span>{{ uiText("参考回本销量") }}</span></template><span>{{ uiText("操作") }}</span></div>
   <div class="sales-body">
    <article v-for="r in data?.content" :key="r.sourceGroupKey||r.groupId!" class="sales-row" :class="{'without-cost':production||!status?.canReadCost}" role="row">
     <div class="brand-identity" role="cell"><small class="narrow-label">{{ uiText("品牌") }}</small>{{brandNames(r)}}</div>
     <div class="product-identity" role="cell"><small class="narrow-label">{{ uiText("产品") }}</small><strong>{{r.productName||r.styleName}}</strong></div>
     <div class="identity" role="cell"><small class="narrow-label">{{ uiText("手机型号") }}</small><button @click="open(r)"><span>{{r.modelNames.join(' / ')||uiText('未登记型号')}}</span></button><small v-if="r.phoneCodes.length">{{ uiText("编码 ") }}{{r.phoneCodes.join(' / ')}}</small><small v-if="r.coverageLabel&&!['historical','needs_review'].includes(r.coverageState||'')" class="coverage-label">{{uiText(String((r.coverageLabel) ?? ''))}}</small></div>
     <div role="cell" class="opening-date"><small class="narrow-label">{{ uiText("开模日期") }}</small><span :title="r.openedDateSource==='first_order'?uiText('按首笔有效订单日期补充'):undefined">{{r.openedDate||'—'}}</span></div>
     <div role="cell" class="metric"><small class="narrow-label">{{production?uiText('累计产量'):uiText('有效订单')}}</small><button class="quantity-link" @click="open(r)">{{qty(production?r.production?.finishedTotal:r.salesQuantity)}}<small>{{ uiText("件") }}</small></button><small v-if="r.sourceBreakdown" class="source-breakdown">{{sourceBreakdown(r.sourceBreakdown)}}</small><small v-if="production&&componentDifference(r)" class="component-difference">{{ uiText("部件差异：") }}{{componentDifference(r)}}</small></div>
     <template v-if="!production&&status?.canReadCost"><div role="cell" class="metric"><small class="narrow-label">{{ uiText("模具成本") }}</small><strong v-if="r.costConflict">{{ uiText("成本归属待核对") }}</strong><template v-else><strong>{{r.cost?'¥'+money(r.cost.totalCost):r.sourceOnly?'—':uiText('成本待补')}}</strong><small v-if="r.cost">{{costLabel(r.cost,r)}}<template v-if="r.cost.source!=='actual'&&!r.sourceOnly"> · {{r.cost.costSets}}{{ uiText(" 套") }}</template></small></template></div><div role="cell" class="metric"><small class="narrow-label">{{ uiText("每件分摊") }}</small><strong>{{!r.costConflict&&r.cost?.perUnitCost!=null?'¥'+money(r.cost.perUnitCost):'—'}}</strong><small v-if="r.salesQuantity===0">{{ uiText("暂无有效销量") }}</small></div><div role="cell" class="metric"><small class="narrow-label">{{ uiText("参考回本销量") }}</small><span>{{!r.costConflict&&r.cost?.breakEvenUnits!=null?qty(r.cost.breakEvenUnits)+uiText(' 件'):'—'}}</span><small v-if="!r.costConflict&&r.cost?.remainingUnits!=null">{{r.cost.remainingUnits>0?uiText('还差 ')+qty(r.cost.remainingUnits)+uiText(' 件'):uiText('已达到参考销量')}}</small></div></template>
     <div role="cell" class="row-tools"><el-button size="small" link type="primary" @click="open(r)">{{production?uiText('产量依据'):uiText('查看明细')}}</el-button><el-button v-if="production&&!r.readonly&&r.groupId!=null" size="small" link @click="maintain(r.groupId)">{{ uiText("补录／更正") }}</el-button><template v-else><el-button v-if="canMaintainRowCost(r)" size="small" link type="primary" @click="editCost(r)">{{ uiText("维护成本") }}</el-button><el-button v-if="!r.readonly&&r.groupId!=null" size="small" link @click="mold(r)">{{ uiText("模具资料") }}</el-button></template></div>
    </article>
    <el-empty v-if="data&&!data.content.length" :description="status?.connected?uiText('当前条件下暂无模具'):uiText('尚未拉取 CRM 订单，点击上方更新后查看')"/>
   </div>
  </div>
  <footer><small>{{status?.periodStart||'2025-01-01'}}{{ uiText(" 至 ") }}{{status?.periodEnd||uiText('今天')}}<template v-if="presentation!=='matrix'">，{{production?uiText('列表显示成品累计，部件差异另示。以已计入的订单件数为累计依据，交付与否不影响计入；与已有人工累计分别取较大值，共模归并、不重复相加。'):uiText('按已计入的手机壳订单量分摊；待核对原行另存，不当作确定销量。实际成本优先，否则仅作预算参考；共模机型合并，整套成本不重复计算。')}}</template></small><el-pagination v-model:current-page="page" v-model:page-size="size" :total="current?.totalElements||0" :pager-count="5" size="small" layout="prev,pager,next" @current-change="load"/></footer>
  <el-drawer v-model="choiceOpen" :title='uiText("选择查看依据")' size="min(620px,96vw)"><p class="notice">{{ uiText("同一型号下有多份档案，分别查看原订单及成本。") }}</p><button v-for="value in choiceRows" :key="value.sourceGroupKey||(value.groupId?`g${value.groupId}`:value.applicationId?`a${value.applicationId}`:`m${value.itemId}`)" class="evidence-choice" @click="chooseEvidence(value)"><strong>{{value.productName}}</strong><span>{{value.modelNames.join(' / ')}}</span><small>{{ uiText("编码 ") }}{{value.phoneCodes.join(' / ')||uiText('待核对')}} · {{value.groupId?uiText('档案 ')+value.groupId:value.sourceGroupKey?uiText('历史订单'):value.applicationId?uiText('申请 ')+value.applicationId:uiText('模具档案 ')+value.itemId}}<template v-if="value.salesQuantity!=null"> · {{qty(value.salesQuantity)}}{{ uiText(" 件") }}</template></small></button></el-drawer>
  <el-drawer v-model="detailOpen" class="sales-detail" :title="production?uiText('累计产量与订单依据'):uiText('模具销量与成本明细')" size="min(1080px,96vw)" :destroy-on-close="true">
   <div v-loading="detailLoading" :element-loading-text="uiText('加载中')" class="detail-content"><el-alert v-if="detailError" :title="uiText(detailError)" type="error" :closable="false"><el-button text @click="loadDetail()">{{ uiText("重试") }}</el-button></el-alert><template v-else-if="detail">
     <p class="opening-date detail-opening-date">{{ uiText("开模日期") }}：{{detail.group.openedDate||'—'}}<small v-if="detail.group.openedDateSource==='first_order'">{{ uiText("按首笔有效订单日期补充") }}</small></p><h3>{{detail.group.productName||detail.group.styleName}} · {{detail.group.modelNames.join(' / ')}}</h3>
    <div class="detail-summary"><span v-if="production">{{ uiText("有效订单 ") }}{{qty(detail.group.production?.orderQuantity)}}{{ uiText(" 件 · PC ") }}{{qty(detail.group.production?.pcTotal)}} · TPU {{qty(detail.group.production?.tpuTotal)}}{{ uiText(" · 成品 ") }}{{qty(detail.group.production?.finishedTotal)}}</span><span v-else>{{ uiText("有效销量 ") }}{{qty(detail.group.salesQuantity)}}{{ uiText(" 件") }}</span><span v-if="!production&&status?.canReadCost&&detail.group.cost&&!detail.group.costConflict">{{costLabel(detail.group.cost,detail.group)}} ¥{{money(detail.group.cost.totalCost)}}{{ uiText(" · 每件分摊 ¥") }}{{money(detail.group.cost.perUnitCost)}}</span><el-button v-if="!production&&canMaintainRowCost(detail.group)" size="small" @click="editCost(detail.group)">{{ uiText("维护成本") }}</el-button><el-button v-if="!detail.group.readonly&&detail.group.groupId!=null" size="small" @click="mold(detail.group)">{{ uiText("核对模具与共模机型") }}</el-button></div>
     <p v-if="!production&&(salesStartDate||salesEndDate)&&detail.group.fullCycleSalesQuantity!=null" class="notice">{{ uiText("筛选期间销量 ") }}{{qty(detail.group.salesQuantity)}}{{ uiText(" 件；成本金额、每件分摊和回本销量按全周期销量 ") }}{{qty(detail.group.fullCycleSalesQuantity)}}{{ uiText(" 件计算。") }}</p>
    <p v-if="detail.group.sourceOnly" class="notice source-only-note">{{ uiText("历史订单只读 · 实物套数待核") }}</p><p v-if="detail.group.sourceBreakdown" class="notice detail-sources">{{sourceBreakdown(detail.group.sourceBreakdown)}}{{ uiText("；三家公司按订单量合计，不代表集团对外唯一实销。") }}</p>
    <p class="notice">{{ uiText("手机型号编码：") }}{{detail.group.phoneCodes.join(' / ')||uiText('待核对')}}</p>
    <p v-if="detail.group.coverageLabel||detail.group.unmapped" class="notice coverage-evidence"><span v-if="detail.group.coverageLabel">{{uiText(String((detail.group.coverageLabel) ?? ''))}}</span><span v-if="detail.group.unmapped">{{detail.group.sourceOnly?uiText(' · 原型号保留，适配关系待核对。'):uiText(' · 型号关联资料未齐，请在模具资料中补充真实适用手机。')}}</span></p>
    <p v-for="a in detail.group.salesAliases" :key="a.phoneCode" class="notice alias-evidence">{{ uiText("历史编码 ") }}{{a.phoneCode}}{{ uiText(" 已关联本档案：") }}{{a.reason}}{{ uiText("。订单原名称及编码保留。") }}</p>
    <el-tabs v-model="detailTab"><el-tab-pane :label="production?uiText('订单依据'):uiText('订单明细')" name="orders"/><el-tab-pane v-if="production||status?.canReadCost" :label="production?uiText('产量依据'):uiText('成本依据')" name="cost"/></el-tabs>
    <template v-if="detailTab==='orders'">
     <p class="notice">{{production?uiText('已登记且可核实的订单计入，不以发货、到货或完成状态为门槛。同一共模组的机型和颜色合计一次；取消、删除和待核对明细不计入。'):uiText('每行保留原订单。2025年前取 eccount，2025年起取 crm；同期 Excel 仅核对，不重复叠加。多个颜色合计到同一模具组；多个实物套的销量不做无依据拆分。')}}</p>
     <div class="phone-breakdown"><span v-for="p in detail.phoneSales" :key="p.phoneCode">{{p.modelName}}（{{p.targetPhoneCode||p.phoneCode}}）：{{qty(p.quantity)}}{{ uiText(" 件") }}<small v-if="p.historicalAlias">{{ uiText("原编码 ") }}{{p.phoneCode}}{{ uiText(" · 原名 ") }}{{p.originalModelName||uiText('未填写')}}<template v-if="p.associationReason"> · {{p.associationReason}}</template></small></span></div>
     <div class="order-list"><article v-for="o in detail.orders" :key="o.sourceId" class="order-row"><div><strong>{{o.orderNo||uiText('原单未填外部单号')}}</strong><small>{{o.businessDate||o.date||(o.orderDate?date(o.orderDate):uiText('原订单未填日期'))}}</small><small>{{orderStates[o.orderStatus]||o.orderStatus||uiText('原单未填状态')}}</small><small class="order-source">{{uiText(String((sourceLabel(o)) ?? ''))}}<template v-if="o.company"> · {{o.company}}</template></small></div><div>{{o.name}}<small v-if="o.originalProductName">{{ uiText("原商品：") }}{{o.originalProductName}}</small><small>{{o.specification}}</small><small>{{o.itemCode}}</small><small v-if="o.sourceFile" class="order-location">{{ uiText("原件：") }}{{o.sourceFile}}<template v-if="o.sourceSheet"> · {{o.sourceSheet}}</template><template v-if="o.sourceRow!=null">{{ uiText(" · 第 ") }}{{o.sourceRow}}{{ uiText(" 行") }}</template></small></div><div><strong>{{orderQuantity(o)}}</strong><small :class="{'excluded':o.eligibility!=='eligible'}">{{production&&o.eligibility==='eligible'?uiText('计入累计依据'):eligibility[o.eligibility]||uiText('原单待核对')}}</small></div></article></div>
     <el-pagination v-model:current-page="detailPage" :page-size="20" :total="detail.totalElements" :pager-count="5" size="small" layout="total,prev,pager,next" @current-change="loadDetail()"/>
    </template>
    <template v-else-if="detailTab==='cost'">
     <template v-if="production">
      <p class="notice">{{ uiText("按 ") }}{{status?.periodStart}}{{ uiText(" 至 ") }}{{status?.periodEnd}}{{ uiText(" 的已计入订单件数作为累计依据，不按交付进度筛选。人工原值保留，每一项累计分别取已有记录与订单数量的较大值；同一共模组多条旧档案的累计也取较大值。") }}</p>
      <p v-if="detail.group.delivery" class="notice">{{ uiText("未交付订单 ") }}{{qty(detail.group.delivery.pendingQuantity)}}{{ uiText(" 件；部分交付订单涉及 ") }}{{qty(detail.group.delivery.partialOrderQuantity)}}{{ uiText(" 件。两项均已包含在订单累计依据内；部分交付不推算未交件数。") }}</p>
      <dl class="production-breakdown"><dt>{{ uiText("项目") }}</dt><dt>{{ uiText("已有人工累计") }}</dt><dt>{{ uiText("销售订单依据") }}</dt><dt>{{ uiText("本页累计") }}</dt><template v-for="[key,manual,label] in [['pcTotal','manualPcTotal','PC 半成品'],['tpuTotal','manualTpuTotal','TPU 半成品'],['finishedTotal','manualFinishedTotal','成品']] as const" :key="key"><dt>{{label}}</dt><dd>{{qty(detail.group.production?.[manual])}}</dd><dd>{{qty(detail.group.production?.orderQuantity)}}</dd><dd>{{qty(detail.group.production?.[key])}}</dd></template></dl>
      <p class="notice">{{ uiText("原始补录记录与更正历史") }}</p><article v-for="record in detail.group.productionRecords" :key="record.itemId" class="history-record"><strong>{{record.modelName}}{{ uiText(" · 档案 ") }}{{record.itemId}}</strong><p>PC {{qty(record.pcTotal)}} · TPU {{qty(record.tpuTotal)}}{{ uiText(" · 成品 ") }}{{qty(record.finishedTotal)}}</p><p v-if="record.productionNotes">{{record.productionNotes}}</p><el-button size="small" @click="maintain(record.itemId)">{{ uiText("补录／更正本档案") }}</el-button></article>
      <p class="notice">{{ uiText("CRM 更新：") }}{{date(status?.capturedAt)}}{{ uiText("。原订单和历次取数依据保留；上面的累计结果根据当前依据计算，不覆盖人工填写值。") }}</p>
     </template>
     <template v-else-if="status?.canReadCost">
      <el-alert v-if="detail.group.costConflict" :title='uiText("成本归属待核对，请先核对模具与共模机型，历史成本不自动合并。")' type="warning" :closable="false"/>
      <template v-else-if="detail.group.cost">
       <dl v-if="detail.group.cost.source==='actual'&&detail.group.cost.actual" class="cost-breakdown actual-cost-breakdown"><dt>{{ uiText("制模费") }}</dt><dd>¥{{money(detail.group.cost.actual.manufacturingCost)}}</dd><dt>{{ uiText("运费") }}</dt><dd>¥{{money(detail.group.cost.actual.freightCost)}}</dd><dt>{{ uiText("清关费") }}</dt><dd>¥{{money(detail.group.cost.actual.customsCost)}}</dd><dt>{{ uiText("其他费用") }}</dt><dd>¥{{money(detail.group.cost.actual.otherCost)}}</dd><dt>{{ uiText("本组实际成本") }}</dt><dd>¥{{money(detail.group.cost.totalCost)}}</dd><dt>{{ uiText("最近维护") }}</dt><dd>{{detail.group.cost.actual.updatedBy}} · {{date(detail.group.cost.actual.updatedAt)}}</dd></dl>
       <p v-else class="notice">{{detail.group.sourceOnly?uiText("单套参考成本；实物套数待核，未计为实际总成本。"):uiText("尚未维护实际成本，当前金额仅为预算参考。")}}</p>
       <p class="cost-apportionment">{{detail.group.sourceOnly?uiText("单套参考分摊：¥"):uiText("本组分摊：¥")}}{{money(detail.group.cost.totalCost)}} ÷ {{qty(detail.group.fullCycleSalesQuantity??detail.group.salesQuantity)}}{{ uiText(" 件 = ") }}{{detail.group.cost.perUnitCost==null?uiText('暂无销量，暂不计算'):'¥'+money(detail.group.cost.perUnitCost)+uiText('/件')}}</p>
       <section class="break-even-evidence"><h4>{{ uiText("参考回本销量") }}</h4><template v-if="detail.group.cost.breakEvenUnits!=null"><p class="break-even-result"><strong>{{qty(detail.group.cost.breakEvenUnits)}}{{ uiText(" 件") }}</strong><span v-if="detail.group.cost.remainingUnits!=null">{{detail.group.cost.remainingUnits>0?uiText('还差 ')+qty(detail.group.cost.remainingUnits)+uiText(' 件'):uiText('已达到参考销量')}}</span></p><p v-if="detail.group.cost.basis" class="notice">{{ uiText("本组") }}{{detail.group.cost.source==='actual'?uiText('实际成本'):uiText('预算')}} ¥{{money(detail.group.cost.totalCost)}}{{ uiText(" ÷（参考售价 ¥") }}{{detail.group.cost.basis.referenceSellingPrice}}{{ uiText(" − 单件生产成本 ¥") }}{{detail.group.cost.basis.referenceUnitProductionCost}}{{ uiText("），向上取整。") }}</p><p class="notice">{{ uiText("按订单量估算，不代表已收到货款或收回实际投入。") }}</p></template><p v-else class="notice">{{breakEvenIssue(detail.group.cost)}}</p></section>
       <el-button v-if="!detail.group.readonly&&detail.group.groupId!=null" size="small" @click="editCost(detail.group)">{{ uiText("查看成本记录") }}</el-button>
       <dl v-if="detail.group.cost.basis?.referenceOnly" class="cost-breakdown reference-cost-evidence"><dt>{{ uiText("单套参考成本") }}</dt><dd>¥{{money(Number(detail.group.cost.basis.landedTotal))}}</dd><dt>{{ uiText("成本依据") }}</dt><dd>{{ uiText("用户确认的人民币单套参考金额") }}</dd><dt>{{ uiText("其他费用、售价及单件成本") }}</dt><dd>{{ uiText("未提供") }}</dd></dl><details v-else-if="detail.group.cost.basis" class="budget-evidence"><summary>{{ uiText("查看原预算依据") }}</summary><dl class="cost-breakdown"><dt>{{ uiText("原表款式") }}</dt><dd>{{detail.group.cost.basis.sourceStyleName}}</dd><dt>{{ uiText("制模成本／套") }}</dt><dd>¥{{money(Number(detail.group.cost.basis.moldManufacturing))}}</dd><dt>{{ uiText("运输／套") }}</dt><dd>{{detail.group.cost.basis.weightKg}} kg × ¥{{detail.group.cost.basis.freightPerKg}} = ¥{{money(Number(detail.group.cost.basis.freight))}}</dd><dt>{{ uiText("清关／套") }}</dt><dd>¥{{money(Number(detail.group.cost.basis.customs))}}</dd><dt>{{ uiText("燃油附加／套") }}</dt><dd>{{detail.group.cost.basis.weightKg}} kg × ¥{{detail.group.cost.basis.fuelPerKg}} = ¥{{money(Number(detail.group.cost.basis.fuel))}}</dd><dt>{{ uiText("预算合计／套") }}</dt><dd>¥{{money(Number(detail.group.cost.basis.landedTotal))}}</dd><dt>{{ uiText("本组预算参考") }}</dt><dd>¥{{money(detail.group.cost.budgetTotalCost??(detail.group.cost.source==='actual'?null:detail.group.cost.totalCost))}}</dd></dl><p class="notice">{{ uiText("来源：模具成本预算.xlsx，") }}{{detail.group.cost.basis.sourceSheet}}{{ uiText(" 第 ") }}{{detail.group.cost.basis.sourceRow}}{{ uiText(" 行。预算沿用原公式费率。参考回本不能据此认定已收到货款或收回实际投入。") }}</p></details>
      </template>
      <el-empty v-else :description='uiText("尚未维护实际成本，原表也未提供预算")'/>
     </template>
    </template>
   </template></div>
  </el-drawer>
  <MoldCostEditor v-if="status?.canReadCost&&costOpen" v-model="costOpen" :group-id="costGroupId" :can-write="canMaintainCost&&costWritable" @saved="costSaved"/>
  <el-drawer v-model="historyOpen" :title='uiText("取数与成本历史")' size="min(850px,96vw)"><section v-if="status?.archive?.imported" class="history-record"><h3>{{ uiText("历史订单来源") }}</h3><p>{{ uiText("数据来自 eccount · ") }}{{status.archive.companies?.join(' / ')||uiText('三家公司')}}</p><p>{{ uiText("明细 ") }}{{qty(status.archive.detailRows)}}{{ uiText(" 行 · 2025年前 ") }}{{qty(status.archive.pre2025Rows)}}{{ uiText(" 行 · 待核对 ") }}{{qty(status.archive.reviewRows)}}{{ uiText(" 行") }}</p><small>{{ uiText("导入时间：") }}{{date(status.archive.importedAt)}}{{ uiText("。待核对原行保留，未当作确定销量。") }}</small></section><article v-for="h in history" :key="h.id" class="history-record"><strong>{{date(h.capturedAt)}}</strong><small>{{ uiText("来源校验 ") }}{{h.sourceHash.slice(0,16)}}</small><p v-for="b in h.costs.rows" :key="b.sourceStyleName">{{b.sourceStyleName}}{{ uiText(" · 每套 ¥") }}{{money(Number(b.landedTotal))}}</p></article></el-drawer>
  <el-dialog v-model="archiveOpen" :title='uiText("导入历史销售订单")' width="min(660px,96vw)" top="24px" :close-on-click-modal="false" :close-on-press-escape="!archiveSaving" :show-close="!archiveSaving">
   <div v-loading="archiveLoading" class="archive-import-content"><el-alert v-if="archiveError" :title="archiveError" type="error" :closable="false"/><template v-if="archiveSources.length"><div v-if="archiveSources.length>1" class="archive-source-options"><label v-for="(source,index) in archiveSources" :key="source.sha256"><input v-model="archiveHash" type="radio" :value="source.sha256" :disabled="archiveSaving||archiveUnknown"/>{{ uiText("历史订单资料 ") }}{{index+1}}<span v-if="source.imported">{{ uiText("（已导入）") }}</span></label></div><section v-if="archiveSource" class="archive-import-summary"><h3>{{ uiText("已核对的 eccount 销售订单") }}</h3><dl><dt>{{ uiText("原文件") }}</dt><dd>{{qty(archiveSource.sourceFileCount)}}{{ uiText(" 份 Excel") }}</dd><dt>{{ uiText("所属公司") }}</dt><dd>{{archiveSource.companies.join(' / ')}}</dd><dt>{{ uiText("订单明细") }}</dt><dd>{{qty(archiveSource.detailRows)}}{{ uiText(" 行") }}</dd><dt>{{ uiText("2025年前明细") }}</dt><dd>{{qty(archiveSource.pre2025DetailRows)}}{{ uiText(" 行") }}</dd></dl><p>{{ uiText("2025年前显示“数据来自 eccount”，与2025年起的 crm 订单合并统计。三家公司按订单量相加，保留所属公司。") }}</p><p>{{ uiText("2025年起的 Excel 只用于核对，不重复计入。数量、单位或状态待核对的原行仍保留。") }}</p><p v-if="archiveSource.imported" class="archive-import-state">{{ uiText("这份历史资料已导入，不会重复累加。") }}</p><p v-else-if="!archiveSource.prepared" class="archive-import-state">{{archiveSource.message||uiText('历史资料尚未准备完成，请稍后刷新。')}}</p></section></template><p v-else-if="!archiveLoading&&!archiveError" class="notice">{{ uiText("尚无已准备的历史订单资料。此入口只导入已核对的服务器资料，不支持直接上传任意 Excel。") }}</p></div>
   <template #footer><el-button :disabled="archiveSaving" @click="archiveOpen=false">{{ uiText("关闭") }}</el-button><el-button :disabled="archiveSaving||archiveLoading" @click="checkArchiveState">{{ uiText("刷新状态") }}</el-button><el-button v-if="archiveSource&&!archiveSource.imported" type="primary" :loading="archiveSaving" :disabled="archiveLoading||!archiveSource.prepared||archiveUnknown||isRunning" @click="importArchive">{{ uiText("确认导入历史订单") }}</el-button></template>
  </el-dialog>
  <MoldSalesHistoryReview v-model="unmatchedOpen" :initial-classification="historyClassification" @changed="workspace.changed()"/>
 </section>
</template>
<style scoped>
.mold-sales{height:100%;min-height:0;min-width:0;display:flex;flex-direction:column;gap:2px;container-type:inline-size;font-size:12px}header,.tools,.filters,footer,.detail-summary{display:flex;align-items:center;gap:6px;flex-wrap:wrap}header h2{margin:0;font-size:16px}.tools{margin-left:auto}.tools .el-button+.el-button{margin-left:0}.source-date,small{font-size:12px;color:#6e7d91;line-height:18px}.filters .el-input{flex:1;min-width:100px;max-width:360px}.filters .el-select{width:175px}.filters__advanced{display:contents}.mobile-filter-search,.mobile-filter-toggle{display:none}.mobile-filter-toggle{position:relative}.mobile-filter-count{position:absolute;top:-5px;right:-5px;display:grid;min-width:16px;height:16px;place-items:center;padding:0 3px;border-radius:9px;background:var(--el-color-danger);color:#fff;font-size:10px;line-height:1}.totals{margin-left:auto;color:#526479;font-size:12px}.notice{margin:0;color:#6e7d91;font-size:12px;line-height:19px}.sales-list{flex:1;min-height:0;display:flex;flex-direction:column;border:1px solid #e1e7ef;border-radius:4px;overflow:hidden;background:white}.sales-body{flex:1;min-height:0;overflow:auto}.sales-row{display:grid;grid-template-columns:72px minmax(90px,.8fr) minmax(170px,1.8fr) 96px minmax(85px,.8fr) repeat(3,minmax(90px,.9fr)) 140px;gap:6px;align-items:center;padding:2px 9px;border-bottom:1px solid #e6ebf2;font-size:12px;line-height:19px;min-width:0;min-height:42px;box-sizing:border-box}.sales-row>div{min-width:0;overflow-wrap:anywhere}.sales-row.without-cost{grid-template-columns:90px minmax(100px,1fr) minmax(170px,2.5fr) 96px minmax(100px,1fr) 140px}.column-head{background:#edf2f8;color:#526479;font-weight:600;font-size:13px;padding-block:5px;min-height:32px}.identity button{border:0;padding:0;background:none;color:#2865b0;font:inherit;text-align:left;white-space:normal;overflow-wrap:anywhere;cursor:pointer}.identity button span{display:inline}small{display:block}.identity strong{margin-right:6px}.quantity-link{font:inherit;font-weight:600;border:0;background:none;padding:0;color:#2865b0;cursor:pointer}.quantity-link small{display:inline;margin-left:3px}header :deep(.el-button),.filters :deep(.el-input__wrapper),.filters :deep(.el-select__wrapper){min-height:28px;height:28px;font-size:12px;box-sizing:border-box}.narrow-label{display:none}.metric strong{font-weight:500}.row-tools{display:flex;flex-wrap:wrap;gap:0 6px}.row-tools .el-button+.el-button{margin-left:0}footer>small{flex:1;min-width:0;flex-basis:160px}footer .el-pagination{flex:none}.detail-content{min-width:0;min-height:120px}.detail-content h3{font-size:15px;margin:0 0 10px;overflow-wrap:anywhere}.detail-summary{font-size:13px;margin-bottom:10px}.order-list{min-width:0}.order-row{display:grid;grid-template-columns:minmax(0,1fr) minmax(0,2fr) minmax(0,.9fr);gap:12px;border-bottom:1px solid #e5eaf1;padding:10px 0;font-size:13px}.order-row>div{min-width:0;overflow-wrap:anywhere}.excluded{color:#b46d29}.production-breakdown{display:grid;grid-template-columns:repeat(4,minmax(0,1fr));gap:8px;font-size:13px}.production-breakdown dt{color:#68798e;overflow-wrap:anywhere}.production-breakdown dd{margin:0;overflow-wrap:anywhere}.cost-breakdown{display:grid;grid-template-columns:150px minmax(0,1fr);gap:12px;font-size:13px}.cost-breakdown dt{color:#68798e}.cost-breakdown dd{margin:0;overflow-wrap:anywhere}.history-record,.unmatched-row{padding:12px 0;border-bottom:1px solid #e1e7ef;overflow-wrap:anywhere}.unmatched-row{display:flex;flex-direction:column;align-items:flex-start;gap:5px}.unmatched-row p{margin:3px 0}.unmatched-row :deep(.el-button){height:auto;white-space:normal;text-align:left;margin:3px 8px 3px 0}.unmatched-row :deep(.el-button>span){white-space:normal;overflow-wrap:anywhere}.reconciliation-notices{display:flex;flex-wrap:wrap;gap:2px 12px;align-items:center}.repair-missing{margin:0;padding-left:18px;color:#526479}.alias-evidence{margin-block:6px}.sales-detail :deep(.el-drawer__body){min-width:0;overflow:auto}.phone-breakdown{display:flex;gap:6px 16px;flex-wrap:wrap;font-size:12px;padding:8px 0;color:#526479}.notice .el-button{height:auto;white-space:normal;text-align:left}.notice :deep(.el-button>span){white-space:normal;overflow-wrap:anywhere}footer :deep(.el-pagination){flex-wrap:wrap;max-width:100%}footer :deep(.el-pager){display:flex;flex-wrap:wrap;max-width:100%}
@container(max-width:1050px){.column-head{display:none}.sales-row,.sales-row.without-cost{grid-template-columns:repeat(3,minmax(0,1fr));gap:7px}.identity{grid-column:1/-1}.brand-identity,.product-identity{color:#334d6d}.narrow-label{display:block}.row-tools{align-self:end}.totals{flex-basis:100%;margin-left:0}}
@container(max-width:460px){.sales-row,.sales-row.without-cost{grid-template-columns:repeat(2,minmax(0,1fr))}.tools{margin-left:0}.filters .el-input{flex-basis:100%;max-width:none}.filters .el-select{width:calc(50% - 3px)}.source-date{flex-basis:100%}}
@container(max-width:220px){.sales-row,.sales-row.without-cost{grid-template-columns:minmax(0,1fr)}}

.cost-apportionment{font-size:13px;line-height:20px;margin:10px 0}.budget-evidence{font-size:13px;line-height:20px;margin-top:12px}.budget-evidence summary{cursor:pointer;color:#2865b0}.component-difference{color:#8a622d}.sales-row.without-cost .metric{max-width:100%}
@media(max-width:600px){.order-row{grid-template-columns:minmax(0,1fr)}.cost-breakdown{grid-template-columns:minmax(0,1fr);gap:5px}.cost-breakdown dd{margin-bottom:9px}}
.view-switch{display:flex;align-items:center;gap:0;min-height:28px;margin-left:8px}.view-switch button{font:inherit;padding:4px 12px;border:0;border-bottom:2px solid transparent;background:transparent;color:#60718a;cursor:pointer}.view-switch button.selected{color:#2469b6;border-bottom-color:#409eff;font-weight:600}.filters .product-picker{height:28px;font-size:12px}.product-picker span{margin-left:8px}.product-choices{font-size:12px;display:flex;flex-direction:column;gap:8px;min-width:0}.product-choices>strong{color:#253951;font-size:13px}.choice-tools{display:flex;gap:12px}.choice-tools .el-button+.el-button{margin-left:0}.product-options{max-height:280px;overflow-y:auto;min-width:0}.product-options label{display:flex;align-items:center;gap:7px;padding:7px 2px;border-bottom:1px solid #edf1f5;cursor:pointer;overflow-wrap:anywhere}.product-options label>span{flex:1;min-width:0;line-height:18px}.product-options small{font-size:11px;color:#738298}.product-options input{accent-color:#2878cf}.draft-label{padding:0 4px;background:#f1f4f8;color:#738298}.evidence-choice{display:flex;flex-direction:column;gap:4px;padding:12px 0;width:100%;text-align:left;white-space:normal;overflow-wrap:anywhere;background:transparent;border:0;border-bottom:1px solid #e3eaf2;cursor:pointer;color:#2865b0;font-size:12px}.evidence-choice small{color:#738298}.coverage-label{color:#738298;font-size:11px}.product-identity strong{font-weight:600;color:#334d6d}.brand-identity{color:#526479}.identity>small{font-size:11px}.identity>button{display:block}.identity>small:not(.narrow-label){display:inline}.identity>.coverage-label{margin-left:6px}.mold-sales footer{padding-top:3px;min-height:28px}.mold-sales{gap:4px}
@container(max-width:650px){.sales-titlebar{gap:4px 6px}.view-switch{flex-wrap:wrap;margin-left:0}.filters .el-select{width:140px}.filters .product-picker{flex:none}}
.source-scope{margin:0;color:#6e7d91;font-size:12px;line-height:18px;overflow-wrap:anywhere}.source-scope span{margin-left:6px}.source-breakdown{font-size:11px;line-height:16px}.order-source{color:#41689f}.order-location{overflow-wrap:anywhere}.break-even-evidence{padding:10px 0;border-block:1px solid #e3eaf2;margin:8px 0}.break-even-evidence h4{font-size:13px;margin:0 0 6px}.break-even-result{display:flex;align-items:baseline;flex-wrap:wrap;gap:6px 18px;margin:0 0 6px}.break-even-result strong{color:#334d6d;font-size:15px}.break-even-result span{color:#63748b;font-size:12px}.archive-import-content{min-height:90px;min-width:0;font-size:13px;line-height:21px}.archive-source-options{display:flex;gap:6px 18px;flex-wrap:wrap;margin:6px 0 12px}.archive-source-options label{display:flex;gap:6px;align-items:center}.archive-import-summary h3{font-size:15px;margin:0 0 12px}.archive-import-summary dl{display:grid;grid-template-columns:minmax(100px,.8fr) minmax(0,1.7fr);gap:7px 16px;margin:0 0 12px;padding:10px 0;border-block:1px solid #e3eaf2}.archive-import-summary dt{color:#63748b}.archive-import-summary dd{margin:0;overflow-wrap:anywhere}.archive-import-summary p{margin:7px 0;color:#63748b}.archive-import-summary .archive-import-state{color:#41689f}
.opening-date{font-variant-numeric:tabular-nums;color:#526479}.detail-opening-date{margin:0 0 10px;font-size:13px}.detail-opening-date small{display:inline;margin-left:8px}
@container(max-width:460px){
 .filters{display:grid;grid-template-columns:minmax(0,1fr) 40px 40px;align-items:center;gap:6px}
 .filters>.el-input{grid-column:1;width:100%;min-width:0;max-width:none;flex:none}
 .filters>.mobile-filter-search,.filters>.mobile-filter-toggle{display:inline-flex;width:40px;height:40px;min-height:40px;margin:0;padding:0}
 .filters>.mobile-filter-search{grid-column:2}
 .filters>.mobile-filter-toggle{grid-column:3}
 .filters__advanced{display:none;grid-column:1/-1;grid-template-columns:repeat(2,minmax(0,1fr));align-items:center;gap:6px;width:100%;min-width:0}
 .filters.mobile-filters-open .filters__advanced{display:grid}
 .filters__advanced>*{min-width:0;margin:0}
 .filters__advanced>.el-select,.filters__advanced>.el-popover,.filters__advanced .product-picker{width:100%;max-width:100%}
 .filters .totals{grid-column:1/-1;margin:0;flex-basis:auto}
}
</style>
