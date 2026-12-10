import {mount,flushPromises,type VueWrapper} from '@vue/test-utils'
import {createPinia,setActivePinia} from 'pinia'
import {createRouter,createMemoryHistory,type Router} from 'vue-router'
import ElementPlus, { ElPagination } from 'element-plus'
import {beforeEach,afterEach,describe,it,expect,vi} from 'vitest'
import {useUserStore} from '@/stores/user'
import ProductMasterDataDialog from '../ProductMasterDataDialog.vue'
import type {ProductMasterRecord} from '@/api/modules/productMasterData'
const api=vi.hoisted(()=>({getProductMasters:vi.fn(),getProductMaster:vi.fn(),saveProductMaster:vi.fn(),inspectProductMaster:vi.fn(),actOnProductMaster:vi.fn()}))
vi.mock('@/api/modules/productMasterData',()=>({...api,__v_isRef:false}))
vi.mock('@/components/PhoneModelMultiSelect/index.vue',()=>({default:{props:['modelValue','multiple','disabled'],template:'<p>复用标准手机选择</p>'}}))
const row:ProductMasterRecord={id:41,name:'原产品',code:'ORIGINAL-001',productType:'product_line',productSpecificCode:'AB',phoneModelId:null,model:null,material:'PC',remark:'原备注',sourceOwned:false,sourceSystem:'plm_master',status:'active',version:1,canMaintain:true}
let wrapper:VueWrapper|undefined,activeRouter:Router
beforeEach(()=>{vi.clearAllMocks();localStorage.clear();setActivePinia(createPinia());const user=useUserStore();user.token='test';user.profile={userId:1,userName:'工程师',roleName:'工程师',department:'工程',canMaintainEngineeringData:true};user.permissions=['product:write'];api.getProductMasters.mockResolvedValue({content:[row],totalElements:1,page:1,size:50,totalPages:1});api.getProductMaster.mockResolvedValue(row);api.saveProductMaster.mockImplementation(async(_id,input)=>({...row,name:input.productName,material:input.material,version:2}));api.inspectProductMaster.mockResolvedValue({...row,canDelete:true,canDeactivate:true,canActivate:false,hasRestrictedReferences:false,references:[]})})
afterEach(()=>{wrapper?.unmount();wrapper=undefined;document.body.innerHTML='';vi.restoreAllMocks()})
async function start(props:{create?:boolean;initialId?:number;embedded?:boolean}={}){const router=createRouter({history:createMemoryHistory(),routes:[{path:'/:pathMatch(.*)*',component:{template:'<p/>'}}]});activeRouter=router;await router.push('/projects');await router.isReady();wrapper=mount(ProductMasterDataDialog,{props:{modelValue:true,...props},attachTo:document.body,global:{plugins:[ElementPlus,router],stubs:{teleport:true,ElSelect:{template:'<div><slot /></div>'},ElOption:true}}});await flushPromises();return wrapper}
async function click(text:string){const button=wrapper!.findAll('button').find(b=>b.text()===text);expect(button,`button ${text}`).toBeTruthy();await button!.trigger('click');await flushPromises()}
function input(label:string){const item=wrapper!.findAll('.el-form-item').find(x=>x.find('.el-form-item__label').text().startsWith(label));expect(item).toBeTruthy();return item!.find('input,textarea')}
describe('existing product master maintenance',()=>{
 it('loads each tab from its own server query and keeps the search and page when switching',async()=>{
  const model={...row,id:42,name:'产品型号 A',code:'MODEL-A',productType:'model_variant' as const}
  const sku={...row,id:43,name:'产品型号 B 成品',code:'SKU-B',productType:'sku' as const}
  api.getProductMasters.mockImplementation(async (_keyword,page,size,group)=>({
    content:group==='platform'?[row]:page===1?[model]:[sku],
    totalElements:group==='platform'?1:51,
    page,size,totalPages:group==='platform'?1:2
  }))
  const w=await start({embedded:true})
  const tab=(label:string)=>w.findAll('[role="tab"]').find(item=>item.text()===label)!
  const searchBox=()=>w.get('input[aria-label="查询产品资料"]')
  expect(tab('产品平台').attributes('aria-selected')).toBe('true')
  expect(w.get('.master-records').text()).toContain(row.code)
  await searchBox().setValue('平台查询')
  await click('查询')
  expect(api.getProductMasters).toHaveBeenLastCalledWith('平台查询',1,50,'platform')

  await tab('型号').trigger('click')
  await flushPromises()
  expect(api.getProductMasters).toHaveBeenLastCalledWith('',1,50,'model')
  expect(w.get('.master-records').text()).toContain(model.code)
  expect(w.get('.master-records').text()).not.toContain(row.code)
  expect(w.getComponent(ElPagination).props('total')).toBe(51)

  await searchBox().setValue('型号查询')
  await click('查询')
  w.getComponent(ElPagination).vm.$emit('update:current-page',2)
  await flushPromises()
  expect(api.getProductMasters).toHaveBeenLastCalledWith('型号查询',2,50,'model')
  expect(w.get('.master-records').text()).toContain('SKU-B · 成品 SKU')

  await tab('产品平台').trigger('click')
  await flushPromises()
  expect(api.getProductMasters).toHaveBeenLastCalledWith('平台查询',1,50,'platform')
  expect(searchBox().element).toHaveProperty('value','平台查询')
  expect(w.getComponent(ElPagination).props('total')).toBe(1)

  await tab('型号').trigger('click')
  await flushPromises()
  expect(api.getProductMasters).toHaveBeenLastCalledWith('型号查询',2,50,'model')
  await click('新增型号')
  expect(w.get('input[value="model_variant"]').element).toHaveProperty('checked',true)
 })
 it('shows the proposed identity without exposing the legacy two-letter editor and returns to its project',async()=>{
  const managed={...row,productSpecificCode:null,editingPath:'/product-research?productId=41&step=drawing',productIdentity:{mode:'reserved_v1',state:'proposed',productCode:'NAB',specificCode:'AB',moldPrefix:'MAB',pinned:false}};
  api.getProductMasters.mockResolvedValue({content:[managed],totalElements:1,page:1,size:50,totalPages:1});api.getProductMaster.mockResolvedValue(managed);
  const w=await start({embedded:true});expect(w.get('.master-records').text()).toContain('NAB');await click('查看');
  expect(w.text()).toContain('MAB');expect(w.text()).toContain('拟定中');
  expect(w.findAll('.el-form-item__label').some(label=>label.text().startsWith('产品特定编码'))).toBe(false);
  await click('前往原项目');expect(activeRouter.currentRoute.value.fullPath).toBe(managed.editingPath);expect(api.saveProductMaster).not.toHaveBeenCalled();
 })
 it('offers persisted list detail and all lifecycle entries without registering a research project',async()=>{const w=await start();expect(w.text()).toContain('ORIGINAL-001');for(const label of ['新增产品平台','查看','编辑','停用','删除'])expect(w.findAll('button').some(b=>b.text()===label)).toBe(true);await click('查看');expect(api.getProductMaster).toHaveBeenCalledWith(41);expect(w.text()).toContain('引用／删除');expect(api.saveProductMaster).not.toHaveBeenCalled()})
 it('requires a reason and saves a local basic record through the original product API adapter',async()=>{await start({create:true});await input('产品名称').setValue('新增基本资料');await click('保存资料');expect(api.saveProductMaster).not.toHaveBeenCalled();expect(wrapper!.text()).toContain('维护原因');await input('维护原因').setValue('按现有产品补录基础档案');await click('保存资料');expect(api.saveProductMaster).toHaveBeenCalledWith(undefined,expect.objectContaining({productName:'新增基本资料',productType:'product_line',version:1,reason:'按现有产品补录基础档案',requestId:expect.any(String)}));expect(wrapper!.emitted('changed')).toHaveLength(1)})
 it('reuses the same request ID when retrying the same failed save',async()=>{api.saveProductMaster.mockRejectedValueOnce(Error('网络暂不可用'));await start({create:true});await input('产品名称').setValue('重试档案');await input('维护原因').setValue('新建');await click('保存资料');const first=api.saveProductMaster.mock.calls[0][1];expect(wrapper!.text()).toContain('网络暂不可用');await click('保存资料');expect(api.saveProductMaster.mock.calls[1][1].requestId).toBe(first.requestId)})
 it('preserves source name/code/model and exposes only local editable material and remark',async()=>{api.getProductMaster.mockResolvedValue({...row,sourceOwned:true,sourceSystem:'mes',model:'来源型号'});await start({initialId:41});await click('编辑');expect(input('产品名称').attributes('disabled')).toBeDefined();expect(input('型号说明').attributes('disabled')).toBeDefined();expect(input('材料').attributes('disabled')).toBeUndefined();await input('材料').setValue('PC+TPU');await input('维护原因').setValue('补充本地材料');await click('保存资料');expect(api.saveProductMaster).toHaveBeenCalledWith(41,expect.objectContaining({productName:'原产品',productCode:'ORIGINAL-001',model:'来源型号',material:'PC+TPU',version:1}))})
 it('hides mutations for a read-only account and clears pending objects on identity change',async()=>{useUserStore().permissions=['product:view'];const w=await start();expect(w.findAll('button').some(b=>b.text()==='新增产品平台')).toBe(false);expect(w.findAll('button').some(b=>b.text()==='删除')).toBe(false);await click('查看');useUserStore().token='another';await flushPromises();expect(w.emitted('update:modelValue')?.at(-1)).toEqual([false]);expect(w.text()).not.toContain('ORIGINAL-001')})
 it('uses the shared reference-aware dialog for list deletion',async()=>{await start();await click('删除');expect(api.inspectProductMaster).toHaveBeenCalledWith(41);expect(wrapper!.text()).toContain('暂无业务引用');expect(api.actOnProductMaster).not.toHaveBeenCalled()})
 it('uses the same persisted pagination as the default embedded master list and finds a newly saved record after returning',async()=>{const created={...row,id:77,name:'主表新增产品',code:'BASE-77'};api.saveProductMaster.mockImplementationOnce(async()=>{api.getProductMasters.mockResolvedValue({content:[created,row],totalElements:2,page:1,size:50,totalPages:1});api.getProductMaster.mockResolvedValue(created);return created});const w=await start({embedded:true});expect(w.find('.product-master-inline').exists()).toBe(true);await click('新增产品平台');await input('产品名称').setValue(created.name);await input('维护原因').setValue('主列表直接新增');await click('保存资料');await click('返回列表');expect(w.get('.master-records').text()).toContain(created.name);await w.get('input[aria-label="查询产品资料"]').setValue(created.name);await w.get('input[aria-label="查询产品资料"]').trigger('keyup.enter');await flushPromises();expect(api.getProductMasters).toHaveBeenLastCalledWith(created.name,1,50,'platform');await w.get('.master-records .record-link').trigger('click');await flushPromises();expect(api.getProductMaster).toHaveBeenLastCalledWith(77);expect(w.text()).toContain('引用／删除')})

 it('routes registered research edits to the original project instead of bypassing its stage and freeze checks',async()=>{api.getProductMaster.mockResolvedValue({...row,projectKind:'product_research',editingPath:'/product-research?productId=41'});const w=await start({embedded:true});await click('编辑');expect(activeRouter.currentRoute.value.fullPath).toBe('/product-research?productId=41');expect(api.saveProductMaster).not.toHaveBeenCalled()})

})
