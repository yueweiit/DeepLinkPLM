import { defineStore } from 'pinia'
import { ref } from 'vue'
import type { RouteLocationNormalizedLoaded, Router } from 'vue-router'

const storageKey = 'plm.engineering.workspace.v1'
export const WORKSPACE_HOME_PATH = '/dashboard'
export function clearSavedWorkspace() { sessionStorage.removeItem(storageKey) }
export function canCloseWorkspaceTab(key: string) { return key !== WORKSPACE_HOME_PATH }

export interface WorkTab { key: string; path: string; title: string; detail?:string; draftDirty?:boolean }
type Saved = { owner: number; tabs: WorkTab[]; drafts: Record<string, unknown> }

export const useWorkspace = defineStore('workspace', () => {
  const tabs = ref<WorkTab[]>([])
  const drafts = ref<Record<string, unknown>>({})
  let owner: number | undefined
  function persist() {
    if (owner) sessionStorage.setItem(storageKey, JSON.stringify({owner,tabs:tabs.value,drafts:drafts.value}))
  }
  function reset() {
    owner=undefined
    tabs.value=[]
    drafts.value={}
    clearSavedWorkspace()
  }
  function activate(id: number | undefined, router: Router, allowed: (permission?: string) => boolean) {
    if (owner===id) return
    const raw=sessionStorage.getItem(storageKey)
    owner=id; tabs.value=[]; drafts.value={}
    if (id && raw) {
      try {
        const saved=JSON.parse(raw) as Saved
        if (saved.owner===id && Array.isArray(saved.tabs)) {
          tabs.value=saved.tabs.filter(tab=>{
            if (typeof tab.path!=='string' || !tab.path.startsWith('/') || tab.path.startsWith('//')) return false
            const target=router.resolve(tab.path)
            return target.matched.length>0 && target.path===tab.key && allowed(target.meta.permission as string|undefined)
          })
          for(const tab of tabs.value) if(saved.drafts?.[tab.key]) drafts.value[tab.key]=saved.drafts[tab.key]
        }
      } catch { /* A superseded browser session starts with the current page. */ }
    }
    persist()
  }
  function visit(route: RouteLocationNormalizedLoaded) {
    if (!route.matched.length || route.path==='/login') return
    const key=route.path
    const tab=tabs.value.find(t=>t.key===key)
    const title=String(route.meta.title || route.name || route.path)
    if (tab) { tab.path=route.fullPath; tab.title=title }
    else tabs.value.push({key,path:route.fullPath,title})
    persist()
  }
  function hasUnsavedChanges(key:string) {
    return Boolean(drafts.value[key]) && tabs.value.find(tab => tab.key === key)?.draftDirty !== false
  }
  function saveDraft(key:string, value:unknown, dirty = true) {
    const tab = tabs.value.find(tab => tab.key === key)
    if(value!==undefined && !tab) return
    if(tab) tab.draftDirty = value !== undefined && !dirty ? false : undefined
    if(value===undefined) delete drafts.value[key]
    else drafts.value[key]=value
    persist()
  }
  function getDraft<T>(key:string): T | undefined {
    const value=drafts.value[key]
    return value===undefined ? undefined : JSON.parse(JSON.stringify(value)) as T
  }
  function label(key:string,detail:string) {
    const tab=tabs.value.find(t=>t.key===key)
    if(tab) {tab.detail=detail;persist()}
  }
  function removeTabs(keys: string[]) {
    const removed = new Set(keys.filter(canCloseWorkspaceTab))
    if (!removed.size) return
    tabs.value = tabs.value.filter(tab => !removed.has(tab.key))
    for (const key of removed) delete drafts.value[key]
    persist()
  }
  function remove(key:string) {
    removeTabs([key])
  }
  return {tabs,drafts,activate,visit,label,remove,removeTabs,reset,saveDraft,getDraft,hasUnsavedChanges}
})
