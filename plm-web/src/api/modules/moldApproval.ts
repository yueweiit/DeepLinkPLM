import request,{unwrapResponse} from '../request'

export type MoldApprovalSource='model'|'research'
export type MoldApprovalAction='PLM_CODE_FORMALIZE'|'ERP_MATERIAL_SYNC'|'CRM_SKU_SYNC'|'CRM_MARK_MOLDED'
export type MoldApprovalActionStatus='pending'|'running'|'completed'|'retry'|'pending_review'|'waiting_dependency'|'waiting_binding'
export interface MoldApprovalActionRecord {actionEventId:number;stepNo:number;actionCode:MoldApprovalAction;status:MoldApprovalActionStatus;lastError:string|null;attemptCount:number;updatedAt:string;waitingDependencyCount:number}
export type MoldApprovalNodeType='approval'|'cc'|'condition'|'action'
export interface MoldApprovalBranch {value:'China'|'Mexico';label:string;nodes:MoldApprovalNode[]}
export interface MoldApprovalNode {stepNo:number;nodeCode:string;nodeName:string;type?:MoldApprovalNodeType;description?:string;assigneeType?:'USER'|'ROLE';assigneeId?:string;userIds?:number[];unresolvedNames?:string[];approvalMode?:'ANY'|'ALL';actions:MoldApprovalAction[];field?:string;branches?:MoldApprovalBranch[]}
export interface MoldApprovalWorkflow {workflowId:number;sourceType:MoldApprovalSource;workflowName:string;versionNo:number;status:'draft'|'published'|'archived';defaultFlag:boolean;nodes:MoldApprovalNode[];notificationSettings:Record<string,any>;description?:string}
export interface MoldApprovalTask {taskId:number;instanceId:number;applicationId:number;stepNo:number;nodeCode:string;nodeName:string;title?:string;model?:string;tipo?:string;applicantName?:string;createdAt:string}
export interface MoldApprovalNotification {notificationId:number;instanceId:number;eventType:string;title:string;message:string;status:string;createdAt:string}
const root='/approval-center'
export async function getMoldApprovalWorkflows(params:{sourceType?:MoldApprovalSource;status?:string}={}):Promise<MoldApprovalWorkflow[]>{return unwrapResponse(await request.get(`${root}/mold-workflows`,{params}))}
export async function getMoldApprovalOptions():Promise<{users:{userId:number;name:string}[];roles:{roleId:number;name:string}[];actions:{value:MoldApprovalAction;label:string}[];sources:{value:MoldApprovalSource;label:string}[]}>{return unwrapResponse(await request.get(`${root}/mold-workflows/options`))}
export async function createMoldApprovalWorkflow(value:Partial<MoldApprovalWorkflow>):Promise<MoldApprovalWorkflow>{return unwrapResponse(await request.post(`${root}/mold-workflows`,value))}
export async function updateMoldApprovalWorkflow(id:number,value:Partial<MoldApprovalWorkflow>):Promise<MoldApprovalWorkflow>{return unwrapResponse(await request.put(`${root}/mold-workflows/${id}`,value))}
export async function copyMoldApprovalWorkflow(id:number):Promise<MoldApprovalWorkflow>{return unwrapResponse(await request.post(`${root}/mold-workflows/${id}/copy`))}
export async function publishMoldApprovalWorkflow(id:number):Promise<MoldApprovalWorkflow>{return unwrapResponse(await request.post(`${root}/mold-workflows/${id}/publish`))}
export async function getMoldApprovalTasks():Promise<{items:MoldApprovalTask[]}>{return unwrapResponse(await request.get(`${root}/mold-tasks`))}
export async function getMoldApprovalCc():Promise<{items:Array<Record<string,any>>}>{return unwrapResponse(await request.get(`${root}/mold-cc`))}
export async function getMoldApprovalNotifications():Promise<{items:MoldApprovalNotification[]}>{return unwrapResponse(await request.get(`${root}/notifications`))}
export async function retryMoldApprovalNotification(notificationId:number):Promise<void>{unwrapResponse(await request.post(`${root}/notifications/${notificationId}/retry`))}
export async function decideMoldApprovalTask(taskId:number,decision:'approve'|'reject',comment:string):Promise<Record<string,any>>{return unwrapResponse(await request.post(`${root}/mold-tasks/${taskId}/decision`,{decision,comment}))}
export async function getMoldApprovalInstance(instanceId:number):Promise<Record<string,any>>{return unwrapResponse(await request.get(`${root}/mold-instances/${instanceId}`))}
export async function simulateMoldApprovalWorkflow(workflowId:number,manufacturingLocation:'China'|'Mexico'):Promise<Record<string,any>>{return unwrapResponse(await request.post(`${root}/mold-workflows/${workflowId}/simulate`,{manufacturingLocation}))}
export async function getMoldApprovalByApplication(applicationId:number):Promise<Record<string,any>>{return unwrapResponse(await request.get(`${root}/mold-applications/${applicationId}`))}
export async function retryMoldApprovalAction(actionEventId:number):Promise<void>{unwrapResponse(await request.post(`${root}/mold-actions/${actionEventId}/retry`))}
