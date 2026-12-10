import ElementPlus, { ElInput, ElSelect } from 'element-plus'
import { flushPromises, mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { useUserStore } from '@/stores/user'
import { expect, it, vi } from 'vitest'
import { createMemoryHistory, createRouter } from 'vue-router'

import BomTemplateConfiguration from '../BomTemplateConfiguration.vue'

const api = vi.hoisted(() => ({
  getBomTemplateDirectory: vi.fn(),
  getBomTemplateMaterials: vi.fn(),
  setDefaultBomTemplate: vi.fn(),
  getMasterDataStatus: vi.fn(),
  refreshAllMesBoms: vi.fn(),
  getProductBomTemplateConfiguration: vi.fn(),
  saveProductBomTemplateConfiguration: vi.fn()
}))

vi.mock('@/api/modules/product', () => api)
vi.mock('@/api/modules/masterData', () => api)


it('configures a named template from a BOM version belonging to the selected product', async () => {
  setActivePinia(createPinia())
  const source = { bomId: 67, name: '亮甲用料', versionNo: 'V2', colors: '紫色', processId:14, routeCode:'NO-UV',routeName:'无 UV',defaultForRoute:true,defaultForProduct:true }
  api.getBomTemplateDirectory.mockResolvedValue([{ productId:51,productName:'亮甲 2.0',productCode:'NBA4030',defaultBomId:67 }])
  api.getBomTemplateMaterials.mockResolvedValue({outputQuantity:'1',items:[{itemId:1,code:'YL1',name:'PC透明',quantity:'2.10000100',unit:'g'}]})
  api.getProductBomTemplateConfiguration.mockResolvedValueOnce({ sources: [source], templates: [] })
    .mockResolvedValue({ sources: [source], templates: [{
      templateId: 18, sourceBomId: 67, templateName: '亮甲通用模板', bomName: '亮甲用料', versionNo: 'V2',
      revision: 1, enabled: true
    }] })
  api.saveProductBomTemplateConfiguration.mockResolvedValue(18)
  const wrapper = mount(BomTemplateConfiguration, { global: { plugins: [ElementPlus] } })
  try {
    await flushPromises()
    expect(wrapper.text()).toContain('2.100001')
    expect(wrapper.text()).toContain('PC透明')
    await wrapper.get('summary').trigger('click')
    expect(api.getProductBomTemplateConfiguration).toHaveBeenCalledWith(51)
    await wrapper.findAll('button').find(button => button.text() === '新增模板')!.trigger('click')
    await flushPromises()
    wrapper.findAllComponents(ElSelect).at(-1)!.vm.$emit('update:modelValue', 67)
    wrapper.findAllComponents(ElInput).at(-1)!.vm.$emit('update:modelValue', '亮甲通用模板')
    await flushPromises()
    const save = [...document.querySelectorAll<HTMLButtonElement>('[role="dialog"] button')]
      .find(button => button.textContent?.trim() === '保存')
    expect(save?.disabled).toBe(false)
    save?.click()
    await flushPromises()
    expect(api.saveProductBomTemplateConfiguration).toHaveBeenCalledWith(51, undefined, {
      sourceBomId: 67, templateName: '亮甲通用模板', enabled: true, revision: undefined
    })
    expect(wrapper.text()).toContain('亮甲通用模板')
    expect(wrapper.text()).toContain('亮甲用料 · V2')
  } finally {
    wrapper.unmount()
  }
})

it('syncs all authorized products without selecting a product or writing a template', async () => {
  setActivePinia(createPinia())
  useUserStore().permissions = ['*']
  api.saveProductBomTemplateConfiguration.mockClear()
  api.getBomTemplateDirectory.mockResolvedValue([])
  api.getMasterDataStatus.mockResolvedValue({ mesBomRefreshEnabled: true })
  api.refreshAllMesBoms.mockResolvedValue([
    { productId: 51, productName: '亮甲 2.0', seriesCode: 'NBA4030', result: { sourceVersions: 2, newVersions: 1, retiredSources: 0 } },
    { productId: 52, productName: '天眼阶梯', seriesCode: 'NTEST', error: '工艺路线待对齐' },
    { productId: 53, productName: '幻甲', seriesCode: 'NDN4030',
      result: { sourceVersions: 3, newVersions: 0, retiredSources: 0, newCandidateBoms: 3, newCandidateRoutes: 2, candidateBoms: 3 } }
  ])
  const wrapper = mount(BomTemplateConfiguration, { global: { plugins: [ElementPlus] } })
  try {
    await flushPromises()
    await wrapper.findAll('button').find(button => button.text() === '同步全部 MES BOM')!.trigger('click')
    await flushPromises()
    const dialog = document.querySelector('[role="dialog"]')
    expect(api.refreshAllMesBoms).toHaveBeenCalledTimes(1)
    expect(dialog?.textContent).toContain('新增 1 个版本')
    expect(dialog?.textContent).toContain('工艺路线待对齐')
    expect(dialog?.textContent).toContain('新增 2 个工艺候选 · 新增 3 个 BOM 候选')
    expect(api.saveProductBomTemplateConfiguration).not.toHaveBeenCalled()
  } finally { wrapper.unmount() }
})

it('selects a variant without changing the default and passes that exact recipe to the new model',async()=>{
  setActivePinia(createPinia())
  useUserStore().permissions=['*']
  const router=createRouter({history:createMemoryHistory(),routes:[{path:'/',component:BomTemplateConfiguration},
    {path:'/products/create',component:{template:'<div />'}}]})
  await router.push('/')
  api.getBomTemplateDirectory.mockResolvedValue([{productId:51,productName:'亮甲 2.0',productCode:'NBA4030',defaultBomId:67},
    {productId:52,productName:'新品',productCode:'P2',defaultBomId:null}])
  api.getProductBomTemplateConfiguration.mockResolvedValue({templates:[],sources:[
    {bomId:67,name:'亮甲',versionNo:'V2',colors:'紫色',routeName:'无 UV',processId:14,routeCode:'NO-UV',defaultForRoute:true,defaultForProduct:true},
    {bomId:68,name:'亮甲',versionNo:'V2',colors:'紫色',routeName:'带 UV',processId:15,routeCode:'UV',defaultForRoute:true,defaultForProduct:false}]})
  api.getBomTemplateMaterials.mockImplementation(async(_product,id)=>({outputQuantity:'1',items:[
    {itemId:1,code:'YL1',name:'PC',quantity:id===68?'0.02000000':'0.01000000',unit:'g'}]}))
  const wrapper=mount(BomTemplateConfiguration,{global:{plugins:[router,ElementPlus]}})
  try{
    await flushPromises()
    expect(wrapper.text()).toContain('待补用料')
    expect(wrapper.text()).toContain('0.01')
    wrapper.getComponent(ElSelect).vm.$emit('change',15)
    await flushPromises()
    expect(wrapper.text()).toContain('0.02')
    expect(api.setDefaultBomTemplate).not.toHaveBeenCalled()
    await wrapper.findAll('button').find(b=>b.text()==='引用到新型号')!.trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.query).toEqual({templateProduct:'51',templateBom:'68',templateProcess:'15'})
  }finally{wrapper.unmount()}
})
