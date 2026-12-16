import {mount,flushPromises,type VueWrapper} from '@vue/test-utils'
import {createPinia,setActivePinia} from 'pinia'
import {createMemoryHistory,createRouter} from 'vue-router'
import ElementPlus from 'element-plus'
import {afterEach,beforeEach,describe,expect,it,vi} from 'vitest'
import type {MoldApplication,MoldOptions} from '@/api/modules/moldApplications'
import {useUserStore} from '@/stores/user'
const api=vi.hoisted(()=>Object.fromEntries(['getMoldApplication','getMoldOptions','submitMoldApplication','saveMoldApplication','withdrawMoldApplication','archiveMoldFiles','syncMoldApplication','retryMoldProvision','resolveMoldExecution','deleteMoldDraft'].map(name=>[name,vi.fn()])))
vi.mock('@/api/modules/moldApplications',async original=>({...await original<typeof import('@/api/modules/moldApplications')>(),...api}))
import MoldApplicationDetailDrawer from '../components/MoldApplicationDetailDrawer.vue'

const rejected=(values:Partial<MoldApplication>={})=>({applicationId:88,version:4,approvalNo:'APP-REFUSED-88',title:'新品手机申请',sourceSystem:'dingtalk',instanceId:'original-instance',status:'completed',businessStatus:'rejected',remoteStatus:'COMPLETED',remoteResult:'refuse',model:'Honor 600 lite',tipo:'原审批产品',productLineId:42,projectId:null,itemId:null,moldSetId:null,approvalGranted:false,form:{model:'Honor 600 lite'},files:[],activities:[{activityId:1,type:'EXECUTE_TASK_NORMAL',actorId:'verified-id',actorName:'周汉琴',occurredAt:'2026-10-29T10:00:00+08:00',payload:{operation_result:'REFUSE',remark:'这个型号不好卖'}}],...values}) as MoldApplication
const capabilities={processCode:'research-process',syncRunning:false,controls:[],configs:[],productLines:[],originators:[],canCreate:false,canConvert:false,canConfigure:false,canSync:false,canSyncAll:false,administrator:false,canSubmit:false,writeEnabled:false,centralCodeEnabled:false} as MoldOptions
interface DrawerApi{open(id:number,context?:{projectId?:number;initial?:MoldApplication}):Promise<void>;close():void}
let view:VueWrapper
async function start(options?:MoldOptions){
 const pinia=createPinia();setActivePinia(pinia);const user=useUserStore();user.token='engineer';user.permissions=['*'];user.profile={userId:7,userName:'工程',roleName:'工程',department:'研发'}
 const router=createRouter({history:createMemoryHistory(),routes:[{path:'/product-research',component:{template:'<div/>'}},{path:'/mold-applications',component:{template:'<div/>'}},{path:'/projects',component:{template:'<div/>'}}]});await router.push('/product-research?step=drawing&productId=42');await router.isReady()
 view=mount(MoldApplicationDetailDrawer,{props:{projectId:42,...(options?{options}:{})},global:{plugins:[pinia,router,ElementPlus],stubs:{ElDrawer:{props:['modelValue','title'],template:'<section v-if="modelValue" role="dialog" :aria-label="title"><slot/><slot name="footer"/></section>'},ElDialog:{props:['modelValue'],template:'<section v-if="modelValue"><slot/><slot name="footer"/></section>'}}}})
 await flushPromises();return {router,drawer:view.vm as unknown as DrawerApi}
}
beforeEach(()=>{vi.clearAllMocks();localStorage.clear();api.getMoldOptions.mockResolvedValue(capabilities);api.getMoldApplication.mockResolvedValue(rejected())})
afterEach(()=>{view?.unmount()})
describe('shared approval drawer in the original research page',()=>{
 it('shows named approval steps after syncing and gives unnamed events readable titles',async()=>{
  const options={...capabilities,canSync:true}
  const approval=rejected().activities![0]!
  const old=rejected({activities:[approval,{...approval,activityId:2,type:'PROCESS_CC',payload:{operation_result:'NONE'}},{...approval,activityId:3,type:'CONNECTOR',payload:{operation_result:'NONE'}}]})
  api.getMoldApplication.mockResolvedValue(old)
  api.syncMoldApplication.mockResolvedValue({...old,activities:[{...approval,payload:{...approval.payload,node_name:'市场审批开模与否'}},...old.activities!.slice(1)]})
  const {drawer}=await start(options)
  await drawer.open(88,{projectId:42})
  const timeline=()=>view.get('.el-timeline').text()
  expect(timeline()).toContain('处理审批')
  expect(timeline()).toContain('抄送')
  expect(timeline()).toContain('执行连接器')
  await view.findAll('button').find(button=>button.text()==='同步此流程')!.trigger('click')
  await flushPromises()
  expect(api.syncMoldApplication).toHaveBeenCalledWith(88)
  expect(timeline()).toContain('市场审批开模与否')
  expect(timeline()).toContain('周汉琴')
  expect(timeline()).toContain('拒绝')
  expect(timeline()).toContain('2026-10-29 10:00:00')
  expect(timeline()).toContain('这个型号不好卖')
  expect(view.findAll('.el-timeline-item')).toHaveLength(3)
 })
 it('shows the filed mold mapping alongside the original business phone without fetching a live mapping',async()=>{
  const mapping={id:7,version:1,sourcePhoneName:'iPhone 18 Pro',sourcePhoneCode:'1122',referencePhoneName:'iPhone 17 Pro',referencePhoneCode:'1121',holeType:'precision',moldCode:'MBA10J1121',evidence:'原采用时已确认的实物依据'}
  const original=rejected({model:'iPhone 18 Pro',generatedCodes:'MBA10J1121',moldSharingSnapshots:[{relationId:9,moldSetId:40,mappingSnapshots:[mapping]}] as MoldApplication['moldSharingSnapshots']})
  const before=JSON.stringify(original);const {drawer}=await start(capabilities);await drawer.open(88,{projectId:42,initial:original});await flushPromises()
  const snapshot=view.get('[aria-label="共模采用快照"]').text()
  expect(snapshot).toContain('iPhone 18 Pro · 1122');expect(snapshot).toContain('iPhone 17 Pro · 1121');expect(snapshot).toContain('MBA10J1121');expect(snapshot).toContain('精孔');expect(snapshot).toContain('V1');expect(snapshot).toContain('原采用时已确认的实物依据')
  expect(JSON.stringify(original)).toBe(before);expect(api.getMoldApplication).not.toHaveBeenCalled();expect(api.saveMoldApplication).not.toHaveBeenCalled()
 })
 it('shows the reusable phone members, code base and review basis on the application',async()=>{
  const group={combinationId:12,productLineId:42,combinationName:'IP 17 PRO/18 PRO',versionNo:1,moldCodeBasePhoneModelId:17,registrationBasis:'审批印字与标准机型清单已核对',members:[
   {phoneModelId:17,codeItemId:170,brandName:'Apple',modelName:'iPhone 17 Pro',phoneModelCode:'1121',moldCodeBase:true},
   {phoneModelId:18,codeItemId:180,brandName:'Apple',modelName:'iPhone 18 Pro',phoneModelCode:'1122',moldCodeBase:false},
  ]}
  const original=rejected({executionResolution:{phoneModelCombination:group} as MoldApplication['executionResolution']})
  const {drawer}=await start();await drawer.open(88,{projectId:42,initial:original});await flushPromises()
  const record=view.get('[aria-label="组合型号成员关系"]').text()
  expect(record).toContain('IP 17 PRO/18 PRO');expect(record).toContain('iPhone 17 Pro');expect(record).toContain('1121');expect(record).toContain('iPhone 18 Pro');expect(record).toContain('1122');expect(record).toContain('审批印字与标准机型清单已核对')
  expect(api.getMoldApplication).not.toHaveBeenCalled()
 })
 it('loads only on explicit open and retains the original refusal without navigating or writing',async()=>{
  const {router,drawer}=await start();expect(api.getMoldApplication).not.toHaveBeenCalled();expect(api.getMoldOptions).not.toHaveBeenCalled()
  await drawer.open(88,{projectId:42});await flushPromises()
  expect(view.get('[role=dialog]').text()).toContain('APP-REFUSED-88');expect(view.text()).toContain('这个型号不好卖');expect(view.text()).toContain('已拒绝')
  expect(router.currentRoute.value.fullPath).toBe('/product-research?step=drawing&productId=42')
  for(const name of ['submitMoldApplication','saveMoldApplication','withdrawMoldApplication','archiveMoldFiles','syncMoldApplication','retryMoldProvision','resolveMoldExecution','deleteMoldDraft'])expect(api[name]).not.toHaveBeenCalled()
  drawer.close();await flushPromises();expect(view.find('[role=dialog]').exists()).toBe(false)
 })
 it('reuses an already loaded exact detail and parent capabilities instead of fetching a list or detail twice',async()=>{
  const {drawer}=await start(capabilities);await drawer.open(88,{projectId:42,initial:rejected()});await flushPromises()
  expect(view.text()).toContain('APP-REFUSED-88');expect(api.getMoldApplication).not.toHaveBeenCalled();expect(api.getMoldOptions).not.toHaveBeenCalled()
 })
 it('renders each record with its own flow fields even when parent capabilities came from the model flow',async()=>{
  const parent={...capabilities,controls:[{key:'tipo',label:'Tipo',id:'old',required:true,type:'DDSelectField',options:[]}]} as MoldOptions;
  const original=rejected({processCode:capabilities.processCode,processName:'LEMOS-新产品开模 Fabricación de moldes',form:{productName:'韧甲',model:'Honor 600 Lite'},submissionControls:[{key:'productName',label:'产品名',id:'new',required:true,type:'TextField',options:[]},{key:'model',label:'型号',id:'model',required:true,type:'TextField',options:[]}]});
  const {drawer}=await start(parent);await drawer.open(88,{projectId:42,initial:original});await flushPromises();expect(view.text()).toContain('LEMOS-新产品开模');expect(view.text()).toContain('产品名');expect(view.text()).toContain('韧甲');expect(view.text()).not.toContain('Tipo');expect(api.getMoldOptions).not.toHaveBeenCalled();
 });
 it('loads application-scoped new-product options for an old draft when the new schema cache is empty',async()=>{
  const newCode='PROC-82114D4B-5F22-4FE9-913A-9A73852DA323',oldCode='PROC-89949932-19DE-48EB-A20B-2595CB0F804D';
  const parent={...capabilities,processCode:oldCode,controls:[{key:'tipo',label:'Tipo',id:'old',required:true,type:'DDSelectField',options:[]}]} as MoldOptions;
  const current={...capabilities,processCode:newCode,controls:[{key:'productName',label:'产品名',id:'new',required:true,type:'TextField',options:[]}]} as MoldOptions;
  const original=rejected({processCode:oldCode,submissionProcessCode:newCode,processMigrationRequired:true,status:'draft',form:{productName:'亮甲3.0'},submissionControls:[]});api.getMoldOptions.mockResolvedValue(current);
  const {drawer}=await start(parent);await drawer.open(88,{projectId:42,initial:original});await flushPromises();expect(api.getMoldOptions).toHaveBeenCalledExactlyOnceWith({applicationId:88});expect(view.text()).toContain('产品名');expect(view.text()).toContain('亮甲3.0');expect(view.text()).not.toContain('Tipo');expect(api.saveMoldApplication).not.toHaveBeenCalled();
 });
 it('keeps an error inside the drawer and retries the same application on the current page',async()=>{
  api.getMoldApplication.mockRejectedValueOnce(new Error('审批读取暂时失败'))
  const {router,drawer}=await start();await drawer.open(88,{projectId:42});await flushPromises();expect(view.text()).toContain('审批读取暂时失败')
  await view.findAll('button').find(button=>button.text()==='重试读取审批详情')!.trigger('click');await flushPromises()
  expect(api.getMoldApplication).toHaveBeenNthCalledWith(2,88);expect(view.text()).toContain('APP-REFUSED-88');expect(router.currentRoute.value.path).toBe('/product-research')
 })
 it('does not render a response belonging to another project',async()=>{
  api.getMoldApplication.mockResolvedValue(rejected({productLineId:99,approvalNo:'OTHER-PROJECT-SECRET'}))
  const {drawer}=await start();await drawer.open(88,{projectId:42});await flushPromises()
  expect(view.text()).toContain('该申请不属于当前新品');expect(view.text()).not.toContain('OTHER-PROJECT-SECRET')
 })
 it('discards a response arriving after the account changes',async()=>{
  let finish!:(value:MoldApplication)=>void;api.getMoldApplication.mockReturnValueOnce(new Promise(resolve=>{finish=resolve}))
  const {drawer}=await start();const pending=drawer.open(88,{projectId:42});await flushPromises();useUserStore().token='other-login';await flushPromises();finish(rejected());await pending;await flushPromises()
  expect(view.text()).not.toContain('APP-REFUSED-88');expect(view.find('[role=dialog]').exists()).toBe(false)
 })
 it('discards a response after closing or switching the original research project',async()=>{
  let finish!:(value:MoldApplication)=>void;api.getMoldApplication.mockReturnValueOnce(new Promise(resolve=>{finish=resolve}))
  const {drawer}=await start();const pending=drawer.open(88,{projectId:42});await flushPromises();await view.setProps({projectId:43});finish(rejected());await pending;await flushPromises()
  expect(view.text()).not.toContain('APP-REFUSED-88');expect(view.find('[role=dialog]').exists()).toBe(false)
 })
 it.each([
  {currentHandlers:[],remoteStatus:'RUNNING',businessStatus:'awaiting_approval' as const,terminal:false},
  {currentHandlers:[],remoteStatus:'COMPLETED',businessStatus:'rejected' as const,terminal:true},
  {currentHandlers:undefined,remoteStatus:'RUNNING',businessStatus:'rejected' as const,terminal:true},
 ])('never promotes retained RUNNING activity to a current handler for $businessStatus/$currentHandlers',async state=>{
  const row=rejected({...state,activities:[...rejected().activities!,{activityId:2,type:'task',occurredAt:null,actorId:'old-account-999',actorName:'过期处理人',taskId:'old-running-task',payload:{task_status:'RUNNING'}}]});
  const before=JSON.stringify(row.activities);api.getMoldApplication.mockResolvedValue(row);
  const {drawer}=await start();await drawer.open(88,{projectId:42});await flushPromises();
  expect(view.text()).toContain('审批时间线');expect(view.text()).toContain('这个型号不好卖');expect(view.text()).toContain('当前任务');expect(view.findAll('.handler-evidence')).toHaveLength(0);
  expect(view.text()).not.toContain('过期处理人');expect(view.text()).not.toContain('old-running-task');expect(view.text()).not.toContain('old-account-999');expect(JSON.stringify(row.activities)).toBe(before);
 })
})
