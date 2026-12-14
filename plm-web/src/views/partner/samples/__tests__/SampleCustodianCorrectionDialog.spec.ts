import {mount,flushPromises,type VueWrapper} from '@vue/test-utils'
import {createPinia,setActivePinia} from 'pinia'
import ElementPlus,{ElCheckbox,ElInput} from 'element-plus'
import {afterEach,beforeEach,describe,expect,it,vi} from 'vitest'
import {useUserStore} from '@/stores/user'
import type {SampleBatch,SampleIdentity} from '@/types/sampleManagement'
import Dialog from '../SampleCustodianCorrectionDialog.vue'

const api=vi.hoisted(()=>({query:vi.fn(),bulk:vi.fn(),custodians:vi.fn()}))
vi.mock('@/api/modules/sampleManagement',()=>({querySampleIdentities:api.query,sampleIdentityBulkAction:api.bulk}))
vi.mock('@/api/modules/samples',()=>({getSampleCustodians:api.custodians}))
vi.mock('@/api/modules/partner',()=>({newRequestId:()=> 'custodian-correction-request'}))
const sample=(id:number,code:string,batches:SampleBatch[]):SampleIdentity=>({id,code,sampleIdentityId:id,sampleCode:code,name:'透明保护壳',productName:'透明保护壳',specName:'iPhone 17 蓝色',phoneName:'iPhone 17',version:4,sourceType:'catalog',domain:'partner',colorName:'蓝色',balances:{onhand:3,available:3,borrowed:0,retained:0,damaged:0},batches})
const batch=(id:number,receiptStatus:'active'|'voided'='active'):SampleBatch=>({id,code:`SP-${id}`,version:2,receiptStatus,receivedDate:'2026-12-10',receivedQty:3,effectiveReceivedQty:receiptStatus==='active'?3:0,ownerName:'原登记人',ownerUserId:5,phoneName:'iPhone 17',colorName:'蓝色',balances:{onhand:3,available:3,borrowed:0,retained:0,damaged:0}})
const selectedSample=sample(71,'SY-000071',[batch(91),batch(92,'voided')])
let wrapper:VueWrapper
beforeEach(()=>{
 vi.clearAllMocks();sessionStorage.clear();setActivePinia(createPinia())
 const user=useUserStore();user.token='engineer';user.profile={userId:1} as never;user.permissions=['samples:write']
 api.query.mockResolvedValue({content:[selectedSample],totalElements:1})
 api.bulk.mockResolvedValue({content:[selectedSample]})
 api.custodians.mockResolvedValue({content:[{userId:8,name:'正确保管人',departmentName:'样品室'}]})
})
afterEach(()=>{wrapper?.unmount();document.body.innerHTML='';sessionStorage.clear()})
async function start(samples=[selectedSample]){
 wrapper=mount(Dialog,{props:{samples},global:{plugins:[ElementPlus],stubs:{Teleport:true,ElSelect:{name:'ElSelect',props:['modelValue','placeholder','ariaLabel','disabled','loading'],emits:['update:modelValue'],template:'<select :aria-label="ariaLabel" :disabled="disabled" :value="modelValue" @change="$emit(\'update:modelValue\',$event.target.value)"><slot/></select>'},ElOption:{props:['value','label'],template:'<option :value="value">{{label}}</option>'}}},attachTo:document.body})
 await flushPromises()
}
const click=async(label:string)=>{await wrapper.findAll('button').find(button=>button.text()===label)!.trigger('click');await flushPromises()}
describe('batch receipt custodian correction',()=>{
 it('shows only effective receipt batches and leaves them unchecked until explicitly selected',async()=>{
  await start();expect(api.query).toHaveBeenCalledWith({ids:[71],details:true});expect(wrapper.findAll('.custodian-row')).toHaveLength(1);expect(wrapper.text()).toContain('当前登记保管人：原登记人');expect(wrapper.findAllComponents(ElCheckbox)).toHaveLength(1);expect(wrapper.getComponent(ElCheckbox).props('modelValue')).toBe(false);expect(wrapper.text()).toContain('SP-91')
 })
 it('submits only the checked batches and one selected system user with a required reason',async()=>{
  const second=sample(72,'SY-000072',[batch(93)])
  api.query.mockResolvedValue({content:[selectedSample,second],totalElements:2})
  await start([selectedSample,second]);const checks=wrapper.findAllComponents(ElCheckbox);checks[0]!.vm.$emit('update:modelValue',true);checks[1]!.vm.$emit('update:modelValue',true);await flushPromises()
  await click('确认更正保管人');expect(api.bulk).not.toHaveBeenCalled();expect(wrapper.text()).toContain('请选择正确的系统保管人')
  wrapper.getComponent({name:'SampleCustodianSelect'}).vm.$emit('update:modelValue',8);wrapper.getComponent({name:'SampleCustodianSelect'}).vm.$emit('update:name','正确保管人')
  const reason=wrapper.findComponent(ElInput);reason.vm.$emit('update:modelValue','收样时误选保管人');await flushPromises();await click('确认更正保管人')
  expect(api.bulk).toHaveBeenCalledWith('correct_custodian',expect.objectContaining({requestId:'custodian-correction-request',ownerUserId:8,reason:'收样时误选保管人',items:[{sampleIdentityId:71,version:4,allocations:[{batchId:91,batchVersion:2}]},{sampleIdentityId:72,version:4,allocations:[{batchId:93,batchVersion:2}]}]}));expect(wrapper.emitted('saved')).toEqual([[[71,72]]])
 })
 it('retries an ambiguous response with the identical correction command',async()=>{
  api.bulk.mockRejectedValueOnce(Object.assign(new Error('网络中断'),{isAxiosError:true}))
  await start();wrapper.getComponent(ElCheckbox).vm.$emit('update:modelValue',true);wrapper.getComponent({name:'SampleCustodianSelect'}).vm.$emit('update:modelValue',8);wrapper.getComponent({name:'SampleCustodianSelect'}).vm.$emit('update:name','正确保管人');wrapper.findComponent(ElInput).vm.$emit('update:modelValue','收样时误选保管人');await flushPromises()
  await click('确认更正保管人');const payload=api.bulk.mock.calls[0]![1];expect(wrapper.text()).toContain('保存结果待核对');await click('核对本次保存结果');expect(api.bulk.mock.calls[1]![1]).toEqual(payload);expect(wrapper.emitted('saved')).toHaveLength(1)
 })
 it('reopens an ambiguous correction and refreshes only the identities in the original request',async()=>{
  const payload={requestId:'original-custodian-correction',ownerUserId:8,reason:'收样时误选保管人',items:[{sampleIdentityId:71,version:4,allocations:[{batchId:91,batchVersion:2}]}]}
  sessionStorage.setItem('plm:sample-command:1:custodian-correction:71,72',JSON.stringify(payload));const second=sample(72,'SY-000072',[batch(93)]);api.query.mockResolvedValue({content:[selectedSample,second],totalElements:2})
  await start([selectedSample,second]);expect(wrapper.findAllComponents(ElCheckbox).every(check=>check.props('modelValue')===false)).toBe(true);await click('核对本次保存结果');expect(api.bulk).toHaveBeenCalledWith('correct_custodian',payload);expect(wrapper.emitted('saved')).toEqual([[[71]]])
 })
})
