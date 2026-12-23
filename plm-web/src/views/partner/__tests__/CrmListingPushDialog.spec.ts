import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import ElementPlus, { ElInputNumber, ElSelect } from 'element-plus'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import CrmListingPushDialog from '../operations/CrmListingPushDialog.vue'

const api = vi.hoisted(() => ({ crmListingPushOptions: vi.fn(), crmListingPublicationCatalog: vi.fn(),
  crmListingPublicationTarget: vi.fn(), crmListingProductCandidates: vi.fn(), pushCrmListings: vi.fn(),
  retryCrmListing: vi.fn(), newRequestId: vi.fn() }))
vi.mock('@/api/modules/partnerOperations', () => api)
vi.mock('@/api/modules/partner', () => ({ newRequestId: api.newRequestId }))
vi.mock('../PartnerPhoto.vue', () => ({ default: { props: ['id'], template: '<span class="photo" />' } }))

const template = { id: 'lace', name: '合作产品规格', kind: 'SPEC_TEMPLATE', revision: 3, codingMode: 'AUTO', codingRuleId: 'partner-rule',
  seriesCodeParts: ['p1', 'p2'], codeBindings: { p3: 'phone', p4: 'color' }, fields: [
    { id: 'brandName', type: 'TEXT', required: true, groupable: true, valueSource: 'PHONE_BRAND' },
    { id: 'phone', type: 'SELECT', codeGroupId: 'phone-group', required: true, groupable: true },
    { id: 'color', type: 'SELECT', codeGroupId: 'color-group', required: true, displayAsSwatch: true },
  ], sales: { orderModes: ['NO_PRINT'] } }
const catalog = [template, { kind: 'CODE_RULE', id: 'partner-rule', separator: '', parts: [
  { id: 'p1', source: 'CODE_GROUP', codeGroupId: 'supplier-group' },
  { id: 'p2', source: 'CODE_GROUP', codeGroupId: 'style-group' },
  { id: 'p3', source: 'CODE_GROUP', codeGroupId: 'phone-group' },
  { id: 'p4', source: 'CODE_GROUP', codeGroupId: 'color-group' },
] }, { kind: 'CODE_GROUP', id: 'supplier-group' }, { kind: 'CODE_GROUP', id: 'style-group' },
{ kind: 'CODE_GROUP', id: 'phone-group', masterSource: 'PHONE_MODEL' },
{ kind: 'CODE_GROUP', id: 'color-group', masterSource: 'COLOR_ENCODING' }]
const options = () => ({ listingId: 88, snapshotVersion: 'a'.repeat(64), enabled: true, adapterReady: true,
  authorized: true, canSubmit: true, reason: '', product: { productId: 71, productCode: 'PP-71', name: '经营款',
    catalogStyleCode: 'CP-1', photos: [{ id: 81, version: 'V1' }] }, reasons: [], skus: [
    { specId: 1, internalSkuId: 101, skuCode: 'NBA4030112101', specName: '真实规格', eligible: true, reason: '',
      supplierShortCode: 'XD', supplierName: '熊大', supplierStyleNumber: '001', phoneModelCode: '1218',
      phoneModelName: 'iPhone 18 Pro Max', colorCode: '01', color: '黑色' },
    { specId: 2, internalSkuId: 0, specName: '未关联规格', eligible: false, reason: '尚未关联正式 SKU' },
  ], sync: { listingId: 88, status: 'not_submitted', skus: [] } })
let wrapper: VueWrapper
const confirm = () => wrapper.findAll('button').find(button => button.text() === '确认上架 CRM')!

async function start(readonly = false) {
  wrapper = mount(CrmListingPushDialog, { props: { rows: [{ id: 88, listingId: 88, name: '经营款', kind: 'listing',
    code: 'LS-88', status: 'pending', version: 1 }], readonly }, global: { plugins: [ElementPlus],
    stubs: { ElDialog: { props: ['modelValue'], template: '<section><slot/><slot name="footer"/></section>' } } } })
  await flushPromises()
}

function select(field: string, value: string) {
  const input = wrapper.findAllComponents(ElSelect).find(component => component.attributes('data-test') === field)!
  input.vm.$emit('update:modelValue', value)
  input.vm.$emit('change', value)
}

async function chooseSku() {
  await wrapper.find('.publication-sku input[type=checkbox]').setValue(true)
  await flushPromises()
}

async function preparePublication() {
  select('publication-template', 'lace')
  await chooseSku()
  const price = wrapper.findAllComponents(ElInputNumber).find(component => component.attributes('data-test') === 'publication-price')!
  price.vm.$emit('update:modelValue', 58.5)
}

beforeEach(() => {
  vi.clearAllMocks()
  api.crmListingPushOptions.mockResolvedValue(options())
  api.crmListingPublicationCatalog.mockResolvedValue(catalog)
  api.crmListingPublicationTarget.mockResolvedValue({})
  api.pushCrmListings.mockResolvedValue({ taskIds: [1], status: 'pending' })
  api.newRequestId.mockReturnValue('stable-request-123')
})
afterEach(() => { wrapper?.unmount(); document.body.innerHTML = '' })

describe('partner product publication', () => {
  it('leaves SKUs unselected and blocks unapproved specs and missing listing data', async () => {
    await start()
    expect(wrapper.findAll('.publication-sku input:checked')).toHaveLength(0)
    expect(wrapper.findAll('.publication-sku input[type=checkbox]')[1].attributes('disabled')).toBeDefined()
    expect(wrapper.text()).toContain('尚未关联正式 SKU')
    await chooseSku()
    expect(confirm().attributes('disabled')).toBeDefined()
    expect(api.pushCrmListings).not.toHaveBeenCalled()
  })

  it('publishes the selected SKU with CRM partner code group values', async () => {
    await start()
    expect(wrapper.findAllComponents(ElSelect).find(component => component.attributes('data-test') === 'publication-source')?.props('modelValue'))
      .toBe('EXTERNAL_PURCHASE')
    await preparePublication()
    select('publication-source', 'SELF_DEVELOPED')
    await flushPromises()
    await confirm().trigger('click')
    await flushPromises()
    expect(api.pushCrmListings).toHaveBeenCalledWith('stable-request-123', [
      expect.objectContaining({
        listingId: 88,
        snapshotVersion: 'a'.repeat(64),
        specIds: [1],
        publication: expect.objectContaining({
          templateId: 'lace',
          templateRevision: 3,
          source: 'SELF_DEVELOPED',
          skus: {
            1: expect.objectContaining({
              basePrice: 58.5,
              specValues: {},
              codeGroupValues: {
                'supplier-group': { code: 'XD', name: '熊大' },
                'style-group': { code: '001', name: '经营款' },
                'phone-group': { code: '1218', name: 'iPhone 18 Pro Max' },
                'color-group': { code: '01', name: '黑色' },
              },
            }),
          },
        }),
      }),
    ])
    expect(wrapper.emitted('saved')).toHaveLength(1)
    expect(wrapper.text()).not.toContain('已上架成功')
  })

  it('retains the selection and the same publication request after a timeout', async () => {
    api.pushCrmListings.mockRejectedValueOnce(new Error('网络超时'))
    await start()
    await preparePublication()
    await confirm().trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('网络超时')
    expect(confirm().attributes('disabled')).toBeUndefined()
    await confirm().trigger('click')
    await flushPromises()
    expect(api.pushCrmListings.mock.calls[1]).toEqual(api.pushCrmListings.mock.calls[0])
    expect(api.newRequestId).toHaveBeenCalledTimes(1)
  })

  it('loads the existing CRM source, price and template for a bound product', async () => {
    api.crmListingPublicationTarget.mockResolvedValue({ crmProductId: 'crm-product', productSeriesId: 'series',
      productName: 'CRM 经营款', hasVersion: false, catalog: { template, source: 'SELF_DEVELOPED', sales: { orderModes: ['NO_PRINT'] } },
      skus: [{ itemCode: 'NBA4030112101', basePrice: 78, specValues: { length: '30 cm' } }] })
    await start()
    await chooseSku()
    expect(wrapper.findComponent(ElInputNumber).props('modelValue')).toBe(78)
    await confirm().trigger('click')
    await flushPromises()
    expect(api.pushCrmListings).toHaveBeenCalledWith('stable-request-123', [expect.objectContaining({ specIds: [1], publication: expect.objectContaining({
      source: 'SELF_DEVELOPED', templateId: 'lace', target: { crmProductId: 'crm-product', productSeriesId: 'series', productName: 'CRM 经营款' },
      skus: { 1: expect.objectContaining({ basePrice: undefined, specValues: {}, codeGroupValues: expect.any(Object) }) },
    }) })])
  })

  it('blocks publication when the selected CRM template lacks the four partner code groups', async () => {
    api.crmListingPublicationCatalog.mockResolvedValue([{ ...template, codingRuleId: 'missing-rule' }])
    await start()
    select('publication-template', 'lace')
    await chooseSku()
    expect(wrapper.text()).toContain('四段自动编码规则')
    expect(confirm().attributes('disabled')).toBeDefined()
    expect(api.pushCrmListings).not.toHaveBeenCalled()
  })

  it('keeps CRM receipt distinct from listing status and respects the integration gate', async () => {
    api.crmListingPushOptions.mockResolvedValue({ ...options(), canSubmit: false, reason: '请配置 CRM 连接' })
    await start()
    expect(wrapper.text()).toContain('请配置 CRM 连接')
    expect(confirm().attributes('disabled')).toBeDefined()
    expect(api.crmListingPublicationCatalog).not.toHaveBeenCalled()
    wrapper.unmount()

    api.crmListingPushOptions.mockResolvedValue({ ...options(), sync: { listingId: 88, status: 'synced',
      skus: [{ internalSkuId: 101, status: 'synced', listingStatus: 'not_listed' }] } })
    await start(true)
    expect(wrapper.text()).toContain('已同步 CRM')
    expect(wrapper.text()).toContain('未上架')
    expect(confirm()).toBeUndefined()
  })
})
