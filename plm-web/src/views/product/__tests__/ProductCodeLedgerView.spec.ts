import { flushPromises, mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import { createPinia, setActivePinia } from 'pinia'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import ProductCodeLedgerView from '../ProductCodeLedgerView.vue'
import { getProductCodeLedger, type ProductCodeLedgerRow } from '@/api/modules/productIdentity'
import { useUserStore } from '@/stores/user'

vi.mock('@/api/modules/productIdentity', () => ({
  getProductCodeLedger: vi.fn()
}))

const row: ProductCodeLedgerRow = {
  rowKey: 'history:42',
  specificCode: 'AB',
  productId: null,
  productName: '历史产品',
  productCode: 'NBA0001',
  nPrefix: 'NAB',
  mPrefix: 'MAB',
  state: 'conflict',
  referenced: false,
  reservedBy: 'legacy import',
  reservedAt: '2026-12-09T00:00:00Z',
  referencedAt: null,
  sourceSystem: 'legacy_db',
  sourceRecordId: 'product:42',
  metadata: JSON.stringify({ sourceTable: 'product', sourceKey: '42', sourceCode: 'NBA0001' }),
  conflicts: 'product_specific_code_multiple_products',
  conflictDetails: [{
    type: 'product_specific_code_multiple_products',
    details: { specificCode: 'AB', productNames: ['历史产品', '另一产品'] }
  }]
}

describe('ProductCodeLedgerView', () => {
  let pinia: ReturnType<typeof createPinia>

  beforeEach(() => {
    pinia = createPinia()
    setActivePinia(pinia)
    useUserStore(pinia).token = 'ledger-test'
    vi.mocked(getProductCodeLedger).mockResolvedValue({
      content: [row], page: 1, size: 50, totalElements: 1, totalPages: 1
    })
  })

  it('shows imported code conflicts and source history', async () => {
    const wrapper = mount(ProductCodeLedgerView, { global: { plugins: [ElementPlus, pinia] } })
    await flushPromises()

    expect(wrapper.text()).toContain('存在冲突')
    expect(wrapper.text()).toContain('同一产品特定码对应多个产品')
    wrapper.unmount()
  })
})
