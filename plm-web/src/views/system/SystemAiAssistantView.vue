<script setup lang="ts">
import {onMounted,reactive,ref} from 'vue'
import {ElMessage,ElMessageBox} from 'element-plus'
import * as api from '@/api/modules/aiAssistant'

const tab=ref('configuration'),loading=ref(false),saving=ref(false),testing=ref(false),uploading=ref(false),page=ref(1)
const knowledge=ref<api.AiKnowledgeDocument[]>([]),usage=ref<api.AiUsage>(),logs=ref<api.AiLogs>()
const fileInput=ref<HTMLInputElement>()
const form=reactive<api.AiAssistantConfigInput>({enabled:false,provider:'openai-compatible',baseUrl:'',model:'',apiKey:'',clearApiKey:false,temperature:0.2,maxTokens:2048,timeoutSeconds:60,retryCount:0,systemPrompt:'你是 PLM 产品研发协同平台的 AI 助手。回答要清楚、简洁，涉及销量时只依据系统提供的统计结果，不推测缺失的产品、型号、颜色或订单身份。用户要求普通聊天时正常对话。',enableKnowledge:true,enableSalesAnalytics:true})
const apiKeyConfigured=ref(false)
async function load(){
 loading.value=true
 try{
  const [config,docs,statistics,callLogs]=await Promise.all([api.getAiAssistantConfig(),api.getAiKnowledge(),api.getAiUsage(),api.getAiLogs(page.value,50)])
  Object.assign(form,{...config,apiKey:'',clearApiKey:false});apiKeyConfigured.value=config.apiKeyConfigured;knowledge.value=docs.documents;usage.value=statistics;logs.value=callLogs
 }catch(failure){ElMessage.error(failure instanceof Error?failure.message:'AI 助手配置读取失败')}
 finally{loading.value=false}
}
async function save(){
 saving.value=true
 try{const result=await api.saveAiAssistantConfig({...form,apiKey:form.apiKey,clearApiKey:form.clearApiKey});Object.assign(form,{...result,apiKey:'',clearApiKey:false});apiKeyConfigured.value=result.apiKeyConfigured;ElMessage.success('AI 助手配置已保存')}
 catch(failure){ElMessage.error(failure instanceof Error?failure.message:'配置保存失败')}
 finally{saving.value=false}
}
function onClearKeyChanged(value:boolean){if(value)form.apiKey=''}
async function testConnection(){testing.value=true;try{const result=await api.testAiAssistantConfig({...form});if(result.ok)ElMessage.success(result.message);else ElMessage.warning(result.message)}catch(failure){ElMessage.error(failure instanceof Error?failure.message:'模型测试失败')}finally{testing.value=false}}
async function upload(){
 const file=fileInput.value?.files?.[0];if(!file)return
 uploading.value=true
 try{await api.uploadAiKnowledge(file);if(fileInput.value)fileInput.value.value='';await load();tab.value='knowledge';ElMessage.success('知识库文件已上传，当前为草稿')}
 catch(failure){ElMessage.error(failure instanceof Error?failure.message:'文件上传失败')}
 finally{uploading.value=false}
}
async function publish(document:api.AiKnowledgeDocument){
 try{await api.setAiKnowledgePublished(document.documentId,document.status!=='published');await load()}
 catch(failure){ElMessage.error(failure instanceof Error?failure.message:'知识库状态更新失败')}
}
async function remove(document:api.AiKnowledgeDocument){
 try{await ElMessageBox.confirm(`删除“${document.fileName}”？已发布内容将不再参与回答。`,'删除知识库文件',{type:'warning'});await api.deleteAiKnowledge(document.documentId);await load()}
 catch(failure){if(failure!=='cancel'&&failure!=='close')ElMessage.error(failure instanceof Error?failure.message:'知识库删除失败')}
}
async function loadLogs(nextPage=page.value){page.value=nextPage;try{logs.value=await api.getAiLogs(page.value,50)}catch(failure){ElMessage.error(failure instanceof Error?failure.message:'调用日志读取失败')}}
const tokens=(row:api.AiLogs['items'][number])=>row.inputTokens+row.outputTokens
onMounted(()=>void load())
</script>

<template>
 <section class="ai-admin" v-loading="loading">
  <header class="admin-heading"><div><h1>AI 助手</h1><p>配置模型连接、开放助手能力并查看使用情况。</p></div><div class="heading-actions"><el-button :loading="testing" @click="testConnection">测试连接</el-button><el-button type="primary" :loading="saving" @click="save">保存配置</el-button></div></header>
  <el-tabs v-model="tab" class="admin-tabs">
   <el-tab-pane label="配置与能力" name="configuration">
    <div class="config-grid">
     <el-card shadow="never" class="model-card"><template #header><strong>模型连接</strong></template>
      <el-form label-position="top" class="model-form">
       <el-form-item label="助手状态"><el-switch v-model="form.enabled" active-text="启用" inactive-text="停用"/></el-form-item>
       <el-form-item label="模型提供方"><el-select v-model="form.provider"><el-option label="OpenAI Compatible" value="openai-compatible"/><el-option label="Anthropic" value="anthropic"/><el-option label="Responses API" value="responses"/></el-select></el-form-item>
       <el-form-item label="API 地址"><el-input v-model="form.baseUrl" placeholder="https://api.openai.com/v1"/></el-form-item>
       <el-form-item label="模型名称"><el-input v-model="form.model" placeholder="模型名称"/></el-form-item>
       <el-form-item :label="apiKeyConfigured?'API 密钥（留空保留已配置密钥）':'API 密钥'"><el-input v-model="form.apiKey" type="password" show-password autocomplete="new-password" placeholder="密钥在服务端加密保存"/><el-checkbox v-if="apiKeyConfigured" v-model="form.clearApiKey" @change="onClearKeyChanged">清除已保存密钥</el-checkbox></el-form-item>
       <div class="model-limits"><el-form-item label="温度"><el-input-number v-model="form.temperature" :min="0" :max="2" :step="0.1"/></el-form-item><el-form-item label="最大输出 Token"><el-input-number v-model="form.maxTokens" :min="128" :max="32768" :step="128"/></el-form-item><el-form-item label="超时（秒）"><el-input-number v-model="form.timeoutSeconds" :min="5" :max="180"/></el-form-item><el-form-item label="失败重试"><el-input-number v-model="form.retryCount" :min="0" :max="3"/></el-form-item></div>
      </el-form>
     </el-card>
     <el-card shadow="never"><template #header><strong>能力卡片</strong></template>
      <div class="capability-card"><div><strong>普通对话</strong><p>通用 PLM 助手对话和连续追问。</p></div><el-tag type="success">随助手启用</el-tag></div>
      <div class="capability-card"><div><strong>已发布知识库</strong><p>按匹配内容检索已发布的 SOP 和系统说明，并返回来源。</p></div><el-switch v-model="form.enableKnowledge"/></div>
      <div class="capability-card"><div><strong>销量统计分析</strong><p>解析产品、型号、颜色和日期条件，通过 PLM 统计接口查询。</p></div><el-switch v-model="form.enableSalesAnalytics"/></div>
     </el-card>
     <el-card shadow="never" class="prompt-card"><template #header><strong>系统提示词</strong></template><el-input v-model="form.systemPrompt" type="textarea" :rows="9" maxlength="12000" show-word-limit/></el-card>
    </div>
   </el-tab-pane>
   <el-tab-pane label="知识库" name="knowledge">
    <div class="knowledge-tools"><span>支持 TXT、Markdown、PDF 和 DOCX，上传后需发布才会参与问答。</span><input ref="fileInput" type="file" accept=".txt,.md,.markdown,.pdf,.docx" @change="upload"/><el-button :loading="uploading" @click="fileInput?.click()">上传文件</el-button></div>
    <el-table :data="knowledge" border empty-text="还没有知识库文件"><el-table-column prop="fileName" label="文件" min-width="220"/><el-table-column prop="fileType" label="格式" width="90"/><el-table-column prop="textLength" label="文本长度" width="110"/><el-table-column prop="status" label="状态" width="100"><template #default="scope"><el-tag :type="scope.row.status==='published'?'success':'info'">{{scope.row.status==='published'?'已发布':'草稿'}}</el-tag></template></el-table-column><el-table-column prop="updatedAt" label="更新时间" min-width="170"/><el-table-column label="操作" width="170"><template #default="scope"><el-button link type="primary" @click="publish(scope.row)">{{scope.row.status==='published'?'撤回发布':'发布'}}</el-button><el-button link type="danger" @click="remove(scope.row)">删除</el-button></template></el-table-column></el-table>
   </el-tab-pane>
   <el-tab-pane label="使用统计与日志" name="logs">
    <div v-if="usage" class="usage-grid"><div><span>调用次数</span><strong>{{usage.totals.calls||0}}</strong></div><div><span>成功</span><strong>{{usage.totals.successes||0}}</strong></div><div><span>失败</span><strong>{{usage.totals.failures||0}}</strong></div><div><span>Token 总量</span><strong>{{(usage.totals.inputTokens||0)+(usage.totals.outputTokens||0)}}</strong></div><div><span>平均耗时</span><strong>{{usage.totals.averageDurationMs||0}} ms</strong></div></div>
    <div v-if="usage?.byCapability.length" class="capability-usage"><el-tag v-for="item in usage.byCapability" :key="item.capability" effect="plain">{{item.capability}} · {{item.calls}} 次 · {{item.tokens}} tokens</el-tag></div>
    <el-table :data="logs?.items||[]" border empty-text="还没有调用记录"><el-table-column prop="createdAt" label="时间" min-width="175"/><el-table-column prop="username" label="用户" width="120"/><el-table-column prop="capability" label="能力" width="135"/><el-table-column prop="provider" label="提供方" width="145"/><el-table-column prop="model" label="模型" min-width="130"/><el-table-column label="Token" width="110" align="right"><template #default="scope">{{scope.row.inputTokens}} / {{scope.row.outputTokens}}</template></el-table-column><el-table-column label="耗时" width="90" align="right"><template #default="scope">{{scope.row.durationMs}} ms</template></el-table-column><el-table-column label="结果" width="85"><template #default="scope"><el-tag :type="scope.row.outcome==='success'?'success':'danger'">{{scope.row.outcome==='success'?'成功':'失败'}}</el-tag></template></el-table-column></el-table>
    <el-pagination v-if="(logs?.totalElements||0)>50" class="logs-pagination" :current-page="page" :page-size="50" :total="logs?.totalElements||0" layout="prev,pager,next" @current-change="loadLogs"/>
   </el-tab-pane>
  </el-tabs>
 </section>
</template>

<style scoped>
.ai-admin{height:100%;min-height:0;display:flex;flex-direction:column;gap:10px}.admin-heading{display:flex;align-items:center;justify-content:space-between;gap:12px}.admin-heading h1{margin:0;font-size:18px}.admin-heading p{margin:4px 0 0;color:#748196;font-size:12px}.heading-actions{display:flex;gap:8px}.admin-tabs{flex:1;min-height:0;display:flex;flex-direction:column}.admin-tabs :deep(.el-tabs__content){flex:1;min-height:0;overflow:auto}.admin-tabs :deep(.el-tab-pane){min-height:100%}.config-grid{display:grid;grid-template-columns:minmax(0,1fr) minmax(300px,.8fr);gap:12px}.model-form :deep(.el-select),.model-form :deep(.el-input){width:100%}.model-limits{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:0 12px}.model-limits :deep(.el-input-number){width:100%}.capability-card{display:flex;align-items:center;justify-content:space-between;gap:15px;padding:15px 0;border-bottom:1px solid #e9edf2}.capability-card:first-of-type{padding-top:4px}.capability-card:last-child{border-bottom:0}.capability-card p{margin:5px 0 0;color:#758297;font-size:12px;line-height:18px}.prompt-card{grid-column:1/-1}.knowledge-tools{display:flex;align-items:center;justify-content:flex-end;gap:12px;margin:0 0 12px;color:#718096;font-size:12px}.knowledge-tools input{display:none}.usage-grid{display:grid;grid-template-columns:repeat(5,minmax(100px,1fr));gap:10px;margin:4px 0 12px}.usage-grid>div{display:flex;flex-direction:column;gap:6px;padding:12px;border:1px solid #e6ebf1;border-radius:5px;background:#fff}.usage-grid span{color:#738198;font-size:12px}.usage-grid strong{font-size:18px}.capability-usage{display:flex;gap:7px;flex-wrap:wrap;margin:8px 0 12px}.logs-pagination{justify-content:flex-end;margin:12px 0}
@media(max-width:850px){.config-grid{grid-template-columns:minmax(0,1fr)}.prompt-card{grid-column:auto}.usage-grid{grid-template-columns:repeat(2,minmax(0,1fr))}.knowledge-tools{align-items:flex-start;flex-wrap:wrap}}
</style>
