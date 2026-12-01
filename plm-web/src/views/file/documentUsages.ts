import { t } from '@/locales'
import type { DocumentSection, DocumentUsage } from '@/api/modules/attachment'

const catalog = {
  physical_photo: ['photos', '实物图'],
  source_photo: ['photos', '原表附图'],
  project_photo: ['photos', '开发参考图'],
  drawing_2d: ['engineering', '二维图纸'],
  model_3d: ['engineering', '3D 模型'],
  render: ['engineering', '工程效果图'],
  engineering_file: ['engineering', '工程文件'],
  sop: ['documents', 'SOP'],
  sip: ['documents', 'SIP'],
  testing: ['documents', '测试资料'],
  customer_confirm: ['documents', '客户确认件'],
  selection_sheet: ['documents', '选品表'],
  supplier_material: ['documents', '供应商资料'],
  document: ['documents', '普通文档']
} as const satisfies Record<DocumentUsage, [DocumentSection, string]>

export const documentUsages = Object.keys(catalog) as DocumentUsage[]
export const usageSection = (usage: DocumentUsage) => catalog[usage][0]
export const usageLabel = (usage?: DocumentUsage | null) => t(usage ? catalog[usage][1] : '待归类')
