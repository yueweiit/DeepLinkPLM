<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { ArrowLeft } from '@element-plus/icons-vue'
import { t as uiText } from '@/locales'
import MoldApplicationEditor from './components/MoldApplicationEditor.vue'
import { getMoldApplication } from '@/api/modules/moldApplications'
import type { MoldApplication } from '@/api/modules/moldApplications'

const route=useRoute(),router=useRouter()
const editor=ref<InstanceType<typeof MoldApplicationEditor>>()
const error=ref('')

onMounted(async()=>{
  try{
    const applicationId=Number(route.query.applicationId)
    const row=applicationId>0?await getMoldApplication(applicationId):undefined
    await editor.value?.open(row as MoldApplication|undefined,route.query.productLineId?{productLineId:Number(route.query.productLineId)}:undefined)
  }catch(reason){error.value=reason instanceof Error?reason.message:uiText('开模申请加载失败')}
})
function saved(id:number){void router.replace({path:'/mold-application-create',query:{applicationId:String(id),edit:'1'}})}
function submitted(id:number){void router.push({path:'/mold-applications',query:{applicationId:String(id)}})}
function closed(){void router.push('/market-watch')}
</script>

<template>
  <main class="mold-create-page">
    <header>
      <div><h2>{{uiText('开模申请')}}</h2><p>{{uiText('填写申请信息后选择钉钉审批或系统内审批。')}}</p></div>
      <el-button :icon="ArrowLeft" @click="router.push('/market-watch')">{{uiText('手机市场观察')}}</el-button>
    </header>
    <el-alert v-if="error" :title="error" type="error" :closable="false" show-icon />
    <MoldApplicationEditor ref="editor" @saved="saved" @submitted="submitted" @progress="submitted" @closed="closed" />
  </main>
</template>

<style scoped>
.mold-create-page{min-height:100%;padding:12px 16px;background:var(--el-bg-color-page)}header{display:flex;align-items:center;justify-content:space-between;gap:12px;margin-bottom:10px}h2{margin:0;font-size:18px}p{margin:4px 0 0;color:var(--el-text-color-secondary);font-size:13px}
</style>
