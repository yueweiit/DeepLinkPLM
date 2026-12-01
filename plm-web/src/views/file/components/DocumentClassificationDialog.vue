<script setup lang="ts">
import { ref } from 'vue'
import { t } from '@/locales'
import type { DocumentRow, DocumentUsage } from '@/api/modules/attachment'
import PartnerPhoto from '@/views/partner/PartnerPhoto.vue'
import { usageLabel } from '../documentUsages'

const props = defineProps<{ row: DocumentRow; saving: boolean; error: string }>()
const emit = defineEmits<{ close: []; save: [usage: DocumentUsage | null]; undo: [] }>()
const value = ref<DocumentUsage | 'automatic' | ''>(props.row.assignedUsage || '')
</script>

<template>
  <el-dialog :model-value="true" :title="t('文件归类')" width="min(480px,94vw)" append-to-body
    :show-close="!saving" :close-on-press-escape="!saving" :close-on-click-modal="!saving" @close="emit('close')">
    <div class="classification-file">
      <PartnerPhoto v-if="row.latestVersion.previewType === 'image'" :id="row.latestVersion.attachmentId"
        :alt="row.latestVersion.originalFileName" image-variant="THUMBNAIL" />
      <div><strong>{{ row.latestVersion.originalFileName }}</strong>
        <small v-if="row.albumName">{{ [row.albumName, row.styleName].filter(Boolean).join(' · ') }}</small>
      </div>
    </div>
    <el-alert v-if="error" :title="error" type="error" :closable="false" />
    <el-select v-model="value" :placeholder="t('选择文件用途')" :aria-label="t('选择文件用途')" :disabled="saving">
      <el-option v-if="row.assignedUsage" value="automatic" :label="t('恢复自动分类')" />
      <el-option v-for="usage in row.classificationChoices" :key="usage" :value="usage" :label="usageLabel(usage)" />
    </el-select>
    <template #footer>
      <el-button v-if="row.canUndoClassification" link type="primary" :disabled="saving" @click="emit('undo')">{{ t('撤销上次归类') }}</el-button>
      <el-button :disabled="saving" @click="emit('close')">{{ t('取消') }}</el-button>
      <el-button type="primary" :loading="saving" :disabled="!value || value === row.assignedUsage"
        @click="value && emit('save', value === 'automatic' ? null : value)">{{ t('确认归类') }}</el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.classification-file{display:flex;align-items:center;gap:12px;margin:0 0 12px;overflow-wrap:anywhere}
.classification-file :deep(.partner-photo){width:116px;height:90px;background:var(--el-fill-color-light)}
.classification-file small{display:block;margin-top:4px;color:var(--el-text-color-secondary)}
.el-alert{margin-bottom:10px}
.el-select{width:100%}
</style>
