<script setup lang="ts">
import { computed,onMounted,reactive,ref,toRaw } from 'vue'
import { ElMessage,ElMessageBox } from 'element-plus'
import { Check,CopyDocument,Plus,Refresh,VideoPlay,View } from '@element-plus/icons-vue'
import PageContainer from '@/components/PageContainer/index.vue'
import ResearchFlowTemplateManager from './ResearchFlowTemplateManager.vue'
import MoldApprovalNodeEditor from './MoldApprovalNodeEditor.vue'
import { t as uiText } from '@/locales'
import { useUserStore } from '@/stores/user'
import { useRoute } from 'vue-router'
import { formatDateTime } from '@/utils/format'
import {
  copyMoldApprovalWorkflow,createMoldApprovalWorkflow,decideMoldApprovalTask,getMoldApprovalInstance,
  getMoldApprovalCc,getMoldApprovalOptions,getMoldApprovalTasks,getMoldApprovalWorkflows,publishMoldApprovalWorkflow,
  getMoldApprovalNotifications,retryMoldApprovalAction,retryMoldApprovalNotification,simulateMoldApprovalWorkflow,updateMoldApprovalWorkflow,type MoldApprovalAction,type MoldApprovalNode,
  type MoldApprovalSource,type MoldApprovalWorkflow
} from '@/api/modules/moldApproval'

type View='tasks'|'workflows'|'research'|'cc'
const route=useRoute()
const view=ref<View>(route.name==='MyMoldApprovalCc'||route.query.view==='cc'?'cc':route.query.view==='research'?'research':['workflow','workflows'].includes(String(route.query.view))?'workflows':'tasks'),loading=ref(false),saving=ref(false),drawer=ref(false),instanceVisible=ref(false),editingId=ref<number>(),tasks=ref<any[]>([]),ccItems=ref<any[]>([]),notifications=ref<any[]>([]),templates=ref<MoldApprovalWorkflow[]>([]),selectedInstance=ref<any>(),selectedSource=ref<MoldApprovalSource>('model'),readOnly=ref(false),simulationVisible=ref(false),simulation=ref<any>(),simulationCurrentStep=ref(1),simulationStatus=ref('pending'),simulationLocation=ref<'China'|'Mexico'>('China'),simulationWorkflow=ref<MoldApprovalWorkflow>()
const user=useUserStore(),canWrite=computed(()=>user.hasPermission('approval:write'))
const simulationApprovals=ref(0)
const options=reactive<{users:{userId:number;name:string}[];roles:{roleId:number;name:string}[];actions:{value:MoldApprovalAction;label:string}[];sources:{value:MoldApprovalSource;label:string}[]}>({users:[],roles:[],actions:[],sources:[]})
type WorkflowForm={sourceType:MoldApprovalSource;workflowName:string;description:string;nodes:MoldApprovalNode[]}
const form=reactive<WorkflowForm>({sourceType:'model',workflowName:'',description:'',nodes:[]})
const sourceLabel=computed(()=>options.sources.find(x=>x.value===selectedSource.value)?.label||selectedSource.value)
const visibleTemplates=computed(()=>templates.value.filter(x=>x.sourceType===selectedSource.value))
const applicationFormEntries=computed(()=>Object.entries(selectedInstance.value?.applicationForm||{}).map(([key,value])=>({key,label:applicationFieldLabel(key),value:formatApplicationValue(value)})))
function applicationFieldLabel(key:string){return ({productName:'产品名',productNameSpanishEnglish:'西语/英语名',model:'型号',networkType:'4G / 5G',holeType:'大孔或精孔',mobileFunction:'手机功能',tipo:'Tipo',priority:'紧急度',manufacturingLocation:'制造地',newModel:'是否为新型号',moldMarking:'模具印字',salesChannel:'销售渠道',phonePrice:'手机价格',website:'网站链接',remark:'其他备注',expectedDeliveryDate:'期望交付时间',samplePhotos:'样板/测试真机图片',testResults:'测试结果说明',keyPhotos:'关键图片',informationComplete:'信息是否填写完成',generatedCodes:'生成的编码',attachments:'附件'} as Record<string,string>)[key]||key}
function formatApplicationValue(value:unknown){if(value===null||value===undefined||value==='')return '—';if(typeof value==='string')return value;if(Array.isArray(value))return value.map(item=>typeof item==='string'?item:JSON.stringify(item)).join('、');if(typeof value==='object')return JSON.stringify(value);return String(value)}
function actionStatusLabel(status:string,waitingDependencyCount=0){if(waitingDependencyCount>0)return '等待 CRM SKU 同步';return ({pending:'待派发',running:'同步中',completed:'已完成',retry:'待重试',pending_review:'待核对',waiting_dependency:'等待 CRM SKU 同步',waiting_binding:'等待 CRM SKU 绑定'} as Record<string,string>)[status]||status}
function actionStatusType(status:string,waitingDependencyCount=0):'success'|'warning'|'info'|'danger'|'primary'{if(waitingDependencyCount>0)return 'warning';return ({pending:'info',running:'warning',completed:'success',retry:'warning',pending_review:'danger',waiting_dependency:'warning',waiting_binding:'warning'} as Record<string,'success'|'warning'|'info'|'danger'|'primary'>)[status]||'info'}
function newNode(stepNo:number):MoldApprovalNode{return{stepNo,nodeCode:`APPROVAL_${stepNo}`,nodeName:'审批节点',type:'approval',description:'',assigneeType:'USER',assigneeId:'',userIds:[],unresolvedNames:[],approvalMode:'ANY',actions:[]}}
function freshForm(source:MoldApprovalSource){editingId.value=undefined;readOnly.value=false;Object.assign(form,{sourceType:source,workflowName:source==='model'?'型号研发开模审批':'新品研发开模审批',description:'',nodes:[]});drawer.value=true}
function cloneWorkflow(row:MoldApprovalWorkflow):MoldApprovalWorkflow{return structuredClone(toRaw(row))}
function edit(row:MoldApprovalWorkflow){editingId.value=row.workflowId;readOnly.value=false;Object.assign(form,cloneWorkflow(row));drawer.value=true}
function inspectWorkflow(row:MoldApprovalWorkflow){editingId.value=row.workflowId;readOnly.value=true;Object.assign(form,cloneWorkflow(row));drawer.value=true}
function addNode(){form.nodes.push(newNode(form.nodes.length+1));form.nodes.forEach((node,index)=>node.stepNo=index+1)}
function removeNode(index:number){form.nodes.splice(index,1);form.nodes.forEach((node,i)=>node.stepNo=i+1)}
function nodeCount(nodes:MoldApprovalNode[]=[]):number{return nodes.reduce((total,node)=>total+1+(node.branches||[]).reduce((count,branch)=>count+nodeCount(branch.nodes),0),0)}
function validateNames(nodes:MoldApprovalNode[]):boolean{for(const node of nodes){if(!node.nodeCode?.trim()||!node.nodeName?.trim())return false;if(node.type==='approval'&&node.assigneeType==='ROLE'&&!node.assigneeId)return false;if(node.type==='condition'&&(node.branches||[]).some(branch=>!validateNames(branch.nodes)))return false}return true}
async function reload(){loading.value=true;try{if(view.value==='cc'){const cc=await getMoldApprovalCc();ccItems.value=cc.items;return}const [flows,pending,cc,messages]=await Promise.all([getMoldApprovalWorkflows(),getMoldApprovalTasks(),getMoldApprovalCc(),getMoldApprovalNotifications()]);templates.value=flows;tasks.value=pending.items;ccItems.value=cc.items;notifications.value=messages.items}catch(e){ElMessage.error(e instanceof Error?e.message:uiText('开模审批信息加载失败'))}finally{loading.value=false}}
async function save(){if(saving.value)return;if(!form.workflowName?.trim()){ElMessage.warning(uiText('请填写审批流程名称'));return}if(!validateNames(form.nodes)){ElMessage.warning(uiText('请补齐节点名称、节点编码和角色负责人'));return}
  saving.value=true;try{const payload={sourceType:form.sourceType,workflowName:form.workflowName,description:form.description,nodes:form.nodes};const saved=editingId.value?await updateMoldApprovalWorkflow(editingId.value,payload):await createMoldApprovalWorkflow(payload);editingId.value=saved.workflowId;Object.assign(form,saved);ElMessage.success(uiText('审批流程草稿已保存'));await reload()}finally{saving.value=false}}
async function publish(row?:MoldApprovalWorkflow){const id=row?.workflowId||editingId.value;if(!id)return;try{await ElMessageBox.confirm(uiText('发布后将作为该类开模申请的默认审批流程。已提交的申请继续使用原版本。'),uiText('发布审批流程'));const result=await publishMoldApprovalWorkflow(id);ElMessage.success(uiText('审批流程已发布并设为默认'));drawer.value=false;await reload();selectedSource.value=result.sourceType}catch(e){if(e!=='cancel'&&e!=='close')ElMessage.error(e instanceof Error?e.message:uiText('发布失败'))}}
async function copy(row:MoldApprovalWorkflow){const result=await copyMoldApprovalWorkflow(row.workflowId);await reload();edit(result)}
async function inspect(task:any){try{selectedInstance.value=await getMoldApprovalInstance(task.instanceId);instanceVisible.value=true}catch(e){ElMessage.error(e instanceof Error?e.message:uiText('审批详情加载失败'))}}
async function decide(task:any,decision:'approve'|'reject'){let comment='';if(decision==='reject'){try{const result=await ElMessageBox.prompt(uiText('请填写退回修改意见'),uiText('驳回申请'),{inputType:'textarea',inputPattern:/\S+/,inputErrorMessage:uiText('请填写退回原因')});comment=result.value.trim()}catch{return}}else{try{await ElMessageBox.confirm(uiText('确认通过当前审批节点？'),uiText('通过申请'))}catch{return}}try{selectedInstance.value=await decideMoldApprovalTask(task.taskId,decision,comment);ElMessage.success(decision==='approve'?uiText('审批已通过'):uiText('申请已退回申请人修改'));await reload()}catch(e){ElMessage.error(e instanceof Error?e.message:uiText('审批处理失败'))}}
async function retry(action:any){try{await retryMoldApprovalAction(action.actionEventId);ElMessage.success(uiText('外部动作已加入重试队列'));if(selectedInstance.value)selectedInstance.value=await getMoldApprovalInstance(selectedInstance.value.instanceId)}catch(e){ElMessage.error(e instanceof Error?e.message:uiText('重试失败'))}}
async function openNotification(row:any){try{selectedInstance.value=await getMoldApprovalInstance(row.instanceId);instanceVisible.value=true}catch(e){ElMessage.error(e instanceof Error?e.message:uiText('审批详情加载失败'))}}
async function retryNotification(row:any){try{await retryMoldApprovalNotification(row.notificationId);ElMessage.success(uiText('钉钉通知已加入 PLM 重试队列'));await reload()}catch(e){ElMessage.error(e instanceof Error?e.message:uiText('通知重试失败'))}}
function simulateWorkflow(row:MoldApprovalWorkflow){simulationWorkflow.value=row;simulation.value=undefined;simulationLocation.value='China';simulationCurrentStep.value=1;simulationApprovals.value=0;simulationStatus.value='pending';simulationVisible.value=true}
async function loadSimulation(){if(!simulationWorkflow.value)return;try{simulation.value=await simulateMoldApprovalWorkflow(simulationWorkflow.value.workflowId,simulationLocation.value);simulationCurrentStep.value=1;simulationApprovals.value=0;simulationStatus.value='pending'}catch(e){ElMessage.error(e instanceof Error?e.message:uiText('审批流程模拟失败'))}}
const simulationSteps=computed(()=>Array.isArray(simulation.value?.simulation?.steps)?simulation.value.simulation.steps:[])
const simulationCurrentNode=computed(()=>simulationSteps.value[simulationCurrentStep.value-1])
const simulationRequiredApprovals=computed(()=>Math.max(1,(simulationCurrentNode.value?.assigneeNames?.length||0)+(simulationCurrentNode.value?.unresolvedNames?.length||0)))
function approveSimulation(){if(simulationCurrentNode.value?.nodeType==='approval'&&simulationCurrentNode.value.approvalMode==='ALL'&&simulationApprovals.value+1<simulationRequiredApprovals.value){simulationApprovals.value+=1;return}simulationApprovals.value=0;if(simulationCurrentStep.value<simulationSteps.value.length)simulationCurrentStep.value+=1;else simulationStatus.value='approved'}
function rejectSimulation(){simulationStatus.value='rejected'}
onMounted(async()=>{
  if(view.value!=='cc'){
    try{Object.assign(options,await getMoldApprovalOptions())}
    catch(e){ElMessage.error(e instanceof Error?e.message:uiText('审批配置选项加载失败'))}
  }
  await reload()
})
</script>

<template>
  <PageContainer :title="view==='cc'?'我的审批抄送':'开模审批流程'" :description="view==='cc'?'查看抄送给我的开模申请，详情为只读。':'分别配置型号研发和新品研发的系统审批，审批实例会固定使用提交时发布的流程版本。'">
    <section class="approval-page" v-loading="loading">
      <header class="page-actions"><el-radio-group v-if="view!=='cc'" v-model="view"><el-radio-button label="tasks">我的审批任务</el-radio-button><el-radio-button label="workflows">开模审批流程</el-radio-button><el-radio-button label="research">新品研发流程</el-radio-button></el-radio-group><el-button v-if="view!=='research'" :icon="Refresh" @click="reload">刷新</el-button></header>
      <template v-if="view==='tasks'">
        <h3>我的审批任务</h3>
        <el-empty v-if="!tasks.length" description="当前没有待处理的系统开模审批" />
        <el-table v-else :data="tasks" border>
          <el-table-column prop="applicationId" label="申请编号" width="105"/><el-table-column prop="title" label="申请主题" min-width="180"/><el-table-column prop="model" label="型号" min-width="150"/><el-table-column prop="applicantName" label="申请人" width="120"/><el-table-column prop="nodeName" label="当前节点" width="160"/><el-table-column label="分派时间" min-width="165"><template #default="scope">{{formatDateTime(scope.row.createdAt)}}</template></el-table-column>
          <el-table-column label="操作" width="220" fixed="right"><template #default="scope"><el-button link type="primary" @click="inspect(scope.row)">详情</el-button><el-button link type="success" @click="decide(scope.row,'approve')">通过</el-button><el-button link type="danger" @click="decide(scope.row,'reject')">驳回</el-button></template></el-table-column>
        </el-table>
        <h3>抄送给我</h3>
        <el-empty v-if="!ccItems.length" description="暂无开模审批抄送" />
        <el-table v-else :data="ccItems" border><el-table-column prop="applicationId" label="申请编号" width="105"/><el-table-column prop="title" label="申请主题" min-width="180"/><el-table-column prop="model" label="型号" min-width="150"/><el-table-column prop="applicantName" label="申请人" width="120"/><el-table-column prop="nodeName" label="抄送节点" min-width="170"/><el-table-column label="时间" min-width="165"><template #default="scope">{{formatDateTime(scope.row.createdAt)}}</template></el-table-column><el-table-column label="操作" width="90"><template #default="scope"><el-button link type="primary" @click="inspect(scope.row)">只读查看</el-button></template></el-table-column></el-table>
        <h3 class="notifications-heading">我的系统通知</h3>
        <el-empty v-if="!notifications.length" description="暂无系统开模审批通知" />
        <el-table v-else :data="notifications" border><el-table-column prop="title" label="通知" min-width="190"/><el-table-column prop="message" label="内容" min-width="280" show-overflow-tooltip/><el-table-column label="时间" min-width="165"><template #default="scope">{{formatDateTime(scope.row.createdAt)}}</template></el-table-column><el-table-column label="状态" width="100"><template #default="scope"><el-tag :type="scope.row.status==='sent'?'success':'info'">{{scope.row.status==='sent'?'已发送':'已关闭'}}</el-tag></template></el-table-column><el-table-column label="操作" width="90"><template #default="scope"><el-button link type="primary" @click="openNotification(scope.row)">审批详情</el-button></template></el-table-column></el-table>
      </template>
      <template v-else-if="view==='cc'">
        <h3>抄送给我</h3>
        <el-empty v-if="!ccItems.length" description="暂无开模审批抄送" />
        <el-table v-else :data="ccItems" border><el-table-column prop="applicationId" label="申请编号" width="105"/><el-table-column prop="title" label="申请主题" min-width="180"/><el-table-column prop="model" label="型号" min-width="150"/><el-table-column prop="applicantName" label="申请人" width="120"/><el-table-column prop="nodeName" label="抄送节点" min-width="170"/><el-table-column label="时间" min-width="165"><template #default="scope">{{formatDateTime(scope.row.createdAt)}}</template></el-table-column><el-table-column label="操作" width="90"><template #default="scope"><el-button link type="primary" @click="inspect(scope.row)">只读查看</el-button></template></el-table-column></el-table>
      </template>
      <template v-else-if="view==='workflows'">
        <div class="source-tabs"><el-radio-group v-model="selectedSource"><el-radio-button v-for="source in options.sources" :key="source.value" :label="source.value">{{source.label}}</el-radio-button></el-radio-group><el-button v-if="canWrite" type="primary" :icon="Plus" @click="freshForm(selectedSource)">新建流程</el-button></div>
        <el-table :data="visibleTemplates" border><el-table-column prop="workflowName" label="流程名称" min-width="200"/><el-table-column prop="versionNo" label="版本" width="90"/><el-table-column label="节点数" width="90"><template #default="scope">{{nodeCount(scope.row.nodes)}}</template></el-table-column><el-table-column label="状态" width="110"><template #default="scope"><el-tag :type="scope.row.status==='published'?'success':'info'">{{scope.row.status==='published'?'已发布':'草稿'}}</el-tag><el-tag v-if="scope.row.defaultFlag" type="warning" class="default-tag">默认</el-tag></template></el-table-column><el-table-column label="更新时间" min-width="170"><template #default="scope">{{formatDateTime(scope.row.updatedAt)}}</template></el-table-column><el-table-column label="操作" width="390" fixed="right"><template #default="scope"><el-button link type="primary" :icon="View" @click="inspectWorkflow(scope.row)">查看</el-button><el-button v-if="canWrite && scope.row.status==='draft'" link @click="edit(scope.row)">编辑</el-button><el-button v-if="canWrite" link :icon="CopyDocument" @click="copy(scope.row)">复制并编辑</el-button><el-button link :icon="VideoPlay" @click="simulateWorkflow(scope.row)">模拟审批</el-button><el-button v-if="canWrite && scope.row.status==='draft'" link type="success" :icon="Check" @click="publish(scope.row)">发布并设默认</el-button></template></el-table-column></el-table>
      </template>
      <ResearchFlowTemplateManager v-else />
    </section>
    <el-drawer v-model="drawer" :title="readOnly?'查看开模审批流程':editingId?'编辑开模审批流程':'新建开模审批流程'" size="min(900px,96vw)" :close-on-click-modal="false">
      <el-form label-position="top" :disabled="readOnly"><div class="form-grid"><el-form-item label="流程来源"><el-select v-model="form.sourceType" :disabled="!!editingId"><el-option v-for="s in options.sources" :key="s.value" :label="s.label" :value="s.value"/></el-select></el-form-item><el-form-item label="流程名称"><el-input v-model="form.workflowName"/></el-form-item><el-form-item class="wide" label="说明"><el-input v-model="form.description" type="textarea"/></el-form-item></div>
        <section class="nodes"><header><h3>流程节点</h3><el-button v-if="!readOnly" :icon="Plus" @click="addNode">添加节点</el-button></header><el-empty v-if="!form.nodes.length" description="流程为空，可添加审批、抄送、条件分支或系统动作节点"/><MoldApprovalNodeEditor v-for="(node,index) in form.nodes" :key="node.nodeCode" :node="node" :index="index" :users="options.users" :roles="options.roles" :actions="options.actions" :read-only="readOnly" @remove="removeNode(index)"/></section>
      </el-form>
      <template #footer><el-button @click="drawer=false">{{readOnly?'关闭':'取消'}}</el-button><el-button v-if="!readOnly" :loading="saving" @click="save">保存草稿</el-button><el-button v-if="!readOnly" type="primary" :disabled="!editingId" @click="publish()">发布并设为默认</el-button></template>
    </el-drawer>
    <el-dialog v-model="simulationVisible" title="开模审批模拟" width="min(760px,94vw)">
      <template v-if="simulation">
        <el-alert :type="simulationStatus==='approved'?'success':simulationStatus==='rejected'?'error':'info'" :closable="false" :title="simulationStatus==='approved'?'模拟审批已完成':simulationStatus==='rejected'?'模拟审批已驳回':`当前模拟节点 ${simulationCurrentStep}`" />
        <el-timeline class="simulation-timeline">
          <el-timeline-item v-for="(step,index) in simulationSteps" :key="step.nodeCode" :type="simulationStatus==='rejected'&&index+1===simulationCurrentStep?'danger':index+1<simulationCurrentStep||simulationStatus==='approved'?'success':index+1===simulationCurrentStep?'primary':'info'">
            <strong>{{step.stepNo}}. {{step.nodeName}}</strong>
            <p v-if="step.nodeType==='approval'">审批规则：{{step.approvalMode==='ALL'?'全员通过':'任一人通过'}} · 审批人：{{(step.assigneeNames||[]).join('、')||'未匹配'}}</p>
            <p v-if="index+1===simulationCurrentStep&&step.nodeType==='approval'&&step.approvalMode==='ALL'">模拟已通过 {{simulationApprovals}} / {{simulationRequiredApprovals}} 人</p>
            <p v-else-if="step.nodeType==='cc'">抄送人：{{(step.assigneeNames||[]).join('、')||'未匹配'}}</p>
            <p v-else-if="step.nodeType==='action'">系统动作：{{(step.actions||[]).join('、')||'无'}}</p>
            <small v-if="step.unresolvedNames?.length">待配置：{{step.unresolvedNames.join('、')}}</small>
          </el-timeline-item>
        </el-timeline>
      </template>
      <template v-else>
        <el-form label-position="top"><el-form-item label="模拟申请制造地"><el-radio-group v-model="simulationLocation"><el-radio-button label="China"/><el-radio-button label="Mexico"/></el-radio-group></el-form-item></el-form>
      </template>
      <template #footer><el-button @click="simulationVisible=false">关闭</el-button><el-button v-if="!simulation" type="primary" @click="loadSimulation">预览该分支</el-button><template v-else><el-button v-if="simulationCurrentNode?.nodeType==='approval'&&simulationStatus==='pending'" type="danger" @click="rejectSimulation">模拟驳回</el-button><el-button v-if="simulationStatus==='pending'" type="primary" @click="approveSimulation">{{simulationCurrentNode?.nodeType==='approval'&&simulationCurrentNode.approvalMode==='ALL'&&simulationApprovals+1<simulationRequiredApprovals?`模拟一人通过（${simulationApprovals+1}/${simulationRequiredApprovals}）`:simulationCurrentStep<simulationSteps.length?'模拟通过并推进':'模拟完成流程'}}</el-button></template></template>
    </el-dialog>
    <el-drawer v-model="instanceVisible" title="审批详情" size="min(760px,94vw)" :destroy-on-close="false"><template v-if="selectedInstance"><el-descriptions border :column="1"><el-descriptions-item label="申请编号">{{selectedInstance.applicationId}}</el-descriptions-item><el-descriptions-item label="流程版本">{{selectedInstance.workflowSnapshot?.workflowName}} · V{{selectedInstance.workflowVersion}}</el-descriptions-item><el-descriptions-item label="审批状态">{{selectedInstance.status}}</el-descriptions-item></el-descriptions><h3>申请表单</h3><el-descriptions v-if="applicationFormEntries.length" border :column="1"><el-descriptions-item v-for="field in applicationFormEntries" :key="field.key" :label="field.label">{{field.value}}</el-descriptions-item></el-descriptions><el-empty v-else description="没有保存的表单内容" :image-size="64"/><h3>节点结果</h3><el-table :data="selectedInstance.tasks||[]" border><el-table-column prop="stepNo" label="节点" width="70"/><el-table-column prop="nodeName" label="名称"/><el-table-column prop="approverName" label="审批人"/><el-table-column prop="status" label="结果" width="100"/><el-table-column prop="comment" label="审批意见"/></el-table><h3>抄送记录</h3><el-table :data="selectedInstance.ccRecipients||[]" border><el-table-column prop="stepNo" label="节点" width="70"/><el-table-column prop="nodeName" label="节点名称"/><el-table-column prop="name" label="抄送人"/></el-table><h3>编码与外部同步动作</h3><el-table :data="selectedInstance.actions||[]" border><el-table-column prop="stepNo" label="节点" width="70"/><el-table-column prop="actionCode" label="动作"/><el-table-column label="状态" width="150"><template #default="scope"><el-tag :type="actionStatusType(scope.row.status,scope.row.waitingDependencyCount)">{{actionStatusLabel(scope.row.status,scope.row.waitingDependencyCount)}}</el-tag></template></el-table-column><el-table-column label="结果或错误"><template #default="scope">{{scope.row.lastError||(scope.row.waitingDependencyCount>0?'等待前置 CRM 成品 SKU 同步完成':'—')}}</template></el-table-column><el-table-column label="操作" width="90"><template #default="scope"><el-button v-if="view!=='cc'&&canWrite&&['retry','pending_review'].includes(scope.row.status)" link type="primary" @click="retry(scope.row)">重试</el-button></template></el-table-column></el-table><h3>通知投递</h3><el-table :data="selectedInstance.notifications||[]" border><el-table-column prop="eventType" label="事件"/><el-table-column prop="channel" label="渠道"/><el-table-column prop="status" label="状态"/><el-table-column prop="lastError" label="失败原因"/><el-table-column label="操作" width="90"><template #default="scope"><el-button v-if="view!=='cc'&&canWrite&&['failed','pending_review'].includes(scope.row.status)" link type="primary" @click="retryNotification(scope.row)">重试</el-button></template></el-table-column></el-table></template></el-drawer>
  </PageContainer>
</template>

<style scoped>
.approval-page{display:flex;flex-direction:column;gap:12px}.page-actions,.source-tabs,.nodes>header,.node-card>header{display:flex;align-items:center;justify-content:space-between;gap:8px}.source-tabs{margin-bottom:12px}.default-tag{margin-left:6px}.form-grid{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:0 16px}.form-grid .el-form-item{min-width:0}.form-grid .wide{grid-column:1/-1}.node-card{margin:10px 0;padding:12px;border:1px solid var(--el-border-color-light);border-radius:6px}.node-card>header{margin-bottom:8px}.nodes h3,.notifications h3{margin:12px 0 8px}.notifications{margin-top:18px}.simulation-timeline{margin:18px 0 4px}.simulation-timeline p{margin:5px 0;color:var(--el-text-color-secondary)}@media(max-width:700px){.form-grid{grid-template-columns:1fr}.form-grid .wide{grid-column:auto}.source-tabs{align-items:flex-start;flex-direction:column}}
</style>
