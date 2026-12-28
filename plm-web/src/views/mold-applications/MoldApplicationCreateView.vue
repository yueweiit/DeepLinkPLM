<script setup lang="ts">
import { nextTick, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { t as uiText } from '@/locales'
import MoldApplicationView from './MoldApplicationView.vue'
import MoldApplicationEditor from './components/MoldApplicationEditor.vue'
import { getMoldApplication, type MoldApplication } from '@/api/modules/moldApplications'

const route = useRoute()
const router = useRouter()
const editor = ref<InstanceType<typeof MoldApplicationEditor>>()
const editorOpen = ref(false)
const listKey = ref(0)
const error = ref('')
let opening = 0

function editingRoute() {
  return route.query.new === '1' || route.query.edit === '1'
}

async function openFromRoute() {
  if (!editingRoute() || editorOpen.value) return
  const epoch = ++opening
  error.value = ''
  editorOpen.value = true
  try {
    const applicationId = Number(route.query.applicationId)
    const row = applicationId > 0 ? await getMoldApplication(applicationId) : undefined
    if (epoch !== opening) return
    await nextTick()
    await editor.value?.open(row as MoldApplication | undefined)
  } catch (reason) {
    if (epoch !== opening) return
    editorOpen.value = false
    error.value = reason instanceof Error ? reason.message : uiText('开模申请加载失败')
    ElMessage.error(error.value)
  }
}

function saved(id: number) {
  void router.replace({ path: '/mold-application-create', query: { applicationId: String(id), edit: '1' } })
}

function closeEditor() {
  ++opening
  editorOpen.value = false
  listKey.value += 1
  if (editingRoute() || route.query.applicationId) void router.replace({ path: '/mold-application-create' })
}

function submitted(id: number) {
  ++opening
  editorOpen.value = false
  listKey.value += 1
  void router.replace({ path: '/mold-applications', query: { applicationId: String(id) } })
}

onMounted(openFromRoute)
watch(() => route.fullPath, openFromRoute)
</script>

<template>
  <main class="mold-application-page">
    <el-alert v-if="error" :title="error" type="error" :closable="false" show-icon />
    <MoldApplicationView :key="listKey" page-title="开模申请" />
    <MoldApplicationEditor
      v-if="editorOpen"
      ref="editor"
      @saved="saved"
      @submitted="submitted"
      @progress="submitted"
      @closed="closeEditor"
    />
  </main>
</template>

<style scoped>
.mold-application-page{height:100%;min-height:0;display:flex;flex-direction:column}.mold-application-page>.mold-applications{flex:1;min-height:0}
</style>
