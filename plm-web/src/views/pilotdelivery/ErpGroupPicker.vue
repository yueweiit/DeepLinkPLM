<script setup lang="ts">
import { ref, watch } from 'vue'
import { t as uiText } from '@/locales'
import { erpGroups, type ErpGroup } from '@/api/modules/erpCatalogSync'

const props = defineProps<{ branch: boolean; hint?: string; disabled?: boolean }>()
const selected = defineModel<string>({ required: true })
const groups = ref<ErpGroup[]>([])
const keyword = ref('')
const nextPage = ref<number>()
const loading = ref(false)
const error = ref('')
let requestId = 0

async function load(value: string, page = 1) {
  const id = ++requestId
  keyword.value = value
  loading.value = true
  error.value = ''
  if (page === 1) {
    groups.value = []
    nextPage.value = undefined
  }
  try {
    const result = await erpGroups(value, props.branch, page)
    if (id !== requestId) return
    groups.value = Array.from(new Map([...groups.value, ...result.rows].map(group => [group.name, group])).values())
    nextPage.value = result.nextPage ?? undefined
  } catch (reason) {
    if (id === requestId) error.value = reason instanceof Error ? reason.message : uiText('读取 ERP 物料组失败')
  } finally {
    if (id === requestId) loading.value = false
  }
}

watch(() => props.branch, () => {
  ++requestId
  groups.value = []
  nextPage.value = undefined
  loading.value = false
  error.value = ''
})

function open(visible: boolean) {
  if (visible && !props.disabled) void load(props.hint || '')
}
</script>

<template>
  <el-select
    v-model="selected" filterable remote clearable :disabled="disabled" :loading="loading"
    :remote-method="load" :placeholder="uiText('搜索 ERP 物料组')" @visible-change="open"
  >
    <el-option v-for="group in groups" :key="group.name" :label="group.name" :value="group.name">
      <span>{{ group.name }}</span> <small v-if="group.parent">{{ group.parent }}</small>
    </el-option>
    <template v-if="nextPage" #footer>
      <el-button link type="primary" :disabled="loading" @mousedown.prevent @click="load(keyword, nextPage)">
        {{ uiText('加载更多') }}
      </el-button>
    </template>
  </el-select>
  <div v-if="error" class="erp-picker-error" role="alert">{{ error }}</div>
</template>

<style scoped>
.el-select { width: 100%; }
.erp-picker-error { color: var(--el-color-danger); font-size: 12px; }
small { color: var(--el-text-color-secondary); }
</style>
