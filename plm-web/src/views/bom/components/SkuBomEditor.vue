<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useElementBounding } from '@vueuse/core'
import { Delete, Plus } from '@element-plus/icons-vue'
import { ElMessage } from 'element-plus'
import { getSkuBomEdit, saveSkuBom, type ScopedRecipe } from '@/api/modules/masterData'
import { lookupMaterialByCode } from '@/api/modules/inventory'
import { getInventoryPage } from '@/api/modules/foundation'
import type { InventoryListRow } from '@/types/foundation'
import { t } from '@/locales'
import { useUserStore } from '@/stores/user'
import { decimalLabel, materialLabel } from '../catalogPresentation'

const user=useUserStore()
const props=defineProps<{sourceId:string;title:string;recipe:ScopedRecipe}>()
const emit=defineEmits<{close:[];saved:[routeId:number]}>()
interface Row {key:number;itemId?:number;inventoryId?:number;name:string;code:string;unit:string;quantity:string;nodeId?:number;looking?:boolean}
const recipe=ref<ScopedRecipe>(),revision=ref(''),rows=ref<Row[]>([]),error=ref(''),busy=ref(false),loading=ref(true)
const options=ref<InventoryListRow[]>([]),searching=ref(false)
let nextKey=0,searchEpoch=0,requestId='',lastPayload=''
const materialArea=ref<HTMLElement>()
const {top:workspaceTop,height:workspaceHeight}=useElementBounding(computed(()=>materialArea.value?.closest<HTMLElement>('.content-area')))
const nodes=computed(()=>recipe.value?.graph.nodes || [])
const payload=computed(()=>rows.value.map(row=>({itemId:row.itemId,inventoryId:row.inventoryId,nodeId:row.nodeId!,quantity:row.quantity.trim()})))
const original=ref('')
const dirty=computed(()=>original.value!==JSON.stringify(payload.value))
async function load() {
  loading.value=true;error.value=''
  try {
    const detail=await getSkuBomEdit(props.sourceId,props.recipe.bomId,props.recipe.bomRouteId)
    recipe.value=detail.recipe;revision.value=detail.revision
    rows.value=detail.recipe.items.map(i=>({key:nextKey++,itemId:i.id,name:i.childName,code:i.childCode,unit:i.unit || '',
      quantity:decimalLabel(i.quantity),nodeId:i.nodeId}))
    original.value=JSON.stringify(payload.value)
  } catch(e) {error.value=e instanceof Error?e.message:t('读取失败')}
  finally {loading.value=false}
}
function add(){rows.value.push({key:nextKey++,name:'',code:'',unit:'',quantity:'',nodeId:nodes.value.length===1?nodes.value[0].id:undefined})}
async function search(keyword:string) {
  const epoch=++searchEpoch
  options.value=[];searching.value=!!keyword.trim()
  if(!searching.value)return
  try {const page=await getInventoryPage({page:1,size:30,keyword:keyword.trim()});if(epoch===searchEpoch)options.value=page.content}
  catch(e){if(epoch===searchEpoch)error.value=e instanceof Error?e.message:t('读取失败')}
  finally{if(epoch===searchEpoch)searching.value=false}
}
async function choose(row:Row,code:string) {
  row.code=code;row.name='';row.unit='';row.inventoryId=undefined;row.looking=true
  try {
    const m=await lookupMaterialByCode(code)
    if(row.code!==code)return
    if(!m.matched || !m.inventoryId || !m.unit)throw new Error(t('请选择有计量单位的有效物料'))
    row.inventoryId=m.inventoryId;row.name=m.inventoryName || code;row.unit=m.unit;error.value=''
  } catch(e){if(row.code===code)error.value=e instanceof Error?e.message:t('读取失败')}
  finally {if(row.code===code)row.looking=false}
}
async function save() {
  if(!recipe.value || busy.value || !dirty.value)return
  if(!rows.value.length || rows.value.some(r=>(!r.itemId&&!r.inventoryId)||!r.nodeId||!/^\d{1,16}(\.\d{1,8})?$/.test(r.quantity.trim())||Number(r.quantity)<=0)) {
    error.value=t('请逐行选择工序、物料并填写大于零的用量');return
  }
  const value=JSON.stringify(payload.value)
  if(value!==lastPayload){requestId=crypto.randomUUID();lastPayload=value}
  busy.value=true;error.value=''
  try {const saved=await saveSkuBom(props.sourceId,{bomId:recipe.value.bomId,routeId:recipe.value.bomRouteId,
    revision:revision.value,requestId,items:payload.value});ElMessage.success(t('草稿已保存'));emit('saved',saved.routeId)}
  catch(e){error.value=e instanceof Error?e.message:t('保存失败')}
  finally{busy.value=false}
}
onMounted(load)
</script>
<template>
  <el-dialog :model-value="true" :title="title" append-to-body align-center destroy-on-close class="sku-bom-dialog"
    :style="{'--workspace-top':Math.max(0,workspaceTop)+'px','--workspace-height':workspaceHeight?workspaceHeight+'px':'100dvh'}"
    width="min(920px, 96vw)" :close-on-click-modal="false" :close-on-press-escape="!busy" :show-close="!busy" @close="!busy && emit('close')">
    <div ref="materialArea" v-loading="loading" class="sku-materials">
      <el-alert v-if="error" type="error" :closable="false" :title="error"><el-button v-if="!recipe" link @click="load">{{t('重试')}}</el-button></el-alert>
      <template v-if="recipe">
        <table><thead><tr><th>{{t('工序')}}</th><th>{{t('物料')}}</th><th>{{t('用量')}}</th><th>{{t('单位')}}</th><th></th></tr></thead>
          <tbody><tr v-for="row in rows" :key="row.key">
            <td><span v-if="nodes.length===1 && nodes[0]?.id===row.nodeId">{{materialLabel(nodes[0].name)}}</span>
              <el-select v-else v-model="row.nodeId" :aria-label="t('工序')" :disabled="busy"><el-option v-for="n in nodes" :key="n.id" :value="n.id" :label="materialLabel(n.name)"/></el-select></td>
            <td><span v-if="row.itemId" :title="row.code">{{materialLabel(row.name)}}</span>
              <el-select v-else :model-value="row.code || undefined" filterable remote :remote-method="search" :loading="searching || row.looking"
                :aria-label="t('物料')" :placeholder="t('搜索物料')" :disabled="busy" @change="choose(row,$event)">
                <el-option v-if="row.name && !options.some(o=>o.code===row.code)" :value="row.code" :label="materialLabel(row.name)"/>
                <el-option v-for="m in options" :key="m.itemId" :value="m.code" :label="materialLabel(m.name)+' · '+m.code"/>
              </el-select></td>
            <td><el-input v-model="row.quantity" inputmode="decimal" :aria-label="t('用量')" :disabled="busy"/></td>
            <td>{{row.unit}}</td>
            <td><el-button text :icon="Delete" :title="t('移除物料')" :aria-label="t('移除物料')" :disabled="busy" @click="rows.splice(rows.indexOf(row),1)"/></td>
          </tr></tbody>
        </table>
        <el-button v-if="user.hasPermission('inventory:view')" link type="primary" :icon="Plus" :disabled="busy" @click="add">{{t('添加物料')}}</el-button>
      </template>
    </div>
    <template #footer><el-button :disabled="busy" @click="emit('close')">{{t('取消')}}</el-button><el-button type="primary" :loading="busy" :disabled="!recipe || !dirty || rows.some(r=>r.looking)" @click="save">{{t('保存草稿')}}</el-button></template>
  </el-dialog>
</template>
<style scoped>
:global(.el-dialog.sku-bom-dialog){position:absolute;top:calc(var(--workspace-top,0px) + var(--workspace-height,100dvh) / 2);left:50%;translate:-50% -50%;margin:0!important;max-height:calc(var(--workspace-height,100dvh) - 24px);display:flex;flex-direction:column}
:global(.sku-bom-dialog>.el-dialog__body){min-height:0;overflow:auto}
.sku-materials{min-height:88px;max-height:62vh;overflow:auto}.sku-materials table{width:100%;min-width:510px;border-collapse:separate;border-spacing:0;font-size:14px}
th,td{padding:6px 8px;text-align:left;border-bottom:1px solid var(--el-border-color-lighter)}th{position:sticky;top:0;z-index:1;background:var(--el-fill-color-light);font-weight:500}
th:first-child{width:27%}th:nth-child(3){width:110px}th:nth-child(4){width:62px}th:last-child{width:38px}td .el-select{width:100%}.sku-materials>.el-button{margin:10px 8px 0}
</style>
