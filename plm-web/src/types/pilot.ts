export type PilotRole = 'administrator' | 'domestic' | 'finance' | 'supplier' | 'mexico' | 'overseas_sales'
export type PilotEntity = 'item' | 'mold' | 'product' | 'file' | 'partner' | 'customer' | 'supplier_profile'
export interface PilotScope { entityType: PilotEntity; entityId: number }
export interface PilotUser {
 preferredLanguage?: import('@/locales/language').Language
 userId: number; username: string; displayName: string; departmentName: string; status: 'active' | 'inactive'
 allPermissions: boolean; roleCode: PilotRole | null; allObjects: boolean | null; dingtalkUserId: string | null
 permissions: string[]; fieldGroups: string[]; scopes: PilotScope[]; version: number | null
}
export interface PilotRoleDefinition { roleCode: PilotRole; permissions: string[]; optionalPermissions?: string[] }
export interface PilotUserInput {
 username: string; displayName: string; departmentName: string; roleCode: PilotRole; status: 'active' | 'inactive'
 allObjects: boolean; dingtalkUserId: string; permissions: string[]; fieldGroups: string[]; scopes: PilotScope[]; password: string; beforeVersion: number | null
}
export interface PilotTask { [key: string]: unknown; moldSetId: number; itemId: number; assetNumber: string; setName: string; styleName: string; compatibleModels: string; plannedMoldDeliveryDate: string | null }
export interface PilotFile { attachmentId: number; fileName: string; fileCategory: string; versionNo: string | null }
export const pilotRoleNames: Record<PilotRole,string> = { administrator: '管理员', domestic: '国内职责', finance: '财务', supplier: '供应商', mexico: '墨西哥', overseas_sales: '海外销售' }

export const pilotPermissionNames: Record<string, string> = {
  '*': '全部权限',
  'partner:view': '查看合作产品',
  'partner:write': '维护合作产品',
  'partner:listing': '确认合作产品上架',
  'partner:delivery': '办理合作产品交付',
  'samples:write': '办理样品',
  'samples:view-all': '查看全部样品',
  'customer:view': '查看客户',
  'customer:create': '新增客户',
  'customer:edit': '编辑客户',
  'dashboard:view': '查看首页总览',
  'project:view': '查看项目',
  'product:view': '查看产品平台与型号',
  'process:view': '查看工艺',
  'inventory:view': '查看物料库存',
  'supplier:view': '查看供应商',
  'order:view': '查看订单',
  'production-order:view': '查看生产订单',
  'collaboration:view': '查看协作资料',
  'mold-application:create': '发起开模申请',
  'mold-application:convert': '核对关联与开模建档',
  'pilot:tasks': '查看我的待办',
  'schedule:read': '查看开模排程',
  'schedule:write': '编辑开模排程',
  'schedule:remind': '发送排程提醒',
  'task:processing': '填写模具制作进度',
  'task:testing': '填写模具试模结果',
  'task:ship': '填写发模信息',
  'task:arrival': '办理签收',
  'task:acceptance': '办理验收',
  'file:read': '查看文件附件',
  'documents:write': '编辑工程文件',
  'documents:publish': '发布工程文件',
  'bom:write': '编辑 BOM',
  'bom:publish': '发布 BOM',
  'finance:read': '查看金额',
  'finance:write': '编辑金额',
  'finance:confirm': '确认金额',
  'finance:export': '导出金额',
  'report:view': '查看报表',
}
