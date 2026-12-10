<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { t } from '@/locales'
import { scopeNames, scopeObjectNames, searchRoleScope, rolePermissionError,
  type RoleScope, type ScopeMode, type ScopeObjectType } from '@/api/modules/rolePermissions'

const scope = defineModel<RoleScope>({ required: true })
const props = defineProps<{ allowAll?: boolean; disabled?: boolean; objectTypes?: ScopeObjectType[] }>()
const types = computed(() => props.objectTypes ?? Object.keys(scopeObjectNames) as ScopeObjectType[])
const modes = computed(() => (Object.keys(scopeNames) as ScopeMode[]).filter(mode => props.allowAll || mode !== 'all'))
const entityType = ref<ScopeObjectType>('product')
const keyword = ref('')
const choice = ref<number>()
const loading = ref(false)
const error = ref('')
const options = ref<{ id: number; label: string }[]>([])
const labels = ref<Record<string,string>>({})
let searchVersion = 0

watch(types, values => { if (!values.includes(entityType.value)) entityType.value = values[0] ?? 'product' }, { immediate: true })
watch(entityType, () => {
  searchVersion++
  choice.value = undefined
  options.value = []
  keyword.value = ''
  error.value = ''
  loading.value = false
})

function setMode(mode: ScopeMode) {
  scope.value = { mode, objects: mode === 'selected' ? scope.value.objects : [] }
}
async function search() {
  const version = ++searchVersion
  loading.value = true
  error.value = ''
  choice.value = undefined
  try {
    const found = await searchRoleScope(entityType.value, keyword.value.trim())
    if (version === searchVersion) options.value = found
  } catch (cause) {
    if (version === searchVersion) error.value = rolePermissionError(cause, t('查询失败'))
  } finally {
    if (version === searchVersion) loading.value = false
  }
}
function add() {
  const option = options.value.find(item => item.id === choice.value)
  if (!option) return
  const object = { entityType: entityType.value, entityId: option.id }
  if (scope.value.objects.some(item => item.entityType === object.entityType && item.entityId === object.entityId)) return
  labels.value[`${object.entityType}:${object.entityId}`] = option.label
  scope.value = { ...scope.value, objects: [...scope.value.objects, object] }
  choice.value = undefined
}
function remove(index: number) {
  scope.value = { ...scope.value, objects: scope.value.objects.filter((_, i) => i !== index) }
}
</script>

<template>
  <div class="role-scope">
    <el-radio-group :model-value="scope.mode" :disabled="disabled" @update:model-value="(value: ScopeMode) => setMode(value)">
      <el-radio v-for="mode in modes" :key="mode" :value="mode">{{ t(scopeNames[mode]) }}</el-radio>
    </el-radio-group>
    <div v-if="scope.mode === 'selected'" class="role-scope__objects">
      <div class="role-scope__search">
        <el-select v-model="entityType" :disabled="disabled" :aria-label="t('业务对象类型')">
          <el-option v-for="type in types" :key="type" :value="type" :label="t(scopeObjectNames[type])" />
        </el-select>
        <el-input v-model="keyword" :disabled="disabled" :placeholder="t('搜索名称或编码')" @keyup.enter="search" />
        <el-button :loading="loading" :disabled="disabled" @click="search">{{ t('查询') }}</el-button>
      </div>
      <div class="role-scope__choice">
        <el-select v-model="choice" :disabled="disabled" filterable :placeholder="t('选择业务对象')">
          <el-option v-for="option in options" :key="option.id" :value="option.id" :label="option.label" />
        </el-select>
        <el-button :disabled="disabled || choice == null" @click="add">{{ t('添加') }}</el-button>
      </div>
      <el-alert v-if="error" :title="error" type="error" :closable="false" />
      <div v-if="scope.objects.length" class="role-scope__tags">
        <el-tag v-for="(object, index) in scope.objects" :key="`${object.entityType}:${object.entityId}`"
          effect="plain" :closable="!disabled" @close="remove(index)">
          {{ labels[`${object.entityType}:${object.entityId}`] || `${t(scopeObjectNames[object.entityType])} #${object.entityId}` }}
        </el-tag>
      </div>
    </div>
  </div>
</template>

<style scoped>
.role-scope__objects { display: grid; gap: 8px; margin-top: 6px; }
.role-scope__search, .role-scope__choice { display: flex; gap: 8px; align-items: center; }
.role-scope__search .el-select { width: 164px; flex-shrink: 0; }
.role-scope__choice .el-select { flex: 1; }
.role-scope__tags { display: flex; flex-wrap: wrap; gap: 6px; }
@media (max-width: 520px) {
  .role-scope__search { flex-wrap: wrap; }
  .role-scope__search .el-input { flex: 1 1 130px; }
}
</style>
