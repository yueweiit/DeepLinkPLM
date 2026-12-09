import type { ProcessOperationSavePayload, ProcessRouteSavePayload } from '@/api/modules/process'

export type DraftStep = ProcessOperationSavePayload
export type DraftLink = NonNullable<ProcessRouteSavePayload['edges']>[number]
export type Point = { x: number; y: number }
export type RouteMode = 'list' | 'canvas'
export type RuleSide = 'before' | 'after'
export const masterDragType = 'application/x-plm-operation-master'

export function hasLinkRule(link: DraftLink) {
  const condition = link.condition
  return !['finish_to_start', 'sequence'].includes(link.relationType) || Boolean(link.label) ||
    (condition != null && (typeof condition !== 'object' || Object.keys(condition).length > 0))
}

export function linkKey(link: Pick<DraftLink, 'fromNodeCode' | 'toNodeCode'>) {
  return JSON.stringify([link.fromNodeCode, link.toNodeCode])
}

export function isSimpleSequence(route: ProcessRouteSavePayload) {
  const steps = route.operations
  const links = route.edges || []
  if (links.length !== Math.max(0, steps.length - 1) || links.some(hasLinkRule)) return false
  const pairs = new Set(links.map(linkKey))
  return steps.slice(1).every((step, index) =>
    pairs.has(linkKey({ fromNodeCode: steps[index].nodeCode!, toNodeCode: step.nodeCode! })))
}

function newLink(from: string, to: string, number: number, relationType = 'finish_to_start'): DraftLink {
  return { fromNodeCode: from, toNodeCode: to, relationType, edgeNo: number }
}

function nextNumber(links: DraftLink[]) {
  return 10 + links.reduce((highest, edge) => Math.max(highest, edge.edgeNo ?? 0), 0)
}

function renumber(steps: DraftStep[]) {
  steps.forEach((step, index) => { step.sequenceNo = (index + 1) * 10 })
}

function connectInOrder(route: ProcessRouteSavePayload) {
  const existing = new Map(route.edges?.map(link => [linkKey(link), link]))
  const types = new Set(route.edges?.map(e => e.relationType))
  const relationType = types.size === 1 ? route.edges?.[0].relationType : undefined
  let number = nextNumber(route.edges || [])
  route.edges = route.operations.slice(1).map((step, index) => {
    const link = newLink(route.operations[index].nodeCode!, step.nodeCode!, number, relationType)
    const original = existing.get(linkKey(link))
    if (original) return original
    number += 10
    return link
  })
}

export function moveStep(route: ProcessRouteSavePayload, from: number, to: number) {
  if (from === to || !route.operations[from] || !route.operations[to]) return
  const sequential = isSimpleSequence(route)
  const [step] = route.operations.splice(from, 1)
  route.operations.splice(to, 0, step)
  renumber(route.operations)
  if (sequential) connectInOrder(route)
}

export function removeStep(route: ProcessRouteSavePayload, code: string, reconnect: boolean) {
  const index = route.operations.findIndex(step => step.nodeCode === code)
  if (index < 0) return
  const bridge = reconnect && isSimpleSequence(route)
  route.operations.splice(index, 1)
  if (bridge) connectInOrder(route)
  else route.edges = route.edges?.filter(link => link.fromNodeCode !== code && link.toNodeCode !== code) || []
}

export function insertStep(route: ProcessRouteSavePayload, step: DraftStep, options: {
  index?: number; point?: Point; onLink?: DraftLink; keepRule?: RuleSide
} = {}) {
  const links = route.edges || []
  const link = options.onLink && links.find(item => linkKey(item) === linkKey(options.onLink!))
  if (options.onLink && (!link || (hasLinkRule(link) && !options.keepRule))) return false
  const sequential = !options.point && !link && isSimpleSequence(route)
  const index = link ? route.operations.findIndex(n => n.nodeCode === link.toNodeCode) :
    options.index ?? route.operations.length
  if (options.point) {
    step.positionX = options.point.x
    step.positionY = options.point.y
  }
  route.operations.splice(index, 0, step)
  renumber(route.operations)
  if (link) {
    const keepBefore = options.keepRule !== 'after'
    const plainType = hasLinkRule(link) ? 'finish_to_start' : link.relationType
    const incoming = keepBefore ? { ...link, toNodeCode: step.nodeCode! } :
      newLink(link.fromNodeCode, step.nodeCode!, nextNumber(links), plainType)
    const outgoing = keepBefore ? newLink(step.nodeCode!, link.toNodeCode, nextNumber(links), plainType) :
      { ...link, fromNodeCode: step.nodeCode! }
    links.splice(links.indexOf(link), 1, incoming, outgoing)
  } else if (sequential) connectInOrder(route)
  return true
}

export function connectionError(route: ProcessRouteSavePayload, from: string, to: string) {
  if (from === to) return '工序不能连接自身'
  const links = route.edges || []
  if (links.some(e => e.fromNodeCode === from && e.toNodeCode === to)) return '这两个工序已连接'
  const next = new Map<string, string[]>()
  for (const link of links) {
    const children = next.get(link.fromNodeCode) || []
    children.push(link.toNodeCode)
    next.set(link.fromNodeCode, children)
  }
  const todo = [to], visited = new Set<string>()
  while (todo.length) {
    const node = todo.pop()!
    if (node === from) return '这条连接会形成循环'
    if (visited.has(node)) continue
    visited.add(node)
    todo.push(...(next.get(node) || []))
  }
  return ''
}

export function connectSteps(route: ProcessRouteSavePayload, from: string, to: string) {
  if (!route.operations.some(n => n.nodeCode === from) || !route.operations.some(n => n.nodeCode === to)) return
  const error = connectionError(route, from, to)
  if (error) return error
  const links = route.edges ??= []
  links.push(newLink(from, to, nextNumber(links)))
}
