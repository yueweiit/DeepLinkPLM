<script setup lang="ts">
import { Plus, Refresh } from '@element-plus/icons-vue'
import { ElMessage } from 'element-plus'
import { computed, onMounted, reactive, ref, watch } from 'vue'

import {
  getProductBomTemplateConfiguration,
  saveProductBomTemplateConfiguration,
  type ProductBomTemplateConfiguration,
  type ProductBomTemplateEntry,
  type ProductBomTemplateOption
} from '@/api/modules/product'
import { getProductMasters, type ProductMasterRecord } from '@/api/modules/productMasterData'
import { t } from '@/locales'
import MesBomBatchSync from './components/MesBomBatchSync.vue'

const productId = ref<number>()
const products = ref<ProductMasterRecord[]>([])
const catalog = ref<ProductBomTemplateConfiguration>()
const productsLoading = ref(false)
const loading = ref(false)
const saving = ref(false)
const error = ref('')
const opened = ref(false)
const form = reactive({
  templateId: undefined as number | undefined,
  sourceBomId: undefined as number | undefined,
  templateName: '',
  enabled: true,
  revision: undefined as number | undefined
})
const sources = computed(() => new Map(catalog.value?.sources.map(source => [source.bomId, source])))
const priorSource = computed(() => catalog.value?.templates.find(entry => entry.templateId === form.templateId))
let searchRequest = 0
let configurationRequest = 0

function message(error: unknown, fallback: string) {
  return error instanceof Error ? error.message : t(fallback)
}

function productLabel(product: ProductMasterRecord) {
  return [product.name, product.code].filter(Boolean).join(' · ')
}

function bomLabel(bom: ProductBomTemplateOption) {
  return [bom.name, bom.versionNo, bom.routeName, bom.colors].filter(Boolean).join(' · ')
}

async function searchProducts(keyword = '') {
  const request = ++searchRequest
  productsLoading.value = true
  try {
    const result = await getProductMasters(keyword.trim(), 1, 50, 'product_line')
    if (request !== searchRequest) return
    const selected = products.value.find(product => product.id === productId.value)
    products.value = selected && !result.content.some(product => product.id === selected.id)
      ? [selected, ...result.content] : result.content
  } catch (error) {
    if (request === searchRequest) ElMessage.error(message(error, '读取产品失败'))
  } finally {
    if (request === searchRequest) productsLoading.value = false
  }
}

async function loadConfiguration() {
  const id = productId.value
  const request = ++configurationRequest
  catalog.value = undefined
  error.value = ''
  loading.value = Boolean(id)
  if (!id) return
  try {
    const result = await getProductBomTemplateConfiguration(id)
    if (request === configurationRequest) catalog.value = result
  } catch (cause) {
    if (request === configurationRequest) error.value = message(cause, '读取 BOM 模板失败')
  } finally {
    if (request === configurationRequest) loading.value = false
  }
}

function open(entry?: ProductBomTemplateEntry) {
  Object.assign(form, {
    templateId: entry?.templateId,
    sourceBomId: entry?.sourceBomId,
    templateName: entry?.templateName ?? '',
    enabled: entry?.enabled ?? true,
    revision: entry?.revision
  })
  opened.value = true
}

async function save() {
  const id = productId.value
  const sourceBomId = form.sourceBomId
  const templateName = form.templateName.trim()
  if (!id || !sourceBomId || !templateName || saving.value) return
  saving.value = true
  try {
    await saveProductBomTemplateConfiguration(id, form.templateId, {
      sourceBomId,
      templateName,
      enabled: form.enabled,
      revision: form.revision
    })
    opened.value = false
    await loadConfiguration()
    ElMessage.success(t('BOM 模板已保存'))
  } catch (error) {
    ElMessage.error(message(error, '保存 BOM 模板失败'))
  } finally {
    saving.value = false
  }
}

watch(productId, () => {
  opened.value = false
  void loadConfiguration()
})
onMounted(() => void searchProducts())
</script>

<template>
  <section class="bom-templates">
    <header class="template-toolbar">
      <div class="template-product">
        <label for="bom-template-product">{{ t('所属产品') }}</label>
        <el-select id="bom-template-product" v-model="productId" remote filterable clearable
          :remote-method="searchProducts" :loading="productsLoading" :disabled="saving" :placeholder="t('选择产品')">
          <el-option v-for="product in products" :key="product.id" :label="productLabel(product)" :value="product.id" />
        </el-select>
      </div>
      <div class="template-actions">
        <MesBomBatchSync :disabled="saving" @changed="loadConfiguration" />
        <el-button :icon="Refresh" circle :aria-label="t('刷新')" :disabled="!productId || saving || loading" @click="loadConfiguration" />
        <el-button type="primary" :icon="Plus" :disabled="!catalog?.sources.length || saving" @click="open()">
          {{ t('新增模板') }}
        </el-button>
      </div>
    </header>

    <el-alert v-if="error" :title="error" type="error" :closable="false" show-icon />
    <el-table v-else v-loading="loading" :data="catalog?.templates || []" row-key="templateId"
      :empty-text="productId ? t('暂无 BOM 模板') : t('请选择产品')">
      <el-table-column prop="templateName" :label="t('模板名称')" min-width="160" />
      <el-table-column :label="t('来源 BOM')" min-width="235" show-overflow-tooltip>
        <template #default="{ row }">{{ row.bomName }} · {{ row.versionNo }}</template>
      </el-table-column>
      <el-table-column :label="t('适用颜色')" min-width="130" show-overflow-tooltip>
        <template #default="{ row }">{{ sources.get(row.sourceBomId)?.colors || '—' }}</template>
      </el-table-column>
      <el-table-column :label="t('状态')" width="105">
        <template #default="{ row }">
          <el-tag v-if="!row.enabled" type="info">{{ t('停用') }}</el-tag>
          <el-tag v-else-if="sources.has(row.sourceBomId)" type="success">{{ t('启用') }}</el-tag>
          <el-tag v-else type="warning">{{ t('来源不可用') }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column :label="t('操作')" width="80" align="right">
        <template #default="{ row }">
          <el-button link type="primary" :disabled="saving" @click="open(row)">{{ t('编辑') }}</el-button>
        </template>
      </el-table-column>
    </el-table>

    <el-dialog v-model="opened" append-to-body align-center destroy-on-close
      :title="form.templateId ? t('编辑 BOM 模板') : t('新增 BOM 模板')" width="min(540px, calc(100vw - 32px))"
      :close-on-click-modal="false" :close-on-press-escape="!saving" :show-close="!saving">
      <el-form label-position="top" :disabled="saving" @submit.prevent="save">
        <el-form-item :label="t('模板名称')" required>
          <el-input v-model="form.templateName" maxlength="120" />
        </el-form-item>
        <el-form-item :label="t('来源 BOM')" required>
          <el-select v-model="form.sourceBomId" filterable :placeholder="t('选择已有 BOM')">
            <el-option v-if="priorSource && !sources.has(priorSource.sourceBomId)" disabled
              :label="priorSource.bomName + ' · ' + priorSource.versionNo" :value="priorSource.sourceBomId" />
            <el-option v-for="source in catalog?.sources" :key="source.bomId" :label="bomLabel(source)" :value="source.bomId" />
          </el-select>
        </el-form-item>
        <el-form-item :label="t('启用')"><el-switch v-model="form.enabled" /></el-form-item>
      </el-form>
      <template #footer>
        <el-button :disabled="saving" @click="opened = false">{{ t('取消') }}</el-button>
        <el-button type="primary" :loading="saving" :disabled="!form.sourceBomId || !form.templateName.trim()"
          @click="save">{{ t('保存') }}</el-button>
      </template>
    </el-dialog>
  </section>
</template>

<style scoped>
.bom-templates { display: grid; gap: 12px; min-width: 0; }
.template-toolbar { display: flex; justify-content: space-between; align-items: end; flex-wrap: wrap; gap: 12px; }
.template-product { display: grid; gap: 4px; width: min(380px, 100%); }
.template-product label { color: var(--el-text-color-secondary); font-size: 12px; }
.template-actions { display: flex; gap: 8px; }
.template-actions .el-button { margin: 0; }
.el-form .el-select { width: 100%; }
</style>
