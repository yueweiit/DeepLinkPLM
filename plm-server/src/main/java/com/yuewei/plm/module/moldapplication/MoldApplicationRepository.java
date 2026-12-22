package com.yuewei.plm.module.moldapplication;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yuewei.plm.common.util.ProductBusinessCodeGenerator;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import static com.yuewei.plm.module.moldapplication.MoldApplicationForms.*;

@Repository
public class MoldApplicationRepository {
    private static final String RESEARCH_CODE_CONFLICT = "researchMoldCodeConflict";
    static final String RESEARCH_CODE_CONFLICT_MESSAGE = "钉钉「生成的编码」与 PLM 已确认的模具编码冲突，请核对后重新同步";
    private final JdbcTemplate jdbc;private final ObjectMapper json;
    public MoldApplicationRepository(JdbcTemplate jdbc,ObjectMapper json){this.jdbc=jdbc;this.json=json;}
    public JdbcTemplate jdbc(){return jdbc;}
    public String json(Object value){try{return json.writeValueAsString(value);}catch(Exception e){throw invalid("申请数据无法序列化");}}
    public JsonNode node(Object value){try{return json.readTree(Objects.toString(value,"{}"));}catch(Exception e){throw invalid("申请快照无法解析");}}
    public static final String SELECT="""
        select a.application_id as "applicationId",a.source_system as "sourceSystem",a.process_code as "processCode",
          a.external_instance_id as "instanceId",a.approval_no as "approvalNo",a.title,a.model,a.tipo,a.generated_codes as "generatedCodes",
          a.form_data::text as "formJson",a.remote_status as "remoteStatus",a.remote_result as "remoteResult",a.status,
          a.approval_granted as "approvalGranted",a.schema_version as "schemaVersion",a.originator_user_id as "originatorUserId",
          a.originator_name as "originatorName",a.department_id as "departmentId",a.department_name as "departmentName",
          a.source_created_at as "sourceCreatedAt",a.source_finished_at as "sourceFinishedAt",a.last_synced_at as "lastSyncedAt",
          a.applicant_id as "applicantId",a.product_line_id as "productLineId",a.phone_code_item_id as "phoneCodeItemId",
          a.project_id as "projectId",a.item_id as "itemId",a.mold_set_id as "moldSetId",a.previous_application_id as "previousApplicationId",
          a.phone_model_id as "phoneModelId",(select c.code_value from plm_code_item c where c.code_item_id=a.phone_code_item_id) as "phoneModelCode",a.source_snapshot_json::text as "sourceSnapshotJson",
          a.execution_intent as "executionIntent",a.target_item_id as "targetItemId",a.target_mold_set_id as "targetMoldSetId",a.target_project_id as "targetProjectId",
          a.execution_reason as "executionReason",a.new_application_requested as "newApplication",a.draft_request_id as "draftRequestId",
          a.provisioning_status as "provisioningStatus",a.provisioning_error as "provisioningError",a.execution_status as "executionStatus",
          a.dingtalk_code_request_id as "dingtalkCodeRequestId",a.dingtalk_auto_provision as "dingtalkAutoProvision",
          a.execution_exception_json::text as "executionExceptionJson",a.authorization_json::text as "authorizationJson",a.execution_resolution_json::text as "executionResolutionJson",a.updated_at as "updatedAt",
          a.version_no as version,a.last_error as "lastError",a.created_at as "createdAt",a.submission_key as "submissionKey",
          %s as "businessStatus"
        from plm_mold_application a
        """.formatted(MoldApplicationBusinessStatus.SQL);
    public Map<String,Object> row(long id,boolean lock){var rows=jdbc.queryForList(SELECT+" where a.application_id=? and a.deleted_flag=0"+(lock?" for update":""),id);if(rows.size()!=1)throw invalid("开模申请不存在");return view(rows.get(0));}
    public Map<String,Object> view(Map<String,Object> row){row.put("form",node(row.remove("formJson")));for(String key:List.of("sourceSnapshot","authorization","executionResolution","executionException")){Object raw=row.remove(key+"Json");row.put(key,raw==null?null:node(raw));}row.put("progressStatus",row.get("businessStatus"));var links=new LinkedHashMap<String,Object>();for(String key:List.of("applicationId","projectId","itemId","moldSetId","phoneModelId"))links.put(key,row.get(key));row.put("applicationLinks",links);return row;}
    public JsonNode schema(String code){var rows=jdbc.queryForList("select schema_snapshot::text snapshot from plm_mold_application_schema where process_code=?",code);return rows.isEmpty()?json.createObjectNode():node(rows.get(0).get("snapshot"));}
    public void saveSchema(String code,JsonNode schema){jdbc.update("insert into plm_mold_application_schema(process_code,schema_version,schema_snapshot) values(?,?,?::jsonb) on conflict(process_code) do update set schema_version=excluded.schema_version,schema_snapshot=excluded.schema_snapshot,fetched_at=now()",code,schema.path("gmtModified").asText(),json(schema));}
    @Transactional
    public long ingest(String code,String id,JsonNode detail,JsonNode schema,JsonNode user,JsonNode department) {
        return ingest(code, id, detail, schema, user, department, Map.of());
    }

    @Transactional
    public long ingest(String code, String id, JsonNode detail, JsonNode schema, JsonNode user, JsonNode department,
                       Map<JsonNode, String> operationNames) {
        var matches=jdbc.queryForList(SELECT+" where a.process_code=? and a.external_instance_id=? for update",code,id);
        var existing=matches.isEmpty()?Map.<String,Object>of():view(matches.get(0));
        String state=detail.path("status").asText();var evidence=approvalEvidence(detail);boolean approved=evidence.granted();
        if(Set.of("TERMINATED","COMPLETED").contains(Objects.toString(existing.get("remoteStatus"),""))&&"RUNNING".equals(state))return ((Number)existing.get("applicationId")).longValue();
        JsonNode formSchema=schema;
        if("plm".equals(existing.get("sourceSystem"))) {
            approved=evidence.taskAuthorized();
            var submittedSchema=node(jdbc.queryForObject("select schema_snapshot::text from plm_mold_application where application_id=?",String.class,existing.get("applicationId")));
            if(submittedSchema.path("schemaContent").path("items").isArray())formSchema=submittedSchema;
        }
        var form=normalize(detail,formSchema,json);
        // PLM reads archived photos through its usual file authorization; keep approval links out of form responses.
        for (String key : List.of("keyPhotos", "samplePhotos")) {
            if (Objects.toString(form.get(key), "").replace("\\/", "/").contains(MoldApplicationController.APPROVAL_PHOTO_PATH + "/")) {
                form.remove(key);
            }
        }
        String formCodes=text(form.get("generatedCodes"));
        boolean submittedResearch=expectsSubmittedResearchReservation(existing);
        String researchCodes=submittedResearch?submittedResearchMoldCodes(existing):null;
        String generatedCodes=formCodes;
        if(submittedResearch) {
            generatedCodes=researchCodes==null?text(existing.get("generatedCodes")):researchCodes;
            if(existing.get("moldSetId")!=null&&existing.get("executionResolution") instanceof JsonNode resolution
                &&resolution.path("researchCoding").path("m").path("codes").isArray()
                &&hasValidCodes(text(existing.get("generatedCodes"))))generatedCodes=text(existing.get("generatedCodes"));
            if(generatedCodes==null)form.remove("generatedCodes");
            else form.put("generatedCodes",generatedCodes);
        }else if(!existing.isEmpty())generatedCodes=registeredDingTalkCodes(
            ((Number)existing.get("applicationId")).longValue(),id,text(existing.get("dingtalkCodeRequestId")),formCodes);
        String name=text(user.path("name"));if(name==null)name=detail.path("title").asText().split("提交的")[0];
        Long appId=jdbc.queryForObject("""
            insert into plm_mold_application(source_system,process_code,external_instance_id,approval_no,title,model,tipo,generated_codes,
              form_data,remote_status,remote_result,status,approval_granted,schema_version,schema_snapshot,raw_snapshot,
              originator_user_id,originator_name,department_id,department_name,source_created_at,source_finished_at,last_synced_at,created_by,updated_by)
            values('dingtalk',?,?,?,?,?,?,?,?::jsonb,?,?,?, ?,?,?::jsonb,?::jsonb,?,?,?,?,?,?,now(),'dingtalk-sync','dingtalk-sync')
            on conflict(process_code,external_instance_id) where external_instance_id is not null do update set
              approval_no=excluded.approval_no,title=excluded.title,model=excluded.model,tipo=excluded.tipo,generated_codes=case when plm_mold_application.source_snapshot_json->'researchSubmission'->>'mode'='research' and plm_mold_application.mold_set_id is not null and plm_mold_application.execution_resolution_json->'researchCoding'->'m'->'codes' is not null then plm_mold_application.generated_codes else excluded.generated_codes end,
              form_data=excluded.form_data,remote_status=excluded.remote_status,remote_result=excluded.remote_result,
              status=case when plm_mold_application.status='converted' then 'converted' else excluded.status end,
              approval_granted=excluded.approval_granted,raw_snapshot=excluded.raw_snapshot,originator_user_id=excluded.originator_user_id,
              originator_name=excluded.originator_name,department_id=excluded.department_id,department_name=coalesce(excluded.department_name,plm_mold_application.department_name),
              source_created_at=excluded.source_created_at,source_finished_at=excluded.source_finished_at,last_synced_at=now(),
              last_error=null,updated_at=now(),version_no=plm_mold_application.version_no+1
            returning application_id
            """,Long.class,code,id,text(detail.path("business_id")),text(detail.path("title")),form.get("model"),form.get("tipo"),generatedCodes,json(form),
            state,text(detail.path("result")),state.equals("TERMINATED")?"terminated":state.equals("COMPLETED")?"completed":"submitted",approved,
            schema.path("gmtModified").asText(),json(schema),json(detail),text(detail.path("originator_userid")),name,detail.path("originator_dept_id").isNumber()?detail.path("originator_dept_id").asLong():null,
            text(department.path("name")),date(text(detail.path("create_time"))),date(text(detail.path("finish_time"))));
        var proof=evidence.authorization();if(proof!=null)jdbc.update("update plm_mold_application set authorization_json=case when authorization_json is null or (coalesce(authorization_json->>'evidenceSource','')<>'task' and ?='task') then ?::jsonb else authorization_json end where application_id=?",proof.get("evidenceSource"),json(proof),appId);
        var exception=evidence.exception();jdbc.update("update plm_mold_application set execution_exception_json=?::jsonb where application_id=?",exception==null?null:json(exception),appId);
        if(exception!=null)jdbc.update("update plm_mold_application set execution_status='paused' where application_id=? and mold_set_id is not null and execution_status<>'terminated' and coalesce(execution_resolution_json->>'approvalState','')<>?",appId,exception.get("key"));
        if(researchCodes!=null)recordResearchMoldCodeConflict(appId,existing,researchCodes,formCodes);
        linkDingTalkReservation(appId,id,form);
        for(String key:List.of("operation_records","tasks"))for(var record:detail.path(key)) {
            String sourceKey=MoldApplicationMedia.hash((key+":"+record.toString()).getBytes(StandardCharsets.UTF_8));
            // Task updates replace the earlier task snapshot; operations remain an append-only history.
            if(key.equals("tasks"))sourceKey=MoldApplicationMedia.hash(("task:"+record.path("taskid").asText()).getBytes(StandardCharsets.UTF_8));
            JsonNode payload = record;
            String nodeName = operationNames.get(record);
            if (nodeName != null && record instanceof ObjectNode operation) {
                payload = operation.deepCopy().put("node_name", nodeName);
            }
            jdbc.update("""
                insert into plm_mold_application_activity(application_id,source_key,activity_type,occurred_at,actor_id,task_id,payload)
                values(?,?,?,?,?,?,?::jsonb) on conflict(application_id,source_key) do update set
                  payload=case when excluded.payload->>'node_name' is null and plm_mold_application_activity.payload->>'node_name' is not null
                    then excluded.payload || jsonb_build_object('node_name',plm_mold_application_activity.payload->'node_name')
                    else excluded.payload end,
                  occurred_at=excluded.occurred_at,task_id=excluded.task_id,
                  actor_name=case when plm_mold_application_activity.actor_id is distinct from excluded.actor_id then null else plm_mold_application_activity.actor_name end,
                  actor_id=excluded.actor_id
                """,appId,sourceKey,key.equals("tasks")?"task":record.path("operation_type").asText(),date(text(record.path(key.equals("tasks")?"finish_time":"date"))),text(record.path("userid")),text(record.path("taskid")),json(payload));
        }
        // A verified historical code is an authoritative alias, not a fuzzy brand-name guess.
        // Conflicting aliases are retained so reservation can require manual resolution.
        String model=text(form.get("model"));
        // A research form may describe several phones while its mold parts use one reserved basis.
        if(!submittedResearch&&model!=null&&model.length()<=255&&hasValidCodes(formCodes)) {
            var phoneCodes=codes(formCodes).stream().map(ProductBusinessCodeGenerator::moldPhoneCode).distinct().toList();
            if(phoneCodes.size()==1) {
                String phone=phoneCodes.get(0);
                jdbc.update("insert into plm_mold_model_alias(source_database,source_id,phone_code,normalized_name,source_name,payload) values('dingtalk-formal',?,?,?,?,?::jsonb) on conflict(source_database,source_id) do update set phone_code=excluded.phone_code,normalized_name=excluded.normalized_name,source_name=excluded.source_name,payload=excluded.payload",id,phone,model.trim().replaceAll("\\s+"," ").toLowerCase(Locale.ROOT),model,json(form));
                jdbc.update("update plm_mold_code_sequence set last_value=greatest(last_value,?) where sequence_key='phone_model'",Integer.parseInt(phone));
            }
        }
        return appId;
    }
    String submittedResearchMoldCodes(Map<String,Object> application) {
        if(!expectsSubmittedResearchReservation(application))return null;
        var source=(JsonNode)application.get("sourceSnapshot");
        var submission=source.path("researchSubmission");
        String submitted=text(submission.path("generatedCodes"));
        if(submission.has("generatedCodes"))return hasValidCodes(submitted)?submitted:null;

        // Earlier V2 submissions could already have a confirmed draft reservation but no code snapshot.
        var draftReservation=activeResearchDraftReservation(application);
        if(draftReservation.isEmpty())return null;
        String reserved=text(node(draftReservation.get("response")).path("generatedCodes"));
        return hasValidCodes(reserved)&&activeReservationCodeSet(draftReservation.get("request_id").toString(),new TreeSet<>(codes(reserved)))?reserved:null;
    }

    Map<String,Object> activeResearchDraftReservation(Map<String,Object> application) {
        String intent=text(application.get("executionIntent"));
        long applicationId=((Number)application.get("applicationId")).longValue();
        var candidates=jdbc.queryForList("""
            select request_id,response::text as response
              from plm_mold_code_reservation
             where application_id=? and reservation_state='active' and request_id ~ ?
               and response->>'codeRuleVersion'='2' and response->>'reservationKind'=? and response->>'productLineId'=?
            """,applicationId,"^application:"+applicationId+":[0-9]+$",intent,application.get("productLineId").toString());
        return candidates.size()==1?candidates.get(0):Map.of();
    }

    static boolean expectsSubmittedResearchReservation(Map<String,Object> application) {
        if(!"plm".equals(application.get("sourceSystem"))||!MoldApplicationService.researchSubmission(application))return false;
        var plan=MoldEngineeringPlan.original(application);
        return MoldEngineeringPlan.present(plan)&&plan.path("codeRuleVersion").asInt()==2
            &&Set.of("new","new_set").contains(plan.path("handling").asText());
    }

    static boolean hasResearchMoldCodeConflict(Map<String,Object> application) {
        return application.get("executionResolution") instanceof JsonNode resolution&&resolution.path(RESEARCH_CODE_CONFLICT).isObject();
    }

    private void recordResearchMoldCodeConflict(long applicationId,Map<String,Object> existing,String reserved,String incoming) {
        if(!hasValidCodes(incoming)) {
            if(hasResearchMoldCodeConflict(existing))jdbc.update("update plm_mold_application set last_error=? where application_id=?",RESEARCH_CODE_CONFLICT_MESSAGE,applicationId);
            return;
        }
        if(!new TreeSet<>(codes(reserved)).equals(new TreeSet<>(codes(incoming)))) {
            var conflict=Map.of(RESEARCH_CODE_CONFLICT,Map.of("plmCodes",reserved,"dingtalkCodes",incoming));
            jdbc.update("update plm_mold_application set execution_resolution_json=coalesce(execution_resolution_json,'{}'::jsonb)||?::jsonb,last_error=? where application_id=?",
                json(conflict),RESEARCH_CODE_CONFLICT_MESSAGE,applicationId);
        }else if(hasResearchMoldCodeConflict(existing)) {
            jdbc.update("""
                update plm_mold_application set execution_resolution_json=execution_resolution_json-?,
                  provisioning_error=nullif(provisioning_error,?) where application_id=?
                """,RESEARCH_CODE_CONFLICT,RESEARCH_CODE_CONFLICT_MESSAGE,applicationId);
        }
    }

    /** Preserve a manually registered code set only when its reservation is linked to this exact application and DingTalk instance. */
    private String registeredDingTalkCodes(long applicationId,String approvalInstanceId,String linkedRequestId,String formCodes) {
        var reservations=jdbc.queryForList("""
            select request_id,response::text as response
              from plm_mold_code_reservation
             where application_id=?
               and (request_id=? or request_id=?||':mold' or response->>'requestId'=? or request_id=?)
             order by created_at desc,request_id desc
             for update
            """,applicationId,approvalInstanceId,approvalInstanceId,approvalInstanceId,linkedRequestId);
        if(reservations.isEmpty())return formCodes;
        if(linkedRequestId!=null)reservations.removeIf(reservation->!linkedRequestId.equals(text(reservation.get("request_id"))));
        if(reservations.size()!=1)throw invalid("钉钉审批关联了多个或不匹配的 PLM 编码预留，已阻止覆盖");
        var reservation=reservations.get(0);JsonNode response=node(reservation.get("response"));
        String requestId=text(reservation.get("request_id"));String responseRequestId=text(response.path("requestId"));
        if(responseRequestId!=null&&!approvalInstanceId.equals(responseRequestId)&&!requestId.equals(responseRequestId))throw invalid("PLM 编码预留的审批实例号不匹配，已阻止覆盖");
        String reservedCodes=text(response.path("generatedCodes"));
        if(!validDingTalkReservation(response)||!hasValidCodes(reservedCodes))throw invalid("已关联的 PLM 编码预留无效，已阻止覆盖");
        if(hasValidCodes(formCodes)&&!new TreeSet<>(codes(formCodes)).equals(new TreeSet<>(codes(reservedCodes))))throw invalid("钉钉表单模具编码与 PLM 已关联预留冲突，已阻止覆盖");
        return reservedCodes;
    }
    /** Link only the exact PLM reservation used to generate the code written to DingTalk. */
    private void linkDingTalkReservation(long applicationId,String approvalInstanceId,Map<String,Object> form) {
        var application=jdbc.queryForMap("select source_system,generated_codes,dingtalk_code_request_id,execution_resolution_json::text as execution_resolution from plm_mold_application where application_id=?",applicationId);
        if(!"dingtalk".equals(application.get("source_system")))return;
        String generated=text(form.get("generatedCodes"));if(!hasValidCodes(generated))generated=text(application.get("generated_codes"));if(!hasValidCodes(generated))return;
        var formCodes=new TreeSet<>(codes(generated));
        String linkedRequestId=text(application.get("dingtalk_code_request_id"));
        var direct=jdbc.queryForList("""
            select request_id,response::text as response,application_id
              from plm_mold_code_reservation r
             where r.reservation_state='active'
               and (r.request_id=? or r.response->>'requestId'=? or r.request_id=?||':mold')
             order by r.created_at desc,r.request_id desc
             for update of r
            """,approvalInstanceId,approvalInstanceId,approvalInstanceId);
        if(linkedRequestId!=null)direct.removeIf(row->!linkedRequestId.equals(text(row.get("request_id"))));
        List<Map<String,Object>> candidates;
        if(!direct.isEmpty()) {
            candidates=matchingReservations(direct,applicationId,formCodes,linkedRequestId);
        } else {
            var fallback=unlinkedReservationsForCodes(applicationId,formCodes,linkedRequestId);
            candidates=matchingReservations(fallback,applicationId,formCodes,linkedRequestId);
        }
        if(candidates.size()!=1) {
            String reason=candidates.isEmpty()
                ?"钉钉审批的模具编码未找到唯一有效的 PLM 预留，请人工核对"
                :"钉钉审批的模具编码匹配到多条 PLM 预留，请人工核对";
            jdbc.update("update plm_mold_application set last_error=? where application_id=?",reason+"："+String.join(" / ",formCodes),applicationId);
            return;
        }
        associateDingTalkReservation(applicationId,candidates.get(0),formCodes,application);
    }

    private List<Map<String,Object>> unlinkedReservationsForCodes(long applicationId,Set<String> formCodes,
                                                                  String linkedRequestId) {
        if(formCodes.isEmpty())return List.of();
        String placeholders=String.join(",",Collections.nCopies(formCodes.size(),"?"));
        var args=new ArrayList<Object>();
        String associationFilter;
        if(linkedRequestId==null)associationFilter="r.application_id is null";
        else {
            associationFilter="(r.application_id is null or (r.application_id=? and r.request_id=?))";
            args.add(applicationId);args.add(linkedRequestId);
        }
        args.addAll(formCodes);
        return jdbc.queryForList("""
            select r.request_id,r.response::text as response,r.application_id
              from plm_mold_code_reservation r
             where r.reservation_state='active'
               and %s
               and exists(select 1 from plm_mold_code_reservation_code c
                            where c.request_id=r.request_id and c.state='active'
                              and upper(btrim(c.code_value)) in (%s))
            """.formatted(associationFilter,placeholders)+" order by r.created_at desc,r.request_id desc for update of r",
            args.toArray());
    }

    private List<Map<String,Object>> matchingReservations(List<Map<String,Object>> rows,long applicationId,
                                                           Set<String> formCodes,String linkedRequestId) {
        var matches=new ArrayList<Map<String,Object>>();
        for(var row:rows) {
            Object linked=row.get("application_id");
            if(linked!=null&&((Number)linked).longValue()!=applicationId)continue;
            String requestId=text(row.get("request_id"));
            if(linkedRequestId!=null&&!linkedRequestId.equals(requestId))continue;
            JsonNode response=node(row.get("response"));
            String reserved=text(response.path("generatedCodes"));
            if(!validDingTalkReservation(response)||!hasValidCodes(reserved)
                ||!formCodes.equals(new TreeSet<>(codes(reserved)))
                ||!activeReservationCodeSet(requestId,formCodes))continue;
            matches.add(row);
        }
        return matches;
    }

    private boolean activeReservationCodeSet(String requestId,Set<String> expectedCodes) {
        var rows=jdbc.queryForList("""
            select upper(btrim(code_value)) as code_value,state
              from plm_mold_code_reservation_code where request_id=? order by code_value
            """,requestId);
        if(rows.size()!=expectedCodes.size())return false;
        var actual=new TreeSet<String>();
        for(var row:rows) {
            if(!"active".equals(row.get("state")))return false;
            actual.add(text(row.get("code_value")));
        }
        return actual.equals(expectedCodes);
    }

    private void associateDingTalkReservation(long applicationId,Map<String,Object> reservation,
                                               Set<String> formCodes,Map<String,Object> application) {
        JsonNode response=node(reservation.get("response"));
        String resolution=response.path("resolutionStatus").asText();
        String requestId=text(reservation.get("request_id"));
        Long productLine=response.path("productLineId").canConvertToLong()?response.path("productLineId").longValue():null;
        Long phoneModel=response.path("phoneModelId").canConvertToLong()?response.path("phoneModelId").longValue():null;
        String phoneCode=text(response.path("phoneModelCode"));Long phoneCodeItem=null;
        if(phoneCode!=null){var codeItems=jdbc.queryForList("select code_item_id from plm_code_item where code_type='phone_model' and code_value=? and deleted_flag=0",phoneCode);if(codeItems.size()==1)phoneCodeItem=((Number)codeItems.get(0).get("code_item_id")).longValue();}
        boolean currentCodes=formCodes.stream().allMatch(code->code.length()==10&&Set.of('D','J','H').contains(code.charAt(5)));
        JsonNode executionResolution=node(application.get("execution_resolution"));
        JsonNode codeRegistration=executionResolution.path("dingtalkCodeRegistration");
        boolean manualRegistration=codeRegistration.path("manualCodeRegistration").asBoolean(false);
        boolean newReservation="new".equals(resolution)||(resolution.isBlank()&&!response.path("reuseExisting").asBoolean(false)&&!response.path("compatibility").isObject()&&!response.path("newSetMaster").isObject());
        boolean automatic=newReservation&&currentCodes&&productLine!=null&&phoneModel!=null&&phoneCodeItem!=null;
        if(manualRegistration)automatic=codeRegistration.path("automaticProvisioningEnabled").asBoolean(false)&&automatic;
        int linked=jdbc.update("update plm_mold_code_reservation set application_id=? where request_id=? and (application_id is null or application_id=?) and reservation_state='active'",applicationId,requestId,applicationId);
        if(linked!=1) {
            jdbc.update("update plm_mold_application set last_error=? where application_id=?",
                "PLM 模具预留关联状态已变化，请人工核对："+String.join(" / ",formCodes),applicationId);
            return;
        }
        jdbc.update("""
            update plm_mold_application
               set dingtalk_code_request_id=coalesce(dingtalk_code_request_id,?),
                   dingtalk_auto_provision=case when ? then ? else dingtalk_auto_provision or ? end,
                   product_line_id=coalesce(product_line_id,?),phone_model_id=coalesce(phone_model_id,?),
                   phone_code_item_id=coalesce(phone_code_item_id,?),execution_intent=case when ? then 'new' else execution_intent end,
                   provisioning_status=case when ? then case when ? then 'pending' else 'blocked' end
                                           when ? and approval_granted then 'pending' else provisioning_status end,
                   provisioning_error=case when ? then case when ? then null else ? end else provisioning_error end,
                   last_error=null,version_no=version_no+1,updated_at=now()
             where application_id=? and (dingtalk_code_request_id is null or dingtalk_code_request_id=?)
            """,requestId,manualRegistration,automatic,automatic,productLine,phoneModel,phoneCodeItem,automatic,
                manualRegistration,automatic,automatic,manualRegistration,automatic,
                text(codeRegistration.path("automaticProvisioningBlockedReason")),applicationId,requestId);
    }
    private static boolean validDingTalkReservation(JsonNode response) {
        String resolution=response.path("resolutionStatus").asText();
        if(Set.of("new","reuse").contains(resolution))return true;
        return resolution.isBlank()&&response.path("productLineId").canConvertToLong()
            &&response.path("phoneModelCode").isTextual()&&hasValidCodes(text(response.path("generatedCodes")));
    }
    public List<Map<String,Object>> activities(long id){return jdbc.queryForList("select activity_id as \"activityId\",activity_type as type,occurred_at as \"occurredAt\",actor_id as \"actorId\",actor_name as \"actorName\",task_id as \"taskId\",payload::text as \"payloadJson\" from plm_mold_application_activity where application_id=? order by occurred_at nulls last,activity_id",id).stream().peek(r->r.put("payload",node(r.remove("payloadJson")))).toList();}
}
