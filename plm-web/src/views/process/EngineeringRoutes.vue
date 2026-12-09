<script setup lang="ts">
import { computed,onMounted,ref } from 'vue'
import { useRoute,useRouter } from 'vue-router'
import { getEngineeringProducts,type ProductRouteRow } from '@/api/modules/engineeringTemplates'
import { useWorkspace } from '@/stores/workspace'
import { t } from '@/locales'
import { partnerError } from '@/utils/partnerError'
import ProjectProcessRoutePanel from '@/views/project/components/ProjectProcessRoutePanel.vue'
import type {ProcessRouteVO} from '@/api/modules/process'

const route=useRoute(),router=useRouter(),workspace=useWorkspace()
const key=route.path, product=Number(route.params.productId)
const products=ref<ProductRouteRow[]>([]), error=ref('')
const current=computed(()=>products.value.find(p=>p.productId===product))
onMounted(async()=>{
 try{const rows=await getEngineeringProducts();products.value=[...new Map(rows.map(p=>[p.productId,p])).values()];if(current.value) workspace.label(key,current.value.productName)}
 catch(e){error.value=partnerError(e)}
})
function choose(id:number) {
  return router.push({name:'EngineeringRoute',params:{productId:id,document:route.query.create==='1'?'new':undefined},query:{create:route.query.create}})
}
async function created(value:ProcessRouteVO) {
  const origin=String(route.query.origin || '')
  if(origin.startsWith('/bom-templates/'+product+'/recipe/') && /^[-\w]+$/.test(origin.split('/').at(-1) || '') && value.productId===product) {
    const target=workspace.tabs.find(tab=>tab.key===origin)
    const query=target ? router.resolve(target.path).query : {}
    await router.push({path:origin,query:{...query,createdProcess:value.processId}})
    workspace.remove(key)
  } else if(route.query.create==='1') {
    await router.push({name:'EngineeringRoute',params:{productId:product,document:'route-'+value.processId},query:{selected:value.processId}})
    workspace.remove(key)
  }
}
</script>
<template>
 <section class="product-engineering"><header><h2>{{t('产品工艺路线')}}</h2>
  <el-select :model-value="current?.productId" :aria-label="t('所属产品')" :placeholder="t('选择产品')" filterable @change="choose">
   <el-option v-for="p in products" :key="p.productId" :value="p.productId" :label="p.productName"/></el-select></header>
  <el-alert v-if="error" :title="error" type="error" :closable="false"/>
  <ProjectProcessRoutePanel v-if="current" :project-id="product" :product-code="current.productCode" :product-name="current.productName" product-type="product_line"
    :workspace-key="key" mes-graph :auto-create="route.query.create==='1'" :initial-process-id="Number(route.query.selected)||undefined" @route-created="created"/>
 </section>
</template>
<style scoped>.product-engineering{display:grid;gap:12px}.product-engineering header{display:flex;align-items:center;gap:16px}.product-engineering h2{margin:0}.product-engineering .el-select{width:260px}</style>
