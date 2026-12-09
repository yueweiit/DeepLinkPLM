<script setup lang="ts">
import { computed, onActivated, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { getBomDetail, getBomWorkbench } from '@/api/modules/bom'
import { getEnabledColorCodes, type CodeItem } from '@/api/modules/code'
import { getBomTemplateDirectory,getBomTemplateMaterials,getProductBomTemplateConfiguration,type ProductBomTemplateConfiguration } from '@/api/modules/product'
import { getProjectProcessRoutes,type ProcessRouteVO } from '@/api/modules/process'
import { saveRecipe,confirmRecipe } from '@/api/modules/engineeringTemplates'
import { useWorkspace } from '@/stores/workspace'
import { useUserStore } from '@/stores/user'
import { t } from '@/locales'
import type { BomItem,BomRoute } from '@/types/bom'
import BomRouteEditor from '@/views/project/components/BomRouteEditor.vue'
import CodeMaintenancePanel from '@/views/code/components/CodeMaintenancePanel.vue'
import { materialLabel,decimalLabel } from './catalogPresentation'
import { partnerError } from '@/utils/partnerError'

const route=useRoute(),router=useRouter(),workspace=useWorkspace(),user=useUserStore()
const product=Number(route.params.productId),key=route.path
const savedId=/^\d+$/.test(String(route.params.document)) ? Number(route.params.document) : undefined
const form=reactive({
  requestId:crypto.randomUUID(),name:'',processId:undefined as number|undefined,colorId:undefined as number|undefined,
  outputQuantity:'1',sourceRouteId:undefined as number|undefined,sourceBomId:undefined as number|undefined,replacesBomId:undefined as number|undefined,
  revision:undefined as number|undefined,items:[] as BomItem[]
})
interface Recovery {form:typeof form; staged?:BomItem[]}
const catalog=ref<ProductBomTemplateConfiguration>(), processes=ref<ProcessRouteVO[]>([]), colors=ref<CodeItem[]>([])
const productName=ref(''),error=ref(''),ready=ref(false),busy=ref(false),materialDialog=ref(false)
const staged=ref<BomItem[]>(),codePanel=ref<InstanceType<typeof CodeMaintenancePanel>>()
const process=computed(()=>processes.value.find(p=>p.processId===form.processId))
const available=computed(()=>catalog.value?.sources.filter(s=>s.processId===form.processId) || [])
const color=computed(()=>colors.value.find(c=>c.codeItemId===form.colorId))
const otherDraft=computed(()=>catalog.value?.drafts?.find(d=>d.bomId!==savedId && d.processId===form.processId && d.colorId===form.colorId))
const recipeColors=computed(()=>catalog.value?.recipeColors?.filter(c=>c.processId===form.processId) || [])
const sourceChoices=computed(()=>recipeColors.value.filter(c=>c.bomId===form.sourceBomId))
const needsVariant=computed(()=>new Set(sourceChoices.value.map(row=>row.routeId)).size>1 && !form.sourceRouteId)
const existing=computed(()=>available.value.filter(s=>recipeColors.value.some(c=>c.bomId===s.bomId && c.colorId===form.colorId)))
const valid=computed(()=>ready.value && form.name.trim() && process.value && color.value && form.items.length>0
  && /^\d{1,14}(\.\d{1,4})?$/.test(form.outputQuantity) && Number(form.outputQuantity)>0 && !otherDraft.value
  && !needsVariant.value && (savedId || !existing.value.length || form.replacesBomId))
const mayAddColor=computed(()=>user.profile?.canMaintainEngineeringData || user.hasPermission('*'))
let live=true,version=0
const owner=user.token
function current() {return live && owner===user.token}
function remember() {
  if(ready.value && current()) workspace.saveDraft(key,{form,staged:materialDialog.value?staged.value:undefined})
}
watch(form,remember,{deep:true,flush:'sync'})
onBeforeUnmount(()=>{live=false;version++})
const editorRoutes=computed<BomRoute[]>(()=>[{
  processId:form.processId || 0,routeCode:process.value?.processCode || '',routeName:process.value?.processName || '',
  colors:color.value?[color.value.codeName]:[],items:staged.value || form.items
}])
function editItems() {staged.value=undefined;materialDialog.value=true}
function stage(rows:BomRoute[]) {staged.value=rows[0].items;remember()}
function applyItems(rows:BomRoute[]) {form.items=rows[0].items;materialDialog.value=false;staged.value=undefined;remember()}
function cancelItems() {materialDialog.value=false;staged.value=undefined;if(ready.value) remember()}
function changeProcess(id:number) {
  if(id===form.processId) return
  form.processId=id;form.sourceRouteId=undefined;form.sourceBomId=undefined;form.replacesBomId=undefined
  for(const item of form.items) {item.nodeId=null;item.nodeName=undefined;item.nodeCode=undefined}
}
function newRoute() {
  remember()
  void router.push({name:'EngineeringRoute',params:{productId:product,document:'for-'+route.params.document},query:{origin:key,create:'1'}})
}
async function loadSource(id:number|undefined, replace=false,initial=false,sourceRoute?:number) {
  if(!id || !form.processId) {
    if(form.items.length) {try {await ElMessageBox.confirm(t('清空当前用料？'),t('空白配方'))} catch{return}}
    form.items=[];form.sourceRouteId=undefined;form.sourceBomId=undefined;form.replacesBomId=undefined;form.outputQuantity='1';return
  }
  if(!initial && form.items.length) {
    try {await ElMessageBox.confirm(t('用所选配方替换当前用料？'),t('复制配方'))} catch {return}
  }
  const expected=++version, processId=form.processId
  try {
    const data=await getBomTemplateMaterials(product,id,processId)
    if(!current() || expected!==version || form.processId!==processId) return
    const routeIds=[...new Set(data.items.map(i=>i.routeId))]
    const routeId=sourceRoute || (replace ? recipeColors.value.find(c=>c.bomId===id && c.colorId===form.colorId)?.routeId : undefined) || (routeIds.length===1 ? routeIds[0] : undefined)
    if(routeId && !routeIds.includes(routeId)) throw Error(t('请选择单一用料配方'))
    form.sourceRouteId=routeId
    form.items=data.items.filter(i=>i.routeId===routeId).map((i,index)=>({lineNo:index+1,inventoryId:i.inventoryId,itemCode:i.code,itemName:i.name,
      nodeId:i.nodeId,nodeName:i.nodeName || undefined,unit:i.unit,unitRaw:i.unitRaw,unitCn:i.unitCn,unitEs:i.unitEs,
      specification:i.specification,lossRate:i.lossRate,remark:i.remark,
      quantityExact:i.quantity,quantity:Number(i.quantity)}))
    form.outputQuantity=decimalLabel(data.outputQuantity || '1')
    form.sourceBomId=id;form.replacesBomId=replace?id:undefined;error.value=''
  } catch(e) {if(current()) error.value=partnerError(e);if(initial) throw e}
}
async function acceptRoute() {
  const id=Number(route.query.createdProcess)
  if(!ready.value || !id || router.currentRoute.value.path!==key) return
  try {
    processes.value=(await getProjectProcessRoutes(product)).filter(r=>r.status!=='archived')
    if(!current()) return
    if(!processes.value.some(r=>r.processId===id)) throw Error(t('请选择当前产品的工艺路线'))
    changeProcess(id)
    const query={...route.query};delete query.createdProcess
    await router.replace({path:key,query})
  } catch(e) {if(current()) error.value=partnerError(e)}
}
watch(()=>route.query.createdProcess,()=>{void acceptRoute()})
onActivated(()=>{void acceptRoute()})
async function load() {
  ready.value=false;error.value=''
  try {
    const [directory,configuration,routeRows,colorRows]=await Promise.all([getBomTemplateDirectory(),getProductBomTemplateConfiguration(product),
      getProjectProcessRoutes(product),getEnabledColorCodes()])
    if(!current()) return
    productName.value=directory.find(p=>p.productId===product)?.productName || ''
    workspace.label(key,productName.value)
    catalog.value=configuration; processes.value=routeRows.filter(r=>r.status!=='archived'); colors.value=colorRows
    const recovery=workspace.getDraft<Recovery>(key)
    if(savedId) {
      const draft=configuration.drafts?.find(d=>d.bomId===savedId)
      if(!draft) throw Error(t('该草稿已确认或不可用'))
      const [header,workbench]=await Promise.all([getBomDetail(savedId),getBomWorkbench(savedId)])
      if(!current()) return
      Object.assign(form,{name:draft.name,processId:draft.processId,colorId:draft.colorId,revision:draft.revision,
        outputQuantity:decimalLabel(String(header.outputQty || '1')),items:workbench.routes[0]?.items || []})
    } else {
      form.name=productName.value
      form.processId=Number(route.query.process) || (processes.value.length===1?processes.value[0].processId:undefined)
      const source=Number(route.query.source)
      if(source && !recovery) await loadSource(source,false,true)
    }
    if(recovery) {
      if(savedId && recovery.form.revision!==form.revision) throw Error(t('草稿已变更，请重新打开'))
      Object.assign(form,recovery.form)
      if(recovery.staged) {staged.value=recovery.staged;materialDialog.value=true}
    }
    ready.value=true;await acceptRoute()
  } catch(e) {if(current()) error.value=partnerError(e)}
}
onMounted(load)
function selectColor(id:number) {form.colorId=id;form.replacesBomId=undefined}
function addedColor(item:CodeItem) {colors.value=[...colors.value.filter(c=>c.codeItemId!==item.codeItemId),item];selectColor(item.codeItemId)}
function openSaved(id:number) {return router.push({name:'EngineeringRecipe',params:{productId:product,document:id}})}
async function save() {
  if(!valid.value || busy.value) return
  busy.value=true;error.value=''
  try {
    const receipt=await saveRecipe(product,savedId,{...form,processId:form.processId!,colorId:form.colorId!})
    if(!current()) return
    form.revision=receipt.revision;workspace.saveDraft(key,undefined)
    ElMessage.success(t('草稿已保存'))
    if(!savedId) {await openSaved(receipt.bomId);workspace.remove(key)}
  } catch(e) {if(current()) error.value=partnerError(e)}
  finally {busy.value=false}
}
async function confirm() {
  if(!savedId || !form.revision || workspace.drafts[key] || busy.value) return
  busy.value=true
  try {
    await confirmRecipe(product,savedId,form.revision)
    if(!current()) return
    ElMessage.success(t('工程已确认'))
    await router.push({path:'/bom-templates',query:{product,process:form.processId,bom:savedId}})
    workspace.remove(key)
  } catch(e) {if(current()) error.value=partnerError(e)}
  finally {busy.value=false}
}
</script>
<template>
 <section class="recipe-page">
  <header><h2>{{productName}} · {{t('BOM 模板')}}</h2><div>
   <el-button :disabled="!valid || busy" :loading="busy" @click="save">{{t('保存草稿')}}</el-button>
   <el-button v-if="savedId && user.hasPermission('bom:publish')" type="primary" :disabled="!ready || !!workspace.drafts[key] || busy" @click="confirm">{{t('工程确认')}}</el-button>
  </div></header>
  <el-alert v-if="error" :title="error" type="error" :closable="false"/>
  <el-form label-position="top" :disabled="busy || !ready" class="fields">
   <el-form-item :label="t('模板名称')" required><el-input v-model="form.name" maxlength="120"/></el-form-item>
   <el-form-item :label="t('工艺路线')" required><div class="with-action"><el-select :model-value="form.processId" filterable :disabled="!!savedId" @change="changeProcess">
    <el-option v-for="p in processes" :key="p.processId" :value="p.processId" :label="p.processName+' · '+p.versionNo"/></el-select>
    <el-button v-if="!savedId && user.hasPermission('process:view')" link type="primary" @click="newRoute">{{t('新建工艺路线')}}</el-button></div></el-form-item>
   <el-form-item :label="t('适用颜色')" required><div class="with-action"><el-select :model-value="form.colorId" filterable :disabled="!!savedId" @change="selectColor">
    <el-option v-for="c in colors" :key="c.codeItemId" :value="c.codeItemId" :label="c.codeValue+' · '+c.codeName"/></el-select>
    <el-button v-if="!savedId && mayAddColor" link type="primary" @click="codePanel?.open()">{{t('新增标准颜色')}}</el-button></div></el-form-item>
   <el-form-item :label="t('基准产量')" required><el-input v-model="form.outputQuantity" inputmode="decimal"/></el-form-item>
   <el-form-item v-if="!savedId && available.length" :label="t('复制配方')"><el-select :model-value="form.sourceBomId" clearable filterable :placeholder="t('空白配方')" @change="loadSource($event)">
    <el-option v-for="s in available" :key="s.bomId" :value="s.bomId" :label="[s.colors,s.versionNo].join(' · ')"/></el-select></el-form-item>
   <el-form-item v-if="new Set(sourceChoices.map(c=>c.routeId)).size>1" :label="t('来源颜色')" required>
    <el-select :model-value="form.sourceRouteId" @change="loadSource(form.sourceBomId,!!form.replacesBomId,false,$event)">
     <el-option v-for="c in sourceChoices" :key="c.colorId" :value="c.routeId" :label="c.colorName"/></el-select></el-form-item>
  </el-form>
  <div v-if="otherDraft" class="existing">{{t('该颜色已有草稿')}} <el-button link type="primary" @click="openSaved(otherDraft.bomId)">{{t('打开草稿')}}</el-button></div>
  <div v-else-if="!savedId && existing.length && !form.replacesBomId" class="existing">{{t('该颜色已有配方')}} <el-button v-for="s in existing" :key="s.bomId" link type="primary" @click="loadSource(s.bomId,true)">{{t('创建新版本')}} · {{s.versionNo}}</el-button></div>
  <header><h3>{{t('默认用料')}}</h3><el-button :disabled="!ready || busy" @click="editItems">{{t('编辑用料')}}</el-button></header>
  <el-table :data="form.items" :empty-text="t('暂无用料')">
   <el-table-column prop="itemCode" :label="t('物料编码')" min-width="120"/>
   <el-table-column :label="t('物料')" min-width="150"><template #default="{row}">{{materialLabel(row.itemName)}}</template></el-table-column>
   <el-table-column :label="t('投料节点')" min-width="120"><template #default="{row}">{{process?.operations.find(n=>n.processId===row.nodeId)?.processName || row.nodeName}}</template></el-table-column>
   <el-table-column :label="t('用量')" align="right" width="125"><template #default="{row}">{{decimalLabel(String(row.quantityExact??row.quantity))}}</template></el-table-column>
   <el-table-column prop="unit" :label="t('单位')" width="85"/>
  </el-table>
  <BomRouteEditor v-if="materialDialog" :model-value="true" template-materials :routes="editorRoutes" :process-routes="process?[process]:[]" :money-readable="false" :money-editable="false" @draft="stage" @save="applyItems" @update:model-value="cancelItems"/>
  <CodeMaintenancePanel ref="codePanel" code-type="color" :editable="!!mayAddColor" @saved="addedColor"/>
 </section>
</template>
<style scoped>
.recipe-page{background:var(--el-bg-color);border:1px solid var(--el-border-color-light);padding:16px;border-radius:6px;display:grid;gap:14px}
header,.with-action,.existing{display:flex;align-items:center;gap:8px}header{justify-content:space-between}h2,h3{margin:0}.fields{display:grid;grid-template-columns:repeat(auto-fit,minmax(240px,1fr));gap:8px 16px}.fields :deep(.el-form-item){margin:0}.with-action{width:100%;flex-wrap:nowrap}.with-action .el-select{min-width:0;flex:1}.existing{color:var(--el-text-color-secondary)}
</style>
