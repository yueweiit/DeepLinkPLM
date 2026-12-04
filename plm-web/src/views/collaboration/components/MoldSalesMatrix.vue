<script setup lang="ts">
import { ArrowLeft, ArrowRight } from '@element-plus/icons-vue'
import { useElementSize, useScroll } from '@vueuse/core'
import { computed, ref, watch } from 'vue'
import type { MoldSalesMatrixCell, MoldSalesMatrixPage, MoldSalesMatrixRow, MoldSalesSortDirection, SalesProductOption } from '@/api/modules/moldSales'
import { moldSalesProductKey as productKey } from '@/composables/useMoldSalesPreferences'
import { t as uiText } from '@/locales'

const props = withDefaults(defineProps<{
  data?: MoldSalesMatrixPage
  products: SalesProductOption[]
  sortKey?: string
  sortDirection?: MoldSalesSortDirection
}>(), {sortKey: 'phoneCodeDesc', sortDirection: 'desc'})
const emit = defineEmits<{
  sort: [key: string]
  open: [cell: MoldSalesMatrixCell, row: MoldSalesMatrixRow]
  total: [row: MoldSalesMatrixRow]
}>()

const formatter = new Intl.NumberFormat('zh-CN', {maximumFractionDigits: 0})
const qty = (value: number | null | undefined) => value == null ? '—' : formatter.format(value)
const columns = computed(() => props.products.map(product => ({key: productKey(product), name: product.productName})))
const headers = computed(() => {
  const definitions: {key: string; name: string; pin?: 'left' | 'right'}[] = [
    {key: 'phoneCodeDesc', name: uiText('手机型号 / 编码'), pin: 'left'},
    ...columns.value,
    {key: 'quantityDesc', name: uiText('已选合计（件）'), pin: 'right'},
  ]
  return definitions.map(header => {
    const active = header.key === props.sortKey
    const ascending = active && props.sortDirection === 'asc'
    const order: 'ascending' | 'descending' | undefined = active ? (ascending ? 'ascending' : 'descending') : undefined
    return {
      ...header,
      order,
      icon: active ? (ascending ? '↑' : '↓') : '↕',
      title: uiText(active && !ascending ? '按{column}升序排列' : '按{column}降序排列', {column: header.name}),
    }
  })
})
const rows = computed(() => (props.data?.content ?? []).map(row => {
  const byProduct = new Map(row.cells.map(cell => [productKey(cell), cell]))
  return {
    row,
    modelName: row.modelNames.join(' / ') || uiText('未登记型号'),
    brand: row.brandNames.join(' / ') || uiText('未登记品牌'),
    canOpen: row.cells.some(cell => cell.groupIds.length || cell.sourceGroupKeys?.length),
    cells: columns.value.map(column => ({...column, value: byProduct.get(column.key)})),
  }
}))
const totals = computed(() => new Map(props.data?.productTotals.map(total => [productKey(total), total.salesQuantity])))

const viewport = ref<HTMLElement>()
const {width} = useElementSize(viewport, {width: 800, height: 0})
const {x, y} = useScroll(viewport)
const layout = computed(() => {
  const available = width.value || 800
  const model = Math.round(Math.min(260, Math.max(104, available * .22)))
  const total = Math.round(Math.min(120, Math.max(84, available * .1)))
  const middle = Math.max(80, available - model - total)
  const shown = Math.max(1, Math.min(columns.value.length, Math.floor(middle / 118)))
  const product = middle / shown
  return {model, total, product, shown, lastStart: Math.max(0, columns.value.length - shown)}
})
const first = computed(() => Math.min(layout.value.lastStart, Math.floor((x.value + 1) / layout.value.product)))
const last = computed(() => Math.min(columns.value.length, Math.ceil((x.value - 1) / layout.value.product + layout.value.shown)))
const range = computed(() => first.value + 1 === last.value ? String(last.value) : `${first.value + 1}–${last.value}`)
const currentColumn = () => columns.value.findIndex(column => column.key === props.sortKey)

function scrollToColumn(start: number, reveal = -1) {
  const {shown, lastStart, product} = layout.value
  if (reveal >= 0) start = Math.max(reveal - shown + 1, Math.min(start, reveal))
  x.value = Math.min(lastStart, Math.max(0, start)) * product
}

watch(layout, (next, previous) => {
  if (next.product === previous.product && next.lastStart === previous.lastStart) return
  const start = Math.round(x.value / previous.product)
  const active = currentColumn()
  scrollToColumn(start, active >= start && active < start + previous.shown ? active : -1)
}, {flush: 'post'})
watch([() => props.sortKey, () => rows.value.length > 0], ([, populated]) => {
  if (populated) scrollToColumn(first.value, currentColumn())
}, {flush: 'post'})
watch(() => props.data?.content, () => { y.value = 0 }, {flush: 'post'})

const clickable = (cell: MoldSalesMatrixCell) => !!(cell.sourceGroupKeys?.length || cell.groupIds.length || cell.applicationIds.length || cell.itemIds?.length)
const stateTones: Record<string, string> = {
  reusable: 'ready', confirmed: 'ready', making: 'active', planned: 'waiting', applying: 'waiting',
  draft: 'waiting', paused: 'review', terminated: 'review',
}
function visibleState(cell?: MoldSalesMatrixCell) {
  return cell?.stateLabel && cell.stateLabel !== '—' && !['historical', 'needs_review'].includes(cell.state)
}
</script>

<template>
  <div class="sales-matrix">
    <div v-if="rows.length && layout.lastStart" class="matrix-navigation" role="group" :aria-label="uiText('横向浏览产品列')">
      <span aria-live="polite">{{ uiText('产品列 {range} / {total}', {range, total: columns.length}) }}</span>
      <el-button size="small" :icon="ArrowLeft" :disabled="x <= 1" :title="uiText('上一组产品列')" :aria-label="uiText('上一组产品列')" @click="scrollToColumn(Math.round(x / layout.product) - layout.shown)"/>
      <el-button size="small" :icon="ArrowRight" :disabled="x >= layout.lastStart * layout.product - 1" :title="uiText('下一组产品列')" :aria-label="uiText('下一组产品列')" @click="scrollToColumn(Math.round(x / layout.product) + layout.shown)"/>
    </div>

    <div ref="viewport" class="matrix-body" :style="{scrollPaddingInline: `${layout.model}px ${layout.total}px`}">
      <table v-if="rows.length" :style="{width: `${layout.model + columns.length * layout.product + layout.total}px`}" :aria-label="uiText('手机型号产品销量总览')">
        <colgroup>
          <col :style="{width: layout.model + 'px'}">
          <col v-for="column in columns" :key="column.key" :style="{width: layout.product + 'px'}">
          <col :style="{width: layout.total + 'px'}">
        </colgroup>
        <thead class="matrix-head">
          <tr>
            <th v-for="header in headers" :key="header.key" scope="col" :class="header.pin && 'pin-' + header.pin" :aria-sort="header.order">
              <button type="button" class="matrix-sort" :data-sort="header.key" :title="header.title" :aria-label="header.title" @click="emit('sort', header.key)">
                <span>{{ header.name }}</span><span class="sort-arrow" aria-hidden="true">{{ header.icon }}</span>
              </button>
            </th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="{row, modelName, brand, canOpen, cells} in rows" :key="row.rowKey" class="matrix-record">
            <th scope="row" class="model-cell pin-left">
              <button v-if="canOpen" type="button" class="model-name matrix-link" :title="modelName" @click="emit('total', row)">{{ modelName }}</button>
              <strong v-else class="model-name" :title="modelName">{{ modelName }}</strong>
              <small class="brand-cell" :title="[...row.phoneCodes, brand].join(' · ')">{{ [row.phoneCodes.join(' / '), brand].filter(Boolean).join(' · ') }}</small>
              <div class="model-meta">
                <small v-if="row.openedDate" class="model-opening-date" :title="row.openedDateSource === 'first_order' ? uiText('按首笔有效订单日期补充') : uiText('开模日期')">{{ row.openedDate }}</small>
                <span v-if="row.modelKind === 'shared'" class="model-badge" :title="uiText('通用组合 · 合计一次')">{{ uiText('通用组合') }}</span>
              </div>
            </th>
            <td v-for="{key, name, value} in cells" :key="key" class="product-cell" :data-product-key="key">
              <button v-if="value && clickable(value)" class="matrix-cell-button matrix-link" type="button"
                :aria-label="`${name} · ${modelName} · ${qty(value.salesQuantity)} · ${uiText(value.stateLabel || '查看依据')}`"
                @click="emit('open', value, row)">{{ qty(value.salesQuantity) }}</button>
              <span v-else :class="{missing: value?.salesQuantity == null}">{{ qty(value?.salesQuantity) }}</span>
              <small v-if="visibleState(value)" class="state-label" :class="stateTones[value!.state]">{{ uiText(value!.stateLabel) }}</small>
            </td>
            <td class="matrix-total pin-right">
              <button v-if="canOpen" class="matrix-link" type="button" @click="emit('total', row)">{{ qty(row.totalSalesQuantity) }}</button>
              <strong v-else>{{ qty(row.totalSalesQuantity) }}</strong>
            </td>
          </tr>
        </tbody>
        <tfoot v-if="data" class="matrix-foot">
          <tr>
            <th scope="row" class="pin-left">{{ uiText('当前筛选合计') }}</th>
            <td v-for="column in columns" :key="column.key" :class="{missing: totals.get(column.key) == null}">{{ qty(totals.get(column.key)) }}</td>
            <td class="matrix-total pin-right">{{ qty(data.totalSalesQuantity) }}</td>
          </tr>
        </tfoot>
      </table>
      <el-empty v-else-if="data" :description="columns.length ? uiText('当前筛选范围暂无型号记录') : uiText('请先选择要查看的产品列')"/>
    </div>
  </div>
</template>

<style scoped>
.sales-matrix {
  flex: 1;
  display: flex;
  flex-direction: column;
  min-width: 0;
  min-height: 0;
  overflow: hidden;
  border: 1px solid #dfe6ef;
  border-radius: 4px;
  background: #fff;
  font-size: 12px;
}
.matrix-navigation {
  display: flex;
  justify-content: flex-end;
  align-items: center;
  flex: none;
  gap: 5px;
  padding: 4px 7px;
  color: #526479;
  border-bottom: 1px solid #dfe6ef;
  font-variant-numeric: tabular-nums;
}
.matrix-navigation .el-button {margin: 0; padding-inline: 6px}
.matrix-body {flex: 1; min-height: 0; overflow: auto; overscroll-behavior-inline: contain}
table {table-layout: fixed; border-collapse: separate; border-spacing: 0; font-variant-numeric: tabular-nums}
th, td {
  text-align: right;
  padding: 4px 9px;
  line-height: 17px;
  color: #253951;
  background: #fff;
  border-right: 1px solid #e0e6ef;
  border-bottom: 1px solid #e6ecf3;
  vertical-align: middle;
}
.pin-left, .pin-right {position: sticky; z-index: 1}
.pin-left {left: 0; text-align: left; border-right-color: #d6dfeb}
.pin-right {right: 0; border-left: 1px solid #d6dfeb; border-right: 0}
tr > :nth-last-child(2):not(.pin-left) {border-right: 0}
.matrix-head th {position: sticky; top: 0; z-index: 2; padding: 0; color: #526479; background: #edf2f8}
.matrix-head th[aria-sort] {color: #225da5; background: #e8f2ff; box-shadow: inset 0 -2px #409eff}
.matrix-head :is(.pin-left, .pin-right), .matrix-foot :is(.pin-left, .pin-right) {z-index: 3}
.matrix-sort {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 4px;
  width: 100%;
  min-height: 34px;
  padding: 4px 8px;
  white-space: normal;
  overflow-wrap: anywhere;
}
.matrix-sort, .matrix-link {border: 0; background: none; color: inherit; font: inherit; text-align: inherit; cursor: pointer}
.pin-left .matrix-sort {justify-content: flex-start}
.sort-arrow {flex: none; color: #667991}
th[aria-sort] .sort-arrow, .matrix-sort:hover {color: #225da5}
button:focus-visible {outline: 2px solid var(--el-color-primary); outline-offset: -2px}
.matrix-record:nth-child(even) > * {background: #fafcff}
.matrix-record:hover > * {background: #f2f7ff}
.model-cell {font-weight: 600}
.model-name, .brand-cell {display: block; overflow: hidden; text-overflow: ellipsis; white-space: nowrap}
.model-cell small {color: #5d718a; font-weight: 400; font-size: 11px}
.model-meta {display: flex; align-items: center; gap: 3px 6px; flex-wrap: wrap}
.model-badge {color: #315e92; font-size: 11px; line-height: 15px}
.matrix-link {max-width: 100%; padding: 0; font-weight: 600}
.matrix-link:hover {text-decoration: underline; text-underline-offset: 2px}
.matrix-cell-button, .matrix-total .matrix-link {color: #2469b6}
.state-label {display: block; font-size: 11px; line-height: 15px; color: #62748a; overflow-wrap: anywhere}
.state-label.ready {color: #29805e}
.state-label.active {color: #2669b4}
.state-label.waiting {color: #875911}
.state-label.review {color: #a05c30}
.missing {color: #78869a}
.matrix-foot :is(th, td) {
  position: sticky;
  bottom: 0;
  z-index: 2;
  height: 32px;
  box-sizing: border-box;
  background: #f1f6fb;
  border-top: 1px solid #dce5ee;
  border-bottom: 0;
  font-weight: 600;
  white-space: nowrap;
}
.matrix-foot .matrix-total {color: #225da5}
.matrix-total {padding-inline: 6px}
@media (pointer: coarse) {
  .matrix-sort, .matrix-navigation .el-button {min-height: 40px}
  .matrix-navigation .el-button {min-width: 40px}
}
</style>
