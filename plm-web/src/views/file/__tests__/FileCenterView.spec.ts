import ElementPlus from 'element-plus'
import { createPinia, setActivePinia } from 'pinia'
import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
const mocks = vi.hoisted(() => ({ getDocuments: vi.fn(), getPhotoAlbums: vi.fn(), saveDocumentClassification: vi.fn(), getReferenceOptions: vi.fn(), getAttachmentVersions: vi.fn(), getDocumentReferences: vi.fn(), getReferenceHistory: vi.fn(), uploadDocument: vi.fn(), saveDocumentReferences: vi.fn(), appendDocumentReferences: vi.fn(), getDocumentPdfOptions: vi.fn(), uploadAttachmentVersion: vi.fn(), publishAttachmentVersion: vi.fn(), deleteAttachment: vi.fn() }))
const route = vi.hoisted(() => ({ path: '/files', query: {} as Record<string,string> }))
vi.mock('@/api/modules/attachment', async original => ({ ...await original<typeof import('@/api/modules/attachment')>(), ...mocks, __v_isRef: false }))
vi.mock('vue-router', () => ({ useRoute: () => route, useRouter: () => ({ replace: vi.fn() }) }))
vi.mock('@/composables/useAttachmentViewer', () => ({ useAttachmentViewer: () => ({ downloadFile: vi.fn() }) }))
vi.mock('../components/DocumentPreview.vue', () => ({ default: { template: '<div>预览内容</div>' } }))
vi.mock('@/views/partner/PartnerPhoto.vue', () => ({ default: { template: '<span>图片</span>' } }))
import FileCenterView from '../FileCenterView.vue'
import ReferencePicker from '../components/ReferencePicker.vue'
import ReferenceObjectSelect from '../components/ReferenceObjectSelect.vue'
import DocumentClassificationDialog from '../components/DocumentClassificationDialog.vue'
import { useUserStore } from '@/stores/user'
import type { AttachmentVO, DocumentPage, DocumentRow, PhotoAlbumPage, ReferenceOption } from '@/api/modules/attachment'
const reference: ReferenceOption = { type: 'source_code', id: 8, partType: 'ALL', code: 'MAB200001', name: '共用结构模', subtitle: 'DeepLinkERP / PC' }
const file: AttachmentVO = { attachmentId: 10, ownerObjectType: 'Document', ownerObjectId: 10, originalFileName: '结构图.step', fileName: '结构图.step', fileExt: 'step', fileCategory: 'drawing', previewType: 'cad', fileSize: 1000, checksum: 'abc', storageType: 'local', storageKey: 'documents/a.step', versionNo: 'V2', status: 'draft', createdAt: '2026-10-13T10:00:00', createdBy: 'engineer01' }
const page = (): DocumentPage => ({ content: [{ familyId: 10, latestVersion: file, formalVersion: { ...file, attachmentId: 9, versionNo: 'V1', releasedAt: '2026-10-12T10:00:00' }, versionCount: 2, references: [reference], referenceUpdatedAt: file.createdAt, section: 'engineering', usage: 'model_3d' }], totalElements: 1, totalPages: 1, page: 1, size: 50, counts: { all: 1, released: 1, draft: 1, unlinked: 0 } })
const albumPage: PhotoAlbumPage = {
  content: [{ albumKey: 'SUP-XX', name: '喜中喜', fullName: '广东喜中喜科技有限公司', code: 'SUP-XX', coverId: 101, styleCount: 1, photoCount: 2 }],
  totalElements: 1, totalPages: 1, size: 18, page: 1, pendingCount: 1, photoCount: 2
}
const photo = (id: number, use: DocumentRow['usage']): DocumentRow => ({
  ...page().content[0], familyId: id,
  latestVersion: { ...file, attachmentId: id, fileExt: 'png', originalFileName: '图片 1.png', previewType: 'image' },
  section: use ? 'photos' : 'pending', usage: use, assignedUsage: null, classificationRevision: 0, classificationChoices: ['source_photo'],
  albumName: '喜中喜', albumKey: 'SUP-XX', origin: 'supplier', styleKey: 'style:281', styleName: '防水袋'
})
async function create(permissions = ['*'], openList = true) {
  useUserStore().permissions = permissions
  const w = mount(FileCenterView, { global: { plugins: [ElementPlus] } })
  await flushPromises()
  if (openList && !Object.keys(route.query).length) {
    await w.findAll('.library-tabs button').find(b => b.text() === '图纸与 3D')!.trigger('click')
    await flushPromises()
  }
  return w
}
describe('FileCenterView document ledger', () => {
  beforeEach(() => { vi.resetAllMocks(); setActivePinia(createPinia()); useUserStore().token = 'ledger-test'; route.query = {}; mocks.getPhotoAlbums.mockResolvedValue(albumPage); mocks.getDocuments.mockResolvedValue(page()); mocks.getReferenceOptions.mockResolvedValue([reference]); mocks.getDocumentReferences.mockResolvedValue([reference]); mocks.getAttachmentVersions.mockResolvedValue([file]); mocks.getReferenceHistory.mockResolvedValue([]); mocks.getDocumentPdfOptions.mockResolvedValue([]) })
  it('shows one family row and both draft and formal revisions at size 50', async () => { const w = await create(); expect(mocks.getDocuments).toHaveBeenCalledWith({ page: 1, size: 50, status: 'all', section: 'engineering', usage: undefined }); expect(w.findAll('.document-row')).toHaveLength(1); expect(w.text()).toContain('V2 草稿'); expect(w.text()).toContain('正式 V1'); expect(w.text()).toContain('MAB200001'); expect(w.text()).not.toContain('上传入口在项目详情'); w.unmount() })
  it('searches object names/codes on the server and resets the page', async () => { const w = await create(); await w.get('input[aria-label="搜索图纸"]').setValue('MAB200001'); await w.get('input[aria-label="搜索图纸"]').trigger('keyup.enter'); await flushPromises(); expect(mocks.getDocuments).toHaveBeenLastCalledWith({ page: 1, size: 50, status: 'all', section: 'engineering', usage: undefined, keyword: 'MAB200001' }); w.unmount() })
  it('accepts a real object ID from detail navigation across all file classes', async () => { route.query = { referenceType: 'sku', referenceId: '701', referenceName: '黑色 SKU', referenceCode: 'SKU-001' }; const w = await create(); expect(mocks.getDocuments).toHaveBeenCalledWith({ page: 1, size: 50, status: 'all', section: 'all', usage: undefined, referenceType: 'sku', referenceId: 701, partType: 'ALL' }); expect(mocks.getPhotoAlbums).not.toHaveBeenCalled(); w.unmount() })
  it('uses the same branded selector for list filtering and preserves the actual product reference ID', async () => {
    const w = await create(); const selector = w.findAllComponents(ReferenceObjectSelect).find(c => c.props('ariaLabel') === '关联对象筛选')!
    expect(selector.props('multiple')).toBe(false)
    selector.vm.$emit('update:modelValue', [{ type: 'product', id: 901, partType: 'ALL', code: 'PRODUCT-901', name: '型号档案', phoneModels: [{ phoneModelId: 101, brandId: 1, brandName: 'Apple', modelName: 'iPhone 17' }] }]); await flushPromises()
    await w.get('input[aria-label="搜索图纸"]').trigger('keyup.enter'); await flushPromises()
    expect(mocks.getDocuments).toHaveBeenLastCalledWith({ page: 1, size: 50, status: 'all', section: 'engineering', usage: undefined, referenceType: 'product', referenceId: 901, partType: 'ALL' }); w.unmount()
  })
  it('requires an association then uploads without any project', async () => { const w = await create(); await w.get('[data-test="upload-document"]').trigger('click'); await flushPromises(); await w.get('[data-test="save-document"]').trigger('click'); expect(mocks.uploadDocument).not.toHaveBeenCalled(); expect(w.text()).toContain('请至少关联一个'); w.findComponent(ReferencePicker).vm.$emit('update:modelValue', [reference]); const input = w.get('input[aria-label="选择上传文件"]'), upload = new File(['cad'], '结构图.step'); Object.defineProperty(input.element, 'files', { value: [upload] }); await input.trigger('change'); mocks.uploadDocument.mockResolvedValue(file); await w.get('[data-test="save-document"]').trigger('click'); await flushPromises(); expect(mocks.uploadDocument).toHaveBeenCalledWith(upload, { fileCategory: 'drawing', versionNo: 'V1', remark: '', projectId: undefined, references: [{ type: 'source_code', id: 8, partType: 'ALL' }] }); w.unmount() })
  it('keeps file and references after a failed upload for retry', async () => { const w = await create(); await w.get('[data-test="upload-document"]').trigger('click'); await flushPromises(); w.findComponent(ReferencePicker).vm.$emit('update:modelValue', [reference]); const input = w.get('input[aria-label="选择上传文件"]'), upload = new File(['x'], '图纸.pdf'); Object.defineProperty(input.element, 'files', { value: [upload] }); await input.trigger('change'); mocks.uploadDocument.mockRejectedValueOnce(new Error('网络中断')).mockResolvedValueOnce(file); await w.get('[data-test="save-document"]').trigger('click'); await flushPromises(); expect(w.text()).toContain('网络中断'); expect(w.text()).toContain('图纸.pdf'); await w.get('[data-test="save-document"]').trigger('click'); await flushPromises(); expect(mocks.uploadDocument).toHaveBeenCalledTimes(2); w.unmount() })
  it('distinguishes query failures from a successful empty list', async () => { mocks.getDocuments.mockRejectedValue(new Error('接口失败')); const w = await create(); expect(w.text()).toContain('接口失败'); expect(w.text()).not.toContain('当前筛选条件下没有图纸'); w.unmount() })
  it('hides all mutation controls for a read-only user', async () => { const w = await create(['file:read']); expect(w.find('[data-test="upload-document"]').exists()).toBe(false); expect(w.findAll('[aria-label="文件更多操作"]')).toHaveLength(0); w.unmount() })
  it('clears all records and ignores late results after the account changes', async () => { let resolve!: (value: DocumentPage) => void; mocks.getDocuments.mockReturnValue(new Promise<DocumentPage>(r => { resolve = r })); const w = await create(); useUserStore().token = 'new-account'; resolve(page()); await flushPromises(); expect(w.findAll('.document-row')).toHaveLength(0); w.unmount() })
  it('opens a supplier album, lays out both uses under the same style and restores the directory search', async () => {
    mocks.getDocuments.mockResolvedValue({ ...page(), content: [photo(102, 'physical_photo'), photo(103, 'source_photo')], totalElements: 2, styleCount: 1 })
    const w = await create(['*'], false)
    expect(mocks.getPhotoAlbums).toHaveBeenCalledWith(expect.objectContaining({ origin: 'supplier', page: 1 }))
    expect(mocks.getDocuments).not.toHaveBeenCalled()
    const input=w.get('input[aria-label="搜索图片"]')
    await input.setValue('喜中喜'); await input.trigger('keyup.enter'); await flushPromises()
    await w.get('.album-tile').trigger('click'); await flushPromises()
    expect(mocks.getDocuments).toHaveBeenLastCalledWith(expect.objectContaining({ section: 'photos', origin: 'supplier', albumKey: 'SUP-XX' }))
    expect(w.findAll('.style-group')).toHaveLength(1)
    expect(w.findAll('.style-group .album-caption').map(item => item.text())).toEqual(['实物图','原表附图'])
    await input.setValue('另一款')
    await w.get('.album-crumb button').trigger('click'); await flushPromises()
    expect((input.element as HTMLInputElement).value).toBe('喜中喜')
    expect(mocks.getPhotoAlbums).toHaveBeenLastCalledWith(expect.objectContaining({ keyword: '喜中喜' }))
    w.unmount()
  })
  it('moves a pending photograph to its album and undoes the exact saved revision', async () => {
    const pending=photo(103,null)
    mocks.getDocuments.mockImplementation((query) => Promise.resolve({
      ...page(), content: query.section === 'pending' ? [pending] : [photo(103,'source_photo')], pendingCount: query.section === 'pending' ? 1 : 0
    }))
    mocks.saveDocumentClassification
      .mockResolvedValueOnce({ classificationRevision: 27, usage: 'source_photo', assignedUsage: 'source_photo' })
      .mockResolvedValueOnce({ classificationRevision: 28, usage: null, assignedUsage: null })
    const w = await create(['*'], false)
    await w.findAll('.library-tabs button').find(b => b.text().startsWith('待归类'))!.trigger('click'); await flushPromises()
    await w.findAll('.row-actions button').find(b => b.text() === '归类')!.trigger('click')
    w.getComponent(DocumentClassificationDialog).vm.$emit('save','source_photo'); await flushPromises()
    expect(mocks.saveDocumentClassification).toHaveBeenCalledWith(103,'source_photo',0,false)
    expect(w.get('.album-crumb').text()).toContain('喜中喜')
    await w.get('.classification-notice button').trigger('click'); await flushPromises()
    expect(mocks.saveDocumentClassification).toHaveBeenLastCalledWith(103,null,27,true)
    expect(w.get('.library-tabs button[aria-current="page"]').text()).toContain('待归类')
    expect(w.find('.classification-notice').exists()).toBe(false)
    w.unmount()
  })
  it('suggests a photo or document usage from the upload entry and format', async () => {
    const w = await create(['*'], false)
    const submitUpload = async (name: string) => {
      await w.get('[data-test="upload-document"]').trigger('click'); await flushPromises()
      w.findComponent(ReferencePicker).vm.$emit('update:modelValue', [{ type: 'product', id: 50, partType: 'ALL', code: 'RD50', name: '透甲' }])
      const input = w.get('input[aria-label="选择上传文件"]'), upload = new File(['test'], name)
      Object.defineProperty(input.element, 'files', { value: [upload], configurable: true })
      await input.trigger('change')
      await w.get('[data-test="save-document"]').trigger('click'); await flushPromises()
      return upload
    }
    mocks.uploadDocument.mockResolvedValue(file)
    const image = await submitUpload('项目照片.png')
    expect(mocks.uploadDocument).toHaveBeenLastCalledWith(image,expect.objectContaining({ fileCategory: 'sample_image' }))
    await w.findAll('.library-tabs button').find(b => b.text() === '文档表格')!.trigger('click'); await flushPromises()
    const sheet = await submitUpload('选品资料.xlsx')
    expect(mocks.uploadDocument).toHaveBeenLastCalledWith(sheet,expect.objectContaining({ fileCategory: 'other' }))
    w.unmount()
  })
})
