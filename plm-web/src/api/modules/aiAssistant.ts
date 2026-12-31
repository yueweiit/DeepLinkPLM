import request,{unwrapResponse,type ApiResponse} from '@/api/request'

export interface AiAssistantStatus {enabled:boolean;enableKnowledge:boolean;enableSalesAnalytics:boolean;modelConfigured:boolean;apiKeyConfigured:boolean}
export interface AiAssistantConfig {enabled:boolean;provider:'openai-compatible'|'anthropic'|'responses';baseUrl:string;model:string;apiKeyConfigured:boolean;temperature:number;maxTokens:number;timeoutSeconds:number;retryCount:number;systemPrompt:string;enableKnowledge:boolean;enableSalesAnalytics:boolean}
export interface AiAssistantConfigInput extends Omit<AiAssistantConfig,'apiKeyConfigured'> {apiKey:string;clearApiKey:boolean}
export interface AiConversation {conversationId:string;title:string;createdAt?:string;updatedAt?:string}
export interface AiEvidence {type:string;documentId?:string;fileName?:string;excerpt?:string;source?:string;startDate?:string;endDate?:string;groupBy?:string[];rowCount?:number}
export interface AiMessage {messageId?:number;role:'user'|'assistant';content:string;capability?:string;evidence?:AiEvidence[];createdAt?:string}
export interface AiKnowledgeDocument {documentId:string;fileName:string;fileType:string;status:'draft'|'published';uploadedAt:string;updatedAt:string;textLength:number}
export interface AiUsage {totals:Record<string,number>;byCapability:{capability:string;calls:number;tokens:number}[]}
export interface AiLogs {items:{callId:number;userId:number;username:string;capability:string;provider:string;model:string;inputTokens:number;outputTokens:number;durationMs:number;outcome:string;errorCode:string|null;createdAt:string}[];page:number;size:number;totalElements:number}

export const getAiAssistantStatus=async()=>unwrapResponse(await request.get<ApiResponse<AiAssistantStatus>>('/ai-assistant/status'))
export const getAiAssistantConfig=async()=>unwrapResponse(await request.get<ApiResponse<AiAssistantConfig>>('/ai-assistant/admin/config'))
export const saveAiAssistantConfig=async(input:AiAssistantConfigInput)=>unwrapResponse(await request.put<ApiResponse<AiAssistantConfig>>('/ai-assistant/admin/config',input))
export const testAiAssistantConfig=async(input:AiAssistantConfigInput)=>unwrapResponse(await request.post<ApiResponse<{ok:boolean;message:string}>>('/ai-assistant/admin/config/test',input,{timeout:(input.timeoutSeconds+10)*1000*(input.retryCount+1)+10000}))
export const getAiConversations=async()=>unwrapResponse(await request.get<ApiResponse<AiConversation[]>>('/ai-assistant/conversations'))
export const createAiConversation=async()=>unwrapResponse(await request.post<ApiResponse<AiConversation>>('/ai-assistant/conversations'))
export const getAiMessages=async(id:string)=>unwrapResponse(await request.get<ApiResponse<{conversationId:string;messages:AiMessage[]}>>(`/ai-assistant/conversations/${id}/messages`))
export const sendAiMessage=async(id:string,message:string)=>unwrapResponse(await request.post<ApiResponse<AiMessage>>(`/ai-assistant/conversations/${id}/chat`,{message},{timeout:25*60*1000}))
export const deleteAiConversation=async(id:string)=>unwrapResponse(await request.delete<ApiResponse<{deleted:boolean}>>(`/ai-assistant/conversations/${id}`))
export const getAiKnowledge=async()=>unwrapResponse(await request.get<ApiResponse<{documents:AiKnowledgeDocument[]}>>('/ai-assistant/admin/knowledge'))
export const uploadAiKnowledge=async(file:File)=>{const form=new FormData();form.append('file',file);return unwrapResponse(await request.post<ApiResponse<AiKnowledgeDocument>>('/ai-assistant/admin/knowledge',form,{headers:{'Content-Type':'multipart/form-data'}}))}
export const setAiKnowledgePublished=async(id:string,published:boolean)=>unwrapResponse(await request.put<ApiResponse<{published:boolean}>>(`/ai-assistant/admin/knowledge/${id}/publication`,undefined,{params:{published}}))
export const deleteAiKnowledge=async(id:string)=>unwrapResponse(await request.delete<ApiResponse<{deleted:boolean}>>(`/ai-assistant/admin/knowledge/${id}`))
export const getAiUsage=async()=>unwrapResponse(await request.get<ApiResponse<AiUsage>>('/ai-assistant/admin/usage'))
export const getAiLogs=async(page=1,size=50)=>unwrapResponse(await request.get<ApiResponse<AiLogs>>('/ai-assistant/admin/logs',{params:{page,size}}))
