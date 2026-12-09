<script setup lang="ts">
import { Plus, Refresh, Search } from '@element-plus/icons-vue'
import { ElMessage } from 'element-plus'
import { computed, defineAsyncComponent, onActivated, onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'

import {
  getBomTemplateDirectory, getBomTemplateMaterials, setDefaultBomTemplate,
  type ProductTemplateRow, type ProductTemplateMaterials,
  getProductBomTemplateConfiguration,
  saveProductBomTemplateConfiguration,
  type ProductBomTemplateConfiguration,
  type ProductBomTemplateEntry
} from '@/api/modules/product'
import { decimalLabel, materialLabel, groupProductTemplates } from './catalogPresentation'
import { useUserStore } from '@/stores/user'
import { t } from '@/locales'
import MesBomBatchSync from './components/MesBomBatchSync.vue'
const ProjectBomPanel = defineAsyncComponent(() => import('@/views/project/components/ProjectBomPanel.vue'))
const ProjectProcessRoutePanel = defineAsyncComponent(() => import('@/views/project/components/ProjectProcessRoutePanel.vue'))

const productId = ref<number>()
const products = ref<ProductTemplateRow[]>([])
const search = ref('')
const router = useRouter()
const pageQuery=()=>router?.currentRoute?.value.query || {}
const user = useUserStore()
const selected = computed(() => products.value.find(p => p.productId === productId.value))
const visibleProducts = computed(() => products.value.filter(p =>
  (p.productName + ' ' + p.productCode).toLocaleLowerCase().includes(search.value.trim().toLocaleLowerCase())))
const bomId = ref<number>()
const processId = ref<number>()
const materials = ref<ProductTemplateMaterials>()
const materialError = ref('')
const multipleRoutes = computed(() => new Set(materials.value?.items.map(row => row.routeId)).size > 1)
const materialKey = (row: ProductTemplateMaterials['items'][number]) => row.routeId + '-' + row.itemId
const loadingMaterials = ref(false)
const directoryError = ref('')
let materialsRequest = 0
const catalog = ref<ProductBomTemplateConfiguration>()
const productsLoading = ref(false)
const loading = ref(false)
const saving = ref(false)
const error = ref('')
const opened = ref(false)
const maintain = ref(false)
const maintenanceTab = ref('bom')
const form = reactive({
  templateId: undefined as number | undefined,
  sourceBomId: undefined as number | undefined,
  templateName: '',
  enabled: true,
  revision: undefined as number | undefined
})
const sources = computed(() => new Map(catalog.value?.sources.map(source => [source.bomId, source])))
const configuredColors = computed(() => {
  const colors = new Map<number, Set<string>>()
  for (const source of catalog.value?.sources || []) {
    const all = colors.get(source.bomId) || new Set<string>()
    source.colors?.split(' / ').forEach(color => all.add(color))
    colors.set(source.bomId, all)
  }
  return colors
})
const priorSource = computed(() => catalog.value?.templates.find(entry => entry.templateId === form.templateId))
let searchRequest = 0
let configurationRequest = 0

function message(error: unknown, fallback: string) {
  return error instanceof Error ? error.message : t(fallback)
}

const groups = computed(() => groupProductTemplates(catalog.value?.sources || []))
const variants = computed(() => groups.value.find(group => group.processId === processId.value)?.options || [])
const chosen = computed(() => variants.value.find(row => row.bomId === bomId.value))
const canReference = computed(() => !!chosen.value && (chosen.value.engineering && !catalog.value?.templates.some(row=>row.sourceBomId===bomId.value && !row.enabled) || !catalog.value?.templates.length ||
  catalog.value.templates.some(row => row.sourceBomId === bomId.value && row.enabled)))

async function loadDirectory() {
  const request = ++searchRequest
  directoryError.value = ''
  productsLoading.value = true
  try {
    const rows = await getBomTemplateDirectory()
    if (request !== searchRequest) return
    products.value = rows
    const query=pageQuery()
    const product = rows.find(p => p.productId === Number(query.product)) || rows.find(p => p.productId===productId.value) || rows[0]
    await selectProduct(product?.productId,Number(query.bom)||bomId.value,Number(query.process)||processId.value)
  } catch (cause) {
    if (request === searchRequest) directoryError.value = message(cause, '读取产品失败')
  } finally {
    if (request === searchRequest) productsLoading.value = false
  }
}

async function selectRecipe(value?: number) {
  const request = ++materialsRequest
  bomId.value = value
  materials.value = undefined
  materialError.value = ''
  loadingMaterials.value = false
  if (!productId.value || !value || !processId.value) return
  loadingMaterials.value = true
  try {
    const rows = await getBomTemplateMaterials(productId.value, value, processId.value)
    if (request === materialsRequest) materials.value = rows
  } catch (cause) {
    if (request === materialsRequest) materialError.value = message(cause, '读取 BOM 模板失败')
  } finally {
    if (request === materialsRequest) loadingMaterials.value = false
  }
}

function selectProcess(id: number) {
  processId.value = id
  return selectRecipe((variants.value.find(v => v.defaultForRoute) || variants.value[0])?.bomId)
}

async function selectProduct(id?: number, keepRecipe?: number, keepProcess?: number) {
  const request = ++configurationRequest
  productId.value = id
  opened.value = false
  catalog.value = undefined
  processId.value = undefined
  error.value = ''
  void selectRecipe()
  loading.value = !!id
  if (!id) return
  try {
    const config = await getProductBomTemplateConfiguration(id)
    if (request !== configurationRequest) return
    catalog.value = config
    const current = config.sources.find(s => s.defaultForProduct)
    const product = selected.value
    if (product) product.defaultBomId = current?.bomId ?? null
    const show = config.sources.find(s => s.bomId === keepRecipe && s.processId === keepProcess) ||
      current || config.sources[0]
    processId.value = show?.processId
    await selectRecipe(show?.bomId)
  } catch (cause) {
    if (request === configurationRequest) error.value = message(cause, '读取 BOM 模板失败')
  } finally {
    if (request === configurationRequest) loading.value = false
  }
}

async function pinRecipe() {
  const id = productId.value, recipe = bomId.value, process = processId.value
  if (!id || !recipe || !process || saving.value) return
  saving.value = true
  try {
    await setDefaultBomTemplate(id, recipe, process)
    await selectProduct(id, recipe, process)
    ElMessage.success(t('默认配方已保存'))
  } catch (cause) { ElMessage.error(message(cause, '保存 BOM 模板失败')) }
  finally { saving.value = false }
}

function useRecipe() {
  if (canReference.value && productId.value && bomId.value) {
    void router.push({path:'/products/create',query:{templateProduct:productId.value,templateBom:bomId.value,templateProcess:processId.value}})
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
    await selectProduct(id)
    ElMessage.success(t('BOM 模板已保存'))
  } catch (error) {
    ElMessage.error(message(error, '保存 BOM 模板失败'))
  } finally {
    saving.value = false
  }
}

function directoryUrl() {
  if(router?.currentRoute?.value.path==='/bom-templates' && productId.value) {
    void router.replace({path:'/bom-templates',query:{product:productId.value,process:processId.value,bom:bomId.value}})
  }
}
async function chooseProduct(id:number) {await selectProduct(id);directoryUrl()}
async function chooseProcess(id:number) {await selectProcess(id);directoryUrl()}
async function chooseRecipe(id:number) {await selectRecipe(id);directoryUrl()}
function author(document:string,source?:number) {
  if(productId.value) void router.push({name:'EngineeringRecipe',params:{productId:productId.value,document},
      query:{process:processId.value,source}})
}
let activatedOnce=false
onActivated(()=>{if(activatedOnce) void loadDirectory();activatedOnce=true})
onMounted(loadDirectory)
</script>

<template>
  <section class="bom-templates">
    <header class="template-toolbar">
      <h2>{{ t('BOM 模板') }}</h2>
      <div class="template-actions">
        <MesBomBatchSync :disabled="saving" @changed="loadDirectory" />
        <el-button :icon="Refresh" circle :aria-label="t('刷新')" :disabled="saving || productsLoading" @click="loadDirectory" />
      </div>
    </header>
    <el-alert v-if="directoryError" :title="directoryError" type="error" :closable="false" />
    <div v-else class="template-layout">
      <aside>
        <el-input v-model="search" clearable :prefix-icon="Search" :aria-label="t('搜索产品')" :placeholder="t('搜索产品')" />
        <nav :aria-label="t('所属产品')">
          <button v-for="p in visibleProducts" :key="p.productId" type="button" :disabled="saving"
            :aria-current="p.productId===productId ? 'true' : undefined" @click="chooseProduct(p.productId)">
            <span>{{ p.productName }}</span><small>{{ p.defaultBomId ? p.productCode : t('待补用料') }}</small>
          </button>
          <el-empty v-if="!productsLoading && !visibleProducts.length" :description="t('没有匹配的产品')" :image-size="48" />
        </nav>
      </aside>
      <section v-if="selected" class="recipe">
        <header class="template-toolbar">
          <h3>{{ selected.productName }}</h3>
          <div class="template-actions">
            <el-button :disabled="loading || saving" @click="author('new')">{{t('新建 BOM 模板')}}</el-button>
            <el-button v-if="processId && chosen" @click="author('color-'+processId+'-'+bomId,bomId)">{{t('新增颜色配方')}}</el-button>
          <el-button v-if="canReference && user.hasPermission('documents:write') && user.hasPermission('project:view')"
            type="primary" :disabled="loading || saving || !materials?.items.length" @click="useRecipe">{{ t('引用到新型号') }}</el-button></div>
        </header>
        <el-alert v-if="error" :title="error" type="error" :closable="false" />
        <template v-else-if="catalog?.sources.length">
          <div class="variants">
            <el-select :model-value="processId" :aria-label="t('工艺模板')" :placeholder="t('工艺模板')" :disabled="saving" @change="chooseProcess">
              <el-option v-for="group in groups" :key="group.processId" :value="group.processId" :label="group.label" />
            </el-select>
            <el-select :model-value="bomId" :aria-label="t('配方')" filterable :disabled="saving" :placeholder="t('选择已有 BOM')" @change="chooseRecipe">
              <el-option v-for="source in variants" :key="source.bomId" :value="source.bomId" :label="[source.colors,source.versionNo].filter(Boolean).join(' · ')" />
            </el-select>
            <el-tag v-if="chosen?.defaultForRoute" type="success" effect="plain">{{ t('默认配方') }}</el-tag>
            <el-button v-else-if="canReference" :disabled="saving" @click="pinRecipe">{{ t('设为默认') }}</el-button>
            <span v-if="materials?.outputQuantity">{{ t('基准产量') }} {{ decimalLabel(materials.outputQuantity) }}</span>
          </div>
          <el-alert v-if="materialError" :title="materialError" type="error" :closable="false" />
          <el-table v-else v-loading="loadingMaterials" :data="materials?.items || []" :row-key="materialKey" :empty-text="t('暂无用料')">
            <el-table-column v-if="multipleRoutes" :label="t('工艺路线')" min-width="160"><template #default="{row}">{{ materialLabel(row.routeName) }}</template></el-table-column>
            <el-table-column v-if="materials?.items.some(row => row.nodeName)" :label="t('投料节点')" min-width="110"><template #default="{row}">{{ row.nodeName && materialLabel(row.nodeName) }}</template></el-table-column>
            <el-table-column prop="code" :label="t('物料编码')" min-width="125" />
            <el-table-column :label="t('物料')" min-width="180"><template #default="{row}">{{ materialLabel(row.name) }}</template></el-table-column>
            <el-table-column :label="t('用量')" align="right" width="125"><template #default="{row}">{{ decimalLabel(row.quantity) }}</template></el-table-column>
            <el-table-column prop="unit" :label="t('单位')" width="80" />
          </el-table>
        </template>
        <el-empty v-else-if="!loading" :description="t('待补物料清单和用量')" :image-size="54">
          <el-button v-if="user.hasPermission('project:view')" @click="maintenanceTab='bom'; maintain=true">{{ t('维护产品 BOM') }}</el-button>
        </el-empty>
        <section v-if="catalog?.drafts?.length" class="settings">
          <h4>{{t('工程草稿')}}</h4>
          <el-button v-for="d in catalog.drafts" :key="d.bomId" @click="author(String(d.bomId))">{{d.name}} · {{d.color}}</el-button>
        </section>
        <details v-if="catalog?.sources.length || catalog?.templates.length" class="settings">
          <summary>{{ t('模板配置') }}</summary>
          <el-button :icon="Plus" :disabled="!catalog?.sources.length || saving" @click="open()">{{ t('新增模板') }}</el-button>
          <el-table v-if="catalog?.templates.length" :data="catalog.templates" row-key="templateId">
            <el-table-column prop="templateName" :label="t('模板名称')" min-width="160" />
            <el-table-column :label="t('来源 BOM')" min-width="235" show-overflow-tooltip>
              <template #default="{ row }">{{ row.bomName }} · {{ row.versionNo }}</template>
            </el-table-column>
            <el-table-column :label="t('适用颜色')" min-width="130" show-overflow-tooltip>
              <template #default="{ row }">{{ Array.from(configuredColors.get(row.sourceBomId) || []).join(' / ') || '—' }}</template>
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
        </details>
      </section>
    </div>

    <el-dialog v-model="maintain" :title="selected?.productName" align-center destroy-on-close append-to-body
      width="min(1160px, 96vw)" @closed="selectProduct(productId)">
      <el-tabs v-if="maintain && productId" v-model="maintenanceTab">
        <el-tab-pane :label="t('BOM 管理')" name="bom" lazy><ProjectBomPanel :project-id="productId" /></el-tab-pane>
        <el-tab-pane v-if="user.hasPermission('process:view')" :label="t('工艺路线')" name="process" lazy><ProjectProcessRoutePanel :project-id="productId" :product-name="selected?.productName" :product-code="selected?.productCode" product-type="product_line" /></el-tab-pane>
      </el-tabs>
    </el-dialog>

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
            <el-option v-for="source in Array.from(sources.values())" :key="source.bomId" :label="[source.name,source.versionNo,Array.from(configuredColors.get(source.bomId) || []).join(' / ')].filter(Boolean).join(' · ')" :value="source.bomId" />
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
.template-layout {display:grid;grid-template-columns:minmax(180px,25%) minmax(0,1fr);gap:14px;align-items:start}
.template-layout aside,.recipe {min-width:0;background:var(--el-bg-color);border:1px solid var(--el-border-color-light);border-radius:6px;padding:12px}
.template-layout nav {display:grid;margin-top:6px;max-height:68vh;overflow:auto}
.template-layout nav button {display:flex;align-items:center;justify-content:space-between;gap:8px;text-align:left;background:none;color:inherit;font:inherit;border:0;border-bottom:1px solid var(--el-border-color-lighter);padding:10px 6px;cursor:pointer}
.template-layout nav button[aria-current] {background:var(--el-color-primary-light-9);color:var(--el-color-primary)}
.template-layout small,.variants span {color:var(--el-text-color-secondary);font-size:12px}
.template-toolbar h2,.template-toolbar h3 {margin:0}
.variants,.settings {margin-top:12px}
.variants{display:flex;gap:8px;align-items:center;flex-wrap:wrap;margin-bottom:10px}
.variants .el-select{width:min(440px,100%)}
.settings summary{cursor:pointer;color:var(--el-text-color-secondary);margin-bottom:8px}
@media(max-width:760px){.template-layout{grid-template-columns:1fr}
.template-layout nav{max-height:180px}}
.template-actions { display: flex; gap: 8px; }
.template-actions .el-button { margin: 0; }
.el-form .el-select { width: 100%; }
</style>
