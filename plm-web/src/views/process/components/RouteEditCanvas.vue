<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useResizeObserver } from '@vueuse/core'
import { Graph, Edge, EdgeView } from '@antv/x6'
import { Aim, Minus, Plus } from '@element-plus/icons-vue'
import { t } from '@/locales'
import type { ProcessRouteSavePayload } from '@/api/modules/process'
import { routeTopology } from '../processLayout'
import { connectionError, hasLinkRule, linkKey, masterDragType, type DraftLink, type Point } from '../routeDraftGraph'

const props = defineProps<{ route: ProcessRouteSavePayload; stepLabel: (name: string, code?: string | null) => string; selected?: string; selectedLink?: string }>()
const emit = defineEmits<{
  select: [code?: string]; selectLink: [key: string]; move: [code: string, position: Point]
  connect: [from: string, to: string]; insert: [masterId: number, position: Point, onLink?: DraftLink]
}>()
const host = ref<HTMLElement>()
let graph: Graph | undefined
let dropKey: string | undefined
const width = 152, height = 44
const outline = '#94a3b8', active = '#3478da'
const ports = {
  groups: {
    in: { position: 'left', attrs: { circle: { r: 5, magnet: 'passive', fill: 'white', stroke: outline } } },
    out: { position: 'right', attrs: { circle: { r: 5, magnet: true, fill: 'white', stroke: outline } } }
  },
  items: [{ id: 'in', group: 'in' }, { id: 'out', group: 'out' }]
}
const linkMap = computed(() => new Map((props.route.edges || []).map(link => [linkKey(link), link])))
const nodes = computed(() => {
  const steps = props.route.operations
  const ids = new Map(steps.map((step, i) => [step.nodeCode, i + 1]))
  const edges = (props.route.edges || []).flatMap((link, i) => {
    const fromNodeId = ids.get(link.fromNodeCode), toNodeId = ids.get(link.toNodeCode)
    return fromNodeId && toNodeId ? [{ ...link, id: i + 1, edgeNo: link.edgeNo ?? i, fromNodeId, toNodeId }] : []
  })
  const topology = routeTopology({ nodes: steps.map((s, i) => ({
    id: i + 1, name: s.processName, nodeCode: s.nodeCode!, stepNo: s.sequenceNo, operationCode: s.operationCode || ''
  })), edges })
  const taken = new Set<string>()
  return steps.map((s, index) => {
    const slot = topology.slots.get(index + 1)
    const stage = slot?.stage ?? index + 1
    let lane = slot?.lane ?? 1
    while (taken.has(stage + '/' + lane)) lane++
    taken.add(stage + '/' + lane)
    return { id: s.nodeCode!, name: props.stepLabel(s.processName || t('选择工序'), s.operationCode), x: s.positionX ?? 32 + (stage - 1) * 330, y: s.positionY ?? 32 + (lane - 1) * 70 }
  })
})

function refresh() {
  if (!graph) return
  const live = new Set(nodes.value.map(n => n.id))
  for (const edge of graph.getEdges()) {
    if (!linkMap.value.has(edge.getData()?.key)) graph.removeCell(edge)
  }
  for (const node of graph.getNodes()) if (!live.has(node.id)) graph.removeCell(node)
  for (const n of nodes.value) {
    const isSelected = props.selected === n.id
    const attrs = {
      body: { fill: isSelected ? '#edf5ff' : '#fff', stroke: isSelected ? active : outline, rx: 6, ry: 6 },
      label: { text: n.name, textWrap: { width: -18, height: -4, ellipsis: true }, fontSize: 13, fill: '#25364b' }
    }
    const existing = graph.getCellById(n.id)
    if (existing?.isNode()) {
      const p = existing.position()
      if (p.x !== n.x || p.y !== n.y) existing.position(n.x, n.y)
      existing.setAttrs(attrs)
    } else graph.addNode({ id: n.id, x: n.x, y: n.y, width, height, attrs, ports })
  }
  for (const [key, link] of linkMap.value) {
    if (!live.has(link.fromNodeCode) || !live.has(link.toNodeCode)) continue
    const id = 'link:' + encodeURIComponent(key)
    let edge = graph.getCellById(id)
    if (!edge) edge = graph.addEdge({
      id, data: { key }, source: { cell: link.fromNodeCode, port: 'out' }, target: { cell: link.toNodeCode, port: 'in' },
      connector: 'rounded', zIndex: -1,
      attrs: { line: { targetMarker: { name: 'block', width: 8, height: 6 } } }
    })
    if (edge.isEdge()) {
      edge.attr('line/stroke', props.selectedLink === key ? active : outline)
      edge.attr('line/strokeWidth', props.selectedLink === key ? 2.5 : 1.5)
      const label = link.label || (hasLinkRule(link) ? (link.relationType === 'finish_to_start' ? t('有条件') : link.relationType) : '')
      edge.setLabels(label ? [label] : [])
    }
  }
}

function fit() {
  if (graph?.getNodes().length) graph.zoomToFit({ padding: 35, maxScale: 1 })
}
function edgeAt(x: number, y: number, target: EventTarget | null) {
  if (!graph) return
  const point = graph.clientToLocal(x, y)
  const cell = target instanceof Element ? graph.findViewByElem(target)?.cell : undefined
  if (cell?.isEdge()) return linkMap.value.get(cell.getData()?.key)
  if (cell?.isNode()) return
  let distance = 14 / graph.zoom(), nearest: DraftLink | undefined
  for (const edge of graph.getEdges()) {
    const view = graph.findViewByCell(edge)
    if (!(view instanceof EdgeView)) continue
    const p = view.getClosestPoint(point)
    if (!p) continue
    const d = Math.hypot(p.x - point.x, p.y - point.y)
    if (d < distance || (d === distance && edge.getData()?.key === props.selectedLink)) {
      distance = d; nearest = linkMap.value.get(edge.getData()?.key)
    }
  }
  return nearest
}
function highlight(link?: DraftLink) {
  const key = link && linkKey(link)
  if (dropKey === key || !graph) return
  for (const edge of graph.getEdges()) {
    const id = edge.getData()?.key
    if (id !== dropKey && id !== key) continue
    edge.attr('line/stroke', id === key || id === props.selectedLink ? active : outline)
    edge.attr('line/strokeWidth', id === key || id === props.selectedLink ? 2.5 : 1.5)
  }
  dropKey = key
}
function over(e: DragEvent) {
  if (!e.dataTransfer?.types.includes(masterDragType)) return
  e.preventDefault()
  e.dataTransfer.dropEffect = 'copy'
  highlight(edgeAt(e.clientX, e.clientY, e.target))
}
function dropped(e: DragEvent) {
  const id = Number(e.dataTransfer?.getData(masterDragType))
  if (!graph || !id) return
  e.preventDefault()
  const point = graph.clientToLocal(e.clientX, e.clientY)
  highlight()
  emit('insert', id, { x: Math.round(point.x - width / 2), y: Math.round(point.y - height / 2) }, edgeAt(e.clientX, e.clientY, e.target))
}

onMounted(async () => {
  if (!host.value) return
  graph = new Graph({
    container: host.value, autoResize: true, background: { color: '#fafbfd' }, grid: { size: 10, visible: true },
    panning: true, mousewheel: { enabled: true, modifiers: ['ctrl', 'meta'], minScale: 0.25, maxScale: 2 },
    connecting: {
      allowBlank: false, allowLoop: false, allowMulti: false, allowEdge: false, allowNode: false, snap: true,
      createEdge: () => new Edge({ attrs: { line: { stroke: active } } }),
      validateConnection: ({ sourceCell, targetCell, sourcePort, targetPort }) =>
        !!sourceCell && !!targetCell && sourcePort === 'out' && targetPort === 'in' &&
        !connectionError(props.route, sourceCell.id, targetCell.id)
    }
  })
  graph.on('node:click', ({ node }) => emit('select', node.id))
  graph.on('blank:click', () => emit('select'))
  graph.on('edge:click', ({ edge }) => emit('selectLink', edge.getData()?.key))
  graph.on('node:moved', ({ node }) => {
    const { x, y } = node.position()
    emit('move', node.id, { x: Math.round(x), y: Math.round(y) })
  })
  graph.on('edge:connected', ({ edge, isNew }) => {
    if (!isNew) return
    const from = edge.getSourceCellId(), to = edge.getTargetCellId()
    graph?.removeCell(edge)
    emit('connect', from, to)
  })
  refresh()
  await nextTick()
  fit()
})
useResizeObserver(host, entries => {
  const rect = entries[0]?.contentRect
  if (rect?.width && rect.height) graph?.resize(rect.width, rect.height)
})
watch([nodes, linkMap, () => props.selected, () => props.selectedLink], refresh, { flush: 'post' })
onBeforeUnmount(() => { graph?.dispose(); graph = undefined })
</script>
<template>
  <section class="canvas" :aria-label="t('工艺画布')">
    <div ref="host" class="surface" @dragover="over" @dragleave="!host?.contains($event.relatedTarget as Node) && highlight()" @drop="dropped" />
    <div class="controls">
      <el-button :icon="Minus" :title="t('缩小')" :aria-label="t('缩小')" @click="graph?.zoom(-0.15)" />
      <el-button :icon="Plus" :title="t('放大')" :aria-label="t('放大')" @click="graph?.zoom(0.15)" />
      <el-button :icon="Aim" :title="t('适应画布')" :aria-label="t('适应画布')" @click="fit" />
    </div>
  </section>
</template>
<style scoped>
.canvas{position:relative;min-width:0;height:clamp(340px,48vh,590px);overflow:hidden;border:1px solid var(--el-border-color-light);border-radius:5px}
.surface{width:100%;height:100%}.controls{position:absolute;bottom:10px;right:10px;display:flex;gap:2px}
.controls .el-button{margin:0;padding:6px}
</style>
