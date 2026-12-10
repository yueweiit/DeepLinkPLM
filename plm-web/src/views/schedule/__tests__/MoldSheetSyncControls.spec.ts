import {mount,flushPromises,type VueWrapper} from '@vue/test-utils'
import ElementPlus,{ElSwitch,ElCheckbox,ElSelect} from 'element-plus'
import {afterEach,beforeEach,describe,it,expect,vi} from 'vitest'
import type {SheetSyncStatus} from '@/api/modules/moldSheetSync'
const api=vi.hoisted(()=>({getMoldSheetSync:vi.fn(),updateMoldSheet:vi.fn(),saveMoldSheetSettings:vi.fn(),getMoldSheetFields:vi.fn(),resumeMoldSheetFields:vi.fn(),bindMoldSheet:vi.fn()}))
vi.mock('@/api/modules/moldSheetSync',()=>api)
import Controls from '../components/MoldSheetSyncControls.vue'
const state=(patch:Partial<SheetSyncStatus>={}):SheetSyncStatus=>({sourceUrl:'https://alidocs.dingtalk.com/source',canWrite:true,automatic:false,intervalMinutes:60,version:1,initializedAt:null,lastSuccessAt:null,lastError:null,running:false,...patch})
let v:VueWrapper
beforeEach(()=>{vi.resetAllMocks();api.getMoldSheetSync.mockResolvedValue(state())})
afterEach(()=>{v?.unmount();document.body.innerHTML='';vi.useRealTimers()})
async function start(dirty=false){v=mount(Controls,{props:{dirty,fields:[{key:'plannedMoldDeliveryDate',label:'计划模具交付日期',group:'engineering',kind:'date',maxLength:0}]},attachTo:document.body,global:{plugins:[ElementPlus],stubs:{ElDialog:{props:['modelValue'],template:'<section v-if="modelValue"><slot/><slot name="footer"/></section>'}}}});await flushPromises()}
const button=(name:string)=>v.findAll('button').find(b=>b.text()===name)!
describe('online schedule controls',()=>{
  it('allows read-only roles to inspect the sync history without mutation controls',async()=>{
    api.getMoldSheetSync.mockResolvedValue(state({canWrite:false,sourceUrl:null,lastSuccessAt:'2026-10-29',job:{
      run_id:'run-1',status:'completed',started_at:'2026-10-29',finished_at:'2026-10-29',
      result:{rows:[{sourceKey:'key',rowNo:3,style:'亮甲',model:'iPhone 18 Pro',state:'updated',moldSetId:557,candidates:[],sourceDates:{}}]}
    }}))
    api.getMoldSheetFields.mockResolvedValue({linked:true,fields:{plannedMoldDeliveryDate:{manual:true,sourceValue:'2026-10-18'}}})
    await start()
    expect(v.find('[aria-label="立即更新在线开模表"]').exists()).toBe(false)
    expect(v.findComponent(ElSwitch).exists()).toBe(false)
    await button('同步记录').trigger('click')
    await button('来源日期与人工保护').trigger('click')
    await flushPromises()
    expect(v.text()).toContain('人工维护，更新不覆盖')
    expect(v.text()).not.toContain('恢复跟随')
    expect(v.text()).not.toContain('立即更新')
    expect(api.updateMoldSheet).not.toHaveBeenCalled()
    expect(api.resumeMoldSheetFields).not.toHaveBeenCalled()
  })
  it('notices completed scheduled refreshes without losing local drafts',async()=>{vi.useFakeTimers();const job={run_id:'old',status:'completed',started_at:'2026-10-29',finished_at:'2026-10-29',source_hash:'sha',result:{sourceRows:42}};api.getMoldSheetSync.mockResolvedValue(state({version:5,automatic:true,initializedAt:'2026-10-29',job}));await start(true);api.getMoldSheetSync.mockResolvedValue(state({version:6,automatic:true,initializedAt:'2026-10-29',job:{...job,run_id:'new'}}));await vi.advanceTimersByTimeAsync(60000);await flushPromises();expect(v.emitted('updated')).toHaveLength(1);expect(v.get('[aria-label="立即更新在线开模表"]').attributes('disabled')).toBeDefined();expect(api.updateMoldSheet).not.toHaveBeenCalled()})
  it('blocks update when local drafts exist and blocks automatic mode before initial adoption',async()=>{await start(true);expect(v.get('[aria-label="立即更新在线开模表"]').attributes('disabled')).toBeDefined();expect(v.findComponent(ElSwitch).props('disabled')).toBe(true);expect(api.updateMoldSheet).not.toHaveBeenCalled()})
  it('polls a real job status and refreshes parent once after completion',async()=>{vi.useFakeTimers();api.updateMoldSheet.mockResolvedValue(state({version:2,running:true,job:{run_id:'run-1',status:'running',started_at:'2026-10-29',finished_at:null,source_hash:null,result:{}}}));await start();await v.get('[aria-label="立即更新在线开模表"]').trigger('click');await flushPromises();expect(api.updateMoldSheet).toHaveBeenCalledOnce();api.getMoldSheetSync.mockResolvedValue(state({version:3,initializedAt:'2026-10-29',lastSuccessAt:'2026-10-29',job:{run_id:'run-1',status:'completed',started_at:'2026-10-29',finished_at:'2026-10-29',source_hash:'sha',result:{sourceRows:42,matched:42,needsReview:0}}}));await vi.advanceTimersByTimeAsync(1500);await flushPromises();expect(v.emitted('updated')).toHaveLength(1);await vi.advanceTimersByTimeAsync(5000);expect(v.emitted('updated')).toHaveLength(1);expect(v.text()).toContain('来源 42 条')})
  it('shows settings failure without falsely enabling automatic updates',async()=>{api.getMoldSheetSync.mockResolvedValue(state({version:8,initializedAt:'2026-10-29'}));api.saveMoldSheetSettings.mockRejectedValue(new Error('设置已变化'));await start();v.findComponent(ElSwitch).vm.$emit('change',true);await flushPromises();expect(api.saveMoldSheetSettings).toHaveBeenCalledWith({version:8,automatic:true,intervalMinutes:60});expect(v.findComponent(ElSwitch).props('modelValue')).toBe(false)})
  it('preserves last successful status while displaying a failed job',async()=>{api.getMoldSheetSync.mockResolvedValue(state({version:8,initializedAt:'2026-10-28',lastSuccessAt:'2026-10-28',lastError:'读表失败，原排程保留'}));await start();await button('更新异常').trigger('click');expect(v.text()).toContain('读表失败，原排程保留');expect(v.text()).toContain('最近成功：')})
  it('requires selected protected fields and a reason, sending the current version for resume',async()=>{api.getMoldSheetSync.mockResolvedValue(state({version:8,initializedAt:'2026-10-29',lastSuccessAt:'2026-10-29',job:{run_id:'run-1',status:'completed',started_at:'2026-10-29',finished_at:null,source_hash:'sha',result:{rows:[{sourceKey:'key',rowNo:3,style:'亮甲',model:'iPhone 18 Pro',state:'updated',moldSetId:557,candidates:[557],sourceDates:{}}]}}}));api.getMoldSheetFields.mockResolvedValue({linked:true,version_no:9,identity:{style:'亮甲',model:'iPhone 18 Pro'},fields:{plannedMoldDeliveryDate:{manual:true,sourceValue:'2026-10-18'}}});api.resumeMoldSheetFields.mockResolvedValue({linked:true,version_no:10,fields:{plannedMoldDeliveryDate:{manual:false}}});await start();await button('同步记录').trigger('click');await button('来源日期与人工保护').trigger('click');await flushPromises();expect(v.text()).toContain('人工维护，更新不覆盖');v.findComponent(ElCheckbox).vm.$emit('change',true);await flushPromises();expect(button('确认恢复跟随').attributes('disabled')).toBeDefined();await v.get('[aria-label="恢复源表跟随原因"]').setValue('已重新核对在线表');await button('确认恢复跟随').trigger('click');await flushPromises();expect(api.resumeMoldSheetFields).toHaveBeenCalledWith(557,{version:9,fields:['plannedMoldDeliveryDate'],reason:'已重新核对在线表'})})
  it('offers only server candidates and records the explicit binding reason before starting refresh',async()=>{api.getMoldSheetSync.mockResolvedValue(state({job:{run_id:'run-1',status:'completed',started_at:'2026-10-29',finished_at:null,source_hash:'sha',result:{rows:[{sourceKey:'key',rowNo:24,style:'亮甲',model:'Honor X8D（复制）',state:'review',candidates:[598],sourceDates:{}}]}}}));api.bindMoldSheet.mockResolvedValue(state({version:2,running:true}));await start();await button('在线表设置').trigger('click');expect(button('关联并采用本行日期').attributes('disabled')).toBeDefined();v.findComponent(ElSelect).vm.$emit('update:modelValue',598);await v.get('[aria-label="源表关联原因"]').setValue('第二套复制模具');await button('关联并采用本行日期').trigger('click');await flushPromises();expect(api.bindMoldSheet).toHaveBeenCalledWith({sourceKey:'key',moldSetId:598,reason:'第二套复制模具'})})
})
