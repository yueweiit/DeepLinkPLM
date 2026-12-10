import request, { unwrapPage, unwrapResponse } from '../request'
import type { PilotTask, PilotFile } from '@/types/pilot'
import type { RowPatch, RowResult } from '@/types/collaboration'
import type { Language } from '@/locales/language'
export async function saveUserLanguage(id: number, language: Language, originalLanguage: Language): Promise<{preferredLanguage: Language}> { return unwrapResponse(await request.patch(`/pilot/users/${id}/language`,{language,originalLanguage})) }
export async function getPilotTasks(page = 1, keyword = '') { return unwrapPage<PilotTask>(await request.get('/pilot/tasks', { params: { page, size: 20, keyword } })) }
export async function savePilotTask(id: number, action: string, data: RowPatch): Promise<RowResult> { return unwrapResponse(await request.post(`/pilot/tasks/${id}/${action}`, data)) }
export async function getPilotTaskFiles(id: number): Promise<PilotFile[]> { return unwrapResponse(await request.get(`/pilot/tasks/${id}/files`)) }
export async function getPilotSsoStatus(): Promise<{ enabled: boolean; corpId: string; message: string }> { return unwrapResponse(await request.get('/pilot/dingtalk/status')) }
export async function downloadPilotFile(id: number, name: string) {
 const response = await request.get(`/attachments/${id}/download`, { responseType: 'blob' })
 const url = URL.createObjectURL(response.data); const link = document.createElement('a'); link.href = url; link.download = name; link.click(); URL.revokeObjectURL(url)
}
