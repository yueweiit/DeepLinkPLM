<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import type { SampleBatch, SampleIdentity } from '@/types/sampleManagement'
import { createBatchInspection } from '@/api/modules/partnerOperations'
import { querySampleIdentities } from '@/api/modules/sampleManagement'
import { t as uiText } from '@/locales'
import { newRequestId } from '@/api/modules/partner'
import { partnerError } from '@/utils/partnerError'

const props = defineProps<{ samples: SampleIdentity[] }>()
const emit = defineEmits<{ close: []; saved: [number] }>()
const factory = ref('')
const name = ref('')
const busy = ref(false)
const loading = ref(true)
const error = ref('')
const candidates = ref<{ identity: SampleIdentity; batch: SampleBatch }[]>([])
const selectedBatchIds = ref<number[]>([])

const selected = computed(() => candidates.value.filter(row => selectedBatchIds.value.includes(row.batch.id)))
const duplicateIdentity = computed(() => {
  const ids = selected.value.map(row => row.identity.sampleIdentityId)
  return new Set(ids).size !== ids.length
})
const canSave = computed(() => !loading.value && !busy.value && selected.value.length >= 2 && !duplicateIdentity.value)

onMounted(async () => {
  try {
    const ids = [...new Set(props.samples.map(sample => sample.sampleIdentityId || sample.id).filter(id => id > 0))]
    const result = await querySampleIdentities({ ids, details: true })
    candidates.value = result.content.flatMap(identity =>
      (identity.batches || [])
        .filter(batch => batch.receiptStatus !== 'voided' && Number(batch.effectiveReceivedQty ?? batch.receivedQty ?? 0) > 0)
        .map(batch => ({ identity, batch })),
    )
    const missing = result.content.filter(identity => !candidates.value.some(row => row.identity.sampleIdentityId === identity.sampleIdentityId))
    if (missing.length) error.value = `以下样品没有有效的实际收样批次：${missing.map(row => row.sampleCode || row.code).join('、')}`
    const byIdentity = new Map<number, { identity: SampleIdentity; batch: SampleBatch }[]>()
    for (const row of candidates.value) byIdentity.set(row.identity.sampleIdentityId, [...(byIdentity.get(row.identity.sampleIdentityId) || []), row])
    selectedBatchIds.value = [...byIdentity.values()].filter(rows => rows.length === 1).map(rows => rows[0]!.batch.id)
  } catch (cause) {
    error.value = partnerError(cause)
  } finally {
    loading.value = false
  }
})

async function save() {
  if (!canSave.value) return
  busy.value = true
  error.value = ''
  try {
    const result = await createBatchInspection({
      requestId: newRequestId(),
      sampleIds: selectedBatchIds.value,
      name: name.value.trim(),
      factory: factory.value.trim(),
    })
    ElMessage.success(uiText('已建立一条多颜色检验草稿，请继续填写检查内容并签字'))
    emit('saved', Number(result.id))
  } catch (cause) {
    error.value = partnerError(cause)
  } finally {
    busy.value = false
  }
}
</script>

<template>
  <el-dialog :model-value="true" :title="uiText('批量发起多颜色检验')" width="min(760px,96vw)" append-to-body :close-on-click-modal="false" @close="emit('close')">
    <p>{{ uiText('请选择每个颜色对应的真实收样批次。多个批次属于同一种样品时，请先明确选择一个，系统不会自动猜测。') }}</p>
    <el-alert v-if="error" :title="error" type="error" :closable="false" />
    <el-skeleton v-if="loading" :rows="4" animated />
    <el-checkbox-group v-else v-model="selectedBatchIds" class="batch-inspection-samples">
      <el-checkbox v-for="row in candidates" :key="row.batch.id" :value="row.batch.id">
        {{ row.identity.sampleCode || row.identity.code }} · {{ row.identity.phoneName || row.identity.specName }} · {{ row.identity.colorName || uiText('颜色待核对') }} · {{ row.batch.code }} · {{ uiText('实收 {qty} 件', { qty: Number(row.batch.effectiveReceivedQty ?? row.batch.receivedQty ?? 0) }) }}
      </el-checkbox>
    </el-checkbox-group>
    <el-alert v-if="duplicateIdentity" :title="uiText('同一种样品有多个批次被选择，请每种样品只选择一个实际收样批次')" type="warning" :closable="false" />
    <el-form label-position="top" :disabled="busy || loading">
      <el-form-item :label="uiText('工厂')"><el-input v-model="factory" /></el-form-item>
      <el-form-item :label="uiText('检验名称（选填）')"><el-input v-model="name" :placeholder="uiText('默认按目录款式生成')" /></el-form-item>
    </el-form>
    <template #footer>
      <el-button :disabled="busy" @click="emit('close')">{{ uiText('取消') }}</el-button>
      <el-button type="primary" :loading="busy" :disabled="!canSave" @click="save">{{ uiText('建立检验草稿') }}</el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.batch-inspection-samples{display:flex;flex-direction:column;gap:8px;margin:12px 0}.batch-inspection-samples :deep(.el-checkbox){height:auto;white-space:normal;line-height:1.5}.batch-inspection-samples :deep(.el-checkbox__label){white-space:normal;overflow-wrap:anywhere}
</style>
