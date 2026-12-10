<script setup lang="ts">
import { Refresh } from '@element-plus/icons-vue'
import { computed, onMounted, ref } from 'vue'
import { getMasterDataStatus, refreshAllMesBoms, type MesBomProductResult } from '@/api/modules/masterData'
import { t } from '@/locales'
import { useUserStore } from '@/stores/user'

const props = withDefaults(defineProps<{ enabled?: boolean; disabled?: boolean }>(), { enabled: undefined })
const emit = defineEmits<{ changed: [] }>()
const user = useUserStore()
const configured = ref(false)
const visible = computed(() => user.canSyncMesBoms && (props.enabled ?? configured.value))
const opened = ref(false)
const busy = ref(false)
const error = ref('')
const rows = ref<MesBomProductResult[]>([])

onMounted(async () => {
  if (props.enabled != null || !user.canSyncMesBoms) return
  try { configured.value = (await getMasterDataStatus()).mesBomRefreshEnabled === true }
  catch { /* Older installations can still use local BOM templates. */ }
})

async function synchronize() {
  if (!visible.value || props.disabled || busy.value) return
  opened.value = true
  busy.value = true
  error.value = ''
  rows.value = []
  try {
    rows.value = await refreshAllMesBoms()
    if (rows.value.some(row => row.result && (row.result.sourceVersions || row.result.retiredSources))) emit('changed')
  } catch (cause) {
    error.value = cause instanceof Error ? cause.message : t('MES BOM 同步失败，请重试')
  } finally {
    busy.value = false
  }
}

function status(row: MesBomProductResult) {
  if (!row.result) return t(row.error || 'MES BOM 同步失败，请重试')
  const { newVersions, retiredSources, sourceVersions, candidateBoms, newCandidateBoms, newCandidateRoutes, missingRoutes } = row.result
  const changes = []
  if (newVersions) changes.push(t('新增 {n} 个版本', { n: newVersions }))
  if (retiredSources) changes.push(t('停用 {n} 个来源', { n: retiredSources }))
  if (newCandidateRoutes) changes.push(t('新增 {n} 个工艺候选', { n: newCandidateRoutes }))
  if (newCandidateBoms) changes.push(t('新增 {n} 个 BOM 候选', { n: newCandidateBoms }))
  else if (candidateBoms) changes.push(t('{n} 份 BOM 候选已同步', { n: candidateBoms }))
  if (missingRoutes?.length) changes.push(t('{n} 份缺少适用路线', { n: missingRoutes.length }))
  return changes.join(' · ') || (sourceVersions ? t('已是最新') : t('MES 暂无 BOM'))
}
</script>

<template>
  <el-button v-if="visible" :icon="Refresh" :disabled="disabled" :loading="busy" @click="synchronize">
    {{ t('同步全部 MES BOM') }}
  </el-button>
  <el-dialog v-model="opened" :title="t('MES BOM 同步结果')" append-to-body align-center destroy-on-close
    width="min(660px, calc(100vw - 32px))" :show-close="!busy" :close-on-press-escape="!busy" :close-on-click-modal="!busy">
    <el-alert v-if="error" type="error" :title="error" show-icon :closable="false"/>
    <el-table v-else v-loading="busy" :data="rows" row-key="productId" max-height="55vh" :aria-busy="busy"
      :empty-text="busy ? t('正在同步') : t('暂无可同步的产品')">
      <el-table-column prop="productName" :label="t('产品')" min-width="110"/>
      <el-table-column prop="seriesCode" :label="t('产品编码')" min-width="100"/>
      <el-table-column :label="t('同步结果')" min-width="180">
        <template #default="{ row }"><span :class="{ failed: row.error }">{{ status(row) }}</span></template>
      </el-table-column>
    </el-table>
  </el-dialog>
</template>

<style scoped>
.failed { color: var(--el-color-danger); }
</style>
