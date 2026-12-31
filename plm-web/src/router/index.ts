import { createRouter, createWebHashHistory } from 'vue-router'
import type { RouteRecordRaw } from 'vue-router'
import { watch } from 'vue'

import Layout from '@/layout/index.vue'
import { useUserStore } from '@/stores/user'
import { currentLanguage, t } from '@/locales'
import { normalizeLegacyProductTarget, toArchivedProductRoute, toArchivedSkuRoute, toInProgressProjectRoute } from '@/utils/projectRoute'
import { collaborationRedirect, moldScheduleTaskRoute } from '@/utils/collaboration'
import { canAccessLocalSamples } from '@/utils/sampleLocation'

type RouteMetaConfig = {
  title: string
  permission?: string
  moduleKey?: string
  breadcrumb?: string[]
  subtitle?: string
  available?: boolean
}

function redirectLegacyProductList(to: { fullPath: string }) {
  return normalizeLegacyProductTarget(to.fullPath)
}

const routes: RouteRecordRaw[] = [
  {
    path: '/login',
    name: 'Login',
    component: () => import('@/views/login/LoginView.vue'),
    meta: {
      title: '登录',
      breadcrumb: ['登录']
    } satisfies RouteMetaConfig
  },
  {
    path: '/session-recovery',
    name: 'SessionRecovery',
    component: () => import('@/views/error/SessionRecoveryView.vue'),
    meta: { title: '恢复连接' } satisfies RouteMetaConfig
  },
  {
    path: '/',
    component: Layout,
    redirect: '/dashboard',
    children: [
      {
        path: 'mobile',
        name: 'MobileHome',
        component: () => import('@/views/mobile/MobileHomeView.vue'),
        meta: { title: '移动工作台', breadcrumb: ['移动工作台'] } satisfies RouteMetaConfig
      },
      ...(['partner-products','partner-sales','samples'] as const).map(path => ({path,name:'Partner-'+path,component:path==='partner-products'?()=>import('@/views/partner/ProductCatalogEntry.vue'):path==='samples'?()=>import('@/views/partner/samples/SampleManagementEntry.vue'):()=>import('@/views/partner/PartnerWorkspace.vue'),meta:{title:({'partner-products':'供应商产品目录','partner-sales':'销售跟进','samples':'样品管理'})[path],permission:'partner:view',partnerKind:path,breadcrumb:[path==='samples'?'工作台':'合作产品',({'partner-products':'供应商产品目录','partner-sales':'销售跟进','samples':'样品管理'})[path]]}})),
      ...(['model','research','partner'] as const).map(domain=>({path:domain==='model'?'model-samples':domain==='research'?'research-samples':'partner-samples',name:'Samples-'+domain,component:()=>import('@/views/partner/samples/SampleManagementEntry.vue'),meta:{title:({model:'型号研发',research:'新品研发',partner:'合作选品'})[domain]+'样品管理',permission:'partner:view',partnerKind:'samples',sampleDomain:domain,breadcrumb:[({model:'型号研发',research:'新品研发',partner:'合作产品'})[domain],'样品管理']}})),
      {path:'sample-scan',name:'SampleScan',component:()=>import('@/views/partner/samples/SampleScanPage.vue'),meta:{title:'样品扫码',breadcrumb:['样品管理','扫码']}},
      { path:'partner-selections',name:'PartnerSelections',component:()=>import('@/views/partner/selection/PartnerSelectionWorkspace.vue'),meta:{title:'选品目录',permission:'partner:view',breadcrumb:['合作产品','选品目录']} },
      { path:'partner-listings',name:'PartnerListings',component:()=>import('@/views/partner/operations/PartnerListingCatalog.vue'),meta:{title:'上架产品目录',permission:'partner:view',breadcrumb:['合作产品','上架产品目录']} },
      { path:'partner-catalog-templates',name:'PartnerCatalogTemplates',component:()=>import('@/views/partner/PartnerCatalogTemplateManagement.vue'),meta:{title:'合作规格模板',permission:'partner:view',breadcrumb:['合作产品','合作规格模板']} },
      { path: 'partner-fulfilments', name: 'PartnerFulfilments', component: () => import('@/views/partner/operations/PartnerOperationsWorkspace.vue'), meta: { title: '委外与交付', permission: 'partner:view', breadcrumb: ['合作产品', '委外与交付'] } },
      { path: 'partner-operations/:operationKind/:operationId', name: 'PartnerOperationDetail', component: () => import('@/views/partner/operations/PartnerOperationsWorkspace.vue'), meta: { title: '业务原记录', permission: 'partner:view', breadcrumb: ['合作产品', '业务原记录'] } },
      { path: 'product-research', name: 'ProductResearch', component: () => import('@/views/project/ProductResearchPage.vue'), meta: { title: '新品研发', permission: 'project:view', breadcrumb: ['新品研发', '需求立项'] } satisfies RouteMetaConfig },
      { path: 'product-research-costs', name: 'ProductResearchCosts', component: () => import('@/views/project/ProductBusinessPage.vue'), meta: { title: '项目成本', permission: 'finance:read', breadcrumb: ['新品研发', '项目成本'], researchBusiness: 'cost' } },
      { path: 'product-research-promotions', name: 'ProductResearchPromotions', component: () => import('@/views/project/ProductBusinessPage.vue'), meta: { title: '渠道推广', permission: 'project:view', breadcrumb: ['新品研发', '渠道推广'], researchBusiness: 'promotion' } },
      { path: 'product-research-presales', name: 'ProductResearchPresales', component: () => import('@/views/project/ProductBusinessPage.vue'), meta: { title: '预售管理', permission: 'project:view', breadcrumb: ['新品研发', '预售管理'], researchBusiness: 'presale' } },
      { path:'mold-applications',name:'MoldApplications',component:()=>import('@/views/mold-applications/MoldApplicationView.vue'),meta:{title:'开模申请进度',permission:'collaboration:view',breadcrumb:['型号研发','开模申请进度']} satisfies RouteMetaConfig },
      { path:'mold-application-create',name:'MoldApplicationCreate',component:()=>import('@/views/mold-applications/MoldApplicationCreateView.vue'),meta:{title:'开模申请',permission:'collaboration:view',breadcrumb:['型号研发','开模申请']} satisfies RouteMetaConfig },
      { path:'approval-center/mold-workflows',name:'MoldApprovalWorkflows',component:()=>import('@/views/approval/MoldApprovalWorkflowView.vue'),meta:{title:'开模审批流程',permission:'approval:view',breadcrumb:['系统管理','流程配置','开模审批']} satisfies RouteMetaConfig },
      { path:'my-approval-cc',name:'MyMoldApprovalCc',component:()=>import('@/views/approval/MoldApprovalWorkflowView.vue'),meta:{title:'我的审批抄送',breadcrumb:['工作台','我的审批抄送']} satisfies RouteMetaConfig },
      { path:'my-tasks',name:'MyTasks',component:()=>import('@/views/pilotdelivery/MyTasksView.vue'),meta:{title:'我的待办',permission:'pilot:tasks',breadcrumb:['工作台','我的待办']} satisfies RouteMetaConfig },
      { path:'pilot/tasks',name:'PilotMobileTasks',component:()=>import('@/views/pilot/PilotMobileTasksView.vue'),meta:{title:'手机协作任务',permission:'pilot:tasks',breadcrumb:['工作台','我的待办']} satisfies RouteMetaConfig },
      { path:'mold-schedules',name:'MoldSchedules',component:()=>import('@/views/schedule/MoldScheduleView.vue'),meta:{title:'开模时间管控',permission:'schedule:read',breadcrumb:['型号研发','开模时间管控']} satisfies RouteMetaConfig },
      { path:'development-budgets',name:'DevelopmentBudgets',component:()=>import('@/views/development/DevelopmentBudgetView.vue'),meta:{title:'模具成本预算',permission:'finance:read',breadcrumb:['费用管理','模具成本预算']} satisfies RouteMetaConfig },
      { path:'development-expenses',name:'DevelopmentExpenses',component:()=>import('@/views/development/DevelopmentExpenseView.vue'),meta:{title:'开发费用归集',permission:'finance:read',breadcrumb:['费用管理','开发费用归集']} satisfies RouteMetaConfig },
      { path:'system/assignments',redirect:'/system/roles' },
      { path:'system/integrations',name:'PilotIntegrations',component:()=>import('@/views/pilotdelivery/PilotIntegrationView.vue'),meta:{title:'系统对接',permission:'integration:view',breadcrumb:['系统管理','系统对接']} satisfies RouteMetaConfig },
      { path:'system/integrations/erp-catalog',name:'ErpCatalogSync',component:()=>import('@/views/pilotdelivery/ErpCatalogSyncView.vue'),meta:{title:'ERP 主数据同步',permission:'integration:view',breadcrumb:['系统管理','系统对接','ERP 主数据同步']} satisfies RouteMetaConfig },
      { path:'system/trials',name:'PilotTrials',component:()=>import('@/views/pilotdelivery/PilotTrialView.vue'),meta:{title:'试点范围配置',permission:'trial:manage',breadcrumb:['系统管理','试点范围配置']} satisfies RouteMetaConfig },
      {
        path: 'molds', name: 'Molds', component: () => import('@/views/mold/MoldManagementView.vue'),
        meta: { title: '模具管理', permission: 'collaboration:view', breadcrumb: ['基础资料', '模具管理'] } satisfies RouteMetaConfig
      },
      {
        path: 'mold-share-mappings', name: 'MoldShareMappings', component: () => import('@/views/mold-sharing/MoldShareMappingView.vue'),
        meta: { title: '共模映射', permission: 'collaboration:view', breadcrumb: ['基础资料', '共模映射'] } satisfies RouteMetaConfig
      },
      {path:'market-data',name:'MarketData',redirect:to=>({path:'/market-watch',query:{...to.query,panel:'market-data'}})},
      { path:'production-totals',name:'ProductionTotals',component:()=>import('@/views/collaboration/ProductionTotalsView.vue'),meta:{title:'累计产量',permission:'collaboration:view',breadcrumb:['型号研发','累计产量']} satisfies RouteMetaConfig },
      { path:'mold-delivery-tasks',name:'MoldDeliveryTasks',redirect:to=>({...moldScheduleTaskRoute(to.query),hash:to.hash}) },
      { path:'collaboration-plans',name:'LegacyCollaborationPlans',redirect:to=>collaborationRedirect(to.query) },
      {
        path: 'market-watch',
        name: 'MarketWatch',
        component: () => import('@/views/market-watch/MarketWatchView.vue'),
        meta: { title: '手机市场观察', permission: 'collaboration:view', breadcrumb: ['型号研发', '手机市场观察'] } satisfies RouteMetaConfig
      },
      {
        path: 'dashboard',
        name: 'Dashboard',
        component: () => import('@/views/dashboard/DashboardView.vue'),
        meta: {
          title: '首页总览',
          permission: 'dashboard:view',
          breadcrumb: ['工作台', '首页总览'],
          subtitle: '聚焦当前推进中的产品、待办、风险和高频入口'
        } satisfies RouteMetaConfig
      },
      {
        path: 'products/create',
        name: 'ProductCreate',
        component: () => import('@/views/product/ProductEdit.vue'),
        meta: {
          title: '新项目',
          permission: 'project:write',
          breadcrumb: ['型号研发', '进行中']
        } satisfies RouteMetaConfig
      },
      {
        path: 'products/:parentProductId/models/create',
        name: 'CatalogModelCreate',
        component: () => import('@/views/product/ProductEdit.vue'),
        meta: { title: '新建型号', permission: 'project:view', breadcrumb: ['工程资料', 'BOM 管理'] } satisfies RouteMetaConfig
      },
      {
        path: 'products/:id/edit',
        name: 'ProductEdit',
        component: () => import('@/views/product/ProductEdit.vue'),
        meta: {
          title: '归档产品',
          permission: 'project:write',
          breadcrumb: ['型号研发', '已归档', '产品管理']
        } satisfies RouteMetaConfig
      },
      {
        path: 'products/:id',
        name: 'ProductDetail',
        redirect: (to) => toArchivedProductRoute(String(to.params.id)),
        meta: {
          title: '归档产品',
          permission: 'project:view',
          breadcrumb: ['型号研发', '已归档', '产品管理']
        } satisfies RouteMetaConfig
      },
      {
        path: 'products',
        name: 'ProductList',
        redirect: redirectLegacyProductList,
        meta: {
          title: '归档产品',
          permission: 'project:view',
          breadcrumb: ['型号研发', '已归档', '产品管理']
        } satisfies RouteMetaConfig
      },
      {
        path: 'sku-view',
        name: 'SkuView',
        redirect: () => toArchivedSkuRoute(),
        meta: {
          title: '归档 SKU',
          permission: 'project:view',
          breadcrumb: ['型号研发', '已归档', 'SKU 管理']
        } satisfies RouteMetaConfig
      },
      {
        path: 'bom',
        name: 'BomCenter',
        component: () => import('@/views/bom/BomCenterView.vue'),
        meta: {
          title: 'BOM 管理',
          permission: 'bom:view',
          breadcrumb: ['工程资料', 'BOM 管理']
        } satisfies RouteMetaConfig
      },
      {
        path: 'bom-templates/:productId/recipe/:document',
        name: 'EngineeringRecipe',
        component: () => import('@/views/bom/EngineeringRecipe.vue'),
        meta: { title: '编制 BOM 模板', permission: 'bom:write', breadcrumb: ['工程资料','BOM 模板','编制 BOM 模板'] }
      },
      {
        path: 'processes/author/:productId/:document?',
        name: 'EngineeringRoute',
        component: () => import('@/views/process/EngineeringRoutes.vue'),
        meta: { title: '产品工艺路线', permission: 'process:view', breadcrumb: ['工程资料','工艺管理','产品工艺路线'] }
      },
      {
        path: 'bom-templates',
        name: 'BomTemplateConfiguration',
        component: () => import('@/views/bom/BomTemplateConfiguration.vue'),
        meta: {
          title: 'BOM 模板',
          permission: 'bom:write',
          breadcrumb: ['工程资料', 'BOM 模板']
        } satisfies RouteMetaConfig
      },
      {
        path: 'code-center',
        name: 'CodeCenter',
        component: () => import('@/views/code/CodeCenterView.vue'),
        meta: {
          title: '颜色编码',
          permission: 'product:view',
          breadcrumb: ['基础资料', '颜色编码']
        } satisfies RouteMetaConfig
      },
      {
        path: 'phone-model-codes',
        name: 'PhoneModelCodes',
        component: () => import('@/views/code/PhoneModelCodeView.vue'),
        meta: { title: '手机编码', permission: 'collaboration:view', breadcrumb: ['基础资料', '手机编码'] } satisfies RouteMetaConfig
      },
      {
        path: 'product-code-ledger',
        name: 'ProductCodeLedger',
        component: () => import('@/views/product/ProductCodeLedgerView.vue'),
        meta: { title: '产品编码台账', permission: 'product:view', breadcrumb: ['基础资料', '产品编码台账'] } satisfies RouteMetaConfig
      },
      {
        path: 'customers',
        name: 'CustomerList',
        component: () => import('@/views/customer/CustomerList.vue'),
        meta: {
          title: '客户管理',
          permission: 'customer:view',
          breadcrumb: ['客户管理', '客户列表']
        } satisfies RouteMetaConfig
      },
      {
        path: 'customers/create',
        name: 'CustomerCreate',
        component: () => import('@/views/customer/CustomerEdit.vue'),
        meta: {
          title: '新建客户',
          permission: 'customer:create',
          breadcrumb: ['客户管理', '新建客户']
        } satisfies RouteMetaConfig
      },
      {
        path: 'customers/:id',
        name: 'CustomerDetail',
        component: () => import('@/views/customer/CustomerDetail.vue'),
        meta: {
          title: '客户详情',
          permission: 'customer:view',
          breadcrumb: ['客户管理', '客户详情']
        } satisfies RouteMetaConfig
      },
      {
        path: 'customers/:id/edit',
        name: 'CustomerEdit',
        component: () => import('@/views/customer/CustomerEdit.vue'),
        meta: {
          title: '编辑客户',
          permission: 'customer:edit',
          breadcrumb: ['客户管理', '编辑客户']
        } satisfies RouteMetaConfig
      },
      {
        path: 'orders',
        name: 'OrderList',
        component: () => import('@/views/order/OrderCenterView.vue'),
        meta: {
          title: '需求订单',
          permission: 'order:view',
          breadcrumb: ['型号研发', '需求订单']
        } satisfies RouteMetaConfig
      },
      {
        path: 'projects',
        name: 'ProjectCenter',
        component: () => import('@/views/project/ProjectCenterView.vue'),
        meta: {
          title: '项目中心',
          permission: 'project:view',
          breadcrumb: ['工作台', '项目中心']
        } satisfies RouteMetaConfig
      },
      {
        path: 'production-orders',
        name: 'TestCenter',
        component: () => import('@/views/test/TestCenterView.vue'),
        meta: {
          title: '测试管理',
          permission: 'production-order:view',
          breadcrumb: ['型号研发', '测试管理']
        } satisfies RouteMetaConfig
      },
      {
        path: 'processes',
        name: 'ProcessManagement',
        component: () => import('@/views/process/ProcessCenterView.vue'),
        meta: {
          title: '工艺管理',
          permission: 'process:view',
          breadcrumb: ['工程资料', '工艺管理']
        } satisfies RouteMetaConfig
      },
      {
        path: 'inventories',
        name: 'InventoryCenter',
        component: () => import('@/views/inventory/InventoryCenterView.vue'),
        meta: {
          title: '物料库存',
          permission: 'inventory:view',
          breadcrumb: ['基础资料', '物料库存']
        } satisfies RouteMetaConfig
      },
      {
        path: 'files',
        name: 'FileCenter',
        component: () => import('@/views/file/FileCenterView.vue'),
        meta: {
          title: '图纸与 3D 文件',
          permission: 'file:read',
          breadcrumb: ['工程资料', '图纸与 3D 文件']
        } satisfies RouteMetaConfig
      },
      {
        path: 'suppliers',
        name: 'SupplierCenter',
        component: () => import('@/views/supplier/SupplierCenterView.vue'),
        meta: {
          title: '供应商管理',
          permission: 'supplier:view',
          breadcrumb: ['基础资料', '供应商管理']
        } satisfies RouteMetaConfig
      },
      {
        path: 'workstations',
        name: 'WorkstationList',
        component: () => import('@/views/module/ModulePlaceholderView.vue'),
        meta: {
          title: '机台工位',
          permission: 'workstation:view',
          available: false,
          moduleKey: 'workstation',
          breadcrumb: ['基础资料', '机台工位']
        } satisfies RouteMetaConfig
      },
      {
        path: 'quality',
        name: 'QualityList',
        component: () => import('@/views/module/ModulePlaceholderView.vue'),
        meta: {
          title: '质量管理',
          permission: 'quality:view',
          available: false,
          moduleKey: 'quality',
          breadcrumb: ['基础资料', '质量管理']
        } satisfies RouteMetaConfig
      },
      {
        path: 'costs',
        name: 'CostCenter',
        redirect: '/development-budgets',
        meta: {
          title: '成本报价',
          permission: 'cost:view',
          moduleKey: 'cost',
          breadcrumb: ['基础资料', '成本报价']
        } satisfies RouteMetaConfig
      },
      {
        path: 'reports',
        name: 'ReportCenter',
        component: () => import('@/views/report/ReportCenterView.vue'),
        meta: {
          title: '报表中心',
          permission: 'report:view',
          breadcrumb: ['报表中心']
        } satisfies RouteMetaConfig
      },
      {
        path: 'approval-tasks',
        name: 'ApprovalTaskList',
        redirect: to => ({ path: '/approval-center/mold-workflows', query: to.query }),
        meta: {
          title: '流程配置',
          permission: 'approval:view',
          breadcrumb: ['系统管理', '流程配置']
        } satisfies RouteMetaConfig
      },
      {
        path: 'system/users',
        name: 'SystemUsers',
        component: () => import('@/views/system/SystemUserManagementView.vue'),
        meta: {
          title: '组织账号',
          permission: 'pilot:admin',
          moduleKey: 'system-user',
          breadcrumb: ['系统管理', '组织账号']
        } satisfies RouteMetaConfig
      },
      {
        path: 'system/roles',
        name: 'SystemRoles',
        component: () => import('@/views/system/SystemRoleManagementView.vue'),
        meta: {
          title: '角色权限',
          permission: 'pilot:admin',
          moduleKey: 'system-role',
          breadcrumb: ['系统管理', '角色权限']
        } satisfies RouteMetaConfig
      },
      {
        path: 'system/notifications',
        name: 'SystemNotifications',
        component: () => import('@/views/system/SystemNotificationSettingsView.vue'),
        meta: {
          title: '通知设置',
          permission: 'pilot:admin',
          breadcrumb: ['系统管理', '通知设置']
        } satisfies RouteMetaConfig
      },
      {
        path: 'system/ai-assistant',
        name: 'SystemAiAssistant',
        component: () => import('@/views/system/SystemAiAssistantView.vue'),
        meta: {
          title: 'AI 助手',
          permission: 'pilot:admin',
          breadcrumb: ['系统管理', 'AI 助手']
        } satisfies RouteMetaConfig
      },
      {
        path: 'notifications',
        name: 'NotificationInbox',
        component: () => import('@/views/system/SystemNotificationInboxView.vue'),
        meta: { title: '系统通知', breadcrumb: ['系统通知'] } satisfies RouteMetaConfig
      },
      {
        path: 'system/fields',
        name: 'SystemFields',
        component: () => import('@/views/system/SystemFieldManagementView.vue'),
        meta: {
          title: '字段管理',
          permission: 'admin:field',
          moduleKey: 'system-field',
          available: false,
          breadcrumb: ['系统管理', '字段管理']
        } satisfies RouteMetaConfig
      },
      {
        path: 'system/dicts',
        redirect: '/system/fields'
      },
      {
        path: 'system/operation-log',
        name: 'SystemOperationLog',
        component: () => import('@/views/system/SystemOperationLogView.vue'),
        meta: {
          title: '系统日志',
          permission: 'admin:log',
          breadcrumb: ['系统管理', '操作日志']
        } satisfies RouteMetaConfig
      },
      {
        path: 'system/import',
        name: 'SystemImport',
        component: () => import('@/views/system/SystemImportExportView.vue'),
        meta: {
          title: '数据导入',
          permission: 'admin:import',
          moduleKey: 'system-import',
          breadcrumb: ['系统管理', '数据导入']
        } satisfies RouteMetaConfig
      }
    ]
  },
  {
    path: '/403',
    name: 'Forbidden',
    component: () => import('@/views/error/ForbiddenView.vue'),
    meta: {
      title: '无权限',
      breadcrumb: ['异常页面', '无权限']
    } satisfies RouteMetaConfig
  },
  {
    path: '/:pathMatch(.*)*',
    name: 'NotFound',
    component: () => import('@/views/error/NotFoundView.vue'),
    meta: {
      title: '页面不存在',
      breadcrumb: ['异常页面', '页面不存在']
    } satisfies RouteMetaConfig
  }
]

const router = createRouter({
  history: createWebHashHistory(),
  routes
})

let restored = false

export function defaultHome(userStore: ReturnType<typeof useUserStore>) {
  const landingPages = [
    ['dashboard:view', '/dashboard'],
    ['pilot:tasks', '/pilot/tasks'],
    ['collaboration:view', '/market-watch'],
    ['market-watch:view', '/market-watch'],
    ['project:view', '/projects'],
    ['partner:view', '/partner-products'],
    ['schedule:read', '/mold-schedules'],
    ['finance:read', '/development-expenses'],
    ['file:read', '/files'],
    ['inventory:view', '/inventories'],
    ['supplier:view', '/suppliers'],
    ['customer:view', '/customers'],
    ['order:view', '/orders'],
    ['process:view', '/processes'],
    ['bom:view', '/bom'],
    ['product:view', '/projects?tab=archived&archiveView=product'],
    ['report:view', '/reports'],
    ['pilot:admin', '/system/users'],
    ['admin:log', '/system/operation-log'],
    ['approval:view', '/approval-center/mold-workflows'],
    ['admin:import', '/system/import'],
    ['integration:view', '/system/integrations'],
    ['trial:manage', '/system/trials'],
  ] as const
  return landingPages.find(([permission]) => userStore.hasPermission(permission))?.[1] ?? '/403'
}

router.beforeEach(async (to) => {
  const userStore = useUserStore()

  if (to.path === '/session-recovery') {
    return userStore.token ? true : { path: '/login', query: { redirect: typeof to.query.redirect === 'string' ? to.query.redirect : '/' } }
  }

  if (!restored && userStore.token) {
    try {
      await userStore.restore()
      restored = true
    } catch {
      return { path: userStore.token ? '/session-recovery' : '/login', query: { redirect: to.fullPath } }
    }
  }

  if (to.path !== '/login' && !userStore.isLoggedIn) {
    return { path: '/login', query: { redirect: to.fullPath } }
  }

  if (to.path === '/login' && userStore.isLoggedIn) {
    return { path: defaultHome(userStore) }
  }

  if (to.path === '/dashboard' && !userStore.hasPermission('dashboard:view')) return defaultHome(userStore)
  if (to.path === '/my-tasks' && ['supplier','mexico'].includes(userStore.profile?.roleCode || '')) return '/pilot/tasks'
  if (to.path === '/my-tasks' && !userStore.hasPermission('schedule:read') && !userStore.hasPermission('partner:view')) return '/403'
  if (to.meta.available === false) return '/403'
  if (to.name === 'BomTemplateConfiguration' && !userStore.canConfigureBomTemplates) return '/403'
  if (to.path === '/reports' && !to.query.view && to.query.report) return {path:'/reports',query:{view:to.query.report==='cost'?'finance':'schedule'}}
  if (['supplier','mexico'].includes(userStore.profile?.roleCode || '') && ['/mold-schedules','/mold-delivery-tasks','/market-data','/production-totals'].includes(to.path)) return '/pilot/tasks'

  const permission = to.path === '/reports' && to.query.view === 'finance' ? 'finance:read'
    : to.path === '/projects' && ['product','sku'].includes(String(to.query.archiveView || '')) ? 'product:view'
    : to.path === '/system/operation-log' && Number(to.query.projectId) ? 'project:view'
    : to.meta.permission as string | undefined
  const hasAlternateAccess = to.path === '/samples' && canAccessLocalSamples(userStore)
    || to.path === '/market-watch' && userStore.hasPermission('market-watch:view')
  if (permission && !userStore.hasPermission(permission) && !hasAlternateAccess) {
    return '/403'
  }

  if (to.path === '/projects' && ['product','sku'].includes(String(to.query.archiveView || ''))) {
    to.meta.title = '产品平台与型号'
    to.meta.breadcrumb = ['基础资料', '产品平台与型号', ...(to.query.archiveView === 'sku' ? ['SKU资料'] : [])]
  }
  if (to.path === '/projects' && !['product','sku'].includes(String(to.query.archiveView || ''))) {
    to.meta.title = '项目中心'
    to.meta.breadcrumb = ['工作台', '项目中心']
  }
  if (to.path === '/reports') {
    const title = ({schedule:'项目周期',finance:'预算与实际',pilot:'试点评估'} as Record<string,string>)[String(to.query.view || 'schedule')] || '项目周期'
    to.meta.title = title
    to.meta.breadcrumb = ['报表中心', title]
  }

  return true
})

function updatePageTitle(to: { meta: { title?: unknown } }) {
  const appName = t('common.appName')
  document.title = to.meta.title ? `${t(String(to.meta.title))} - ${appName}` : appName
}
router.afterEach(updatePageTitle)
watch(currentLanguage, () => updatePageTitle(router.currentRoute.value))

export default router
