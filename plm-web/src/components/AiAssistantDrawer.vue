<script setup lang="ts">
import {computed,ref,watch,nextTick} from 'vue'
import {ElMessage} from 'element-plus'
import {ChatDotRound,Plus,Delete,Promotion} from '@element-plus/icons-vue'
import * as api from '@/api/modules/aiAssistant'

const props=defineProps<{modelValue:boolean}>()
const emit=defineEmits<{ 'update:modelValue':[value:boolean] }>()
const opened=computed({get:()=>props.modelValue,set:value=>emit('update:modelValue',value)})
const conversations=ref<api.AiConversation[]>([]),selectedId=ref(''),messages=ref<api.AiMessage[]>([])
const input=ref(''),loading=ref(false),sending=ref(false),error=ref(''),configured=ref(true)
const scrollArea=ref<HTMLElement>()
const capabilityName=(value?:string)=>value==='sales_analytics'?'销量分析':value==='knowledge'?'知识库':'对话'
function escapeHtml(value:string){return value.replace(/&/g,'&amp;').replace(/</g,'&lt;').replace(/>/g,'&gt;').replace(/"/g,'&quot;').replace(/'/g,'&#39;')}
function inlineMarkdown(value:string){return escapeHtml(value).replace(/`([^`]+)`/g,'<code>$1</code>').replace(/\*\*(.+?)\*\*/g,'<strong>$1</strong>').replace(/(^|[^*])\*([^*]+)\*(?!\*)/g,'$1<em>$2</em>')}
function renderMarkdown(markdown:string){
 const lines=markdown.replace(/\r/g,'').split('\n'),html:string[]=[];let listType='',paragraph:string[]=[],code:string[]=[],inCode=false
 const closeList=()=>{if(listType){html.push(`</${listType}>`);listType=''}}
 const flushParagraph=()=>{if(paragraph.length){html.push(`<p>${paragraph.map(inlineMarkdown).join('<br>')}</p>`);paragraph=[]}}
 const flushCode=()=>{if(code.length){html.push(`<pre><code>${escapeHtml(code.join('\n'))}</code></pre>`);code=[]}}
 const tableCells=(line:string)=>line.trim().replace(/^\|/,'').replace(/\|$/,'').split('|').map(cell=>cell.trim())
 for(let index=0;index<lines.length;index++){
  const line=lines[index]||'',trimmed=line.trim()
  if(trimmed.startsWith('```')){flushParagraph();closeList();if(inCode)flushCode();inCode=!inCode;continue}
  if(inCode){code.push(line);continue}
  if(!trimmed){flushParagraph();closeList();continue}
  if(trimmed.startsWith('|')&&trimmed.endsWith('|')){
   flushParagraph();closeList();const table=[trimmed];let next=index+1
   while(next<lines.length&&(lines[next]||'').trim().startsWith('|')&&(lines[next]||'').trim().endsWith('|'))table.push((lines[next++]||'').trim())
   index=next-1;const cells=table.map(tableCells),hasHeader=cells.length>1&&cells[1]?.every(cell=>/^:?-{3,}:?$/.test(cell.replace(/ /g,'')))
   const body=hasHeader?cells.slice(2):cells.slice(1),head=hasHeader?`<thead><tr>${cells[0]!.map(cell=>`<th>${inlineMarkdown(cell)}</th>`).join('')}</tr></thead>`:''
   html.push(`<div class="markdown-table-wrap"><table>${head}<tbody>${body.map(row=>`<tr>${row.map(cell=>`<td>${inlineMarkdown(cell)}</td>`).join('')}</tr>`).join('')}</tbody></table></div>`);continue
  }
  const heading=trimmed.match(/^(#{1,3})\s+(.+)$/)
  if(heading){flushParagraph();closeList();const level=Math.min(heading[1]!.length+1,4);html.push(`<h${level}>${inlineMarkdown(heading[2]!)}</h${level}>`);continue}
  const item=trimmed.match(/^[-*+]\s+(.+)$/),numbered=trimmed.match(/^\d+[.)]\s+(.+)$/)
  if(item||numbered){flushParagraph();const type=item?'ul':'ol';if(listType&&listType!==type)closeList();if(!listType){listType=type;html.push(`<${type}>`)}html.push(`<li>${inlineMarkdown((item||numbered)![1]!)}</li>`);continue}
  if(/^[-*_]{3,}$/.test(trimmed)){flushParagraph();closeList();html.push('<hr>');continue}
  if(trimmed.startsWith('> ')){flushParagraph();closeList();html.push(`<blockquote>${inlineMarkdown(trimmed.slice(2))}</blockquote>`);continue}
  closeList();paragraph.push(trimmed)
 }
 flushParagraph();closeList();flushCode();return html.join('')
}
async function refreshConversations(){conversations.value=await api.getAiConversations();if(!conversations.value.some(item=>item.conversationId===selectedId.value))selectedId.value=conversations.value[0]?.conversationId||''}
async function selectConversation(id:string){selectedId.value=id;loading.value=true;error.value='';try{const result=await api.getAiMessages(id);messages.value=result.messages;await scrollBottom()}catch(failure){error.value=failure instanceof Error?failure.message:'会话读取失败'}finally{loading.value=false}}
async function createConversation(){try{const item=await api.createAiConversation();conversations.value=[item,...conversations.value];await selectConversation(item.conversationId)}catch(failure){error.value=failure instanceof Error?failure.message:'无法新建会话'}}
async function send(){
 const text=input.value.trim();if(!text||sending.value)return
 if(!selectedId.value)await createConversation()
 if(!selectedId.value)return
 const id=selectedId.value;sending.value=true;error.value='';messages.value.push({role:'user',content:text});input.value='';await scrollBottom()
 try{const result=await api.sendAiMessage(id,text);messages.value.push(result);await refreshConversations();selectedId.value=id;await scrollBottom()}
 catch(failure){error.value=failure instanceof Error?failure.message:'助手暂时无法回答，请重试'}
 finally{sending.value=false}
}
async function removeConversation(item:api.AiConversation){
 try{await api.deleteAiConversation(item.conversationId);conversations.value=conversations.value.filter(row=>row.conversationId!==item.conversationId);if(selectedId.value===item.conversationId){selectedId.value='';messages.value=[];if(conversations.value[0])await selectConversation(conversations.value[0].conversationId)}}catch(failure){error.value=failure instanceof Error?failure.message:'删除会话失败'}
}
async function scrollBottom(){await nextTick();if(scrollArea.value)scrollArea.value.scrollTop=scrollArea.value.scrollHeight}
async function initialize(){error.value='';try{const status=await api.getAiAssistantStatus();configured.value=status.enabled&&status.modelConfigured&&status.apiKeyConfigured;if(configured.value){await refreshConversations();if(selectedId.value)await selectConversation(selectedId.value)}}catch(failure){configured.value=false;error.value=failure instanceof Error?failure.message:'助手状态读取失败'}}
watch(()=>props.modelValue,open=>{if(open)void initialize()})
</script>

<template>
 <el-drawer v-model="opened" class="plm-ai-drawer" :title="'PLM AI 助手'" size="min(66.6667vw,1200px)" :append-to-body="true">
  <div class="assistant-layout">
   <aside class="conversation-list"><el-button class="new-conversation" :icon="Plus" @click="createConversation">新建会话</el-button><div v-for="item in conversations" :key="item.conversationId" class="conversation-item" :class="{'is-selected':selectedId===item.conversationId}" role="button" tabindex="0" @click="selectConversation(item.conversationId)" @keydown.enter.prevent="selectConversation(item.conversationId)"><span>{{item.title}}</span><el-button text :icon="Delete" aria-label="删除会话" @click.stop="removeConversation(item)"/></div></aside>
   <main class="assistant-chat">
    <section ref="scrollArea" class="message-list" v-loading="loading">
     <div v-if="!configured" class="assistant-empty"><el-icon><ChatDotRound/></el-icon><strong>助手暂不可用</strong><span>请联系管理员检查系统管理中的 AI 助手配置。</span></div>
     <div v-else-if="!messages.length&&!loading" class="assistant-empty"><el-icon><ChatDotRound/></el-icon><strong>可以直接问我</strong><span>我能查询 PLM 销量、分析产品和颜色表现，也能进行普通对话。</span></div>
     <article v-for="(message,index) in messages" :key="message.messageId||index" class="message" :class="`message--${message.role}`">
      <small>{{message.role==='user'?'你':`PLM AI 助手 · ${capabilityName(message.capability)}`}}</small><div class="message-markdown" v-html="message.role==='user'?escapeHtml(message.content).replace(/\n/g,'<br>'):renderMarkdown(message.content)"/>
      <section v-if="message.evidence?.length" class="message-evidence"><div v-for="(item,evidenceIndex) in message.evidence" :key="evidenceIndex"><strong>{{item.type==='knowledge'?'知识库来源':'销量统计依据'}}</strong><span v-if="item.fileName">{{item.fileName}}</span><span v-else>{{item.startDate||'全部日期'}}{{item.endDate?` 至 ${item.endDate}`:''}} · {{item.rowCount}} 组结果</span><small v-if="item.excerpt">{{item.excerpt}}</small></div></section>
     </article>
     <p v-if="sending" class="typing">正在整理回答…</p>
    </section>
    <el-alert v-if="error" :title="error" type="error" :closable="false"/>
    <div class="composer"><el-input v-model="input" type="textarea" :rows="2" resize="none" :disabled="!configured||sending" placeholder="输入问题，Enter 发送，Shift+Enter 换行" @keydown.enter.exact.prevent="send"/><el-button class="send-button" size="small" type="primary" :icon="Promotion" :loading="sending" :disabled="!configured||!input.trim()" @click="send">发送</el-button></div>
   </main>
  </div>
 </el-drawer>
</template>

<style scoped>
.assistant-layout{display:flex;height:100%;min-height:0;gap:12px}.conversation-list{display:flex;flex:0 0 220px;flex-direction:column;gap:5px;min-height:0;padding:0 8px 0 0;border-right:1px solid #e6ebf2;overflow:auto}.new-conversation{width:100%;margin-bottom:4px}.conversation-item{display:flex;align-items:center;justify-content:space-between;gap:6px;width:100%;min-height:38px;padding:5px 7px;border:0;border-radius:4px;background:transparent;color:#42536a;text-align:left;cursor:pointer}.conversation-item span{min-width:0;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}.conversation-item:hover,.conversation-item.is-selected{background:#eef4fb;color:#2265ad}.assistant-chat{display:flex;flex:1;flex-direction:column;gap:9px;min-width:0;min-height:0}.message-list{display:flex;flex:1;flex-direction:column;gap:12px;min-height:0;overflow:auto;padding:8px}.assistant-empty{display:flex;flex:1;align-items:center;justify-content:center;flex-direction:column;gap:8px;color:#728198;text-align:center}.assistant-empty :deep(.el-icon){font-size:30px;color:#4d8ed2}.assistant-empty strong{color:#33485f;font-size:15px}.assistant-empty span{max-width:350px;font-size:12px;line-height:19px}.message{max-width:94%;padding:10px 12px;border:1px solid #e5ebf2;border-radius:7px;background:#fff;overflow-wrap:anywhere}.message--user{align-self:flex-end;border-color:#d8e9fa;background:#f2f8ff}.message--assistant{align-self:flex-start}.message>small{color:#76859a}.message-markdown{margin-top:5px;color:#29394d;font-size:13px;line-height:1.65}.message-markdown :deep(p){margin:0 0 9px}.message-markdown :deep(p:last-child){margin-bottom:0}.message-markdown :deep(h2),.message-markdown :deep(h3),.message-markdown :deep(h4){margin:11px 0 6px;color:#24384e;line-height:1.4}.message-markdown :deep(h2){font-size:16px}.message-markdown :deep(h3){font-size:14px}.message-markdown :deep(ul),.message-markdown :deep(ol){margin:4px 0 10px;padding-left:21px}.message-markdown :deep(li){margin:3px 0}.message-markdown :deep(strong){color:#213d5a}.message-markdown :deep(code){padding:1px 4px;border-radius:3px;background:#f1f4f8;font-family:ui-monospace,monospace;font-size:.92em}.message-markdown :deep(pre){overflow:auto;padding:9px;border-radius:5px;background:#f5f7fa}.message-markdown :deep(pre code){padding:0;background:transparent}.message-markdown :deep(blockquote){margin:6px 0;padding-left:10px;border-left:2px solid #9bb9d8;color:#66778c}.message-markdown :deep(hr){border:0;border-top:1px solid #e5ebf2}.markdown-table-wrap{max-width:100%;overflow-x:auto;margin:6px 0 10px}.message-markdown :deep(table){width:100%;border-collapse:collapse;font-size:12px;white-space:nowrap}.message-markdown :deep(th),.message-markdown :deep(td){padding:5px 8px;border:1px solid #e1e7ee;text-align:left}.message-markdown :deep(th){background:#f5f8fb;color:#43546a}.message-evidence{display:flex;flex-direction:column;gap:6px;margin-top:9px}.message-evidence>div{display:flex;flex-direction:column;gap:3px;padding:7px;border-left:2px solid #6b9fd8;background:#f7f9fc;font-size:11px}.message-evidence small{max-height:72px;overflow:auto;color:#78869a;white-space:pre-wrap}.typing{align-self:flex-start;margin:0;color:#71819a;font-size:12px}.composer{display:flex;align-items:flex-end;gap:8px;padding-top:8px;border-top:1px solid #e8edf3}.composer .el-input{flex:1}.composer .send-button{height:34px;min-width:72px;padding:0 13px}.assistant-layout{min-height:0}.plm-ai-drawer :deep(.el-drawer__body){min-height:0;overflow:hidden}
@media(max-width:800px){.plm-ai-drawer :deep(.el-drawer){width:96vw!important}}
@media(max-width:600px){.conversation-list{flex-basis:120px}.composer{align-items:stretch;flex-direction:column}.composer .el-button{height:34px;align-self:flex-end}.message{max-width:100%}}
</style>
