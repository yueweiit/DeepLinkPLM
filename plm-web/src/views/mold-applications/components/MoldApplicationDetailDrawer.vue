<script setup lang="ts">
import { t as uiText } from '@/locales'
import { computed,onBeforeUnmount,reactive,ref,watch } from 'vue'
import { ElMessage,ElMessageBox } from 'element-plus'
import { useRouter } from 'vue-router'
import { useWindowSize } from '@vueuse/core'
import { useUserStore } from '@/stores/user'
import { useCollaborationWorkspace } from '@/stores/collaborationWorkspace'
import * as api from '@/api/modules/moldApplications'
import SharedCompatiblePhoneSelector from '@/views/mold/components/SharedCompatiblePhoneSelector.vue'
import type { CompatiblePhone } from '@/types/molds'
import { phoneMemberName } from '@/utils/phoneMembers'
import { moldHandlerName } from '@/utils/moldApplicationHandlers'
import MoldApplicationFile from './MoldApplicationFile.vue'
import {holeTypeNames} from '@/utils/engineeringPlan'
import '../application-drawer.scss'
const props=defineProps<{options?:api.MoldOptions;projectId?:number|null;researchHost?:boolean}>()
const emit=defineEmits<{changed:[row:api.MoldApplication];deleted:[id:number];edit:[row:api.MoldApplication];'other-phone':[projectId:number];error:[message:string]}>()
const user=useUserStore(),workspace=useCollaborationWorkspace(),router=useRouter(),{width:viewportWidth}=useWindowSize()
const localOptions=ref<api.MoldOptions>(),options=computed(()=>localOptions.value||props.options)
const detail=ref<api.MoldApplication>(),drawer=ref(false),loading=ref(false),busy=ref(false),error=ref(''),deletingId=ref<number|null>(null)
const registrationOpen=ref(false),registrationCodes=ref(''),registrationReason=ref(''),registrationSaveCombination=ref(false),registrationPhoneModelIds=ref<number[]>([]),registrationMoldCodeBasePhoneModelId=ref<number|null>(null)
let detailEpoch=0
const selectedId=ref<number>(),expectedProject=ref<number>()
const hasHistoricalAssociation=(r:api.MoldApplication)=>!!r.historicalAssociation?.associationOnly
const dingTalkCodeRegistration=(r:api.MoldApplication)=>r.executionResolution?.dingtalkCodeRegistration
const phoneModelCombination=computed(()=>{const row=detail.value;return row?.executionResolution?.phoneModelCombination||(row?dingTalkCodeRegistration(row)?.phoneModelGroup:undefined)})
const hasDingTalkCodeRegistration=(r:api.MoldApplication)=>dingTalkCodeRegistration(r)?.manualCodeRegistration===true
const label=(r:api.MoldApplication)=>api.moldBusinessStatusNames[r.businessStatus||'approval_unknown']
const currentPhoneName=(row:api.MoldApplication)=>row.standardPhone?phoneMemberName(row.standardPhone):row.model||'未填写型号'
const applicationTitle=(row:api.MoldApplication)=>[row.dingtalkNewProductMoldFlow?row.form.productName:row.tipo,currentPhoneName(row)].filter(value=>!!value?.trim()).join(' · ')
const currentPhoneCode=(row:api.MoldApplication)=>row.standardPhone?row.standardPhone.phoneModelCode||'待分配':row.phoneModelCode||'待核对'
function dingTalkCombinationMarking(row?:api.MoldApplication):string|null{
 if(!row)return null
 const model=String(row.model||'').trim(),marking=String(row.form.moldMarking||'').trim()
 const modelCombined=/[\/／]/.test(model),markingCombined=/[\/／]/.test(marking)
 if(modelCombined&&markingCombined&&model.replace(/\s+/g,' ').toLocaleLowerCase()!==marking.replace(/\s+/g,' ').toLocaleLowerCase())return null
 return markingCombined?marking:modelCombined?model:null
}
const canRegisterPhoneCombination=computed(()=>!!dingTalkCombinationMarking(detail.value))
const registrationBasePhoneId=computed(()=>detail.value?.phoneModelId||detail.value?.standardPhone?.phoneModelId||null)
const researchProjectId=(row:api.MoldApplication)=>row.sourceSnapshot?.research?.projectId||(props.researchHost?expectedProject.value||props.projectId||undefined:undefined)
const controls=computed(()=>(detail.value?.submissionControls?.length?detail.value.submissionControls:options.value?.controls)?.filter(c=>!['DDPhotoField','DDAttachment'].includes(c.type)&&!['generatedCodes','informationComplete'].includes(c.key)&&!(detail.value?.dingtalkNewProductMoldFlow&&c.key==='productName'))||[])
const statusNames:Record<string,string>={draft:'草稿',submitting:'提交中',submission_unknown:'提交待核对',submitted:'审批中',withdrawing:'撤回中',withdrawal_unknown:'撤回待核对',terminated:'已终止',completed:'流程已结束',converted:'已转项目',RUNNING:'运行中',COMPLETED:'流程已结束',TERMINATED:'已终止'}
function chinaTime(value:string|null|undefined,dateOnly=false){if(!value)return '';const d=new Date(value);if(Number.isNaN(d.getTime()))return value;return new Intl.DateTimeFormat('sv-SE',{timeZone:'Asia/Shanghai',year:'numeric',month:'2-digit',day:'2-digit',...(dateOnly?{}:{hour:'2-digit',minute:'2-digit',second:'2-digit',hour12:false})}).format(d)}
const operationTitles = new Map([
  ['START_PROCESS_INSTANCE', '发起审批'],
  ['EXECUTE_TASK_NORMAL', '处理审批'],
  ['EXECUTE_TASK_AGENT', '处理审批'],
  ['PROCESS_CC', '抄送'],
  ['CONNECTOR', '执行连接器'],
  ['REDIRECT_TASK', '转交审批'],
  ['APPEND_TASK_BEFORE', '加签'],
  ['APPEND_TASK_AFTER', '加签'],
  ['ADD_REMARK', '添加评论'],
  ['FINISH_PROCESS_INSTANCE', '审批结束'],
  ['TERMINATE_PROCESS_INSTANCE', '终止流程'],
])
const operationResults = new Map([
  ['AGREE', '同意'],
  ['APPROVE', '同意'],
  ['REFUSE', '拒绝'],
  ['REDIRECTED', '已转交'],
])
const approvalTimeline = computed(() => detail.value?.activities
  ?.filter(activity => activity.type !== 'task')
  .map(activity => {
    const type = activity.payload.operation_type || activity.type
    const result = activity.payload.operation_result?.toUpperCase()
    return {
      id: activity.activityId,
      title: activity.payload.node_name?.trim() || uiText(operationTitles.get(type) ?? '审批操作'),
      result: result && result !== 'NONE' ? uiText(operationResults.get(result) ?? result) : '',
      timestamp: chinaTime(activity.occurredAt),
      actor: uiText(moldHandlerName({ name: activity.actorName, userId: activity.actorId, taskId: activity.taskId })),
      remark: activity.payload.remark,
    }
  }))
function sourceRecords(row?:api.MoldApplication):Record<string,unknown>[] {const sources=row?.sourceSnapshot?.sources;return Array.isArray(sources)?sources as Record<string,unknown>[]:[]}
function sourceUrl(source:Record<string,unknown>){const raw=source.source_url||source.sourceUrl;try{const value=new URL(String(raw||''));return ['http:','https:'].includes(value.protocol)?value.href:undefined}catch{return undefined}}
function current(epoch:number,auth:string){return drawer.value&&epoch===detailEpoch&&auth===user.token}
function close(){++detailEpoch;++historyEpoch;drawer.value=false;detail.value=undefined;loading.value=false;busy.value=false;error.value='';historyOpen.value=false;registrationOpen.value=false;registrationCodes.value='';registrationReason.value='';registrationSaveCombination.value=false;registrationPhoneModelIds.value=[];targetCorrectionOpen.value=false;historyPreview.value=undefined;historyError.value='';historyBusy.value=false;deletingId.value=null}
async function open(id:number,context:{projectId?:number;initial?:api.MoldApplication;reviewHistorical?:boolean}={}){
 close();const epoch=detailEpoch,auth=user.token;selectedId.value=id;expectedProject.value=context.projectId||props.projectId||undefined;drawer.value=true;loading.value=true
 try{
  const row=context.initial||await api.getMoldApplication(id)
  if(!current(epoch,auth))return
  if(row.applicationId!==id||expectedProject.value&&(row.sourceSnapshot?.research?.projectId||row.productLineId||row.projectId)!==expectedProject.value)throw Error('该申请不属于当前新品，请重新选择')
  const code=row.submissionProcessCode||row.processCode,supplied=props.options
  const reuse=supplied&&(!code||supplied.processCode===code)&&(!code||row.submissionControls?.length||supplied.controls.length)
  const capabilities=reuse?supplied:await api.getMoldOptions({applicationId:id})
  if(!current(epoch,auth))return
  detail.value=row;localOptions.value=capabilities
  if(context.reviewHistorical&&row.sourceSystem==='dingtalk'&&capabilities.canConvert)await openHistoricalAssociation()
 }catch(e){if(current(epoch,auth))error.value=e instanceof Error?e.message:'审批详情读取失败，请重试'}finally{if(current(epoch,auth))loading.value=false}
}
function retryOpen(){if(selectedId.value)return open(selectedId.value,{projectId:expectedProject.value})}
async function attempt(action:()=>Promise<unknown>){const auth=user.token,epoch=detailEpoch;try{await action()}catch(e){if(!current(epoch,auth)||e==='cancel'||e==='close')return;error.value=e instanceof Error?e.message:'操作失败，请核对后重试';ElMessage.error(uiText(error.value))}}
function changed(row:api.MoldApplication){detail.value=row;workspace.changed();emit('changed',row)}
async function write(operation:(row:api.MoldApplication)=>Promise<api.MoldApplication>){if(!detail.value||busy.value)return;const row=detail.value,epoch=detailEpoch,auth=user.token;busy.value=true;error.value='';try{const next=await operation(row);if(current(epoch,auth)&&detail.value?.applicationId===row.applicationId)changed(next)}finally{if(current(epoch,auth))busy.value=false}}
function edit(row:api.MoldApplication){close();emit('edit',row)}
function openProject(row:api.MoldApplication){if(props.researchHost&&researchProjectId(row)){close();return}return router.push({path:researchProjectId(row)?'/product-research':'/projects',query:{productId:String(researchProjectId(row)||row.projectId)}})}
async function withdraw(){if(!detail.value||busy.value)return;const row=detail.value,epoch=detailEpoch,auth=user.token;await ElMessageBox.confirm(uiText('撤回钉钉申请，确认成功后复制为新的 PLM 草稿。原流程记录会保留。'),uiText('撤回并修订'),{confirmButtonText:uiText('撤回并复制'),cancelButtonText:uiText('取消')});if(!current(epoch,auth))return;await write(original=>api.withdrawMoldApplication(original.applicationId,original.version));if(current(epoch,auth)&&detail.value&&detail.value.applicationId!==row.applicationId)edit(detail.value)}
async function removeDraft(row:api.MoldApplication){
 if(!row.canDeleteDraft||deletingId.value!==null)return;const auth=user.token,epoch=detailEpoch;deletingId.value=row.applicationId
 try{await ElMessageBox.confirm(uiText('确定删除“{value0}”的开模申请草稿？删除后将从列表移除，手机型号及已有模具资料保留。',{value0:currentPhoneName(row)}),uiText('删除草稿'),{type:'warning',confirmButtonText:uiText('确认删除'),cancelButtonText:uiText('保留草稿'),confirmButtonClass:'el-button--danger'});if(auth!==user.token||epoch!==detailEpoch)return;await api.deleteMoldDraft(row.applicationId,row.version);if(auth!==user.token||epoch!==detailEpoch)return;if(detail.value?.applicationId===row.applicationId)close();workspace.changed();emit('deleted',row.applicationId);ElMessage.success(uiText('草稿已删除'))}
 catch(e){if(auth===user.token&&epoch===detailEpoch&&e!=='cancel'&&e!=='close'){error.value=e instanceof Error?e.message:'删除失败，请刷新后重试';emit('error',error.value);ElMessage.error(uiText(error.value))}}finally{if(auth===user.token)deletingId.value=null}
}
async function syncOne(){if(options.value?.canSync)await write(row=>api.syncMoldApplication(row.applicationId))}
async function archiveFiles(){if(detail.value?.canArchiveFiles)await write(row=>api.archiveMoldFiles(row.applicationId))}
async function retryProvision(){if(options.value?.canConvert&&detail.value?.approvalGranted)await write(row=>api.retryMoldProvision(row.applicationId,row.version))}
async function registerDingTalkMoldCodes(){
 if(!detail.value||!options.value?.canConvert||busy.value)return
 registrationCodes.value='';registrationReason.value='';registrationSaveCombination.value=false;registrationPhoneModelIds.value=registrationBasePhoneId.value?[registrationBasePhoneId.value]:[];registrationMoldCodeBasePhoneModelId.value=registrationBasePhoneId.value;registrationOpen.value=true
}
function parseRegistrationCodes(){return registrationCodes.value.split(/[\s/，,、;；]+/).map(code=>code.trim()).filter(Boolean)}
const registrationCanSubmit=computed(()=>{const row=detail.value;if(!row||!options.value?.canConvert||!registrationReason.value.trim()||busy.value)return false;const codeCount=parseRegistrationCodes().length;if(row.dingtalkNewProductMoldFlow&&(codeCount<1||codeCount>8))return false;if(registrationSaveCombination.value){const base=row.dingtalkNewProductMoldFlow?registrationMoldCodeBasePhoneModelId.value:registrationBasePhoneId.value;if(!canRegisterPhoneCombination.value||registrationPhoneModelIds.value.length<2||!base||!registrationPhoneModelIds.value.includes(base))return false}return true})
async function submitDingTalkCodeRegistration(){
 if(!detail.value||!options.value?.canConvert||busy.value||!registrationCanSubmit.value)return
 const row=detail.value,epoch=detailEpoch,auth=user.token,codes= parseRegistrationCodes()
 if(row.dingtalkNewProductMoldFlow&&(!codes.length||codes.length>8))return
 const marking=dingTalkCombinationMarking(row)
 const basePhoneModelId=row.dingtalkNewProductMoldFlow?registrationMoldCodeBasePhoneModelId.value:registrationBasePhoneId.value
 const phoneCombination=registrationSaveCombination.value&&marking?{combinationName:marking,phoneModelIds:registrationPhoneModelIds.value,moldCodeBasePhoneModelId:basePhoneModelId!,registrationBasis:registrationReason.value.trim()}:undefined
 await write(currentRow=>api.registerDingTalkMoldCodes(currentRow.applicationId,{version:currentRow.version,reason:registrationReason.value.trim(),...(currentRow.dingtalkNewProductMoldFlow?{moldCodes:codes}:{}),...(phoneCombination?{phoneCombination}:{})}))
 if(!current(epoch,auth))return
 registrationOpen.value=false
 const registration=detail.value?dingTalkCodeRegistration(detail.value):undefined
 ElMessage.success(uiText(registration?.automaticProvisioningEnabled?'编码已登记，PLM 会等待钉钉流程最终同意后自动建档':'编码已登记到 PLM；组合型号需先核对型号成员关系'))
}
async function resolveExecution(action:'resume'|'terminate'){if(!detail.value||!options.value?.canConvert||busy.value)return;const auth=user.token,epoch=detailEpoch;const response=await ElMessageBox.prompt(uiText('请填写工程处理原因，原始审批与已发生进度将保留。'),action==='resume'?uiText('继续开模'):uiText('终止开模'),{inputType:'textarea',inputValidator:value=>!!value?.trim()||uiText('请填写原因')});if(!current(epoch,auth))return;await write(row=>api.resolveMoldExecution(row.applicationId,{version:row.version,action,reason:response.value}))}
const historyOpen=ref(false),historyPreview=ref<api.MoldHistoricalPreview>(),historyBusy=ref(false),historyError=ref(''),historyPhoneIds=ref<number[]>([])
const historySelection=reactive({phoneModelId:null as number|null,productLineId:null as number|null,projectId:null as number|null,itemId:null as number|null,moldSetId:null as number|null,reason:'',confirmPhoneCorrection:false})
let historyEpoch=0
const historyProject=computed(()=>historyPreview.value?.projects.find(p=>p.projectId===Number(historySelection.projectId)))
const historySets=computed(()=>historyPreview.value?.sets.filter(s=>s.itemId===Number(historySelection.itemId))||[])
const historySet=computed(()=>historySets.value.find(s=>s.moldSetId===Number(historySelection.moldSetId)))
const historyResearch=computed(()=>historyPreview.value?.researchProject)
const correctingHistoricalPhone=computed(()=>!!detail.value?.phoneModelId&&Number(historySelection.phoneModelId)!==detail.value.phoneModelId)
const historyCanSave=computed(()=>!historyBusy.value&&!historyError.value&&!!historySelection.productLineId&&!!historySelection.reason.trim()&&(!!historyResearch.value||!!historySelection.phoneModelId&&(!historySelection.projectId||!!historyProject.value&&!historyProject.value.blockedReason)&&(!historySelection.moldSetId||!!historySelection.itemId&&!!historySet.value&&!historySet.value.blockedReason)&&(!correctingHistoricalPhone.value||historySelection.confirmPhoneCorrection)))
async function loadHistoricalPreview(initial=false){
  if(!detail.value)return;const id=detail.value.applicationId,auth=user.token,epoch=++historyEpoch;historyBusy.value=true;historyError.value=''
  try{const value=await api.previewMoldHistoricalAssociation(id,{phoneModelId:historySelection.phoneModelId,productLineId:historySelection.productLineId});if(!drawer.value||auth!==user.token||epoch!==historyEpoch||detail.value?.applicationId!==id)return;historyPreview.value=value;historySelection.productLineId=value.selectedProductLineId;historySelection.phoneModelId=value.standardPhone?.phoneModelId||historySelection.phoneModelId;historyPhoneIds.value=historySelection.phoneModelId?[historySelection.phoneModelId]:[]
    if(initial){historySelection.projectId=value.projects.some(p=>p.projectId===detail.value?.projectId&&!p.blockedReason)?detail.value.projectId:null;historySelection.itemId=value.items.some(i=>i.itemId===detail.value?.itemId)?detail.value.itemId:null;historySelection.moldSetId=value.sets.some(s=>s.moldSetId===detail.value?.moldSetId&&!s.blockedReason)?detail.value.moldSetId:null}
    if(value.researchProject)Object.assign(historySelection,{phoneModelId:detail.value.phoneModelId,projectId:value.researchProject.projectId,itemId:null,moldSetId:null,confirmPhoneCorrection:false})
  }catch(e){if(auth===user.token&&epoch===historyEpoch)historyError.value=e instanceof Error?e.message:'历史关联选项读取失败，请重试'}finally{if(auth===user.token&&epoch===historyEpoch)historyBusy.value=false}
}
async function openHistoricalAssociation(){if(!detail.value)return;Object.assign(historySelection,{phoneModelId:detail.value.phoneModelId||null,productLineId:detail.value.productLineId||null,projectId:null,itemId:null,moldSetId:null,reason:'',confirmPhoneCorrection:false});historyPreview.value=undefined;historyOpen.value=true;await loadHistoricalPreview(true)}
function changeHistoricalProduct(){Object.assign(historySelection,{projectId:null,itemId:null,moldSetId:null});void loadHistoricalPreview()}
function chooseHistoricalPhone(phones:CompatiblePhone[]){if(phones.length!==1){historyPhoneIds.value=historySelection.phoneModelId?[historySelection.phoneModelId]:[];ElMessage.warning(uiText('历史关联请选择一款明确的标准手机'));return}historySelection.phoneModelId=phones[0]!.phoneModelId;historySelection.confirmPhoneCorrection=false;Object.assign(historySelection,{projectId:null,itemId:null,moldSetId:null});void loadHistoricalPreview()}
function changeHistoricalProject(){const item=historyProject.value?.linkedItemId;historySelection.itemId=item&&historyPreview.value?.items.some(i=>i.itemId===item)?item:null;historySelection.moldSetId=null}
async function saveHistoricalAssociation(){if(!detail.value||!historyPreview.value||!historyCanSave.value)return;const id=detail.value.applicationId,auth=user.token,epoch=historyEpoch;historyBusy.value=true;historyError.value=''
  try{const row=await api.associateMoldHistory(id,{version:historyPreview.value.application.version,phoneModelId:historySelection.phoneModelId,productLineId:Number(historySelection.productLineId),projectId:historySelection.projectId==null?null:Number(historySelection.projectId),itemId:historySelection.itemId==null?null:Number(historySelection.itemId),moldSetId:historySelection.moldSetId==null?null:Number(historySelection.moldSetId),reason:historySelection.reason.trim(),confirmPhoneCorrection:historySelection.confirmPhoneCorrection});if(!drawer.value||auth!==user.token||epoch!==historyEpoch||detail.value?.applicationId!==id)return;changed(row);historyOpen.value=false;ElMessage.success(uiText(historyResearch.value?'已关联新品项目，原审批资料保留':'历史关系已关联，适配待确认'))
  }catch(e){if(auth===user.token&&epoch===historyEpoch)historyError.value=e instanceof Error?e.message:'保存失败，请核对原值与权限后重试'}finally{if(auth===user.token&&epoch===historyEpoch)historyBusy.value=false}
}
const targetCorrectionOpen=ref(false),correction=reactive({executionIntent:'new' as 'new'|'new_set',targetItemId:null as number|null,targetProjectId:null as number|null,reason:''}),correctionTargets=ref<api.MoldTargetOptions>({projects:[],items:[]})
async function openTargetCorrection(){if(!detail.value?.phoneModelId||!detail.value.productLineId)return;const row=detail.value,epoch=detailEpoch,auth=user.token;const targets=await api.getMoldTargetOptions(row.phoneModelId!,row.productLineId!);if(!current(epoch,auth))return;correctionTargets.value=targets;Object.assign(correction,{executionIntent:row.executionIntent==='new_set'?'new_set':'new',targetItemId:row.targetItemId||null,targetProjectId:row.targetProjectId||null,reason:''});targetCorrectionOpen.value=true}
async function saveTargetCorrection(){if(!options.value?.canConvert)return;await write(row=>api.correctMoldTargets(row.applicationId,{version:row.version,...correction}));targetCorrectionOpen.value=false}
watch(()=>[props.projectId,user.token],()=>{close();localOptions.value=undefined;selectedId.value=undefined})
onBeforeUnmount(close)
defineExpose({open,close,removeDraft})
</script>
<template>
    <el-drawer class="application-drawer" :style="{'--el-font-size-base':'12px'}" :model-value="drawer" @update:model-value="(value:boolean)=>{if(!value)close()}" :title='uiText("开模申请详情")' size="min(980px,92vw)">
      <div v-loading="loading"><el-alert v-if="error" :title="uiText(error)" type="error" :closable="false"><el-button link @click="retryOpen">{{uiText('重试读取审批详情')}}</el-button></el-alert>
      <template v-if="detail"><h2>{{ applicationTitle(detail) }}</h2><p>{{ detail.approvalNo||uiText('申请 #{value0}',{value0:(detail.applicationId)}) }} · {{ uiText(label(detail)) }} · {{ detail.originatorName||uiText('PLM草稿') }}</p><el-alert v-if="detail.lastError" :title="detail.lastError" type="warning" :closable="false"/>
        <p v-if="detail.refusal" class="refusal"><strong>{{uiText('已拒绝')}} · {{currentPhoneName(detail)}}</strong> · {{detail.refusal.reason||uiText('审批意见未提供')}}<span v-if="detail.refusal.actorName"> · {{detail.refusal.actorName}}</span></p>
        <div v-if="researchProjectId(detail)&&['rejected','withdrawn','terminated'].includes(detail.businessStatus||detail.status)" class="tools"><span>{{uiText('本型号申请已结束，原审批记录保留')}}</span><el-button v-if="options?.canCreate" link type="primary" @click="emit('other-phone',researchProjectId(detail)!)">{{uiText('办理其他模具需求')}}</el-button></div>
        <div class="tools"><el-button v-if="detail.canDeleteDraft" type="danger" plain :loading="deletingId===detail.applicationId" :disabled="deletingId!==null" @click="removeDraft(detail)">{{ uiText("删除草稿") }}</el-button><el-button v-if="detail.status==='draft'&&options?.canCreate" @click="edit(detail)">{{ uiText("继续草稿") }}</el-button><el-button v-if="options?.canSync&&detail.instanceId" @click="attempt(syncOne)">{{ uiText("同步此流程") }}</el-button><el-button v-if="options?.canSubmit&&detail.status==='submitted'&&!detail.projectId" @click="attempt(withdraw)">{{ uiText("撤回并修订") }}</el-button><el-button v-if="options?.canConvert&&detail.sourceSystem==='dingtalk'&&!detail.dingtalkNewProductMoldFlow&&!detail.dingtalkAutoProvision&&!hasDingTalkCodeRegistration(detail)" type="primary" @click="attempt(openHistoricalAssociation)">{{hasHistoricalAssociation(detail)?uiText('更正历史关联'):uiText('核对并关联已有资料')}}</el-button><el-button v-if="options?.canConvert&&detail.sourceSystem==='dingtalk'&&detail.remoteStatus==='RUNNING'&&!detail.dingtalkAutoProvision&&!hasDingTalkCodeRegistration(detail)&&!detail.itemId&&!detail.moldSetId&&!['paused','terminated'].includes(detail.executionStatus||'')&&!hasHistoricalAssociation(detail)" type="success" @click="attempt(registerDingTalkMoldCodes)">{{uiText('登记模具编码并启用通过后建档')}}</el-button></div>
        <el-alert v-if="detail.sourceSystem==='dingtalk'&&detail.dingtalkAutoProvision&&!detail.moldSetId" :title='uiText("模具编码已关联 PLM；流程最终同意后自动建档。当前钉钉状态：{value0}",{value0:statusNames[detail.remoteStatus||""]||detail.remoteStatus||"—"})' type="info" :closable="false"/>
        <el-alert v-if="detail.sourceSystem==='dingtalk'&&hasDingTalkCodeRegistration(detail)&&!detail.dingtalkAutoProvision&&!detail.moldSetId&&!detail.provisioningError" :title='dingTalkCodeRegistration(detail)?.automaticProvisioningBlockedReason||uiText("编码已登记到 PLM；自动建档暂未启用，请先核对型号成员关系")' type="warning" :closable="false"/>
        <p v-if="detail.sourceSystem==='dingtalk'&&hasDingTalkCodeRegistration(detail)&&dingTalkCodeRegistration(detail)?.reason" class="registration-context">{{uiText('登记依据')}}：{{dingTalkCodeRegistration(detail)?.reason}} · {{dingTalkCodeRegistration(detail)?.actorName||uiText('登记人待核对')}}<span v-if="dingTalkCodeRegistration(detail)?.registeredAt"> · {{chinaTime(dingTalkCodeRegistration(detail)?.registeredAt)}}</span></p>
        <section v-if="phoneModelCombination" :aria-label="uiText('组合型号成员关系')" class="phone-combination-record">
          <h3>{{uiText('组合型号成员关系')}}</h3>
          <p>{{phoneModelCombination.combinationName}} · {{uiText('产品线')}} #{{phoneModelCombination.productLineId}} · V{{phoneModelCombination.versionNo||phoneModelCombination.combinationVersion}}</p>
          <p>{{uiText('模具编码基准')}}：{{phoneModelCombination.members.find(member=>member.moldCodeBase)?.brandName}} {{phoneModelCombination.members.find(member=>member.moldCodeBase)?.modelName}} · {{phoneModelCombination.members.find(member=>member.moldCodeBase)?.phoneModelCode}}</p>
          <p v-for="member in phoneModelCombination.members" :key="member.phoneModelId">{{uiText('成员身份')}}：{{member.brandName}} {{member.modelName}} · {{member.phoneModelCode}}{{member.moldCodeBase?' · '+uiText('编码基准'):''}}</p>
          <p>{{uiText('核对依据')}}：{{phoneModelCombination.registrationBasis||'—'}}</p>
        </section>
        <section v-if="detail.executionIntent==='shared_existing'" aria-label="共模映射结果"><h3>{{uiText('共模映射与实体主码')}}</h3><p v-if="!detail.executionResolution?.sharedMoldMappings?.length">{{detail.approvalGranted?uiText('审批已通过，等待工程确认'):uiText('审批和工程确认完成后才可用于生产流转')}}</p><p v-for="mapping in detail.executionResolution?.sharedMoldMappings||[]" :key="mapping.mappingCode">{{uiText('机型映射码')}} {{mapping.mappingCode}} → {{uiText('实体主码')}} {{mapping.primaryCode}} · {{uiText('实物套')}} #{{mapping.moldSetId}} · {{mapping.materialCode==='10'?'TPU':'PC'}}</p></section>
        <el-alert v-if="detail.historicalAssociation" :title='uiText("历史关系已关联，适配待确认")' type="info" :closable="false"><p>{{detail.historicalAssociation.reason}} · {{detail.historicalAssociation.actorName}} · {{chinaTime(detail.historicalAssociation.associatedAt)}}</p><p>{{ uiText("本次只补已有资料关联；审批原文与刻码保留，不授予执行或共模适配。") }}</p></el-alert>
        <el-alert v-if="detail.provisioningError" :title="detail.provisioningError" type="warning" :closable="false"><el-button v-if="options?.canConvert&&detail.approvalGranted&&(detail.sourceSystem!=='dingtalk'||detail.dingtalkAutoProvision)" size="small" @click="attempt(retryProvision)">{{ uiText("重试自动建档") }}</el-button><el-button v-if="options?.canConvert&&detail.approvalGranted&&!researchProjectId(detail)&&(detail.sourceSystem!=='dingtalk'||detail.dingtalkAutoProvision)" size="small" @click="attempt(openTargetCorrection)">{{ uiText("核对建档目标") }}</el-button></el-alert>
        <p v-if="detail.authorization">{{ uiText("周汉琴 / Tiffany 已同意 · ") }}{{ chinaTime(detail.authorization.approvedAt) || uiText('同意时间待核对') }}</p>
        <el-alert v-if="detail.executionStatus==='paused'&&!hasHistoricalAssociation(detail)" :title='uiText("后续审批拒绝、撤回或终止，开模已暂停；已发生记录保留")' type="warning" :closable="false"><el-button v-if="options?.canConvert" size="small" @click="attempt(()=>resolveExecution('resume'))">{{ uiText("工程确认继续") }}</el-button><el-button v-if="options?.canConvert" size="small" @click="attempt(()=>resolveExecution('terminate'))">{{ uiText("工程确认终止") }}</el-button></el-alert>
        <p v-if="detail.executionResolution?.action==='resume'||detail.executionResolution?.action==='terminate'">{{ uiText("工程处理：") }}{{ detail.executionResolution.action==='resume'?uiText('继续开模'):uiText('终止开模') }} · {{ detail.executionResolution.reason }} · {{ detail.executionResolution.actorName }}</p>
        <div v-if="detail.projectId||researchProjectId(detail)" class="tools"><el-button @click="openProject(detail)">{{ uiText(researchProjectId(detail)?"打开新品项目":"打开项目") }}</el-button><el-button @click="router.push({path:'/market-watch',query:{itemId:detail.itemId,panel:'market-data'}})">{{ uiText("市场资料维护") }}</el-button><el-button @click="router.push({path:'/molds',query:{moldSetId:detail.moldSetId}})">{{ uiText("模具台账") }}</el-button></div>
        <p v-if="detail.processName" class="approval-process-name">{{detail.processName}}</p><el-descriptions :column="viewportWidth<760?1:2" border><el-descriptions-item :label="detail.standardPhone?uiText('当前标准手机编码'):uiText('历史手机编码')">{{ currentPhoneCode(detail) }}</el-descriptions-item><el-descriptions-item v-if="detail.standardPhone" :label='uiText("申请原型号")'>{{detail.model||'—'}}</el-descriptions-item><el-descriptions-item v-if="detail.originalPhoneModelCode" :label='uiText("申请原手机编码")'>{{detail.originalPhoneModelCode}}</el-descriptions-item><el-descriptions-item v-if="detail.dingtalkNewProductMoldFlow" :label='uiText("产品名称")'>{{detail.form.productName||'—'}}</el-descriptions-item><el-descriptions-item :label='uiText("开模方式")'>{{ detail.executionIntent==='new_set'?uiText('已有主档加开一套'):detail.executionIntent==='reuse'?uiText('历史复用申请'):uiText('新建模具主档') }}</el-descriptions-item><el-descriptions-item :label='uiText("来源系统")'>{{detail.sourceSystem}}</el-descriptions-item><el-descriptions-item :label='uiText("钉钉流程状态")'>{{ statusNames[detail.remoteStatus||'']||detail.remoteStatus||uiText('尚未提交钉钉') }}</el-descriptions-item><el-descriptions-item :label='uiText("审批结果")'>{{ detail.remoteResult==='agree'?uiText('同意'):detail.remoteResult==='refuse'?uiText('拒绝'):detail.remoteResult||'—' }}</el-descriptions-item><el-descriptions-item :label='uiText("申请内部阶段")'>{{ statusNames[detail.status]||detail.status }}</el-descriptions-item><el-descriptions-item v-for="c in controls" :key="c.key" :label="c.label">{{ detail.form[c.key]||'—' }}</el-descriptions-item><el-descriptions-item :label='uiText("生成的编码")'>{{ detail.generatedCodes||'—' }}</el-descriptions-item><el-descriptions-item :label='uiText("信息完成状态")'>{{ detail.form.informationComplete||'—' }}</el-descriptions-item><el-descriptions-item :label='uiText("所在部门")'>{{ detail.departmentName||'—' }}</el-descriptions-item></el-descriptions>
        <section v-if="detail.moldSharingSnapshots?.length" :aria-label="uiText('共模采用快照')"><h3>{{uiText('共模采用快照')}}</h3><p>{{uiText('成品继续使用自身手机码；仅模具引用下列基准码。采用时核对全部实物部件。')}}</p><template v-for="snapshot in detail.moldSharingSnapshots" :key="snapshot.relationId"><p>{{uiText('实物套')}} #{{snapshot.moldSetId}}</p><p v-for="mapping in snapshot.mappingSnapshots" :key="mapping.id">{{uiText('自身机型')}}：{{mapping.sourcePhoneName}} · {{mapping.sourcePhoneCode}} / {{uiText('共模基准机型')}}：{{mapping.referencePhoneName}} · {{mapping.referencePhoneCode}} / {{uiText(holeTypeNames[mapping.holeType])}} / {{mapping.moldCode}} / V{{mapping.version}} / {{mapping.evidence}}</p></template></section>
        <el-collapse v-if="detail.sourceSnapshot"><el-collapse-item :title='uiText("市场机型来源快照")' name="sources"><p>{{ uiText("采集快照 ") }}{{ chinaTime(String(detail.sourceSnapshot.capturedAt||'')) }}</p><div v-for="(source,index) in sourceRecords(detail)" :key="index" class="source-record"><span>{{ source.country||source.source_country||uiText('市场待核对') }} · {{ source.source_name||uiText('来源待核对') }} · {{ source.brand }} {{ source.model }}</span><span>{{ source.price_display||source.price_raw||uiText('采集价格未提供') }}</span><a v-if="sourceUrl(source)" :href="sourceUrl(source)" target="_blank" rel="noopener noreferrer">{{ uiText("查看来源") }}</a></div></el-collapse-item></el-collapse>
        <div class="tools"><h3>{{ uiText("图片与附件") }}</h3><el-button v-if="detail.canArchiveFiles&&detail.files?.some(f=>f.downloadStatus!=='downloaded'&&f.downloadStatus!=='pending_upload')" :disabled="busy" @click="attempt(archiveFiles)">{{detail.files.some(f=>f.downloadStatus==='download_failed')?uiText('重试归档原附件'):uiText('归档原审批附件')}}</el-button></div><div class="photo-grid"><MoldApplicationFile v-for="f in detail.files" :key="`${detail.applicationId}:${f.attachmentId}`" :application-id="detail.applicationId" :file="f" :active="drawer" compact/></div>
        <h3>{{ uiText("审批时间线") }}</h3>
        <el-timeline>
          <el-timeline-item v-for="event in approvalTimeline" :key="event.id" :timestamp="event.timestamp">
            <div class="approval-event-title">
              <strong>{{ event.title }}</strong>
              <el-tag v-if="event.result" size="small">{{ event.result }}</el-tag>
            </div>
            <p>{{ event.actor }} <span v-if="event.remark">{{ event.remark }}</span></p>
          </el-timeline-item>
        </el-timeline>
        <h3>{{ uiText("当前任务") }}</h3><template v-if="detail.currentHandlers!==undefined"><p v-for="(handler,index) in detail.currentHandlers" :key="handler.taskId||index" class="handler-evidence">{{moldHandlerName(handler)}}{{ uiText(" · 原账号 ") }}{{handler.userId||uiText('未提供')}}{{ uiText(" · 任务 ") }}{{handler.taskId||uiText('待核对')}}</p></template><template v-else-if="detail.remoteStatus==='RUNNING'&&!detail.terminal&&!['rejected','withdrawn','terminated'].includes(detail.businessStatus||detail.status)"><p v-for="task in detail.activities?.filter(a=>a.type==='task'&&a.payload.task_status==='RUNNING')" :key="task.activityId">{{ uiText("处理人 ") }}{{ uiText(moldHandlerName({name:task.actorName,userId:task.actorId,taskId:task.taskId})) }}{{ uiText(" · 任务 ") }}{{ task.taskId }}</p></template>
      </template></div>
    </el-drawer>
    <el-dialog v-model="registrationOpen" :title='uiText("登记模具编码并启用通过后建档")' width="min(700px,94vw)" :close-on-click-modal="false">
      <el-alert :title='detail?.dingtalkNewProductMoldFlow?uiText("按产品名称精确匹配 PLM 产品线，编码须覆盖产品线已配置的全部材质。"):uiText("PLM 将查找与此钉钉实例精确匹配的有效编码预留。审批同意后才会尝试建档。")' type="info" :closable="false"/>
      <p v-if="detail" class="registration-context">{{uiText("产品")}}：{{detail.form.productName||detail.tipo||'—'}} · {{uiText("型号印字")}}：{{dingTalkCombinationMarking(detail)||'—'}}</p>
      <el-form label-position="top">
        <el-form-item v-if="detail?.dingtalkNewProductMoldFlow" :label='uiText("完整模具编码")' required><el-input v-model="registrationCodes" type="textarea" :rows="4" :placeholder='uiText("每行输入一条完整模具编码")'/><small>{{uiText("每行一条完整模具编码；也可用空格或逗号分隔，最多8条。")}}</small></el-form-item>
        <el-form-item v-if="canRegisterPhoneCombination" :label='uiText("可复用组合型号关系")'><el-checkbox v-model="registrationSaveCombination">{{uiText("核对后保存为产品线下可复用关系")}}</el-checkbox><small>{{uiText("这只登记审批印字与手机身份的对应，不建立实物共模关系。")}}</small></el-form-item>
        <template v-if="registrationSaveCombination">
          <el-form-item :label='uiText("组合型号成员")' required><SharedCompatiblePhoneSelector v-model="registrationPhoneModelIds" :multiple="true"/><small>{{uiText("选择两个或更多 PLM 手机身份；必须包含本次预留编码所用的基准手机。")}}</small></el-form-item>
          <el-form-item :label='uiText("模具编码基准")' required>
            <SharedCompatiblePhoneSelector v-if="detail?.dingtalkNewProductMoldFlow" :model-value="registrationMoldCodeBasePhoneModelId?[registrationMoldCodeBasePhoneModelId]:[]" :multiple="false" :allowed-ids="registrationPhoneModelIds" @update:model-value="registrationMoldCodeBasePhoneModelId=$event[0]||null"/>
            <span v-else>{{detail?.standardPhone?.modelName||detail?.model||uiText("标准手机资料待核对")}} · {{detail?.standardPhone?.phoneModelCode||detail?.phoneModelCode||uiText("手机码待核对")}}</span>
            <small v-if="detail?.dingtalkNewProductMoldFlow">{{uiText("从已选组合成员中选择基准手机；PLM 会核对输入模具码末尾的四位手机码。")}}</small>
            <small v-else>{{uiText("此处沿用已登记编码预留的基准身份，登记人不能另选其他手机码。")}}</small>
          </el-form-item>
        </template>
        <el-form-item :label='uiText("登记依据")' required><el-input v-model="registrationReason" type="textarea" :rows="3" :maxlength="4000" :placeholder='uiText("说明编码预留与申请对应关系；如保存组合关系，说明成员和基准的核对依据。")'/></el-form-item>
      </el-form>
      <template #footer><el-button @click="registrationOpen=false">{{uiText("取消")}}</el-button><el-button type="primary" :loading="busy" :disabled="!registrationCanSubmit" @click="attempt(submitDingTalkCodeRegistration)">{{uiText("确认登记")}}</el-button></template>
    </el-dialog>
    <el-dialog v-model="targetCorrectionOpen" :title='uiText("核对自动建档目标")' width="min(620px,94vw)"><el-form label-position="top"><el-form-item :label='uiText("开模方式")'><el-radio-group v-model="correction.executionIntent"><el-radio value="new">{{ uiText("新建模具主档") }}</el-radio><el-radio value="new_set">{{ uiText("已有主档加开一套") }}</el-radio></el-radio-group></el-form-item><el-form-item v-if="correction.executionIntent==='new_set'" :label='uiText("已有模具主档")'><el-select v-model="correction.targetItemId" filterable><el-option v-for="item in correctionTargets.items" :key="item.itemId" :value="item.itemId" :label="`${item.moldName} · ${item.compatibleModels}`"/></el-select></el-form-item><el-form-item :label='uiText("型号项目")'><el-select v-model="correction.targetProjectId" clearable :placeholder='uiText("无匹配项目则新建")'><el-option v-for="project in correctionTargets.projects" :key="project.projectId" :value="project.projectId" :label="project.productName"/></el-select></el-form-item><el-form-item :label='uiText("工程核对原因")'><el-input v-model="correction.reason" type="textarea" :rows="3"/></el-form-item></el-form><template #footer><el-button type="primary" :disabled="!correction.reason.trim()" @click="attempt(saveTargetCorrection)">{{ uiText("保存目标并重试") }}</el-button></template></el-dialog>
    <el-dialog v-model="historyOpen" :title='uiText("核对并关联已有资料")' width="min(900px,94vw)" :style="{'--el-font-size-base':'12px'}" :close-on-click-modal="false" class="history-association-dialog">
      <el-alert :title='uiText("仅关联已存在的项目、主档和实物套；不新建任何实物，也不确认适配。")' type="info" :closable="false"/>
      <p v-if="detail">{{ uiText("申请原文：") }}{{detail.model||uiText('未填写')}} · {{detail.tipo||uiText('未填写')}}{{ uiText(" · 原刻码 ") }}{{detail.generatedCodes||uiText('原编码缺失，仍可核对已有关系')}}</p>
      <el-alert v-if="historyError" :title="historyError" type="error" :closable="false"><el-button size="small" @click="loadHistoricalPreview()">{{ uiText("重新读取选项") }}</el-button></el-alert>
      <el-form label-position="top" v-loading="historyBusy">
        <el-form-item :label='uiText("实际产品线／新品项目")'><el-select v-model="historySelection.productLineId" filterable :aria-label='uiText("历史关联产品线")' @change="changeHistoricalProduct"><el-option v-for="line in historyPreview?.productLines||options?.productLines" :key="line.productId" :value="line.productId" :label="line.productName"/></el-select></el-form-item>
        <el-alert v-if="historyResearch" :title='uiText("仅关联新品项目，保留原申请全部型号；不生成编码、模具或库存。")' type="info" :closable="false"/>
        <template v-else>
        <el-form-item :label='uiText("当前标准手机")'><SharedCompatiblePhoneSelector v-model="historyPhoneIds" :multiple="false" @selected="chooseHistoricalPhone"/></el-form-item>
        <el-checkbox v-if="correctingHistoricalPhone" v-model="historySelection.confirmPhoneCorrection" :aria-label='uiText("明确更正历史手机关联")'>{{ uiText("明确更正原标准手机关联，原文保留并记录本次原因") }}</el-checkbox>
        <el-form-item :label='uiText("已存在的型号项目")'><el-select v-model="historySelection.projectId" filterable clearable :aria-label='uiText("历史关联已有项目")' @change="changeHistoricalProject"><el-option v-for="project in historyPreview?.projects" :key="project.projectId" :value="project.projectId" :disabled="!!project.blockedReason" :label="`${project.productName}${project.blockedReason?' · '+project.blockedReason:''}`"/></el-select><small v-if="!historyBusy&&(!historySelection.phoneModelId||!historySelection.productLineId)">{{ uiText("请选择当前标准手机和实际产品线；项目、主档、具体套可分层补齐。") }}</small><small v-else-if="!historyBusy&&!historyError&&historyPreview&&!historyPreview.projects.length">{{ uiText("此产品线暂无获授权的已有项目；可以先保存其他明确关系，或使用集中补链登记已核实项目。") }}</small></el-form-item>
        <el-form-item :label='uiText("已存在的模具主档")'><el-select v-model="historySelection.itemId" filterable clearable :aria-label='uiText("历史关联模具主档")' @change="historySelection.moldSetId=null"><el-option v-for="item in historyPreview?.items" :key="item.itemId" :value="item.itemId" :disabled="!!historyProject?.linkedItemId&&historyProject.linkedItemId!==item.itemId" :label="uiText('{value0} · 原刻码 {value1}',{value0:(item.moldName),value1:(item.engravedCode||'待核对')})"/></el-select></el-form-item>
        <el-form-item :label='uiText("该主档已存在的实物套")'><el-select v-model="historySelection.moldSetId" filterable clearable :aria-label='uiText("历史关联实物套")'><el-option v-for="set in historySets" :key="set.moldSetId" :value="set.moldSetId" :disabled="!!set.blockedReason" :label="uiText('第 {value0} 套 · {value1} · PC {value2} / TPU {value3}{value4}',{value0:(set.setNo),value1:(set.setName),value2:(set.pcCode||'原码待核对'),value3:(set.tpuCode||'原码待核对'),value4:(set.blockedReason?' · '+set.blockedReason:'')})"/></el-select><small v-if="historySelection.itemId&&!historySets.length">{{ uiText("该主档暂无获授权的已有实物套；不会根据原编码自动补造。") }}</small></el-form-item>
        <p v-for="set in historySets.filter(s=>s.blockedReason)" :key="set.moldSetId">{{ uiText("第 ") }}{{set.setNo}}{{ uiText(" 套：") }}{{set.blockedReason}} <el-button size="small" link @click="router.push({path:'/molds',query:{moldSetId:set.moldSetId}})">{{ uiText("核对该套实物") }}</el-button></p>
        </template>
        <el-form-item :label='uiText("核对依据／更正原因")' required><el-input v-model="historySelection.reason" type="textarea" :rows="3" :maxlength="4000" :aria-label='uiText("历史关联核对原因")' :placeholder='uiText("说明原申请与所选现有资料的关系及核对依据")'/></el-form-item>
      </el-form><template #footer><el-button @click="historyOpen=false">{{ uiText("取消") }}</el-button><el-button type="primary" :disabled="!historyCanSave" :loading="historyBusy" @click="saveHistoricalAssociation">{{ uiText("保存已有资料关联") }}</el-button></template>
    </el-dialog>
</template>
<style scoped>
.approval-event-title {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
  overflow-wrap: anywhere;
}
.tools{display:flex;gap:6px;align-items:center;flex-wrap:wrap;margin:10px 0}.tools .el-button+.el-button{margin-left:0}.source-record{display:flex;flex-wrap:wrap;gap:4px 12px;padding:4px 0;overflow-wrap:anywhere}.photo-grid{display:grid;grid-template-columns:repeat(auto-fit,minmax(min(100%,180px),1fr));gap:8px}.registration-context{margin:12px 0}.el-descriptions{margin-top:12px}.el-descriptions :deep(.el-descriptions__table){table-layout:fixed}.el-descriptions :deep(.el-descriptions__cell){overflow-wrap:anywhere}.refusal{color:var(--el-color-danger);overflow-wrap:anywhere}h3{margin:18px 0 10px;font-size:13px}
.phone-combination-record{margin:12px 0;padding:10px 12px;border:1px solid var(--el-border-color-light);border-radius:4px}.phone-combination-record h3{margin:0 0 8px}.phone-combination-record p{margin:4px 0;overflow-wrap:anywhere}
</style>
