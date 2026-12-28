<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { listPartnerCatalogTemplates, savePartnerCatalogTemplate, type PlmPartnerCatalogTemplate } from '@/api/modules/partnerOperations'
import { partnerError } from '@/utils/partnerError'

const rows = ref<PlmPartnerCatalogTemplate[]>([])
const loading = ref(false)
const saving = ref(false)
const error = ref('')
const open = ref(false)
const defaultCodingRule = { separator:'', parts:[
  { source:'SUPPLIER_CODE', pattern:'[A-Z0-9_-]{1,32}' },
  { source:'STYLE_NUMBER', pattern:'[0-9]{3}', length:3 },
  { source:'PHONE_MODEL_CODE', pattern:'[0-9]{4}', length:4 },
  { source:'COLOR_CODE', pattern:'[0-9]{2}', length:2 },
] }
const form = reactive({ id:'', supplierCode:'', revision:1, name:'', nameEn:'', nameEs:'', active:true, definition:'{\n  "fields": []\n}', codingRule:JSON.stringify(defaultCodingRule,null,2), sales:'{\n  "orderModes": ["NO_PRINT"]\n}' })

function reset(row?: PlmPartnerCatalogTemplate) {
  form.id = row?.id || ''
  form.supplierCode = row?.supplierCode || ''
  form.revision = row?.revision || 1
  form.name = row?.name || ''
  form.nameEn = row?.nameEn || ''
  form.nameEs = row?.nameEs || ''
  form.active = row?.active !== false
  form.definition = JSON.stringify(row?.definition || { fields: [] }, null, 2)
  form.codingRule = JSON.stringify(row?.codingRule || defaultCodingRule, null, 2)
  form.sales = JSON.stringify(row?.sales || { orderModes: ['NO_PRINT'] }, null, 2)
  open.value = true
}

async function refresh() {
  loading.value = true; error.value = ''
  try { rows.value = await listPartnerCatalogTemplates() } catch (cause) { error.value = partnerError(cause) } finally { loading.value = false }
}

function object(text: string, label: string) {
  let value: unknown
  try { value = JSON.parse(text) } catch { throw new Error(`${label} JSON 格式无效`) }
  if (!value || typeof value !== 'object' || Array.isArray(value)) throw new Error(`${label} 必须是 JSON 对象`)
  return value
}

async function save() {
  error.value = ''
  if (!form.id.trim() || !form.supplierCode.trim() || !form.name.trim()) { error.value = '请填写模板编号、供应商简码和中文名称'; return }
  try {
    saving.value = true
    await savePartnerCatalogTemplate({ id:form.id.trim(), supplierCode:form.supplierCode.trim(), revision:form.revision, name:form.name.trim(), nameEn:form.nameEn.trim(), nameEs:form.nameEs.trim(), active:form.active, definition:object(form.definition,'字段定义'), codingRule:object(form.codingRule,'编码规则'), sales:object(form.sales,'销售配置') })
    ElMessage.success('PLM 合作规格模板已保存')
    open.value = false
    await refresh()
  } catch (cause) { error.value = partnerError(cause) } finally { saving.value = false }
}

onMounted(refresh)
</script>

<template>
  <main class="template-page">
    <header class="page-header"><div><h2>PLM 合作规格模板</h2><p>由 PLM 维护合作产品的字段、三语选项、分组、颜色色板和货号规则。保存新版本后，新的上架任务会冻结该版本。</p></div><div class="actions"><el-button @click="refresh">刷新</el-button><el-button type="primary" @click="reset()">新建模板</el-button></div></header>
    <el-alert v-if="error" :title="error" type="error" :closable="false" class="message" />
    <el-table v-loading="loading" :data="rows" row-key="id" border>
      <el-table-column prop="supplierCode" label="供应商" width="140" />
      <el-table-column prop="id" label="模板编号" min-width="160" />
      <el-table-column prop="name" label="中文名称" min-width="180" />
      <el-table-column prop="revision" label="版本" width="80" />
      <el-table-column prop="active" label="状态" width="90"><template #default="scope"><el-tag :type="scope.row.active ? 'success' : 'info'">{{scope.row.active ? '启用' : '停用'}}</el-tag></template></el-table-column>
      <el-table-column label="操作" width="100"><template #default="scope"><el-button link type="primary" @click="reset(scope.row)">编辑</el-button></template></el-table-column>
    </el-table>
    <el-drawer v-model="open" title="PLM 合作规格模板" size="min(760px, 96vw)">
      <el-form label-position="top" :disabled="saving">
        <div class="grid"><el-form-item label="模板编号 *"><el-input v-model="form.id" maxlength="64" /></el-form-item><el-form-item label="供应商简码 *"><el-input v-model="form.supplierCode" maxlength="64" /></el-form-item><el-form-item label="版本 *"><el-input-number v-model="form.revision" :min="1" :controls="false" /></el-form-item></div>
        <div class="grid"><el-form-item label="中文名称 *"><el-input v-model="form.name" maxlength="255" /></el-form-item><el-form-item label="English name"><el-input v-model="form.nameEn" maxlength="255" /></el-form-item><el-form-item label="Nombre en español"><el-input v-model="form.nameEs" maxlength="255" /></el-form-item></div>
        <el-form-item label="字段定义 JSON *"><el-input v-model="form.definition" type="textarea" :autosize="{minRows:10,maxRows:22}" spellcheck="false" /></el-form-item>
        <p class="hint">按供应商实际规格配置一个或多个字段，品牌、型号、颜色角色都可省略；其他层级使用 OTHER。品牌和型号可启用分组，颜色选择字段可启用色板。每个字段使用稳定 id、三语 name、type、required、groupable、displayAsSwatch、role 和 options。options 使用 id、code、name、nameEn、nameEs；颜色选项可在 values.swatchColor 填十六进制颜色，例如 #202124，供 CRM 色板显示。</p>
        <el-form-item label="编码规则 JSON *"><el-input v-model="form.codingRule" type="textarea" :autosize="{minRows:7,maxRows:16}" spellcheck="false" /></el-form-item>
        <p class="hint">新模板默认按供应商简码、供应商内三位款式序号、四位手机型号码和两位颜色码生成货号。COLOR_CODE 按供应商颜色编码来源读取标准颜色码或供应商私有码。parts 可按需要调整顺序或其他编码段。</p>
        <el-form-item label="销售与下单配置 JSON *"><el-input v-model="form.sales" type="textarea" :autosize="{minRows:4,maxRows:10}" spellcheck="false" /></el-form-item>
        <el-checkbox v-model="form.active">启用本版本</el-checkbox>
      </el-form>
      <template #footer><el-button :disabled="saving" @click="open=false">取消</el-button><el-button type="primary" :loading="saving" @click="save">保存版本</el-button></template>
    </el-drawer>
  </main>
</template>

<style scoped>
.template-page{padding:20px;min-width:0}.page-header{display:flex;justify-content:space-between;gap:16px;align-items:flex-start;margin-bottom:16px}.page-header h2{margin:0 0 8px}.page-header p,.hint{color:var(--el-text-color-secondary);font-size:13px;margin:0;line-height:1.6}.actions{display:flex;gap:8px;flex:none}.message{margin-bottom:12px}.grid{display:grid;grid-template-columns:repeat(3,minmax(0,1fr));gap:0 12px}
@media (max-width:700px){.page-header{display:block}.actions{margin-top:12px}.grid{grid-template-columns:1fr}}
</style>
