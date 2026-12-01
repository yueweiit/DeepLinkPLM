<script setup lang="ts">
import { computed } from 'vue'
import { ArrowRight, Picture } from '@element-plus/icons-vue'
import { t } from '@/locales'
import type { DocumentRow, PhotoAlbum, PhotoOrigin } from '@/api/modules/attachment'
import PartnerPhoto from '@/views/partner/PartnerPhoto.vue'
import { usageLabel } from '../documentUsages'

const props = defineProps<{
  album?: { albumKey: string; name: string }
  albums: PhotoAlbum[]
  photos: DocumentRow[]
  origin: PhotoOrigin
  loading: boolean
}>()
const emit = defineEmits<{ album: [value: PhotoAlbum]; preview: [row: DocumentRow] }>()
const groups = computed(() => {
  const result = new Map<string, { key: string; name?: string | null; photos: DocumentRow[] }>()
  for (const photo of props.photos) {
    const key = photo.sharedStyle ? 'shared' : photo.styleKey || ''
    const group = result.get(key) || { key, name: photo.sharedStyle ? t('多款共用') : photo.styleName, photos: [] }
    group.photos.push(photo)
    result.set(key, group)
  }
  return [...result.values()]
})
</script>

<template>
  <section v-loading="loading" class="document-gallery" :aria-label="t('图片相册')">
    <div v-if="!album && albums.length" class="album-grid">
      <button v-for="entry in albums" :key="entry.albumKey" type="button" class="album-tile" :title="entry.fullName"
        @click="emit('album', entry)">
        <span class="album-cover">
          <PartnerPhoto v-if="entry.coverId" :id="entry.coverId" :allow-retry="false" alt="" image-variant="THUMBNAIL" lazy />
          <el-icon v-else aria-hidden="true"><Picture /></el-icon>
        </span>
        <span class="album-caption">
          <span>
            <strong>{{ entry.name }}</strong>
            <small>{{ origin === 'supplier' && entry.styleCount
              ? t('{styles} 款 · {photos} 张', { styles: entry.styleCount, photos: entry.photoCount })
              : t('{photos} 张', { photos: entry.photoCount }) }}</small>
          </span>
          <el-icon aria-hidden="true"><ArrowRight /></el-icon>
        </span>
      </button>
    </div>
    <div v-else-if="album && groups.length" class="style-grid">
      <section v-for="group in groups" :key="group.key" class="style-group" :class="{ 'style-pair': group.photos.length > 1 }">
        <h2 v-if="origin === 'supplier' || group.name">{{ group.name || t('未关联款式') }}</h2>
        <div class="photo-grid">
          <button v-for="photo in group.photos" :key="photo.familyId" type="button" class="album-tile photo-tile"
            :aria-label="t('查看 {name} · {use}', { name: group.name || photo.latestVersion.originalFileName, use: usageLabel(photo.usage) })"
            @click="emit('preview', photo)">
            <span class="album-cover"><PartnerPhoto :id="photo.latestVersion.attachmentId" :allow-retry="false" alt="" image-variant="THUMBNAIL" lazy /></span>
            <span class="album-caption">{{ usageLabel(photo.usage) }}<el-icon aria-hidden="true"><ArrowRight /></el-icon></span>
          </button>
        </div>
      </section>
    </div>
    <el-empty v-else-if="!loading" :description="t('没有匹配的图片')" :image-size="56" />
  </section>
</template>

<style scoped>
.document-gallery{flex:1;min-height:0;overflow:auto;padding:2px 2px 8px;container-type:inline-size}
.album-grid,.style-grid{display:grid;grid-template-columns:repeat(auto-fill,minmax(min(260px,100%),1fr));gap:14px;align-items:start}
.style-pair{grid-column:span 2}
.photo-grid{display:grid;grid-template-columns:repeat(auto-fit,minmax(min(172px,100%),1fr));gap:10px}
.style-group{min-width:0}
.style-group h2{margin:0 0 7px;font-size:14px;font-weight:600;overflow-wrap:anywhere}
.album-tile{display:flex;flex-direction:column;width:100%;min-width:0;padding:0;overflow:hidden;text-align:start;color:inherit;font:inherit;background:var(--el-bg-color);border:1px solid var(--el-border-color);border-radius:6px;cursor:pointer}
.album-tile:is(:hover,:focus-visible){border-color:var(--el-color-primary)}
.album-tile:focus-visible{outline:2px solid var(--el-color-primary);outline-offset:1px}
.album-cover{display:grid;place-items:center;width:100%;aspect-ratio:2.1;overflow:hidden;background:var(--el-fill-color-light);color:var(--el-text-color-secondary)}
.photo-tile .album-cover{aspect-ratio:1.55}
.album-cover :deep(.partner-photo){width:100%;height:100%;min-height:0;border:0;border-radius:0;background:transparent}
.album-caption{display:flex;justify-content:space-between;align-items:center;gap:8px;width:100%;padding:9px 11px;border-top:1px solid var(--el-border-color-light);overflow-wrap:anywhere}
.album-caption strong{font-size:14px;font-weight:600}
.album-caption small{display:block;margin-top:2px;color:var(--el-text-color-secondary);font-size:12px}
.album-caption .el-icon{flex:none;color:var(--el-text-color-secondary)}
@container(max-width:560px){
  .album-grid,.style-grid{grid-template-columns:repeat(2,minmax(0,1fr));gap:9px}
  .style-pair .photo-grid{grid-template-columns:repeat(2,minmax(0,1fr))}
  .album-cover{aspect-ratio:1.5}
  .album-caption{padding:7px 8px}
}
</style>
