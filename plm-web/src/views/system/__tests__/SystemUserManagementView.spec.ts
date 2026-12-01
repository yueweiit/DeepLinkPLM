import { mount, flushPromises } from '@vue/test-utils'
import ElementPlus, { ElCheckbox, ElCheckboxGroup, ElInput, ElSelect, ElTag } from 'element-plus'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { PilotUser } from '@/types/pilot'
import { createPinia,setActivePinia } from 'pinia'
import { useUserStore } from '@/stores/user'
import PhoneObjectIdSelect from '@/components/PhoneObjectSelect/IdSelect.vue'
const api=vi.hoisted(()=>({getSystemUsers:vi.fn(),getSystemRoles:vi.fn(),saveSystemUser:vi.fn(),getSystemScopeOptions:vi.fn()}))
const languageApi=vi.hoisted(()=>({saveUserLanguage:vi.fn()}))
vi.mock('@/api/modules/pilot',()=>languageApi)
vi.mock('@/api/modules/system',()=>api)
vi.mock('@/components/FixedTableViewport/index.vue',()=>({default:{template:'<div><slot :table-height="400" /></div>'}}))
import SystemUserManagementView from '../SystemUserManagementView.vue'
const wrappers:ReturnType<typeof mount>[]=[]
const financeUser:PilotUser={userId:10,username:'finance01',displayName:'财务负责人',departmentName:'财务',status:'active',allPermissions:false,roleCode:'finance',allObjects:true,dingtalkUserId:'',permissions:['finance:read','finance:write','finance:export'],fieldGroups:[],scopes:[{entityType:'file',entityId:99}],version:7}
beforeEach(()=>{vi.clearAllMocks();setActivePinia(createPinia());useUserStore().token='account-test';api.getSystemUsers.mockResolvedValue([financeUser]);api.getSystemRoles.mockResolvedValue([{roleCode:'administrator',permissions:['*']},{roleCode:'finance',permissions:['finance:read','finance:write','finance:confirm','finance:export']}]);api.saveSystemUser.mockResolvedValue({saved:true})})
afterEach(()=>{wrappers.splice(0).forEach(w=>w.unmount())})
describe('existing system route now manages real accounts',()=>{
 it('refreshes only the signed-in account default when its profile preference changes without saving grants',async()=>{
  api.getSystemUsers.mockResolvedValue([{...financeUser,preferredLanguage:'zh-CN'},{...financeUser,userId:11,displayName:'其他账号',preferredLanguage:'zh-CN'}])
  const store=useUserStore();store.profile={userId:10,userName:'财务负责人',roleName:'财务',department:'财务',preferredLanguage:'zh-CN'}
  const w=mount(SystemUserManagementView,{global:{plugins:[ElementPlus]}});wrappers.push(w);await flushPromises()
  await w.getComponent(ElInput).setValue('finance01')
  store.profile={...store.profile,preferredLanguage:'es'};await flushPromises()
  expect((w.get('select[aria-label="默认语言 财务负责人"]').element as HTMLSelectElement).value).toBe('es')
  expect((w.get('select[aria-label="默认语言 其他账号"]').element as HTMLSelectElement).value).toBe('zh-CN')
  expect(w.getComponent(ElInput).props('modelValue')).toBe('finance01')
  expect(api.getSystemUsers).toHaveBeenCalledTimes(1);expect(api.saveSystemUser).not.toHaveBeenCalled();expect(languageApi.saveUserLanguage).not.toHaveBeenCalled()
 })

 it('sets an account default through the dedicated language API without submitting or replacing its grants',async()=>{
  api.getSystemUsers.mockResolvedValue([{...financeUser,preferredLanguage:'zh-CN'}])
  languageApi.saveUserLanguage.mockResolvedValue({userId:10,preferredLanguage:'es'})
  const w=mount(SystemUserManagementView,{global:{plugins:[ElementPlus]}});wrappers.push(w);await flushPromises()
  const select=w.get('select[aria-label="默认语言 财务负责人"]')
  await select.setValue('es');await flushPromises()
  expect(languageApi.saveUserLanguage).toHaveBeenCalledWith(10,'es','zh-CN');expect((select.element as HTMLSelectElement).value).toBe('es')
  expect(api.saveSystemUser).not.toHaveBeenCalled();expect(w.text()).toContain('财务负责人')
  languageApi.saveUserLanguage.mockRejectedValue(new Error('stale preference'))
  await select.setValue('zh-CN');await flushPromises()
  expect((select.element as HTMLSelectElement).value).toBe('es');expect(api.saveSystemUser).not.toHaveBeenCalled()
 })
 it('shows administrator grants as fixed and restores independently editable grants after changing roles',async()=>{
  const w=mount(SystemUserManagementView,{global:{plugins:[ElementPlus]}});wrappers.push(w);await flushPromises();expect(w.text()).toContain('财务负责人')
  await w.findAll('button').find(b=>b.text()==='编辑 / 授权')!.trigger('click');await flushPromises()
  const role=w.findAllComponents(ElSelect)[0]
  role.vm.$emit('update:modelValue','administrator');role.vm.$emit('change','administrator');await flushPromises()
  expect(w.text()).toContain('管理员拥有全部对象、所有字段、全部金额操作及账号配置权限；要收权请先切换为其他固定角色。')
  expect(w.findAllComponents(ElCheckboxGroup)[0].text()).toBe('全部权限')
  expect(w.findAllComponents(ElCheckbox)[0].props()).toMatchObject({modelValue:true,disabled:true})
  expect(w.findAllComponents(ElCheckboxGroup).map(g=>g.props())).toEqual(expect.arrayContaining([expect.objectContaining({modelValue:['*'],disabled:true}),expect.objectContaining({modelValue:['market','engineering','logistics','mexico','production'],disabled:true})]))
  expect(w.findAllComponents(ElSelect).slice(2).every(s=>s.props('disabled'))).toBe(true)
  expect(w.findAllComponents(ElInput).find(i=>i.props('placeholder')==='搜索名称或编码')!.props('disabled')).toBe(true)
  for(const label of ['查询','加入授权'])expect(w.findAll('button').find(b=>b.text()===label)!.attributes('disabled')).toBeDefined()
  expect(w.findComponent(ElTag).props('closable')).toBe(false)
  role.vm.$emit('update:modelValue','finance');role.vm.$emit('change','finance');await flushPromises()
  expect(w.text()).not.toContain('要收权请先切换为其他固定角色')
  expect(w.findAllComponents(ElCheckboxGroup).every(g=>!g.props('disabled'))).toBe(true)
  expect(w.findAllComponents(ElSelect).slice(2).every(s=>!s.props('disabled'))).toBe(true)
  expect(w.findComponent(ElTag).props('closable')).toBe(true)
  w.findAllComponents(ElCheckboxGroup)[0].vm.$emit('update:modelValue',['finance:read']);await flushPromises()
  await w.findAll('button').find(b=>b.text()==='保存真实账号与授权')!.trigger('click');await flushPromises()
  expect(api.saveSystemUser).toHaveBeenCalledWith(10,expect.objectContaining({roleCode:'finance',permissions:['finance:read'],beforeVersion:7,password:'',scopes:[{entityType:'file',entityId:99}]}));expect(api.getSystemUsers).toHaveBeenCalledTimes(2)
  // Stored subset flags do not reduce an account's actual administrator grant.
  api.getSystemUsers.mockResolvedValue([{...financeUser,allPermissions:true,allObjects:false,permissions:[],fieldGroups:[]}])
  await w.findAll('button').find(b=>b.text()==='刷新')!.trigger('click');await flushPromises()
  expect(w.find('.el-table').text()).toContain('管理员')
  await w.findAll('button').find(b=>b.text()==='编辑 / 授权')!.trigger('click');await flushPromises()
  expect(w.findAllComponents(ElSelect)[0].props('modelValue')).toBe('administrator')
  expect(w.findAllComponents(ElCheckboxGroup)[0].props('modelValue')).toEqual(['*'])
  expect(w.findAllComponents(ElCheckbox)[0].props()).toMatchObject({modelValue:true,disabled:true})
 })
 it('shows operation names and submits the selected permission keys',async()=>{
  api.getSystemUsers.mockResolvedValue([{...financeUser,roleCode:'domestic',permissions:['schedule:read']}])
  api.getSystemRoles.mockResolvedValue([{roleCode:'domestic',permissions:['schedule:read','schedule:write','mold-application:convert'],optionalPermissions:['samples:view-all']}])
  const w=mount(SystemUserManagementView,{global:{plugins:[ElementPlus]}})
  wrappers.push(w)
  await flushPromises()
  await w.findAll('button').find(button=>button.text()==='编辑 / 授权')!.trigger('click')
  await flushPromises()

  const permissions=w.findAllComponents(ElCheckboxGroup)[0].findAllComponents(ElCheckbox)
  expect(permissions.map(checkbox=>[checkbox.props('value'),checkbox.text()])).toEqual([
    ['schedule:read','查看开模排程'],
    ['schedule:write','编辑开模排程'],
    ['mold-application:convert','核对关联与开模建档'],
    ['samples:view-all','查看全部样品'],
  ])
  await permissions[1].get('input').setValue(true)
  await permissions[3].get('input').setValue(true)
  await w.findAll('button').find(button=>button.text()==='保存真实账号与授权')!.trigger('click')
  await flushPromises()
  expect(api.saveSystemUser).toHaveBeenCalledWith(10,expect.objectContaining({
    permissions:['schedule:read','schedule:write','samples:view-all'],
  }))
 })
 it('does not fabricate users when the real API fails',async()=>{api.getSystemUsers.mockRejectedValue(new Error('not connected'));const w=mount(SystemUserManagementView,{global:{plugins:[ElementPlus]}});wrappers.push(w);await flushPromises();expect(w.text()).toContain('真实账号加载失败');expect(w.text()).not.toContain('财务负责人')})
 it('browses authorized model objects by phone while retaining the business object ID in the pending scope',async()=>{
  api.getSystemScopeOptions.mockResolvedValue([{id:42,label:'MS-42 · 第一套',phoneModels:[{phoneModelId:101,brandId:1,brandName:'Apple',modelName:'iPhone 17 Pro Max',phoneModelCode:'0185'}]}]);const w=mount(SystemUserManagementView,{global:{plugins:[ElementPlus]}});wrappers.push(w);await flushPromises();await w.findAll('button').find(b=>b.text()==='编辑 / 授权')!.trigger('click');await flushPromises();await w.findAll('button').find(b=>b.text()==='查询')!.trigger('click');await flushPromises()
  expect(w.getComponent(PhoneObjectIdSelect).props('options')).toEqual([expect.objectContaining({id:42,phoneModels:[expect.objectContaining({phoneModelId:101,phoneModelCode:'0185'})]})]);w.getComponent(PhoneObjectIdSelect).vm.$emit('update:modelValue',42);await flushPromises();await w.findAll('button').find(b=>b.text()==='加入授权')!.trigger('click');await flushPromises();expect(w.text()).toContain('模具套 #42');expect(api.saveSystemUser).not.toHaveBeenCalled()
 })
})
