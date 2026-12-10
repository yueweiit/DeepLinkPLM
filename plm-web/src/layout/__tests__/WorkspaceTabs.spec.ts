import { afterEach,expect,it } from 'vitest'
import { createPinia,setActivePinia } from 'pinia'
import { createMemoryHistory,createRouter } from 'vue-router'
import { useWorkspace } from '@/stores/workspace'

afterEach(()=>sessionStorage.clear())
it('restores each engineering document independently and clears drafts on change of user',async()=>{
  const router=createRouter({history:createMemoryHistory(),routes:[
    {path:'/bom-templates/:productId/recipe/:document',component:{}},
    {path:'/processes/author/:productId/:document?',component:{}}
  ]})
  const paths=['/bom-templates/51/recipe/color-598-100','/bom-templates/51/recipe/color-599-101',
    '/processes/author/51/for-color-598-100','/processes/author/51/for-color-599-101']
  setActivePinia(createPinia())
  const initial=useWorkspace();initial.activate(1,router,()=>true)
  for(const [i,path] of paths.entries()){
    await router.push(path);initial.visit(router.currentRoute.value)
    initial.saveDraft(path,{name:'草稿'+i,quantity:'0.01234567'})
  }
  initial.saveDraft(paths[3], {mode:'canvas'}, false)
  setActivePinia(createPinia())
  const restored=useWorkspace();restored.activate(1,router,()=>true)
  expect(restored.tabs.map(t=>t.key)).toEqual(paths)
  expect(restored.getDraft(paths[2])).toEqual({name:'草稿2',quantity:'0.01234567'})
  expect(restored.getDraft(paths[3])).toEqual({mode:'canvas'})
  expect(restored.hasUnsavedChanges(paths[3])).toBe(false)
  expect(restored.hasUnsavedChanges(paths[2])).toBe(true)
  restored.saveDraft(paths[3],{mode:'canvas',name:'注塑'})
  expect(restored.hasUnsavedChanges(paths[3])).toBe(true)
  restored.remove(paths[2]);expect(restored.getDraft(paths[2])).toBeUndefined()
  restored.activate(2,router,()=>true)
  expect(restored.tabs).toEqual([]);expect(restored.drafts).toEqual({})
})
