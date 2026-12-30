package com.yuewei.plm.module.moldapplication;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yuewei.plm.common.exception.BusinessException;
import com.yuewei.plm.common.util.ProductBusinessCodeGenerator;
import com.yuewei.plm.module.integration.crm.catalog.CrmSkuBindingTasks;
import com.yuewei.plm.module.notification.DingTalkRobotNotificationClient;
import com.yuewei.plm.module.notification.SystemNotificationService;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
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
import java.util.LinkedHashSet;
import java.util.List;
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
    private final MoldDingTalkClient dingTalk;
    private final SystemNotificationService notifications;
    private final CrmSkuBindingTasks bindingTasks;
    private final AtomicBoolean running=new AtomicBoolean();
    private final ExecutorService executor=Executors.newSingleThreadExecutor(task->{var thread=new Thread(task,"plm-mold-approval-dispatch");thread.setDaemon(true);return thread;});
    private final HttpClient http=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).followRedirects(HttpClient.Redirect.NEVER).build();

    @Scheduled(fixedDelayString="${app.mold-approval.dispatch-interval-ms:5000}")
    void tick(){if(!running.compareAndSet(false,true))return;executor.execute(()->{try{dispatchActions();dispatchNotifications();}catch(RuntimeException failure){log.warn("开模审批投递轮询失败，type={}",failure.getClass().getSimpleName());}finally{running.set(false);}});}

    @PreDestroy void stop(){executor.shutdownNow();}

    void dispatchActions(){
        refreshActionDependencies();
        var rows=jdbc.queryForList("""
                select action_event_id,instance_id,application_id,step_no,action_code,status,payload::text as payload,
                       attempt_count,retry_requested,crm_binding_receipt::text as crm_binding_receipt
                  from plm_mold_approval_action_outbox
                 where next_attempt_at<=now()
                   and (status in ('pending','retry','running','waiting_binding')
                        or status='pending_review' and crm_binding_receipt is not null)
                 order by next_attempt_at,action_event_id limit 20
                """);
        for(var row:rows)try{dispatchAction(row);}catch(Exception failure){failAction(row.get("action_event_id"),row.get("instance_id"),failure.getMessage());}
    }

    private void dispatchAction(Map<String,Object> row)throws Exception{
        long id=number(row.get("action_event_id"));String action=Objects.toString(row.get("action_code"),"");JsonNode payload=read(row.get("payload"));
        if(hasUnresolvedDependencies(id)){
            if(!"running".equals(row.get("status"))) {
                jdbc.update("update plm_mold_approval_action_outbox set status='waiting_dependency',last_error='等待前置 CRM 成品 SKU 同步完成',updated_at=now() where action_event_id=? and status in ('pending','retry')",id);
            }
            return;
        }
        if("PLM_CODE_FORMALIZE".equals(action)){
            applications.formalizeInternalApprovalNode(number(row.get("application_id")),number(row.get("instance_id")),number(payload.path("taskId").asText()),payload.path("connectorEvent").path("approvalNodeCode").asText(),number(payload.path("actorUserId").asText()));
            jdbc.update("update plm_mold_approval_action_outbox set status='completed',last_error=null,retry_requested=false,updated_at=now() where action_event_id=?",id);
            return;
        }
        if ("CRM_SKU_SYNC".equals(action) && row.get("crm_binding_receipt") != null) {
            checkSkuBindings(row, payload, read(row.get("crm_binding_receipt")));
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
        if ("CRM_SKU_SYNC".equals(action) && "done".equals(status.path("state").asText())) {
            saveSkuBindingReceipt(row, payload, status);
            return;
        }
        finishDelivery("plm_mold_approval_action_outbox",id,status,number(row.get("instance_id")),"action");
    }

    private void saveSkuBindingReceipt(Map<String,Object> row, JsonNode payload, JsonNode delivery) {
        var codes = skuCodes(delivery);
        String target = crmTarget(delivery);
        if (codes.isEmpty() || !delivery.path("crmSkuCodes").isArray() || target.isBlank()) {
            reviewAction(row.get("action_event_id"), row.get("instance_id"),
                    "连接器未提供成品同步清单，请更新连接器后重试");
            return;
        }
        if (payload.path("connectorEvent").path("productLineId").asLong() <= 0) {
            reviewAction(row.get("action_event_id"), row.get("instance_id"), "开模申请的产品线无效");
            return;
        }
        try {
            var generator = new ProductBusinessCodeGenerator();
            for (String code : codes) generator.parseProductStateCode(code);
        } catch (BusinessException invalid) {
            reviewAction(row.get("action_event_id"), row.get("instance_id"), "连接器返回了无效的完整成品编码");
            return;
        }
        var receipt = json.createObjectNode().put("crmBaseUrl", target);
        receipt.set("crmSkuCodes", json.valueToTree(codes));
        jdbc.update("""
                update plm_mold_approval_action_outbox
                   set crm_binding_receipt=?::jsonb,status='waiting_binding',last_error='等待核验 PLM SKU 绑定',
                       next_attempt_at=now(),updated_at=now()
                 where action_event_id=? and status='running'
                """, receipt.toString(), row.get("action_event_id"));
    }

    private void checkSkuBindings(Map<String,Object> row, JsonNode payload, JsonNode receipt) {
        long product = payload.path("connectorEvent").path("productLineId").asLong();
        String target = crmTarget(receipt);
        var codes = skuCodes(receipt);
        boolean retryRequested = Boolean.TRUE.equals(row.get("retry_requested"));
        if (retryRequested) bindingTasks.retryApprovalBindings(product, target, codes);
        var progress = bindingTasks.approvalProgress(product, target, codes);
        int changed = jdbc.update("""
                update plm_mold_approval_action_outbox
                   set status=?,last_error=?,retry_requested=false,updated_at=now(),
                       next_attempt_at=now()+(? * interval '1 second')
                 where action_event_id=? and status=? and retry_requested=?
                """, progress.status(), progress.reason().isBlank() ? null : clip(progress.reason()),
                "pending_review".equals(progress.status()) ? 60 : 15,
                row.get("action_event_id"), row.get("status"), retryRequested);
        if (changed == 1 && "pending_review".equals(progress.status()) && !"pending_review".equals(row.get("status"))) {
            workflows.enqueueSyncError(number(row.get("instance_id")), number(row.get("action_event_id")),
                    "开模审批 CRM SKU 绑定待核对：" + clip(progress.reason()));
        }
    }

    private static List<String> skuCodes(JsonNode receipt) {
        var codes = new LinkedHashSet<String>();
        for (JsonNode value : receipt.path("crmSkuCodes")) {
            if (!value.isTextual() || value.asText().isBlank()) return List.of();
            codes.add(value.asText());
        }
        return List.copyOf(codes);
    }

    private static String crmTarget(JsonNode receipt) {
        return receipt.path("crmBaseUrl").asText("").strip().replaceAll("/+$", "");
    }

    private void refreshActionDependencies(){
        jdbc.update("""
                update plm_mold_approval_action_outbox action
                   set status='waiting_dependency',
                       last_error='等待前置 CRM 成品 SKU 同步完成',
                       updated_at=now()
                 where action.status in ('pending','retry')
                   and exists (
                       select 1
                         from plm_mold_approval_action_dependency dependency
                         join plm_mold_approval_action_outbox prerequisite
                           on prerequisite.action_event_id=dependency.prerequisite_action_event_id
                        where dependency.dependent_action_event_id=action.action_event_id
                          and prerequisite.status<>'completed'
                   )
                """);
        jdbc.update("""
                update plm_mold_approval_action_outbox action
                   set status='pending',last_error=null,updated_at=now()
                 where action.status='waiting_dependency'
                   and not exists (
                       select 1
                         from plm_mold_approval_action_dependency dependency
                         join plm_mold_approval_action_outbox prerequisite
                           on prerequisite.action_event_id=dependency.prerequisite_action_event_id
                        where dependency.dependent_action_event_id=action.action_event_id
                          and prerequisite.status<>'completed'
                   )
                """);
    }

    private boolean hasUnresolvedDependencies(long actionEventId){
        Integer count=jdbc.queryForObject("""
                select count(*)
                  from plm_mold_approval_action_dependency dependency
                  join plm_mold_approval_action_outbox prerequisite
                    on prerequisite.action_event_id=dependency.prerequisite_action_event_id
                 where dependency.dependent_action_event_id=?
                   and prerequisite.status<>'completed'
                """,Integer.class,actionEventId);
        return count!=null&&count>0;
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
