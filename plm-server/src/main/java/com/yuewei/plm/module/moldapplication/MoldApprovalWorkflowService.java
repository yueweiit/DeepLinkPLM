package com.yuewei.plm.module.moldapplication;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yuewei.plm.common.exception.BusinessException;
import com.yuewei.plm.module.pilot.PilotAccessService;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.*;

@Service
@RequiredArgsConstructor
public class MoldApprovalWorkflowService {
    private static final Set<String> SOURCES = Set.of("model", "research");
    private static final Set<String> ACTIONS = Set.of("PLM_CODE_FORMALIZE", "ERP_MATERIAL_SYNC", "CRM_SKU_SYNC", "CRM_MARK_MOLDED");
    private static final Set<String> EVENTS = Set.of("task_assigned", "node_result", "final_result", "sync_error");
    private static final Set<String> CHANNELS = Set.of("plm", "dingtalk_personal", "dingtalk_group");
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final PilotAccessService access;
    private final MoldApplicationService moldApplications;

    public List<Map<String,Object>> list(String sourceType, String status) {
        access.requirePermission("approval:view");
        if (sourceType != null && !SOURCES.contains(sourceType)) throw invalid("开模审批来源无效");
        var sql = new StringBuilder("select workflow_id as \"workflowId\",source_type as \"sourceType\",workflow_name as \"workflowName\",version_no as \"versionNo\",status,default_flag as \"defaultFlag\",nodes,notification_settings as \"notificationSettings\",description,updated_at as \"updatedAt\" from plm_mold_approval_workflow where deleted_flag=0");
        var args = new ArrayList<Object>();
        if (sourceType != null) { sql.append(" and source_type=?"); args.add(sourceType); }
        if (status != null && !status.isBlank()) { sql.append(" and status=?"); args.add(status); }
        sql.append(" order by source_type,workflow_name,version_no desc");
        var rows=jdbc.queryForList(sql.toString(), args.toArray());
        for(var row:rows){row.put("nodes",readJson(row.get("nodes")));row.put("notificationSettings",readJson(row.get("notificationSettings")));}
        return rows;
    }

    public Map<String,Object> options() {
        access.requirePermission("approval:write");
        return Map.of(
            "users", jdbc.queryForList("select user_id as \"userId\",coalesce(display_name,username) as name from sys_user where status='active' and deleted_flag=0 order by display_name,username"),
            "roles", jdbc.queryForList("select role_id as \"roleId\",name from plm_permission_role order by name"),
            "actions", List.of(
                Map.of("value","PLM_CODE_FORMALIZE","label","PLM 编码正式建档"),
                Map.of("value","ERP_MATERIAL_SYNC","label","ERP 物料同步"),
                Map.of("value","CRM_SKU_SYNC","label","CRM 成品 SKU 同步"),
                Map.of("value","CRM_MARK_MOLDED","label","CRM 标记已开模")
            ),
            "sources", List.of(Map.of("value","model","label","型号研发开模申请"),Map.of("value","research","label","新品研发开模申请"))
        );
    }

    @Transactional
    public Map<String,Object> create(Map<String,Object> input) {
        access.requirePermission("approval:write");
        var actor = access.actor();
        var value = normalize(input, false);
        Long version=jdbc.queryForObject("select coalesce(max(version_no),0)+1 from plm_mold_approval_workflow where source_type=? and workflow_name=? and deleted_flag=0",Long.class,value.get("sourceType"),value.get("workflowName"));
        var id = jdbc.queryForObject("insert into plm_mold_approval_workflow(source_type,workflow_name,version_no,status,default_flag,nodes,notification_settings,description,created_by,updated_by) values(?,?,?,'draft',false,?::jsonb,?::jsonb,?,?,?) returning workflow_id", Long.class,
                value.get("sourceType"), value.get("workflowName"),version, write(value.get("nodes")), write(value.get("notificationSettings")), value.get("description"), actor.username(), actor.username());
        return detail(id);
    }

    @Transactional
    public Map<String,Object> update(long id, Map<String,Object> input) {
        access.requirePermission("approval:write");
        var actor = access.actor();
        var current = detailRow(id);
        if (!"draft".equals(current.get("status"))) throw invalid("已发布流程请复制后编辑新版本");
        var value = normalize(input, false);
        jdbc.update("update plm_mold_approval_workflow set source_type=?,workflow_name=?,nodes=?::jsonb,notification_settings=?::jsonb,description=?,updated_at=now(),updated_by=? where workflow_id=? and status='draft'",
                value.get("sourceType"), value.get("workflowName"), write(value.get("nodes")), write(value.get("notificationSettings")), value.get("description"), actor.username(), id);
        return detail(id);
    }

    @Transactional
    public Map<String,Object> copy(long id) {
        access.requirePermission("approval:write");
        var row = detailRow(id);
        Long version = jdbc.queryForObject("select coalesce(max(version_no),0)+1 from plm_mold_approval_workflow where source_type=? and workflow_name=? and deleted_flag=0", Long.class, row.get("sourceType"), row.get("workflowName"));
        var actor = access.actor();
        Long next = jdbc.queryForObject("insert into plm_mold_approval_workflow(source_type,workflow_name,version_no,status,default_flag,nodes,notification_settings,description,created_by,updated_by) select source_type,workflow_name,?, 'draft',false,nodes,notification_settings,description,?,? from plm_mold_approval_workflow where workflow_id=? returning workflow_id", Long.class, version, actor.username(), actor.username(), id);
        return detail(next);
    }

    @Transactional
    public Map<String,Object> publish(long id) {
        access.requirePermission("approval:write");
        var row = detailRow(id);
        if (!"draft".equals(row.get("status"))) throw invalid("只有草稿流程可以发布");
        var nodes = json.valueToTree(row.get("nodes"));
        if (!nodes.isArray() || nodes.isEmpty()) throw invalid("审批流程至少需要一个节点");
        for (JsonNode node : nodes) resolveAssignees(node);
        var actor = access.actor();
        jdbc.update("update plm_mold_approval_workflow set default_flag=false,updated_at=now(),updated_by=? where source_type=? and default_flag", actor.username(), row.get("sourceType"));
        jdbc.update("update plm_mold_approval_workflow set status='published',default_flag=true,updated_at=now(),updated_by=? where workflow_id=?", actor.username(), id);
        return detail(id);
    }

    public Map<String,Object> detail(long id) {
        access.requirePermission("approval:view");
        return detailRow(id);
    }

    private Map<String,Object> detailRow(long id) {
        var rows = jdbc.queryForList("select workflow_id as \"workflowId\",source_type as \"sourceType\",workflow_name as \"workflowName\",version_no as \"versionNo\",status,default_flag as \"defaultFlag\",nodes,notification_settings as \"notificationSettings\",description,updated_at as \"updatedAt\" from plm_mold_approval_workflow where workflow_id=? and deleted_flag=0", id);
        if (rows.isEmpty()) throw invalid("开模审批流程不存在");
        var row = rows.get(0);
        row.put("nodes", readJson(row.get("nodes")));
        row.put("notificationSettings", readJson(row.get("notificationSettings")));
        return row;
    }

    @Transactional
    public Map<String,Object> submit(long applicationId) {
        access.requirePermission("mold-application:create");
        var actor = access.actor();
        var appRows = jdbc.queryForList("select a.application_id,a.applicant_id,a.status,a.source_system,a.product_line_id,a.project_id,a.form_data,a.source_snapshot_json,a.generated_codes,a.execution_intent,coalesce(p.development_mode,'') as development_mode from plm_mold_application a left join plm_product p on p.product_id=a.product_line_id where a.application_id=? and a.deleted_flag=0 for update of a", applicationId);
        if (appRows.size() != 1) throw invalid("开模申请不存在");
        var app = appRows.get(0);
        if (!Objects.equals(((Number)app.get("applicant_id")).longValue(), actor.userId()) && !actor.allPermissions()) throw invalid("只能提交本人创建的开模申请");
        if (!"plm".equals(app.get("source_system"))) throw invalid("该申请不属于 PLM 草稿，请继续使用原钉钉流程");
        if (!"draft".equals(app.get("status"))) throw invalid("只有草稿或驳回退回的申请可以提交系统审批");
        moldApplications.validateInternalSubmission(applicationId);
        if (app.get("product_line_id") instanceof Number productId) access.requireProduct(productId.longValue());
        if (jdbc.queryForObject("select count(*) from plm_attachment where owner_object_type='MoldApplication' and owner_object_id=? and deleted_flag=0 and download_status<>'downloaded'", Integer.class, applicationId) > 0) throw invalid("附件尚未完成归档，请处理后再提交");
        String sourceType = "research".equals(readJson(app.get("source_snapshot_json")).path("researchSubmission").path("mode").asText())
                || "launch_v1".equals(app.get("development_mode")) ? "research" : "model";
        var templates = jdbc.queryForList("select workflow_id,workflow_name,version_no,nodes,notification_settings from plm_mold_approval_workflow where source_type=? and status='published' and default_flag and deleted_flag=0", sourceType);
        if (templates.size() != 1) throw invalid(sourceType.equals("research") ? "请管理员先发布并设置新品研发开模审批流程" : "请管理员先发布并设置型号研发开模审批流程");
        var template = templates.get(0);
        JsonNode configured = readJson(template.get("nodes"));
        var snapshot = json.createObjectNode();
        snapshot.put("workflowId", ((Number)template.get("workflow_id")).longValue());
        snapshot.put("workflowName", Objects.toString(template.get("workflow_name"),""));
        snapshot.put("workflowVersion", ((Number)template.get("version_no")).intValue());
        snapshot.set("notificationSettings", readJson(template.get("notification_settings")));
        var steps = json.createArrayNode();
        for (JsonNode configuredNode : configured) {
            var resolved = resolveAssignees(configuredNode);
            ObjectNode node = configuredNode.deepCopy();
            node.put("stepNo", steps.size()+1);
            node.set("resolvedUserIds", json.valueToTree(resolved));
            steps.add(node);
        }
        snapshot.set("nodes", steps);
        Long instanceId = jdbc.queryForObject("insert into plm_mold_approval_instance(application_id,workflow_id,workflow_version,source_type,status,current_step,workflow_snapshot,submitted_by) values(?,?,?,?, 'in_progress',1,?::jsonb,?) returning instance_id", Long.class,
                applicationId, template.get("workflow_id"), template.get("version_no"), sourceType, write(snapshot), actor.userId());
        createStepTasks(instanceId, steps.get(0));
        jdbc.update("update plm_mold_application set status='submitted',remote_status='RUNNING',remote_result=null,approval_granted=false,updated_at=now(),updated_by=? where application_id=?", actor.username(), applicationId);
        event(instanceId, null, "submitted", Map.of("sourceType", sourceType, "workflowVersion", template.get("version_no")), actor.userId());
        enqueueNotifications(instanceId, "task_assigned", "submit", "开模申请待审批", "新的开模申请已分派给你", applicantId(app), currentAssignees(instanceId), readJson(template.get("notification_settings")));
        return instance(instanceId);
    }

    public Map<String,Object> myTasks() {
        access.requirePermission("approval:view");
        return Map.of("items", jdbc.queryForList("select t.task_id as \"taskId\",i.instance_id as \"instanceId\",i.application_id as \"applicationId\",t.step_no as \"stepNo\",t.node_code as \"nodeCode\",t.node_name as \"nodeName\",a.title,a.model,a.tipo,a.applicant_id as \"applicantId\",coalesce(u.display_name,u.username) as \"applicantName\",t.created_at as \"createdAt\" from plm_mold_approval_task t join plm_mold_approval_instance i on i.instance_id=t.instance_id join plm_mold_application a on a.application_id=i.application_id join sys_user u on u.user_id=a.applicant_id where t.approver_user_id=? and t.status='pending' and i.status='in_progress' order by t.created_at,t.task_id", access.actorId()));
    }

    @Transactional
    public Map<String,Object> decide(long taskId, String decision, String comment) {
        access.requirePermission("approval:view");
        if (!Set.of("approve","reject").contains(decision)) throw invalid("审批决定无效");
        if (comment != null && comment.length()>2000) throw invalid("审批意见不能超过2000字");
        var actor = access.actor();
        var rows = jdbc.queryForList("select t.task_id,t.instance_id,t.step_no,t.node_code,t.node_name,t.status,i.application_id,i.workflow_snapshot,i.status as instance_status from plm_mold_approval_task t join plm_mold_approval_instance i on i.instance_id=t.instance_id where t.task_id=? and t.approver_user_id=? for update of t,i", taskId, actor.userId());
        if (rows.size()!=1) throw invalid("审批任务不存在或未分派给当前用户");
        var task=rows.get(0);
        if (!"pending".equals(task.get("status")) || !"in_progress".equals(task.get("instance_status"))) throw invalid("此审批任务已处理");
        long instanceId=((Number)task.get("instance_id")).longValue();
        int step=((Number)task.get("step_no")).intValue();
        boolean approved="approve".equals(decision);
        jdbc.update("update plm_mold_approval_task set status=?,decision_comment=?,decided_at=now() where task_id=?",approved?"approved":"rejected",comment,taskId);
        event(instanceId,taskId,approved?"node_approved":"node_rejected",Map.of("comment",Objects.toString(comment,"")),actor.userId());
        JsonNode snapshot=readJson(task.get("workflow_snapshot"));
        JsonNode node=snapshot.path("nodes").path(step-1);
        long applicant=jdbc.queryForObject("select applicant_id from plm_mold_application where application_id=?",Long.class,task.get("application_id"));
        if (!approved) {
            jdbc.update("update plm_mold_approval_task set status='skipped' where instance_id=? and status='pending'",instanceId);
            jdbc.update("update plm_mold_approval_instance set status='rejected',finished_at=now() where instance_id=?",instanceId);
            jdbc.update("update plm_mold_application set status='draft',remote_status=null,remote_result='reject',approval_granted=false,updated_at=now(),updated_by=? where application_id=?",actor.username(),task.get("application_id"));
            enqueueNotifications(instanceId,"node_result","step-"+step+"-reject","开模申请节点已驳回","节点“"+task.get("node_name")+"”已驳回"+(comment==null||comment.isBlank()?"":"："+comment),applicant,stepAssignees(instanceId,step),snapshot.path("notificationSettings"));
            enqueueNotifications(instanceId,"final_result","rejected-"+step,"开模申请已退回修改","申请已退回，请修改后重新提交",applicant,List.of(applicant),snapshot.path("notificationSettings"));
            return instance(instanceId);
        }
        boolean all="ALL".equalsIgnoreCase(node.path("approvalMode").asText("ANY"));
        if (!all) jdbc.update("update plm_mold_approval_task set status='skipped' where instance_id=? and step_no=? and status='pending'",instanceId,step);
        int pending=jdbc.queryForObject("select count(*) from plm_mold_approval_task where instance_id=? and step_no=? and status='pending'",Integer.class,instanceId,step);
        if (pending>0) return instance(instanceId);
        enqueueActions(instanceId, ((Number)task.get("application_id")).longValue(), step, node, true, taskId, actor.userId());
        enqueueNotifications(instanceId,"node_result","step-"+step+"-approve","开模申请节点已通过","节点“"+task.get("node_name")+"”已通过",applicant,stepAssignees(instanceId,step),snapshot.path("notificationSettings"));
        ArrayNode nodes=(ArrayNode)snapshot.path("nodes");
        if (step<nodes.size()) {
            int next=step+1;
            jdbc.update("update plm_mold_approval_instance set current_step=? where instance_id=?",next,instanceId);
            createStepTasks(instanceId,nodes.get(next-1));
            enqueueNotifications(instanceId,"task_assigned","step-"+next,"开模申请待审批","新的开模申请已分派给你",applicant,resolvedIds(nodes.get(next-1)),snapshot.path("notificationSettings"));
        } else {
            jdbc.update("update plm_mold_approval_instance set status='approved',finished_at=now() where instance_id=?",instanceId);
            enqueueNotifications(instanceId,"final_result","approved","开模申请已通过","系统内开模申请已审批通过",applicant,stepAssignees(instanceId,step),snapshot.path("notificationSettings"));
            moldApplications.grantInternalApproval(((Number)task.get("application_id")).longValue(),instanceId,taskId);
        }
        return instance(instanceId);
    }

    public Map<String,Object> applicationInstance(long applicationId) {
        access.requirePermission("collaboration:view");
        var rows=jdbc.queryForList("select i.instance_id from plm_mold_approval_instance i join plm_mold_application a on a.application_id=i.application_id where i.application_id=? and i.deleted_flag=0 and a.deleted_flag=0 order by i.instance_id desc limit 1",applicationId);
        if(rows.isEmpty())return Map.of("instance",Map.of(),"events",List.of(),"actions",List.of(),"notifications",List.of());
        Long id=((Number)rows.get(0).get("instance_id")).longValue();
        return Map.of("instance",instance(id),"events",jdbc.queryForList("select event_id as \"eventId\",task_id as \"taskId\",event_type as \"eventType\",event_data as data,actor_user_id as \"actorUserId\",created_at as \"createdAt\" from plm_mold_approval_event where instance_id=? order by event_id",id),"actions",jdbc.queryForList("select action_event_id as \"actionEventId\",step_no as \"stepNo\",action_code as \"actionCode\",status,last_error as \"lastError\",attempt_count as \"attemptCount\",updated_at as \"updatedAt\" from plm_mold_approval_action_outbox where instance_id=? order by action_event_id",id),"notifications",jdbc.queryForList("select notification_id as \"notificationId\",event_type as \"eventType\",channel,recipient_user_id as \"recipientUserId\",status,last_error as \"lastError\",created_at as \"createdAt\" from plm_mold_approval_notification where instance_id=? order by notification_id",id));
    }

    public Map<String,Object> myNotifications() {
        access.requirePermission("approval:view");
        return Map.of("items", jdbc.queryForList("""
                select notification_id as \"notificationId\",instance_id as \"instanceId\",event_type as \"eventType\",
                       title,message,status,created_at as \"createdAt\"
                  from plm_mold_approval_notification
                 where channel='plm' and recipient_user_id=?
                 order by notification_id desc limit 100
                """, access.actorId()));
    }

    @Transactional
    public void retryNotification(long notificationId) {
        access.requirePermission("approval:write");
        int changed = jdbc.update("update plm_mold_approval_notification set status='queued',attempt_count=0,last_error=null,retry_requested=true,next_attempt_at=now(),updated_at=now() where notification_id=? and channel<>'plm' and status in ('failed','pending_review')", notificationId);
        if (changed != 1) throw invalid("当前通知不处于可重试状态");
    }

    @Transactional
    public void retryAction(long actionEventId){
        access.requirePermission("approval:write");
        int changed=jdbc.update("update plm_mold_approval_action_outbox set status='pending',attempt_count=0,last_error=null,retry_requested=true,next_attempt_at=now(),updated_at=now() where action_event_id=? and status in ('retry','pending_review')",actionEventId);
        if(changed!=1)throw invalid("当前外部动作不处于可重试状态");
    }

    public Map<String,Object> instance(long id) {
        access.requirePermission("approval:view");
        var rows=jdbc.queryForList("select i.instance_id as \"instanceId\",i.application_id as \"applicationId\",i.source_type as \"sourceType\",i.workflow_id as \"workflowId\",i.workflow_version as \"workflowVersion\",i.status,i.current_step as \"currentStep\",i.workflow_snapshot as \"workflowSnapshot\",i.submitted_by as \"submittedBy\",i.submitted_at as \"submittedAt\",i.finished_at as \"finishedAt\",a.title,a.model,a.tipo,coalesce(u.display_name,u.username) as \"applicantName\" from plm_mold_approval_instance i join plm_mold_application a on a.application_id=i.application_id join sys_user u on u.user_id=a.applicant_id where i.instance_id=? and i.deleted_flag=0",id);
        if(rows.isEmpty())throw invalid("系统审批实例不存在");
        var value=rows.get(0);value.put("tasks",jdbc.queryForList("select task_id as \"taskId\",step_no as \"stepNo\",node_code as \"nodeCode\",node_name as \"nodeName\",approver_user_id as \"approverUserId\",coalesce(u.display_name,u.username) as \"approverName\",status,decision_comment as comment,decided_at as \"decidedAt\" from plm_mold_approval_task t join sys_user u on u.user_id=t.approver_user_id where instance_id=? order by step_no,task_id",id));
        value.put("workflowSnapshot",readJson(value.get("workflowSnapshot")));
        value.put("actions",jdbc.queryForList("select action_event_id as \"actionEventId\",step_no as \"stepNo\",action_code as \"actionCode\",status,last_error as \"lastError\",attempt_count as \"attemptCount\",updated_at as \"updatedAt\" from plm_mold_approval_action_outbox where instance_id=? order by action_event_id",id));
        value.put("notifications",jdbc.queryForList("select notification_id as \"notificationId\",event_type as \"eventType\",channel,recipient_user_id as \"recipientUserId\",status,last_error as \"lastError\",created_at as \"createdAt\" from plm_mold_approval_notification where instance_id=? order by notification_id",id));
        value.put("events",jdbc.queryForList("select event_id as \"eventId\",task_id as \"taskId\",event_type as \"eventType\",event_data as data,actor_user_id as \"actorUserId\",created_at as \"createdAt\" from plm_mold_approval_event where instance_id=? order by event_id",id));
        return value;
    }

    private Map<String,Object> normalize(Map<String,Object> input, boolean published) {
        String source=Objects.toString(input.get("sourceType"),"");
        if(!SOURCES.contains(source))throw invalid("请选择型号研发或新品研发来源");
        String name=Objects.toString(input.get("workflowName"),"").trim();
        if(name.isBlank()||name.length()>128)throw invalid("流程名称必填且不能超过128字");
        JsonNode nodes=json.valueToTree(input.get("nodes"));
        if(nodes==null||!nodes.isArray())throw invalid("流程节点格式无效");
        var normalized=json.createArrayNode();int step=0;var codes=new HashSet<String>();
        for(JsonNode raw:nodes){
            String nodeName=raw.path("nodeName").asText(raw.path("name").asText("")).trim();
            String code=raw.path("nodeCode").asText("").trim().toUpperCase(Locale.ROOT);
            if(nodeName.isBlank()||code.isBlank()||!code.matches("[A-Z0-9_]{2,96}")||!codes.add(code))throw invalid("节点名称和唯一节点编码不能为空");
            String type=raw.path("assigneeType").asText("USER").toUpperCase(Locale.ROOT);
            if(!Set.of("USER","ROLE").contains(type))throw invalid("节点负责人类型无效");
            String mode=raw.path("approvalMode").asText("ANY").toUpperCase(Locale.ROOT);
            if(!Set.of("ANY","ALL").contains(mode))throw invalid("节点审批方式无效");
            JsonNode actions=raw.path("actions");if(!actions.isArray())actions=json.createArrayNode();
            var node=json.createObjectNode().put("stepNo",++step).put("nodeCode",code).put("nodeName",nodeName).put("assigneeType",type).put("assigneeId",raw.path("assigneeId").asText(raw.path("userId").asText(raw.path("roleId").asText("")))).put("approvalMode",mode);
            if(raw.hasNonNull("description"))node.put("description",raw.path("description").asText());
            var safeActions=json.createArrayNode();for(JsonNode action:actions){String a=action.asText().toUpperCase(Locale.ROOT);if(!ACTIONS.contains(a))throw invalid("包含不支持的节点动作："+a);if(!safeActions.toString().contains("\""+a+"\""))safeActions.add(a);}node.set("actions",safeActions);normalized.add(node);
        }
        JsonNode notification=json.valueToTree(input.get("notificationSettings"));if(notification==null||!notification.isObject())notification=json.createObjectNode();
        var normalizedNotifications=json.createObjectNode();
        for(String event:EVENTS){
            JsonNode config=notification.path(event);
            ObjectNode safe=config.isObject()?(ObjectNode)config.deepCopy():json.createObjectNode();
            for(String key:List.of("plmApprover","plmApplicant","dingtalkPersonalApprover","dingtalkPersonalApplicant","dingtalkGroup")){
                if(safe.has(key)&&!safe.path(key).isBoolean())throw invalid("通知开关格式无效");
                if(!safe.has(key))safe.put(key,false);
            }
            String groupTarget=safe.path("groupTarget").asText("").trim();
            if(groupTarget.length()>512)throw invalid("钉钉群机器人地址不能超过512字");
            safe.put("groupTarget",groupTarget);
            if(safe.path("dingtalkGroup").asBoolean(false)&&groupTarget.isBlank())throw invalid("启用群机器人通知时须填写该事件的群机器人地址");
            if(safe.path("dingtalkGroup").asBoolean(false))try{
                var uri=new java.net.URI(groupTarget);
                if(!"https".equalsIgnoreCase(uri.getScheme())||!"oapi.dingtalk.com".equalsIgnoreCase(uri.getHost())||!"/robot/send".equals(uri.getPath())||uri.getRawQuery()==null||uri.getUserInfo()!=null||uri.getFragment()!=null)throw invalid("钉钉群机器人地址须使用官方 HTTPS 机器人入口");
            }catch(java.net.URISyntaxException failure){throw invalid("钉钉群机器人地址格式无效");}
            normalizedNotifications.set(event,safe);
        }
        return Map.of("sourceType",source,"workflowName",name,"nodes",normalized,"notificationSettings",normalizedNotifications,"description",Objects.toString(input.get("description"),""));
    }

    private List<Long> resolveAssignees(JsonNode node) {
        String type=node.path("assigneeType").asText("USER").toUpperCase(Locale.ROOT);
        long id;try{id=Long.parseLong(node.path("assigneeId").asText());}catch(Exception failure){throw invalid("节点负责人未配置");}
        List<Long> ids=type.equals("ROLE") ? jdbc.queryForList("select u.user_id from plm_permission_role_member m join sys_user u on u.user_id=m.user_id where m.role_id=? and u.status='active' and u.deleted_flag=0 order by u.user_id",Long.class,id)
                : jdbc.queryForList("select user_id from sys_user where user_id=? and status='active' and deleted_flag=0",Long.class,id);
        if(ids.isEmpty())throw invalid("节点负责人或角色没有有效成员");
        return ids;
    }
    private List<Long> assignees(JsonNode node) {
        return resolveAssignees(node);
    }
    private void createStepTasks(long instanceId,JsonNode node){for(Long user:resolvedIds(node))jdbc.update("insert into plm_mold_approval_task(instance_id,step_no,node_code,node_name,approver_user_id) values(?,?,?,?,?) on conflict(instance_id,step_no,approver_user_id) do nothing",instanceId,node.path("stepNo").asInt(),node.path("nodeCode").asText(),node.path("nodeName").asText(),user);}
    private List<Long> resolvedIds(JsonNode node){var result=new ArrayList<Long>();for(JsonNode value:node.path("resolvedUserIds"))if(value.canConvertToLong())result.add(value.asLong());return result;}
    private List<Long> currentAssignees(long instance){return jdbc.queryForList("select approver_user_id from plm_mold_approval_task where instance_id=? and step_no=(select current_step from plm_mold_approval_instance where instance_id=?) and status='pending' order by task_id",Long.class,instance,instance);}
    private List<Long> stepAssignees(long instance,int step){return jdbc.queryForList("select approver_user_id from plm_mold_approval_task where instance_id=? and step_no=? order by task_id",Long.class,instance,step);}
    private Long applicantId(Map<String,Object> row){return ((Number)row.get("applicant_id")).longValue();}
    private void enqueueActions(long instance,long application,int step,JsonNode node,boolean passed,long taskId,long actorUserId){
        if(!passed)return;
        var appRows=jdbc.queryForList("select a.model,a.tipo,a.generated_codes,a.product_line_id,a.phone_model_id,a.execution_intent,a.form_data::text as form_data,a.source_snapshot_json::text as source_snapshot,a.execution_resolution_json::text as execution_resolution,coalesce(code.code_value,'') as phone_model_code from plm_mold_application a left join plm_code_item code on code.code_item_id=a.phone_code_item_id where a.application_id=? and a.deleted_flag=0",application);
        if(appRows.size()!=1)throw invalid("无法读取开模申请编码动作资料");
        var app=appRows.get(0);var form=readJson(app.get("form_data"));
        var connectorEvent=json.createObjectNode().put("approvalInstanceId",instance).put("applicationId",application)
                .put("modelName",Objects.toString(app.get("model"),"")).put("itemName",Objects.toString(app.get("model"),""))
                .put("tipoType",Objects.toString(app.get("tipo"),"")).put("itemCode",Objects.toString(app.get("generated_codes"),""))
                .put("productLineId",app.get("product_line_id") instanceof Number n?n.longValue():0)
                .put("phoneModelId",app.get("phone_model_id") instanceof Number n?n.longValue():0)
                .put("phoneModelCode",Objects.toString(app.get("phone_model_code"),""))
                .put("executionIntent",Objects.toString(app.get("execution_intent"),""));
        var source=readJson(app.get("source_snapshot"));
        for(String field:List.of("networkType","holeType","phoneBrandName","moldMarking","structureDescription","intent","materialCodes","isNewModel","relationId","relationVersion","codeRuleVersion")){
            if(form.has(field))connectorEvent.set(field,form.get(field));
            else if(source.path("engineeringPlan").has(field))connectorEvent.set(field,source.path("engineeringPlan").get(field));
        }
        JsonNode researchCoding=readJson(app.get("execution_resolution")).path("researchCoding");
        if(researchCoding.path("generatedProductCodes").isArray())connectorEvent.set("finishedProductCodes",researchCoding.path("generatedProductCodes").deepCopy());
        else if(researchCoding.path("products").isArray()){
            var finished=new LinkedHashSet<String>();
            for(JsonNode product:researchCoding.path("products")){
                String code=product.path("finishedProductCode").asText(product.path("productCode").asText(""));
                if(!code.isBlank())finished.add(code);
            }
            connectorEvent.set("finishedProductCodes",json.valueToTree(finished));
        }
        connectorEvent.put("approvalNodeCode",node.path("nodeCode").asText()).put("approvalStepNo",step);
        var payload=json.createObjectNode().put("taskId",taskId).put("actorUserId",actorUserId);
        payload.set("connectorEvent",connectorEvent);
        for(JsonNode value:node.path("actions")){
            String action=value.asText();String key=instance+":"+step+":"+action;
            jdbc.update("insert into plm_mold_approval_action_outbox(action_key,instance_id,application_id,step_no,action_code,payload) values(?,?,?,?,?,?::jsonb) on conflict(action_key) do nothing",key,instance,application,step,action,write(payload));
        }
    }
    private void enqueueNotifications(long instance,String event,String eventKey,String title,String message,long applicant,List<Long> approvers,JsonNode settings){
        JsonNode config=settings.path(event);
        if(config.path("plmApprover").asBoolean(false))for(Long user:approvers)addNotification(instance,event,eventKey,"plm",user,"",title,message,true);
        if(config.path("plmApplicant").asBoolean(false))addNotification(instance,event,eventKey,"plm",applicant,"",title,message,true);
        if(config.path("dingtalkPersonalApprover").asBoolean(false))for(Long user:approvers)addNotification(instance,event,eventKey,"dingtalk_personal",user,"",title,message,true);
        if(config.path("dingtalkPersonalApplicant").asBoolean(false))addNotification(instance,event,eventKey,"dingtalk_personal",applicant,"",title,message,true);
        String group=config.path("groupTarget").asText("");addNotification(instance,event,eventKey,"dingtalk_group",null,group,title,message,config.path("dingtalkGroup").asBoolean(false)&&!group.isBlank());
    }
    private void addNotification(long instance,String event,String eventKey,String channel,Long user,String target,String title,String message,boolean enabled){
        if("dingtalk_personal".equals(channel)&&user!=null){
            var ids=jdbc.queryForList("select dingtalk_user_id from plm_pilot_account where user_id=? and nullif(btrim(dingtalk_user_id),'') is not null",String.class,user);
            if(!ids.isEmpty())target=ids.get(0);
        }
        String dedupe=instance+":"+event+":"+eventKey+":"+channel+":"+Objects.toString(user,"group");
        jdbc.update("insert into plm_mold_approval_notification(instance_id,event_type,channel,recipient_user_id,target,title,message,status,dedupe_key) values(?,?,?,?,?,?,?,?,?) on conflict do nothing",instance,event,channel,user,target,title,message,enabled?("plm".equals(channel)?"sent":"queued"):"disabled",dedupe);
    }

    @Transactional
    public void enqueueSyncError(long instanceId,long actionEventId,String message){
        var rows=jdbc.queryForList("select i.application_id,i.workflow_snapshot,a.applicant_id from plm_mold_approval_instance i join plm_mold_application a on a.application_id=i.application_id where i.instance_id=? and i.deleted_flag=0",instanceId);
        if(rows.size()!=1)return;
        var row=rows.get(0);JsonNode snapshot=readJson(row.get("workflow_snapshot"));long applicant=((Number)row.get("applicant_id")).longValue();
        var current=currentAssignees(instanceId);if(current.isEmpty())current=List.of(applicant);
        enqueueNotifications(instanceId,"sync_error","action-"+actionEventId,"开模审批外部同步异常",message,applicant,current,snapshot.path("notificationSettings"));
    }
    private void event(long instance,Long task,String type,Object data,long actor){jdbc.update("insert into plm_mold_approval_event(instance_id,task_id,event_type,event_data,actor_user_id) values(?,?,?,?::jsonb,?)",instance,task,type,write(data),actor);}
    private JsonNode readJson(Object value){try{return json.readTree(Objects.toString(value,"null"));}catch(Exception e){return json.createObjectNode();}}
    private String write(Object value){try{return json.writeValueAsString(value);}catch(Exception e){throw new IllegalStateException("无法编码审批快照",e);}}
    private static BusinessException invalid(String message){return new BusinessException(40001,message);}
}
