import { mount, flushPromises, type VueWrapper } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import ElementPlus, { ElInputNumber, ElMessageBox } from 'element-plus'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { useUserStore } from '@/stores/user'
import type { SampleIdentity } from '@/types/sampleManagement'
import Dialog from '../SampleSalesTransfer.vue'

const api = vi.hoisted(() => ({ query: vi.fn(), dispatch: vi.fn() }))
vi.mock('@/api/modules/sampleManagement', () => ({ querySampleIdentities: api.query, dispatchSalesSamples: api.dispatch }))
vi.mock('@/api/modules/partner', () => ({ newRequestId: () => 'sales-transfer-test' }))

const position = {positionKey:'cn-1', name:'北京库', site:'CN' as const, onhand:4, available:3, retained:1, damaged:0}
const sample: SampleIdentity = {
  id:9, sampleIdentityId:9, code:'SY-9', sampleCode:'SY-9', name:'黑色手机壳', specName:'黑色', domain:'model', sourceType:'model', version:1,
  balances:{onhand:14, available:13, retained:1, damaged:0, borrowed:0},
  batches:[{id:12, code:'SP-12', version:2, balances:{...position, borrowed:0,
    positions:[position, {...position, available:0, positionKey:'cn-2'}]}}],
}
let wrapper: VueWrapper
async function start() {
  wrapper = mount(Dialog, {
    props:{samples:[sample], departments:[{id:'A',name:'一部'}]},
    global:{plugins:[ElementPlus], stubs:{Teleport:true, ElDatePicker:true,
      ElSelect:{name:'ElSelect',props:['modelValue'],emits:['update:modelValue'],template:`<select :value="modelValue" @change="$emit('update:modelValue',$event.target.value)"><slot/></select>`},
      ElOption:{name:'ElOption',props:['label','value'],template:'<option :value="value">{{label}}</option>'},
    }},
  })
  await flushPromises()
}
const confirmButton = () => wrapper.get('button.el-button--primary')
async function fill() {
  await wrapper.findAll('select')[0]!.setValue('A')
  wrapper.getComponent(ElInputNumber).vm.$emit('update:modelValue',2)
  await flushPromises()
}
beforeEach(() => {
  setActivePinia(createPinia())
  const user=useUserStore()
  user.token='engineer'
  user.profile={userId:1} as never
  user.permissions=['samples:write']
  api.query.mockReset().mockResolvedValue({content:[sample]})
  api.dispatch.mockReset().mockResolvedValue({transfers:[22]})
  vi.spyOn(ElMessageBox,'confirm').mockResolvedValue('confirm' as never)
})
afterEach(() => {
  wrapper?.unmount()
  vi.restoreAllMocks()
  sessionStorage.clear()
  document.body.innerHTML=''
})

describe('sales transfers', () => {
  it('loads local good stock once and requires tracking for an overseas dispatch',async()=>{
    await start()
    expect(api.query).toHaveBeenCalledWith({ids:[9],details:true})
    expect(wrapper.findAllComponents(ElInputNumber)).toHaveLength(1)
    expect(wrapper.getComponent(ElInputNumber).props('max')).toBe(3)
    await fill()
    expect(confirmButton().attributes('disabled')).toBeUndefined()
    await wrapper.findAll('select')[1]!.setValue('MX')
    await flushPromises()
    expect(confirmButton().attributes('disabled')).toBeDefined()
    expect(api.dispatch).not.toHaveBeenCalled()
  })
  it('replays an unknown dispatch after remount with the original positions and request ID',async()=>{
    api.dispatch.mockRejectedValueOnce(Object.assign(new Error('网络中断'),{isAxiosError:true}))
    await start()
    await fill()
    await confirmButton().trigger('click')
    await flushPromises()
    const first=api.dispatch.mock.calls[0]![0]
    expect(first).toMatchObject({requestId:'sales-transfer-test',department:'A',site:'CN',
      items:[{batchId:12,identityId:9,positionKey:'cn-1',qty:2}]})
    wrapper.unmount()
    await start()
    expect(confirmButton().text()).toContain('核对本次保存结果')
    await confirmButton().trigger('click')
    await flushPromises()
    expect(api.dispatch.mock.calls[1]![0]).toEqual(first)
    expect(wrapper.emitted('saved')).toHaveLength(1)
    expect(api.query).toHaveBeenCalledTimes(1)
  })
  it('does not submit if the account changes while confirming',async()=>{
    vi.mocked(ElMessageBox.confirm).mockImplementationOnce(async()=>{
      useUserStore().token='another-account'
      return 'confirm' as never
    })
    await start()
    await fill()
    await confirmButton().trigger('click')
    await flushPromises()
    expect(api.dispatch).not.toHaveBeenCalled()
    expect(wrapper.emitted('close')).toHaveLength(1)
  })
})
