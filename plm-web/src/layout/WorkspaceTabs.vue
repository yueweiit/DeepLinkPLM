<script setup lang="ts">
import { Close } from '@element-plus/icons-vue'
import { useEventListener } from '@vueuse/core'
import { ElMessageBox } from 'element-plus'
import { computed, nextTick, ref, shallowRef, watch } from 'vue'
import { isNavigationFailure, NavigationFailureType, useRoute, useRouter } from 'vue-router'
import { canCloseWorkspaceTab, useWorkspace, WORKSPACE_HOME_PATH, type WorkTab } from '@/stores/workspace'
import { t } from '@/locales'

const workspace = useWorkspace()
const route = useRoute()
const router = useRouter()
const menuPanel = ref<HTMLElement>()
const menu = shallowRef<{ tab: WorkTab; trigger: HTMLButtonElement | null; x: number; y: number }>()
let closing = false

function canClose(tab: WorkTab) {
  return canCloseWorkspaceTab(tab.key)
}

function closeCurrent(tab: WorkTab, index: number) {
  const neighbor = workspace.tabs[index - 1] ?? workspace.tabs[index + 1]
  return {
    tabs: canClose(tab) ? [tab] : [],
    nextPath: tab.key === route.path ? neighbor?.path ?? WORKSPACE_HOME_PATH : undefined,
  }
}

const menuOptions = computed(() => {
  const tab = menu.value?.tab
  if (!tab) return []
  const tabs = workspace.tabs
  const index = tabs.indexOf(tab)
  if (index === -1) return []
  const left = tabs.slice(0, index).filter(canClose)
  const right = tabs.slice(index + 1).filter(canClose)
  const home = tabs.find(item => item.key === WORKSPACE_HOME_PATH)
  return [
    { label: '关闭当前', ...closeCurrent(tab, index) },
    { label: '关闭其他', tabs: [...left, ...right], nextPath: tab.path },
    { label: '关闭左侧', tabs: left, nextPath: left.some(item => item.key === route.path) ? tab.path : undefined },
    { label: '关闭右侧', tabs: right, nextPath: right.some(item => item.key === route.path) ? tab.path : undefined },
    { label: '关闭全部', tabs: tabs.filter(canClose), nextPath: home?.path ?? WORKSPACE_HOME_PATH },
  ]
})

async function closeTabs({ tabs, nextPath }: ReturnType<typeof closeCurrent>) {
  if (closing || !tabs.length) return
  const startingPath = route.fullPath
  closing = true
  try {
    if (tabs.some(tab => workspace.hasUnsavedChanges(tab.key))) {
      try {
        await ElMessageBox.confirm(t('关闭并丢弃未保存的更改？'), t('关闭标签'), { type: 'warning' })
      } catch { return }
    }
    if (route.fullPath !== startingPath || tabs.some(tab => !workspace.tabs.includes(tab))) return
    if (nextPath && nextPath !== route.fullPath) {
      const failure = await router.push(nextPath)
      if (failure && !isNavigationFailure(failure, NavigationFailureType.duplicated)) return
    }
    workspace.removeTabs(tabs.filter(tab => tab.key !== route.path && workspace.tabs.includes(tab)).map(tab => tab.key))
  } finally {
    closing = false
  }
}

async function openMenu(event: MouseEvent | KeyboardEvent, tab: WorkTab) {
  const keyboard = 'key' in event
  if (keyboard && event.key !== 'ContextMenu' && !(event.shiftKey && event.key === 'F10')) return
  event.preventDefault()
  if (closing) return
  const trigger = (event.currentTarget as HTMLElement).querySelector('button')
  const bounds = trigger?.getBoundingClientRect()
  const opened = {
    tab, trigger,
    x: keyboard ? bounds?.left ?? 0 : event.clientX,
    y: keyboard ? bounds?.bottom ?? 0 : event.clientY,
  }
  menu.value = opened

  await nextTick()
  const panel = menuPanel.value
  if (!panel || menu.value !== opened) return
  const { width, height } = panel.getBoundingClientRect()
  menu.value = {
    ...opened,
    x: Math.max(4, Math.min(opened.x, window.innerWidth - width - 4)),
    y: Math.max(4, Math.min(opened.y, window.innerHeight - height - 4)),
  }
  const focusTarget = panel.querySelector<HTMLButtonElement>('button:not(:disabled)') ?? panel
  focusTarget.focus({ preventScroll: true })
}

function dismissMenu(restoreFocus = false) {
  const trigger = menu.value?.trigger
  menu.value = undefined
  if (restoreFocus) trigger?.focus({ preventScroll: true })
}

function handleMenuKey(event: KeyboardEvent) {
  if (event.key === 'Escape' || event.key === 'Tab') {
    if (event.key === 'Escape') event.preventDefault()
    dismissMenu(true)
    return
  }
  const panel = menuPanel.value
  if (!panel || !['ArrowUp', 'ArrowDown', 'Home', 'End'].includes(event.key)) return
  event.preventDefault()
  const items = Array.from(panel.querySelectorAll<HTMLButtonElement>('button:not(:disabled)'))
  const index = items.findIndex(item => item === document.activeElement)
  const next = {
    ArrowDown: items[(index + 1) % items.length],
    ArrowUp: items[(Math.max(index, 0) - 1 + items.length) % items.length],
    Home: items[0],
    End: items[items.length - 1],
  }
  next[event.key as keyof typeof next]?.focus({ preventScroll: true })
}

async function chooseOption(option: ReturnType<typeof closeCurrent>) {
  dismissMenu(true)
  await closeTabs(option)
}

useEventListener(document, 'pointerdown', event => {
  if (menu.value && !menuPanel.value?.contains(event.target as Node)) dismissMenu()
}, { capture: true })
useEventListener(window, 'resize', () => dismissMenu())
watch(() => route.fullPath, () => dismissMenu())
</script>
<template>
  <nav class="work-tabs" :aria-label="t('已打开的页面')" @scroll.passive="dismissMenu()">
    <div v-for="(tab, index) in workspace.tabs" :key="tab.key" :class="{ current: route.path === tab.key }"
      @contextmenu="openMenu($event, tab)" @keydown="openMenu($event, tab)">
      <button type="button" :aria-current="route.path === tab.key ? 'page' : undefined" aria-haspopup="menu"
        :aria-expanded="menu?.tab === tab" @click="router.push(tab.path)">
        {{ t(tab.title) }}{{ tab.detail ? ' · ' + tab.detail : '' }}<span v-if="workspace.hasUnsavedChanges(tab.key)" :aria-label="t('未保存')"> ·</span>
      </button>
      <button v-if="canClose(tab)" class="close" type="button" :aria-label="t('关闭标签') + ' ' + t(tab.title)"
        @click="closeTabs(closeCurrent(tab, index))"><el-icon><Close /></el-icon></button>
    </div>
  </nav>
  <Teleport to="body">
    <div v-if="menu && menuOptions.length" ref="menuPanel" class="work-tabs-menu" role="menu" tabindex="-1"
      :aria-label="t('页签操作')" :style="{ left: `${menu.x}px`, top: `${menu.y}px` }"
      @contextmenu.prevent @keydown="handleMenuKey">
      <button v-for="option in menuOptions" :key="option.label" role="menuitem" type="button" tabindex="-1"
        :disabled="!option.tabs.length" @click="chooseOption(option)">{{ t(option.label) }}</button>
    </div>
  </Teleport>
</template>
<style scoped>
.work-tabs{display:flex;align-items:stretch;gap:4px;overflow-x:auto;flex:none;padding:4px 12px 0;background:var(--el-bg-color);border-bottom:1px solid var(--el-border-color-light)}
.work-tabs div{display:flex;align-items:center;flex:none;border-bottom:2px solid transparent}
.work-tabs .current{color:var(--el-color-primary);border-color:currentColor}
.work-tabs button{display:inline-flex;align-items:center;gap:3px;cursor:pointer;color:inherit;background:transparent;border:0;padding:6px 8px;font:inherit;font-size:12px}
.work-tabs .close{padding:5px;color:var(--el-text-color-secondary)}
.work-tabs-menu {
  position: fixed;
  z-index: var(--el-index-popper);
  min-width: 144px;
  max-width: calc(100vw - 8px);
  max-height: calc(100dvh - 8px);
  overflow: auto;
  padding: 4px;
  border: 1px solid var(--el-border-color-light);
  border-radius: var(--el-border-radius-base);
  background: var(--el-bg-color-overlay);
  box-shadow: var(--el-box-shadow-light);
}
.work-tabs-menu button {
  display: block;
  width: 100%;
  padding: 7px 12px;
  border: 0;
  border-radius: var(--el-border-radius-small);
  background: transparent;
  color: var(--el-text-color-regular);
  font: inherit;
  font-size: 12px;
  text-align: start;
  cursor: pointer;
}
.work-tabs-menu button:not(:disabled):is(:hover, :focus-visible) {
  background: var(--el-color-primary-light-9);
  color: var(--el-color-primary);
}
.work-tabs-menu button:disabled {
  color: var(--el-text-color-disabled);
  cursor: default;
}
</style>
