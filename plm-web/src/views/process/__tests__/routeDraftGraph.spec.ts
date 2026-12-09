import { describe, expect, it } from 'vitest'
import type { ProcessRouteSavePayload } from '@/api/modules/process'
import { connectionError, connectSteps, insertStep, isSimpleSequence, moveStep, removeStep, type DraftStep, type DraftLink } from '../routeDraftGraph'

const step = (code: string): DraftStep => ({ nodeCode: code, processName: code, sequenceNo: 10, qualityRequirement: '' })
const blank = (): ProcessRouteSavePayload => ({ processName: '透甲', versionNo: 'V1', operations: [], edges: [] })
const endpoints = (links: DraftLink[]) => links.map(e => e.fromNodeCode + '>' + e.toNodeCode)

describe('product route draft used by the list and canvas', () => {
  it('inserts, reorders and removes steps in both local and imported sequential routes', () => {
    for (const type of ['finish_to_start', 'sequence']) {
      const route = blank()
      for (const name of ['A','B','C']) insertStep(route, step(name))
      route.edges!.forEach(e => { e.relationType = type })
      expect(isSimpleSequence(route)).toBe(true)
      moveStep(route, 1, 0)
      expect(endpoints(route.edges!)).toEqual(['B>A','A>C'])
      insertStep(route, step('D'), { onLink: route.edges![0], point: {x:220,y:48} })
      expect(endpoints(route.edges!)).toEqual(['B>D','D>A','A>C'])
      expect(route.operations[1]).toMatchObject({nodeCode:'D',positionX:220,positionY:48})
      removeStep(route, 'D', true)
      expect(route.edges!.map(e => e.relationType)).toEqual([type,type])
      expect(endpoints(route.edges!)).toEqual(['B>A','A>C'])
    }
  })
  it('places free nodes and preserves branching and conditional metadata when editing the list', () => {
    const route = blank()
    for (const name of ['A','B','C','D']) insertStep(route, step(name), {point:{x:50,y:100}})
    expect(route.edges).toEqual([])
    for (const [a,b] of [['A','B'],['A','C'],['B','D'],['C','D']]) connectSteps(route,a,b)
    Object.assign(route.edges![1],{condition:{color:'blue'},label:'蓝色',relationType:'start_to_start'})
    const original = structuredClone(route.edges!)
    moveStep(route,3,0)
    expect(route.edges).toEqual(original)
    expect(insertStep(route,step('E'),{onLink:route.edges![1]})).toBe(false)
    for (const side of ['before','after'] as const) {
      const copy=structuredClone(route)
      insertStep(copy,step('E'),{onLink:copy.edges![1],keepRule:side})
      const special = copy.edges!.filter(e => e.condition)
      expect(special).toEqual([{...original[1],...(side==='before'?{toNodeCode:'E'}:{fromNodeCode:'E'})}])
      expect(copy.edges).toEqual(expect.arrayContaining([original[0],original[2],original[3]]))
    }
    removeStep(route,'C',false)
    expect(endpoints(route.edges!)).toEqual(['A>B','B>D'])
  })
  it('rejects self, duplicate and cycle connections without modifying the accepted graph', () => {
    const route=blank()
    for (const name of ['A','B','C']) insertStep(route,step(name))
    const original=structuredClone(route.edges)
    for(const [a,b] of [['C','A'],['B','B'],['A','B']]) {
      expect(connectionError(route,a,b)).toBeTruthy()
      expect(connectSteps(route,a,b)).toBeTruthy()
    }
    expect(route.edges).toEqual(original)
  })
})
