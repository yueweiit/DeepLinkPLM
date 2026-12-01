<script setup lang="ts">
import { t as uiText } from '@/locales'

import { computed, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { useResizeObserver } from '@vueuse/core'
import { Filter, Search } from '@element-plus/icons-vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import * as api from '@/api/modules/attachment'
import { documentUsages, usageLabel, usageSection } from './documentUsages'
import { getProjectTimeline } from '@/api/modules/project'
import { useUserStore } from '@/stores/user'
import { useAttachmentViewer } from '@/composables/useAttachmentViewer'
import { ENGINEERING_UPLOAD_ACCEPT, FILE_CATEGORY_OPTIONS, MAX_UPLOAD_FILE_SIZE_BYTES, fileCategoryLabel, formatFileSize } from '@/utils/file'
import { formatDate } from '@/utils/format'
import ReferencePicker from './components/ReferencePicker.vue'
import ReferenceObjectSelect from './components/ReferenceObjectSelect.vue'
import DocumentPreview from './components/DocumentPreview.vue'
import DocumentGallery from './components/DocumentGallery.vue'
import DocumentClassificationDialog from './components/DocumentClassificationDialog.vue'
import PartnerFilePreview from '@/views/partner/PartnerFilePreview.vue'
const user = useUserStore(), route = useRoute(), router = useRouter(), { downloadFile } = useAttachmentViewer()
const canvas = ref<HTMLElement>(), width = ref(1500)
useResizeObserver(canvas, entries => { width.value = entries[0]?.contentRect.width || 1500 })
const narrow = computed(() => width.value < 900)
const canWrite = computed(() => user.hasPermission('documents:write')), canPublish = computed(() => user.hasPermission('documents:publish'))
const emptyPage = (): api.DocumentPage => ({ content: [], page: 1, size: 50, totalElements: 0, totalPages: 0, counts: { all: 0, released: 0, draft: 0, unlinked: 0 } })
const data = ref(emptyPage()), loading = ref(false), error = ref(''), selected = ref<number[]>([]), moreFilters = ref(false)
const sections: { value: api.DocumentSection; label: string }[] = [
  { value: 'photos', label: '图片相册' }, { value: 'engineering', label: '图纸与 3D' },
  { value: 'documents', label: '文档表格' }, { value: 'pending', label: '待归类' }
]
const section = ref<api.DocumentSection>('photos'), origin = ref<api.PhotoOrigin>('supplier')
const album = ref<Pick<api.PhotoAlbum, 'albumKey' | 'name'>>(), pendingCount = ref(0)
const albums = ref<api.PhotoAlbumPage>()
const usage = ref<api.DocumentUsage>()
const useOptions = computed(() => documentUsages.filter(type => {
  if (section.value === 'all') return true
  if (section.value === 'photos') return album.value && usageSection(type) === 'photos'
    && (origin.value === 'project' ? type === 'project_photo' : type !== 'project_photo')
  return usageSection(type) === section.value
}))
const directory = computed(() => section.value === 'photos' && !album.value)
const pageSize = computed(() => section.value === 'photos' ? (directory.value ? 18 : 12) : filters.size)
const preview = ref<api.DocumentRow>()
const previewFiles = computed(() => data.value.content.map(row => ({
  id: row.latestVersion.attachmentId, name: row.latestVersion.originalFileName, version: row.latestVersion.versionNo,
  previewType: row.latestVersion.previewType,
  caption: [row.styleName, usageLabel(row.usage)].filter(Boolean).join(' · '), owner: row.albumName || undefined
})))
const filters = reactive({ keyword: '', status: 'all' as api.DocumentStatus, page: 1, size: 50, reference: '', projectId: undefined as number | undefined, nodeKey: '', uploader: '', dates: [] as string[] })
const routeProject = ref<number>(), routeReference = ref<api.ReferenceOption>()
const statuses: { value: api.DocumentStatus; label: string }[] = [{ value: 'all', label: '全部' }, { value: 'released', label: '有正式版本' }, { value: 'draft', label: '待发布' }, { value: 'unlinked', label: '待补关联' }]
const objectOptions = ref<api.ReferenceOption[]>([]), projectOptions = ref<api.ReferenceOption[]>([]), nodeOptions = ref<{ nodeKey: string; title: string }[]>([])
let listGeneration = 0, nodeGeneration = 0, detailGeneration = 0, editorGeneration = 0
let keywordTimer: ReturnType<typeof setTimeout> | undefined
let directorySearch = { keyword: '', page: 1 }
const message = (e: unknown) => e instanceof Error ? e.message : '请求失败，请重试'
function query(): api.DocumentQuery {
  const photoView = section.value === 'photos'
  const r = photoView ? routeReference.value : objectOptions.value.find(r => api.referenceKey(r) === filters.reference)
  const projectId = photoView ? routeProject.value : filters.projectId
  return { page: filters.page, size: pageSize.value, section: section.value, status: filters.status, usage: usage.value,
    ...(album.value ? { origin: origin.value, albumKey: album.value.albumKey } : {}),
    ...(filters.keyword.trim() ? { keyword: filters.keyword.trim() } : {}),
    ...(r ? { referenceType: r.type, referenceId: r.id, partType: r.partType } : {}),
    ...(projectId ? { projectId } : {}),
    ...(!photoView && filters.nodeKey ? { nodeKey: filters.nodeKey } : {}),
    ...(!photoView && filters.uploader.trim() ? { uploader: filters.uploader.trim() } : {}),
    ...(!photoView && filters.dates?.length === 2 ? { dateFrom: filters.dates[0], dateTo: filters.dates[1] } : {}) }
}
async function load() {
  clearTimeout(keywordTimer)
  const ticket = ++listGeneration, token = user.token; loading.value = true; error.value = ''
  try {
    if (directory.value) {
      const result = await api.getPhotoAlbums({ ...query(), origin: origin.value })
      if (ticket !== listGeneration || token !== user.token) return
      albums.value = result
      pendingCount.value = result.pendingCount
    } else {
      const result = await api.getDocuments(query())
      if (ticket !== listGeneration || token !== user.token) return
      data.value = result
      selected.value = []
      pendingCount.value = result.pendingCount ?? 0
      if (filters.page > Math.max(result.totalPages, 1)) {
        filters.page = Math.max(result.totalPages, 1)
        await load()
      }
    }
  }
  catch (e) { if (ticket === listGeneration && token === user.token) error.value = message(e) }
  finally { if (ticket === listGeneration && token === user.token) loading.value = false }
}
function search() { filters.page = 1; void load() }
function queuePhotoSearch() {
  if (section.value !== 'photos') return
  clearTimeout(keywordTimer)
  keywordTimer = setTimeout(search, 280)
}
function changeSection(next: api.DocumentSection) {
  section.value = next
  album.value = undefined
  preview.value = undefined
  usage.value = undefined
  albums.value = undefined
  data.value = emptyPage()
  selected.value = []
  filters.keyword = ''
  filters.status = 'all'
  directorySearch = { keyword: '', page: 1 }
  search()
}
function changeOrigin(next: api.PhotoOrigin) {
  if (origin.value === next) return
  origin.value = next
  changeSection('photos')
}
function openAlbum(next: Pick<api.PhotoAlbum, 'albumKey' | 'name'>) {
  directorySearch = { keyword: filters.keyword, page: filters.page }
  album.value = next
  data.value = emptyPage()
  search()
}
function backToAlbums() {
  album.value = undefined
  preview.value = undefined
  usage.value = undefined
  Object.assign(filters, directorySearch)
  void load()
}
function reset() {
  Object.assign(filters, { keyword: '', status: 'all', page: 1, reference: '', projectId: undefined, nodeKey: '', uploader: '', dates: [] })
  usage.value = undefined
  nodeOptions.value = []
  if (Object.keys(route.query).length) void router.replace({ path: '/files', query: {} }); else void load()
}
const filterReferences = computed({ get: () => objectOptions.value.filter(r => api.referenceKey(r) === filters.reference), set: (values: api.ReferenceOption[]) => { objectOptions.value = values; filters.reference = values[0] ? api.referenceKey(values[0]) : '' } })
const projectReferences = computed({ get: () => filters.projectId ? [projectOptions.value.find(p => p.id === filters.projectId) || { type: 'product' as const, id: filters.projectId, partType: 'ALL' as const, name: `项目 #${filters.projectId}`, code: `#${filters.projectId}` }] : [], set: (values: api.ReferenceOption[]) => { projectOptions.value = values; filters.projectId = values[0]?.id } })
watch(() => filters.projectId, async id => {
  const ticket = ++nodeGeneration, token = user.token; filters.nodeKey = ''; nodeOptions.value = []; if (!id) return
  try { const t = await getProjectTimeline(id); if (ticket === nodeGeneration && token === user.token) nodeOptions.value = t.nodes.map(n => ({ nodeKey: n.nodeKey, title: n.nodeName })) } catch (e) { if (ticket === nodeGeneration && token === user.token) error.value = message(e) }
})
function openPreviewDetails(id: number) {
  const row = data.value.content.find(item => item.latestVersion.attachmentId === id)
  preview.value = undefined
  if (row) void openDetail(row)
}
function toggle(id: number, checked: boolean) { selected.value = checked ? [...new Set([...selected.value, id])] : selected.value.filter(v => v !== id) }
const allSelected = computed(() => !!data.value.content.length && data.value.content.every(r => selected.value.includes(r.familyId)))
const detailVisible = ref(false), detailLoading = ref(false), detailError = ref(''), detailTab = ref('preview'), context = ref<api.DocumentRow>(), versions = ref<api.AttachmentVO[]>([]), referenceHistory = ref<api.ReferenceHistory[]>([]), activeVersionId = ref<number>(), detailReferences = ref<api.ReferenceOption[]>([])
const activeVersion = computed(() => versions.value.find(v => v.attachmentId === activeVersionId.value))
const classifying = ref<api.DocumentRow>(), classificationError = ref(''), classificationSaving = ref(false)
const undo = ref<{ row: api.DocumentRow; revision: number }>()
function openClassification(row: api.DocumentRow) {
  classificationError.value = ''
  classifying.value = row
}
async function changeClassification(row: api.DocumentRow, next: api.DocumentUsage | null, revision: number, restoring = false) {
  if (classificationSaving.value) return
  classificationSaving.value = true
  classificationError.value = ''
  const token = user.token
  try {
    const result = await api.saveDocumentClassification(row.latestVersion.attachmentId, next, revision, restoring)
    if (token !== user.token) return
    classifying.value = undefined
    undo.value = restoring ? undefined : { row, revision: result.classificationRevision }
    detailVisible.value = false
    const destination = result.usage ? usageSection(result.usage) : 'pending'
    if (destination === 'photos' && row.origin && row.albumKey) {
      section.value = 'photos'
      origin.value = row.origin
      filters.status = 'all'
      filters.keyword = ''
      usage.value = undefined
      openAlbum({ albumKey: row.albumKey, name: row.albumName || row.albumKey })
    } else changeSection(destination)
  } catch (cause) {
    if (token !== user.token) return
    classificationError.value = message(cause)
    if (restoring && !classifying.value) { ElMessage.error(classificationError.value); undo.value = undefined; void load() }
  } finally { if (token === user.token) classificationSaving.value = false }
}
function saveClassification(next: api.DocumentUsage | null) {
  const row = classifying.value
  if (row) void changeClassification(row, next, row.classificationRevision ?? 0)
}
function undoClassification(row?: api.DocumentRow) {
  const target = row ? { row, revision: row.classificationRevision ?? 0 } : undo.value
  if (target) void changeClassification(target.row, null, target.revision, true)
}
const snapshot = computed(() => { try { return JSON.parse(activeVersion.value?.publicationReferencesJson || '[]') as api.ReferenceOption[] } catch { return [] } })
async function openDetail(row: api.DocumentRow, tab = 'preview', versionId?: number) {
  const ticket = ++detailGeneration, token = user.token; context.value = row; detailVisible.value = true; detailTab.value = tab; detailLoading.value = true; detailError.value = ''; versions.value = []; referenceHistory.value = []; activeVersionId.value = versionId || row.latestVersion.attachmentId; detailReferences.value = row.references
  try { const [v, r, h] = await Promise.all([api.getAttachmentVersions(row.latestVersion.attachmentId), api.getDocumentReferences(row.latestVersion.attachmentId), api.getReferenceHistory(row.latestVersion.attachmentId)]); if (ticket === detailGeneration && token === user.token) { versions.value = v; detailReferences.value = r; referenceHistory.value = h } } catch (e) { if (ticket === detailGeneration && token === user.token) detailError.value = message(e) } finally { if (ticket === detailGeneration && token === user.token) detailLoading.value = false }
}
function historyReferences(value: string): api.ReferenceOption[] { try { return JSON.parse(value) } catch { return [] } }
const editorVisible = ref(false), editorMode = ref<'upload'|'references'|'batch'|'version'|'release'>('upload'), editorError = ref(''), saving = ref(false), editorFile = ref<File>(), editorRow = ref<api.DocumentRow>(), beforeReferences = ref<api.DocumentReference[]>([]), editorRefs = ref<api.ReferenceOption[]>([]), pdfs = ref<api.AttachmentVO[]>([]), editorTarget = ref<api.AttachmentVO>(), editorProjects = ref<api.ReferenceOption[]>([]), editorLoading = ref(false)
let explicitUploadCategory = false
const form = reactive({ fileCategory: 'drawing', versionNo: 'V1', remark: '', projectId: undefined as number | undefined, reason: '', pdfAttachmentId: null as number | null })
const editorTitles = { upload: '上传文件', references: '维护检索关联', batch: '批量补关联', version: '上传新版本', release: '正式发布' }
const isCad = computed(() => editorTarget.value?.previewType === 'cad' || ['dwg','dxf','step','stp','igs','iges','stl','obj','3dm','prt','sldprt','sldasm','x_t','x_b'].includes(editorTarget.value?.fileExt.toLowerCase() || ''))
async function openEditor(mode: typeof editorMode.value, row?: api.DocumentRow, file?: api.AttachmentVO) {
  const ticket = ++editorGeneration, token = user.token; editorMode.value = mode; editorRow.value = row; editorTarget.value = file || row?.latestVersion; editorFile.value = undefined; editorError.value = ''; editorVisible.value = true; editorRefs.value = row ? [...row.references] : []; beforeReferences.value = editorRefs.value.map(api.referenceIdentity); pdfs.value = []; editorProjects.value = []
  explicitUploadCategory = false
  Object.assign(form, { fileCategory: row?.latestVersion.fileCategory || defaultUploadCategory(), versionNo: mode === 'version' ? '' : 'V1', remark: '', projectId: mode==='upload'?filters.projectId:undefined, reason: '', pdfAttachmentId: null })
  if (mode === 'upload') { const r = objectOptions.value.find(r => api.referenceKey(r) === filters.reference); if (r) editorRefs.value = [r] }
  if (!row) return; editorLoading.value = true
  try { const found = await api.getDocumentReferences((file || row.latestVersion).attachmentId); if (ticket !== editorGeneration || token !== user.token) return; editorRefs.value = found; beforeReferences.value = found.map(api.referenceIdentity); if (mode === 'release') { const foundPdfs = await api.getDocumentPdfOptions(editorTarget.value!.attachmentId); if (ticket === editorGeneration && token === user.token) pdfs.value = foundPdfs } } catch (e) { if (ticket === editorGeneration && token === user.token) editorError.value = message(e) } finally { if (ticket === editorGeneration) editorLoading.value = false }
}
const editorProjectReferences = computed({ get: () => form.projectId ? [editorProjects.value.find(p => p.id === form.projectId) || projectOptions.value.find(p => p.id === form.projectId) || { type: 'product' as const, id: form.projectId, partType: 'ALL' as const, name: `项目 #${form.projectId}`, code: `#${form.projectId}` }] : [], set: (values: api.ReferenceOption[]) => { editorProjects.value = values; form.projectId = values[0]?.id } })
function defaultUploadCategory(file?: File) {
  const ext = file?.name.split('.').pop()?.toLowerCase() || ''
  if (['jpg','jpeg','png','webp'].includes(ext)) return section.value === 'photos' ? 'sample_image' : 'other'
  if (['doc','docx','xls','xlsx','ppt','pptx','csv','txt','zip','rar','7z'].includes(ext)) return 'other'
  if (section.value === 'photos' && !file) return 'sample_image'
  return section.value === 'engineering' || section.value === 'all' ? 'drawing' : 'other'
}
function chosenFile(event: Event) {
  const file = (event.target as HTMLInputElement).files?.[0]
  editorFile.value = file
  editorError.value = ''
  if (file && file.size > MAX_UPLOAD_FILE_SIZE_BYTES) {
    editorError.value = `单个文件不能超过 ${formatFileSize(MAX_UPLOAD_FILE_SIZE_BYTES)}`
    editorFile.value = undefined
  } else if (file && editorMode.value === 'upload' && !explicitUploadCategory) form.fileCategory = defaultUploadCategory(file)
}
async function submit() {
  const mode = editorMode.value, target = editorTarget.value, ticket = editorGeneration, token = user.token; editorError.value = ''
  if (saving.value || editorLoading.value) return
  if (['upload','references','batch','release'].includes(mode) && !editorRefs.value.length) { editorError.value = '请至少关联一个产品、SKU 或模具'; return }
  if (['upload','version'].includes(mode) && (!editorFile.value || !form.versionNo.trim())) { editorError.value = '请选择文件并填写版本编号'; return }
  if (mode !== 'upload' && !form.reason.trim()) { editorError.value = '请填写修改或发布原因'; return }
  if (mode === 'release' && isCad.value && !form.pdfAttachmentId) { editorError.value = 'CAD 正式发布须选择 PDF 衍生件'; return }
  if (mode === 'release') { try { await ElMessageBox.confirm(uiText('正式发布 {value0} · {value1}？本次确认的适用范围将保留。',{value0:(target!.originalFileName),value1:(target!.versionNo)}), uiText('核对正式发布'), { confirmButtonText: uiText('确认发布'), cancelButtonText: uiText('返回核对') }) } catch { return } }
  if (ticket !== editorGeneration || token !== user.token) return; saving.value = true
  try {
    const references = editorRefs.value.map(api.referenceIdentity)
    if (mode === 'upload') await api.uploadDocument(editorFile.value!, { fileCategory: form.fileCategory, versionNo: form.versionNo.trim(), remark: form.remark.trim(), projectId: form.projectId, references })
    else if (mode === 'references') await api.saveDocumentReferences(target!.attachmentId, references, beforeReferences.value, form.reason.trim())
    else if (mode === 'batch') await api.appendDocumentReferences(data.value.content.filter(r => selected.value.includes(r.familyId)).map(r => r.latestVersion.attachmentId), references, form.reason.trim())
    else if (mode === 'version') await api.uploadAttachmentVersion(target!.attachmentId, editorFile.value!, form.versionNo.trim(), form.reason.trim())
    else await api.publishAttachmentVersion(target!.attachmentId, { reason: form.reason.trim(), itemId: target!.collaborationItemId || null, moldSetId: target!.moldSetId || null, pdfAttachmentId: form.pdfAttachmentId, references })
    if (ticket !== editorGeneration || token !== user.token) return
    editorVisible.value = false; ElMessage.success(mode === 'release' ? uiText('正式版本已发布') : mode === 'version' ? uiText('新版本已保存为草稿') : uiText('已保存')); await load()
    if (detailVisible.value && context.value) { const current = data.value.content.find(r => r.familyId === context.value!.familyId) || context.value; await openDetail(current, detailTab.value) }
  } catch (e) { if (ticket === editorGeneration && token === user.token) editorError.value = message(e) } finally { if (ticket === editorGeneration) saving.value = false }
}
async function remove(row: api.DocumentRow) { try { await ElMessageBox.confirm(uiText('删除草稿 {value0} · {value1}？',{value0:(row.latestVersion.originalFileName),value1:(row.latestVersion.versionNo)}), uiText('删除草稿'), { type: 'warning', confirmButtonText: uiText('删除'), cancelButtonText: uiText('取消') }) } catch { return } try { await api.deleteAttachment(row.latestVersion.attachmentId); if (data.value.content.length === 1 && filters.page > 1) filters.page--; await load() } catch (e) { error.value = message(e) } }
function command(action: string, row: api.DocumentRow) {
  if (action === 'classification') openClassification(row)
  else if (action === 'remove') void remove(row)
  else void openEditor(action as typeof editorMode.value, row)
}
function applyRoute() {
  routeProject.value = Number(route.query.projectId) || undefined
  filters.projectId = routeProject.value
  const type = route.query.referenceType as api.ReferenceType, id = Number(route.query.referenceId)
  routeReference.value = id && type && Object.prototype.hasOwnProperty.call(api.REFERENCE_TYPE_LABELS, type)
    ? { type, id, partType: (route.query.partType || 'ALL') as api.DocumentReference['partType'],
        name: String(route.query.referenceName || api.REFERENCE_TYPE_LABELS[type]), code: String(route.query.referenceCode || `#${id}`) }
    : undefined
  objectOptions.value = routeReference.value ? [routeReference.value] : []
  filters.reference = routeReference.value ? api.referenceKey(routeReference.value) : ''
  changeSection(filters.projectId || filters.reference ? 'all' : 'photos')
}
watch(() => route.query, () => { if (route.path === '/files') applyRoute() })
watch(detailVisible, (visible: boolean) => { if (!visible) { detailGeneration++; versions.value = [] } })
watch(editorVisible, (visible: boolean) => { if (!visible) { editorGeneration++; saving.value = false; editorLoading.value = false } })
function invalidate() { clearTimeout(keywordTimer); listGeneration++; nodeGeneration++; detailGeneration++; editorGeneration++ }
function clearFileCenter() {
  invalidate()
  data.value = emptyPage(); albums.value = undefined; album.value = undefined; preview.value = undefined; pendingCount.value = 0
  classifying.value = undefined; undo.value = undefined; classificationSaving.value = false
  selected.value = []; objectOptions.value = []; projectOptions.value = []; nodeOptions.value = []; editorRefs.value = []
  editorVisible.value = false; detailVisible.value = false; error.value = ''; loading.value = false
}
function onSessionStorageChange(event: StorageEvent) {
  if (event.key === 'plm_token' && user.token !== (localStorage.getItem('plm_token') || '')) clearFileCenter()
}
watch(() => user.token, clearFileCenter, { flush: 'sync' })
onBeforeUnmount(() => {
  window.removeEventListener('storage', onSessionStorageChange)
  invalidate()
})
onMounted(() => {
  window.addEventListener('storage', onSessionStorageChange)
  applyRoute()
})
</script>
<template>
  <el-config-provider size="small"><main ref="canvas" class="document-ledger compact-ledger" :class="{ 'is-narrow': narrow, 'mobile-filters-open': moreFilters }">
    <header class="ledger-title">
      <h1>{{ uiText("图纸与 3D 文件") }}</h1>
      <div class="title-actions">
        <el-button v-if="directory && !routeProject && !routeReference" link type="primary" @click="changeSection('all')">{{ uiText('全部文件') }}</el-button>
        <el-button :loading="loading" @click="load">{{ uiText("刷新") }}</el-button>
        <el-button v-if="canWrite" type="primary" data-test="upload-document" @click="openEditor('upload')">{{ uiText("上传文件") }}</el-button>
      </div>
    </header>
    <nav class="library-tabs" :aria-label="uiText('资料分类')">
      <button v-for="item in sections" :key="item.value" type="button"
        :aria-current="section === item.value ? 'page' : undefined"
        @click="section !== item.value && changeSection(item.value)">
        {{ uiText(item.label) }}<span v-if="item.value === 'pending' && pendingCount">{{ pendingCount }}</span>
      </button>
      <button v-if="filters.projectId || filters.reference || section === 'all'" type="button"
        :aria-current="section === 'all' ? 'page' : undefined" @click="section !== 'all' && changeSection('all')">
        {{ uiText(filters.projectId || filters.reference ? '关联文件' : '全部文件') }}
      </button>
    </nav>

    <div v-if="section === 'photos'" class="album-toolbar">
      <div v-if="directory" class="album-origins" role="group" :aria-label="uiText('图片归属')">
        <button type="button" :aria-pressed="origin === 'supplier'" @click="changeOrigin('supplier')">{{ uiText('供应商') }}</button>
        <button type="button" :aria-pressed="origin === 'project'" @click="changeOrigin('project')">{{ uiText('研发项目') }}</button>
      </div>
      <nav v-else class="album-crumb" :aria-label="uiText('当前位置')">
        <el-button link type="primary" @click="backToAlbums">{{ uiText(origin === 'supplier' ? '供应商' : '研发项目') }}</el-button>
        <span aria-hidden="true">/</span>
        <strong>{{ album?.name }}</strong>
      </nav>
      <div class="album-search">
        <el-select v-if="useOptions.length > 1" v-model="usage" clearable :placeholder="uiText('全部用途')"
          :aria-label="uiText('筛选用途')" @change="search">
          <el-option v-for="type in useOptions" :key="type" :label="usageLabel(type)" :value="type" />
        </el-select>
        <el-input v-model="filters.keyword" clearable :prefix-icon="Search" :aria-label="uiText('搜索图片')"
          :placeholder="uiText(album ? '搜索款式或文件名' : origin === 'supplier' ? '搜索供应商、款式或文件名' : '搜索项目或文件名')"
          @input="queuePhotoSearch" @clear="search" @keyup.enter="search" />
      </div>
    </div>
    <template v-else>
      <section class="ledger-filters">
        <el-input v-model="filters.keyword" :aria-label="uiText('搜索图纸')" clearable
          :placeholder="uiText('搜索文件名／模具编码／产品／型号／SKU')" @clear="search" @keyup.enter="search" />
        <ReferenceObjectSelect class="object-filter ledger-filter-secondary" v-model="filterReferences" :multiple="false"
          :placeholder="uiText('按品牌／型号筛选关联对象')" :aria-label="uiText('关联对象筛选')" />
        <el-select v-if="useOptions.length" v-model="usage" class="category-filter ledger-filter-secondary" clearable
          :placeholder="uiText('全部用途')" :aria-label="uiText('筛选用途')" @change="search">
          <el-option v-for="type in useOptions" :key="type" :value="type" :label="usageLabel(type)" />
        </el-select>
        <el-button class="ledger-filter-toggle" :icon="Filter" :aria-label="uiText('更多筛选')" :aria-expanded="moreFilters"
          @click="moreFilters = !moreFilters">{{ uiText('更多筛选') }}</el-button>
        <el-button class="ledger-filter-search" :icon="Search" :aria-label="uiText('查询')" @click="search">{{ uiText('查询') }}</el-button>
        <el-button class="ledger-filter-reset" @click="reset">{{ uiText('重置') }}</el-button>
      </section>
      <section v-if="moreFilters" class="advanced-filters">
        <el-select v-model="filters.status" :aria-label="uiText('文件状态')" @change="search">
          <el-option v-for="item in statuses" :key="item.value" :value="item.value" :label="uiText(item.label)" />
        </el-select>
        <ReferenceObjectSelect class="project-filter" v-model="projectReferences" :multiple="false" :types="['product']"
          project-only :placeholder="uiText('所属项目')" :aria-label="uiText('所属项目筛选')" />
        <el-select v-model="filters.nodeKey" clearable :placeholder="uiText('项目节点')" :disabled="!filters.projectId">
          <el-option v-for="n in nodeOptions" :key="n.nodeKey" :value="n.nodeKey" :label="n.title"/>
        </el-select>
        <el-input v-model="filters.uploader" clearable :placeholder="uiText('上传人')"/>
        <el-date-picker v-model="filters.dates" type="daterange" value-format="YYYY-MM-DD"
          :start-placeholder="uiText('上传开始日期')" :end-placeholder="uiText('上传结束日期')"/>
      </section>
    </template>

    <div v-if="undo" class="classification-notice" role="status">
      <span>{{ uiText('已归类 {name}', { name: undo.row.latestVersion.originalFileName }) }}</span>
      <el-button link type="primary" :loading="classificationSaving" @click="undoClassification()">{{ uiText('撤销') }}</el-button>
    </div>
    <template v-if="error">
      <el-alert :title="error" type="error" :closable="false"/>
      <div><el-button @click="load">{{ uiText("重试查询") }}</el-button></div>
    </template>
    <DocumentGallery v-else-if="section === 'photos'" :album="album" :albums="albums?.content || []" :photos="data.content"
      :origin="origin" :loading="loading" @album="openAlbum" @preview="preview = $event" />
    <section v-else class="document-list" :class="{ 'pending-list': section === 'pending' }" v-loading="loading" role="table" :aria-label="uiText('文件清单')">
      <div class="document-grid table-head" role="row">
        <div role="columnheader">
          <el-checkbox :model-value="allSelected" :indeterminate="!!selected.length && !allSelected" :aria-label="uiText('全选本页')"
            @update:model-value="(checked: boolean | string | number) => selected = checked ? data.content.map(r => r.familyId) : []"/>
        </div>
        <div role="columnheader">{{ uiText('文件名称') }}</div>
        <div v-if="section !== 'pending'" role="columnheader">{{ uiText('用途') }}</div>
        <div role="columnheader">{{ uiText('关联对象') }}</div>
        <div role="columnheader">{{ uiText('版本状态') }}</div>
        <div role="columnheader">{{ uiText('操作') }}</div>
      </div>
      <article v-for="row in data.content" :key="row.familyId" class="document-grid document-row" role="row" :data-family="row.familyId">
        <div role="cell" class="check-cell">
          <el-checkbox :model-value="selected.includes(row.familyId)" :aria-label="uiText('选择{value0}',{value0:row.latestVersion.originalFileName})"
            @update:model-value="(checked: boolean | string | number) => toggle(row.familyId, !!checked)"/>
        </div>
        <div role="cell" class="name-cell" :data-label="uiText('文件名称')">
          <button class="file-link" @click="openDetail(row)">{{ row.latestVersion.originalFileName }}</button>
          <small>{{ row.latestVersion.fileExt.toUpperCase() }} · {{ uiText('{count} 个版本', { count: row.versionCount }) }}</small>
        </div>
        <div v-if="section !== 'pending'" role="cell" :data-label="uiText('用途')">{{ usageLabel(row.usage) }}</div>
        <div role="cell" :data-label="uiText('关联对象')">
          <template v-if="row.references.length || row.albumName">
            <div>{{ row.albumName || row.references[0]?.name }}</div>
            <small v-if="row.references[0]">{{ row.references[0].code }}</small>
            <button v-if="row.references.length > 1" class="count-link" @click="openDetail(row, 'references')">
              {{ uiText('全部 {count} 项', { count: row.references.length }) }}
            </button>
          </template>
          <span v-else class="unlinked">{{ uiText('未关联') }}</span>
        </div>
        <div role="cell" :data-label="uiText('版本状态')">
          <div>{{ row.latestVersion.versionNo }} <span :class="row.latestVersion.releasedAt ? 'formal-label' : 'draft-label'">{{ uiText(row.latestVersion.releasedAt ? '正式' : '草稿') }}</span></div>
          <button v-if="row.formalVersion && row.formalVersion.attachmentId !== row.latestVersion.attachmentId"
            class="count-link" @click="openDetail(row,'preview',row.formalVersion.attachmentId)">
            {{ uiText('正式 ') }}{{ row.formalVersion.versionNo }}
          </button>
        </div>
        <div role="cell" class="row-actions">
          <el-button v-if="canWrite && row.section === 'pending'" link type="primary" @click="openClassification(row)">{{ uiText('归类') }}</el-button>
          <el-button link type="primary" :title="uiText('下载 {value0}',{value0:row.latestVersion.versionNo})" @click="downloadFile(row.latestVersion)">{{ uiText('下载') }}</el-button>
          <el-dropdown v-if="canWrite || canPublish" trigger="click" @command="(action: string) => command(action,row)">
            <el-button link type="primary" :aria-label="uiText('文件更多操作')">{{ uiText('更多 ⌄') }}</el-button>
            <template #dropdown><el-dropdown-menu>
              <el-dropdown-item v-if="canWrite && row.section !== 'pending' && row.classificationChoices?.length" command="classification">{{ uiText('调整分类') }}</el-dropdown-item>
              <el-dropdown-item v-if="canWrite" command="references">{{ uiText('维护关联') }}</el-dropdown-item>
              <el-dropdown-item v-if="canWrite" command="version">{{ uiText('上传新版本') }}</el-dropdown-item>
              <el-dropdown-item v-if="canPublish && !row.latestVersion.releasedAt" command="release">{{ uiText('发布 ') }}{{ row.latestVersion.versionNo }}</el-dropdown-item>
              <el-dropdown-item v-if="canWrite && !row.latestVersion.releasedAt" command="remove" divided>{{ uiText('删除草稿') }}</el-dropdown-item>
            </el-dropdown-menu></template>
          </el-dropdown>
        </div>
      </article>
      <div v-if="!data.content.length && !loading" class="empty-state">
        <strong>{{ uiText(section === 'pending' && !filters.keyword && !filters.projectId && !filters.reference ? '没有待归类的文件' : '没有匹配的文件') }}</strong>
      </div>
    </section>
    <footer v-if="!error" class="ledger-footer">
      <div class="footer-count" aria-live="polite">
        <span v-if="directory">{{ uiText('{albums} 个相册 · {photos} 张', { albums: albums?.totalElements ?? 0, photos: albums?.photoCount ?? 0 }) }}</span>
        <span v-else-if="section === 'photos'">{{ uiText('{photos} 张', { photos: data.totalElements }) }}</span>
        <span v-else>{{ uiText('共 ') }}{{ data.totalElements }}{{ uiText(' 份') }}</span>
        <template v-if="selected.length"><span>{{ uiText('已选 ') }}{{ selected.length }}</span>
          <el-button v-if="canWrite" @click="openEditor('batch')">{{ uiText('批量补关联') }}</el-button>
        </template>
      </div>
      <el-pagination v-if="directory ? (albums?.totalElements || 0) : data.totalElements" size="small"
        :current-page="filters.page" :page-size="pageSize" :page-sizes="[20,50,100]"
        :total="directory ? (albums?.totalElements || 0) : data.styleCount ?? data.totalElements"
        :layout="section === 'photos' ? 'prev,pager,next' : 'sizes,prev,pager,next'"
        :hide-on-single-page="section === 'photos'"
        @current-change="(page: number) => { filters.page = page; load() }" @size-change="(size: number) => { filters.size = size; search() }"/>
    </footer>
    <PartnerFilePreview v-if="preview" :file="{ id: preview.latestVersion.attachmentId }" :files="previewFiles"
      image-variant="DISPLAY" show-details @close="preview = undefined" @details="openPreviewDetails" />
    <DocumentClassificationDialog v-if="classifying" :row="classifying" :saving="classificationSaving"
      :error="classificationError" @save="saveClassification" @undo="undoClassification(classifying)" @close="classifying = undefined" />
    <el-drawer v-model="detailVisible" :title='uiText("图纸详情")' size="min(1000px,96vw)"><section v-loading="detailLoading" class="detail-content"><h2>{{ context?.latestVersion.originalFileName }}</h2><el-alert v-if="detailError" :title="detailError" type="error" :closable="false"/><el-button v-if="detailError && context" @click="openDetail(context,detailTab)">{{ uiText("重试详情") }}</el-button><el-tabs v-model="detailTab"><el-tab-pane :label='uiText("预览")' name="preview"/><el-tab-pane :label="uiText('关联对象（{value0}）',{value0:(detailReferences.length)})" name="references"/><el-tab-pane :label="uiText('版本历史（{value0}）',{value0:(versions.length)})" name="versions"/></el-tabs><template v-if="detailTab === 'preview' && activeVersion"><div class="version-toolbar"><el-select popper-class="document-reference-options" v-model="activeVersionId" :aria-label='uiText("预览版本")'><el-option v-for="v in versions" :key="v.attachmentId" :value="v.attachmentId" :label="uiText('{value0} · {value1} · {value2}',{value0:(v.versionNo),value1:(v.releasedAt ? '正式' : '草稿'),value2:(v.originalFileName)})"/></el-select><el-button size="small" @click="downloadFile(activeVersion)">{{ uiText("下载 ") }}{{ activeVersion.versionNo }}{{ uiText(" 原文件") }}</el-button><el-button v-if="canWrite && context && context.classificationChoices?.length" size="small" @click="openClassification(context)">{{ uiText(context.section === 'pending' ? '归类' : '调整分类') }}</el-button></div><div class="file-meta"><span>{{ uiText("分类：") }}{{ uiText(fileCategoryLabel(activeVersion.fileCategory)) }}</span><span>{{ uiText("大小：") }}{{ formatFileSize(activeVersion.fileSize) }}</span><span>{{ uiText("上传：") }}{{ activeVersion.createdBy }} · {{ formatDate(activeVersion.createdAt) }}</span><span>{{ uiText("项目：") }}{{ activeVersion.ownerObjectType === 'Document' ? uiText('独立文档') : activeVersion.projectName || detailReferences.find(r => r.type === 'product')?.name || activeVersion.ownerObjectId }}</span><span>{{ uiText("节点：") }}{{ activeVersion.timelineStepName || activeVersion.timelineNodeKey || uiText('项目资料') }}</span><span v-if="activeVersion.remark">{{ uiText("备注：") }}{{ activeVersion.remark }}</span></div><DocumentPreview :file="activeVersion"/><section v-if="activeVersion.releasedAt" class="publication-scope"><h3>{{ uiText("本版本正式发布范围") }}</h3><p>{{ activeVersion.releasedBy }} · {{ formatDate(activeVersion.releasedAt) }} · {{ activeVersion.changeReason }}</p><div v-for="r in snapshot" :key="api.referenceKey(r)">{{ api.REFERENCE_TYPE_LABELS[r.type] }} · {{ r.name || `#${r.id}` }} · {{ r.code }} <span v-if="r.type === 'mold_set'">{{ r.partType === 'ALL' ? uiText('整套') : r.partType }}</span></div><p v-if="!snapshot.length">{{ uiText("历史发布未提供完整对象清单。") }}</p></section></template><section v-else-if="detailTab === 'references'" class="relation-detail"><div class="section-tools"><p>{{ uiText("检索关联可补正，正式发布范围单独保留。") }}</p><el-button v-if="canWrite && context" size="small" @click="openEditor('references',context)">{{ uiText("维护关联") }}</el-button></div><article v-for="r in detailReferences" :key="api.referenceKey(r)" class="relation-card"><span>{{ api.REFERENCE_TYPE_LABELS[r.type] }}</span><strong>{{ r.name }}</strong><div>{{ r.code }}<span v-if="r.type === 'mold_set'"> · {{ r.partType === 'ALL' ? uiText('整套') : r.partType }}</span></div><small>{{ r.subtitle }}</small></article><p v-if="!detailReferences.length">{{ uiText("尚未关联对象。") }}</p><h3>{{ uiText("关联修改记录") }}</h3><article v-for="h in referenceHistory" :key="h.historyId" class="history-record"><strong>{{ h.actorName }} · {{ formatDate(h.changedAt) }}</strong><p>{{ h.reason }}</p><details><summary>{{ uiText("修改前后对象清单") }}</summary><div class="history-before"><span>{{ uiText("修改前") }}</span><p v-for="r in historyReferences(h.beforeReferences)" :key="api.referenceKey(r)">{{ api.REFERENCE_TYPE_LABELS[r.type] }} · {{ r.name || `#${r.id}` }} · {{ r.code }}<span v-if="r.type === 'mold_set'"> · {{ r.partType === 'ALL' ? uiText('整套') : r.partType }}</span></p><span>{{ uiText("修改后") }}</span><p v-for="r in historyReferences(h.afterReferences)" :key="api.referenceKey(r)">{{ api.REFERENCE_TYPE_LABELS[r.type] }} · {{ r.name || `#${r.id}` }} · {{ r.code }}<span v-if="r.type === 'mold_set'"> · {{ r.partType === 'ALL' ? uiText('整套') : r.partType }}</span></p></div></details></article></section><section v-else-if="detailTab === 'versions'" class="version-history"><article v-for="v in versions" :key="v.attachmentId"><div><strong>{{ v.versionNo }}</strong><span :class="v.releasedAt ? 'formal-label' : 'draft-label'">{{ v.releasedAt ? uiText('正式发布') : uiText('草稿') }}</span><span>{{ v.originalFileName }}</span></div><p>{{ v.changeReason || v.remark || uiText('未填写变更说明') }}</p><small>{{ uiText("上传 ") }}{{ v.createdBy }} · {{ formatDate(v.createdAt) }}<span v-if="v.releasedAt">{{ uiText(" · 发布 ") }}{{ v.releasedBy }} · {{ formatDate(v.releasedAt) }}</span></small><div class="version-row-actions"><el-button size="small" @click="activeVersionId = v.attachmentId; detailTab = 'preview'">{{ uiText("查看 ") }}{{ v.versionNo }}</el-button><el-button size="small" @click="downloadFile(v)">{{ uiText("下载 ") }}{{ v.versionNo }}</el-button><el-button v-if="canWrite && context" size="small" @click="openEditor('version',context,v)">{{ uiText("基于此版更新") }}</el-button><el-button v-if="canPublish && !v.releasedAt && context" size="small" type="primary" @click="openEditor('release',context,v)">{{ uiText("正式发布") }}</el-button></div></article></section></section></el-drawer>
    <el-drawer v-model="editorVisible" :title="editorTitles[editorMode]" size="min(760px,96vw)" :show-close="!saving" :close-on-click-modal="!saving" :close-on-press-escape="!saving"><section class="editor-content" v-loading="editorLoading"><p v-if="editorTarget" class="editor-context">{{ editorTarget.originalFileName }} · {{ editorTarget.versionNo }}</p><p v-if="editorMode === 'batch'">{{ uiText("为已选 ") }}{{ selected.length }}{{ uiText(" 份图纸追加关联，保留已有对象。") }}</p><el-alert v-if="editorError" :title="editorError" type="error" :closable="false"/><template v-if="editorMode === 'upload' || editorMode === 'version'"><label class="upload-area"><strong>{{ uiText("选择图纸或工程文件") }}</strong><input :key="editorGeneration" type="file" :accept="ENGINEERING_UPLOAD_ACCEPT" :aria-label='uiText("选择上传文件")' @change="chosenFile"/><span>{{ editorFile ? `${editorFile.name} · ${formatFileSize(editorFile.size)}` : uiText('支持 PDF、CAD、3D、图片和工程文档') }}</span></label><div class="form-pair"><label v-if="editorMode === 'upload'">{{ uiText("文件分类") }}<el-select popper-class="document-reference-options" v-model="form.fileCategory" @change="explicitUploadCategory = true"><el-option v-for="c in FILE_CATEGORY_OPTIONS" :key="c.value" :value="c.value" :label="uiText(c.label)"/></el-select></label><label>{{ uiText("版本编号") }}<el-input v-model="form.versionNo" maxlength="32" :placeholder='uiText("例如 V2")'/></label></div></template><ReferencePicker v-if="['upload','references','batch'].includes(editorMode)" v-model="editorRefs" :disabled="saving||editorLoading"/><template v-if="editorMode === 'release'"><h3>{{ uiText("核对本次正式适用范围") }}</h3><div class="release-reference" v-for="r in editorRefs" :key="api.referenceKey(r)">{{ api.REFERENCE_TYPE_LABELS[r.type] }} · {{ r.name }} · {{ r.code }}<span v-if="r.type === 'mold_set'"> · {{ r.partType === 'ALL' ? uiText('整套') : r.partType }}</span></div><label class="editor-label">{{ uiText("PDF 衍生件") }}{{ isCad ? uiText('（必填）') : uiText('（选填）') }}<el-select popper-class="document-reference-options" v-model="form.pdfAttachmentId" clearable filterable :placeholder='uiText("选择同项目或共享明确关联对象的 PDF")'><el-option v-for="p in pdfs" :key="p.attachmentId" :value="p.attachmentId" :label="`${p.originalFileName} · ${p.versionNo}`"/></el-select></label></template><label v-if="editorMode !== 'upload'" class="editor-label">{{ editorMode === 'release' ? uiText('发布说明') : uiText('修改原因') }}{{ uiText("（必填）") }}<el-input v-model="form.reason" type="textarea" :rows="3" maxlength="2000" :placeholder='uiText("说明本次变更或确认依据")'/></label><details v-if="editorMode === 'upload'" class="upload-more"><summary>{{ uiText("更多信息：所属项目、备注") }}</summary><label class="editor-label">{{ uiText("所属项目（选填）") }}<ReferenceObjectSelect v-model="editorProjectReferences" :multiple="false" :types="['product']" project-only :placeholder='uiText("选择所属项目")' :aria-label='uiText("上传文件所属项目")' /></label><label class="editor-label">{{ uiText("备注") }}<el-input v-model="form.remark" type="textarea" :rows="2" maxlength="500"/></label></details></section><template #footer><div class="editor-footer"><el-button size="small" :disabled="saving" @click="editorVisible = false">{{ uiText("取消") }}</el-button><el-button size="small" type="primary" :loading="saving" :disabled="editorLoading" data-test="save-document" @click="submit">{{ editorMode === 'release' ? uiText('确认正式发布') : editorMode === 'version' ? uiText('保存新版本草稿') : uiText('保存') }}</el-button></div></template></el-drawer>
  </main></el-config-provider>
</template>
<style scoped>
.document-ledger{--el-component-size:28px;height:100%;min-height:0;min-width:0;display:flex;flex-direction:column;gap:8px;color:#2d4056;font-size:12px;line-height:16px}
.ledger-title,.library-tabs,.album-toolbar,.album-search,.album-crumb,.album-origins,.title-actions,.footer-count{display:flex;align-items:center;min-width:0}
.ledger-title,.library-tabs,.album-toolbar,.title-actions{flex:none;gap:8px}
.ledger-title h1{font-size:16px;line-height:28px;margin:0;font-weight:600}
.title-actions{margin-left:auto}
.library-tabs{gap:clamp(9px,2vw,24px);flex-wrap:wrap;border-bottom:1px solid var(--el-border-color-light)}
.library-tabs button{font:inherit;font-size:13px;font-weight:600;position:relative;display:inline-flex;align-items:center;gap:4px;min-height:35px;padding:0 2px;border:0;background:none;color:var(--el-text-color-regular);white-space:nowrap;cursor:pointer}
.library-tabs button span{font-variant-numeric:tabular-nums;font-weight:400}
.library-tabs button[aria-current=page]{color:var(--el-color-primary-dark-2)}
.library-tabs button[aria-current=page]::after{position:absolute;content:"";height:2px;inset:auto 0 -1px;background:var(--el-color-primary)}
.album-toolbar{justify-content:space-between;flex-wrap:wrap;min-height:32px;padding:2px 0}
.album-origins{gap:2px;padding:2px;border-radius:5px;background:#e7edf5}
.album-origins button{font:inherit;white-space:nowrap;padding:4px 9px;border:1px solid transparent;border-radius:4px;background:none;color:#53657a;cursor:pointer}
.album-origins button[aria-pressed=true]{color:#245fc2;background:#fff;border-color:#d9e3f2}
.album-crumb{gap:7px;overflow-wrap:anywhere}
.album-search{gap:6px;flex:0 1 380px;justify-content:flex-end}
.album-search .el-select{width:126px;flex:none}
.album-search .el-input{min-width:0}
.ledger-filters{display:flex;gap:6px;align-items:center;flex:none;min-width:0}
.ledger-filters>.el-input{flex:1;min-width:180px}
.ledger-filters>.object-filter{width:230px;flex:none}
.ledger-filters>.category-filter{width:128px;flex:none}
.ledger-filters>.el-button{flex:none;margin-left:0}
.advanced-filters{display:flex;gap:8px;flex-wrap:wrap;flex:none;padding:8px;background:#f6f9fc;border:1px solid #e1e8f0}
.advanced-filters>.project-filter{width:220px}
.advanced-filters>.el-select{width:145px}
.advanced-filters>.el-input{width:140px}
.advanced-filters>.el-date-editor{max-width:300px}
.classification-notice{display:flex;align-items:center;gap:9px;flex-wrap:wrap;padding:4px 9px;border-radius:4px;background:var(--el-color-success-light-9);overflow-wrap:anywhere}
.document-list{flex:1;min-height:0;min-width:0;overflow:auto;border:1px solid #dee6ee;background:white;border-radius:4px}
.document-grid{display:grid;grid-template-columns:28px minmax(0,2.2fr) minmax(82px,.65fr) minmax(0,1.2fr) minmax(75px,.8fr) minmax(110px,auto);align-items:stretch}
.pending-list .document-grid{grid-template-columns:28px minmax(0,2.2fr) minmax(0,1.2fr) minmax(75px,.8fr) minmax(110px,auto)}
.document-grid>div{display:flex;flex-direction:column;justify-content:center;padding:5px 8px;min-width:0;border-inline-end:1px solid #e8eef4;overflow-wrap:anywhere}
.document-grid>div:first-child{padding:3px 5px}
.document-grid>div:last-child{border-inline-end:0}
.table-head{position:sticky;top:0;z-index:2;background:#f0f4f8;min-height:32px;font-weight:600;color:#536880;font-size:12px;border-bottom:1px solid #e0e7ef}
.document-row{min-height:40px;border-bottom:1px solid #edf0f5}
.document-row:nth-child(odd){background:#fcfdff}
.document-row:hover{background:#f3f7fd}
.document-row small{display:block;color:#62768d;font-size:12px;line-height:16px;overflow-wrap:anywhere}
.file-link,.count-link{border:0;background:none;color:#2762b0;font:inherit;text-align:start;cursor:pointer;padding:0;line-height:16px;overflow-wrap:anywhere;width:fit-content}
.file-link{font-weight:500}
.unlinked{color:#64768b}
.formal-label,.draft-label{display:inline-block;margin-left:4px}
.formal-label{color:#35876d}
.draft-label{color:#986414}
.document-grid .row-actions{flex-direction:row;flex-wrap:wrap;justify-content:flex-start;gap:6px;align-items:center}
.row-actions :deep(.el-button){margin:0;padding:0;height:24px;font-size:12px}
.empty-state{display:grid;place-items:center;min-height:160px;color:#5c6f84;padding:16px}
.empty-state strong{font-size:13px;font-weight:500}
.ledger-footer{display:flex;align-items:center;justify-content:space-between;gap:8px;min-height:28px;flex:none;color:#5c6f84}
.footer-count{gap:10px;flex-wrap:wrap}
.ledger-footer .el-pagination{max-width:100%;flex-wrap:wrap}
.is-narrow .ledger-filters{flex-wrap:wrap}
.is-narrow .ledger-filters>.el-input{flex-basis:100%}
.is-narrow .ledger-filters>.object-filter{width:auto;flex:1;min-width:178px}
.is-narrow .ledger-filters>.el-select{flex:1;min-width:100px}
.detail-content,.editor-content{display:flex;flex-direction:column;gap:12px;font-size:12px;min-width:0}.detail-content h2{font-size:14px;line-height:20px;margin:0;overflow-wrap:anywhere}.detail-content h3,.editor-content h3{font-size:13px;margin:4px 0}.version-toolbar{display:flex;flex-wrap:wrap;gap:8px;align-items:center}.version-toolbar>.el-select{flex:1;min-width:200px}.file-meta{display:flex;flex-wrap:wrap;gap:8px 16px;background:#f7f9fc;padding:8px;color:#6c7d92;overflow-wrap:anywhere}.publication-scope{padding:12px;border:1px solid #d7e9df;border-radius:4px;line-height:20px}.publication-scope p{color:#7b8b9c;margin:4px 0}.section-tools{display:flex;gap:8px;justify-content:space-between;align-items:center}.section-tools p{color:#7b8b9c;line-height:18px}.relation-card{display:grid;grid-template-columns:120px 1fr;gap:4px 8px;padding:8px 0;border-bottom:1px solid #e4eaf1;overflow-wrap:anywhere}.relation-card>span{grid-row:span 3;color:#7b8b9c}.relation-card small{font-size:12px;color:#7b8b9c}.history-record{padding:10px 0;border-bottom:1px solid #e6ecf2;line-height:18px}.history-record p{margin:4px 0}.history-record pre{white-space:pre-wrap;overflow-wrap:anywhere;background:#f7f9fc;padding:6px}.history-record summary{cursor:pointer;color:#5079a4}.version-history article{padding:10px 0;border-bottom:1px solid #e5ebf2;overflow-wrap:anywhere}.version-history article>div:first-child{display:flex;gap:8px;flex-wrap:wrap}.version-history p{margin:6px 0}.version-history small{font-size:12px;color:#7a8a9d}.version-row-actions{display:flex;gap:8px;flex-wrap:wrap;margin-top:8px}.editor-context{margin:0;overflow-wrap:anywhere;color:#718298}.upload-area{border:1px dashed #a8c4e9;padding:14px;display:flex;flex-direction:column;gap:8px;background:#f8fbff;border-radius:4px;overflow-wrap:anywhere}.upload-area input{max-width:100%;font-size:12px}.upload-area span{color:#7c8da2;font-size:12px}.form-pair{display:grid;grid-template-columns:1fr 1fr;gap:12px}.form-pair label,.editor-label{display:flex;flex-direction:column;gap:6px;font-size:12px;line-height:18px}.editor-label .el-select,.form-pair .el-select{width:100%}.upload-more{padding:8px;background:#f7f9fc;line-height:20px}.upload-more summary{cursor:pointer;color:#63788f}.upload-more label{margin-top:10px}.release-reference{padding:6px;background:#f7f9fc;line-height:18px;overflow-wrap:anywhere}.editor-footer{display:flex;justify-content:flex-end;gap:8px}.document-ledger :deep(.el-input__wrapper),.document-ledger :deep(.el-select__wrapper){min-height:28px;font-size:12px}.document-ledger :deep(.el-select__placeholder),.document-ledger :deep(.el-input__inner){font-size:12px}.document-ledger :deep(.el-drawer__header){margin-bottom:10px;padding:16px 16px 0;font-size:14px}.document-ledger :deep(.el-drawer__body){padding:16px}.document-ledger :deep(.el-drawer__footer){padding:10px 16px}.document-ledger :deep(.el-tabs__item){font-size:12px;height:32px}.document-ledger :deep(.el-alert__title){font-size:12px}.document-ledger :deep(.el-checkbox){height:24px;margin:0}.document-ledger :deep(.el-textarea__inner){font-size:12px}.document-ledger :deep(.el-button){font-size:12px}
</style>

<style scoped>
@media(max-width:767px){
  .ledger-title{flex-wrap:wrap}
  .ledger-title h1{position:absolute;width:1px;height:1px;margin:-1px;overflow:hidden;clip-path:inset(50%);white-space:nowrap}
  .album-toolbar{gap:7px}
  .album-search{flex-basis:100%}
  .album-search .el-select{width:116px}
  .library-tabs{gap:8px}
  .library-tabs button{font-size:12px;min-height:40px}
  .ledger-footer{flex-wrap:wrap}
  .form-pair{grid-template-columns:1fr}
  .is-narrow .table-head{display:none}
  .is-narrow .document-row{grid-template-columns:28px repeat(2,minmax(0,1fr));padding:5px 0;gap:2px}
  .is-narrow .document-row>div{padding:2px 6px;border:0}
  .is-narrow .check-cell{grid-row:1/4;justify-content:flex-start}
  .is-narrow .name-cell{grid-column:2/4}
  .is-narrow .document-row>div:not(.name-cell):not(.check-cell):not(.row-actions)::before{content:attr(data-label);color:#62768d}
  .is-narrow .document-row .row-actions{justify-content:flex-end}
  .is-narrow .row-actions :deep(.el-button){height:32px}

  .document-ledger.is-narrow .ledger-filters{display:grid;grid-template-columns:minmax(0,1fr) auto auto;align-items:center;gap:6px}
  .document-ledger.is-narrow .ledger-filters>.el-input{grid-column:1;min-width:0;width:100%;flex:none}
  .document-ledger.is-narrow .ledger-filters>.ledger-filter-secondary{display:none}
  .document-ledger.is-narrow .ledger-filters>.ledger-filter-toggle,
  .document-ledger.is-narrow .ledger-filters>.ledger-filter-search{width:40px;height:40px;min-height:40px;padding:0;overflow:hidden;font-size:0}
  .document-ledger.is-narrow .ledger-filters>.ledger-filter-toggle :deep(.el-icon),
  .document-ledger.is-narrow .ledger-filters>.ledger-filter-search :deep(.el-icon){font-size:18px}
  .document-ledger.is-narrow .ledger-filters>.ledger-filter-reset{display:none}
  .document-ledger.is-narrow.mobile-filters-open .ledger-filters>.ledger-filter-secondary{display:flex;grid-column:1/-1;width:100%;min-width:0}
  .document-ledger.is-narrow.mobile-filters-open .ledger-filters>.ledger-filter-reset{display:inline-flex;grid-column:1/-1;justify-self:end;width:auto;height:32px;min-height:32px;font-size:12px}
  .document-ledger.is-narrow .advanced-filters{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:8px;padding:8px}
  .document-ledger.is-narrow .advanced-filters>*{width:100%;min-width:0;max-width:none}
}
</style>
