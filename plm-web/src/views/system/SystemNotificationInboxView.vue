<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { Refresh } from '@element-plus/icons-vue'
import PageContainer from '@/components/PageContainer/index.vue'
import { getNotifications, markNotificationRead } from '@/api/modules/notifications'
import { formatDateTime } from '@/utils/format'

const loading = ref(false)
const items = ref<Array<Record<string, unknown>>>([])
const selected = ref<Record<string, unknown>>()
const detailVisible = ref(false)

async function reload() {
  loading.value = true
  try {
    items.value = (await getNotifications()).items
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '通知消息加载失败')
  } finally {
    loading.value = false
  }
}

async function open(item: Record<string, unknown>) {
  selected.value = item
  detailVisible.value = true
  if (!item.readAt) {
    try {
      await markNotificationRead(Number(item.notificationId))
      item.readAt = new Date().toISOString()
      window.dispatchEvent(new Event('plm-notifications-changed'))
    } catch (error) {
      ElMessage.error(error instanceof Error ? error.message : '通知已打开，但已读状态更新失败')
    }
  }
}

function moduleName(item: Record<string, unknown>) {
  const moduleKey = String(item.moduleKey || '')
  const sourceType = String(item.sourceType || '')
  if (moduleKey === 'mold_approval') return sourceType === 'research' ? '新品研发开模审批' : '型号研发开模审批'
  return moduleKey || 'PLM 系统通知'
}

onMounted(reload)
</script>

<template>
  <PageContainer title="系统通知" description="查看 PLM 发出的系统消息。审批待办仍在审批中心处理。">
    <section class="inbox" v-loading="loading">
      <header><span>{{ items.filter(item => !item.readAt).length }} 条未读</span><el-button :icon="Refresh" @click="reload">刷新</el-button></header>
      <el-empty v-if="!items.length" description="暂无系统通知" />
      <el-table v-else :data="items" border @row-click="open">
        <el-table-column label="状态" width="90"><template #default="scope"><el-tag :type="scope.row.readAt ? 'info' : 'warning'">{{ scope.row.readAt ? '已读' : '未读' }}</el-tag></template></el-table-column>
        <el-table-column label="来源" width="190"><template #default="scope">{{ moduleName(scope.row) }}</template></el-table-column>
        <el-table-column prop="title" label="通知" min-width="200" />
        <el-table-column prop="message" label="内容" min-width="320" show-overflow-tooltip />
        <el-table-column label="时间" min-width="180"><template #default="scope">{{ formatDateTime(String(scope.row.createdAt || '')) }}</template></el-table-column>
      </el-table>
    </section>
    <el-dialog v-model="detailVisible" title="系统通知" width="min(640px, 92vw)">
      <template v-if="selected">
        <el-descriptions border :column="1">
          <el-descriptions-item label="来源">{{ moduleName(selected) }}</el-descriptions-item>
          <el-descriptions-item label="通知">{{ selected.title }}</el-descriptions-item>
          <el-descriptions-item label="时间">{{ formatDateTime(String(selected.createdAt || '')) }}</el-descriptions-item>
        </el-descriptions>
        <p class="message">{{ selected.message }}</p>
      </template>
      <template #footer><el-button @click="detailVisible=false">关闭</el-button></template>
    </el-dialog>
  </PageContainer>
</template>

<style scoped>
.inbox{display:flex;flex-direction:column;gap:12px}.inbox>header{display:flex;align-items:center;justify-content:space-between;color:var(--el-text-color-secondary)}.message{white-space:pre-wrap;line-height:1.7;margin:18px 4px 0}
</style>
