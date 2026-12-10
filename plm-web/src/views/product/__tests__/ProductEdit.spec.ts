import { mount,flushPromises,type VueWrapper } from '@vue/test-utils'
import { createPinia,setActivePinia } from 'pinia'
import { createRouter,createMemoryHistory } from 'vue-router'
import ElementPlus,{ElFormItem,ElSelect} from 'element-plus'
import { afterEach,beforeEach,describe,expect,it,vi } from 'vitest'
const products=vi.hoisted(()=>({createProduct:vi.fn(),getBomTemplateMaterials:vi.fn(),getProductBomTemplateOptions:vi.fn(),getProductDetail:vi.fn(),getProductPage:vi.fn(),updateProduct:vi.fn(),updateProductBasicInfo:vi.fn()}))
const productIdentity=vi.hoisted(()=>({getProductSpecificCodeStatus:vi.fn()}))
const archives=vi.hoisted(()=>({getCollaborationItem:vi.fn(),linkCollaborationProjects:vi.fn()}))
const metadata=vi.hoisted(()=>({getSalesCatalog:vi.fn()}))
vi.mock('@/api/modules/productionMetadata',()=>metadata)
vi.mock('@/api/modules/productIdentity',()=>productIdentity)
const reference=vi.hoisted(()=>({getPhoneCompatibleMolds:vi.fn(),getProjectPhoneCode:vi.fn()}))
vi.mock('@/api/modules/product',()=>products)
vi.mock('@/api/modules/collaboration',()=>archives)
vi.mock('@/api/modules/phoneReference',()=>reference)
import ProductEdit from '../ProductEdit.vue'
import { useUserStore } from '@/stores/user'
import { useCollaborationWorkspace } from '@/stores/collaborationWorkspace'
let wrapper:VueWrapper|undefined
const phone={phoneModelId:72,id:72,brandId:5,brandName:'Apple',modelName:'Apple iPhone 18 Pro',aliases:[],codeItemId:317,phoneModelCode:'1217',codeLinkStatus:'linked',status:'enabled'}
const mold={itemId:45,moldSetId:67,phoneModelId:72,modelName:phone.modelName,moldName:'Apple iPhone 17 Pro / iPhone 18 Pro',styleName:'骑士',engravedCode:'1144',physicalCode:'MS-000067',setNo:1,parts:[{partType:'PC',code:'MFA201144'},{partType:'TPU',code:'MFA101144'}]}
beforeEach(()=>{vi.clearAllMocks();metadata.getSalesCatalog.mockResolvedValue([{id:50,salesStatus:'on_sale'},{id:47,salesStatus:'off_sale'}]);productIdentity.getProductSpecificCodeStatus.mockResolvedValue({productId:42,specificCode:'',state:'missing',editable:true,referenced:false,reason:'产品线尚未登记产品特定编码，可以补填。'});products.getProductPage.mockResolvedValue({content:[{productId:47,productName:'清水套',productCode:'NLT',seriesName:'清水套'},{productId:50,productName:'骑士',productCode:'NFA4020',seriesName:'骑士',material:'PC+TPU',customerName:''}]});products.createProduct.mockResolvedValue({productId:88,productCode:'PRD-88'});reference.getPhoneCompatibleMolds.mockResolvedValue([mold]);archives.getCollaborationItem.mockResolvedValue({itemId:45});archives.linkCollaborationProjects.mockResolvedValue(undefined)})
afterEach(()=>{wrapper?.unmount();wrapper=undefined})
async function start(path='/products/create',permissions:string[]=[]) {const pinia=createPinia();setActivePinia(pinia);useUserStore().token='project-test';useUserStore().permissions=permissions;useUserStore().profile={userId:7,userName:'工程师',roleName:'工程',department:'工程部',canMaintainEngineeringData:true};const router=createRouter({history:createMemoryHistory(),routes:['/products/create','/products/:parentProductId/models/create','/products/:id/edit','/market-watch','/projects/:id','/product-research'].map(path=>({path,component:{template:'<div />'}}))});await router.push(path);await router.isReady();wrapper=mount(ProductEdit,{global:{plugins:[ElementPlus,pinia,router],stubs:{SharedCompatiblePhoneSelector:{name:'SharedCompatiblePhoneSelector',props:['modelValue','disabled'],emits:['update:modelValue','selected'],template:'<div data-test="phone-member-picker" />'},ElForm:{props:['model','rules'],methods:{validate:()=>Promise.resolve(true)},template:'<form><slot /></form>'},ElSegmented:{props:['modelValue','options'],emits:['update:modelValue'],template:'<div><button v-for="option in options" type="button" @click="$emit(\'update:modelValue\',option.value)">{{option.label}}</button></div>'},ElSelect:{props:['modelValue'],emits:['update:modelValue','change'],template:'<select :value="modelValue" @change="$emit(\'update:modelValue\',$event.target.value)"><slot /></select>'},ElOption:{props:['value','label'],template:'<option :value="value">{{label}}</option>'}}}});await flushPromises();return router}
describe('project standard-phone selection',()=>{
  it('prefills the verified phone code, owner and sole template on the catalog entry',async()=>{
    products.getBomTemplateMaterials.mockResolvedValue({outputQuantity:'1',items:[]})
    const template={bomId:74,processId:14,routeName:'无 UV',routeCode:'NOR',versionNo:'V2',defaultForRoute:true,defaultForProduct:true}
    products.getProductBomTemplateOptions.mockResolvedValue([template])
    let finish!:(value:string)=>void
    reference.getProjectPhoneCode.mockImplementationOnce(()=>new Promise(resolve=>{finish=resolve})).mockResolvedValueOnce('1217')
    const router=await start('/products/50/models/create',['*'])
    router.addRoute({path:'/projects',component:{template:'<div/>'}})
    const select=wrapper!.findComponent({name:'SharedCompatiblePhoneSelector'})
    const save=()=>wrapper!.findAll('button').find(b=>b.text()==='保存')!
    select.vm.$emit('selected',[{...phone,phoneModelId:71,modelName:'Apple iPhone 17 Pro',phoneModelCode:'1144'}])
    await flushPromises();expect(save().attributes('disabled')).toBeDefined()
    select.vm.$emit('selected',[phone]);await flushPromises();finish('1144');await flushPromises()
    expect(reference.getProjectPhoneCode.mock.calls).toEqual([[71],[72]])
    expect(wrapper!.text()).toContain('1217');expect(wrapper!.text()).not.toContain('1144')
    await save().trigger('click');await flushPromises()
    expect(products.createProduct).toHaveBeenCalledWith(expect.objectContaining({parentProductId:50,
      productName:'骑士 · Apple iPhone 18 Pro',ownerUserId:7,versionNo:'A',phoneModelCode:'1217',phoneModelId:72,
      bomTemplateId:74,bomTemplateProcessId:14,surfaceProcess:'',coreProcess:''}))
  })
  it('keeps UV and non-UV selectable and blocks save when the selected code cannot be verified',async()=>{
    products.getProductBomTemplateOptions.mockResolvedValue([
      {bomId:74,processId:14,routeName:'无 UV',routeCode:'NOR',defaultForProduct:true,defaultForRoute:true},
      {bomId:79,processId:15,routeName:'有 UV',routeCode:'UV',defaultForRoute:true}])
    reference.getProjectPhoneCode.mockRejectedValueOnce(new Error('机型编码待核对')).mockResolvedValueOnce('1144')
    await start('/products/50/models/create',['project:view','bom:write','documents:write','process:write'])
    const field=wrapper!.findAllComponents(ElFormItem).find(item=>item.props('label')==='BOM 模板')!
    expect(field.findAllComponents(ElSelect)[0].props('modelValue')).toBeUndefined()
    wrapper!.findComponent({name:'SharedCompatiblePhoneSelector'}).vm.$emit('selected',[{...phone,phoneModelId:71,modelName:'Apple iPhone 17 Pro',phoneModelCode:'1144'}])
    await flushPromises()
    expect(wrapper!.get('[role="alert"]').text()).toContain('机型编码待核对')
    expect(wrapper!.findAll('button').find(b=>b.text()==='保存')!.attributes('disabled')).toBeDefined()
    expect(reference.getPhoneCompatibleMolds).not.toHaveBeenCalled()
    await wrapper!.findAll('button').find(b=>b.text()==='重试')!.trigger('click');await flushPromises()
    expect(wrapper!.text()).toContain('1144')
    expect(products.createProduct).not.toHaveBeenCalled()
  })
  it('shows only the selected route’s default materials and exact quantities before saving', async () => {
    products.getProductBomTemplateOptions.mockResolvedValue([
      {bomId:74,processId:14,routeName:'无 UV',defaultForRoute:true},
      {bomId:79,processId:15,routeName:'有 UV',defaultForRoute:true}
    ])
    let finishFirst!: (rows: unknown) => void
    products.getBomTemplateMaterials.mockImplementationOnce(() => new Promise(resolve => { finishFirst = resolve }))
      .mockResolvedValueOnce({outputQuantity:'1',items:[{itemId:2,routeId:15,name:'透明色粉',quantity:'0.01160001',unit:'g'}]})
    await start('/products/50/models/create',['*'])
    const process = wrapper!.findAllComponents(ElFormItem).find(f => f.props('label') === 'BOM 模板')!.findAllComponents(ElSelect)[0]
    expect(products.getBomTemplateMaterials).not.toHaveBeenCalled()
    process.vm.$emit('change',14); await flushPromises()
    process.vm.$emit('change',15); await flushPromises()
    finishFirst({outputQuantity:'1',items:[{itemId:1,routeId:14,name:'上一条工艺',quantity:'1',unit:'g'}]})
    await flushPromises()
    expect(products.getBomTemplateMaterials.mock.calls).toEqual([[50,74,14],[50,79,15]])
    expect(wrapper!.get('.catalog-materials').text()).toContain('透明色粉')
    expect(wrapper!.get('.catalog-materials').text()).toContain('0.01160001')
    expect(wrapper!.get('.catalog-materials').text()).not.toContain('上一条工艺')
    expect(products.createProduct).not.toHaveBeenCalled()
  })
  it('uses the selected product BOM and opens the new model draft directly',async()=>{
    products.getProductPage.mockResolvedValue({content:[
      {productId:50,productName:'亮甲 2.0',productCode:'NBA4030',seriesName:'亮甲 2.0',status:'archived'}
    ]})
    products.getProductBomTemplateOptions.mockResolvedValue([
      {bomId:74,name:'通用用料',templateName:'亮甲通用模板',versionNo:'V3',colors:'紫色',routeName:'染色-无UV打印',processId:14,routeCode:'NO-UV',defaultForRoute:true,defaultForProduct:true}
    ])
    products.createProduct.mockResolvedValue({productId:88,productCode:'PRD-88',bomDraftId:115})
    const router=await start()
    router.addRoute({path:'/projects',component:{template:'<div />'}})
    useUserStore().permissions=['*']
    await wrapper!.findAll('button').find(b=>b.text()==='新型号线')!.trigger('click')
    wrapper!.findAllComponents(ElSelect).find(s=>s.find('option[value="50"]').exists())!.vm.$emit('update:modelValue',50)
    await flushPromises()
    expect(products.getProductBomTemplateOptions).toHaveBeenCalledWith(50)
    const field=wrapper!.findAllComponents(ElFormItem).find(item=>item.props('label')==='BOM 模板')!
    expect(field.get('option[value="74"]').text()).toBe('亮甲通用模板 · 紫色 · V3')
    expect(field.findAllComponents(ElSelect).at(-1)!.props('modelValue')).toBe(74)
    wrapper!.findComponent({name:'SharedCompatiblePhoneSelector'}).vm.$emit('selected',[phone])
    await flushPromises()
    await wrapper!.findAll('button').find(b=>b.text()==='保存')!.trigger('click')
    await flushPromises()
    expect(products.createProduct).toHaveBeenCalledWith(expect.objectContaining({
      parentProductId:50,bomTemplateId:74,bomTemplateProcessId:14,phoneModelId:72,phoneModelCode:'1217'
    }))
    expect(router.currentRoute.value).toMatchObject({path:'/projects',query:{
      tab:'in_progress',productId:'88',section:'bom',bomId:'115'
    }})
  })
  it('uses the explicitly linked UV process even when another route is the product default',async()=>{
    products.getProductPage.mockResolvedValue({content:[]})
    products.getProductDetail.mockResolvedValue({productId:50,basicInfo:{productName:'亮甲 2.0',productType:'product_line',productCode:'NBA4030',status:'archived'}})
    products.getProductBomTemplateOptions.mockResolvedValue([
      {bomId:74,processId:14,routeCode:'R-DYE',name:'亮甲',routeName:'染色无 UV',versionNo:'V2',defaultForRoute:true,defaultForProduct:true},
      {bomId:74,processId:15,routeCode:'R-UV',name:'亮甲',routeName:'染色带 UV',versionNo:'V2',defaultForRoute:true}])
    await start('/products/create?templateProduct=50&templateBom=74&templateProcess=15')
    useUserStore().permissions=['*']
    await flushPromises()
    expect(products.getProductDetail).toHaveBeenCalledWith(50)
    const fields=wrapper!.findAllComponents(ElFormItem).find(item=>item.props('label')==='BOM 模板')!.findAllComponents(ElSelect)
    expect(fields.map(field=>field.props('modelValue'))).toEqual([15,74])
  })
  it.each([['stage=4','pilot'],['step=mold-design','mold-design'],['step=ship','ship']])('fills a missing research code and returns through %s without resaving legacy stages or costs',async(query,step)=>{
    products.getProductDetail.mockResolvedValue({basicInfo:{productCode:'PRD-42',productName:'透甲2.0',productType:'product_line',productFlowMode:'new_product_line',status:'released',productSpecificCode:null,currentStage:'小批量试产',currentStepNo:4,expectedArrivalAt:'2026-11-01T10:00:00'},costBreakdown:[],testItems:[]});
    products.updateProduct.mockResolvedValue({});
    const router=await start(`/products/42/edit?source=research&${query}`);
    expect(router.currentRoute.value.path).toBe('/products/42/edit');expect(wrapper!.find('input[aria-label="两位产品特定编码"]').exists()).toBe(true);
    expect(wrapper!.text()).not.toContain('完整 22 步开发流程');
    await wrapper!.get('input[aria-label="两位产品特定编码"]').setValue('TG');
    await wrapper!.findAll('button').find(b=>b.text()==='保存产品特定编码')!.trigger('click');await flushPromises();
    expect(products.updateProduct).toHaveBeenCalledWith(42,{productSpecificCode:'TG'});expect(products.updateProductBasicInfo).not.toHaveBeenCalled();
    expect(router.currentRoute.value).toMatchObject({path:'/product-research',query:{productId:'42',step}});expect(useCollaborationWorkspace().revision).toBe(1);
  })
  it('keeps an existing product code readonly and rejects malformed initial codes without a write',async()=>{
    const detail={basicInfo:{productCode:'PRD-42',productName:'透甲2.0',productType:'product_line',productFlowMode:'new_product_line',status:'developing',productSpecificCode:'TG'},costBreakdown:[],testItems:[]};
    productIdentity.getProductSpecificCodeStatus.mockResolvedValueOnce({productId:42,specificCode:'TG',state:'referenced',editable:false,referenced:true,reason:'产品特定编码已被业务引用'});
    products.getProductDetail.mockResolvedValue(detail);await start('/products/42/edit?source=research&stage=1');
    expect(wrapper!.get('input[aria-label="两位产品特定编码"]').element).toHaveProperty('readOnly',true);expect(wrapper!.findAll('button').some(b=>b.text()==='保存产品特定编码')).toBe(false);
    wrapper!.unmount();wrapper=undefined;productIdentity.getProductSpecificCodeStatus.mockResolvedValueOnce({productId:42,specificCode:'',state:'missing',editable:true,referenced:false,reason:'产品线尚未登记产品特定编码，可以补填。'});products.getProductDetail.mockResolvedValue({...detail,basicInfo:{...detail.basicInfo,productSpecificCode:null}});await start('/products/42/edit?source=research&stage=1');
    await wrapper!.get('input[aria-label="两位产品特定编码"]').setValue('T1');await wrapper!.findAll('button').find(b=>b.text()==='保存产品特定编码')!.trigger('click');await flushPromises();expect(products.updateProduct).not.toHaveBeenCalled();
  })
  it('keeps the selected phone code and links the confirmed archive without creating another mold',async()=>{
    await start();await wrapper!.findAll('button').find(b=>b.text()==='新型号线')!.trigger('click');await flushPromises()
    wrapper!.findAllComponents(ElSelect).find(s=>s.find('option[value="50"]').exists())!.vm.$emit('update:modelValue',50);await flushPromises()
    wrapper!.findComponent({name:'SharedCompatiblePhoneSelector'}).vm.$emit('selected',[phone]);await flushPromises()
    wrapper!.findAllComponents(ElSelect).find(s=>s.find('option[value="67"]').exists())!.vm.$emit('update:modelValue',67);await flushPromises()
    const model=wrapper!.findAllComponents(ElFormItem).find(item=>item.props('label')==='适配机型')!
    expect(model.get('input').element).toHaveProperty('value','Apple iPhone 18 Pro');expect(wrapper!.text()).toContain('原刻码 1144')
    await wrapper!.findAll('button').find(b=>b.text().includes('保存'))!.trigger('click');await flushPromises()
    expect(products.createProduct).toHaveBeenCalledWith(expect.objectContaining({phoneModelId:72,phoneModelCode:'1217',model:'Apple iPhone 18 Pro',parentProductId:50,moldAction:'none'}))
    expect(archives.linkCollaborationProjects).toHaveBeenCalledWith(45,[88],true,undefined,true)
    expect(useCollaborationWorkspace().revision).toBe(2)
    expect(wrapper!.find('option[value="47"]').exists()).toBe(false)
  })
  it('leaves existing project identity untouched and does not expose the new-member picker',async()=>{
    const detail={basicInfo:{phoneModelId:72 as number|null,status:'developing',productCode:'OLD',productName:'原项目',productFlowMode:'new_model_variant',productType:'model_variant',seriesName:'骑士',model:'Old phone name snapshot',phoneModelCode:'1217',color:'',material:'PC+TPU',versionNo:'A',estimatedCost:0,parentProductName:'骑士'},costBreakdown:[],testItems:[]};products.getProductDetail.mockResolvedValue(detail);await start('/products/7/edit');
    expect(wrapper!.find('[data-test="phone-member-picker"]').exists()).toBe(false);const model=wrapper!.findAllComponents(ElFormItem).find(item=>item.props('label')==='适配机型')!.get('input');expect(model.element).toHaveProperty('readOnly',true);expect(model.element).toHaveProperty('value','Old phone name snapshot');
    expect(reference.getPhoneCompatibleMolds).not.toHaveBeenCalled();expect(products.updateProduct).not.toHaveBeenCalled();expect(archives.linkCollaborationProjects).not.toHaveBeenCalled();
    wrapper!.unmount();wrapper=undefined;detail.basicInfo.phoneModelId=null;products.getProductDetail.mockResolvedValue(detail);await start('/products/7/edit');expect(wrapper!.findAllComponents(ElFormItem).find(item=>item.props('label')==='适配机型')!.get('input').element).toHaveProperty('readOnly',false);
  })
  it('invalidates related views when a project was saved even if linking must be retried',async()=>{
    await start();await wrapper!.findAll('button').find(b=>b.text()==='新型号线')!.trigger('click');await flushPromises()
    wrapper!.findAllComponents(ElSelect).find(s=>s.find('option[value="50"]').exists())!.vm.$emit('update:modelValue',50);await flushPromises()
    wrapper!.findComponent({name:'SharedCompatiblePhoneSelector'}).vm.$emit('selected',[phone]);await flushPromises()
    wrapper!.findAllComponents(ElSelect).find(s=>s.find('option[value="67"]').exists())!.vm.$emit('update:modelValue',67);await flushPromises()
    archives.linkCollaborationProjects.mockRejectedValueOnce(new Error('重试关联'))
    const save=()=>wrapper!.findAll('button').find(b=>b.text().includes('保存'))!.trigger('click')
    await save();await flushPromises();expect(useCollaborationWorkspace().revision).toBe(1)
    await save();await flushPromises();expect(products.createProduct).toHaveBeenCalledTimes(1);expect(archives.linkCollaborationProjects).toHaveBeenCalledTimes(2);expect(useCollaborationWorkspace().revision).toBe(2)
  })
  it('refreshes on-sale choices without losing the selected phone or submitting a retired product',async()=>{
    await start();await wrapper!.findAll('button').find(b=>b.text()==='新型号线')!.trigger('click');await flushPromises()
    wrapper!.findAllComponents(ElSelect).find(s=>s.find('option[value="50"]').exists())!.vm.$emit('update:modelValue',50);await flushPromises()
    wrapper!.findComponent({name:'SharedCompatiblePhoneSelector'}).vm.$emit('selected',[phone]);await flushPromises()
    metadata.getSalesCatalog.mockResolvedValue([{id:50,salesStatus:'off_sale'},{id:47,salesStatus:'off_sale'}]);useCollaborationWorkspace().changed();await flushPromises()
    expect(wrapper!.get('option[value="50"]').attributes('disabled')).toBeDefined()
    expect(wrapper!.findAllComponents(ElFormItem).find(item=>item.props('label')==='适配机型')!.get('input').element).toHaveProperty('value','Apple iPhone 18 Pro')
    await wrapper!.findAll('button').find(b=>b.text().includes('保存'))!.trigger('click');await flushPromises();expect(products.createProduct).not.toHaveBeenCalled()
  })

})
