<script setup lang="ts">
import { computed } from 'vue'
import type { ProductTemplateMaterials } from '@/api/modules/product'
import { t } from '@/locales'
import { decimalLabel, materialLabel } from '../catalogPresentation'

const props = defineProps<{ items: ProductTemplateMaterials['items']; compact?: boolean }>()
const multipleRoutes = computed(() => new Set(props.items.map(row => row.routeId)).size > 1)
const materialKey = (row: ProductTemplateMaterials['items'][number]) => row.routeId + '-' + row.itemId
</script>

<template>
  <el-table :data="items" :row-key="materialKey" :max-height="compact ? 320 : undefined" :empty-text="t('暂无用料')">
    <el-table-column v-if="multipleRoutes" :label="t('工艺路线')" min-width="160"><template #default="{row}">{{ materialLabel(row.routeName) }}</template></el-table-column>
    <el-table-column v-if="items.some(row => row.nodeName)" :label="t('投料节点')" min-width="110"><template #default="{row}">{{ row.nodeName && materialLabel(row.nodeName) }}</template></el-table-column>
    <el-table-column v-if="!compact" prop="code" :label="t('物料编码')" min-width="125" />
    <el-table-column :label="t('物料')" :min-width="compact ? 145 : 180"><template #default="{row}">{{ materialLabel(row.name) }}</template></el-table-column>
    <el-table-column :label="t('用量')" align="right" :width="compact ? 105 : 125"><template #default="{row}">{{ decimalLabel(row.quantity) }}</template></el-table-column>
    <el-table-column prop="unit" :label="t('单位')" width="80" />
  </el-table>
</template>
