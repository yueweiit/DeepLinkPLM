<script setup lang="ts">
import { reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { WorkspaceDialog as ElDialog } from '@/layout/workspaceOverlay'
import { t as uiText } from '@/locales'
import { confirmProcessOperationMaster, createProcessOperationMaster, getProcessOperationMasters, type ProcessOperationMasterSavePayload, type ProcessOperationMasterVO } from '@/api/modules/process'

const open = defineModel<boolean>({ required: true })
const emit = defineEmits<{ confirmed: [master: ProcessOperationMasterVO] }>()
const busy = ref(false)
const createdId = ref<number>()
const matchingMaster = ref<ProcessOperationMasterVO>()
function beforeClose(done: () => void) { if (!busy.value) done() }
const emptyForm = (): ProcessOperationMasterSavePayload => ({
  processCode: '',
  processName: '',
  processCategory: '',
  operationType: '加工',
  operationCraftCode: '',
  defaultStandardTimeMins: 0,
  defaultQualityRequirement: '',
  defaultProcessParamJson: '{}',
  needWorkstation: false,
  workstationType: '',
  remark: ''
})

const operationMasterForm = reactive(emptyForm())

watch(open, visible => {
  if (visible) {
    Object.assign(operationMasterForm, emptyForm())
    matchingMaster.value = undefined
    createdId.value = undefined
  }
})
function validateOperationMasterForm() {
  if (!operationMasterForm.processCode.trim() || !operationMasterForm.processName.trim()) return '请填写工序编码和工序名称'
  if (!operationMasterForm.processCategory.trim() || !operationMasterForm.operationType.trim()) return '请填写工序分类和工序类型'
  if (operationMasterForm.defaultStandardTimeMins != null && operationMasterForm.defaultStandardTimeMins < 0) return '默认工时不能小于 0'
  try {
    const parsed = JSON.parse(operationMasterForm.defaultProcessParamJson || '{}')
    if (!parsed || Array.isArray(parsed) || typeof parsed !== 'object') return '默认参数必须是 JSON 对象'
  } catch {
    return '默认参数 JSON 格式不正确'
  }
  return ''
}

async function saveOperationMaster() {
  if (busy.value) return
  const error = validateOperationMasterForm()
  if (error) { ElMessage.warning(uiText(error)); return }
  busy.value = true
  try {
    if (!createdId.value) {
      const created = await createProcessOperationMaster({
        ...operationMasterForm,
        confirmOnCreate: true,
        processCode: operationMasterForm.processCode.trim(),
        processName: operationMasterForm.processName.trim(),
        processCategory: operationMasterForm.processCategory.trim(),
        operationType: operationMasterForm.operationType.trim(),
        operationCraftCode: operationMasterForm.operationCraftCode?.trim().toUpperCase() || null,
        defaultQualityRequirement: operationMasterForm.defaultQualityRequirement?.trim() || null,
        defaultProcessParamJson: operationMasterForm.defaultProcessParamJson?.trim() || '{}',
        workstationType: operationMasterForm.workstationType?.trim() || null,
        remark: operationMasterForm.remark?.trim() || null
      })
      if (created.status === 'confirmed') { finish(created); return }
      createdId.value = created.processId
    }
    const confirmed = await confirmProcessOperationMaster(createdId.value)
    finish(confirmed)
  } catch (cause) {
    ElMessage.error(cause instanceof Error ? cause.message : uiText('保存失败'))
    if (!createdId.value) {
      const code = operationMasterForm.processCode.trim().replace(/[^A-Za-z0-9_-]/g, '-').replace(/-{2,}/g, '-').toUpperCase()
      const matches = await getProcessOperationMasters({ keyword: code }, true).catch(() => [])
      matchingMaster.value = matches.find(m => m.processCode === code && ['confirmed','locked'].includes(m.status))
    }
  } finally { busy.value = false }
}
function finish(master: ProcessOperationMasterVO) {
  emit('confirmed', master)
  open.value = false
}
watch(() => operationMasterForm.processCode, () => { matchingMaster.value = undefined })
</script>
<template>
    <el-dialog v-model="open" :close-on-click-modal="false" :before-close="beforeClose" :title='uiText("新增工序")' width="min(720px, 94vw)" append-to-body>
      <el-form :disabled="busy || !!createdId" @submit.prevent label-position="top" class="operation-master-form">
        <el-form-item :label='uiText("工序编码")' required>
          <el-input v-model="operationMasterForm.processCode" maxlength="80" :placeholder='uiText("例如 PROC_LAMINATION")' />
        </el-form-item>
        <el-form-item :label='uiText("工序名称")' required>
          <el-input v-model="operationMasterForm.processName" maxlength="100" :placeholder='uiText("例如 压合")' />
        </el-form-item>
        <el-form-item :label='uiText("工序分类")' required>
          <el-select v-model="operationMasterForm.processCategory" filterable allow-create default-first-option :placeholder='uiText("选择或输入分类")'>
            <el-option :label='uiText("成型")' value="成型" />
            <el-option :label='uiText("后处理")' value="后处理" />
            <el-option :label='uiText("表面处理")' value="表面处理" />
            <el-option :label='uiText("组装")' value="组装" />
            <el-option :label='uiText("包装")' value="包装" />
            <el-option :label='uiText("质检")' value="质检" />
          </el-select>
        </el-form-item>
        <el-form-item :label='uiText("工序类型")' required>
          <el-select v-model="operationMasterForm.operationType">
            <el-option :label='uiText("加工")' value="加工" />
            <el-option :label='uiText("检验")' value="检验" />
            <el-option :label='uiText("包装")' value="包装" />
            <el-option :label='uiText("外协")' value="外协" />
          </el-select>
        </el-form-item>
        <details class="advanced"><summary>{{ uiText("更多设置") }}</summary><div class="extra">
        <el-form-item :label='uiText("工艺编码")'>
          <el-input v-model="operationMasterForm.operationCraftCode" maxlength="20" :placeholder='uiText("如 10 / 20 / 30")' />
        </el-form-item>
        <el-form-item :label='uiText("默认工时")'>
          <el-input-number v-model="operationMasterForm.defaultStandardTimeMins" :min="0" :precision="2" controls-position="right" />
        </el-form-item>
        <el-form-item :label='uiText("需要工位")'>
          <el-switch v-model="operationMasterForm.needWorkstation" />
        </el-form-item>
        <el-form-item :label='uiText("工位类型")'>
          <el-input v-model="operationMasterForm.workstationType" maxlength="80" :placeholder='uiText("例如 注塑机 / 组装工位")' />
        </el-form-item>
        <el-form-item :label='uiText("质量要求")' class="operation-master-form__wide">
          <el-input v-model="operationMasterForm.defaultQualityRequirement" maxlength="500" type="textarea" :rows="2" />
        </el-form-item>
        <el-form-item :label='uiText("默认参数")' class="operation-master-form__wide">
          <el-input v-model="operationMasterForm.defaultProcessParamJson" type="textarea" :rows="3" :placeholder='uiText("例如 {\"temperature\":\"按工艺卡\"}")' />
        </el-form-item>
        <el-form-item :label='uiText("备注")' class="operation-master-form__wide">
          <el-input v-model="operationMasterForm.remark" maxlength="500" />
        </el-form-item>
        </div></details>
      </el-form>
      <el-button v-if="matchingMaster" link type="primary" @click="finish(matchingMaster)">
        {{ uiText('使用已有工序') }} · {{ matchingMaster.processName }} ({{ matchingMaster.processCode }})
      </el-button>
      <template #footer>
        <el-button :disabled="busy" @click="open = false">{{ uiText("取消") }}</el-button>
        <el-button type="primary" :loading="busy" @click="saveOperationMaster">{{ uiText("保存并确认") }}</el-button>
      </template>
    </el-dialog>

</template>
<style scoped>
.operation-master-form,.extra{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:0 16px}
.advanced,.operation-master-form__wide{grid-column:1/-1}
summary{cursor:pointer;color:var(--el-text-color-secondary);width:fit-content;padding:5px 0}
.extra{margin-top:10px}
@media(max-width:600px){.operation-master-form,.extra{grid-template-columns:1fr}}
</style>
