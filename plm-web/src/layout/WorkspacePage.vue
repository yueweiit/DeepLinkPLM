<script setup lang="ts">
import { computed, onActivated,onDeactivated, provide,ref } from 'vue'
import {workspaceOverlay} from './workspaceOverlay'
import { routeLocationKey, useRouter } from 'vue-router'
const props=defineProps<{path:string}>()
const router=useRouter()
const location=computed(()=>router.resolve(props.path))
// Keep background views bound to their own URL and query while another tab is active.
const scoped={...location.value} as unknown as import('vue-router').RouteLocationNormalizedLoaded
for(const key of Object.keys(scoped)) Object.defineProperty(scoped,key,{enumerable:true,get:()=>location.value[key as keyof typeof location.value]})
provide(routeLocationKey,scoped)
const host=ref<HTMLElement>(),active=ref(true)
onActivated(()=>{active.value=true})
onDeactivated(()=>{active.value=false})
provide(workspaceOverlay,{host,active})
</script>
<template><div class="workspace-page"><div ref="host" class="workspace-portals"/><slot v-if="host"/></div></template>
<style scoped>.workspace-page,.workspace-portals{display:contents}</style>
