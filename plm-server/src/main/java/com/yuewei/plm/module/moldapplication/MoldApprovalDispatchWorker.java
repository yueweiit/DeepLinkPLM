package com.yuewei.plm.module.moldapplication;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yuewei.plm.module.integration.crm.catalog.CrmCatalogService;
import com.yuewei.plm.module.notification.DingTalkRobotNotificationClient;
import com.yuewei.plm.module.notification.SystemNotificationService;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

@Component
@Slf4j
@RequiredArgsConstructor
public class MoldApprovalDispatchWorker {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final MoldApplicationProperties applicationProperties;
    private final MoldApprovalDispatchProperties properties;
    private final MoldApplicationService applications;
    private final MoldApprovalWorkflowService workflows;
    private final CrmCatalogService crmCatalog;
    private final MoldDingTalkClient dingTalk;
    private final SystemNotificationService notifications;
    private final AtomicBoolean running=new AtomicBoolean();
    private final ExecutorService executor=Executors.newSingleThreadExecutor(task->{var thread=new Thread(task,"plm-mold-approval-dispatch");thread.setDaemon(true);return thread;});
    private final HttpClient http=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).followRedirects(HttpClient.Redirect.NEVER).build();

    @Scheduled(fixedDelayString="${app.mold-approval.dispatch-interval-ms:5000}")
    void tick(){if(!running.compareAndSet(false,true))return;executor.execute(()->{try{dispatchActions();dispatchNotifications();}catch(RuntimeException failure){log.warn("开模审批投递轮询失败，type={}",failure.getClass().getSimpleName());}finally{running.set(false);}});}

    @PreDestroy void stop(){executor.shutdownNow();}

    private void dispatchActions(){
        var rows=jdbc.queryForList("""
                select action_event_id,instance_id,application_id,step_no,action_code,status,payload::text as payload,
                       attempt_count,retry_requested
                  from plm_mold_approval_action_outbox
                 where status in ('pending','retry','running') and next_attempt_at<=now()
                 order by next_attempt_at,action_event_id limit 20
                """);
        for(var row:rows)try{dispatchAction(row);}catch(Exception failure){failAction(row.get("action_event_id"),row.get("instance_id"),failure.getMessage());}
    }

    private void dispatchAction(Map<String,Object> row)throws Exception{
        long id=number(row.get("action_event_id"));String action=Objects.toString(row.get("action_code"),"");JsonNode payload=read(row.get("payload"));
        if("PLM_CODE_FORMALIZE".equals(action)){
            applications.formalizeInternalApprovalNode(number(row.get("application_id")),number(row.get("instance_id")),number(payload.path("taskId").asText()),payload.path("connectorEvent").path("approvalNodeCode").asText(),number(payload.path("actorUserId").asText()));
            jdbc.update("update plm_mold_approval_action_outbox set status='completed',last_error=null,retry_requested=false,updated_at=now() where action_event_id=?",id);
            return;
        }
        if("CRM_MARK_MOLDED".equals(action)){
            dispatchCrmMoldStatus(row,payload);
            return;
        }
        String requestId="mold-approval-action-"+id;
        if(!"running".equals(row.get("status"))){
            var body=json.createObjectNode().put("requestId",requestId).put("actionCode",action).put("retryRequested",Boolean.TRUE.equals(row.get("retry_requested")));
            body.set("event",payload.path("connectorEvent"));call("POST","/plm/approval-events",body);
            jdbc.update("update plm_mold_approval_action_outbox set status='running',attempt_count=attempt_count+1,retry_requested=false,last_error=null,next_attempt_at=now()+interval '15 seconds',updated_at=now() where action_event_id=?",id);
            return;
        }
        JsonNode status=call("GET","/plm/approval-delivery-status?kind=event&requestId="+encode(requestId),null);
        finishDelivery("plm_mold_approval_action_outbox",id,status,number(row.get("instance_id")),"action");
    }

    private void dispatchNotifications(){
        var rows=jdbc.queryForList("""
                select notification_id,instance_id,event_type,channel,target,title,message,status,attempt_count,retry_requested,
                       sender_version,group_id,mention_user_ids
                  from plm_mold_approval_notification
                 where record_kind='event' and channel in ('dingtalk_personal','dingtalk_group')
                   and status in ('queued','running','failed') and next_attempt_at<=now()
                 order by next_attempt_at,notification_id limit 30
                """);
        for(var row:rows)try{dispatchNotification(row);}catch(MoldDingTalkClient.RemoteFailure failure){
            if(failure.uncertain)reviewNotification(row.get("notification_id"),failure.getMessage());
            else failNotification(row.get("notification_id"),failure.getMessage());
        }catch(DingTalkRobotNotificationClient.DeliveryFailure failure){
            if(failure.uncertain())reviewNotification(row.get("notification_id"),failure.getMessage());
            else failNotification(row.get("notification_id"),failure.getMessage());
        }catch(Exception failure){failNotification(row.get("notification_id"),failure.getMessage());}
    }

    private void dispatchNotification(Map<String,Object> row)throws Exception{
        long id=number(row.get("notification_id"));
        if("running".equals(row.get("status"))){
            reviewNotification(id,"上次发送中断，PLM 无法确认钉钉是否已接收，请核对后手动重试");
            return;
        }
        int claimed=jdbc.update("update plm_mold_approval_notification set status='running',attempt_count=attempt_count+1,retry_requested=false,last_error=null,next_attempt_at=now()+interval '2 minutes',updated_at=now() where notification_id=? and status in ('queued','failed') and next_attempt_at<=now()",id);
        if(claimed!=1)return;
        if(number(row.get("sender_version")) >= 2) notifications.sendQueuedNotification(row);
        else {
            String channel=Objects.toString(row.get("channel"),"");
            String target=Objects.toString(row.get("target"),"");
            String title=Objects.toString(row.get("title"),"");
            String message=Objects.toString(row.get("message"),"");
            if("dingtalk_personal".equals(channel))dingTalk.sendWorkNotification(target,title,message);
            else if("dingtalk_group".equals(channel))dingTalk.sendRobotNotification(target,title,message);
            else throw new IllegalStateException("开模审批通知渠道无效");
        }
        jdbc.update("update plm_mold_approval_notification set status='sent',last_error=null,retry_requested=false,updated_at=now() where notification_id=? and status='running'",id);
    }

    private void dispatchCrmMoldStatus(Map<String,Object> row,JsonNode payload){
        long id=number(row.get("action_event_id"));long instanceId=number(row.get("instance_id"));
        JsonNode event=payload.path("connectorEvent");long productId=number(event.path("productLineId").asText());
        var codes=new LinkedHashSet<String>();
        for(JsonNode value:event.path("finishedProductCodes")){String code=value.asText("").trim();if(!code.isBlank())codes.add(code);}
        if(productId<=0||codes.isEmpty()&&number(event.path("phoneModelId").asText())<=0){
            reviewAction(id,instanceId,"CRM 标记已开模缺少本次申请的产品线或可核验成品编码，未猜测目标 SKU");
            return;
        }
        boolean running="running".equals(row.get("status"));
        boolean retryRequested=Boolean.TRUE.equals(row.get("retry_requested"));
        if(!running){
            int claimed=jdbc.update("update plm_mold_approval_action_outbox set status='running',attempt_count=attempt_count+1,retry_requested=false,last_error=null,next_attempt_at=now()+interval '15 seconds',updated_at=now() where action_event_id=? and status in ('pending','retry')",id);
            if(claimed!=1)return;
        }
        try{
            String requestId="plm-approval-molded-"+id;
            long jobId=crmCatalog.enqueueApprovalMoldStatusFromPlm(productId,requestId,new ArrayList<>(codes),number(event.path("phoneModelId").asText()),retryRequested);
            Map<String,Object> status=crmCatalog.approvalMoldStatusJobFromPlm(productId,jobId);
            String state=Objects.toString(status.get("state"),"pending");
            if("done".equals(state)){
                jdbc.update("update plm_mold_approval_action_outbox set status='completed',last_error=null,retry_requested=false,updated_at=now() where action_event_id=?",id);
            }else if("failed".equals(state)){
                reviewAction(id,instanceId,Objects.toString(status.get("errorMessage"),"PLM CRM 已开模状态同步失败，请核对后重试"));
            }else{
                jdbc.update("update plm_mold_approval_action_outbox set status='running',last_error=null,next_attempt_at=now()+interval '15 seconds',updated_at=now() where action_event_id=?",id);
            }
        }catch(RuntimeException failure){
            if(running)failAction(id,instanceId,failure.getMessage());
            else failClaimedAction(id,instanceId,failure.getMessage(),retryRequested);
        }
    }

    private void finishDelivery(String table,long id,JsonNode delivery,long instanceId,String kind){
        String state=delivery.path("state").asText("running");String message=delivery.path("result").asText("");
        if("done".equals(state)){
            String finalState="plm_mold_approval_notification".equals(table)?"sent":"completed";
            jdbc.update("update "+table+" set status=?,last_error=null,retry_requested=false,updated_at=now() where "+("plm_mold_approval_notification".equals(table)?"notification_id":"action_event_id")+"=?",finalState,id);
        }else if("review".equals(state)){
            String finalState="plm_mold_approval_notification".equals(table)?"pending_review":"pending_review";
            jdbc.update("update "+table+" set status=?,last_error=?,retry_requested=false,updated_at=now() where "+("plm_mold_approval_notification".equals(table)?"notification_id":"action_event_id")+"=?",finalState,clip(message),id);
            if("action".equals(kind))workflows.enqueueSyncError(instanceId,id,"开模审批外部动作待核对："+clip(message));
        }else{
            jdbc.update("update "+table+" set status='running',last_error=null,next_attempt_at=now()+interval '15 seconds',updated_at=now() where "+("plm_mold_approval_notification".equals(table)?"notification_id":"action_event_id")+"=?",id);
        }
    }

    private JsonNode call(String method,String path,ObjectNode body)throws Exception{
        String base=properties.getConnectorUrl()==null?"":properties.getConnectorUrl().trim().replaceAll("/+\\s*$","");
        String token=applicationProperties.getConnectorToken();
        if(base.isBlank())throw new IllegalStateException("尚未配置 PLM_APPROVAL_CONNECTOR_URL");
        if(token==null||token.isBlank())throw new IllegalStateException("尚未配置 PLM 连接器凭证");
        URI root=URI.create(base);if(!List.of("http","https").contains(root.getScheme())||root.getHost()==null||root.getUserInfo()!=null||root.getQuery()!=null||root.getFragment()!=null)throw new IllegalStateException("开模审批连接器地址格式无效");
        String content=body==null?"":json.writeValueAsString(body);
        var builder=HttpRequest.newBuilder(URI.create(base+path)).timeout(Duration.ofSeconds(15)).header("Authorization","Bearer "+token).header("Accept","application/json");
        if(body==null)builder.GET();else builder.header("Content-Type","application/json").POST(HttpRequest.BodyPublishers.ofString(content,StandardCharsets.UTF_8));
        var response=http.send(builder.build(),HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        JsonNode result;
        try{result=json.readTree(response.body());}catch(Exception invalid){throw new IllegalStateException("开模审批连接器返回无效响应");}
        if(response.statusCode()<200||response.statusCode()>=300)throw new IllegalStateException(result.path("reason").asText("开模审批连接器请求失败，HTTP "+response.statusCode()));
        return result;
    }

    private void failAction(Object id,Object instanceId,String reason){
        int count=jdbc.queryForObject("select attempt_count from plm_mold_approval_action_outbox where action_event_id=?",Integer.class,id);
        boolean review=count>=8;String status=review?"pending_review":"retry";long delay=Math.min(300,5L<<Math.min(count,6));
        jdbc.update("update plm_mold_approval_action_outbox set status=?,attempt_count=attempt_count+1,last_error=?,retry_requested=false,next_attempt_at=now()+(? * interval '1 second'),updated_at=now() where action_event_id=?",status,clip(reason),delay,id);
        if(review)workflows.enqueueSyncError(number(instanceId),number(id),"开模审批外部动作等待处理："+clip(reason));
    }

    private void failClaimedAction(Object id,Object instanceId,String reason,boolean retryRequested){
        int count=jdbc.queryForObject("select attempt_count from plm_mold_approval_action_outbox where action_event_id=?",Integer.class,id);
        boolean review=count>=8;String status=review?"pending_review":"retry";long delay=Math.min(300,5L<<Math.min(count,6));
        jdbc.update("update plm_mold_approval_action_outbox set status=?,last_error=?,retry_requested=?,next_attempt_at=now()+(? * interval '1 second'),updated_at=now() where action_event_id=?",status,clip(reason),retryRequested,delay,id);
        if(review)workflows.enqueueSyncError(number(instanceId),number(id),"开模审批外部动作等待处理："+clip(reason));
    }

    private void reviewAction(Object id,Object instanceId,String reason){
        jdbc.update("update plm_mold_approval_action_outbox set status='pending_review',last_error=?,retry_requested=false,updated_at=now() where action_event_id=?",clip(reason),id);
        workflows.enqueueSyncError(number(instanceId),number(id),"开模审批外部动作待核对："+clip(reason));
    }

    private void failNotification(Object id,String reason){
        int count=jdbc.queryForObject("select attempt_count from plm_mold_approval_notification where notification_id=?",Integer.class,id);
        boolean review=count>=8;String status=review?"pending_review":"queued";long delay=Math.min(300,5L<<Math.min(count,6));
        jdbc.update("update plm_mold_approval_notification set status=?,last_error=?,retry_requested=false,next_attempt_at=now()+(? * interval '1 second'),updated_at=now() where notification_id=?",status,clip(reason),delay,id);
    }

    private void reviewNotification(Object id,String reason){
        jdbc.update("update plm_mold_approval_notification set status='pending_review',last_error=?,retry_requested=false,updated_at=now() where notification_id=?",clip(reason),id);
    }

    private JsonNode read(Object value){try{return json.readTree(Objects.toString(value,"null"));}catch(Exception failure){return json.createObjectNode();}}
    private String encode(String value){return URLEncoder.encode(value,StandardCharsets.UTF_8);}
    private static long number(Object value){try{return Long.parseLong(Objects.toString(value,"0"));}catch(NumberFormatException failure){return 0;}}
    private static String clip(String value){String text=Objects.toString(value,"外部动作执行失败");return text.length()>1000?text.substring(0,1000):text;}
}
