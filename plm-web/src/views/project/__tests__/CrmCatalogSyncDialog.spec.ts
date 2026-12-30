import { flushPromises, mount } from '@vue/test-utils'
import { ElMessageBox, ElTable, ElTableColumn } from 'element-plus'
import { computed, defineComponent } from 'vue'
import { beforeEach, describe, expect, it, vi } from 'vitest'
const api = vi.hoisted(() => ({
  getCrmSyncOptions: vi.fn(), getCrmDictionaries: vi.fn(), getCrmSyncStatus: vi.fn(),
  findCrmProducts: vi.fn(), getCrmSkuCandidates: vi.fn(), submitCrmSync: vi.fn(), retryCrmSync: vi.fn(),
  retryCrmSkuBinding: vi.fn()
}))
vi.mock('@/api/modules/crmCatalogSync', () => api)
vi.mock('@/stores/user', () => ({ useUserStore: () => ({ token: 'verified-session' }) }))
import Dialog from '../components/CrmCatalogSyncDialog.vue'

function openLaunchDialog(mappingCodes: string[] = [], renderReceipts = false, launch = true) {
  return mount(Dialog, {
    props: { modelValue: true, contextId: 35, launch, mappingCodes },
    global: {
      components: renderReceipts ? { ElTable, ElTableColumn } : {},
      directives: { loading: () => {} },
      stubs: {
        ElDialog: { template: '<div><slot/><slot name="footer"/></div>' },
        ElForm: { template: '<form><slot/></form>' },
        ElFormItem: { template: '<div><slot/></div>' },
        ElSelect: defineComponent({
          props: { modelValue: [String, Array], multiple: Boolean, disabled: Boolean },
          emits: ['update:modelValue'],
          setup(props, { emit }) {
            return { selection: computed({ get: () => props.modelValue, set: value => emit('update:modelValue', value) }) }
          },
          template: '<select v-model="selection" :multiple="multiple" :disabled="disabled"><option v-if="!multiple" value=""/><slot/></select>'
        }),
        ElOption: { props: ['label','value'], template: '<option :value="value">{{label}}</option>' },
        ElOptionGroup: { props: ['label'], template: '<optgroup :label="label"><slot/></optgroup>' },
        ElSwitch: { props: ['modelValue'], emits: ['update:modelValue'],
          template: '<input type="checkbox" :checked="modelValue" @change="$emit(\'update:modelValue\', $event.target.checked)"/>' },
        ElButton: { props: ['disabled'], template: '<button type="button" :disabled="disabled"><slot/></button>' },
        ElCheckboxGroup: { template: '<div><slot/></div>' }, ElCheckbox: { template: '<span><slot/></span>' },
        ElRadioGroup: { name: 'ElRadioGroup', emits: ['update:modelValue'], template: '<div><slot/></div>' },
        ElRadioButton: { template: '<span><slot/></span>' },
        ElRadio: { template: '<span><slot/></span>' },
        ElInput: { props: ['modelValue', 'type'], emits: ['update:modelValue'],
          template: `<textarea v-if="type === 'textarea'" :value="modelValue" @input="$emit('update:modelValue', $event.target.value)"/>
            <input v-else :value="modelValue" @input="$emit('update:modelValue', $event.target.value)"/>` },
        ElAlert: true,
        ElTag: { template: '<span><slot/></span>' },
        ElPagination: true, ElEmpty: true, ElInputNumber: true,
        ElTable: !renderReceipts, ElTableColumn: !renderReceipts
      }
    }
  })
}

describe('CRM 商品同步', () => {
  beforeEach(() => vi.clearAllMocks())

  it('shows the parent product and binds it from the model project before a SKU is released', async () => {
    const initial = { jobs: [], modelSync: [], receipts: [], link: null }
    api.getCrmSyncOptions.mockResolvedValue({
      enabled: true, canWrite: true, canPublish: false, canUnpublish: false,
      product: { id: 35, name: '骑士', launched: false, onSale: true }, skus: [], mappings: [], ...initial
    })
    api.getCrmDictionaries.mockResolvedValue({ catalog: [], brands: [] })
    api.findCrmProducts.mockResolvedValue({ total: 1, records: [
      { crmProductId: 'crm-product', productSeriesId: 'crm-series', productName: '骑士', seriesCode: 'NFA4020' }
    ] })
    api.submitCrmSync.mockResolvedValue({ jobId: 1 })
    api.getCrmSyncStatus.mockResolvedValue({
      ...initial, jobs: [{ jobId: 1, action: 'BIND_PRODUCT', state: 'done' }],
      link: { crmProductId: 'crm-product', seriesId: 'crm-series', catalog: {} }
    })
    const wrapper = openLaunchDialog([], false, false)
    try {
      await wrapper.setProps({ contextId: 99, modelProjectName: '骑士 · OP RENO 15 5G' })
      await flushPromises()
      expect(wrapper.get('.crm-scope').findAll('dt').map(label => label.text())).toEqual(['所属产品', '型号项目'])
      expect(wrapper.get('.crm-scope').findAll('dd').map(value => value.text())).toEqual(['骑士', '骑士 · OP RENO 15 5G'])
      const bindButton = () => wrapper.findAll('button').find(button => button.text() === '确认绑定所属产品')!
      expect(bindButton().attributes('disabled')).toBeDefined()
      await wrapper.findAll('button').find(button => button.text() === '查询')!.trigger('click')
      await flushPromises()
      await wrapper.get('select').setValue('crm-product')
      expect(bindButton().attributes('disabled')).toBeUndefined()
      await bindButton().trigger('click')
      await flushPromises()

      expect(api.submitCrmSync).toHaveBeenCalledWith(99, expect.objectContaining({
        action: 'UPDATE', createProduct: false, bindProductOnly: true,
        existingCrmProductId: 'crm-product', skus: [], mappingIds: []
      }))
      expect(api.getCrmSkuCandidates).not.toHaveBeenCalled()
      expect(wrapper.text()).toContain('已绑定')
      expect(wrapper.get('el-empty-stub').attributes('description')).toContain('待投产确认')
    } finally {
      wrapper.unmount()
    }
  })

  it('uses the same launch action for the selected mapping and the ordinary SKU that supports it', async () => {
    const product = { id: 35, name: '亮甲 2.0', launched: true, onSale: true }
    const result = { jobs: [], receipts: [], modelSync: [], link: null }
    api.getCrmSyncOptions.mockResolvedValue({
      enabled: true, canWrite: true, canPublish: true, canUnpublish: true, product, ...result,
      skus: [101, 102].map(id => ({
        sku: { id, parentId: 99, name: '普通 SKU', itemCode: 'NBA4030' + (id === 101 ? '1121' : '1122') + '01' },
        molds: [{ id: 90, name: '实物套', arrived: false }], linkedMoldSetIds: [], inContext: true
      })),
      mappings: [{ id: 7, code: 'NBA4030J112101', moldSetIds: [90], skuIds: [101, 102] }]
    })
    api.getCrmDictionaries.mockResolvedValue({ catalog: [
      { id: 'phone-template', kind: 'SPEC_TEMPLATE', name: '手机壳', revision: 3 }
    ], brands: [] })
    api.getCrmSyncStatus.mockResolvedValue({
      ...result,
      jobs: [{ jobId: 1, action: 'PUBLISH', state: 'done', result: { publication: 'PUBLISHED', syncStatus: 'SYNCED' } }],
      link: { crmProductId: 'crm-product', seriesId: 'crm-series', catalog: {} }
    })
    api.getCrmSkuCandidates.mockResolvedValue({ records: [], config: null })
    api.submitCrmSync.mockResolvedValue({ jobId: 1 })
    const wrapper = openLaunchDialog(['NBA4030J112101'])
    try {
      await flushPromises()
      await wrapper.findAll('select').find(select => select.text().includes('手机壳'))!.setValue('phone-template')
      await wrapper.findAll('button').find(button => button.text() === '一键上架 CRM')!.trigger('click')
      await flushPromises()
      expect(api.submitCrmSync).toHaveBeenCalledWith(35, expect.objectContaining({
        action: 'PUBLISH', createProduct: true, name: '亮甲 2.0', hasVersion: false, catalog: {
          templateId: 'phone-template', templateRevision: 3, source: 'SELF_DEVELOPED', supplierIds: []
        },
        skus: [{ skuId: 101, moldSetIds: [90] }, { skuId: 102, moldSetIds: [90] }], mappingIds: [7]
      }))
      expect(wrapper.text()).toContain('Shop 已上架')
    } finally {
      wrapper.unmount()
    }
  })

  it('publishes translated product details, enabled order modes, and selected CRM tags', async () => {
    const initial = { jobs: [], receipts: [], modelSync: [], link: null }
    api.getCrmSyncOptions.mockResolvedValue({
      ...initial, enabled: true, canWrite: true, canPublish: true,
      product: { id: 35, name: '亮甲 2.0', launched: true, onSale: true },
      skus: [{ sku: { id: 101, itemCode: 'NBA4030112101' }, molds: [], linkedMoldSetIds: [], inContext: true }],
      mappings: []
    })
    api.getCrmDictionaries.mockResolvedValue({
      catalog: [
        { id: 'phone-template', kind: 'SPEC_TEMPLATE', name: '手机壳', sales: { orderModes: ['NO_PRINT', 'PC_PRINT', 'TWO_IN_ONE'] } },
        { id: 'marketing', kind: 'TAG_GROUP', name: '营销', options: [
          { id: 'test-tag', name: '测试标签' }, { id: 'inactive-tag', name: '停用标签', active: false }
        ] },
        { id: 'inactive-group', kind: 'TAG_GROUP', name: '停用分组', active: false, options: [{ id: 'hidden-tag', name: '隐藏标签' }] }
      ],
      brands: []
    })
    api.getCrmSyncStatus.mockResolvedValue(initial)
    api.submitCrmSync.mockResolvedValue({ jobId: 1 })
    const wrapper = openLaunchDialog()
    try {
      await flushPromises()
      await wrapper.findAll('select').find(select => select.text().includes('手机壳'))!.setValue('phone-template')
      const modes = wrapper.get<HTMLSelectElement>('[data-test="crm-order-modes"]')
      const selectedModes = () => Array.from(modes.element.selectedOptions, option => option.value)
      expect(selectedModes()).toEqual(['NO_PRINT', 'TWO_IN_ONE'])
      expect(modes.find('option[value="PC_PRINT"]').exists()).toBe(false)
      const printing = wrapper.get('[data-test="crm-has-version"]')
      await printing.setValue(true)
      expect(selectedModes()).toEqual(['NO_PRINT', 'PC_PRINT', 'TWO_IN_ONE'])
      await modes.setValue(['NO_PRINT', 'PC_PRINT_X2'])
      await printing.setValue(false)
      expect(selectedModes()).toEqual(['NO_PRINT'])
      await printing.setValue(true)
      expect(selectedModes()).toEqual(['NO_PRINT', 'PC_PRINT_X2'])
      const publish = wrapper.findAll('button').find(button => button.text() === '一键上架 CRM')!
      await modes.setValue([])
      expect(publish.attributes('disabled')).toBeDefined()
      expect(wrapper.find('[error="上架前请启用至少一种可用下单方式"]').exists()).toBe(true)
      await modes.setValue(['NO_PRINT', 'PC_PRINT_X2'])

      const tags = wrapper.get('[data-test="crm-tags"]')
      expect(tags.findAll('option').map(option => option.text())).toEqual(['测试标签'])
      await tags.setValue(['test-tag'])
      expect(wrapper.get<HTMLInputElement>('[data-test="name"]').element.value).toBe('亮甲 2.0')
      await wrapper.get('[data-test="name"]').setValue('测试保护壳')
      await wrapper.get('[data-test="seriesNameEn"]').setValue('Test case')
      await wrapper.get('[data-test="seriesNameEs"]').setValue('Funda de prueba')
      await wrapper.get('[data-test="descriptionZh"]').setValue('中文内容')
      await wrapper.get('[data-test="descriptionEn"]').setValue('English description')
      await wrapper.get('[data-test="descriptionEs"]').setValue('Descripción en español')
      await publish.trigger('click')
      await flushPromises()

      expect(api.submitCrmSync).toHaveBeenCalledWith(35, expect.objectContaining({
        action: 'PUBLISH', createProduct: true, name: '测试保护壳', hasVersion: true,
        seriesNameEn: 'Test case', seriesNameEs: 'Funda de prueba', descriptionZh: '中文内容',
        descriptionEn: 'English description', descriptionEs: 'Descripción en español',
        catalog: expect.objectContaining({
          tagIds: ['test-tag'], sales: { orderModes: ['NO_PRINT', 'PC_PRINT_X2'] }
        })
      }))
    } finally {
      wrapper.unmount()
    }
  })

  it('shows the saved shared SKU mold status and refreshes it from the same receipt', async () => {
    const receipt = { externalSkuId: 'shared-7', mappingId: 7, crmSkuId: 'crm-7', itemCode: 'NBA4030J112101' }
    const result = { jobs: [], modelSync: [], link: { crmProductId: 'crm-product', seriesId: 'crm-series', catalog: {} } }
    api.getCrmSyncOptions.mockResolvedValue({
      enabled: true, canWrite: true, canPublish: true, canUnpublish: true,
      product: { id: 35, name: '亮甲 2.0', launched: true, onSale: true }, skus: [], mappings: [],
      ...result, receipts: [{ ...receipt, moldStatus: '2' }]
    })
    api.getCrmSyncStatus.mockResolvedValue({ ...result, receipts: [{ ...receipt, moldStatus: '1' }] })
    api.getCrmDictionaries.mockResolvedValue({ catalog: [], brands: [] })
    api.getCrmSkuCandidates.mockResolvedValue({ records: [], config: null })
    vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] })
    const wrapper = openLaunchDialog([], true)
    try {
      await flushPromises()
      expect(wrapper.get('.el-table').text()).toContain('未开模')
      await vi.advanceTimersByTimeAsync(8000)
      await flushPromises()
      const table = wrapper.get('.el-table').text()
      expect(table).toContain('crm-7')
      expect(table).toContain('NBA4030J112101')
      expect(table).toContain('已开模')
      expect(table).not.toContain('未开模')
    } finally {
      wrapper.unmount()
      vi.useRealTimers()
    }
  })

  it('shows connector binding status and retries a receipt that needs review', async () => {
    const black = { bindingTaskId: 18, itemCode: 'NBA4030012201', crmSkuId: 'crm-230', localSkuId: null,
      status: 'pending_review', reason: '同步台账的 CRM SKU ID 与主产品系列中的同码 SKU 不一致' }
    const clear = { bindingTaskId: 19, itemCode: 'NBA4030012202', crmSkuId: 'crm-231', localSkuId: null,
      status: 'waiting', reason: '等待 PLM 建立正式成品 SKU' }
    const status = { jobs: [], receipts: [], modelSync: [], link: null, skuBindingTasks: [black, clear] }
    api.getCrmSyncOptions.mockResolvedValue({
      ...status, enabled: true, canWrite: true, canPublish: false, canUnpublish: false,
      product: { id: 35, name: '亮甲 2.0', launched: false, onSale: true }, skus: [], mappings: [],
    })
    api.getCrmDictionaries.mockResolvedValue({ catalog: [], brands: [] })
    api.getCrmSyncStatus.mockResolvedValue({
      ...status, skuBindingTasks: [{ ...black, status: 'bound', reason: '', localSkuId: 230 }, clear],
    })
    api.retryCrmSkuBinding.mockResolvedValue({ bindingTaskId: 18 })
    const wrapper = openLaunchDialog([], true, false)
    try {
      await wrapper.setProps({ contextId: 99, modelProjectName: '亮甲 2.0 · 0122' })
      await flushPromises()
      const table = wrapper.get('.el-table')
      expect(table.text()).toContain(black.reason)
      expect(table.text()).toContain('待核对')
      expect(table.text()).toContain('待绑定')
      const retries = table.findAll('button').filter(button => button.text() === '重新核验')
      expect(retries).toHaveLength(1)
      await retries[0]!.trigger('click')
      await flushPromises()
      expect(api.retryCrmSkuBinding).toHaveBeenCalledWith(99, 18)
      expect(table.text()).toContain('已绑定')
      expect(table.text()).not.toContain(black.reason)
    } finally {
      wrapper.unmount()
    }
  })

  it('shows the CRM error returned by PLM in the dialog', async () => {
    api.getCrmSyncOptions.mockResolvedValue({
      enabled: true, canWrite: true, canPublish: false, canUnpublish: false,
      product: { id: 35, name: '骑士', launched: false, onSale: true }, skus: [], mappings: [],
      jobs: [], receipts: [], modelSync: [], link: null
    })
    const detail = 'CRM 暂时无法连接，可使用原任务重试'
    api.getCrmDictionaries.mockRejectedValue(Object.assign(new Error('Request failed with status code 400'), {
      isAxiosError: true, response: { data: { message: detail } }
    }))
    const wrapper = openLaunchDialog()
    try {
      await flushPromises()
      expect(wrapper.get('el-alert-stub').attributes('title')).toBe(detail)
    } finally {
      wrapper.unmount()
    }
  })

  it.each([
    { onSale: true, action: 'PUBLISH', button: '一键上架 CRM' },
    { onSale: false, action: 'UNPUBLISH', button: '下架 CRM 商品' }
  ])('can $action a linked product without selecting SKUs', async ({ onSale, action, button }) => {
    const result = {
      jobs: [], receipts: [], modelSync: [], link: { crmProductId: 'crm-product', seriesId: 'crm-series', catalog: {} }
    }
    api.getCrmSyncOptions.mockResolvedValue({ enabled: true, canWrite: true, canPublish: onSale, canUnpublish: true,
      product: { id: 35, name: '亮甲 2.0', launched: true, onSale }, skus: [], mappings: [], ...result })
    api.getCrmSyncStatus.mockResolvedValue(result)
    api.getCrmDictionaries.mockResolvedValue({ catalog: [], brands: [] })
    api.getCrmSkuCandidates.mockResolvedValue({ records: [], config: null })
    api.submitCrmSync.mockResolvedValue({ jobId: 1 })
    const confirm = vi.spyOn(ElMessageBox, 'confirm')
      .mockResolvedValue('confirm' as Awaited<ReturnType<typeof ElMessageBox.confirm>>)
    const wrapper = openLaunchDialog()
    try {
      await flushPromises()
      if (!onSale) wrapper.getComponent({ name: 'ElRadioGroup' }).vm.$emit('update:modelValue', action)
      await flushPromises()
      await wrapper.findAll('button').find(control => control.text() === button)!.trigger('click')
      await flushPromises()
      expect(api.submitCrmSync).toHaveBeenCalledWith(35, expect.objectContaining({
        action, createProduct: false, skus: [], mappingIds: []
      }))
      expect(api.submitCrmSync.mock.calls[0]![1]).not.toHaveProperty('catalog')
      expect(api.submitCrmSync.mock.calls[0]![1]).not.toHaveProperty('name')
      expect(api.submitCrmSync.mock.calls[0]![1]).not.toHaveProperty('hasVersion')
    } finally {
      wrapper.unmount()
      confirm.mockRestore()
    }
  })
})
