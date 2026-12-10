import { defineComponent,h,inject, type InjectionKey,type Ref,type Component } from 'vue'
import { ElDialog,ElDrawer } from 'element-plus'

export const workspaceOverlay:InjectionKey<{host:Ref<HTMLElement|undefined>;active:Ref<boolean>}>=Symbol('workspace-overlay')

// A dialog teleported to document.body survives page deactivation. Anchor it to its tab,
// and release the modal focus trap and scroll lock while the page is in the background.
function scopedOverlay(base:Component) {
  return defineComponent({inheritAttrs:false,setup(_,ctx) {
    const page=inject(workspaceOverlay,null)
    return ()=>!page || page.active.value
      ? h(base,page?.host.value ? {...ctx.attrs,appendTo:page.host.value} : ctx.attrs,ctx.slots)
      : null
  }})
}
export const WorkspaceDialog=scopedOverlay(ElDialog)
export const WorkspaceDrawer=scopedOverlay(ElDrawer)
