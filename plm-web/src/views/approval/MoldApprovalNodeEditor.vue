<script setup lang="ts">
import type { MoldApprovalAction, MoldApprovalNode } from '@/api/modules/moldApproval'

defineOptions({ name: 'MoldApprovalNodeEditor' })

const props = defineProps<{
  node: MoldApprovalNode
  index: number
  users: Array<{ userId: number; name: string }>
  roles: Array<{ roleId: number; name: string }>
  actions: Array<{ value: MoldApprovalAction; label: string }>
  readOnly?: boolean
}>()

const emit = defineEmits<{ remove: [] }>()

function nodeCode() {
  return `NODE_${crypto.randomUUID().replace(/-/g, '').slice(0, 10).toUpperCase()}`
}

function createNode(type: MoldApprovalNode['type'] = 'approval'): MoldApprovalNode {
  const node: MoldApprovalNode = {
    stepNo: 0,
    nodeCode: nodeCode(),
    nodeName: type === 'approval' ? '审批节点' : type === 'cc' ? '抄送节点' : type === 'action' ? '系统动作' : '条件分支',
    type,
    actions: []
  }
  if (type === 'approval') Object.assign(node, { assigneeType: 'USER', assigneeId: '', userIds: [], approvalMode: 'ANY' })
  if (type === 'cc') Object.assign(node, { userIds: [], unresolvedNames: [] })
  if (type === 'condition') Object.assign(node, { field: 'manufacturingLocation', branches: [{ value: 'China', label: 'China', nodes: [] }, { value: 'Mexico', label: 'Mexico', nodes: [] }] })
  return node
}

function changeType(type: MoldApprovalNode['type']) {
  const replacement = createNode(type)
  Object.assign(props.node, replacement, { nodeCode: props.node.nodeCode, nodeName: props.node.nodeName })
}

function addNode(nodes: MoldApprovalNode[], type: MoldApprovalNode['type'] = 'approval') {
  nodes.push(createNode(type))
}

function removeUnmatched(index: number) {
  props.node.unresolvedNames?.splice(index, 1)
}
</script>

<template>
  <article class="node-card">
    <header class="node-heading">
      <strong>{{ index + 1 }}. {{ node.nodeName || '未命名节点' }}</strong>
      <el-button v-if="!readOnly" link type="danger" @click="emit('remove')">删除节点</el-button>
    </header>
    <div class="node-grid">
      <el-form-item label="节点类型">
        <el-select :model-value="node.type || 'approval'" :disabled="readOnly" @change="changeType">
          <el-option label="审批节点" value="approval" />
          <el-option label="抄送节点" value="cc" />
          <el-option label="条件分支" value="condition" />
          <el-option label="系统动作" value="action" />
        </el-select>
      </el-form-item>
      <el-form-item label="节点名称"><el-input v-model="node.nodeName" :disabled="readOnly" /></el-form-item>
      <el-form-item label="节点编码"><el-input v-model="node.nodeCode" :disabled="readOnly" /></el-form-item>
      <el-form-item class="wide" label="节点说明"><el-input v-model="node.description" :disabled="readOnly" /></el-form-item>

      <template v-if="(node.type || 'approval') === 'approval'">
        <el-form-item label="负责人来源">
          <el-select v-model="node.assigneeType" :disabled="readOnly" @change="node.userIds = []; node.assigneeId = ''">
            <el-option label="指定人员" value="USER" />
            <el-option label="系统角色" value="ROLE" />
          </el-select>
        </el-form-item>
        <el-form-item v-if="node.assigneeType === 'ROLE'" label="审批角色">
          <el-select v-model="node.assigneeId" filterable :disabled="readOnly">
            <el-option v-for="role in roles" :key="role.roleId" :value="String(role.roleId)" :label="role.name" />
          </el-select>
        </el-form-item>
        <el-form-item v-else label="审批人">
          <el-select v-model="node.userIds" multiple filterable collapse-tags :disabled="readOnly" placeholder="选择一人或多人">
            <el-option v-for="user in users" :key="user.userId" :value="user.userId" :label="user.name" />
          </el-select>
        </el-form-item>
        <el-form-item label="多人审批规则">
          <el-select v-model="node.approvalMode" :disabled="readOnly">
            <el-option label="任一人通过即可" value="ANY" />
            <el-option label="所有人通过" value="ALL" />
          </el-select>
        </el-form-item>
        <el-form-item class="wide" label="节点通过后执行的动作">
          <el-select v-model="node.actions" multiple collapse-tags :disabled="readOnly">
            <el-option v-for="action in actions" :key="action.value" :label="action.label" :value="action.value" />
          </el-select>
        </el-form-item>
        <div v-if="node.unresolvedNames?.length" class="unmatched wide">
          <span>尚未匹配的审批人</span>
          <el-tag v-for="(name, nameIndex) in node.unresolvedNames" :key="`${name}-${nameIndex}`" :closable="!readOnly" @close="removeUnmatched(nameIndex)">{{ name }}</el-tag>
          <small>选择 PLM 账号补齐人员后，可移除对应待配置姓名。</small>
        </div>
      </template>

      <template v-else-if="node.type === 'cc'">
        <el-form-item class="wide" label="抄送人员">
          <el-select v-model="node.userIds" multiple filterable collapse-tags :disabled="readOnly" placeholder="选择只读抄送人员">
            <el-option v-for="user in users" :key="user.userId" :value="user.userId" :label="user.name" />
          </el-select>
        </el-form-item>
        <div v-if="node.unresolvedNames?.length" class="unmatched wide">
          <span>图中人员尚未匹配到 PLM 账号</span>
          <el-tag v-for="(name, nameIndex) in node.unresolvedNames" :key="`${name}-${nameIndex}`" :closable="!readOnly" @close="removeUnmatched(nameIndex)">{{ name }}</el-tag>
        </div>
      </template>

      <template v-else-if="node.type === 'action'">
        <el-form-item class="wide" label="系统动作">
          <el-select v-model="node.actions" multiple collapse-tags :disabled="readOnly">
            <el-option v-for="action in actions" :key="action.value" :label="action.label" :value="action.value" />
          </el-select>
        </el-form-item>
      </template>

      <section v-else-if="node.type === 'condition'" class="branches wide">
        <el-alert title="按申请表单的制造地选择一个分支" type="info" :closable="false" />
        <article v-for="(branch, branchIndex) in node.branches || []" :key="branch.value" class="branch-card">
          <header><strong>{{ branch.label || branch.value }}</strong><span>{{ branch.value }}</span></header>
          <MoldApprovalNodeEditor
            v-for="(child, childIndex) in branch.nodes"
            :key="child.nodeCode"
            :node="child"
            :index="childIndex"
            :users="users"
            :roles="roles"
            :actions="actions"
            :read-only="readOnly"
            @remove="branch.nodes.splice(childIndex, 1)"
          />
          <el-button v-if="!readOnly" :disabled="branchIndex < 0" @click="addNode(branch.nodes)">添加审批节点</el-button>
        </article>
      </section>
    </div>
  </article>
</template>

<style scoped>
.node-card{margin:10px 0;padding:12px;border:1px solid var(--el-border-color-light);border-radius:8px;background:var(--el-bg-color)}
.node-heading,.branch-card>header{display:flex;align-items:center;justify-content:space-between;gap:10px;margin-bottom:10px}
.node-grid{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:0 14px}
.node-grid .wide{grid-column:1/-1;min-width:0}
.unmatched{display:flex;align-items:center;gap:7px;flex-wrap:wrap;margin:0 0 12px;color:var(--el-color-warning)}
.unmatched small{flex-basis:100%;color:var(--el-text-color-secondary)}
.branches{display:flex;flex-direction:column;gap:10px}
.branch-card{padding:10px;border:1px solid var(--el-border-color-light);border-radius:6px}
.branch-card>header span{color:var(--el-text-color-secondary)}
@media(max-width:700px){.node-grid{grid-template-columns:1fr}.node-grid .wide{grid-column:auto}}
</style>
