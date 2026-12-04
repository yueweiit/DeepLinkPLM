import {mount} from '@vue/test-utils'
import {describe,expect,it} from 'vitest'
import MoldSalesMatrix from '../components/MoldSalesMatrix.vue'
import type {MoldSalesMatrixPage,SalesProductOption} from '@/api/modules/moldSales'
const products:SalesProductOption[]=[{productLineId:51,productName:'亮甲 2.0'},{productLineId:999,productName:'新款自有研发'}]
const page=():MoldSalesMatrixPage=>({page:1,size:50,totalElements:20,totalPages:1,totalSalesQuantity:8000,productTotals:[{productLineId:51,salesQuantity:8000},{productLineId:999,salesQuantity:0}],status:{connected:true,canReadCost:false,canSync:false,capturedAt:null,sourceHash:null},content:[{rowKey:'combination:1,2',openedDate:'2024-06-12',openedDateSource:'first_order',brandIds:[1],brandNames:['OPPO'],phoneModelIds:[1,2],modelNames:['OPPO A40 / OPPO A60'],phoneCodes:['0070'],modelKind:'shared',totalSalesQuantity:3000,cells:[{productLineId:51,salesQuantity:3000,state:'historical',stateLabel:'历史销量·实物待核对',groupIds:[7],applicationIds:[],itemIds:[],registeredSets:0},{productLineId:999,salesQuantity:0,state:'draft',stateLabel:'申请草稿',groupIds:[],applicationIds:[8],itemIds:[],registeredSets:0}]}]})
describe('responsive phone-product matrix',()=>{
 it('keeps twenty-one product columns, phone identity and filtered totals in the same table',()=>{
  const selected=[...products,...Array.from({length:19},(_,index)=>({productLineId:index+100,productName:'产品 '+(index+3)}))]
  const wrapper=mount(MoldSalesMatrix,{props:{data:page(),products:selected},global:{stubs:{ElEmpty:true,ElButton:true}}})
  const table=wrapper.get('table')
  expect(table.findAll('thead th')).toHaveLength(23)
  expect(table.findAll('tbody tr')).toHaveLength(1)
  expect(table.findAll('tbody tr .product-cell')).toHaveLength(21)
  expect(table.findAll('tfoot tr')).toHaveLength(1)
  expect(table.findAll('tfoot tr > *')).toHaveLength(23)
  expect(table.get('tbody .pin-left').text()).toContain('OPPO A40 / OPPO A60')
  expect(table.get('.brand-cell').text()).toBe('0070 · OPPO')
  expect(table.get('.model-opening-date').text()).toBe('2024-06-12')
  expect(table.get('.model-opening-date').attributes('title')).toBe('按首笔有效订单日期补充')
  expect(table.get('tbody .pin-right').text()).toBe('3,000')
  expect(table.get('tfoot .pin-right').text()).toBe('8,000')
  expect(table.get('[data-product-key="product:999"]').text()).toContain('0')
  expect(table.get('[data-product-key="product:100"]').text()).toBe('—')
  wrapper.unmount()
 })
 it('passes the original source group to the reused detail entry without splitting a shared combination',async()=>{const data=page(),wrapper=mount(MoldSalesMatrix,{props:{data,products},global:{stubs:{ElEmpty:true}}});await wrapper.findAll('.matrix-cell-button')[0]!.trigger('click');expect(wrapper.emitted('open')).toEqual([[data.content[0]!.cells[0],data.content[0]]]);expect(wrapper.findAll('.matrix-record')).toHaveLength(1);expect(wrapper.findAll('.matrix-record .matrix-total')).toHaveLength(1);expect(wrapper.get('.model-badge').attributes('title')).toBe('通用组合 · 合计一次');wrapper.unmount()})
 it('does not create a details action or imply a physical mold from a historical number alone',()=>{const data=page();data.content[0]!.cells[0]!.groupIds=[];const wrapper=mount(MoldSalesMatrix,{props:{data,products:[products[0]!]},global:{stubs:{ElEmpty:true}}});expect(wrapper.find('.matrix-cell-button').exists()).toBe(false);expect(wrapper.find('.state-label').exists()).toBe(false);expect(wrapper.text()).not.toContain('历史销量·实物待核对');expect(data.content[0]!.cells[0]!.state).toBe('historical');expect(wrapper.text()).not.toContain('已有实物');wrapper.unmount()})
 it('keeps generic review evidence out of repeated cells while retaining codes and original detail actions',async()=>{const data=page();data.content[0]!.modelKind='unresolved';Object.assign(data.content[0]!.cells[1]!,{state:'needs_review',stateLabel:'待核对'});const wrapper=mount(MoldSalesMatrix,{props:{data,products},global:{stubs:{ElEmpty:true}}});expect(wrapper.get('.matrix-record').text()).not.toContain('待核对');expect(wrapper.get('.model-cell').text()).toContain('0070');expect(wrapper.get('.model-opening-date').text()).toBe('2024-06-12');expect(wrapper.findAll('.model-opening-date')).toHaveLength(1);expect(wrapper.find('.model-badge').exists()).toBe(false);expect(wrapper.findAll('.state-label')).toHaveLength(0);expect(wrapper.findAll('.matrix-cell-button')[0]!.attributes('aria-label')).toContain('历史销量·实物待核对');await wrapper.get('.matrix-total button').trigger('click');expect(wrapper.emitted('total')).toEqual([[data.content[0]]]);expect(wrapper.get('.matrix-record').text()).toContain('3,000');wrapper.unmount()})
 it('retains genuine production and stopped states and never fills unknown phone identity or quantities',()=>{const data=page();data.content[0]!.brandNames=[];data.content[0]!.modelNames=[];Object.assign(data.content[0]!.cells[0]!,{state:'paused',stateLabel:'已暂停',salesQuantity:null});Object.assign(data.content[0]!.cells[1]!,{state:'making',stateLabel:'制作中'});const wrapper=mount(MoldSalesMatrix,{props:{data,products},global:{stubs:{ElEmpty:true}}});expect(wrapper.get('.matrix-record').text()).toContain('已暂停');expect(wrapper.get('.matrix-record').text()).toContain('制作中');expect(wrapper.get('.brand-cell').text()).toContain('未登记品牌');expect(wrapper.get('.model-cell').text()).toContain('未登记型号');expect(wrapper.findAll('.matrix-cell-button')[0]!.text()).toContain('—');expect(wrapper.text()).not.toContain('已有实物');wrapper.unmount()})
 it('keeps a historical sort key intact and indicates the active direction accessibly',async()=>{
  const historical={productKey:'history:AB:airbag-liso',productLineId:null,productName:'羽绒服透明'}
  const wrapper=mount(MoldSalesMatrix,{props:{data:page(),products:[historical],sortKey:historical.productKey},global:{stubs:{ElEmpty:true,ElButton:true}}})
  const header=wrapper.get('thead th[aria-sort="descending"]')
  expect(header.get('button').text()).toBe('羽绒服透明↓')
  await header.get('button').trigger('click')
  expect(wrapper.emitted('sort')).toEqual([[historical.productKey]])
  await wrapper.setProps({sortDirection:'asc'})
  expect(wrapper.get('thead th[aria-sort="ascending"] button').text()).toBe('羽绒服透明↑')
  wrapper.unmount()
 })

 it('keeps historical product keys distinct and opens their original sales group without a mold ID',async()=>{
  const historical:SalesProductOption[]=[{productKey:'history:AB:airbag-pintura',productLineId:null,productName:'羽绒服喷油',historical:true},{productKey:'history:AB:airbag-liso',productLineId:null,productName:'羽绒服透明',historical:true}]
  const data=page();data.content[0]!.cells=historical.map((p,index)=>({productKey:p.productKey,productLineId:null,salesQuantity:index?11087:71397,state:'historical',stateLabel:'历史销售分类',sourceGroupKeys:[`${p.productKey}:0052`],groupIds:[],applicationIds:[],itemIds:[],registeredSets:0}));data.productTotals=historical.map((p,index)=>({productKey:p.productKey,productLineId:null,salesQuantity:index?11087:71397}));data.totalSalesQuantity=82484
  const wrapper=mount(MoldSalesMatrix,{props:{data,products:historical},global:{stubs:{ElEmpty:true}}})
  const cells=wrapper.findAll('.matrix-record .product-cell');expect(cells).toHaveLength(2);expect(cells[0]!.text()).toContain('71,397');expect(cells[1]!.text()).toContain('11,087');expect(wrapper.get('.matrix-foot').text()).toContain('82,484');await cells[1]!.get('button').trigger('click');expect(wrapper.emitted('open')).toEqual([[data.content[0]!.cells[1],data.content[0]]]);expect(data.content[0]!.cells[1]!.groupIds).toEqual([]);wrapper.unmount()
 })

})
