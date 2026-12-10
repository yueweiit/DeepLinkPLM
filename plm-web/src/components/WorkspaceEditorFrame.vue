<script setup lang="ts">
defineProps<{modelValue:boolean;title?:string}>()
</script>
<template><section v-if="modelValue" class="editor-frame"><header><slot name="header">{{title}}</slot></header><slot/><footer><slot name="footer"/></footer></section></template>
<style scoped>
.editor-frame{min-width:0;background:var(--el-bg-color);border:1px solid var(--el-border-color-light);border-radius:6px;padding:16px}
.editor-frame>header{font-weight:600;margin-bottom:12px}.editor-frame>footer{display:flex;justify-content:flex-end;gap:8px;margin-top:14px}
</style>
