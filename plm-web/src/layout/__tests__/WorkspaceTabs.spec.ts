import { DOMWrapper, flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import { ElMessageBox } from 'element-plus'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { createPinia,setActivePinia } from 'pinia'
import { createMemoryHistory,createRouter } from 'vue-router'
import { useWorkspace } from '@/stores/workspace'
import WorkspaceTabs from '../WorkspaceTabs.vue'

let wrapper: VueWrapper | undefined
afterEach(() => {
  wrapper?.unmount()
  wrapper = undefined
  sessionStorage.clear()
  vi.restoreAllMocks()
})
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

async function openWorkspace(dashboardAllowed = true) {
  const pinia = createPinia()
  const paths = ['/dashboard', '/projects', '/molds', '/samples']
  const router = createRouter({ history: createMemoryHistory(), routes: paths.map(path => ({
    path, component: { template: '<div />' },
  })) })
  router.beforeEach(to => to.path === '/dashboard' && !dashboardAllowed ? '/projects' : true)
  const workspace = useWorkspace(pinia)
  workspace.activate(1, router, () => true)
  router.afterEach((to, _from, failure) => { if (!failure) workspace.visit(to) })
  for (const path of dashboardAllowed ? paths : paths.slice(1)) await router.push(path)
  const view = mount(WorkspaceTabs, {
    attachTo: document.body,
    global: { plugins: [pinia, router], stubs: { ElIcon: true } },
  })
  wrapper = view
  const buttons = view.findAll<HTMLButtonElement>('button[aria-haspopup="menu"]')
  const dashboard = dashboardAllowed ? buttons.shift() : undefined
  return { router, workspace, buttons, dashboard }
}

function menuAction(label: string) {
  const actions = Array.from(document.querySelectorAll<HTMLButtonElement>('[role="menuitem"]'))
  const action = actions.find(item => item.textContent?.trim() === label)
  expect(action, label).toBeDefined()
  return new DOMWrapper(action!)
}

describe('workspace tab context menu', () => {
  it('keeps the dashboard open even when it is directly targeted for closing', async () => {
    const { workspace, dashboard } = await openWorkspace()
    expect(dashboard!.element.parentElement!.querySelector('.close')).toBeNull()
    await dashboard!.trigger('contextmenu', { button: 2 })
    expect(menuAction('关闭当前').element.disabled).toBe(true)

    workspace.remove('/dashboard')
    expect(workspace.tabs[0].key).toBe('/dashboard')
  })

  it('keeps the right-clicked tab and its draft when closing the others', async () => {
    const { router, workspace, buttons } = await openWorkspace()
    workspace.saveDraft('/molds', { note: 'kept' })
    const confirm = vi.spyOn(ElMessageBox, 'confirm')

    await buttons[1].trigger('contextmenu', { button: 2 })
    expect(router.currentRoute.value.path).toBe('/samples')
    await menuAction('关闭其他').trigger('click')
    await flushPromises()

    expect(router.currentRoute.value.path).toBe('/molds')
    expect(workspace.tabs.map(tab => tab.key)).toEqual(['/dashboard', '/molds'])
    expect(workspace.getDraft('/molds')).toEqual({ note: 'kept' })
    expect(confirm).not.toHaveBeenCalled()
  })

  it.each([
    ['关闭左侧', '/samples', ['/dashboard', '/molds', '/samples']],
    ['关闭右侧', '/molds', ['/dashboard', '/projects', '/molds']],
  ] as const)('applies %s relative to the tab that opened the menu', async (label, path, remaining) => {
    const { router, workspace, buttons } = await openWorkspace()
    await buttons[1].trigger('contextmenu', { button: 2 })
    await menuAction(label).trigger('click')
    await flushPromises()

    expect(router.currentRoute.value.path).toBe(path)
    expect(workspace.tabs.map(tab => tab.key)).toEqual(remaining)
  })

  it('leaves the dashboard active when closing the other tabs to the left of the clicked tab', async () => {
    const { router, workspace, buttons } = await openWorkspace()
    await router.push('/dashboard')
    await buttons[0].trigger('contextmenu', { button: 2 })
    expect(menuAction('关闭左侧').element.disabled).toBe(true)

    await buttons[1].trigger('contextmenu', { button: 2 })
    await menuAction('关闭左侧').trigger('click')
    await flushPromises()

    expect(router.currentRoute.value.path).toBe('/dashboard')
    expect(workspace.tabs.map(tab => tab.key)).toEqual(['/dashboard', '/molds', '/samples'])
  })

  it('confirms once for multiple unsaved drafts and leaves all tabs intact if cancelled', async () => {
    const { router, workspace, buttons } = await openWorkspace()
    const home = workspace.tabs[0]
    workspace.saveDraft('/projects', { note: 'first' })
    workspace.saveDraft('/molds', { note: 'second' })
    const confirm = vi.spyOn(ElMessageBox, 'confirm').mockRejectedValueOnce('cancel')
      .mockResolvedValueOnce(Object.assign('confirm' as const, { value: '', action: 'confirm' as const }))

    await buttons[1].trigger('contextmenu', { button: 2 })
    await menuAction('关闭全部').trigger('click')
    await flushPromises()
    expect(workspace.tabs).toHaveLength(4)
    expect(workspace.getDraft('/projects')).toEqual({ note: 'first' })
    expect(router.currentRoute.value.path).toBe('/samples')
    expect(confirm).toHaveBeenCalledTimes(1)

    await buttons[1].trigger('contextmenu', { button: 2 })
    await menuAction('关闭全部').trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.path).toBe('/dashboard')
    expect(workspace.tabs.map(tab => tab.key)).toEqual(['/dashboard'])
    expect(workspace.tabs[0]).toBe(home)
    expect(workspace.drafts).toEqual({})
    expect(confirm).toHaveBeenCalledTimes(2)
  })

  it('keeps the accessible landing tab when the dashboard redirects to the current page', async () => {
    const { router, workspace, buttons } = await openWorkspace(false)
    await router.push('/projects')
    await buttons[0].trigger('contextmenu', { button: 2 })
    expect(menuAction('关闭左侧').element.disabled).toBe(true)
    await menuAction('关闭全部').trigger('click')
    await flushPromises()

    expect(router.currentRoute.value.path).toBe('/projects')
    expect(workspace.tabs.map(tab => tab.key)).toEqual(['/projects'])
  })

  it('preserves the tabs when a route guard stops the active page from closing', async () => {
    const { router, workspace, buttons } = await openWorkspace()
    router.beforeEach(() => false)
    await buttons[1].trigger('contextmenu', { button: 2 })
    await menuAction('关闭其他').trigger('click')
    await flushPromises()

    expect(router.currentRoute.value.path).toBe('/samples')
    expect(workspace.tabs.map(tab => tab.key)).toEqual(['/dashboard', '/projects', '/molds', '/samples'])
  })

  it('dismisses the menu by keyboard or by clicking outside', async () => {
    const { buttons } = await openWorkspace()
    await buttons[0].trigger('keydown', { key: 'F10', shiftKey: true })
    const current = menuAction('关闭当前')
    expect(document.activeElement).toBe(current.element)
    await current.trigger('keydown', { key: 'Escape' })
    expect(document.querySelector('[role="menu"]')).toBeNull()
    expect(document.activeElement).toBe(buttons[0].element)

    await buttons[1].trigger('contextmenu', { button: 2 })
    await new DOMWrapper(document.body).trigger('pointerdown')
    expect(document.querySelector('[role="menu"]')).toBeNull()
  })
})
