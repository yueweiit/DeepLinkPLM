<script setup lang="ts">
import { computed, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { newRequestId } from '@/api/modules/partner'
import { supplementCatalogListingModelCandidates, supplementCatalogListingModels, supplementCatalogListingPairOptions } from '@/api/modules/partnerOperations'
import { partnerError } from '@/utils/partnerError'
import type { CatalogListingPair, ListedCatalogRow } from '@/types/partnerLifecycle'

const props = defineProps<{ row: ListedCatalogRow }>()
const emit = defineEmits<{ close: []; saved: [row: ListedCatalogRow] }>()
const keyword = ref('')
const candidates = ref<Record<string, unknown>[]>([])
const selected = ref<number[]>([])
const pairs = ref<CatalogListingPair[]>([])
const loading = ref(false)
const pairLoading = ref(false)
const saving = ref(false)
const error = ref('')
const canSave = computed(() => selected.value.length > 0 && pairs.value.some(pair => pair.eligible) && !saving.value)

async function search() {
  loading.value = true
  error.value = ''
  try {
    const result = await supplementCatalogListingModelCandidates(props.row.listingId!, keyword.value.trim())
    const merged = new Map<string, Record<string, unknown>>()
    for (const model of [...candidates.value, ...result.records]) {
      const id = String(model.phoneModelId ?? '')
      if (id) merged.set(id, model)
    }
    candidates.value = [...merged.values()]
  } catch (e) {
    error.value = partnerError(e)
  } finally {
    loading.value = false
  }
}

async function loadPairs() {
  if (!selected.value.length) {
    pairs.value = []
    return
  }
  pairLoading.value = true
  error.value = ''
  try {
    const result = await supplementCatalogListingPairOptions(props.row.listingId!, selected.value)
    pairs.value = result.pairs
  } catch (e) {
    error.value = partnerError(e)
    pairs.value = []
  } finally {
    pairLoading.value = false
  }
}

async function save() {
  if (!canSave.value) return
  saving.value = true
  error.value = ''
  try {
    const result = await supplementCatalogListingModels(props.row.listingId!, selected.value, newRequestId())
    if (result.blockedPairs?.length) ElMessage.warning(`已加入可用规格，${result.blockedPairs.length} 个颜色因质检依据不足未加入`)
    else ElMessage.success('型号已加入 PLM，稍后可推送新增 SKU 到 CRM')
    emit('saved', props.row)
    emit('close')
  } catch (e) {
    error.value = partnerError(e)
  } finally {
    saving.value = false
  }
}

void search()
</script>

<template>
  <el-dialog :model-value="true" title="补充型号" width="min(620px, 94vw)" append-to-body :close-on-click-modal="false" @close="!saving && emit('close')">
    <el-alert v-if="error" :title="error" type="error" :closable="false" />
    <p class="listing-note">原商品颜色会自动复制到新增型号，质检依据沿用已签字的样品型号。</p>
    <div class="supplement-search">
      <el-input v-model="keyword" placeholder="搜索品牌、手机型号或四位编码" @keyup.enter="search" />
      <el-button :loading="loading" @click="search">查询</el-button>
    </div>
    <el-checkbox-group v-model="selected" class="supplement-models" @change="loadPairs">
      <el-checkbox v-for="model in candidates" :key="String(model.phoneModelId)" :value="Number(model.phoneModelId)">
        {{ [model.brandName, model.modelName, model.phoneModelCode].filter(Boolean).join(' · ') }}
      </el-checkbox>
    </el-checkbox-group>
    <div v-if="selected.length" v-loading="pairLoading" class="supplement-pairs">
      <strong>颜色与质检依据</strong>
      <div v-for="pair in pairs" :key="`${pair.phoneModelId}:${pair.colorId}`" class="supplement-pair">
        <span>{{ pair.specName }}</span>
        <el-tag :type="pair.eligible ? 'success' : 'warning'">{{ pair.eligible ? '可复用已签字依据' : pair.reason || '缺少质检依据' }}</el-tag>
      </div>
    </div>
    <el-empty v-if="!loading && !candidates.length" description="没有可选型号" />
    <template #footer>
      <el-button :disabled="saving" @click="emit('close')">取消</el-button>
      <el-button type="primary" :loading="saving" :disabled="!canSave" @click="save">加入 PLM</el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.listing-note{font-size:12px;color:var(--el-text-color-secondary);line-height:1.6}.supplement-search{display:flex;gap:8px;margin:12px 0}.supplement-search .el-input{flex:1}.supplement-models{display:flex;flex-direction:column;gap:8px;max-height:360px;overflow:auto}.supplement-models :deep(.el-checkbox){height:auto;margin:0}.supplement-models :deep(.el-checkbox__label){white-space:normal;overflow-wrap:anywhere}
.supplement-pairs{margin-top:14px;padding:10px;border:1px solid var(--el-border-color-lighter);border-radius:6px}.supplement-pairs>strong{display:block;margin-bottom:8px}.supplement-pair{display:flex;align-items:flex-start;justify-content:space-between;gap:8px;padding:5px 0;border-top:1px solid var(--el-border-color-lighter)}.supplement-pair:first-of-type{border-top:0}.supplement-pair>span{min-width:0;overflow-wrap:anywhere}.supplement-pair :deep(.el-tag){white-space:normal;height:auto;line-height:1.4;text-align:right}
</style>
