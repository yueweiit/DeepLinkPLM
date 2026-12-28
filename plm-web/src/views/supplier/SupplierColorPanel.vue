<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { t as uiText } from '@/locales'
import {
  previewSupplierColors,
  saveSupplierColorEncoding,
  saveSupplierColors,
  supplierColors,
  type SupplierColor,
  type SupplierColorEncoding,
  type SupplierColorReference,
} from '@/api/modules/supplierRanges'
import { getEnabledColorCodes, type CodeItem } from '@/api/modules/code'
import { newRequestId } from '@/api/modules/partner'
import { getDocuments, uploadDocument, type AttachmentVO } from '@/api/modules/attachment'
import { MAX_UPLOAD_FILE_SIZE_BYTES, formatFileSize } from '@/utils/file'
import { useUserStore } from '@/stores/user'
import { partnerError } from '@/utils/partnerError'
import PartnerPhoto from '@/views/partner/PartnerPhoto.vue'

const props = defineProps<{ supplierCode: string; canWrite: boolean }>()

const rows = ref<SupplierColor[]>([])
const total = ref(0)
const page = ref(1)
const keyword = ref('')
const includeHistory = ref(false)
const common = ref<string[]>([])
const allowed = ref(false)
const busy = ref(false)
const error = ref('')
const colorEditor = ref<Partial<SupplierColor>>()
const reason = ref('')
const standardCodes = ref<CodeItem[]>([])
const standardCodesLoading = ref(false)
const standardCodesError = ref('')
const colorEncoding = ref<SupplierColorEncoding>({ sourceMode: 'PLM_STANDARD', nextPrivateCode: 1, version: 0 })
const sourceModeDraft = ref<SupplierColorEncoding['sourceMode']>('PLM_STANDARD')
const sourceSaving = ref(false)
const bulkOpen = ref(false)
const bulkRaw = ref('')
const bulkRows = ref<(Partial<SupplierColor> & {
  state?: string
  candidates?: SupplierColor[]
  selectedSupplierColorId?: number
})[]>([])
const bulkError = ref('')
const bulkLoading = ref(false)
const imageTarget = ref<Partial<SupplierColor>>()
const imageOptions = ref<AttachmentVO[]>([])
const imageSelected = ref(new Map<number, SupplierColorReference>())
const imageKeyword = ref('')
const imagePage = ref(1)
const imageTotal = ref(0)
const imageBusy = ref(false)
const imageError = ref('')

const user = useUserStore()
const canEdit = computed(() => props.canWrite && allowed.value)
const canUpload = computed(() => canEdit.value && user.hasPermission('documents:write'))
const privateSource = computed(() => colorEncoding.value.sourceMode === 'SUPPLIER_PRIVATE')
const colorSaveDisabled = computed(() => !colorEditor.value?.name?.trim()
  || (privateSource.value && (!colorEditor.value.nameEn?.trim() || !colorEditor.value.nameEs?.trim()))
  || busy.value)

let sequence = 0
let imageGeneration = 0

async function load() {
  const current = ++sequence
  busy.value = true
  error.value = ''
  try {
    const data = await supplierColors(props.supplierCode, {
      page: page.value,
      size: 20,
      keyword: keyword.value,
      ...(!includeHistory.value ? { scope: 'general' } : {}),
    })
    if (current !== sequence) return
    rows.value = data.content
    total.value = data.totalElements
    allowed.value = data.canWrite
    common.value = data.commonColors || []
    colorEncoding.value = data.colorEncoding || colorEncoding.value
    sourceModeDraft.value = colorEncoding.value.sourceMode
    if (!privateSource.value) void loadStandardCodes()
  } catch (cause) {
    if (current === sequence) error.value = partnerError(cause)
  } finally {
    if (current === sequence) busy.value = false
  }
}

watch(() => props.supplierCode, () => {
  page.value = 1
  colorEditor.value = undefined
  closeColorImages()
  void load()
}, { immediate: true })

async function addCommon() {
  if (!canEdit.value || busy.value) return
  busy.value = true
  error.value = ''
  try {
    await saveSupplierColors(props.supplierCode, {
      requestId: newRequestId(),
      reason: '初始化常用颜色候选；不代表产品全部可供，不建立公司标准色码',
      reuseExisting: true,
      items: common.value.map(name => ({ name, notes: '常用颜色候选；实际可供颜色请在产品中选择' })),
    })
    ElMessage.success(uiText('常用颜色已准备好；已有记录保留'))
    await load()
  } catch (cause) {
    error.value = partnerError(cause)
  } finally {
    busy.value = false
  }
}

async function loadStandardCodes() {
  if (privateSource.value || standardCodes.value.length || standardCodesLoading.value) return
  standardCodesLoading.value = true
  standardCodesError.value = ''
  try {
    standardCodes.value = await getEnabledColorCodes()
  } catch (cause) {
    standardCodesError.value = partnerError(cause)
  } finally {
    standardCodesLoading.value = false
  }
}

function standardColorName(id?: number) {
  const code = standardCodes.value.find(item => item.codeItemId === id)
  return code
    ? [code.codeValue, code.codeNameZh || code.codeName, code.codeNameEn, code.codeNameEs].filter(Boolean).join(' · ')
    : ''
}

function editColor(color?: SupplierColor) {
  colorEditor.value = color
    ? JSON.parse(JSON.stringify(color)) as SupplierColor
    : {
        id: 0,
        version: 0,
        name: '',
        nameEn: '',
        nameEs: '',
        supplierColorCode: '',
        styleKey: '',
        configKey: '',
        status: 'active',
        refs: [],
        notes: '',
      }
  reason.value = color ? '维护供应商颜色' : '新增供应商颜色'
  if (!privateSource.value) void loadStandardCodes()
}

async function saveColor() {
  if (!canEdit.value || colorSaveDisabled.value || !colorEditor.value) return
  busy.value = true
  error.value = ''
  try {
    await saveSupplierColors(props.supplierCode, {
      requestId: newRequestId(),
      reason: reason.value || '维护供应商颜色',
      items: [colorEditor.value],
    })
    colorEditor.value = undefined
    await load()
    ElMessage.success(uiText('颜色已保存'))
  } catch (cause) {
    error.value = partnerError(cause)
  } finally {
    busy.value = false
  }
}

async function saveColorSource() {
  if (!canEdit.value || sourceSaving.value || sourceModeDraft.value === colorEncoding.value.sourceMode) return
  sourceSaving.value = true
  error.value = ''
  try {
    colorEncoding.value = await saveSupplierColorEncoding(props.supplierCode, {
      sourceMode: sourceModeDraft.value,
      version: colorEncoding.value.version,
      requestId: newRequestId(),
      reason: sourceModeDraft.value === 'SUPPLIER_PRIVATE'
        ? '启用供应商私有颜色编码'
        : '改用 PLM 标准颜色编码',
    })
    sourceModeDraft.value = colorEncoding.value.sourceMode
    await load()
    ElMessage.success(uiText('供应商颜色编码来源已保存'))
  } catch (cause) {
    error.value = partnerError(cause)
    sourceModeDraft.value = colorEncoding.value.sourceMode
  } finally {
    sourceSaving.value = false
  }
}

function delimiter(line: string) {
  return line.includes('\t') ? '\t' : ','
}

function csvCells(line: string, separator: string) {
  if (separator === '\t') return line.split('\t').map(value => value.trim())
  const cells: string[] = []
  let cell = ''
  let quoted = false
  for (let index = 0; index < line.length; index += 1) {
    const value = line[index]!
    if (value === '"' && line[index + 1] === '"' && quoted) {
      cell += '"'
      index += 1
    } else if (value === '"') quoted = !quoted
    else if (value === separator && !quoted) {
      cells.push(cell.trim())
      cell = ''
    } else cell += value
  }
  cells.push(cell.trim())
  return cells
}

function parseBulk() {
  const lines = bulkRaw.value.split(/\r?\n/).map(value => value.trim()).filter(Boolean)
  if (!lines.length) throw new Error('请粘贴颜色资料或选择 Excel 复制内容')
  const separator = delimiter(lines[0]!)
  const rows = lines.map(line => csvCells(line, separator))
  const first = rows[0] || []
  if (first.some(value => /供应商编码|供方色号|中文名称|颜色中文|english|español|西语/i.test(value))) rows.shift()
  const parsed = rows.map((cells, index) => {
    if (cells.length < 4 || cells.slice(0, 4).some(value => !value)) {
      throw new Error(`第 ${index + 1} 行需要依次提供供应商颜色编码、中文、英文和西语名称`)
    }
    return {
      supplierColorCode: cells[0],
      name: cells[1],
      nameEn: cells[2],
      nameEs: cells[3],
      status: 'active' as const,
      refs: [],
    }
  })
  if (!parsed.length) throw new Error('没有可导入的颜色记录')
  return parsed
}

async function previewBulk() {
  bulkError.value = ''
  bulkRows.value = []
  try {
    bulkLoading.value = true
    const parsed = parseBulk()
    const preview = await previewSupplierColors(props.supplierCode, parsed)
    bulkRows.value = preview.rows.map((row, index) => ({
      ...parsed[index],
      ...row,
      selectedSupplierColorId: row.candidates?.length === 1 ? row.candidates[0]!.id : undefined,
    }))
  } catch (cause) {
    bulkError.value = partnerError(cause)
  } finally {
    bulkLoading.value = false
  }
}

async function saveBulk() {
  if (!canEdit.value || busy.value || !bulkRows.value.length
    || bulkRows.value.some(row => row.state === 'duplicate' || row.state === 'ambiguous' && !row.selectedSupplierColorId)) return
  busy.value = true
  bulkError.value = ''
  try {
    await saveSupplierColors(props.supplierCode, {
      requestId: newRequestId(),
      reason: '批量导入供应商颜色；不自动匹配 PLM 标准颜色',
      reuseExisting: true,
      items: bulkRows.value.map(row => {
        const match = row.candidates?.find(candidate => candidate.id === row.selectedSupplierColorId)
        return {
          id: match?.id || 0,
          version: match?.version || 0,
          name: row.name,
          nameEn: row.nameEn,
          nameEs: row.nameEs,
          supplierColorCode: row.supplierColorCode,
          status: row.status,
          refs: row.refs,
        }
      }),
    })
    bulkOpen.value = false
    bulkRows.value = []
    bulkRaw.value = ''
    await load()
    ElMessage.success(uiText('供应商颜色已导入'))
  } catch (cause) {
    bulkError.value = partnerError(cause)
  } finally {
    busy.value = false
  }
}

async function setStatus(color: SupplierColor) {
  if (!canEdit.value || busy.value) return
  busy.value = true
  error.value = ''
  try {
    await saveSupplierColors(props.supplierCode, {
      requestId: newRequestId(),
      reason: color.status === 'active' ? '停用供应商颜色；保留历史引用' : '启用供应商颜色',
      items: [{ ...color, status: color.status === 'active' ? 'inactive' : 'active' }],
    })
    await load()
  } catch (cause) {
    error.value = partnerError(cause)
  } finally {
    busy.value = false
  }
}

const imageReference = (file: AttachmentVO): SupplierColorReference => ({
  id: file.attachmentId,
  name: file.originalFileName,
  version: file.versionNo,
  type: file.contentType || '',
  contentType: file.contentType || '',
  size: file.fileSize,
})

async function loadColorImages() {
  const current = ++imageGeneration
  imageBusy.value = true
  imageError.value = ''
  try {
    const data = await getDocuments({
      fileCategory: 'sample_image',
      keyword: imageKeyword.value.trim(),
      page: imagePage.value,
      size: 12,
      status: 'all',
    })
    if (current === imageGeneration) {
      imageOptions.value = data.content.map(row => row.latestVersion).filter(file => file.contentType?.startsWith('image/'))
      imageTotal.value = data.totalElements
    }
  } catch (cause) {
    if (current === imageGeneration) imageError.value = partnerError(cause)
  } finally {
    if (current === imageGeneration) imageBusy.value = false
  }
}

function chooseColorImages(target: Partial<SupplierColor>) {
  imageTarget.value = target
  imageSelected.value = new Map((target.refs || []).map(reference => [reference.id, { ...reference }]))
  imageKeyword.value = ''
  imagePage.value = 1
  void loadColorImages()
}

function toggleColorImage(file: AttachmentVO, checked: boolean) {
  const selected = new Map(imageSelected.value)
  if (checked) selected.set(file.attachmentId, imageReference(file))
  else selected.delete(file.attachmentId)
  imageSelected.value = selected
}

function applyColorImages() {
  if (imageTarget.value) imageTarget.value.refs = [...imageSelected.value.values()]
  closeColorImages()
}

function closeColorImages() {
  imageGeneration += 1
  imageTarget.value = undefined
  imageOptions.value = []
  imageBusy.value = false
}

function removeColorImage(id: number) {
  if (colorEditor.value) colorEditor.value.refs = (colorEditor.value.refs || []).filter(reference => reference.id !== id)
}

async function uploadColorImage(file: File) {
  if (!canUpload.value) return false
  imageBusy.value = true
  imageError.value = ''
  try {
    if (!file.type.startsWith('image/')) throw new Error('颜色色卡只支持图片，请将报价原件保留在来源资料。')
    if (file.size > MAX_UPLOAD_FILE_SIZE_BYTES) throw new Error(`单个文件不能超过 ${formatFileSize(MAX_UPLOAD_FILE_SIZE_BYTES)}`)
    const saved = await uploadDocument(file, {
      fileCategory: 'sample_image',
      versionNo: 'V1',
      references: [],
      remark: `供应商 ${props.supplierCode} 颜色 ${imageTarget.value?.name || ''} 的图片依据`,
    })
    toggleColorImage(saved, true)
    await loadColorImages()
  } catch (cause) {
    imageError.value = partnerError(cause)
  } finally {
    imageBusy.value = false
  }
  return false
}
</script>

<template>
  <section class="supplier-colors" v-loading="busy">
    <el-alert v-if="error" :title="error" type="error" :closable="false" />

    <section v-if="canEdit" class="encoding-settings">
      <div>
        <strong>{{ uiText('合作货号颜色编码来源') }}</strong>
        <p v-if="privateSource">{{ uiText('该供应商所有颜色使用 PLM 私有码，新增颜色时自动分配下一个两位码。') }}</p>
        <p v-else>{{ uiText('该供应商所有颜色使用 PLM 标准颜色码，标准颜色需在颜色资料中手动关联。') }}</p>
      </div>
      <el-radio-group v-model="sourceModeDraft" :disabled="sourceSaving">
        <el-radio value="PLM_STANDARD">{{ uiText('PLM 标准颜色码') }}</el-radio>
        <el-radio value="SUPPLIER_PRIVATE">{{ uiText('供应商私有码') }}</el-radio>
      </el-radio-group>
      <el-button type="primary" :loading="sourceSaving" :disabled="sourceModeDraft === colorEncoding.sourceMode" @click="saveColorSource">
        {{ uiText('保存来源') }}
      </el-button>
    </section>

    <el-alert v-if="privateSource" :title="uiText('供应商私有码从 01 起递增，最多 99 种。私有码颜色须填写中文、英文和西语名称。')" type="info" :closable="false" />

    <div class="color-toolbar">
      <el-input v-model="keyword" clearable :aria-label="uiText('搜索供应商颜色')" :placeholder="uiText('搜索颜色名称或供方色号')" @keyup.enter="page = 1; load()" />
      <el-button @click="page = 1; load()">{{ uiText('查询') }}</el-button>
      <el-button v-if="canEdit" @click="bulkOpen = true; bulkError = ''; bulkRows = []; bulkRaw = ''">{{ uiText('Excel／粘贴导入') }}</el-button>
      <el-button v-if="canEdit" type="primary" @click="editColor()">{{ uiText('新增颜色') }}</el-button>
    </div>

    <div class="color-list">
      <article v-for="color in rows" :key="color.id">
        <div class="color-name">
          <strong>{{ color.name }}</strong>
          <small v-if="color.nameEn || color.nameEs">{{ [color.nameEn, color.nameEs].filter(Boolean).join(' · ') }}</small>
          <small v-if="color.supplierColorCode">{{ uiText('供方色号：') }}{{ color.supplierColorCode }}</small>
          <small v-if="privateSource && color.privateColorCode">{{ uiText('PLM 私有颜色码：') }}{{ color.privateColorCode }}</small>
          <small v-else-if="!privateSource">{{ color.standardColorId ? `${uiText('标准颜色已关联：')}${standardColorName(color.standardColorId)}` : uiText('标准颜色待手动关联') }}</small>
          <small v-if="color.status === 'inactive'">{{ uiText('已停用') }}</small>
          <details v-if="color.styleKey || color.configKey || color.notes || color.refs.length">
            <summary>{{ uiText('色卡与补充资料') }}</summary>
            <p v-if="color.styleKey || color.configKey">{{ color.styleKey }}<template v-if="color.configKey"> · {{ color.configKey }}</template></p>
            <p v-if="color.notes">{{ color.notes }}</p>
            <div v-for="reference in color.refs" :key="reference.id" class="color-image-reference">
              <PartnerPhoto :id="reference.id" previewable />
              <span>{{ reference.name || uiText('颜色色卡') }}</span>
            </div>
          </details>
        </div>
        <div v-if="canEdit" class="color-actions">
          <el-button link type="primary" :aria-label="`${uiText('编辑颜色 ')}${color.name}`" @click="editColor(color)">{{ uiText('编辑') }}</el-button>
          <el-button link @click="setStatus(color)">{{ color.status === 'active' ? uiText('停用') : uiText('启用') }}</el-button>
        </div>
      </article>
      <el-empty v-if="!rows.length && !busy" :description="uiText('暂无供应商颜色')" />
    </div>

    <el-pagination v-model:current-page="page" :total="total" :page-size="20" :pager-count="5" layout="total,prev,pager,next" @current-change="load" />
    <details class="color-more">
      <summary>{{ uiText('更多') }}</summary>
      <el-button v-if="canEdit && common.length && !privateSource" :disabled="busy" @click="addCommon">{{ uiText('添加常用颜色') }}</el-button>
      <el-checkbox v-model="includeHistory" @change="page = 1; load()">{{ uiText('包含历史款式／色卡专用记录') }}</el-checkbox>
    </details>

    <el-dialog :model-value="!!colorEditor" :title="colorEditor?.id ? uiText('编辑供应商颜色') : uiText('新增供应商颜色')" width="min(680px,96vw)" append-to-body :close-on-click-modal="false" @close="colorEditor = undefined">
      <el-form v-if="colorEditor" label-position="top" size="small">
        <el-form-item :label="uiText('颜色名称（中文） *')"><el-input v-model="colorEditor.name" /></el-form-item>
        <el-form-item :label="privateSource ? 'English color name *' : 'English color name'"><el-input v-model="colorEditor.nameEn" /></el-form-item>
        <el-form-item :label="privateSource ? 'Nombre del color en español *' : 'Nombre del color en español'"><el-input v-model="colorEditor.nameEs" /></el-form-item>
        <el-form-item :label="uiText('供方色号（选填）')"><el-input v-model="colorEditor.supplierColorCode" :placeholder="uiText('没有可留空')" /></el-form-item>
        <el-form-item v-if="privateSource" :label="uiText('PLM 私有颜色码')">
          <el-input :model-value="colorEditor.privateColorCode || uiText('保存时自动分配')" disabled />
        </el-form-item>
        <el-form-item v-else :label="uiText('PLM 标准颜色映射')">
          <el-select v-model="colorEditor.standardColorId" clearable filterable :loading="standardCodesLoading" :placeholder="uiText('手动选择标准颜色，可暂不关联')">
            <el-option v-for="item in standardCodes" :key="item.codeItemId" :value="item.codeItemId" :label="[item.codeValue, item.codeNameZh || item.codeName, item.codeNameEn, item.codeNameEs].filter(Boolean).join(' · ')" />
          </el-select>
          <small v-if="colorEditor.mappingState">{{ uiText('映射状态：') }}{{ colorEditor.mappingState }}</small>
          <el-alert v-if="standardCodesError" :title="standardCodesError" type="error" :closable="false" />
        </el-form-item>
        <details>
          <summary>{{ uiText('色卡与更多资料') }}</summary>
          <section class="color-image-section">
            <header><span>{{ uiText('颜色色卡（选填）') }}</span><el-button link type="primary" @click="chooseColorImages(colorEditor)">{{ uiText('选择图片') }}</el-button></header>
            <div v-for="reference in colorEditor.refs" :key="reference.id" class="color-image-reference">
              <PartnerPhoto :id="reference.id" previewable />
              <span>{{ reference.name || uiText('颜色色卡') }}</span>
              <el-button link @click="removeColorImage(reference.id)">{{ uiText('移除引用') }}</el-button>
            </div>
          </section>
          <el-form-item :label="uiText('备注')"><el-input v-model="colorEditor.notes" type="textarea" autosize /></el-form-item>
          <el-form-item :label="uiText('适用款式（选填）')"><el-input v-model="colorEditor.styleKey" /></el-form-item>
          <el-form-item :label="uiText('适用配置（选填）')"><el-input v-model="colorEditor.configKey" /></el-form-item>
          <el-form-item :label="uiText('变更说明')"><el-input v-model="reason" /></el-form-item>
        </details>
      </el-form>
      <template #footer>
        <el-button :disabled="busy" @click="colorEditor = undefined">{{ uiText('取消') }}</el-button>
        <el-button type="primary" :disabled="colorSaveDisabled" @click="saveColor">{{ uiText('保存颜色') }}</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="bulkOpen" :title="uiText('批量导入供应商颜色')" width="min(900px,96vw)" append-to-body :close-on-click-modal="false">
      <p>{{ uiText('按供应商色号、颜色中文、英文、西语顺序粘贴。导入不会自动匹配 PLM 标准颜色。') }}</p>
      <p v-if="privateSource">{{ uiText('当前为供应商私有码模式，保存时按新增顺序分配两位码。') }}</p>
      <el-input v-model="bulkRaw" type="textarea" :autosize="{ minRows: 5, maxRows: 12 }" :disabled="bulkLoading || busy" />
      <el-alert v-if="bulkError" :title="bulkError" type="error" :closable="false" />
      <el-table v-if="bulkRows.length" :data="bulkRows" border size="small">
        <el-table-column prop="supplierColorCode" label="供应商编码" />
        <el-table-column prop="name" label="中文" />
        <el-table-column prop="nameEn" label="English" />
        <el-table-column prop="nameEs" label="Español" />
        <el-table-column label="供应商资料">
          <template #default="scope">
            <el-select v-if="scope.row.state === 'ambiguous'" v-model="scope.row.selectedSupplierColorId" :placeholder="uiText('选择现有供应商颜色')">
              <el-option v-for="item in scope.row.candidates" :key="item.id" :value="item.id" :label="`${item.name} · ${item.supplierColorCode}`" />
            </el-select>
            <el-tag v-else>{{ scope.row.state === 'matched' ? '复用已有' : scope.row.state === 'duplicate' ? '重复' : '新增' }}</el-tag>
          </template>
        </el-table-column>
      </el-table>
      <template #footer>
        <el-button :disabled="bulkLoading || busy" @click="bulkOpen = false">{{ uiText('取消') }}</el-button>
        <el-button :loading="bulkLoading" :disabled="busy || !bulkRaw.trim()" @click="previewBulk">{{ uiText('检查重复') }}</el-button>
        <el-button type="primary" :loading="busy" :disabled="!bulkRows.length || bulkRows.some(row => row.state === 'duplicate' || row.state === 'ambiguous' && !row.selectedSupplierColorId)" @click="saveBulk">{{ uiText('保存颜色') }}</el-button>
      </template>
    </el-dialog>

    <el-dialog :model-value="!!imageTarget" :title="uiText('选择已有色卡图片')" width="min(850px,96vw)" append-to-body @close="closeColorImages">
      <section v-loading="imageBusy">
        <el-alert v-if="imageError" :title="imageError" type="error" :closable="false" />
        <div class="color-toolbar">
          <el-input v-model="imageKeyword" :aria-label="uiText('搜索色卡图片')" :placeholder="uiText('搜索已有图片')" @keyup.enter="imagePage = 1; loadColorImages()" />
          <el-button @click="imagePage = 1; loadColorImages()">{{ uiText('查询') }}</el-button>
          <el-upload v-if="canUpload" :show-file-list="false" :before-upload="uploadColorImage" accept=".png,.jpg,.jpeg,.webp"><el-button :disabled="imageBusy">{{ uiText('上传图片') }}</el-button></el-upload>
        </div>
        <div class="color-image-options">
          <article v-for="file in imageOptions" :key="file.attachmentId">
            <PartnerPhoto :id="file.attachmentId" previewable />
            <el-checkbox :model-value="imageSelected.has(file.attachmentId)" @change="toggleColorImage(file, Boolean($event))">{{ file.originalFileName }}</el-checkbox>
          </article>
        </div>
        <el-pagination v-model:current-page="imagePage" :total="imageTotal" :page-size="12" layout="total,prev,pager,next" @current-change="loadColorImages" />
      </section>
      <template #footer>
        <el-button @click="closeColorImages">{{ uiText('取消') }}</el-button>
        <el-button type="primary" :disabled="imageBusy" @click="applyColorImages">{{ uiText('采用所选图片') }}</el-button>
      </template>
    </el-dialog>
  </section>
</template>

<style scoped>
.supplier-colors{min-width:0;container-type:inline-size}
.encoding-settings{display:flex;align-items:center;justify-content:space-between;gap:12px;flex-wrap:wrap;padding:10px;margin-bottom:10px;border:1px solid var(--el-border-color-lighter);border-radius:6px}
.encoding-settings p{margin:4px 0 0;color:var(--el-text-color-secondary);font-size:12px}
.color-toolbar{display:flex;gap:7px;align-items:center;flex-wrap:wrap;margin-bottom:8px}
.color-toolbar>.el-input{flex:1;min-width:140px}
.color-list{max-height:min(460px,calc(100dvh - 260px));overflow-y:auto}
.color-list article{display:flex;justify-content:space-between;gap:12px;align-items:start;padding:8px 0;border-bottom:1px solid var(--el-border-color-lighter);font-size:12px;min-width:0}
.color-name{display:flex;flex-direction:column;min-width:0;overflow-wrap:anywhere}
.color-name strong{font-weight:500}
.color-name small,.supplier-colors p{font-size:12px;color:var(--el-text-color-secondary)}
.color-actions{display:flex;gap:8px;flex:none}
.supplier-colors :deep(.el-button+.el-button){margin-left:0}
.supplier-colors :deep(.el-pagination){flex-wrap:wrap;margin-top:8px}
.supplier-colors summary{font-size:12px;color:var(--el-text-color-secondary);cursor:pointer}
.color-more{margin-top:9px}
.color-more>.el-checkbox{margin-left:10px}
.color-image-reference{display:flex;align-items:center;gap:7px;flex-wrap:wrap;font-size:12px;margin:7px 0;min-width:0;overflow-wrap:anywhere}
.color-image-section{margin:10px 0}
.color-image-section header{display:flex;justify-content:space-between;gap:8px}
.color-image-options{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:8px}
.color-image-options article{display:flex;gap:7px;align-items:center;min-width:0}
.color-image-options :deep(.el-checkbox__label){white-space:normal;overflow-wrap:anywhere;font-size:12px}
@container(max-width:500px){.color-image-options{grid-template-columns:minmax(0,1fr)}}
</style>
