<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { ArrowDown, ArrowUp, CopyDocument, Plus } from '@element-plus/icons-vue'
import { t as uiText } from '@/locales'
import {
  copyResearchFlowTemplate, getResearchFlowTemplateOptions, getResearchFlowTemplatesAdmin,
  publishResearchFlowTemplate, saveResearchFlowTemplate, type ResearchFlowTemplateAdmin,
  type ResearchFlowTemplateAdminOptions, type ResearchFlowTemplateNode
} from '@/api/modules/productResearch'

const loading=ref(false),saving=ref(false),drawer=ref(false),editingId=ref<number>(),templates=ref<ResearchFlowTemplateAdmin[]>([])
const options=reactive<ResearchFlowTemplateAdminOptions>({owners:[],nodeTypes:[],systemActions:[],legacyStages:[]})
const form=reactive<{templateName:string;description:string;nodes:ResearchFlowTemplateNode[]}>({templateName:'',description:'',nodes:[]})
function standardNodes():ResearchFlowTemplateNode[]{return[
  {stepNo:1,nodeCode:'INIT_3D',name:'立项与画3D产品图',nodeType:'SYSTEM',systemAction:'INITIATIVE_3D',legacyStages:[1,2],description:'完成产品立项和3D产品图确认',ownerUserId:null,requiredMaterials:['立项资料','3D产品图']},
  {stepNo:2,nodeCode:'PRINT_SAMPLE',name:'3D打印与样品确认',nodeType:'SYSTEM',systemAction:'PRINT_SAMPLE',legacyStages:[3,4],description:'完成3D打印和样品确认',ownerUserId:null,requiredMaterials:['3D打印件','样品确认记录']},
  {stepNo:3,nodeCode:'MOLD_DESIGN',name:'模具设计与开模',nodeType:'SYSTEM',systemAction:'MOLD_DESIGN',legacyStages:[5,6],description:'完成模具设计和开模',ownerUserId:null,requiredMaterials:['模具设计资料','开模申请']},
  {stepNo:4,nodeCode:'PILOT',name:'试产',nodeType:'SYSTEM',systemAction:'PILOT',legacyStages:[7],description:'完成试产和验证',ownerUserId:null,requiredMaterials:['试产记录']},
  {stepNo:5,nodeCode:'MOLD_TRANSFER',name:'发模',nodeType:'SYSTEM',systemAction:'MOLD_TRANSFER',legacyStages:[8],description:'完成模具发运和交接',ownerUserId:null,requiredMaterials:['发运资料']}
]}
function newNode(stepNo:number):ResearchFlowTemplateNode{return{stepNo,nodeCode:`NODE_${stepNo}`,name:'新研发节点',nodeType:'MANUAL',systemAction:'',legacyStages:[],description:'',ownerUserId:null,requiredMaterials:[]}}
async function reload(){loading.value=true;try{const [rows,choice]=await Promise.all([getResearchFlowTemplatesAdmin(),getResearchFlowTemplateOptions()]);templates.value=rows;Object.assign(options,choice)}catch(error){ElMessage.error(error instanceof Error?error.message:uiText('研发流程模板加载失败'))}finally{loading.value=false}}
function newTemplate(){editingId.value=undefined;Object.assign(form,{templateName:'新品研发流程',description:'',nodes:standardNodes()});drawer.value=true}
function edit(row:ResearchFlowTemplateAdmin){editingId.value=row.templateId;Object.assign(form,JSON.parse(JSON.stringify(row)));drawer.value=true}
function move(index:number,delta:number){const target=index+delta;if(target<0||target>=form.nodes.length)return;const [node]=form.nodes.splice(index,1);form.nodes.splice(target,0,node!);form.nodes.forEach((value,i)=>value.stepNo=i+1)}
function addNode(){form.nodes.push(newNode(form.nodes.length+1))}
function removeNode(index:number){form.nodes.splice(index,1);form.nodes.forEach((value,i)=>value.stepNo=i+1)}
async function save(){if(saving.value)return;if(!form.templateName.trim()){ElMessage.warning(uiText('请填写流程名称'));return}if(form.nodes.length<1){ElMessage.warning(uiText('至少保留一个流程节点'));return}for(const node of form.nodes){node.nodeCode=node.nodeCode.trim().toUpperCase().replace(/[^A-Z0-9_]/g,'_');if(!node.name.trim()){ElMessage.warning(uiText('请填写全部节点名称'));return}if(node.nodeType==='SYSTEM'&&!node.systemAction){ElMessage.warning(uiText('请选择系统节点对应的研发能力'));return}}
  saving.value=true;try{const response=await saveResearchFlowTemplate({templateName:form.templateName,description:form.description,nodes:form.nodes.map((node,index)=>({...node,stepNo:index+1,requiredMaterials:(node.requiredMaterials||[]).map(value=>value.trim()).filter(Boolean)}))},editingId.value);editingId.value=response.templateId;ElMessage.success(uiText('新品研发流程草稿已保存'));await reload()}catch(error){ElMessage.error(error instanceof Error?error.message:uiText('流程模板保存失败'))}finally{saving.value=false}}
async function publish(row:ResearchFlowTemplateAdmin){try{await ElMessageBox.confirm(uiText('发布后，新建项目可选择该流程。已有项目继续使用保存的流程快照。'),uiText('发布研发流程'));await publishResearchFlowTemplate(row.templateId);ElMessage.success(uiText('研发流程已发布'));drawer.value=false;await reload()}catch(error){if(error!=='cancel'&&error!=='close')ElMessage.error(error instanceof Error?error.message:uiText('流程发布失败'))}}
async function copy(row:ResearchFlowTemplateAdmin){try{const draft=await copyResearchFlowTemplate(row.templateId);await reload();edit(draft)}catch(error){ElMessage.error(error instanceof Error?error.message:uiText('流程复制失败'))}}
onMounted(reload)
</script>

<template>
  <section class="research-flow-manager" v-loading="loading">
    <header class="actions"><div><h2>{{uiText('新品研发流程模板')}}</h2><p>{{uiText('独立配置新品开发阶段。项目创建时选择已发布模板，并固定保存所选版本。')}}</p></div><el-button type="primary" :icon="Plus" @click="newTemplate">{{uiText('新建流程')}}</el-button></header>
    <el-table :data="templates" border><el-table-column prop="templateName" :label='uiText("流程名称")' min-width="220"/><el-table-column prop="versionNo" :label='uiText("版本")' width="80"/><el-table-column :label='uiText("节点")' width="80"><template #default="scope">{{scope.row.nodes?.length||0}}</template></el-table-column><el-table-column :label='uiText("状态")' width="120"><template #default="scope"><el-tag :type="scope.row.status==='published'?'success':'info'">{{scope.row.status==='published'?uiText('已发布'):uiText('草稿')}}</el-tag><el-tag v-if="scope.row.defaultFlag" type="warning" class="default">{{uiText('默认')}}</el-tag></template></el-table-column><el-table-column prop="updatedAt" :label='uiText("更新时间")' min-width="170"/><el-table-column :label='uiText("操作")' width="210" fixed="right"><template #default="scope"><el-button link :disabled="scope.row.status!=='draft'" @click="edit(scope.row)">{{uiText('编辑')}}</el-button><el-button link :icon="CopyDocument" @click="copy(scope.row)">{{uiText('复制')}}</el-button><el-button v-if="scope.row.status==='draft'" link type="success" @click="publish(scope.row)">{{uiText('发布并设默认')}}</el-button></template></el-table-column></el-table>
  </section>
  <el-drawer v-model="drawer" :title="editingId?uiText('编辑新品研发流程'):uiText('新建新品研发流程')" size="min(980px,96vw)" :close-on-click-modal="false">
    <el-form label-position="top"><div class="grid"><el-form-item :label='uiText("流程名称")'><el-input v-model="form.templateName" maxlength="128"/></el-form-item><el-form-item :label='uiText("说明")'><el-input v-model="form.description" maxlength="1000"/></el-form-item></div>
      <header class="node-heading"><h3>{{uiText('开发节点配置')}}</h3><el-button :icon="Plus" @click="addNode">{{uiText('添加节点')}}</el-button></header>
      <article v-for="(node,index) in form.nodes" :key="node.nodeCode+'-'+index" class="node-card"><header><strong>{{uiText('节点')}} {{index+1}}</strong><div><el-button link :icon="ArrowUp" :disabled="index===0" @click="move(index,-1)"/><el-button link :icon="ArrowDown" :disabled="index===form.nodes.length-1" @click="move(index,1)"/><el-button link type="danger" @click="removeNode(index)">{{uiText('删除')}}</el-button></div></header>
	        <div class="grid"><el-form-item :label='uiText("节点名称")' required><el-input v-model="node.name" maxlength="128"/></el-form-item><el-form-item :label='uiText("节点编码")' required><el-input v-model="node.nodeCode" maxlength="96"/></el-form-item><el-form-item :label='uiText("节点类型")'><el-select v-model="node.nodeType" @change="node.systemAction='' "><el-option v-for="item in options.nodeTypes" :key="item.value" :label="item.label" :value="item.value"/></el-select></el-form-item><el-form-item v-if="node.nodeType==='SYSTEM'" :label='uiText("系统研发办理能力")' required><el-select v-model="node.systemAction"><el-option v-for="item in options.systemActions" :key="item.value" :label="item.label" :value="item.value"/></el-select></el-form-item><el-form-item :label='uiText("负责人")'><el-select v-model="node.ownerUserId" clearable filterable><el-option v-for="item in options.owners" :key="item.userId" :label="item.name" :value="item.userId"/></el-select></el-form-item><el-form-item :label='uiText("对应的系统研发阶段")' required><el-select v-model="node.legacyStages" multiple collapse-tags><el-option v-for="stage in options.legacyStages" :key="stage.value" :label="stage.label" :value="stage.value"/></el-select></el-form-item><el-form-item class="wide" :label='uiText("节点说明")'><el-input v-model="node.description" maxlength="1000"/></el-form-item><el-form-item class="wide" :label='uiText("必需资料，使用逗号分隔")'><el-input :model-value="node.requiredMaterials.join('，')" @update:model-value="(value: unknown)=>node.requiredMaterials=String(value||'').split(/[，,]/).map((item: string)=>item.trim()).filter(Boolean)"/></el-form-item></div>
      </article>
      <el-alert :title='uiText("每个节点须关联至少一个现有研发阶段，所有八项研发能力需要被流程完整覆盖。人工节点会在对应资料完成后由负责人登记完成。")' type="info" :closable="false"/>
    </el-form>
    <template #footer><el-button :loading="saving" @click="save">{{uiText('保存草稿')}}</el-button><el-button type="primary" :disabled="!editingId" @click="editingId&&templates.find(item=>item.templateId===editingId)&&publish(templates.find(item=>item.templateId===editingId)!)">{{uiText('发布并设默认')}}</el-button></template>
  </el-drawer>
</template>

<style scoped>
.research-flow-manager{display:flex;flex-direction:column;gap:12px}.actions,.node-heading,.node-card>header{display:flex;align-items:center;justify-content:space-between;gap:12px}.actions h2{margin:0;font-size:18px}.actions p{margin:4px 0;color:var(--el-text-color-secondary)}.default{margin-left:6px}.grid{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:0 16px}.wide{grid-column:1/-1}.node-heading{margin:6px 0}.node-heading h3{margin:0}.node-card{padding:12px;margin:10px 0;border:1px solid var(--el-border-color-light);border-radius:6px}.node-card>header{margin-bottom:8px}@media(max-width:700px){.grid{grid-template-columns:1fr}.wide{grid-column:auto}.actions{align-items:flex-start;flex-direction:column}}
</style>
