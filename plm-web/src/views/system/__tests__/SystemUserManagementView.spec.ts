import { mount, flushPromises, type DOMWrapper } from '@vue/test-utils'
import ElementPlus, { ElCheckbox, ElMessageBox, ElSelect, ElTabs } from 'element-plus'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import { useUserStore } from '@/stores/user'
import type { OrganizationAccount, RoleDefinition } from '@/api/modules/rolePermissions'
import SystemUserManagementView from '../SystemUserManagementView.vue'
import SystemRoleManagementView from '../SystemRoleManagementView.vue'

const api = vi.hoisted(() => ({
  getOrganizationAccounts: vi.fn(), getRoleDefinitions: vi.fn(), getAccountRoles: vi.fn(),
  saveAccountConfiguration: vi.fn(), getRoleCatalog: vi.fn(),
  getRoleMembers: vi.fn(), saveRoleMembers: vi.fn(), saveRoleDefinition: vi.fn(), deleteRoleDefinition: vi.fn(),
}))
const language = vi.hoisted(() => ({ saveUserLanguage: vi.fn() }))
vi.mock('@/api/modules/rolePermissions', async importOriginal => ({
  ...await importOriginal<typeof import('@/api/modules/rolePermissions')>(), ...api,
}))
vi.mock('@/api/modules/pilot', () => language)

const account: OrganizationAccount = {
  userId: 10, username: 'finance01', displayName: '财务负责人', departmentName: '财务',
  status: 'active', accountType: 'internal', preferredLanguage: 'zh-CN', dingtalkUserId: null,
  version: 7,
  roles: [{ roleId: 2, name: '财务' }],
}
const finance: RoleDefinition = {
  roleId: 2, name: '财务', accountType: 'internal', builtInCode: 'finance',
  dataScope: { mode: 'assigned', objects: [] }, moduleScopes: {}, version: 3,
  permissions: ['finance:read'], responsibilities: [],
}
const reader: RoleDefinition = { ...finance, roleId: 3, name: '项目只读', builtInCode: null, permissions: ['project:view'] }
const assignments = {
  userId: 10, version: 7, assignments: [{ roleId: 2, scope: null }],
}
const cleanup: (() => void)[] = []
function show<T extends typeof SystemUserManagementView | typeof SystemRoleManagementView>(component: T) {
  const wrapper = mount(component, { global: { plugins: [ElementPlus] } })
  cleanup.push(() => wrapper.unmount())
  return wrapper
}
function button(wrapper: ReturnType<typeof show>, label: string) {
  const control = wrapper.findAll('button').find((node: DOMWrapper<HTMLButtonElement>) => node.text() === label)
  if (!control) throw new Error('Missing button ' + label)
  return control
}
function accountField(wrapper: ReturnType<typeof show>, label: string) {
  const field = wrapper.findAll('.el-form-item')
    .find((node: DOMWrapper<Element>) => node.find('.el-form-item__label').text() === label)
  if (!field) throw new Error('Missing account field ' + label)
  return field.get('input')
}
function permissionCheckbox(wrapper: ReturnType<typeof show>, label: string) {
  const field = wrapper.findAll('.matrix-check').find((node: DOMWrapper<Element>) => node.text() === label)
  if (!field) throw new Error('Missing role permission ' + label)
  return field.get('input[type="checkbox"]')
}

beforeEach(() => {
  vi.clearAllMocks()
  setActivePinia(createPinia())
  useUserStore().permissions = ['*']
  api.getOrganizationAccounts.mockResolvedValue([account])
  api.getRoleDefinitions.mockResolvedValue([finance, reader])
  api.getAccountRoles.mockResolvedValue(assignments)
  api.saveAccountConfiguration.mockResolvedValue({ userId: 10 })
  api.getRoleCatalog.mockResolvedValue({
    modules: [
      { key: 'finance', navigation: '费用管理', name: '项目费用', actions: ['finance:read', 'finance:write'], objects: ['product'] },
      { key: 'system', navigation: '系统管理', name: '账号、角色与系统配置', actions: ['admin:log'], objects: [] },
    ],
    actions: { internal: ['finance:read', 'finance:write', 'admin:log'] },
    responsibilities: { internal: [] },
  })
  api.getRoleMembers.mockResolvedValue({ role: finance, members: [] })
  api.saveRoleMembers.mockResolvedValue({ role: { ...finance, version: 4 }, members: [{ ...account, scope: null }] })
})
afterEach(() => {
  cleanup.splice(0).forEach(fn => fn())
  vi.restoreAllMocks()
})

describe('组织账号', () => {
  it('updates only the signed-in account default language when its profile changes', async () => {
    api.getOrganizationAccounts.mockResolvedValue([{ ...account }, { ...account, userId: 11, displayName: '其他账号' }])
    const store = useUserStore()
    store.profile = { userId: 10, userName: '财务负责人', roleName: '财务', department: '财务', preferredLanguage: 'zh-CN' }
    const wrapper = show(SystemUserManagementView)
    await flushPromises()
    store.profile = { ...store.profile, preferredLanguage: 'es' }
    await flushPromises()
    expect((wrapper.get('select[aria-label="默认语言 财务负责人"]').element as HTMLSelectElement).value).toBe('es')
    expect((wrapper.get('select[aria-label="默认语言 其他账号"]').element as HTMLSelectElement).value).toBe('zh-CN')
    expect(api.getOrganizationAccounts).toHaveBeenCalledTimes(1)
    expect(language.saveUserLanguage).not.toHaveBeenCalled()
  })

  it('saves another account language through the existing preference endpoint', async () => {
    api.getOrganizationAccounts.mockResolvedValue([{ ...account }])
    language.saveUserLanguage.mockResolvedValue({ preferredLanguage: 'es' })
    const wrapper = show(SystemUserManagementView)
    await flushPromises()
    const select = wrapper.get('select[aria-label="默认语言 财务负责人"]')
    await select.setValue('es')
    await flushPromises()
    expect(language.saveUserLanguage).toHaveBeenCalledWith(10, 'es', 'zh-CN')
    expect((select.element as HTMLSelectElement).value).toBe('es')
    expect(api.saveAccountConfiguration).not.toHaveBeenCalled()
  })

  it('assigns two roles with independent member ranges', async () => {
    const wrapper = show(SystemUserManagementView)
    await flushPromises()
    await button(wrapper, '编辑').trigger('click')
    await flushPromises()
    const select = wrapper.findAllComponents(ElSelect).find(node => node.props('multiple'))!
    select.vm.$emit('update:modelValue', [2, 3])
    await flushPromises()
    const narrowing = wrapper.findAllComponents(ElCheckbox).find(node => node.text() === '缩小此账号的数据范围')!
    await narrowing.get('input').setValue(true)
    await button(wrapper, '保存').trigger('click')
    await flushPromises()
    expect(api.saveAccountConfiguration).toHaveBeenCalledWith(10, {
      beforeVersion: 7, account: null,
      roles: {
        assignments: [{ roleId: 2, scope: { mode: 'assigned', objects: [] } }, { roleId: 3, scope: null }],
      },
    })
  })

  it('edits account details and roles in one form and submits both on save', async () => {
    const wrapper = show(SystemUserManagementView)
    await flushPromises()
    expect(wrapper.findAll('button').filter(node => node.text() === '编辑')).toHaveLength(1)
    await button(wrapper, '编辑').trigger('click')
    await flushPromises()
    expect(wrapper.findComponent(ElTabs).exists()).toBe(false)
    const form = wrapper.get('form.account-editor')
    expect(form.find('[aria-label="角色"]').exists()).toBe(true)
    await accountField(wrapper, '姓名').setValue('财务主管')
    const roles = wrapper.findAllComponents(ElSelect).find(node => node.props('multiple'))!
    roles.vm.$emit('update:modelValue', [2, 3])
    await button(wrapper, '保存').trigger('click')
    await flushPromises()
    expect(api.saveAccountConfiguration).toHaveBeenCalledExactlyOnceWith(10, {
      beforeVersion: 7,
      account: expect.objectContaining({ displayName: '财务主管' }),
      roles: { assignments: [{ roleId: 2, scope: null }, { roleId: 3, scope: null }] },
    })
  })

  it('can assign roles before creating an account', async () => {
    api.saveAccountConfiguration.mockResolvedValue({ userId: 11 })
    const wrapper = show(SystemUserManagementView)
    await flushPromises()
    await button(wrapper, '新增账号').trigger('click')
    await accountField(wrapper, '登录账号').setValue('staff11')
    await accountField(wrapper, '姓名').setValue('新成员')
    await accountField(wrapper, '部门 / 公司').setValue('财务')
    await wrapper.get('input[type="password"]').setValue('staff11-test-pass')
    const roles = wrapper.findAllComponents(ElSelect).find(node => node.props('multiple'))!
    roles.vm.$emit('update:modelValue', [3])
    await button(wrapper, '保存').trigger('click')
    await flushPromises()
    expect(api.saveAccountConfiguration).toHaveBeenCalledExactlyOnceWith(null, {
      beforeVersion: null,
      account: expect.objectContaining({ username: 'staff11' }),
      roles: { assignments: [{ roleId: 3, scope: null }] },
    })
    expect(api.getAccountRoles).not.toHaveBeenCalled()
  })
})

describe('角色权限', () => {
  it('saves actions independently of member editing', async () => {
    const wrapper = show(SystemRoleManagementView)
    api.saveRoleDefinition.mockResolvedValue({ ...finance, permissions: ['finance:read', 'finance:write'], version: 4 })
    await flushPromises()
    await permissionCheckbox(wrapper, '编辑金额').setValue(true)
    await button(wrapper, '保存权限').trigger('click')
    await flushPromises()
    expect(api.saveRoleDefinition).toHaveBeenCalledWith(2, expect.objectContaining({
      beforeVersion: 3, permissions: ['finance:read', 'finance:write'],
    }))
    expect(api.saveRoleMembers).not.toHaveBeenCalled()
  })

  it('saves a system permission using the same permission matrix', async () => {
    const wrapper = show(SystemRoleManagementView)
    api.saveRoleDefinition.mockResolvedValue({ ...finance, permissions: ['finance:read', 'admin:log'], version: 4 })
    await flushPromises()
    const checkbox = permissionCheckbox(wrapper, '查看系统日志')
    expect((checkbox.element as HTMLInputElement).disabled).toBe(false)
    await checkbox.setValue(true)
    await button(wrapper, '保存权限').trigger('click')
    await flushPromises()
    expect(api.saveRoleDefinition).toHaveBeenCalledWith(2, expect.objectContaining({
      permissions: ['finance:read', 'admin:log'],
    }))
  })

  it('opens the module overrides on demand', async () => {
    const wrapper = show(SystemRoleManagementView)
    await flushPromises()
    const details = wrapper.get('details.module-overrides')
    expect(details.find('.module-override').exists()).toBe(false)
    const detailsElement = details.element as HTMLDetailsElement
    detailsElement.open = true
    await details.trigger('toggle')
    expect(details.find('.module-override').exists()).toBe(true)
    expect(details.text()).toContain('各模块默认沿用上方数据范围')
  })

  it('deletes a selected role with its current version and keeps the administrator role available', async () => {
    const administrator: RoleDefinition = { ...finance, roleId: 1, name: '管理员', accountType: 'administrator',
      builtInCode: 'administrator', permissions: ['*'] }
    api.getRoleDefinitions.mockResolvedValue([administrator, finance])
    api.deleteRoleDefinition.mockResolvedValue(undefined)
    vi.spyOn(ElMessageBox, 'confirm').mockResolvedValue(Object.assign('confirm' as const, { value: '', action: 'confirm' as const }))
    const wrapper = show(SystemRoleManagementView)
    await flushPromises()
    expect(wrapper.findAll('button').some((node: DOMWrapper<HTMLButtonElement>) => node.text() === '删除角色')).toBe(false)
    await button(wrapper, '财务').trigger('click')
    await button(wrapper, '删除角色').trigger('click')
    await flushPromises()
    expect(api.deleteRoleDefinition).toHaveBeenCalledExactlyOnceWith(2, 3)
    expect(wrapper.findAll('.role-list__item').map((node: DOMWrapper<Element>) => node.text())).toEqual(['管理员'])
  })

  it('can add an eligible account from the role members tab', async () => {
    const wrapper = show(SystemRoleManagementView)
    await flushPromises()
    wrapper.getComponent(ElTabs).vm.$emit('update:modelValue', 'members')
    await flushPromises()
    const select = wrapper.findAllComponents(ElSelect).find(node => node.props('multiple'))!
    select.vm.$emit('update:modelValue', [10])
    await flushPromises()
    await button(wrapper, '添加成员').trigger('click')
    await flushPromises()
    expect(api.saveRoleMembers).toHaveBeenCalledWith(2, { beforeVersion: 3, upsert: [{ userId: 10, scope: null }], remove: [] })
    expect(wrapper.text()).toContain(account.username)
    expect(api.saveAccountConfiguration).not.toHaveBeenCalled()
  })
})
