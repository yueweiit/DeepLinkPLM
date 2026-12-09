import ElementPlus, { ElInput, ElSelect } from 'element-plus'
import { flushPromises, mount } from '@vue/test-utils'
import { expect, it, vi } from 'vitest'

import BomTemplateConfiguration from '../BomTemplateConfiguration.vue'

const api = vi.hoisted(() => ({
  getProductMasters: vi.fn(),
  getProductBomTemplateConfiguration: vi.fn(),
  saveProductBomTemplateConfiguration: vi.fn()
}))

vi.mock('@/api/modules/product', () => api)
vi.mock('@/api/modules/productMasterData', () => ({ getProductMasters: api.getProductMasters }))

it('configures a named template from a BOM version belonging to the selected product', async () => {
  const source = { bomId: 67, name: '亮甲用料', versionNo: 'V2', colors: '紫色' }
  api.getProductMasters.mockResolvedValue({
    content: [{ id: 51, name: '亮甲 2.0', code: 'NBA4030' }]
  })
  api.getProductBomTemplateConfiguration.mockResolvedValueOnce({ sources: [source], templates: [] })
    .mockResolvedValue({ sources: [source], templates: [{
      templateId: 18, sourceBomId: 67, templateName: '亮甲通用模板', bomName: '亮甲用料', versionNo: 'V2',
      revision: 1, enabled: true
    }] })
  api.saveProductBomTemplateConfiguration.mockResolvedValue(18)
  const wrapper = mount(BomTemplateConfiguration, { global: { plugins: [ElementPlus] } })
  try {
    await flushPromises()
    expect(api.getProductMasters).toHaveBeenCalledWith('', 1, 50, 'product_line')
    wrapper.getComponent(ElSelect).vm.$emit('update:modelValue', 51)
    await flushPromises()
    expect(api.getProductBomTemplateConfiguration).toHaveBeenCalledWith(51)
    await wrapper.findAll('button').find(button => button.text() === '新增模板')!.trigger('click')
    await flushPromises()
    wrapper.findAllComponents(ElSelect)[1].vm.$emit('update:modelValue', 67)
    wrapper.getComponent(ElInput).vm.$emit('update:modelValue', '亮甲通用模板')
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
