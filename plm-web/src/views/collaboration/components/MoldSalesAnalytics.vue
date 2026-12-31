<script setup lang="ts">
import {computed,onMounted,ref,watch} from 'vue'
import {t as uiText} from '@/locales'
import * as api from '@/api/modules/moldSales'

const options=ref<api.MoldSalesAnalyticsOptions>({products:[],models:[],colors:[],sources:[],dimensions:[]})
const source=ref<'self'|'partner'|'all'>('all')
const productKeys=ref<string[]>([]),modelCodes=ref<string[]>([]),colorKeys=ref<string[]>([])
const groupBy=ref<('product'|'model'|'color')[]>(['product','model','color'])
const dateRange=ref<string[]>([])
const rows=ref<api.MoldSalesAnalyticsRow[]>([]),loading=ref(true),error=ref(''),loaded=ref(false)
const currentPage=ref(1),pageSize=ref(20)
const startDate=computed(()=>dateRange.value?.[0]||undefined),endDate=computed(()=>dateRange.value?.[1]||undefined)
const totalQuantity=computed(()=>rows.value.reduce((total,row)=>total+Number(row.quantity||0),0))
const rankedRows=computed(()=>rows.value.slice(0,12))
const visibleRows=computed(()=>rows.value.slice((currentPage.value-1)*pageSize.value,currentPage.value*pageSize.value))
const maxQuantity=computed(()=>Math.max(1,...rankedRows.value.map(row=>Number(row.quantity||0))))
watch(pageSize,()=>{currentPage.value=1})
function name(row:api.MoldSalesAnalyticsRow){return [row.productName,row.modelName||row.modelCode,row.colorName||row.colorCode].filter(Boolean).join(' · ')||uiText('全部销量')}
function amount(value:number|null|undefined){return new Intl.NumberFormat('zh-CN',{maximumFractionDigits:0}).format(Number(value||0))}
function sourceName(value:string){return value==='partner'?uiText('合作产品'):uiText('自有产品')}
function rowKey(row:api.MoldSalesAnalyticsRow){return [row.source,row.productKey,row.modelCode,row.colorKey||row.colorCode].join(':')}
function filterProductsBySource(){if(source.value==='all')return;const allowedProducts=new Set(options.value.products.filter(item=>item.source===source.value).map(item=>item.productKey));const allowedColors=new Set(options.value.colors.filter(item=>item.sources.includes(source.value)).map(item=>item.filterKey));productKeys.value=productKeys.value.filter(key=>allowedProducts.has(key));colorKeys.value=colorKeys.value.filter(key=>allowedColors.has(key))}
async function load(){
 loading.value=true;error.value=''
 try{
  const result=await api.queryMoldSalesAnalytics({startDate:startDate.value,endDate:endDate.value,source:source.value,productKeys:productKeys.value,modelCodes:modelCodes.value,colorKeys:colorKeys.value,groupBy:groupBy.value})
  rows.value=result.rows;currentPage.value=1;loaded.value=true
 }catch(failure){error.value=failure instanceof Error?failure.message:uiText('多维统计读取失败，请重试')}
 finally{loading.value=false}
}
async function initialize(){
 loading.value=true;error.value=''
 try{options.value=await api.getMoldSalesAnalyticsOptions();if(!options.value.sources.includes('self'))source.value='partner';else if(!options.value.sources.includes('partner'))source.value='self';await load()}
 catch(failure){error.value=failure instanceof Error?failure.message:uiText('统计选项读取失败，请重试');loading.value=false}
}
onMounted(()=>void initialize())
</script>

<template>
 <section class="sales-analytics" v-loading="loading">
  <header class="analytics-header"><div><h2>{{uiText('多维销量统计')}}</h2><p>{{uiText('按已核验订单、产品、型号和 SKU 颜色组合查看销量。未关联颜色的订单保留在颜色待关联。')}}</p></div><el-button type="primary" :loading="loading" @click="load">{{uiText('查询统计')}}</el-button></header>
  <div class="analytics-filters">
   <label class="filter-field filter-source"><span>{{uiText('销量来源')}}</span><el-select v-model="source" :aria-label='uiText("销量来源")' @change="filterProductsBySource"><el-option v-if="options.sources.includes('all')||options.sources.length>1" value="all" :label='uiText("自有与合作")'/><el-option v-if="options.sources.includes('self')" value="self" :label='uiText("自有产品")'/><el-option v-if="options.sources.includes('partner')" value="partner" :label='uiText("合作产品")'/></el-select></label>
   <label class="filter-field filter-products"><span>{{uiText('产品')}}</span><el-select v-model="productKeys" multiple filterable clearable collapse-tags collapse-tags-tooltip :max-collapse-tags="1" :placeholder='uiText("全部产品")' :aria-label='uiText("产品筛选")'><el-option v-for="product in options.products.filter(item=>source==='all'||item.source===source)" :key="product.productKey" :value="product.productKey" :label="product.productName"/></el-select></label>
   <label class="filter-field filter-models"><span>{{uiText('型号')}}</span><el-select v-model="modelCodes" multiple filterable clearable collapse-tags collapse-tags-tooltip :max-collapse-tags="1" :placeholder='uiText("全部型号")' :aria-label='uiText("型号筛选")'><el-option v-for="model in options.models" :key="model.modelCode" :value="model.modelCode" :label="`${model.modelName} · ${model.modelCode}`"/></el-select></label>
   <label class="filter-field filter-colors"><span>{{uiText('颜色')}}</span><el-select v-model="colorKeys" multiple filterable clearable collapse-tags collapse-tags-tooltip :max-collapse-tags="1" :placeholder='uiText("全部颜色")' :aria-label='uiText("颜色筛选")'><el-option v-for="color in options.colors.filter(item=>source==='all'||item.sources.includes(source))" :key="color.filterKey" :value="color.filterKey" :label="color.colorCode?`${color.colorName} · ${color.colorCode}`:color.colorName"/></el-select></label>
   <label class="filter-field filter-dates"><span>{{uiText('订单业务日期')}}</span><el-date-picker v-model="dateRange" type="daterange" value-format="YYYY-MM-DD" :range-separator='uiText("至")' :start-placeholder='uiText("开始日期")' :end-placeholder='uiText("结束日期")' :aria-label='uiText("订单业务日期范围")' clearable unlink-panels/></label>
   <label class="filter-field filter-group"><span>{{uiText('统计维度')}}</span><el-select v-model="groupBy" multiple collapse-tags collapse-tags-tooltip :max-collapse-tags="1" :placeholder='uiText("选择分组维度")' :aria-label='uiText("分组维度")'><el-option value="product" :label='uiText("按产品")'/><el-option value="model" :label='uiText("按型号")'/><el-option value="color" :label='uiText("按颜色")'/></el-select></label>
  </div>
  <el-alert v-if="error" :title="error" type="error" :closable="false" show-icon/>
  <p class="analytics-note">{{uiText('成本金额、每件成本和回本计算位于销量与成本页签，按全周期销量计算。合作产品销量单独标注，不计入模具成本。')}}</p>
  <section v-if="loaded" class="analytics-summary"><div><span>{{uiText('筛选期间件数')}}</span><strong>{{amount(totalQuantity)}}</strong></div><div><span>{{uiText('统计结果行数')}}</span><strong>{{amount(rows.length)}}</strong></div><div><span>{{uiText('来源')}}</span><strong>{{source==='all'?uiText('自有与合作'):sourceName(source)}}</strong></div></section>
  <section v-if="rows.length" class="analytics-chart"><h3>{{uiText('销量排行')}}</h3><div v-for="row in rankedRows" :key="rowKey(row)" class="rank-row"><span :title="name(row)">{{name(row)}}<small>{{sourceName(row.source)}}</small></span><div class="rank-track"><i :style="{width:`${Math.max(2,Number(row.quantity||0)/maxQuantity*100)}%`}"/></div><strong>{{amount(row.quantity)}}</strong></div></section>
  <section v-if="rows.length" class="analytics-details">
   <div class="analytics-details-header"><h3>{{uiText('统计明细')}}</h3><span>{{uiText('共')}} {{amount(rows.length)}} {{uiText('条')}}</span></div>
   <el-table :data="visibleRows" border stripe class="analytics-table" :row-key="rowKey">
    <el-table-column label="来源" width="110"><template #default="scope">{{sourceName(scope.row.source)}}</template></el-table-column>
    <el-table-column label="产品" min-width="160"><template #default="scope">{{scope.row.productName||uiText('全部产品')}}</template></el-table-column>
    <el-table-column label="型号" min-width="150"><template #default="scope">{{scope.row.modelName||scope.row.modelCode||uiText('全部型号')}}</template></el-table-column>
    <el-table-column label="颜色" min-width="140"><template #default="scope">{{scope.row.colorName||scope.row.colorCode||uiText('全部颜色')}}</template></el-table-column>
    <el-table-column prop="orderCount" label="订单数" width="100" align="right"/>
    <el-table-column prop="lineCount" label="明细行" width="100" align="right"/>
    <el-table-column label="件数" width="120" align="right" sortable><template #default="scope">{{amount(scope.row.quantity)}}</template></el-table-column>
   </el-table>
   <el-pagination v-model:current-page="currentPage" v-model:page-size="pageSize" class="analytics-pagination" background layout="total, sizes, prev, pager, next, jumper" :page-sizes="[20,50,100]" :total="rows.length"/>
  </section>
  <el-empty v-else-if="loaded&&!loading" :description='uiText("当前条件下没有已核验的有效订单")'/>
 </section>
</template>

<style scoped>
.sales-analytics{height:100%;min-height:0;display:flex;flex-direction:column;gap:12px;padding:8px 6px 14px;overflow:auto;color:#29394d}.analytics-header{display:flex;align-items:center;justify-content:space-between;gap:16px}.analytics-header h2{margin:0;font-size:16px}.analytics-header p,.analytics-note{margin:4px 0 0;color:#6e7d91;font-size:12px;line-height:18px}.analytics-header :deep(.el-button){flex:none}.analytics-filters{display:grid;grid-template-columns:repeat(16,minmax(0,1fr));gap:10px 12px;padding:12px;border:1px solid #e4eaf0;border-radius:6px;background:#fff}.filter-field{display:flex;min-width:0;flex-direction:column;gap:5px;color:#63738a;font-size:12px}.filter-field>span{line-height:16px}.filter-field :deep(.el-select),.filter-field :deep(.el-date-editor){width:100%;min-width:0}.filter-source{grid-column:span 2}.filter-products,.filter-models,.filter-colors{grid-column:span 3}.filter-dates{grid-column:span 3}.filter-group{grid-column:span 2}.filter-field :deep(.el-select__wrapper),.filter-field :deep(.el-input__wrapper){min-height:34px}.analytics-note{padding:8px 10px;border-radius:4px;background:#f5f8fb}.analytics-summary{display:flex;gap:10px;flex-wrap:wrap}.analytics-summary>div{display:flex;flex-direction:column;gap:4px;min-width:140px;padding:10px 14px;border:1px solid #e4eaf0;border-radius:5px;background:#fff}.analytics-summary span{color:#738196;font-size:12px}.analytics-summary strong{font-size:18px;font-variant-numeric:tabular-nums}.analytics-chart{padding:10px 14px;border:1px solid #e4eaf0;border-radius:5px;background:#fff}.analytics-chart h3{margin:0 0 8px;font-size:14px}.rank-row{display:grid;grid-template-columns:minmax(150px,1.2fr) minmax(120px,2fr) 70px;align-items:center;gap:10px;padding:4px 0}.rank-row>span{overflow:hidden;text-overflow:ellipsis;white-space:nowrap;font-size:12px}.rank-row small{display:block;color:#8390a2;font-size:10px}.rank-row strong{text-align:right;font-size:12px;font-variant-numeric:tabular-nums}.rank-track{height:8px;border-radius:5px;background:#edf1f6;overflow:hidden}.rank-track i{display:block;height:100%;border-radius:inherit;background:linear-gradient(90deg,#67a8f4,#3478ce)}.analytics-table{width:100%}.analytics-pagination{align-self:flex-end;padding:4px 2px 0}
 .analytics-details{display:flex;flex:none;min-width:0;flex-direction:column;gap:7px}.analytics-details-header{display:flex;align-items:center;justify-content:space-between;gap:10px}.analytics-details-header h3{margin:0;font-size:14px}.analytics-details-header span{color:#718198;font-size:12px}.analytics-table{flex:none;overflow:visible}.analytics-table :deep(.el-table__inner-wrapper){height:auto}.analytics-table :deep(.el-table__body-wrapper){flex:none;height:auto;overflow:visible}.analytics-table :deep(.el-scrollbar),.analytics-table :deep(.el-scrollbar__wrap),.analytics-table :deep(.el-scrollbar__view){height:auto;overflow:visible}
@media(max-width:1280px){.analytics-filters{grid-template-columns:repeat(8,minmax(0,1fr))}.filter-source,.filter-group{grid-column:span 2}.filter-products,.filter-models,.filter-colors{grid-column:span 3}.filter-dates{grid-column:span 5}}
@media(max-width:700px){.analytics-header{align-items:flex-start}.analytics-filters{grid-template-columns:repeat(2,minmax(0,1fr));gap:9px;padding:10px}.filter-source,.filter-products,.filter-models,.filter-colors,.filter-group{grid-column:span 1}.filter-dates{grid-column:span 2}.analytics-pagination{align-self:stretch;justify-content:center;flex-wrap:wrap}.rank-row{grid-template-columns:minmax(90px,1fr) minmax(60px,1.2fr) 52px;gap:6px}.rank-row>span{white-space:normal;display:-webkit-box;-webkit-line-clamp:2;-webkit-box-orient:vertical}}
</style>
