<script setup lang="ts">
import { Close } from '@element-plus/icons-vue'
import { ElMessageBox } from 'element-plus'
import { useRoute, useRouter } from 'vue-router'
import { useWorkspace, type WorkTab } from '@/stores/workspace'
import { t } from '@/locales'
const workspace=useWorkspace(), route=useRoute(), router=useRouter()
async function close(tab:WorkTab) {
  if(workspace.hasUnsavedChanges(tab.key)) {
    try { await ElMessageBox.confirm(t('关闭并丢弃未保存的更改？'),t('关闭标签'),{type:'warning'}) }
    catch { return }
  }
  const index=workspace.tabs.findIndex(item=>item.key===tab.key)
  if(tab.key===route.path) {
    const next=workspace.tabs[index-1] || workspace.tabs[index+1]
    if(!next && route.path==='/dashboard') return
    const failure=await router.push(next?.path || '/dashboard')
    if(failure) return
  }
  workspace.remove(tab.key)
}
</script>
<template>
  <nav class="work-tabs" :aria-label="t('已打开的页面')">
    <div v-for="tab in workspace.tabs" :key="tab.key" :class="{current:route.path===tab.key}">
      <button type="button" :aria-current="route.path===tab.key?'page':undefined" @click="router.push(tab.path)">{{ t(tab.title) }}{{tab.detail ? " · "+tab.detail : ""}}<span v-if="workspace.hasUnsavedChanges(tab.key)" :aria-label="t('未保存')"> ·</span></button>
      <button v-if="workspace.tabs.length>1 || tab.key!=='/dashboard'" class="close" type="button" :aria-label="t('关闭标签')+' '+t(tab.title)" @click="close(tab)"><el-icon><Close/></el-icon></button>
    </div>
  </nav>
</template>
<style scoped>
.work-tabs{position:relative;z-index:1;display:flex;align-items:stretch;gap:4px;overflow-x:auto;flex:none;padding:4px 12px 0;background:var(--el-bg-color);border-bottom:1px solid var(--el-border-color-light)}
.work-tabs div{display:flex;align-items:center;flex:none;border-bottom:2px solid transparent}
.work-tabs .current{color:var(--el-color-primary);border-color:currentColor}
.work-tabs button{display:inline-flex;align-items:center;gap:3px;cursor:pointer;color:inherit;background:transparent;border:0;padding:6px 8px;font:inherit;font-size:12px}
.work-tabs .close{padding:5px;color:var(--el-text-color-secondary)}
</style>
