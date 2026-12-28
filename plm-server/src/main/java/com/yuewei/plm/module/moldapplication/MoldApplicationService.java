package com.yuewei.plm.module.moldapplication;

import com.yuewei.plm.module.project.ProjectRegistration;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.core.type.TypeReference;
import com.yuewei.plm.common.exception.BusinessException;
import com.yuewei.plm.common.security.CurrentUser;
import com.yuewei.plm.common.security.CurrentUserContext;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import com.yuewei.plm.common.vo.PageVO;
import com.yuewei.plm.module.pilot.PilotAccessService;
import com.yuewei.plm.module.operationlog.service.*;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.stream.Collectors;
import java.util.concurrent.atomic.AtomicBoolean;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.*;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;
import static com.yuewei.plm.module.moldapplication.MoldApplicationForms.*;
import static com.yuewei.plm.common.util.ManufacturingHole.holeLabel;

@Service @RequiredArgsConstructor @Slf4j
public class MoldApplicationService implements ApplicationRunner {
    @Autowired private com.yuewei.plm.module.product.identity.ProductCodeReservationService identities;
    @Autowired(required=false) private com.yuewei.plm.module.product.identity.ProductSpecificCodeRegistryService productCodeRegistry;
    private final MoldApplicationRepository repo;private final MoldApplicationProperties props;
    private final MoldDingTalkClient client;private final MoldApplicationMedia media;private final MoldApplicationCodes codes;
    private final PilotAccessService access;private final ObjectMapper json;private final PlatformTransactionManager transactions;
    private final OperationLogService logs;private final MoldApplicationDingTalkFiles dingFiles;
    private final MoldApplicationBackupImport backupImport;
    private final AtomicBoolean syncing=new AtomicBoolean();
    private static final Set<String> TERMINAL_STATUSES=Set.of("rejected","withdrawn","terminated");
    private static final String VALID_CODES="a.generated_codes~*'^[[:space:]]*"+com.yuewei.plm.common.util.ProductBusinessCodeGenerator.COMPLETE_MOLD_CODE_REGEX+"([[:space:]/，,、;；]+"+com.yuewei.plm.common.util.ProductBusinessCodeGenerator.COMPLETE_MOLD_CODE_REGEX+")*[[:space:]]*$'";
    private static final String KEYWORD_SQL="""
        and (concat_ws(' ',a.model,a.tipo,a.approval_no,a.generated_codes,a.originator_name) ilike ?
          or exists(select 1 from plm_phone_model_member phone
            join plm_phone_brand brand on brand.id=phone.brand_id
            left join plm_code_item code on code.code_item_id=phone.code_item_id and code.deleted_flag=0
            where phone.id=a.phone_model_id
              and concat_ws(' ',brand.name,phone.model_name,code.code_value,
                array_to_string(brand.aliases,' '),array_to_string(phone.aliases,' ')) ilike ?))
        """;
    private static String keywordClause(String keyword,List<Object> args){
        if(text(keyword)==null)return "";String pattern="%"+keyword.replace("\\","\\\\").replace("%","\\%").replace("_","\\_")+"%";args.add(pattern);args.add(pattern);return " "+KEYWORD_SQL;
    }
    @Autowired @Lazy private MoldApplicationConversion conversion;
    @Autowired private com.yuewei.plm.module.product.service.ResearchProductCodingService productCoding;
    @Autowired @Lazy private com.yuewei.plm.module.project.development.ProductDevelopmentService productDevelopment;
    @Autowired @Lazy private com.yuewei.plm.module.marketwatch.MarketWatchWorkflowService marketWorkflow;
    @Autowired private com.yuewei.plm.module.manufacturing.ManufacturingIdentityService manufacturing;
    @Autowired private com.yuewei.plm.module.moldsharing.MoldShareMappingService moldSharing;
    @Autowired private DingTalkPhoneModelCombinationService phoneCombinations;
    @Autowired private com.yuewei.plm.module.integration.crm.moldschedule.service.MoldScheduleCrmSyncService crmScheduleSync;
    public void setConversion(MoldApplicationConversion value){conversion=value;}
    public record Draft(JsonNode form,Long productLineId,Long phoneCodeItemId,Long version,Long phoneModelId,String executionIntent,Long targetItemId,Long targetMoldSetId,Long targetProjectId,String executionReason,String draftRequestId,Boolean newApplication,JsonNode engineeringPlan) {
        public Draft(JsonNode form,Long productLineId,Long phoneCodeItemId,Long version,Long phoneModelId,String executionIntent,Long targetItemId,Long targetMoldSetId,Long targetProjectId,String executionReason,String draftRequestId,Boolean newApplication){this(form,productLineId,phoneCodeItemId,version,phoneModelId,executionIntent,targetItemId,targetMoldSetId,targetProjectId,executionReason,draftRequestId,newApplication,null);}
        public Draft(JsonNode form,Long productLineId,Long phoneCodeItemId,Long version){this(form,productLineId,phoneCodeItemId,version,null,null,null,null,null,null,null,false);}
        public Draft(JsonNode form,Long productLineId,Long phoneCodeItemId,Long version,Long phoneModelId,String executionIntent,Long targetItemId,Long targetMoldSetId,Long targetProjectId){this(form,productLineId,phoneCodeItemId,version,phoneModelId,executionIntent,targetItemId,targetMoldSetId,targetProjectId,null,null,false);}
    }
    public record SourceDraft(Long phoneModelId,String sourceModelKey,String sourceKind,Long sourceId,Long productLineId,String executionIntent,Long targetItemId,Long targetMoldSetId,Long targetProjectId,String executionReason,String requestId,Boolean newApplication) {
        public SourceDraft(Long phoneModelId,String sourceModelKey,String sourceKind,Long sourceId,Long productLineId,String executionIntent,Long targetItemId,Long targetMoldSetId,Long targetProjectId){this(phoneModelId,sourceModelKey,sourceKind,sourceId,productLineId,executionIntent,targetItemId,targetMoldSetId,targetProjectId,null,null,false);}
    }
    public record ResearchDraft(long projectId,Long phoneModelId,String requestId,Long version,Draft draft) {
        public ResearchDraft(long projectId,Long phoneModelId,String requestId,Long version){this(projectId,phoneModelId,requestId,version,null);}
    }
    public record PhoneCombinationRegistration(String combinationName,List<Long> phoneModelIds,
                                               Long moldCodeBasePhoneModelId,String registrationBasis) {}
    private record CodePreview(Draft draft,JsonNode plan,Map<String,Object> config,
                               Map<String,Object> response,String fingerprint,Long researchProjectId,
                               Long researchVersion) {}
    public record ResearchCoding(long version,List<String> materialCodes,String operationCode,JsonNode engineeringPlan,String reason) {
        public ResearchCoding(long version,List<String> materialCodes,String operationCode){this(version,materialCodes,operationCode,null,null);}
    }
    public record Resolution(long version,String action,String reason) {}
    public record TargetCorrection(long version,String executionIntent,Long targetItemId,Long targetProjectId,String reason) {}

    public record Submit(long version,Long departmentId,boolean confirmFormal) {}
    public boolean enabled(){return props.isEnabled();}

    /** Workbench-only local projection. Never fetches OA, provisions molds or exposes raw payloads. */
    public record WorkbenchRead(PageVO<Map<String,Object>> page,String state,Instant syncedAt) {}
    public WorkbenchRead workbenchRead(int page,int size,boolean exceptions){
        read();if(page<1||size<1||size>100)throw invalid("分页参数无效");
        var args=new ArrayList<Object>();String from;
        String scope=" a.deleted_flag=0 and ("+visible()+")";
        if(exceptions){
            from=" from plm_mold_application a where "+scope+" and (("+MoldApplicationBusinessStatus.SQL+") in ('rejected','withdrawn','terminated') or a.provisioning_status in ('failed','blocked') or a.execution_status='paused')";
        }else{
            var mapping=repo.jdbc().queryForList("select nullif(btrim(dingtalk_user_id),'') as id from plm_pilot_account where user_id=?",access.actorId());
            String uid=mapping.size()==1?Objects.toString(mapping.get(0).get("id"),null):null;
            if(uid==null||repo.jdbc().queryForObject("select count(*) from plm_pilot_account where btrim(dingtalk_user_id)=?",Long.class,uid)!=1L)
                return new WorkbenchRead(new PageVO<>(List.of(),page,size,0,0),"identity_unbound",null);
            // Select the latest snapshot before filtering RUNNING; historical running rows are not tasks.
            from="""
                 from plm_mold_application a join (
                   select distinct on (application_id,task_id) application_id,task_id,actor_id,payload,occurred_at
                   from plm_mold_application_activity
                   where activity_type='task' and nullif(btrim(task_id),'') is not null
                   order by application_id,task_id,occurred_at desc nulls last,activity_id desc
                 ) t on t.application_id=a.application_id where
                """+scope+" and t.actor_id=? and t.payload->>'task_status'='RUNNING' and a.remote_status='RUNNING' and a.external_instance_id is not null and a.status not in ('draft','submitting','submission_unknown','withdrawing','withdrawal_unknown','terminated') and ("+MoldApplicationBusinessStatus.SQL+") not in ('rejected','withdrawn','terminated')";
            args.add(uid);
        }
        long total=Objects.requireNonNull(repo.jdbc().queryForObject("select count(*)"+from,Long.class,args.toArray()));
        args.add(size);args.add((long)(page-1)*size);
        String key=exceptions?"'mold_application:exception:'||a.application_id":"'mold_application:'||a.application_id||':'||t.task_id";
        String select="select "+key+" as key,'mold_application' as source,'mold_application' as target,a.application_id::text as \"businessId\",a.application_id as \"applicationId\",a.approval_no as code,a.title,a.project_id as \"projectId\",a.product_line_id as \"productLineId\",a.approval_granted as \"approvalGranted\",("+MoldApplicationBusinessStatus.SQL+") as \"businessStatus\",a.last_synced_at::text as \"sourceUpdatedAt\",a.version_no::text as \"sourceVersion\",'查看原申请与钉钉流程' as \"nextAction\"";
        if(!exceptions)select+=",t.task_id as \"taskId\",t.actor_id as \"assigneeId\"";
        else select+=",case when a.provisioning_status in ('failed','blocked') then '模具开通失败或受阻，请查看原申请' when a.execution_status='paused' then '执行已暂停，请查看原申请' else '审批已拒绝、撤回或终止，请查看原申请' end as blocker";
        select+=",case when ("+MoldApplicationBusinessStatus.SQL+") in ('rejected','withdrawn','terminated') then ("+MoldApplicationBusinessStatus.SQL+") when a.remote_status='RUNNING' then 'awaiting_approval' when a.remote_status='COMPLETED' and lower(coalesce(a.remote_result,'')) in ('agree','approve') then 'completed' else 'approval_unknown' end as \"approvalFlowState\"";
        var rows=repo.jdbc().queryForList(select+from+" order by a.updated_at desc,a.application_id desc"+(!exceptions?",t.task_id":"")+" limit ? offset ?",args.toArray());
        // Do not replace a missing or old external snapshot time with the HTTP read time.
        var sync=repo.jdbc().queryForObject("select case when count(*) filter(where a.remote_status='RUNNING' and a.last_synced_at is null)>0 then null else coalesce(min(a.last_synced_at) filter(where a.remote_status='RUNNING'),max(a.last_synced_at)) end from plm_mold_application a where "+scope+" and a.external_instance_id is not null",java.sql.Timestamp.class);
        return new WorkbenchRead(new PageVO<>(rows,page,size,total,(total+size-1)/size),"ok",sync==null?null:sync.toInstant());
    }
    public boolean supportsProcess(String code){return props.supports(code);}
    private String storedProcess(Map<String,Object> row){return Objects.toString(row.get("processCode"),props.getProcessCode());}
    boolean usesResearchProcess(Map<String,Object> row){return props.getResearchProcessCode().equals(storedProcess(row));}
    private boolean trustedResearch(Map<String,Object> row){return "research".equals(submissionPolicy(row,json.createObjectNode()).mode());}
    private String effectiveProcess(Map<String,Object> row){return "draft".equals(row.get("status"))&&trustedResearch(row)?props.getResearchProcessCode():storedProcess(row);}
    private String processName(String code){return repo.schema(code).path("name").asText(code.equals(props.getResearchProcessCode())?"LEMOS-新产品开模 Fabricación de moldes":"LEMOS-开模申请 Fabricación de moldes");}
    private void describeFlow(Map<String,Object> row){
        String code=effectiveProcess(row);row.put("submissionProcessCode",code);row.put("processName",processName(code));
        row.put("dingtalkNewProductMoldFlow",isDingTalkNewProductMoldFlow(row));
        row.put("processMigrationRequired",!code.equals(storedProcess(row)));row.put("submissionControls",submissionControls(repo.schema(code),json));
        row.put("submissionPolicy",submissionPolicy(row,repo.schema(code)));
        var plan=MoldEngineeringPlan.from(row);if(MoldEngineeringPlan.present(plan)){row.put("engineeringPlan",plan);row.put("compatiblePhoneModelIds",MoldEngineeringPlan.phones(plan));}
    }
    private Map<String,Object> migrateResearchDraft(long id,HttpServletRequest request){
        var row=repo.row(id,true);
        if(!"draft".equals(row.get("status"))||row.get("instanceId")!=null||!editableDraft(row)||!trustedResearch(row))return row;
        var form=(com.fasterxml.jackson.databind.node.ObjectNode)((JsonNode)row.get("form")).deepCopy();
        boolean named=!form.has("productName");if(named)form.put("productName",((JsonNode)row.get("sourceSnapshot")).path("research").path("productName").asText());
        String before=storedProcess(row),after=props.getResearchProcessCode();var oldFiles=media.list(id);
        int changed=media.migrateResearchPhotos(id,access.actor().username());
        if(!before.equals(after)||named||changed>0){
            repo.jdbc().update("update plm_mold_application set process_code=?,form_data=?::jsonb,version_no=version_no+1,updated_at=now(),updated_by=? where application_id=?",after,repo.json(form),access.actor().username(),id);
            audit("MOLD_APPLICATION_PROCESS_CHANGED",id,Map.of("beforeProcess",before,"afterProcess",after,"beforeForm",row.get("form"),"afterForm",form,"beforeFiles",oldFiles,"afterFiles",media.list(id)),request,access.actor());
        }
        return repo.row(id,false);
    }
    void feature(){if(!props.isEnabled())throw new BusinessException(40401,"开模申请暂未启用");}
    void read(){feature();access.requirePermission("collaboration:view");}
    void createPermission(){read();if(access.isExternal())throw new BusinessException(40103,"国内账号才可发起开模申请");access.requirePermission("mold-application:create");}
    public void convertPermission(){read();access.requirePermission("mold-application:convert");if(!access.fieldGroups().contains("engineering"))throw new BusinessException(40103,"仅工程职责组和管理员可转入项目");}
    private void integrationWrite(){read();access.requirePermission("integration:write");}
    private TransactionTemplate tx(){return new TransactionTemplate(transactions);}
    String visible(){var a=access.access();String original=a.allObjects()?"true":"(a.applicant_id="+a.actor().userId()+" or (a.item_id is not null and "+access.visibleSqlClause("item","a.item_id")+"))";
        String research=access.hasPermission("project:view")?"exists(select 1 from plm_product rp where rp.product_id=(a.source_snapshot_json->'research'->>'projectId')::bigint and rp.deleted_flag=0 and "+access.visibleSqlClause("product","rp.product_id")+")":"false";
        return "("+original+") and (a.source_snapshot_json->'research' is null or "+research+")"; }
    public Map<String,Object> require(long id,boolean lock){read();if(repo.jdbc().queryForObject("select count(*) from plm_mold_application a where application_id=? and deleted_flag=0 and "+visible(),Integer.class,id)==0)throw new BusinessException(40103,"申请不存在或未获授权");return repo.row(id,lock);}
    private void ownDraft(Map<String,Object> row){if(!"draft".equals(row.get("status")))throw invalid("已提交申请只读，请撤回后修订");if(!ownsDraft(row))throw new BusinessException(40103,"只能编辑本人申请");if(!editableDraft(row))throw new BusinessException(40103,"新品项目只读或来源资料未获授权，请回原项目由工程人员核对，不能覆盖受限草稿");}
    private boolean editableDraft(Map<String,Object> row){
        if(!"draft".equals(row.get("status"))||!ownsDraft(row))return false;
        if(productDevelopment!=null&&!productDevelopment.canEditMoldApplicationProductScope((Long)row.get("productLineId")))return false;
        if(productDevelopment!=null&&row.get("sourceSnapshot") instanceof JsonNode snapshot&&snapshot.path("research").isObject()){
            var source=snapshot.path("research");if(!productDevelopment.canEditResearchMoldDraft(source.path("projectId").asLong()))return false;
            var view=productDevelopment.redactMoldApplicationSource(json.convertValue(source,new TypeReference<Map<String,Object>>(){}));
            return !Boolean.TRUE.equals(view.get("restricted"))&&!Boolean.TRUE.equals(view.get("suppliersRestricted"))&&!Boolean.TRUE.equals(view.get("referencesRestricted"));
        }return true;
    }
    void lockResearchProject(Map<String,Object> row){
        if(productDevelopment==null||row==null)return;
        if(row.get("sourceSnapshot") instanceof JsonNode source&&source.path("research").isObject())productDevelopment.lockResearchMoldDraft(source.path("research").path("projectId").asLong());
        else productDevelopment.assertMoldApplicationProductScope((Long)row.get("productLineId"));
    }
    private Map<String,Object> lockEditableDraft(long id){var original=require(id,false);lockPhones((Long)original.get("phoneModelId"));lockResearchProject(original);var row=require(id,true);ownDraft(row);return row;}
    private boolean deletableDraft(Map<String,Object> row){
        return "plm".equals(row.get("sourceSystem"))&&"draft".equals(row.get("status"))
            &&row.get("instanceId")==null&&row.get("approvalNo")==null&&row.get("remoteStatus")==null&&row.get("remoteResult")==null
            &&!Boolean.TRUE.equals(row.get("approvalGranted"))&&row.get("projectId")==null&&row.get("itemId")==null&&row.get("moldSetId")==null;
    }
    private boolean ownsDraft(Map<String,Object> row){return access.actor().allPermissions()||row.get("applicantId") instanceof Number owner&&owner.longValue()==access.actorId();}
    public Map<String,Object> deleteDraft(long id,long version,HttpServletRequest request){
        createPermission();var actor=access.actor();return tx().execute(tx->{
            var initial=require(id,false);lockPhones((Long)initial.get("phoneModelId"));lockResearchProject(initial);var row=require(id,true);ownDraft(row);
            if(!deletableDraft(row))throw invalid("只能删除尚未提交且未转入项目的本地草稿；审批和已建档记录须保留");
            if(((Number)row.get("version")).longValue()!=version)throw new BusinessException(40901,"草稿已被更新，请刷新核对后再删除");
            String application=Long.toString(id);
            boolean referenced=Boolean.TRUE.equals(repo.jdbc().queryForObject("select exists(select 1 from plm_product_development_state s join plm_product p on p.product_id=s.product_id and p.deleted_flag=0 where s.data @> jsonb_build_object('moldLinks',jsonb_build_array(jsonb_build_object('applicationId',?::bigint)))) or exists(select 1 from plm_product_development_round r join plm_product p on p.product_id=r.product_id and p.deleted_flag=0 where r.details_json->>'applicationId'=? or r.details_json->'moldApplication'->>'application_id'=?)",Boolean.class,id,application,application));
            if(referenced)throw invalid("草稿已被新品研发使用，请先在原项目中移除或更换申请关联；已确认的历史依据须保留");
            codes.releaseDraftReservations(id,actor.username(),"删除未提交草稿");
            repo.jdbc().update("update plm_mold_application set deleted_flag=1,version_no=version_no+1,updated_at=now(),updated_by=? where application_id=?",actor.username(),id);
            audit("MOLD_APPLICATION_DRAFT_DELETE",id,row,request,actor);
            return Map.of("applicationId",id,"deleted",true);
        });
    }
    void audit(String action,long id,Object data,HttpServletRequest request,CurrentUser actor){logs.logRequired(OperationLogCreateCommand.builder().action(action).businessType("MOLD_APPLICATION").businessId(String.valueOf(id)).detailJson(repo.json(data)).request(request).build(),actor);}
    public Map<String,Object> featureConfig(){access.requirePermission("collaboration:view");return Map.of("enabled",props.isEnabled());}
    public Map<String,Object> options(){return options(null,null);}
    public Map<String,Object> options(Long projectId,Long applicationId){
        read();if(projectId!=null&&applicationId!=null)throw invalid("请选择项目或申请中的一个上下文");
        String code=props.getProcessCode();
        if(applicationId!=null)code=effectiveProcess(require(applicationId,false));
        else if(projectId!=null){access.requirePermission("project:view");access.requireProduct(projectId);if(Boolean.TRUE.equals(repo.jdbc().queryForObject("select exists(select 1 from plm_product where product_id=? and deleted_flag=0 and product_type='product_line' and development_mode='launch_v1')",Boolean.class,projectId)))code=props.getResearchProcessCode();}
        var schema=repo.schema(code);
        if((projectId!=null||applicationId!=null)&&schema.isEmpty()){
            schema=client.schema(code);if(schema==null||schema.isEmpty())throw invalid("钉钉审批模板暂不可用，请稍后重试");repo.saveSchema(code,schema);
        }
        var a=access.actor();var result=new LinkedHashMap<String,Object>();result.put("controls",submissionControls(schema,json));
        var internalApprovalFlows=new LinkedHashMap<String,Boolean>();
        for(String sourceType:List.of("model","research")) internalApprovalFlows.put(sourceType,
            repo.jdbc().queryForObject("select exists(select 1 from plm_mold_approval_workflow where source_type=? and status='published' and default_flag and deleted_flag=0)",Boolean.class,sourceType));
        result.put("internalApprovalFlows",internalApprovalFlows);
        var configurations=codes.configs();var templateTipos=officialTipos(schema);result.put("configs",configurations);
        var productLines=repo.jdbc().queryForList("select p.product_id as \"productId\",p.product_name as \"productName\",p.product_specific_code as \"productSpecificCode\",p.sales_status as \"salesStatus\",p.product_name,p.sales_status,p.development_mode,p.product_type,p.product_specific_code,p.status,p.lock_status,p.current_step_no,case when (w.data->'revision'->>'stage')~'^[1-8]$' then (w.data->'revision'->>'stage')::integer else coalesce(p.current_step_no,1) end as \"researchStepNo\" from plm_product p left join plm_product_development_state w on w.product_id=p.product_id where p.deleted_flag=0 and p.product_type='product_line' and "+access.visibleSqlClause("product","p.product_id")+" order by p.product_name");
        var productIdentities=identities==null?Map.<Long,Map<String,Object>>of():identities.views(productLines.stream().map(p->((Number)p.get("productId")).longValue()).toList());
        for(var line:productLines){
            long productId=((Number)line.get("productId")).longValue();var identity=productIdentities.get(productId);
            line.put("canMaintainProductIdentity","launch_v1".equals(line.get("development_mode"))&&com.yuewei.plm.module.project.development.ResearchLaunchService.canMaintainProductIdentity(text(line.get("productSpecificCode")),text(line.get("status")),text(line.get("lock_status")),access));
            line.put("moldApplicationEligibility",com.yuewei.plm.module.productionmetadata.ProductSalesPolicy.moldApplicationEligibility(line));
            var policyProduct=new LinkedHashMap<>(line);
            if(identity!=null){
                line.put("productIdentity",identity);
                line.put("canMaintainProductIdentity",access.hasPermission("product:write")&&access.canMaintainEngineeringData()&&!Set.of("released","archived").contains(Objects.toString(line.get("status"),""))&&!Set.of("frozen","abandoned").contains(Objects.toString(line.get("lock_status"),""))&&!"confirmed".equals(identity.get("state")));
                if(Set.of("proposed","confirmed").contains(identity.get("state")))policyProduct.put("product_specific_code",identity.get("specificCode"));
            }
            line.put("submissionPolicy",MoldApplicationSubmissionPolicy.of(productId,policyProduct,true,null,null,null,null,templateTipos,configurations));
            for(String key:List.of("product_name","sales_status","development_mode","product_type","product_specific_code","status","lock_status","current_step_no"))line.remove(key);
        }
        result.put("productLines",productLines);
        result.put("canCreate",!access.isExternal()&&access.hasPermission("mold-application:create"));
        result.put("canConvert",access.hasPermission("mold-application:convert")&&access.fieldGroups().contains("engineering"));
        boolean integrationWriter=access.hasPermission("integration:write");
        boolean globalIntegration=integrationWriter&&access.canUseUnscoped("collaboration:view");
        result.put("canConfigure",globalIntegration);
        result.put("canSync",integrationWriter&&props.isReadSyncEnabled());
        result.put("canSyncAll",globalIntegration&&props.isReadSyncEnabled());
        result.put("administrator",a.allPermissions());result.put("writeEnabled",props.isWriteEnabled());result.put("centralCodeEnabled",props.isCentralCodeEnabled());
        boolean allowed=props.isWriteEnabled()&&props.getAllowedSubmitters().contains(a.userId());
        String reason=!props.isWriteEnabled()?"钉钉写入开关关闭":!allowed?"此账号不在允许发起白名单中":null;
        var mapping=repo.jdbc().queryForList("select dingtalk_user_id from plm_pilot_account where user_id=?",a.userId());
        String uid=mapping.size()==1?text(mapping.get(0).get("dingtalk_user_id")):null;
        var departments=new ArrayList<Map<String,Object>>();String name=a.displayName();
        if(allowed&&uid==null){allowed=false;reason="请管理员先绑定真实钉钉身份";}
        if(allowed)try{var person=client.user(uid);name=Objects.requireNonNullElse(text(person.path("name")),name);for(var d:person.path("dept_id_list")){String departmentName=null;try{departmentName=text(client.department(d.asLong()).path("name"));}catch(Exception ignored){}departments.add(Map.of("id",d.asLong(),"name",Objects.requireNonNullElse(departmentName,"部门 "+d.asLong())));}if(departments.isEmpty()){allowed=false;reason="钉钉发起人没有可用部门，请管理员核对";}}catch(Exception e){allowed=false;reason="钉钉身份或通讯录权限暂不可用，请管理员核对";}
        var submitter=new LinkedHashMap<String,Object>();submitter.put("name",name);submitter.put("dingtalkUserId",uid);submitter.put("departments",departments);
        result.put("canSubmit",allowed);result.put("submitter",submitter);result.put("submissionBlockReason",reason);
        result.put("executionApprover",Map.of("name","周汉琴 / Tiffany","userId",EXECUTION_APPROVER_USER_ID));result.put("processCode",code);result.put("processName",processName(code));result.put("syncRunning",syncing.get());
        result.put("originators",repo.jdbc().queryForList("select distinct originator_name as name,originator_user_id as id from plm_mold_application a where deleted_flag=0 and originator_user_id is not null and "+visible()+" order by name"));
        return result;
    }
    public PageVO<Map<String,Object>> page(int page,int size,String keyword,String tipo,String status,String originator,String from,String until){return page(page,size,keyword,tipo,status,originator,from,until,null,null);}
    public PageVO<Map<String,Object>> page(int page,int size,String keyword,String tipo,String status,String originator,String from,String until,Long projectId,Boolean unlinked){
        read();if(page<1||size<1||size>100)throw invalid("分页参数无效");StringBuilder where=new StringBuilder(" where a.deleted_flag=0 and "+visible());List<Object> args=new ArrayList<>();
        if(projectId!=null){access.requireProduct(projectId);where.append(" and a.project_id=?");args.add(projectId);}
        if(Boolean.TRUE.equals(unlinked))where.append(" and a.project_id is null");
        where.append(keywordClause(keyword,args));
        if(text(tipo)!=null){where.append(" and a.tipo=?");args.add(tipo);}
        if(text(originator)!=null){where.append(" and a.originator_user_id=?");args.add(originator);}
        if("ready".equals(status))where.append(" and a.approval_granted=true and a.project_id is null and a.remote_status<>'TERMINATED' and "+VALID_CODES);
        else if(MoldApplicationBusinessStatus.VALUES.contains(Objects.toString(status,""))){where.append(" and ("+MoldApplicationBusinessStatus.SQL+")=?");args.add(status);}
        else if(text(status)!=null){where.append(" and (a.status=? or a.remote_status=?)");args.add(status);args.add(status);}
        if(text(from)!=null){where.append(" and coalesce(a.source_created_at,a.created_at)>=?");try{args.add(LocalDate.parse(from).atStartOfDay(ZONE).toOffsetDateTime());}catch(Exception e){throw invalid("起始日期格式无效");}}
        if(text(until)!=null){where.append(" and coalesce(a.source_created_at,a.created_at)<?");try{args.add(LocalDate.parse(until).plusDays(1).atStartOfDay(ZONE).toOffsetDateTime());}catch(Exception e){throw invalid("截止日期格式无效");}}
        Long total=repo.jdbc().queryForObject("select count(*) from plm_mold_application a"+where,Long.class,args.toArray());
        args.add(size);args.add((long)(page-1)*size);
        var rows=repo.jdbc().queryForList(MoldApplicationRepository.SELECT+where+" order by coalesce(a.source_created_at,a.created_at) desc,a.application_id desc limit ? offset ?",args.toArray());rows.forEach(repo::view);enrichProgress(rows);
        return new PageVO<>(rows,page,size,total,(total+size-1)/size);
    }
    /** Exact project list for research: the same application visibility and draft-write decision as its own module. */
    public List<Map<String,Object>> researchApplications(long projectId) {
        if(!enabled())return List.of();read();access.requireProduct(projectId);
        var rows=researchRows(List.of(projectId));enrichApprovalEvidence(rows);
        var result=new ArrayList<Map<String,Object>>();
        for(var raw:rows){
            var row=raw;var value=safeResearchApplication(row);
            value.put("authorization",row.get("authorization") instanceof JsonNode proof&&proof.isObject()?((com.fasterxml.jackson.databind.node.ObjectNode)proof.deepCopy()).retain("approverUserId","approverName","taskId","activityId","approvedAt","evidenceSource"):null);
            enrichFiles(row);redactResearchSource(row);value.put("canEditDraft",editableDraft(row));value.put("files",row.get("files"));value.put("canArchiveFiles",row.get("canArchiveFiles"));
            enrichResearchCoding(row);value.put("researchCoding",row.get("researchCoding"));value.put("canMaintainResearchCoding",row.get("canMaintainResearchCoding"));result.add(value);
        }
        return result;
    }
    private List<Map<String,Object>> researchRows(List<Long> projectIds){
        if(projectIds.isEmpty())return List.of();
        String placeholders=String.join(",",Collections.nCopies(projectIds.size(),"?"));
        var rows=repo.jdbc().queryForList(MoldApplicationRepository.SELECT+" where a.deleted_flag=0 and "+visible()+
            " and exists(select 1 from plm_product rp where rp.product_id in ("+placeholders+") and rp.deleted_flag=0 and "+access.visibleSqlClause("product","rp.product_id")+" and (a.project_id=rp.product_id or a.product_line_id=rp.product_id)) order by a.application_id desc",projectIds.toArray());
        rows.forEach(repo::view);return rows;
    }
    /** One batch supplies safe approval facts to both the research list and its project applications. */
    public Map<Long,Map<String,Object>> researchSummaries(List<Long> projectIds){
        if(!enabled()||!access.hasPermission("collaboration:view"))return Map.of();read();
        var ids=projectIds.stream().distinct().toList();var rows=researchRows(ids);enrichApprovalEvidence(rows);
        var result=new LinkedHashMap<Long,Map<String,Object>>();
        for(Long projectId:ids){
            var applications=rows.stream().filter(row->Objects.equals(row.get("projectId"),projectId)||Objects.equals(row.get("productLineId"),projectId)).map(this::safeResearchApplication).toList();
            var active=applications.stream().filter(row->!Boolean.TRUE.equals(row.get("terminal"))).toList();
            var history=applications.stream().filter(row->Boolean.TRUE.equals(row.get("terminal"))).toList();
            var summary=new LinkedHashMap<String,Object>();summary.put("applications",applications);summary.put("activeApplications",active);summary.put("historyApplications",history);
            summary.put("totalCount",applications.size());summary.put("activeCount",active.size());summary.put("historyCount",history.size());summary.put("canCreate",false);result.put(projectId,summary);
        }
        return result;
    }
    private Map<String,Object> safeResearchApplication(Map<String,Object> row){
        var value=new LinkedHashMap<String,Object>();
        for(String key:List.of("applicationId","approvalNo","title","status","businessStatus","moldSetId","phoneModelId","model","version","productLineId","projectId","itemId","generatedCodes","provisioningStatus","provisioningError","executionStatus","approvalGranted","standardPhone","currentHandlers","refusal","terminal","isOwnDraft","applicantName","expectedDeliveryDate","updatedAt"))value.put(key,row.get(key));
        var plan=MoldEngineeringPlan.from(row);if(MoldEngineeringPlan.present(plan)){value.put("engineeringPlan",plan);value.put("compatiblePhoneModelIds",MoldEngineeringPlan.phones(plan));}
        value.put("nextStep",nextStep(row));return value;
    }
    private boolean terminalApplication(Map<String,Object> row){return TERMINAL_STATUSES.contains(Objects.toString(row.get("businessStatus"),""));}
    public Map<String,Object> unlinkedSummary(){read();var rows=repo.jdbc().queryForList("select ("+MoldApplicationBusinessStatus.SQL+") as status,a.source_system,count(*) as count from plm_mold_application a where a.deleted_flag=0 and a.project_id is null and "+visible()+" group by 1,2");return Map.of("groups",rows,"total",rows.stream().mapToLong(r->((Number)r.get("count")).longValue()).sum());}
    public List<Map<String,Object>> projectApplications(List<Long> ids){read();if(ids.isEmpty())return List.of();var rows=repo.jdbc().queryForList(MoldApplicationRepository.SELECT+" where a.deleted_flag=0 and a.project_id in ("+String.join(",",Collections.nCopies(ids.size(),"?"))+") and "+visible()+" order by a.updated_at desc,a.application_id desc",ids.toArray());rows.forEach(repo::view);enrichProgress(rows);return rows;}
    public Map<String,Object> summary(){return summary(null,null);}
    public Map<String,Object> summary(Long projectId,Boolean unlinked){
        read();String scope=" from plm_mold_application a where a.deleted_flag=0 and "+visible();
        if(projectId!=null){access.requireProduct(projectId);scope+=" and a.project_id="+projectId;}
        if(Boolean.TRUE.equals(unlinked))scope+=" and a.project_id is null";
        var counts=repo.jdbc().queryForList("select remote_status as \"remoteStatus\",status,count(*) as count"+scope+" group by remote_status,status");
        var stages=repo.jdbc().queryForList("select "+MoldApplicationBusinessStatus.SQL+" as \"businessStatus\",count(*) as count"+scope+" group by 1");
        return Map.of("counts",counts,"businessCounts",stages,"ready",repo.jdbc().queryForObject("select count(*)"+scope+" and approval_granted=true and project_id is null and remote_status<>'TERMINATED' and "+VALID_CODES,Long.class));
    }
    public List<Map<String,Object>> phoneCodes(String keyword){read();if(text(keyword)==null||keyword.length()<2)return List.of();return repo.jdbc().queryForList("select code_item_id as \"codeItemId\",code_value as \"codeValue\",code_name as \"codeName\",production_status as \"productionStatus\" from plm_code_item where code_type='phone_model' and status='enabled' and deleted_flag=0 and concat_ws(' ',code_value,code_name) ilike ? order by code_value desc,code_item_id desc limit 100","%"+keyword.replace("%","\\%").replace("_","\\_")+"%");}
    public PageVO<Map<String,Object>> progressPage(int page,int size,String keyword,String status,Long phoneModelId,Long productLineId){return progressPage(page,size,keyword,status,phoneModelId,productLineId,null);}
    public PageVO<Map<String,Object>> progressPage(int page,int size,String keyword,String status,Long phoneModelId,Long productLineId,Long projectId){
        read();if(page<1||size<1||size>100)throw invalid("分页参数无效");var args=new ArrayList<Object>();String where=" where a.deleted_flag=0 and "+visible()+" and a.status<>'draft' and a.external_instance_id is not null";
        where+=keywordClause(keyword,args);
        if(projectId!=null){access.requireProduct(projectId);where+=" and a.project_id=?";args.add(projectId);}
        if(phoneModelId!=null){where+=" and a.phone_model_id=?";args.add(phoneModelId);}if(productLineId!=null){where+=" and a.product_line_id=?";args.add(productLineId);}
        if(text(status)!=null){if(!MoldApplicationBusinessStatus.VALUES.contains(status))throw invalid("申请进度筛选无效");where+=" and ("+MoldApplicationBusinessStatus.SQL+")=?";args.add(status);}
        long total=Objects.requireNonNull(repo.jdbc().queryForObject("select count(*) from plm_mold_application a"+where,Long.class,args.toArray()));args.add(size);args.add((long)(page-1)*size);
        var rows=repo.jdbc().queryForList(MoldApplicationRepository.SELECT+where+" order by a.updated_at desc,a.application_id desc limit ? offset ?",args.toArray());rows.forEach(repo::view);enrichExecutionStages(rows);enrichProgress(rows);return new PageVO<>(rows,page,size,total,(total+size-1)/size);
    }
    private void enrichExecutionStages(List<Map<String,Object>> rows){
        List<Long> ids=rows.stream().map(row->row.get("moldSetId")).filter(Number.class::isInstance).map(value->((Number)value).longValue()).distinct().toList();if(ids.isEmpty())return;String placeholders=String.join(",",Collections.nCopies(ids.size(),"?"));
        var stages=repo.jdbc().queryForList("select s.mold_set_id as id,"+com.yuewei.plm.module.collaboration.CollaborationRepository.assetSql()+" as asset,case when s.market_ready_date is not null then 'market_ready' else "+com.yuewei.plm.module.collaboration.CollaborationRepository.moldStatusSql()+" end as status from plm_collaboration_mold_set s join plm_collaboration_item i on i.item_id=s.item_id and i.deleted_flag=0 left join plm_collaboration_mold_part pc on pc.mold_set_id=s.mold_set_id and pc.part_type='PC' left join plm_collaboration_mold_part tpu on tpu.mold_set_id=s.mold_set_id and tpu.part_type='TPU' where s.deleted_flag=0 and s.mold_set_id in ("+placeholders+") and "+access.visibleSqlClause("mold","s.mold_set_id"),ids.toArray());
        Map<Long,Map<String,Object>> byId=new HashMap<>();stages.forEach(row->byId.put(((Number)row.get("id")).longValue(),row));for(var row:rows){var stage=row.get("moldSetId") instanceof Number id?byId.get(id.longValue()):null;row.put("scheduleStatus",stage==null?null:stage.get("status"));row.put("assetNumber",stage==null?null:stage.get("asset"));}
    }
    private void enrichApprovalEvidence(List<Map<String,Object>> rows){
        if(rows.isEmpty())return;var ids=rows.stream().map(r->r.get("applicationId")).toList();String placeholders=String.join(",",Collections.nCopies(ids.size(),"?"));
        var people=repo.jdbc().queryForList("select a.application_id,u.display_name from plm_mold_application a left join sys_user u on u.user_id=a.applicant_id where a.application_id in ("+placeholders+")",ids.toArray());Map<Object,Object> applicants=new HashMap<>();people.forEach(p->applicants.put(p.get("application_id"),p.get("display_name")));
        Map<Object,List<Map<String,Object>>> handlers=new HashMap<>();
        Map<Object,Map<String,Object>> refusals=new HashMap<>();
        String handlerSql="""
            with historical_names as (
              select originator_user_id,min(btrim(originator_name)) as name
              from plm_mold_application where deleted_flag=0 and originator_user_id is not null
                and nullif(btrim(originator_name),'') is not null and originator_name<>originator_user_id
                and btrim(originator_name)!~'^[0-9[:space:]-]+$'
              group by originator_user_id having count(distinct btrim(originator_name))=1
            )
            select t.application_id,t.activity_type,t.actor_id,t.task_id,t.occurred_at,t.payload->>'remark' as opinion,
              coalesce(case when nullif(btrim(u.display_name),'') is not null and u.display_name<>t.actor_id and btrim(u.display_name)!~'^[0-9[:space:]-]+$' then u.display_name end,h.name,
                case when nullif(btrim(t.actor_name),'') is not null and t.actor_name<>t.actor_id and btrim(t.actor_name)!~'^[0-9[:space:]-]+$' then t.actor_name end,
                case when nullif(btrim(t.payload->>'name'),'') is not null and t.payload->>'name'<>t.actor_id and btrim(t.payload->>'name')!~'^[0-9[:space:]-]+$' then t.payload->>'name' end,
                case when nullif(btrim(t.payload->>'user_name'),'') is not null and t.payload->>'user_name'<>t.actor_id and btrim(t.payload->>'user_name')!~'^[0-9[:space:]-]+$' then t.payload->>'user_name' end) as name
            from plm_mold_application_activity t
              left join plm_pilot_account account on account.dingtalk_user_id=t.actor_id
              left join sys_user u on u.user_id=account.user_id and u.deleted_flag=0
              left join historical_names h on h.originator_user_id=t.actor_id
            where t.application_id in (%s) and ((t.activity_type='task' and t.payload->>'task_status'='RUNNING')
              or (t.activity_type='EXECUTE_TASK_NORMAL' and upper(t.payload->>'operation_result')='REFUSE'))
            order by t.occurred_at nulls first,t.activity_id
            """.formatted(placeholders);
        for(var person:repo.jdbc().queryForList(handlerSql,ids.toArray())){
            if(!"task".equals(person.get("activity_type"))){
                var refusal=new LinkedHashMap<String,Object>();refusal.put("reason",text(person.get("opinion")));refusal.put("actorId",person.get("actor_id"));refusal.put("actorName",text(person.get("name")));refusal.put("occurredAt",person.get("occurred_at"));refusals.put(person.get("application_id"),refusal);continue;
            }
            var handler=new LinkedHashMap<String,Object>();handler.put("userId",person.get("actor_id"));handler.put("taskId",person.get("task_id"));handler.put("name",Objects.requireNonNullElse(text(person.get("name")),"处理人待核对"));handlers.computeIfAbsent(person.get("application_id"),unused->new ArrayList<>()).add(handler);
        }
        Map<Object,Map<String,Object>> phones=new HashMap<>();var phoneIds=rows.stream().map(r->r.get("phoneModelId")).filter(Objects::nonNull).distinct().toList();
        if(!phoneIds.isEmpty())for(var phone:repo.jdbc().queryForList("select m.id as \"phoneModelId\",b.name as \"brandName\",m.model_name as \"modelName\",c.code_value as \"phoneModelCode\" from plm_phone_model_member m join plm_phone_brand b on b.id=m.brand_id left join plm_code_item c on c.code_item_id=m.code_item_id and c.deleted_flag=0 where m.id in ("+String.join(",",Collections.nCopies(phoneIds.size(),"?"))+")",phoneIds.toArray()))phones.put(phone.get("phoneModelId"),phone);
        var actor=access.actor();
        for(var row:rows){var phone=phones.get(row.get("phoneModelId"));row.put("standardPhone",phone);if(phone!=null){row.put("originalPhoneModelCode",row.get("phoneModelCode"));row.put("phoneModelCode",phone.get("phoneModelCode"));}
            if(row.get("executionResolution") instanceof JsonNode resolution&&resolution.path("historicalAssociation").isObject())row.put("historicalAssociation",resolution.path("historicalAssociation"));
            row.put("terminal",terminalApplication(row));row.put("isOwnDraft","draft".equals(row.get("status"))&&(actor.allPermissions()||Objects.equals(row.get("applicantId"),actor.userId())));
            row.put("refusal",refusals.get(row.get("applicationId")));row.put("applicantName",Objects.requireNonNullElse(text(row.get("originatorName")),Objects.toString(applicants.get(row.get("applicationId")),"申请人待核对")));row.put("currentHandlers",terminalApplication(row)||Set.of("COMPLETED","TERMINATED").contains(Objects.toString(row.get("remoteStatus"),""))?List.of():handlers.getOrDefault(row.get("applicationId"),List.of()));
            row.put("expectedDeliveryDate",text(((JsonNode)row.get("form")).path("expectedDeliveryDate")));
        }
    }
    private void enrichProgress(List<Map<String,Object>> rows){
        enrichApprovalEvidence(rows);
        for(var row:rows){
            row.put("canEditDraft",editableDraft(row));
            row.put("canDeleteDraft",deletableDraft(row)&&!access.isExternal()&&access.hasPermission("mold-application:create")&&editableDraft(row));
            row.put("expectedDeliveryDate",text(((JsonNode)row.get("form")).path("expectedDeliveryDate")));row.put("nextStep",nextStep(row));enrichResearchCoding(row);redactResearchSource(row);
        }
    }
    private static String nextStep(Map<String,Object> row){
        if(row.get("historicalAssociation") instanceof JsonNode association&&association.path("associationOnly").asBoolean())return row.get("projectId")==null?"已补明确手机／产品关系；项目依据见集中补链":row.get("itemId")==null?"项目已关联；模具主档依据待补":row.get("moldSetId")==null?"项目／主档已关联；具体套依据待补":"历史关系已关联，适配待确认";
        if("paused".equals(row.get("executionStatus")))return "工程处理暂停：明确恢复或终止";
        if("terminated".equals(row.get("executionStatus")))return "执行已终止；仅补录已发生事实";
        if(researchSubmission(row)){
            if(Set.of("rejected","withdrawn","terminated").contains(Objects.toString(row.get("businessStatus"),"")))return "新品审批已结束；保留原项目和申请记录，确需重开请在新品项目办理修订";
            if(Boolean.TRUE.equals(row.get("approvalGranted")))return "ready".equals(row.get("provisioningStatus"))?"开模申请与编码已衔接原新品项目":"新品审批已同意；原新品项目的材质、工序等资料补齐后自动续办原申请";
        }
        if("shared_existing".equals(row.get("executionIntent"))){
            Object resolution=row.get("executionResolution");boolean active=resolution instanceof Map<?,?> state&&"active".equals(state.get("sharedMoldMappingStatus"));
            if(Boolean.TRUE.equals(row.get("approvalGranted")))return active?"共模映射已生效；生产流转使用机型映射码并追溯实体主码":"审批已通过，待工程确认共模实体与映射编码";
            return "共模申请已提交；审批通过后待工程确认，未确认前不用于生产流转";
        }
        if("blocked".equals(row.get("provisioningStatus")))return "工程核对建档："+Objects.toString(row.get("provisioningError"),"目标资料待核对");
        if(row.get("moldSetId")!=null)return "pending".equals(row.get("scheduleStatus"))?"确认逐套计划并登记开工":"按逐套排程更新实际进度";
        if(Boolean.TRUE.equals(row.get("approvalGranted")))return "plm".equals(row.get("sourceSystem"))||Boolean.TRUE.equals(row.get("dingtalkAutoProvision"))?"自动建档待处理":"工程核对历史项目及模具关联";
        if(row.get("authorization") instanceof JsonNode proof&&"operation".equals(proof.path("evidenceSource").asText()))return "已有历史同意依据；补拉完整任务证据后建档";
        return switch(Objects.toString(row.get("businessStatus"),"")){case "draft"->"完善申请后提交";case "rejected","withdrawn","terminated"->"审批已结束；保留记录，确需重开请明确新增套与原因";case "awaiting_approval"->"等待周汉琴同意；可查看当前处理任务";default->"同步核对审批状态";};
    }
    public Map<String,Object> detail(long id){var r=require(id,false);enrichExecutionStages(List.of(r));enrichProgress(List.of(r));r.put("activities",repo.activities(id));enrichFiles(r);r.put("reservedCompatibility",codes.reservedCompatibility(id,text(r.get("generatedCodes"))));r.put("moldSharingSnapshots",codes.reservedMoldSharing(id,text(r.get("generatedCodes"))));
        describeFlow(r);redactResearchSource(r);return r;}
    private void redactResearchSource(Map<String,Object> row) {
        if(productDevelopment==null||!(row.get("sourceSnapshot") instanceof JsonNode source)||!source.path("research").isObject())return;
        var visible=productDevelopment.redactMoldApplicationSource(json.convertValue(source.path("research"),new TypeReference<Map<String,Object>>(){}));
        var snapshot=source.deepCopy();((com.fasterxml.jackson.databind.node.ObjectNode)snapshot).set("research",json.valueToTree(visible));row.put("sourceSnapshot",snapshot);
        if(Boolean.TRUE.equals(visible.get("restricted"))||Boolean.TRUE.equals(visible.get("suppliersRestricted"))){
            if(row.get("form") instanceof com.fasterxml.jackson.databind.node.ObjectNode form){var safe=form.deepCopy();safe.remove("remark");row.put("form",safe);}
            if(Boolean.TRUE.equals(visible.get("restricted"))){row.put("files",List.of());row.put("canArchiveFiles",false);}
        }
        if(!Boolean.TRUE.equals(visible.get("restricted"))&&row.get("files") instanceof List<?> list){
            row.put("files",list.stream().filter(raw->{var file=(Map<?,?>)raw;Object sourceId=file.get("sourceAttachmentId");if(sourceId==null)return true;try{access.requireFile(((Number)sourceId).longValue());return true;}catch(BusinessException denied){return false;}}).toList());
        }
    }
    private Map<String,Object> responseRow(long id){var row=repo.row(id,false);row.put("canEditDraft",editableDraft(row));describeFlow(row);redactResearchSource(row);return row;}
    private List<String> officialTipos(JsonNode schema) {
        return controls(schema,json).stream().filter(control->"tipo".equals(control.get("key")))
            .flatMap(control->((List<?>)control.get("options")).stream()).map(Object::toString).toList();
    }
    /** This mode is derived from the persisted product and server-captured source, never from a client flag. */
    private MoldApplicationSubmissionPolicy submissionPolicy(Map<String,Object> row,JsonNode schema) {
        JsonNode plan=MoldEngineeringPlan.from(row);
        if(plan!=null&&"shared_existing".equals(plan.path("handling").asText())){
            var missing=new ArrayList<String>();if(row.get("phoneModelId")==null)missing.add("目标标准手机型号");if(row.get("phoneCodeItemId")==null)missing.add("目标手机型号编码");
            return new MoldApplicationSubmissionPolicy("shared_existing",false,true,true,List.of(),List.copyOf(missing));
        }
        Long line=(Long)row.get("productLineId");Map<String,Object> product=Map.of();
        if(line!=null){var products=repo.jdbc().queryForList("select product_type,development_mode,product_specific_code from plm_product where product_id=? and deleted_flag=0",line);if(products.size()==1)product=products.get(0);}
        JsonNode source=json.valueToTree(row.get("sourceSnapshot"));
        boolean trusted=source.path("research").isObject()&&Objects.equals(line,source.path("research").path("projectId").asLong());
        if(trusted&&identities!=null&&line!=null&&identities.isManaged(line)){
            var identity=identities.view(line);product=new LinkedHashMap<>(product);
            if(Set.of("proposed","confirmed").contains(identity.get("state")))product.put("product_specific_code",identity.get("specificCode"));
        }
        return MoldApplicationSubmissionPolicy.of(line,product,trusted,(Long)row.get("phoneModelId"),(Long)row.get("phoneCodeItemId"),text(row.get("generatedCodes")),text(row.get("tipo")),officialTipos(schema),codes.configs());
    }
    /** Research continuation keeps the source project; the legacy model-conversion screen cannot replace it. */
    static boolean researchSubmission(Map<String,Object> row) {
        return row.get("sourceSnapshot") instanceof JsonNode source&&"research".equals(source.path("researchSubmission").path("mode").asText())
            &&Objects.equals(row.get("productLineId"),source.path("researchSubmission").path("projectId").asLong());
    }
    void requireModelExecution(Map<String,Object> row) {
        if(researchSubmission(row)) {
            throw invalid("新品开模申请沿原项目第5步自动续办，请在开模申请与编码中补齐材质和工序");
        }
    }
    private Map<String,Object> clean(JsonNode form){
        if(form==null||!form.isObject())throw invalid("申请表单不能为空");Map<String,Object> result=new LinkedHashMap<>();
        var it=form.fields();while(it.hasNext()){var e=it.next();if(!MoldApplicationForms.supportsFormField(e.getKey()))throw invalid("未知申请字段");
            if(Set.of("generatedCodes","informationComplete","keyPhotos","samplePhotos","attachments").contains(e.getKey()))continue;
            String value=text(e.getValue());if(value!=null&&value.length()>4000)throw invalid("申请字段过长");result.put(e.getKey(),value);
        }
        for(String key:List.of("productName","model","tipo")){String v=text(result.get(key));if(v!=null&&v.length()>255)throw invalid("型号或 Tipo 过长");}
        if(text(result.get("expectedDeliveryDate"))!=null)try{LocalDate.parse(result.get("expectedDeliveryDate").toString());}catch(Exception e){throw invalid("期望交付日期格式无效");}
        if(text(result.get("phonePrice"))!=null)try{if(new java.math.BigDecimal(result.get("phonePrice").toString()).signum()<0)throw invalid("价格不可为负数");}catch(NumberFormatException e){throw invalid("价格必须为数字，币种不明确请在备注保留原值");}
        if(text(result.get("website"))!=null)try{var uri=java.net.URI.create(result.get("website").toString());if(!Set.of("http","https").contains(uri.getScheme())||uri.getUserInfo()!=null)throw invalid("网站须为有效链接");}catch(IllegalArgumentException e){throw invalid("网站须为有效链接");}
        return result;
    }
    public Map<String,Object> targetOptions(long phoneModelId,long productLineId){
        read();codes.references().phone(phoneModelId);access.requireProduct(productLineId);
        var projects=repo.jdbc().queryForList("select product_id as \"projectId\",product_name as \"productName\" from plm_product p where deleted_flag=0 and "+ProjectRegistration.modelCandidateSql("p")+" and parent_product_id=? and phone_model_member_id=? and "+access.visibleSqlClause("product","p.product_id"),productLineId,phoneModelId);
        var items=repo.jdbc().queryForList("""
            select i.item_id as "itemId",coalesce(i.mold_name,i.style_name) as "moldName",
                   i.compatible_models as "compatibleModels",
                   coalesce(nullif(i.engraved_code,''),i.phone_model_code) as "engravedCode",
                   base.phone_model_id as "basePhoneModelId"
              from plm_collaboration_item i
              left join lateral (
                  select min(member.id) as phone_model_id
                    from plm_code_item code
                    join plm_phone_model_member member on member.code_item_id=code.code_item_id
                    join plm_phone_brand brand on brand.id=member.brand_id
                   where code.code_type='phone_model'
                     and code.code_value=coalesce(nullif(i.engraved_code,''),i.phone_model_code)
                     and code.status='enabled' and code.deleted_flag=0
                     and member.status='enabled' and member.deleted_flag=0
                     and brand.status='enabled' and brand.deleted_flag=0
                   having count(*)=1
              ) base on true
             where i.deleted_flag=0 and i.product_line_id=? and %s
             order by i.item_id
            """.formatted(access.visibleSqlClause("item","i.item_id")),productLineId);
        var applications=existingApplications(phoneModelId,productLineId,null);applications.forEach(row->{repo.view(row);redactResearchSource(row);});
        return Map.of("projects",projects,"items",items,"existingApplications",applications);
    }
    /** Lock only the stable phone identity: product selection must not open a second lock domain. */
    void lockPhones(Long... ids){
        Arrays.stream(ids).filter(Objects::nonNull).distinct().sorted().forEach(id->repo.jdbc().queryForObject("select pg_advisory_xact_lock(hashtextextended(?,610141710))",(rs,n)->true,"phone:"+id));
    }
    private Set<Long> lockResearchProducts(Long... ids){
        var locked=new HashSet<Long>();Arrays.stream(ids).filter(Objects::nonNull).distinct().sorted().forEach(id->{
            if(!repo.jdbc().queryForList("select product_id from plm_product where product_id=? and development_mode='launch_v1' and deleted_flag=0 for update",id).isEmpty())locked.add(id);
        });return locked;
    }
    private void validateExecutionRequest(String intent,String reason,boolean explicit,String requestId,boolean creating){
        if(!Set.of("new","new_set","reuse","shared_existing").contains(intent))throw invalid("开模方式无效");
        if(reason!=null&&reason.length()>4000)throw invalid("新增或重新开模原因过长");
        if((explicit||"new_set".equals(intent))&&reason==null)throw invalid("新增实物套或重新开模须填写原因");
        if(requestId!=null&&!requestId.matches("[A-Za-z0-9:_-]{8,128}"))throw invalid("草稿请求ID无效");
        if(creating&&explicit&&requestId==null)throw invalid("明确新增申请须提供稳定草稿请求ID");
    }
    private Map<String,Object> requestDraft(String key,Long phone,Long line){
        if(text(key)==null)return null;
        if(!key.matches("[A-Za-z0-9:_-]{8,128}"))throw invalid("草稿请求ID无效");
        var rows=repo.jdbc().queryForList(MoldApplicationRepository.SELECT+" where a.applicant_id=? and a.draft_request_id=? and a.deleted_flag=0",access.actorId(),key);
        if(rows.isEmpty())return null;var prior=repo.view(rows.get(0));
        if(!Objects.equals(phone,prior.get("phoneModelId"))||(line!=null&&prior.get("productLineId")!=null&&!Objects.equals(line,prior.get("productLineId"))))throw new BusinessException(40901,"草稿请求ID已对应其他手机或产品，请重新发起操作");
        return require(((Number)prior.get("applicationId")).longValue(),false);
    }
    private List<Map<String,Object>> existingApplications(long phone,Long line,Long exclude){
        var args=new ArrayList<Object>();args.add(phone);
        args.add(phone);String where=" where a.deleted_flag=0 and (a.phone_model_id=? or exists(select 1 from jsonb_array_elements(coalesce(a.source_snapshot_json->'engineeringPlan'->'specifications','[]'::jsonb)) spec where spec->'phoneModelIds' @> jsonb_build_array(?::bigint))) and ("+MoldApplicationBusinessStatus.SQL+") not in ('rejected','withdrawn','terminated')";
        if(line!=null){where+=" and (a.product_line_id=? or a.product_line_id is null)";args.add(line);}
        if(exclude!=null){where+=" and a.application_id<>?";args.add(exclude);}
        if(repo.jdbc().queryForObject("select count(*) from plm_mold_application a"+where+" and not ("+visible()+")",Long.class,args.toArray())>0)throw new BusinessException(40901,"已有相关申请未获授权，请联系工程或管理员核对，不能重复创建");
        return repo.jdbc().queryForList(MoldApplicationRepository.SELECT+where+" order by case when a.status='draft' and a.applicant_id="+access.actorId()+" then 0 else 1 end,a.updated_at desc,a.application_id desc",args.toArray());
    }
    private boolean existingMolds(long phone,Long line){
        var args=new ArrayList<Object>();args.add(phone);args.add(phone);
        String where=" where i.deleted_flag=0 and (exists(select 1 from plm_collaboration_phone_member m where m.item_id=i.item_id and m.phone_model_id=?) or exists(select 1 from plm_mold_application a where a.item_id=i.item_id and a.phone_model_id=? and a.deleted_flag=0))";
        if(line!=null){where+=" and i.product_line_id=?";args.add(line);}
        if(repo.jdbc().queryForObject("select count(*) from plm_collaboration_item i"+where+" and not ("+access.visibleSqlClause("item","i.item_id")+")",Long.class,args.toArray())>0)throw new BusinessException(40901,"已有相关模具资料未获授权，请联系工程或管理员核对，不能重复创建");
        return repo.jdbc().queryForObject("select count(*) from plm_collaboration_item i"+where,Long.class,args.toArray())>0;
    }
    private void checkExistingExecution(Long phone,Long line,long current,String intent,boolean explicit){
        if(phone==null)return;var applications=existingApplications(phone,line,current);boolean molds=existingMolds(phone,line);
        if(!explicit&&!"reuse".equals(intent)&&(!applications.isEmpty()||molds))throw new BusinessException(40901,"已有同手机的申请或模具，请继续已有申请或确认共模；新增实物须明确选择并填写原因");
    }
    private Map<String,Object> sourceResult(Map<String,Object> row,Map<String,Object> snapshot,boolean existing,HttpServletRequest request){
        if(snapshot!=null){
            long id=((Number)row.get("applicationId")).longValue();row=repo.row(id,true);
            JsonNode merged=MoldApplicationSourceSnapshots.merge((JsonNode)row.get("sourceSnapshot"),json.valueToTree(snapshot),json);
            if(!Objects.equals(row.get("sourceSnapshot"),merged)){
                var actor=access.actor();repo.jdbc().update("update plm_mold_application set source_snapshot_json=?::jsonb,version_no=version_no+1,updated_at=now(),updated_by=? where application_id=?",repo.json(merged),actor.username(),id);
                var evidence=new LinkedHashMap<String,Object>();evidence.put("phoneModelId",row.get("phoneModelId"));evidence.put("sourceSnapshot",merged);
                audit("MOLD_APPLICATION_SOURCE_APPEND",id,evidence,request,actor);
            }
            row=repo.row(id,false);
        }
        row=migrateResearchDraft(((Number)row.get("applicationId")).longValue(),request);row.put("alreadyExists",existing);row.put("requiresExplicitIntent",existing);row.put("canEditDraft",editableDraft(row));describeFlow(row);redactResearchSource(row);return row;
    }
    public Map<String,Object> startFromPhone(SourceDraft input,HttpServletRequest request){
        createPermission();if(input.phoneModelId()==null)throw invalid("请先匹配标准手机型号");
        var phone=codes.references().phone(input.phoneModelId());if(!"enabled".equals(phone.get("status")))throw invalid("标准手机已停用");
        Map<String,Object> source=null;
        if(text(input.sourceModelKey())!=null)source=marketWorkflow.draftContext(input.sourceModelKey());
        else if(input.sourceKind()!=null&&input.sourceId()!=null)source=marketWorkflow.sourceContext(input.sourceKind(),input.sourceId(),input.phoneModelId());
        if(source!=null&&!Objects.equals(((Number)source.get("phoneModelId")).longValue(),input.phoneModelId()))throw invalid("监控来源与标准手机不一致");
        final Map<String,Object> snapshot=source;
        return tx().execute(tx->{
            lockPhones(input.phoneModelId());
            if(input.productLineId()!=null){access.requireProduct(input.productLineId());codes.requireOnSaleProduct(input.productLineId(),null);}
            var retried=requestDraft(input.requestId(),input.phoneModelId(),input.productLineId());
            if(retried!=null)return sourceResult(retried,snapshot,true,request);
            String intent=Objects.requireNonNullElse(text(input.executionIntent()),"new");
            boolean explicit=Boolean.TRUE.equals(input.newApplication())||"new_set".equals(intent);
            validateExecutionRequest(intent,input.executionReason(),explicit,input.requestId(),true);
            var existing=existingApplications(input.phoneModelId(),input.productLineId(),null);
            if(!explicit&&!existing.isEmpty())return sourceResult(repo.view(existing.get(0)),snapshot,true,request);
            boolean molds=existingMolds(input.phoneModelId(),input.productLineId());
            if(!explicit&&molds)return Map.of("alreadyExists",false,"requiresExplicitIntent",true,"existingMold",true,"phoneModelId",input.phoneModelId());
            var form=new LinkedHashMap<String,Object>();form.put("model",phone.get("modelName"));if(snapshot!=null){var sources=json.valueToTree(snapshot).path("sources");if(sources.isArray()&&!sources.isEmpty()){var first=sources.get(0);String url=text(first.path("source_url"));if(url==null)url=text(first.path("sourceUrl"));if(url!=null)form.put("website",url);}}
            Long code=phone.get("codeItemId")==null?null:((Number)phone.get("codeItemId")).longValue();
            var row=save(null,new Draft(json.valueToTree(form),input.productLineId(),code,null,input.phoneModelId(),intent,input.targetItemId(),input.targetMoldSetId(),input.targetProjectId(),input.executionReason(),input.requestId(),explicit),request);
            return sourceResult(row,snapshot,Boolean.TRUE.equals(row.get("alreadyExists")),request);
        });
    }
    private List<Map<String,Object>> researchCandidates(long projectId,Long phone) {
        var args=new ArrayList<Object>();args.add(projectId);
        String where=" where a.deleted_flag=0 and a.product_line_id=?";
        if(phone!=null){where+=" and (a.phone_model_id=? or a.phone_model_id is null or exists(select 1 from jsonb_array_elements(coalesce(a.execution_resolution_json->'engineeringPlan'->'specifications',a.source_snapshot_json->'engineeringPlan'->'specifications','[]'::jsonb)) spec where spec->'phoneModelIds' @> jsonb_build_array(?::bigint)))";args.add(phone);args.add(phone);}
        return repo.jdbc().queryForList(MoldApplicationRepository.SELECT+where+" order by case when a.phone_model_id is null then 1 else 0 end,case when a.status='draft' then 0 else 1 end,a.updated_at desc,a.application_id desc",args.toArray());
    }
    private List<Map<String,Object>> continuingResearchCandidates(long projectId,Long phone){
        return researchCandidates(projectId,phone).stream().map(repo::view).filter(row->!terminalApplication(row))
            .filter(row->phone!=null&&MoldEngineeringPlan.includesPhone(row,phone)||row.get("phoneModelId")==null).toList();
    }
    private void requireResearchRetryIntent(ResearchDraft input){
        if(input.phoneModelId()==null)return;
        boolean ended=repo.jdbc().queryForObject("select count(*) from plm_mold_application a where a.product_line_id=? and a.phone_model_id=? and a.deleted_flag=0 and ("+MoldApplicationBusinessStatus.SQL+") in ('rejected','withdrawn','terminated')",Long.class,input.projectId(),input.phoneModelId())>0;
        if(!ended)return;
        var draft=input.draft();boolean explicit=draft!=null&&(Boolean.TRUE.equals(draft.newApplication())||"new_set".equals(draft.executionIntent()));
        if(!explicit)throw new BusinessException(40901,"该手机的原审批已结束；如需重新申请，请明确重申请并填写原因，其他手机可另建申请");
        validateExecutionRequest(Objects.requireNonNullElse(text(draft.executionIntent()),"new"),text(draft.executionReason()),true,input.requestId(),true);
    }
    private Map<String,Object> researchForm(Map<String,Object> context) {
        var form=new LinkedHashMap<String,Object>();form.put("productName",context.get("productName"));
        form.put("remark", "");
        if(context.get("phoneModelId")!=null&&context.get("phoneModelName")!=null)form.put("model",context.get("phoneModelName"));
        if(context.get("expectedDeliveryDate")!=null)form.put("expectedDeliveryDate",context.get("expectedDeliveryDate"));
        return form;
    }
    /** Read-only preview: opening or cancelling the editor creates no application, files or workflow events. */
    public Map<String,Object> researchContext(long projectId,Long phoneModelId,Long version) {
        createPermission();if(projectId<1||phoneModelId!=null&&phoneModelId<1)throw invalid("请选择有效的新品项目和标准手机型号");
        if(productDevelopment==null)throw invalid("新品研发服务暂不可用，请稍后重试");
        var context=productDevelopment.moldApplicationPreviewContext(projectId,phoneModelId,version);
        Long phone=(Long)context.get("phoneModelId");var standardPhone=phone==null?null:codes.references().phone(phone);
        var form=researchForm(context);var missing=new ArrayList<String>((List<String>)context.get("missingFields"));
        var references=media.describeResearchFiles((List<Map<String,Object>>)context.getOrDefault("references",List.of()));context.put("references",references);
        if(references.stream().noneMatch(file->"key_photo".equals(file.get("category"))))missing.add("关键图片");context.put("missingFields",missing);
        var result=new LinkedHashMap<String,Object>();result.put("applicationId",null);result.put("status","draft");result.put("canEditDraft",true);result.put("productLineId",projectId);result.put("phoneModelId",phone);result.put("phoneCodeItemId",standardPhone==null?null:standardPhone.get("codeItemId"));result.put("form",form);result.put("files",List.of());result.put("executionIntent","new");result.put("sourceSnapshot",Map.of("research",context));
        var existing=new ArrayList<Map<String,Object>>();var history=new ArrayList<Map<String,Object>>();
        for(var raw:researchCandidates(projectId,phone))try{existing.add(detail(((Number)raw.get("applicationId")).longValue()));}
        catch(BusinessException denied){if(denied.getCode()!=40103)throw denied;result.put("existingApplicationNotice","相关申请可能受权限限制；保存时仍会核对重复申请，请联系项目工程人员核对。");}
        for(var application:existing)if(terminalApplication(application))history.add(application);
        var active=existing.stream().filter(application->!terminalApplication(application)).toList();
        var continuing=active.stream().filter(application->phone!=null&&Objects.equals(application.get("phoneModelId"),phone)||application.get("phoneModelId")==null).toList();
        result.put("activeApplications",active);result.put("historyApplications",history);result.put("existingApplications",active);if(continuing.size()==1)result.put("existingApplication",continuing.get(0));result.put("processCode",props.getResearchProcessCode());describeFlow(result);return result;
    }
    /** The existing manual writer saves supplied editor fields and research evidence in one transaction. */
    public Map<String,Object> startFromResearch(ResearchDraft input,HttpServletRequest request) {
        createPermission();if(input==null||input.projectId()<1||input.phoneModelId()!=null&&input.phoneModelId()<1)throw invalid("请选择有效的新品项目和标准手机型号");
        validateExecutionRequest("new",null,false,input.requestId(),true);if(text(input.requestId())==null)throw invalid("请提供稳定的草稿请求ID");
        if(productDevelopment==null)throw invalid("新品研发服务暂不可用，请稍后重试");
        var engineeringPlan=MoldEngineeringPlan.normalize(json,input.draft()==null?null:input.draft().engineeringPlan());
        productDevelopment.moldApplicationPreviewContext(input.projectId(),input.phoneModelId(),input.version());
        return tx().execute(tx->{
            var candidates=MoldEngineeringPlan.present(engineeringPlan)?List.<Map<String,Object>>of():continuingResearchCandidates(input.projectId(),input.phoneModelId());
            Map<String,Object> candidate=candidates.isEmpty()?null:candidates.get(0);
            Long candidatePhone=candidate==null?null:(Long)candidate.get("phoneModelId");
            lockPhones(input.phoneModelId(),candidatePhone);
            var context=productDevelopment.moldApplicationDraftContext(input.projectId(),input.phoneModelId(),input.version());
            if(Boolean.TRUE.equals(context.get("suppliersRestricted")))throw new BusinessException(40103,"新品供应商资料未获授权，请由项目工程人员发起申请");
            var retried=requestDraft(input.requestId(),input.phoneModelId(),input.projectId());
            if(retried!=null){sameEngineeringReplay(retried,engineeringPlan);return sourceResult(retried,null,true,request);}
            var latest=MoldEngineeringPlan.present(engineeringPlan)?List.<Map<String,Object>>of():continuingResearchCandidates(input.projectId(),input.phoneModelId());
            if(candidate==null&&!latest.isEmpty()){
                candidate=latest.get(0);candidatePhone=(Long)candidate.get("phoneModelId");
                if(candidatePhone!=null&&!Objects.equals(candidatePhone,input.phoneModelId()))throw new BusinessException(40901,"已有申请手机身份刚被更新，请刷新后继续原申请");
            }
            Map<String,Object> row;boolean existing=candidate!=null;
            if(existing){row=require(((Number)candidate.get("applicationId")).longValue(),true);if(!Objects.equals(candidatePhone,row.get("phoneModelId"))||terminalApplication(row))throw new BusinessException(40901,"申请手机身份或审批状态已更新，请刷新后继续");}
            else {
                requireResearchRetryIntent(input);
                var supplied=input.draft();
                if(supplied!=null&&((supplied.productLineId()!=null&&!Objects.equals(supplied.productLineId(),input.projectId()))||!Objects.equals(supplied.phoneModelId(),input.phoneModelId())))throw invalid("新品来源产品或手机选择不一致，请刷新核对");
                var form=researchForm(context);if(supplied!=null)form.putAll(clean(supplied.form()));
                Long code=supplied==null?null:supplied.phoneCodeItemId();
                row=save(null,new Draft(json.valueToTree(form),input.projectId(),code,null,input.phoneModelId(),supplied==null?"new":supplied.executionIntent(),supplied==null?null:supplied.targetItemId(),supplied==null?null:supplied.targetMoldSetId(),supplied==null?null:supplied.targetProjectId(),supplied==null?null:supplied.executionReason(),input.requestId(),supplied!=null&&Boolean.TRUE.equals(supplied.newApplication()),engineeringPlan),request,engineeringPlan,true);
                existing=Boolean.TRUE.equals(row.get("alreadyExists"));
            }
            if(row.get("applicationId")==null)return row;
            long id=((Number)row.get("applicationId")).longValue();
            if(row.get("productLineId")!=null&&!Objects.equals(row.get("productLineId"),input.projectId()))throw new BusinessException(40901,"已有申请的产品已变化，请刷新后核对原申请");
            if(!"draft".equals(row.get("status"))||!ownsDraft(row))return sourceResult(row,null,true,request);
            var original=(JsonNode)row.get("sourceSnapshot");
            if(original!=null&&original.path("research").isObject()){
                if(original.path("research").path("projectId").asLong()!=input.projectId())throw new BusinessException(40901,"已有草稿属于其他新品项目，请核对原申请");
                return sourceResult(row,null,true,request);
            }
            if(row.get("productLineId")==null)row=save(id,new Draft((JsonNode)row.get("form"),input.projectId(),(Long)row.get("phoneCodeItemId"),((Number)row.get("version")).longValue(),(Long)row.get("phoneModelId"),Objects.toString(row.get("executionIntent"),"new"),(Long)row.get("targetItemId"),(Long)row.get("targetMoldSetId"),(Long)row.get("targetProjectId"),text(row.get("executionReason")),text(row.get("draftRequestId")),Boolean.TRUE.equals(row.get("newApplication"))),request);
            @SuppressWarnings("unchecked") var references=(List<Map<String,Object>>)context.get("references");
            var inherited=media.inheritResearchFiles(id,input.projectId(),references,access.actor().username(),access);
            var snapshot=new LinkedHashMap<String,Object>();snapshot.put("phoneModelId",row.get("phoneModelId"));snapshot.put("research",context);snapshot.put("sources",List.of(Map.of("kind","product_research","id",input.projectId())));
            row=sourceResult(row,snapshot,existing,request);
            var evidence=new LinkedHashMap<String,Object>();evidence.put("projectId",input.projectId());evidence.put("phoneModelId",row.get("phoneModelId"));evidence.put("sourceAttachmentIds",inherited);
            audit("MOLD_APPLICATION_RESEARCH_DRAFT",id,evidence,request,access.actor());return row;
        });
    }
    private static boolean hasProductNameControl(List<Map<String, Object>> templateControls) {
        return templateControls.stream().anyMatch(control -> "productName".equals(control.get("key")));
    }

    private static String researchRemarkHeading(Map<String, Object> source, boolean productNameMapped) {
        String code = Objects.toString(source.get("productCode"), "");
        if (productNameMapped && !code.isBlank()) return "新品项目编号：" + code;
        return "新品项目：" + Objects.toString(source.get("productName"), "") + "（" + code + "）";
    }

    private static String researchRemark(Map<String,Object> source, boolean productNameMapped) {
        String value=researchRemarkHeading(source,productNameMapped)+"\n项目负责人："+Objects.toString(source.get("ownerName"),"待补充")+"\n开发要求：\n"+Objects.toString(source.get("requirements"),"");
        return value.length()<=4000?value:value.substring(0,3900)+"\n完整开发要求及供应商、附件版本见本申请的新品项目来源。";
    }

    /** Only adapt the generated heading to the live template; retain the rest of the saved remark. */
    static void mapResearchRemarkHeading(Map<String, Object> form, Map<String, Object> source,
                                         List<Map<String, Object>> templateControls) {
        String projectName = text(source.get("productName"));
        boolean productNameMapped = projectName != null && projectName.equals(text(form.get("productName")))
            && hasProductNameControl(templateControls);
        String formerHeading = researchRemarkHeading(source, !productNameMapped);
        String remark = Objects.toString(form.get("remark"), "");
        if (remark.equals(formerHeading) || remark.startsWith(formerHeading + "\n") || remark.startsWith(formerHeading + "\r\n")) {
            form.put("remark", researchRemarkHeading(source, productNameMapped) + remark.substring(formerHeading.length()));
        }
    }

    static String researchSuppliers(Map<String,Object> source) {
        var roles=Map.of("mold","模具","component","部件","processing","加工","finished_product","成品供货");
        var lines=new ArrayList<String>();
        if(source.get("suppliers") instanceof List<?> suppliers)for(Object value:suppliers){
            @SuppressWarnings("unchecked") var supplier=(Map<String,Object>)value;
            String name="internal".equals(supplier.get("mode"))?"内部制作 "+Objects.toString(supplier.get("internalName"),""):Objects.toString(supplier.get("supplierName"),Objects.toString(supplier.get("supplierCode"),"待确定"));
            String scope=Objects.toString(supplier.get("scope"),"").trim();lines.add(roles.getOrDefault(Objects.toString(supplier.get("role"),""),"分工")+"："+name+(scope.isBlank()?"":"（"+scope+"）"));
        }
        return lines.isEmpty()?"":"供应商分工"+(Boolean.TRUE.equals(source.get("supplierPlanConfirmed"))?"（已确认方案）":"（已保存，待工程确认）")+"："+String.join("；",lines);
    }
    public Map<String,Object> save(Long id,Draft draft,HttpServletRequest request){
        return save(id,draft,request,MoldEngineeringPlan.normalize(json,draft.engineeringPlan()),false);
    }
    private Map<String,Object> save(Long id,Draft draft,HttpServletRequest request,JsonNode engineeringPlan,boolean researchSource){
        createPermission();var actor=access.actor();return tx().execute(status->{
            var form=clean(draft.form());Map<String,Object> before=null;
            if(id!=null)before=require(id,false);
            if(before!=null&&MoldEngineeringPlan.present(MoldEngineeringPlan.from(before))&&!MoldEngineeringPlan.present(engineeringPlan))throw invalid("该申请已采用结构化工程方案，请刷新后保留完整规格保存");
            lockPhones(draft.phoneModelId(),before==null?null:(Long)before.get("phoneModelId"));
            if(draft.productLineId()!=null)access.requireProduct(draft.productLineId());
            // The product is the known identity until a phone is chosen. Manual and research writers share its row lock.
            var lockedProducts=draft.phoneModelId()==null||before!=null&&before.get("phoneModelId")==null?lockResearchProducts(draft.productLineId(),before==null?null:(Long)before.get("productLineId")):Set.<Long>of();
            boolean unknownResearchPhone=!MoldEngineeringPlan.present(engineeringPlan)&&draft.phoneModelId()==null&&lockedProducts.contains(draft.productLineId());
            if(id!=null){lockResearchProject(before);before=require(id,true);ownDraft(before);if(draft.version()==null||((Number)before.get("version")).longValue()!=draft.version())throw new BusinessException(40901,"申请已被更新，请刷新核对");}
            if(before!=null&&before.get("sourceSnapshot") instanceof JsonNode source&&source.path("research").isObject()){
                var research=source.path("research");
                if(!Objects.equals(draft.productLineId(),research.path("projectId").asLong()))throw invalid("新品来源的产品已固定，不能将草稿改为其他产品；手机缺项可在本申请中补齐");
            }
            boolean research=researchSource||before!=null&&trustedResearch(before);
            if(before==null||!Objects.equals(before.get("productLineId"),draft.productLineId())||!Objects.equals(text(before.get("tipo")),text(form.get("tipo"))))codes.requireOnSaleProduct(draft.productLineId(),research?null:text(form.get("tipo")));
            Long phoneId=draft.phoneModelId(),codeId=draft.phoneCodeItemId();
            if(phoneId!=null){var phone=codes.references().phone(phoneId);if(!"enabled".equals(phone.get("status")))throw invalid("标准手机已停用");form.put("model",phone.get("modelName"));Long actual=phone.get("codeItemId")==null?null:((Number)phone.get("codeItemId")).longValue();if(codeId!=null&&!Objects.equals(actual,codeId))throw invalid("手机身份与编码不一致");codeId=actual;}
            var members=MoldEngineeringPlan.present(engineeringPlan)?MoldEngineeringPlan.phones(engineeringPlan):List.<Long>of();
            if(MoldEngineeringPlan.present(engineeringPlan)) {
                if(!members.isEmpty()) {
                    var phones=codes.references().requireEnabledModels(members);
                    String display=research?com.yuewei.plm.module.moldreference.PhoneDisplayNames.applicationModel(members.stream().map(phones::get).toList()):members.stream().map(member->Objects.toString(phones.get(member).get("modelName"),"")).collect(java.util.stream.Collectors.joining(" / "));
                    form.put("model",engineeringPlan.path("saveAsReusableCombination").asBoolean(false)
                        ?engineeringPlan.path("phoneCombinationName").asText():display);
                }
                if(phoneId!=null&&!members.contains(phoneId)&&!MoldEngineeringPlan.usesSourceMoldCodes(engineeringPlan))
                    throw invalid("编码基准手机不在本次适用范围内");
                var holes=new LinkedHashSet<String>();for(JsonNode spec:engineeringPlan.path("specifications")){String label=holeLabel(spec.path("holeType").asText());if(!label.isBlank())holes.add(label);}if(holes.size()==1)form.put("holeType",holes.iterator().next());
            }
            String intent=Objects.requireNonNullElse(text(draft.executionIntent()),"new");if(!Set.of("new","new_set","reuse","shared_existing").contains(intent))throw invalid("开模方式无效");
            if(MoldEngineeringPlan.present(engineeringPlan)) {
                String handling=engineeringPlan.path("handling").asText();
                if(!intent.equals("pending".equals(handling)?"new":handling))throw invalid("工程办理方式与申请执行方式不一致");
                Long anchor=engineeringPlan.hasNonNull("codePhoneModelId")?engineeringPlan.path("codePhoneModelId").asLong():null;
                if("shared_existing".equals(handling)){if(phoneId==null||!members.contains(phoneId)||anchor!=null&&!Objects.equals(phoneId,anchor))throw invalid("请从共模适用机型中选择本次审批标准手机");}
                else if(!Objects.equals(phoneId,anchor))throw invalid("申请编码基准须与明确选择的工程基准一致，不能用首个手机替代");
            }
            boolean explicit=Boolean.TRUE.equals(draft.newApplication())||Set.of("new_set","shared_existing").contains(intent);
            String executionReason=text(draft.executionReason()),requestId=text(draft.draftRequestId());
            validateExecutionRequest(intent,executionReason,explicit,requestId,id==null);
            if(id==null){var retried=requestDraft(requestId,phoneId,draft.productLineId());if(retried!=null){sameEngineeringReplay(retried,engineeringPlan);return sourceResult(retried,null,true,request);}}
            if(!explicit&&MoldEngineeringPlan.present(engineeringPlan)&&MoldEngineeringPlan.hasCompleteScope(engineeringPlan)) {
                var same=engineeringApplications(draft.productLineId(),engineeringPlan,id);
                if(!same.isEmpty()) {
                    var prior=same.get(0);if(id==null&&Objects.equals(MoldEngineeringPlan.normalize(json,MoldEngineeringPlan.from(prior)),engineeringPlan))return sourceResult(prior,null,true,request);
                    throw new BusinessException(40901,"该款式及规格已有重叠开模申请，请查看原申请；不能自动合并或重复新建");
                }
            }
            if(unknownResearchPhone){
                var pending=repo.jdbc().queryForList(MoldApplicationRepository.SELECT+" where a.deleted_flag=0 and a.product_line_id=? and a.phone_model_id is null and a.status='draft'"+(id==null?"":" and a.application_id<>"+id)+" order by a.application_id",draft.productLineId());
                if(!pending.isEmpty()){
                    var prior=require(((Number)pending.get(0).get("applicationId")).longValue(),false);
                    if(id==null)return sourceResult(prior,null,true,request);
                    throw new BusinessException(40901,"该新品已有待确定手机的申请，请继续原草稿并补齐实际机型，不能重复保存未确定机型的申请");
                }
            }
            if(phoneId!=null&&!MoldEngineeringPlan.present(engineeringPlan)){var existing=existingApplications(phoneId,draft.productLineId(),id);boolean molds=existingMolds(phoneId,draft.productLineId());
                if(!explicit&&!"reuse".equals(intent)&&!existing.isEmpty()){
                    if(id==null)return sourceResult(repo.view(existing.get(0)),null,true,request);
                    throw new BusinessException(40901,"已有同手机的申请，请继续已有申请；确需新增须明确选择新增套或重新开模并填写原因");
                }
                if(!explicit&&!"reuse".equals(intent)&&molds)throw new BusinessException(40901,"已有模具资料，请确认共模；需要新增实物时请选择新增套并填写原因");
            }
            if("shared_existing".equals(intent))moldSharing.resolvePlan(draft.productLineId(),engineeringPlan);
            else validateTargets(draft.productLineId(),phoneId,intent,draft.targetItemId(),draft.targetMoldSetId(),MoldEngineeringPlan.present(engineeringPlan)&&"new_set".equals(intent)?null:draft.targetProjectId(),false);
            Long applicationId=id;
            if(id==null)applicationId=repo.jdbc().queryForObject("insert into plm_mold_application(process_code,model,tipo,form_data,applicant_id,product_line_id,phone_code_item_id,phone_model_id,execution_intent,target_item_id,target_mold_set_id,target_project_id,execution_reason,new_application_requested,draft_request_id,created_by,updated_by) values(?,?,?,?::jsonb,?,?,?,?,?,?,?,?,?,?,?,?,?) returning application_id",Long.class,props.getProcessCode(),form.get("model"),form.get("tipo"),repo.json(form),actor.userId(),draft.productLineId(),codeId,phoneId,intent,draft.targetItemId(),draft.targetMoldSetId(),draft.targetProjectId(),executionReason,explicit,requestId==null?UUID.randomUUID().toString():requestId,actor.username(),actor.username());
            else {
                if("plm".equals(before.get("sourceSystem")))codes.supersedeDraftReservations(id,actor.username(),"草稿资料已修改，原编码预留须重新确认");
                repo.jdbc().update("update plm_mold_application set model=?,tipo=?,form_data=?::jsonb,product_line_id=?,phone_code_item_id=?,phone_model_id=?,execution_intent=?,target_item_id=?,target_mold_set_id=?,target_project_id=?,execution_reason=?,new_application_requested=?,generated_codes=null,version_no=version_no+1,updated_at=now(),updated_by=? where application_id=?",form.get("model"),form.get("tipo"),repo.json(form),draft.productLineId(),codeId,phoneId,intent,draft.targetItemId(),draft.targetMoldSetId(),draft.targetProjectId(),executionReason,explicit,actor.username(),id);
            }
            if(MoldEngineeringPlan.present(engineeringPlan))repo.jdbc().update("update plm_mold_application set source_snapshot_json=jsonb_set(coalesce(source_snapshot_json,'{}'::jsonb),'{engineeringPlan}',?::jsonb) where application_id=?",repo.json(engineeringPlan),applicationId);
            var evidence=new LinkedHashMap<String,Object>();evidence.put("form",form);evidence.put("executionIntent",intent);if(engineeringPlan!=null)evidence.put("engineeringPlan",engineeringPlan);
            audit("MOLD_APPLICATION_DRAFT_SAVE",applicationId,evidence,request,actor);migrateResearchDraft(applicationId,request);return responseRow(applicationId);
        });
    }
    private void sameEngineeringReplay(Map<String,Object> original,JsonNode plan) {
        if(MoldEngineeringPlan.present(plan)&&!Objects.equals(MoldEngineeringPlan.normalize(json,MoldEngineeringPlan.from(original)),plan))throw new BusinessException(40901,"同一草稿请求不能改变适用规格，请先核对原保存结果");
    }
    private List<Map<String,Object>> engineeringApplications(Long line,JsonNode plan,Long exclude) {
        if(line==null)return List.of();var args=new ArrayList<Object>();args.add(line);
        String where=" where a.deleted_flag=0 and a.product_line_id=? and ("+MoldApplicationBusinessStatus.SQL+") not in ('rejected','withdrawn','terminated')";
        if(exclude!=null){where+=" and a.application_id<>?";args.add(exclude);}
        var matches=repo.jdbc().queryForList(MoldApplicationRepository.SELECT+where+" order by a.application_id",args.toArray()).stream()
            .map(repo::view)
            .filter(application->!incompleteEngineeringDraft(application)&&MoldEngineeringPlan.overlaps(plan,application))
            .toList();
        if(matches.isEmpty())return matches;
        var ids=matches.stream().map(raw->((Number)raw.get("applicationId")).longValue()).toArray(Long[]::new);
        if(repo.jdbc().queryForObject("select count(*) from plm_mold_application a where a.application_id=any(?::bigint[]) and not ("+visible()+")",Long.class,(Object)ids)>0)throw new BusinessException(40901,"已有相关规格申请未获授权，请工程核对");
        return matches;
    }
    private static boolean incompleteEngineeringDraft(Map<String,Object> application) {
        if (!"draft".equals(application.get("status")) || application.get("instanceId") != null) return false;
        var plan = MoldEngineeringPlan.from(application);
        return MoldEngineeringPlan.present(plan) && !MoldEngineeringPlan.hasCompleteScope(plan);
    }
    List<Map<String,Object>> requireReferencedTargets(Map<String,Object> row,JsonNode plan) {
        if(!MoldEngineeringPlan.present(plan)||!"new_set".equals(plan.path("handling").asText()))return List.of();
        if(com.yuewei.plm.module.moldsharing.MoldShareMappingService.moldOnly(plan)){
            var matches=moldSharing.resolvePlan(((Number)row.get("productLineId")).longValue(),plan);
            for(var match:matches)if(!Objects.equals(match.get("itemId"),row.get("targetItemId"))||row.get("targetMoldSetId")!=null&&!Objects.equals(match.get("moldSetId"),row.get("targetMoldSetId")))throw invalid("加开须使用共模映射的原主档及来源套");
            return matches;
        }
        var matches=MoldEngineeringPlan.resolveReferenced(manufacturing,((Number)row.get("productLineId")).longValue(),plan);
        for(var match:matches) {
            if(!Objects.equals(match.get("itemId"),row.get("targetItemId"))||row.get("targetMoldSetId")!=null&&!Objects.equals(match.get("moldSetId"),row.get("targetMoldSetId")))throw invalid("加开所属主档或来源套与已确认工程关系不一致，请重新选择");
            if(!Boolean.TRUE.equals(match.get("sharedMaterial")))throw invalid("加开的制造物料仍待工程确认，不按客户手机生成另一套生产编码");
            if(row.get("targetProjectId")!=null&&!Objects.equals(match.get("manufacturingProductId"),row.get("targetProjectId")))throw invalid("加开关联的制造产品与原确认关系不一致");
        }
        return matches;
    }
    String codingModel(Map<String,Object> row) {
        if(isDingTalkNewProductMoldFlow(row)) {
            JsonNode form=row.get("form") instanceof JsonNode value?value:repo.node("{}");
            String moldMarking=text(form.path("moldMarking"));
            if(moldMarking!=null)return moldMarking;
        }
        if(!MoldEngineeringPlan.present(MoldEngineeringPlan.from(row))||row.get("phoneModelId")==null)return text(row.get("model"));
        long phone=((Number)row.get("phoneModelId")).longValue();return Objects.toString(codes.references().requireEnabledModels(List.of(phone)).get(phone).get("modelName"),"");
    }
    private void validateSubmissionTargets(Map<String,Object> row,JsonNode plan,Long project) {
        boolean referenced=MoldEngineeringPlan.present(plan)&&"new_set".equals(plan.path("handling").asText());
        requireReferencedTargets(row,plan);
        validateTargets((Long)row.get("productLineId"),(Long)row.get("phoneModelId"),Objects.toString(row.get("executionIntent"),"new"),(Long)row.get("targetItemId"),(Long)row.get("targetMoldSetId"),referenced?null:project,!referenced);
    }
    private void validateTargets(Long line,Long phone,String intent,Long item,Long set,Long project,boolean submitting){
        if(submitting&&phone==null)throw invalid("提交前请选择标准手机型号");
        if(item!=null){access.requireItem(item);var row=repo.jdbc().queryForMap("select product_line_id from plm_collaboration_item where item_id=?",item);if(line!=null&&!Objects.equals(row.get("product_line_id"),line))throw invalid("所选模具主档与产品线不一致");}
        if(set!=null){access.requireMold(set);if(item==null||repo.jdbc().queryForObject("select count(*) from plm_collaboration_mold_set where mold_set_id=? and item_id=? and deleted_flag=0",Long.class,set,item)!=1)throw invalid("原实物套不属于所选主档");}
        if(project!=null){access.requireProduct(project);var targets=repo.jdbc().queryForList("select parent_product_id,phone_model_member_id from plm_product p where product_id=? and deleted_flag=0 and "+ProjectRegistration.modelCandidateSql("p"),project);if(targets.size()!=1)throw invalid("请选择型号项目，不能用颜色 SKU 替代项目");var row=targets.get(0);if(!Objects.equals(row.get("parent_product_id"),line)||!Objects.equals(row.get("phone_model_member_id"),phone))throw invalid("目标项目的产品线或标准手机不一致");}
        if(submitting&&line!=null&&phone!=null&&project==null&&repo.jdbc().queryForObject("select count(*) from plm_product p where parent_product_id=? and phone_model_member_id=? and "+ProjectRegistration.modelCandidateSql("p")+" and deleted_flag=0",Long.class,line,phone)>0)throw invalid("已有同型号项目，请明确选择项目关联目标");
        if(submitting&&Set.of("new_set","reuse").contains(intent)&&item==null)throw invalid("提交前请选择已有模具主档");
        if(submitting&&"reuse".equals(intent)&&set==null)throw invalid("复用须选择原实物套");
        if("new".equals(intent)&&(item!=null||set!=null))throw invalid("新主档不能同时指定已有模具；请选择加开一套");
    }
    void assertResearchScope(Map<String,Object> row) {
        if(productDevelopment!=null)productDevelopment.assertMoldApplicationProductScope((Long)row.get("productLineId"));
        if(productDevelopment!=null&&row.get("sourceSnapshot") instanceof JsonNode source&&source.path("research").isObject()){
            var research=source.path("research");
            if(!Objects.equals(row.get("productLineId"),research.path("projectId").asLong()))throw invalid("新品来源的产品身份不一致，请回原项目核对");
            if(row.get("phoneModelId")==null&&submissionPolicy(row,repo.schema(effectiveProcess(row))).requiresStandardPhone())throw invalid("提交前请选择标准手机型号");
        }
    }
    public Map<String,Object> previewMoldCodes(Long applicationId,Draft draft,Long researchProjectId,Long researchVersion){
        createPermission();return buildCodePreview(applicationId,draft,researchProjectId,researchVersion).response();
    }
    private CodePreview buildCodePreview(Long applicationId,Draft input,Long researchProjectId,Long researchVersion){
        if(input==null)throw invalid("请填写本次开模申请后再预览编码");
        Map<String,Object> existing=null;
        boolean foundByRequestId=false;
        if(applicationId==null&&text(input.draftRequestId())!=null){
            existing=requestDraft(input.draftRequestId(),input.phoneModelId(),input.productLineId());
            if(existing!=null){applicationId=((Number)existing.get("applicationId")).longValue();foundByRequestId=true;ownDraft(existing);}
        }
        if(applicationId!=null){
            if(existing==null)existing=require(applicationId,false);
            ownDraft(existing);
            if((input.version()==null&&!foundByRequestId)
                ||(input.version()!=null&&((Number)existing.get("version")).longValue()!=input.version()))
                throw new BusinessException(40901,"申请已更新，请刷新后重新预览");
            if(existing.get("sourceSnapshot") instanceof JsonNode source&&source.path("research").isObject()){
                long sourceProject=source.path("research").path("projectId").asLong();
                if(researchProjectId!=null&&researchProjectId!=sourceProject)throw invalid("新品来源项目与申请不一致");
                researchProjectId=sourceProject;
                if(researchVersion==null&&source.path("research").path("workflowVersion").canConvertToLong())researchVersion=source.path("research").path("workflowVersion").asLong();
            }
        }
        Long productLineId=input.productLineId();
        if(productLineId==null&&existing!=null&&existing.get("productLineId") instanceof Number number)productLineId=number.longValue();
        if(productLineId==null)throw invalid("请先选择开模产品");
        if(researchProjectId!=null&&researchProjectId.longValue()!=productLineId.longValue())throw invalid("新品项目与申请产品线不一致");
        access.requireProduct(productLineId);
        if(researchProjectId!=null){
            if(researchVersion==null)throw invalid("新品项目资料版本缺失，请刷新后重试");
            if(productDevelopment==null)throw invalid("新品研发服务暂不可用，请稍后重试");
            productDevelopment.moldApplicationPreviewContext(researchProjectId,input.phoneModelId(),researchVersion);
        }

        JsonNode plan=MoldEngineeringPlan.normalize(json,input.engineeringPlan());
        var form=clean(input.form());
        String intent=Objects.requireNonNullElse(text(input.executionIntent()),plan==null?"new":plan.path("handling").asText("new"));
        if(!Set.of("new","new_set").contains(intent))throw invalid("当前办理方式不生成新模具编码");
        Long phoneModelId=plan!=null&&plan.hasNonNull("codePhoneModelId")?plan.path("codePhoneModelId").asLong():input.phoneModelId();
        Long phoneCodeItemId=input.phoneCodeItemId();
        if("new_set".equals(intent)){
            if(input.targetItemId()==null)throw invalid("加开一套须先选择并核对已有模具主档");
            if(input.targetMoldSetId()==null)throw invalid("加开一套须选择已核实的原实物套");
            long basePhoneId=resolveExistingMoldCodeBase(input.targetItemId(),input.targetMoldSetId(),productLineId);
            if(plan!=null&&plan.hasNonNull("codePhoneModelId")&&plan.path("codePhoneModelId").asLong()!=basePhoneId)throw invalid("加开一套的编码基准必须沿用已有模具原码");
            phoneModelId=basePhoneId;
            var enriched=plan==null?null:((com.fasterxml.jackson.databind.node.ObjectNode)plan.deepCopy());
            if(enriched!=null)enriched.put("codePhoneModelId",basePhoneId);
            plan=enriched;
        }
        if(phoneModelId==null)throw invalid("请先选择有 PLM 四位手机码的编码基准手机");
        var phone=codes.references().phone(phoneModelId);
        if(!"enabled".equals(phone.get("status")))throw invalid("编码基准手机已停用");
        Object actualCodeItem=phone.get("codeItemId");
        if(!(actualCodeItem instanceof Number))throw invalid("编码基准手机缺少 PLM 四位手机码");
        long actualCodeItemId=((Number)actualCodeItem).longValue();
        if(phoneCodeItemId!=null&&phoneCodeItemId.longValue()!=actualCodeItemId)throw invalid("编码基准手机与四位手机码不一致");
        phoneCodeItemId=actualCodeItemId;

        if(MoldEngineeringPlan.present(plan)){
            MoldEngineeringPlan.requireCoding(plan);
            if(!intent.equals(plan.path("handling").asText()))throw invalid("工程办理方式与申请执行方式不一致");
            if(!MoldEngineeringPlan.phones(plan).contains(phoneModelId)&&!MoldEngineeringPlan.usesSourceMoldCodes(plan))
                throw invalid("编码基准手机不属于本次适用范围");
            MoldEngineeringPlan.requireCombinationBaseMember(plan);
            if(plan.path("saveAsReusableCombination").asBoolean(false)){
                String name=text(plan.path("phoneCombinationName"));
                if(!Objects.equals(name,text(form.get("model")))&&text(form.get("moldMarking"))!=null
                    &&!DingTalkPhoneModelCombinationService.normalize(name).equals(DingTalkPhoneModelCombinationService.normalize(text(form.get("moldMarking")))))
                    throw invalid("PLM 申请型号或模具印字须与拟保存的组合印字一致");
                form.put("model",name);
                if(phoneCombinations==null)throw invalid("组合型号登记服务暂不可用，请稍后重试");
                phoneCombinations.validateRegistration(new DingTalkPhoneModelCombinationService.Registration(
                    productLineId,name,MoldEngineeringPlan.phones(plan),plan.path("codePhoneModelId").asLong(),
                    text(plan.path("phoneCombinationBasis")),access.actor().username()));
            }else{
                var members=codes.references().requireEnabledModels(MoldEngineeringPlan.phones(plan));
                String display=researchProjectId!=null
                    ?com.yuewei.plm.module.moldreference.PhoneDisplayNames.applicationModel(MoldEngineeringPlan.phones(plan).stream().map(members::get).toList())
                    :MoldEngineeringPlan.phones(plan).stream().map(id->Objects.toString(members.get(id).get("modelName"),"")).collect(java.util.stream.Collectors.joining(" / "));
                form.put("model",display);
            }
            requireReferencedTargets(previewTargetRow(productLineId,input),plan);
            var holes=new LinkedHashSet<String>();plan.path("specifications").forEach(spec->holes.add(spec.path("holeType").asText()));
            if(holes.size()==1)form.put("holeType",holeLabel(holes.iterator().next()));
        }else{
            form.put("model",Objects.toString(phone.get("modelName"),""));
        }
        String tipo=text(form.get("tipo"));
        Map<String,Object> config=researchProjectId==null?codes.config(tipo):codes.researchConfig(productLineId);
        if(!Objects.equals(((Number)config.get("productLineId")).longValue(),productLineId))throw invalid("审批类型配置的产品线与当前申请不一致");
        codes.requireOnSaleProduct(productLineId,researchProjectId==null?tipo:null);
        List<Map<String,Object>> product=repo.jdbc().queryForList("select product_name as \"productName\",product_specific_code as \"productSpecificCode\" from plm_product where product_id=? and product_type='product_line' and deleted_flag=0",productLineId);
        if(product.size()!=1)throw invalid("PLM 产品线不存在或已删除");
        if(!Objects.equals(text(product.get(0).get("productSpecificCode")),text(config.get("productSpecificCode"))))throw invalid("PLM 产品特定编码与开模配置不一致");
        var requestModel=Objects.toString(phone.get("modelName"),"");
        var codeRequest=new MoldApplicationCodes.Request("preview:"+Objects.toString(input.draftRequestId(),UUID.randomUUID().toString()),tipo,requestModel,
            phoneCodeItemId,applicationId,phoneModelId,null,null,null,false);
        Long newSetItemId="new_set".equals(intent)?input.targetItemId():null;
        long conflictApplicationId=applicationId==null?0:applicationId;
        var preview=codes.preview(codeRequest,config,plan,newSetItemId,input.targetMoldSetId(),conflictApplicationId);
        var fingerprintContext=new LinkedHashMap<String,Object>();
        fingerprintContext.put("form",form);fingerprintContext.put("productLineId",productLineId);fingerprintContext.put("phoneModelId",phoneModelId);
        fingerprintContext.put("phoneCodeItemId",phoneCodeItemId);fingerprintContext.put("executionIntent",intent);
        fingerprintContext.put("targetItemId",input.targetItemId());fingerprintContext.put("targetMoldSetId",input.targetMoldSetId());
        fingerprintContext.put("targetProjectId",input.targetProjectId());fingerprintContext.put("executionReason",input.executionReason());
        fingerprintContext.put("newApplication",input.newApplication());fingerprintContext.put("draftRequestId",input.draftRequestId());
        fingerprintContext.put("engineeringPlan",plan);fingerprintContext.put("researchProjectId",researchProjectId);
        fingerprintContext.put("researchVersion",researchVersion);fingerprintContext.put("configuration",config);
        var responseFingerprint=new LinkedHashMap<String,Object>(preview);responseFingerprint.put("productName",product.get(0).get("productName"));
        fingerprintContext.put("result",responseFingerprint);
        String fingerprint=codes.previewFingerprint(fingerprintContext);
        responseFingerprint.put("previewFingerprint",fingerprint);
        responseFingerprint.put("productName",product.get(0).get("productName"));
        responseFingerprint.put("materialCodes",((JsonNode)config.get("materials")).findValuesAsText("code"));
        responseFingerprint.put("holeTypeLabel",plan!=null&&plan.path("specifications").size()>0?holeLabel(plan.path("specifications").get(0).path("holeType").asText()):text(form.get("holeType")));
        var prepared=new Draft(json.valueToTree(form),productLineId,phoneCodeItemId,input.version(),phoneModelId,intent,input.targetItemId(),input.targetMoldSetId(),input.targetProjectId(),input.executionReason(),input.draftRequestId(),input.newApplication(),plan);
        return new CodePreview(prepared,plan,config,responseFingerprint,fingerprint,researchProjectId,researchVersion);
    }
    private Map<String,Object> previewTargetRow(Long productLineId,Draft draft){
        var row=new LinkedHashMap<String,Object>();row.put("productLineId",productLineId);row.put("targetItemId",draft.targetItemId());row.put("targetMoldSetId",draft.targetMoldSetId());return row;
    }
    private long resolveExistingMoldCodeBase(long itemId,long moldSetId,long productLineId){
        var rows=repo.jdbc().queryForList("select product_line_id as \"productLineId\",coalesce(nullif(engraved_code,''),phone_model_code) as \"engravedCode\" from plm_collaboration_item where item_id=? and deleted_flag=0",itemId);
        if(rows.size()!=1||((Number)rows.get(0).get("productLineId")).longValue()!=productLineId)throw invalid("加开主档与产品线不一致");
        var sets=repo.jdbc().queryForList("select mold_set_id from plm_collaboration_mold_set where mold_set_id=? and item_id=? and deleted_flag=0",moldSetId,itemId);
        if(sets.size()!=1)throw invalid("加开选择的原实物套不属于所选模具主档");
        String original=text(rows.get(0).get("engravedCode"));
        String phoneCode=original!=null&&original.matches("[0-9]{4}")?original:null;
        if(original!=null&&!original.matches("[0-9]{4}"))try{phoneCode=com.yuewei.plm.common.util.ProductBusinessCodeGenerator.moldPhoneCode(original);}catch(BusinessException incomplete){phoneCode=null;}
        var partCodes=repo.jdbc().queryForList("""
            select coalesce(nullif(upper(btrim(catalog.mold_code)),''),
                            nullif(upper(btrim(part.original_mold_code)),''),
                            nullif(upper(btrim(inventory.inventory_code)),'')) as "moldCode"
              from plm_collaboration_mold_set set_row
              join plm_collaboration_mold_part part on part.mold_set_id=set_row.mold_set_id
              left join plm_product_mold_code catalog on catalog.product_mold_code_id=part.product_mold_code_id and catalog.deleted_flag=0
              left join plm_inventory inventory on inventory.inventory_id=part.inventory_id
             where set_row.mold_set_id=? and set_row.item_id=? and set_row.deleted_flag=0
             order by part.part_type
            """,moldSetId,itemId);
        var partPhoneCodes=new TreeSet<String>();
        for(var part:partCodes){String code=text(part.get("moldCode"));if(com.yuewei.plm.common.util.ProductBusinessCodeGenerator.isCompleteMoldCode(code))partPhoneCodes.add(com.yuewei.plm.common.util.ProductBusinessCodeGenerator.moldPhoneCode(code));}
        if(partPhoneCodes.size()>1)throw invalid("所选原实物套的 PC/TPU 原刻码对应不同手机基准，不能作为同一模具加开");
        if(phoneCode==null&&!partPhoneCodes.isEmpty())phoneCode=partPhoneCodes.first();
        if(phoneCode!=null&&!partPhoneCodes.isEmpty()&&!partPhoneCodes.contains(phoneCode))throw invalid("模具主档原刻手机码与所选实物套的部件编码不一致");
        if(phoneCode==null||!phoneCode.matches("[0-9]{4}"))throw invalid("已有模具主档原刻手机码待核对，不能选择新的编码基准");
        var phones=repo.jdbc().queryForList("""
            select member.id as \"phoneModelId\" from plm_phone_model_member member
              join plm_code_item code on code.code_item_id=member.code_item_id and code.code_type='phone_model'
              join plm_phone_brand brand on brand.id=member.brand_id
             where code.code_value=? and member.status='enabled' and member.deleted_flag=0
               and code.status='enabled' and code.deleted_flag=0 and brand.status='enabled' and brand.deleted_flag=0
             order by member.id
            """,phoneCode);
        if(phones.size()!=1)throw invalid("已有模具原刻手机码没有唯一对应的 PLM 手机身份，请先核对手机资料");
        return ((Number)phones.get(0).get("phoneModelId")).longValue();
    }
    private Draft draftFromApplication(Map<String,Object> row){
        return new Draft((JsonNode)row.get("form"),(Long)row.get("productLineId"),(Long)row.get("phoneCodeItemId"),
            ((Number)row.get("version")).longValue(),(Long)row.get("phoneModelId"),Objects.toString(row.get("executionIntent"),"new"),
            (Long)row.get("targetItemId"),(Long)row.get("targetMoldSetId"),(Long)row.get("targetProjectId"),text(row.get("executionReason")),
            text(row.get("draftRequestId")),Boolean.TRUE.equals(row.get("newApplication")),MoldEngineeringPlan.from(row));
    }
    public Map<String,Object> confirmMoldCodeReservation(Long applicationId,Draft draft,String previewFingerprint,
                                                          Long researchProjectId,Long researchVersion,HttpServletRequest request){
        createPermission();if(text(previewFingerprint)==null)throw invalid("请先预览模具编码，再确认预留");var actor=access.actor();
        return tx().execute(status->{
            if(applicationId!=null){var initial=require(applicationId,false);lockPhones((Long)initial.get("phoneModelId"));lockResearchProject(initial);}
            var before=buildCodePreview(applicationId,draft,researchProjectId,researchVersion);
            if(!before.fingerprint().equals(previewFingerprint))throw new BusinessException(40901,"申请资料或编码配置已变化，请重新预览并确认");
            if(!Boolean.TRUE.equals(before.response().get("available")))throw new BusinessException(40901,String.join("；",(List<String>)before.response().get("conflicts")));
            Map<String,Object> saved;
            if(applicationId!=null)saved=save(applicationId,before.draft(),request,before.plan(),false);
            else if(before.researchProjectId()!=null){
                String requestId=text(before.draft().draftRequestId());
                saved=startFromResearch(new ResearchDraft(before.researchProjectId(),before.draft().phoneModelId(),requestId,before.researchVersion(),before.draft()),request);
            }else saved=save(null,before.draft(),request,before.plan(),false);
            if(!(saved.get("applicationId") instanceof Number id))throw invalid("保存申请草稿失败，未返回申请编号");
            long savedId=id.longValue();var current=repo.row(savedId,true);ownDraft(current);
            var currentPreview=buildCodePreview(savedId,draftFromApplication(current),before.researchProjectId(),before.researchVersion());
            if(!currentPreview.fingerprint().equals(previewFingerprint))throw new BusinessException(40901,"保存后申请资料或编码配置与预览不同，草稿未更改；请重新预览确认");
            var activeReservations=repo.jdbc().queryForList("select response::text as response from plm_mold_code_reservation where application_id=? and reservation_state='active' order by created_at desc,request_id for update",savedId);
            if(!activeReservations.isEmpty()){
                if(activeReservations.size()!=1)throw new BusinessException(40901,"该草稿存在多条有效模具编码预留，请核对后再操作");
                var activeReservation=json.convertValue(repo.node(activeReservations.get(0).get("response")),new TypeReference<Map<String,Object>>(){});
                // JSON can deserialize small IDs as Integer, while the preview uses Long.
                for(String field:List.of("productLineId","phoneModelId","phoneCodeItemId")){
                    if(activeReservation.get(field) instanceof Integer value)activeReservation.put(field,value.longValue());
                }
                String activeCodes=text(activeReservation.get("generatedCodes"));
                requireReservedCodesMatchPreview(currentPreview.response(),activeReservation);
                codes.requireActiveReservation(savedId,activeCodes);
                return detail(savedId);
            }
            // The confirmed add-on targets are already saved on the draft. The legacy arguments denote reuse.
            var reserved=reserve(savedId,((Number)current.get("version")).longValue(),currentPreview.draft().phoneModelId(),
                null,null,null,currentPreview.fingerprint(),request);
            if(currentPreview.plan()!=null&&currentPreview.plan().path("saveAsReusableCombination").asBoolean(false)){
                long line=((Number)currentPreview.config().get("productLineId")).longValue();
                String name=text(currentPreview.plan().path("phoneCombinationName"));
                String basis=text(currentPreview.plan().path("phoneCombinationBasis"));
                var combination=phoneCombinations.register(new DingTalkPhoneModelCombinationService.Registration(line,name,
                    MoldEngineeringPlan.phones(currentPreview.plan()),currentPreview.plan().path("codePhoneModelId").asLong(),basis,actor.username()));
                var metadata=Map.of("phoneModelGroup",combination.snapshot());
                int updated=repo.jdbc().update("update plm_mold_code_reservation set response=response||?::jsonb where application_id=? and reservation_state='active' and response->>'generatedCodes'=?",repo.json(metadata),savedId,reserved.get("generatedCodes"));
                if(updated!=1)throw invalid("编码预留已变化，组合关系未能关联，请刷新后核对");
                repo.jdbc().update("update plm_mold_application set execution_resolution_json=jsonb_set(coalesce(execution_resolution_json,'{}'::jsonb),'{phoneModelCombination}',?::jsonb,true) where application_id=? and deleted_flag=0",repo.json(combination.snapshot()),savedId);
                audit("MOLD_APPLICATION_PHONE_COMBINATION_REGISTER",savedId,combination.snapshot(),request,actor);
            }
            return detail(savedId);
        });
    }
    public Map<String,Object> reserve(long id,long version,HttpServletRequest request){
        throw invalid("请先预览模具编码，再确认预留");
    }
    public Map<String,Object> reserve(long id,long version,Long phoneModelId,Long itemId,Long moldSetId,String compatibilityDigest,HttpServletRequest request){
        throw invalid("请先预览模具编码，再确认预留");
    }
    public Map<String,Object> reserve(long id,long version,Long phoneModelId,Long itemId,Long moldSetId,String compatibilityDigest,String previewFingerprint,HttpServletRequest request){
        createPermission();if(text(previewFingerprint)==null)throw invalid("请先预览模具编码，再确认预留");var actor=access.actor();return tx().execute(tx->{var original=require(id,false);lockPhones(phoneModelId,(Long)original.get("phoneModelId"));lockResearchProject(original);var row=require(id,true);ownDraft(row);if(((Number)row.get("version")).longValue()!=version)throw new BusinessException(40901,"申请已更新，请刷新");
            if("shared_existing".equals(row.get("executionIntent")))throw invalid("共模申请不预留新实物模具编码；审批和工程确认后生成机型映射码");
            assertResearchScope(row);
            Long researchProject=null,researchVersion=null;
            if(row.get("sourceSnapshot") instanceof JsonNode source&&source.path("research").isObject()){
                researchProject=source.path("research").path("projectId").asLong();researchVersion=source.path("research").path("workflowVersion").asLong();
            }
            var currentPreview=buildCodePreview(id,draftFromApplication(row),researchProject,researchVersion);
            if(!currentPreview.fingerprint().equals(previewFingerprint))throw new BusinessException(40901,"申请资料或编码配置已变化，请重新预览并确认");
            if(!Boolean.TRUE.equals(currentPreview.response().get("available")))throw new BusinessException(40901,String.join("；",(List<String>)currentPreview.response().get("conflicts")));
            var plan=MoldEngineeringPlan.from(row);MoldEngineeringPlan.requireCoding(plan);
            requireReferencedTargets(row,plan);
            if(MoldEngineeringPlan.present(plan)&&(itemId!=null||moldSetId!=null||compatibilityDigest!=null))throw invalid("结构化工程申请须使用已确认的制造关系，不能从旧单手机入口改变沿用对象");
            if(MoldEngineeringPlan.present(plan)&&!"reuse".equals(plan.path("handling").asText())&&phoneModelId!=null&&phoneModelId!=plan.path("codePhoneModelId").asLong())throw invalid("正式预留须使用工程确认的制造编码基准，不取所选手机首项");
            if(phoneModelId==null&&row.get("phoneModelId")==null)throw invalid("预留正式模具编码前请选择标准手机型号");
            boolean research=researchProject!=null;
            codes.requireOnSaleProduct((Long)row.get("productLineId"),research?null:text(row.get("tipo")));
            Map<String,Object> config=research?codes.researchConfig((Long)row.get("productLineId")):codes.config(text(row.get("tipo")));
            if(!Objects.equals(((Number)config.get("productLineId")).longValue(),((Number)row.get("productLineId")).longValue()))throw invalid("开模配置与新品产品线不一致，不能改变来源产品");
            Long chosen=phoneModelId==null?(Long)row.get("phoneModelId"):phoneModelId;
            checkExistingExecution(chosen,(Long)row.get("productLineId"),id,Objects.toString(row.get("executionIntent"),"new"),Boolean.TRUE.equals(row.get("newApplication"))||moldSetId!=null);
            Long selectedPhone=phoneModelId==null?(Long)row.get("phoneModelId"):phoneModelId;
            var codeRequest=new MoldApplicationCodes.Request("application:"+id+":"+version,text(row.get("tipo")),codingModel(row),(Long)row.get("phoneCodeItemId"),id,selectedPhone,itemId,moldSetId,compatibilityDigest);
            Map<String,Object> r;
            if(research){var materialCodes=new ArrayList<String>();((JsonNode)config.get("materials")).forEach(material->materialCodes.add(material.path("code").asText()));r=codes.reserveResearch(codeRequest,(Long)row.get("productLineId"),materialCodes,actor.username(),"new_set".equals(row.get("executionIntent"))?(Long)row.get("targetItemId"):null,"new_set".equals(row.get("executionIntent"))?(Long)row.get("targetMoldSetId"):null);}
            else r=codes.reserve(codeRequest,actor.username(),"new_set".equals(row.get("executionIntent"))?(Long)row.get("targetItemId"):null,"new_set".equals(row.get("executionIntent"))?(Long)row.get("targetMoldSetId"):null);
            requireReservedCodesMatchPreview(currentPreview.response(),r);
            repo.jdbc().update("update plm_mold_application set generated_codes=?,phone_code_item_id=?,product_line_id=?,phone_model_id=coalesce(?,phone_model_id),execution_intent=case when ? then 'reuse' else execution_intent end,target_item_id=coalesce(?,target_item_id),target_mold_set_id=coalesce(?,target_mold_set_id),version_no=version_no+1,updated_at=now() where application_id=?",r.get("generatedCodes"),r.get("phoneCodeItemId"),r.get("productLineId"),phoneModelId,moldSetId!=null,itemId,moldSetId,id);
            audit("MOLD_APPLICATION_CODES_RESERVE",id,r,request,actor);return responseRow(id);});
    }
    private void requireReservedCodesMatchPreview(Map<String,Object> preview,Map<String,Object> reservation){
        boolean matches=Objects.equals(preview.get("productLineId"),reservation.get("productLineId"))
            &&Objects.equals(preview.get("productSpecificCode"),reservation.get("productSpecificCode"))
            &&Objects.equals(preview.get("phoneModelId"),reservation.get("phoneModelId"))
            &&Objects.equals(preview.get("phoneCodeItemId"),reservation.get("phoneCodeItemId"))
            &&Objects.equals(preview.get("phoneModelCode"),reservation.get("phoneModelCode"))
            &&Objects.equals(preview.get("generatedCodes"),reservation.get("generatedCodes"))
            &&Objects.equals(preview.get("codeRuleVersion"),reservation.get("codeRuleVersion"))
            &&Objects.equals(preview.get("holeType"),reservation.get("holeType"))
            &&samePreviewMaterials(preview.get("materials"),reservation.get("moldCodes"));
        if(!matches)throw new BusinessException(40901,"最终编码与已确认的预览不一致，预留已回滚；请重新预览确认");
    }
    private boolean samePreviewMaterials(Object previewValue,Object reservationValue){
        if(!(previewValue instanceof List<?> previewMaterials)||!(reservationValue instanceof List<?> reservedMaterials)
            ||previewMaterials.isEmpty()||previewMaterials.size()!=reservedMaterials.size())return false;
        for(int index=0;index<previewMaterials.size();index++){
            if(!(previewMaterials.get(index) instanceof Map<?,?> preview)||!(reservedMaterials.get(index) instanceof Map<?,?> reserved))return false;
            for(String field:List.of("code","materialCode","partType"))
                if(!Objects.equals(preview.get(field),reserved.get(field)))return false;
        }
        return true;
    }
    public Map<String,Object> releaseMoldCodes(long id,long version,String reason,HttpServletRequest request){
        createPermission();if(text(reason)==null)throw invalid("请填写释放预留的原因");var actor=access.actor();return tx().execute(tx->{
            var initial=require(id,false);lockPhones((Long)initial.get("phoneModelId"));lockResearchProject(initial);var row=require(id,true);ownDraft(row);
            if(((Number)row.get("version")).longValue()!=version)throw new BusinessException(40901,"申请已更新，请刷新后再释放编码");
            if(!deletableDraft(row))
                throw invalid("已提交、提交结果待核对或已建档的申请不能直接释放模具编码");
            int released=codes.releaseDraftReservations(id,actor.username(),reason.trim());
            if(released==0)throw invalid("此申请没有有效的编码预留可释放");
            repo.jdbc().update("update plm_mold_application set generated_codes=null,version_no=version_no+1,updated_at=now(),updated_by=? where application_id=?",actor.username(),id);
            audit("MOLD_APPLICATION_CODES_RELEASE",id,Map.of("releasedRequests",released,"reason",reason.trim()),request,actor);return detail(id);
        });
    }
    public Map<String,Object> upload(long id,String category,MultipartFile file,HttpServletRequest request){createPermission();var actor=access.actor();return tx().execute(tx->{var r=lockEditableDraft(id);long attachment=media.upload(id,category,file,actor.username());repo.jdbc().update("update plm_mold_application set version_no=version_no+1,updated_at=now() where application_id=?",id);audit("MOLD_APPLICATION_UPLOAD",id,Map.of("attachmentId",attachment),request,actor);return detail(id);});}
    public Map<String,Object> upload(long id,String category,MultipartFile file,String selection,HttpServletRequest request){createPermission();var actor=access.actor();return tx().execute(tx->{lockEditableDraft(id);long attachment=media.upload(id,category,file,actor.username(),selection);repo.jdbc().update("update plm_mold_application set version_no=version_no+1,updated_at=now() where application_id=?",id);audit("MOLD_APPLICATION_UPLOAD",id,Map.of("attachmentId",attachment),request,actor);return detail(id);});}
    public Map<String,Object> selectFiles(long id,List<MoldApplicationMedia.Selection> selections,HttpServletRequest request){createPermission();if(selections==null||selections.isEmpty()||selections.size()>50)throw invalid("每次请选择1至50个文件");var actor=access.actor();return tx().execute(tx->{lockEditableDraft(id);for(var s:selections)media.select(id,s,actor.username());repo.jdbc().update("update plm_mold_application set version_no=version_no+1 where application_id=?",id);audit("MOLD_APPLICATION_FILE_SELECTION",id,selections,request,actor);return detail(id);});}
    public Map<String,Object> discardSelection(long id,long attachment,HttpServletRequest request){createPermission();var actor=access.actor();return tx().execute(tx->{lockEditableDraft(id);media.discardSelection(id,attachment);repo.jdbc().update("update plm_mold_application set version_no=version_no+1 where application_id=?",id);audit("MOLD_APPLICATION_SELECTION_DISCARD",id,Map.of("attachmentId",attachment),request,actor);return detail(id);});}
    public byte[] download(long id,long attachment){var row=require(id,false);requireApplicationProducts(row);access.requireFile(attachment);media.requireResearchFileAccess(id,attachment,access);return media.bytes(id,attachment);}
    public void saveConfig(String tipo,long line,String prefix,List<Map<String,String>> materials,Long version,HttpServletRequest request){integrationWrite();access.requireUnscoped("collaboration:view");if(controls(repo.schema(props.getProcessCode()),json).stream().filter(c->"tipo".equals(c.get("key"))).noneMatch(c->((List<?>)c.get("options")).contains(tipo)))throw invalid("Tipo 不在当前钉钉模板中");var actor=access.actor();tx().executeWithoutResult(tx->{codes.saveConfig(tipo,line,prefix,materials,version,actor.username());audit("MOLD_APPLICATION_CONFIG_SAVE",0,Map.of("tipo",tipo,"productLineId",line,"productSpecificCode",prefix,"materials",materials),request,actor);});}
    public Map<String,Object> submit(long id,Submit input,HttpServletRequest request){
        createPermission();var actor=access.actor();if(!props.isWriteEnabled()||!props.getAllowedSubmitters().contains(actor.userId()))throw new BusinessException(40103,"该账号尚未启用钉钉提交");
        if(!input.confirmFormal())throw invalid("请确认将提交到正式钉钉审批");
        var current=require(id,false);if(current.get("instanceId")!=null)return detail(id);boolean sharedRequest="shared_existing".equals(current.get("executionIntent"));
        if("reuse".equals(current.get("executionIntent")))throw invalid("沿用已有模具请由工程确认关联，不发起新的开模审批");
        if("new_set".equals(current.get("executionIntent"))&&!MoldEngineeringPlan.present(MoldEngineeringPlan.from(current)))throw invalid("加开一套前请补齐明确的工程规格及原制造关系，不能从旧单手机申请生成另一套生产编码");
        MoldEngineeringPlan.requireHoles(MoldEngineeringPlan.from(current),json.convertValue(current.get("form"),new TypeReference<Map<String,Object>>(){}));
        assertResearchScope(current);
        codes.requireOnSaleProduct((Long)current.get("productLineId"),props.getResearchProcessCode().equals(storedProcess(current))?null:text(current.get("tipo")));
        var identity=repo.jdbc().queryForList("select dingtalk_user_id from plm_pilot_account where user_id=?",actor.userId());
        if(identity.size()!=1||text(identity.get(0).get("dingtalk_user_id"))==null)throw invalid("请管理员先绑定真实钉钉UserID");
        String uid=identity.get(0).get("dingtalk_user_id").toString();var user=client.user(uid);var departments=new ArrayList<Long>();user.path("dept_id_list").forEach(d->departments.add(d.asLong()));
        Long dept=input.departmentId();if(dept==null&&departments.size()==1)dept=departments.get(0);if(dept==null||!departments.contains(dept))throw invalid("请确认发起人在钉钉中的所属部门");
        final long departmentId=dept;String process=storedProcess(current);if(!process.equals(effectiveProcess(current)))throw invalid("新品草稿将使用新产品流程，请先保存草稿后提交");var schema=client.schema(process);repo.saveSchema(process,schema);
        var templateControls = controls(schema, json);
        if(templateControls.stream().noneMatch(control->"holeType".equals(control.get("key"))))throw invalid("当前钉钉模板尚未映射孔型字段，请先调整并核对模板；申请草稿保留");
        var prepared=tx().execute(tx->{lockPhones((Long)current.get("phoneModelId"));lockResearchProject(current);var row=require(id,true);ownDraft(row);if(((Number)row.get("version")).longValue()!=input.version())throw new BusinessException(40901,"申请已更新，请刷新后提交");
            assertResearchScope(row);
            codes.requireOnSaleProduct((Long)row.get("productLineId"),props.getResearchProcessCode().equals(storedProcess(row))?null:text(row.get("tipo")));
            String intent=Objects.toString(row.get("executionIntent"),"new");boolean shared=sharedRequest;boolean explicit=Boolean.TRUE.equals(row.get("newApplication"))||Set.of("new_set","shared_existing").contains(intent);
            validateExecutionRequest(intent,text(row.get("executionReason")),explicit,null,false);
            var engineeringPlan=MoldEngineeringPlan.from(row);
            if(shared){if(!MoldEngineeringPlan.present(engineeringPlan)||!"shared_existing".equals(engineeringPlan.path("handling").asText()))throw invalid("共模申请缺少已保存的共模方案");moldSharing.resolvePlan((Long)row.get("productLineId"),engineeringPlan);}
            if(MoldEngineeringPlan.present(engineeringPlan)) {if(!explicit&&!engineeringApplications((Long)row.get("productLineId"),engineeringPlan,id).isEmpty())throw new BusinessException(40901,"申请规格与已有有效申请重叠，请先核对原单");}
            else checkExistingExecution((Long)row.get("phoneModelId"),(Long)row.get("productLineId"),id,intent,explicit);
            var policy=submissionPolicy(row,schema);
            boolean researchV2NewMold="research".equals(policy.mode())&&engineeringPlan!=null
                &&engineeringPlan.path("codeRuleVersion").asInt()==2&&Set.of("new","new_set").contains(intent);
            String researchMoldCodes=null;
            if(researchV2NewMold){
                researchMoldCodes=text(row.get("generatedCodes"));
                if(!hasValidCodes(researchMoldCodes))throw invalid("请先预览并确认 PLM 模具编码预留");
                codes.requireActiveReservation(id,researchMoldCodes);
                var researchConfig=codes.researchConfig(((Number)row.get("productLineId")).longValue());
                if(!codes.validateV2(id,researchMoldCodes,engineeringPlan,researchConfig))throw invalid("新品模具编码或工程方案已变化，请重新预览并确认");
            }
            var form=json.convertValue(row.get("form"),new TypeReference<Map<String,Object>>(){});
            MoldEngineeringPlan.requireHoles(engineeringPlan,form);form=MoldEngineeringPlan.withScope(form,engineeringPlan);
            if(MoldEngineeringPlan.present(engineeringPlan)&&engineeringPlan.path("specifications").findValuesAsText("holeType").stream().distinct().count()>1)throw invalid("多孔型规格需先完成钉钉明细字段映射，不使用单一孔型冒充全部规格");
            MoldEngineeringPlan.mapTemplateHole(form,templateControls);
            if(text(row.get("executionReason"))!=null)form.put("remark",Objects.toString(form.get("remark"),"")+"\n新增或重新开模原因："+row.get("executionReason"));
            for(String key:process.equals(props.getResearchProcessCode())?List.of("productName","model","expectedDeliveryDate"):List.of("model","tipo","expectedDeliveryDate"))if(text(form.get(key))==null)throw invalid("请完善"+(process.equals(props.getResearchProcessCode())?"产品名、型号和期望交期":"型号、Tipo和期望交期"));
            if("research".equals(policy.mode())) {
                if(!MoldEngineeringPlan.usesSourceMoldCodes(engineeringPlan)&&row.get("targetProjectId")!=null
                    &&!Objects.equals(row.get("targetProjectId"),row.get("productLineId")))
                    throw invalid("新品开模继续关联原新品项目，不能改为其他项目");
                if(Set.of("new_set","reuse").contains(intent))validateSubmissionTargets(row,engineeringPlan,null);
                if(!process.equals(props.getResearchProcessCode())&&!policy.allowedTipos().contains(text(form.get("tipo"))))throw invalid("请选择当前钉钉模板中未映射其他产品的真实Tipo，不能用其他款式代替新品");
                if(researchMoldCodes!=null)form.put("generatedCodes",researchMoldCodes);
                else form.remove("generatedCodes");
                form.remove("informationComplete");if(process.equals(props.getResearchProcessCode()))form.remove("tipo");
                var source=(com.fasterxml.jackson.databind.node.ObjectNode)((JsonNode)row.get("sourceSnapshot")).deepCopy();
                var submission=source.putObject("researchSubmission").put("mode","research")
                    .put("projectId",((Number)row.get("productLineId")).longValue()).put("submittedAt",OffsetDateTime.now().toString());
                if(researchMoldCodes!=null)submission.put("generatedCodes",researchMoldCodes);
                repo.jdbc().update("update plm_mold_application set source_snapshot_json=?::jsonb where application_id=?",repo.json(source),id);
            } else if(shared) {
                form.remove("generatedCodes");form.remove("informationComplete");
                form.put("remark",Objects.toString(form.get("remark"),"")+"\n共用已有实体模具；映射编码待审批通过并经工程确认后生成。实体模具不得新增实物套。\n");
            } else {
            form.put("generatedCodes",row.get("generatedCodes"));form.put("informationComplete","点击生成编码");
            if(text(form.get("generatedCodes"))==null)throw invalid("请完善型号、Tipo、交期并生成编码");
            var config=codes.config(text(row.get("tipo")));if(!Objects.equals(config.get("productLineId"),row.get("productLineId")))throw invalid("产品线配置已改变，请重新生成编码");
            if(row.get("phoneCodeItemId")==null||!hasValidCodes(text(row.get("generatedCodes"))))throw invalid("请重新生成有效模具编码");
            codes.requireActiveReservation(id,text(row.get("generatedCodes")));
            var phone=repo.jdbc().queryForList("select code_value from plm_code_item where code_item_id=? and code_type='phone_model' and status='enabled' and deleted_flag=0",row.get("phoneCodeItemId"));if(phone.size()!=1)throw invalid("手机型号编码已改变或停用，请重新选择");
            var expected=new HashSet<String>();for(var material:(JsonNode)config.get("materials"))expected.add("M"+config.get("productSpecificCode")+material.path("code").asText()+phone.get(0).get("code_value"));
            if(!codes.validateV2(id,text(row.get("generatedCodes")),engineeringPlan,config)) {
            var reserved=codes.reservedCompatibility(id,text(row.get("generatedCodes")));
            if(reserved!=null){var compatible=codes.references().requireCompatibility(((Number)row.get("productLineId")).longValue(),((Number)reserved.get("phoneModelId")).longValue(),((Number)reserved.get("itemId")).longValue(),((Number)reserved.get("moldSetId")).longValue(),reserved.get("compatibilityDigest").toString());var actual=new HashSet<String>();for(var part:(JsonNode)compatible.get("parts"))actual.add(part.path("code").asText());if(!actual.equals(new HashSet<>(MoldApplicationForms.codes(text(row.get("generatedCodes"))))))throw invalid("原部件刻码已变化，请重新核对");}
            else {var newSet=codes.reservedNewSet(id,text(row.get("generatedCodes")));if(newSet!=null){var currentMaster=repo.jdbc().queryForMap("select coalesce(nullif(engraved_code,''),phone_model_code) as code,product_line_id from plm_collaboration_item where item_id=? and deleted_flag=0",newSet.get("itemId"));if(!Objects.equals(((Number)newSet.get("itemId")).longValue(),row.get("targetItemId"))||!Objects.equals(newSet.get("engravedCode"),currentMaster.get("code"))||!Objects.equals(((Number)newSet.get("productLineId")).longValue(),currentMaster.get("product_line_id")))throw invalid("加开主档原刻码已变化，请重新预留核对");expected.clear();for(var material:(JsonNode)config.get("materials"))expected.add("M"+config.get("productSpecificCode")+material.path("code").asText()+currentMaster.get("code"));}if(!expected.equals(new HashSet<>(MoldApplicationForms.codes(text(row.get("generatedCodes"))))))throw invalid("产品线或材质配置已改变，请重新生成编码");}
            }
            if(!shared)validateSubmissionTargets(row,engineeringPlan,(Long)row.get("targetProjectId"));
            }
            if(text(form.get("generatedCodes"))!=null&&generatedCodesComponentId(templateControls)==null)
                throw invalid("当前钉钉模板须有唯一的「生成的编码」文本字段，请核对模板后再提交，申请草稿保留");
            media.requireResearchFileAccess(id,null,access);
            var files=media.internal(id);var missing=missingSubmission(form,files,schema,json,Set.of("research","shared_existing").contains(policy.mode()));if(!missing.isEmpty())throw invalid("送审还缺："+String.join("、",missing));
            if(files.stream().anyMatch(f->!"downloaded".equals(f.get("download_status"))))throw invalid("所选图片或附件尚未归档完成");
            String key=UUID.randomUUID().toString();repo.jdbc().update("update plm_mold_application set status='submitting',provisioning_status='pending',submission_key=?,schema_version=?,schema_snapshot=?::jsonb,originator_user_id=?,originator_name=?,department_id=?,version_no=version_no+1,updated_at=now() where application_id=?",key,schema.path("gmtModified").asText(),repo.json(schema),uid,user.path("name").asText(actor.displayName()),departmentId,id);
            audit("MOLD_APPLICATION_SUBMIT_START",id,Map.of("requestId",key),request,actor);return Map.of("form",form,"key",key);
        });
        boolean createStarted=false;String confirmedInstance=null;
        try {
            @SuppressWarnings("unchecked") var form=(Map<String,Object>)prepared.get("form");
            var research=((JsonNode)current.get("sourceSnapshot"));
            if(research!=null&&research.path("research").isObject()){
                var source=productDevelopment.redactMoldApplicationSource(json.convertValue(research.path("research"),new TypeReference<Map<String,Object>>(){}));
                if(Boolean.TRUE.equals(source.get("restricted"))||Boolean.TRUE.equals(source.get("suppliersRestricted")))throw invalid("新品来源或供应商资料未获授权，请由原项目工程人员核对后提交");
                mapResearchRemarkHeading(form, source, templateControls);
                String suppliers=researchSuppliers(source);if(!suppliers.isBlank())form.put("remark",Objects.toString(form.get("remark"),"")+"\n"+suppliers);
            }
            String remark=Objects.toString(form.get("remark"),"").replaceAll("\\s*\\[PLM-ID:[a-f0-9-]+\\]","");
            form.put("remark",remark+"\n[PLM-ID:"+prepared.get("key")+"]");
            dingFiles.fillForm(id,uid,form);
            List<Map<String,String>> values=new ArrayList<>();for(var control:templateControls) {
                String key=control.get("key").toString();String value=text(form.get(key));
                if(Boolean.TRUE.equals(control.get("required"))&&value==null&&!(sharedRequest&&Set.of("generatedCodes","informationComplete").contains(key)))throw invalid("钉钉模板必填字段未填写："+control.get("label")+"；请按真实业务完善，编码待定时须使用支持新品研发的原审批模板");
                if(value!=null){if(!((List<?>)control.get("options")).isEmpty()&&!((List<?>)control.get("options")).contains(value))throw invalid("下拉选项已变化，请刷新表单");values.add(Map.of("id",control.get("id").toString(),"name",control.get("label").toString(),"value",value));}
            }
            var payload=new LinkedHashMap<String,Object>();payload.put("originatorUserId",uid);payload.put("processCode",process);payload.put("deptId",dept);payload.put("formComponentValues",values);
            repo.jdbc().update("update plm_mold_application set submission_snapshot=?::jsonb where application_id=?",repo.json(payload),id);
            createStarted=true;String instance=client.submit(payload);confirmedInstance=instance;
            tx().executeWithoutResult(tx->{repo.jdbc().update("update plm_mold_application set external_instance_id=?,status='submitted',remote_status='RUNNING',last_error=null,version_no=version_no+1,updated_at=now() where application_id=?",instance,id);audit("MOLD_APPLICATION_SUBMITTED",id,Map.of("instanceId",instance),request,actor);});
            syncInternal(instance,process);return detail(id);
        }catch(Exception e){if(confirmedInstance!=null){repo.jdbc().update("update plm_mold_application set external_instance_id=?,status='submitted',remote_status='RUNNING',last_error='已取得审批实例，详情补拉失败，请同步核对' where application_id=?",confirmedInstance,id);return detail(id);}boolean unknown=createStarted&&(!(e instanceof MoldDingTalkClient.RemoteFailure failure)||failure.uncertain);String message=e instanceof BusinessException b?b.getMessage():e instanceof MoldDingTalkClient.RemoteFailure f?f.getMessage():"钉钉提交失败，请同步核对";
            repo.jdbc().update("update plm_mold_application set status=?,last_error=?,version_no=version_no+1 where application_id=?",unknown?"submission_unknown":"draft",message,id);throw new BusinessException(50301,message);}
    }
    void validateInternalSubmission(long id){
        createPermission();
        var row=require(id,false);ownDraft(row);
        if(!"plm".equals(row.get("sourceSystem")))throw invalid("该申请不属于 PLM 草稿，请继续使用原钉钉流程");
        if(row.get("productLineId") instanceof Number line)access.requireProduct(line.longValue());
        assertResearchScope(row);
        String intent=Objects.toString(row.get("executionIntent"),"new");
        if("reuse".equals(intent))throw invalid("沿用已有模具请由工程确认关联，不发起新的开模审批");
        var plan=MoldEngineeringPlan.from(row);
        if("new_set".equals(intent)&&!MoldEngineeringPlan.present(plan))throw invalid("加开一套前请补齐明确的工程规格及原制造关系");
        var form=json.convertValue(row.get("form"),new TypeReference<Map<String,Object>>(){});
        MoldEngineeringPlan.requireHoles(plan,form);
        var schema=repo.schema(effectiveProcess(row));
        var policy=submissionPolicy(row,schema);
        String model=text(form.get("model"));
        if(model==null)model=text(row.get("model"));
        if(model==null)throw invalid("请填写型号");
        if("model".equals(policy.mode())&&text(row.get("tipo"))==null)throw invalid("请填写 Tipo");
        if(text(form.get("expectedDeliveryDate"))==null)throw invalid("请填写期望交付时间");
        if("research".equals(policy.mode())){
            if("new_set".equals(intent))validateSubmissionTargets(row,plan,null);
        }else if(!"shared_existing".equals(policy.mode())){
            validateSubmissionTargets(row,plan,(Long)row.get("targetProjectId"));
        }
        var files=media.internal(id);
        var missing=missingSubmission(form,files,schema,json,Set.of("research","shared_existing").contains(policy.mode()));
        if(!missing.isEmpty())throw invalid("送审还缺："+String.join("、",missing));
        if(files.stream().anyMatch(file->!"downloaded".equals(file.get("download_status"))))throw invalid("所选图片或附件尚未归档完成");
        if("model".equals(policy.mode())){
            String generated=text(row.get("generatedCodes"));
            if(generated==null||row.get("phoneModelId")==null||row.get("phoneCodeItemId")==null)throw invalid("请先预览并确认模具编码预留");
            codes.requireActiveReservation(id,generated);
        }else if("research".equals(policy.mode())&&text(row.get("generatedCodes"))!=null){
            codes.requireActiveReservation(id,text(row.get("generatedCodes")));
        }
    }
    public Map<String,Object> withdraw(long id,long version,HttpServletRequest request){
        createPermission();if(!props.isWriteEnabled()||!props.getAllowedSubmitters().contains(access.actorId()))throw invalid("钉钉写入未启用");var actor=access.actor();
        var row=tx().execute(tx->{var r=require(id,true);
            if(!Set.of("submitted","terminated").contains(r.get("status"))||r.get("projectId")!=null||r.get("instanceId")==null)throw invalid("仅未转项目的运行中申请可撤回；待核对申请须先同步");
            var mapping=repo.jdbc().queryForList("select dingtalk_user_id from plm_pilot_account where user_id=?",actor.userId());
            if(mapping.size()!=1||!Objects.equals(mapping.get(0).get("dingtalk_user_id"),r.get("originatorUserId")))throw invalid("仅原钉钉发起人可撤回申请");
            if("terminated".equals(r.get("status"))){var copies=repo.jdbc().queryForList("select application_id from plm_mold_application where previous_application_id=? and deleted_flag=0",id);if(!copies.isEmpty())r.put("revisionId",copies.get(0).get("application_id"));}
            if(r.get("revisionId")==null&&((Number)r.get("version")).longValue()!=version)throw new BusinessException(40901,"申请已更新，请刷新");
            if(!"terminated".equals(r.get("status")))repo.jdbc().update("update plm_mold_application set status='withdrawing',version_no=version_no+1 where application_id=?",id);return r;});
        if(row.get("revisionId")!=null)return detail(((Number)row.get("revisionId")).longValue());
        boolean terminated="terminated".equals(row.get("status"));
        try{if(!terminated)client.withdraw(row.get("instanceId").toString(),row.get("originatorUserId").toString());var snapshot=client.instance(row.get("instanceId").toString());if(!"TERMINATED".equals(snapshot.path("status").asText()))throw new MoldDingTalkClient.RemoteFailure(true,"撤回状态尚未确认，请同步核对");terminated=true;
            syncInternal(row.get("instanceId").toString());
            return tx().execute(tx->{repo.row(id,true);var existing=repo.jdbc().queryForList("select application_id from plm_mold_application where previous_application_id=? and deleted_flag=0",id);if(!existing.isEmpty())return detail(((Number)existing.get(0).get("application_id")).longValue());Long next=repo.jdbc().queryForObject("""
                insert into plm_mold_application(process_code,model,tipo,form_data,applicant_id,product_line_id,phone_code_item_id,phone_model_id,source_snapshot_json,execution_intent,target_item_id,target_mold_set_id,target_project_id,execution_reason,new_application_requested,draft_request_id,previous_application_id,created_by,updated_by)
                select process_code,model,tipo,form_data,?,product_line_id,phone_code_item_id,phone_model_id,source_snapshot_json,execution_intent,target_item_id,target_mold_set_id,target_project_id,execution_reason,new_application_requested,?,application_id,?,? from plm_mold_application where application_id=? returning application_id
                """,Long.class,actor.userId(),UUID.randomUUID().toString(),actor.username(),actor.username(),id);
                repo.jdbc().update("""
                    insert into plm_attachment(owner_object_type,owner_object_id,file_category,file_name,original_file_name,file_ext,content_type,file_size,checksum,content_sha256,storage_type,storage_key,preview_type,preview_status,source_system,source_file_id,source_url,version_no,status,download_status,source_component_id,created_by,updated_by)
                    select 'MoldApplication',?,file_category,file_name,original_file_name,file_ext,content_type,file_size,checksum,content_sha256,storage_type,storage_key,preview_type,preview_status,source_system,source_file_id,source_url,'V1','draft',download_status,source_component_id,?,? from plm_attachment where owner_object_type='MoldApplication' and owner_object_id=? and deleted_flag=0
                    """,next,actor.username(),actor.username(),id);audit("MOLD_APPLICATION_WITHDRAW_COPY",id,Map.of("nextApplicationId",next),request,actor);return detail(next);});
        }catch(Exception e){boolean rejected=e instanceof MoldDingTalkClient.RemoteFailure f&&!f.uncertain;String state=terminated?"terminated":rejected?"submitted":"withdrawal_unknown";String message=terminated?"撤回已确认，复制失败；可重试创建修订草稿":rejected?"钉钉拒绝撤回，原申请仍只读":"撤回结果未确认，请先同步核对，不要重复发起";repo.jdbc().update("update plm_mold_application set status=?,last_error=? where application_id=?",state,message,id);throw new BusinessException(50301,message);}
    }
    private void requireApplicationProducts(Map<String,Object> row) {
        for(String key:List.of("productLineId","projectId"))if(row.get(key) instanceof Number id)access.requireProduct(id.longValue());
    }
    private void enrichFiles(Map<String,Object> row) {
        var files=new ArrayList<Map<String,Object>>();boolean readable=access.hasPermission("file:read"),authorized=readable;
        if(readable)try{
            requireApplicationProducts(row);
            for(var file:media.list(((Number)row.get("applicationId")).longValue()))try{access.requireFile(((Number)file.get("attachmentId")).longValue());if("draft".equals(row.get("status"))&&props.getResearchProcessCode().equals(effectiveProcess(row))&&file.get("sourceAttachmentId")!=null)file.put("category",MoldApplicationMedia.researchCategory(Objects.toString(file.get("contentType"),"")));files.add(file);}catch(BusinessException denied){authorized=false;}
        }catch(BusinessException denied){authorized=false;files.clear();}
        row.put("files",files);row.put("canArchiveFiles",access.hasPermission("integration:write")&&authorized&&props.isReadSyncEnabled()&&row.get("instanceId")!=null);
    }
    /** Archive only the existing instance's files; do not ingest approval state, convert, or change its draft/version. */
    public Map<String,Object> archiveFiles(long id,HttpServletRequest request) {
        integrationWrite();access.requirePermission("file:read");var row=require(id,false);requireApplicationProducts(row);
        if(!props.isReadSyncEnabled())throw invalid("钉钉读取同步未启用");
        String instance=text(row.get("instanceId"));if(instance==null)throw invalid("此申请尚未取得钉钉实例ID");
        for(var file:media.list(id))access.requireFile(((Number)file.get("attachmentId")).longValue());
        var actor=access.actor();return tx().execute(tx->{
            audit("MOLD_APPLICATION_FILES_ARCHIVE_START",id,Map.of("instanceId",instance),request,actor);
            var original=client.instance(instance);media.archiveRemote(id,original,fileId->client.approvalFileDownloadUrl(instance,fileId));
            var files=media.list(id);long downloaded=files.stream().filter(f->"downloaded".equals(f.get("downloadStatus"))).count();
            audit("MOLD_APPLICATION_FILES_ARCHIVE",id,Map.of("instanceId",instance,"downloaded",downloaded,"pending",files.size()-downloaded,"attachmentIds",files.stream().map(f->f.get("attachmentId")).toList()),request,actor);
            return detail(id);
        });
    }
    public Map<String,Object> syncOne(long id){integrationWrite();var row=require(id,false);if(row.get("instanceId")==null)throw invalid("此申请尚未取得钉钉实例ID");syncInternal(row.get("instanceId").toString());return detail(id);}
    public Map<String,Object> syncRange(LocalDate from,LocalDate until){integrationWrite();access.requireUnscoped("collaboration:view");return sync(from.atStartOfDay(ZONE).toInstant(),until.plusDays(1).atStartOfDay(ZONE).toInstant());}
    private Map<String,Object> sync(Instant from,Instant until){
        feature();if(!props.isReadSyncEnabled())throw invalid("钉钉读取同步未启用");if(!syncing.compareAndSet(false,true))throw invalid("已有同步任务正在运行");
        try{client.warmup();int done=0;List<String> failed=new ArrayList<>();
            for(String process:props.processCodes()){
                repo.saveSchema(process,client.schema(process));var ids=new LinkedHashSet<>(client.ids(process,from,until.isAfter(Instant.now())?Instant.now():until));
                ids.addAll(repo.jdbc().queryForList("select external_instance_id from plm_mold_application where process_code=? and remote_status='RUNNING' and external_instance_id is not null",String.class,process));
                for(String id:ids)try{syncInternal(id,process);done++;}catch(Exception e){failed.add(id);repo.jdbc().update("update plm_mold_application set last_error='钉钉同步失败，请重试' where external_instance_id=? and process_code=?",id,process);}
            }
            return Map.of("synced",done,"failedInstanceIds",failed);
        }finally{syncing.set(false);}
    }
    public long syncInternal(String id){
        var processes=repo.jdbc().queryForList("select distinct process_code from plm_mold_application where external_instance_id=?",String.class,id);
        if(processes.size()>1)throw invalid("实例存在多个流程关联，请从原申请同步");
        return syncInternal(id,processes.isEmpty()?props.getProcessCode():processes.get(0));
    }
    public long syncInternal(String id,String process){
        feature();if(!props.isReadSyncEnabled())throw invalid("钉钉读取同步未启用");if(!props.supports(process))throw invalid("非开模正式流程");
        var d=client.instance(id);var created=date(text(d.path("create_time")));
        boolean known=repo.jdbc().queryForObject("select exists(select 1 from plm_mold_application where process_code=? and external_instance_id=?)",Boolean.class,process,id);
        if(!known){if(created==null||!client.ids(process,created.toInstant().minus(Duration.ofHours(12)),created.toInstant().plus(Duration.ofHours(12))).contains(id))throw invalid("此实例不属于开模正式流程，未导入");}
        var operationNames = readOperationNames(id, d);
        var normalized=normalize(d);String remark=Objects.toString(normalized.get("remark"),"");
        // Unknown creates reconcile the original marker within the same process; never send create twice.
        var marker=java.util.regex.Pattern.compile("\\[PLM-ID:([a-f0-9-]{36})\\]").matcher(remark);String key=null;while(marker.find())key=marker.group(1);
        if(key!=null)repo.jdbc().update("update plm_mold_application set external_instance_id=? where submission_key=? and process_code=? and originator_user_id=? and external_instance_id is null and status in ('submitting','submission_unknown')",id,key,process,text(d.path("originator_userid")));
        var empty = json.createObjectNode();
        long result = repo.ingest(process, id, d, repo.schema(process), empty, empty, operationNames);
        media.archiveRemote(result, d);
        codes.releaseTerminatedDingTalkReservations(result);
        autoProvision(result);
        return result;
    }

    private Map<JsonNode, String> readOperationNames(String id, JsonNode legacy) {
        if (legacy.path("operation_records").isEmpty()) {
            return Map.of();
        }
        try {
            return MoldApplicationTimeline.operationNames(legacy, client.instanceWithOperationNames(id));
        } catch (MoldDingTalkClient.RemoteFailure failure) {
            log.debug("DingTalk approval node names unavailable: {}", failure.getMessage());
            return Map.of();
        }
    }
    public Map<String,Object> callback(String instance,String processCode,boolean approved){feature();if(!props.supports(processCode))throw invalid("非开模正式流程");if(text(instance)==null)throw invalid("缺少实例ID");long id=syncInternal(instance,processCode);return Map.of("applicationId",id,"processingStatus",repo.row(id,false).get("provisioningStatus"));}
    public Map<String,Object> correctTargets(long id,TargetCorrection input,HttpServletRequest request){
        convertPermission();if(text(input.reason())==null)throw invalid("请填写工程核对原因");if(!Set.of("new","new_set").contains(input.executionIntent()))throw invalid("建档方式无效");var actor=access.actor();
        tx().executeWithoutResult(tx->{
            var row=require(id,true);requireModelExecution(row);
            if(((Number)row.get("version")).longValue()!=input.version())throw new BusinessException(40901,"申请已更新，请刷新");
            if(row.get("moldSetId")!=null||!Boolean.TRUE.equals(row.get("approvalGranted"))||!"blocked".equals(row.get("provisioningStatus")))throw invalid("只可核对已获同意但自动建档待处理的申请");
            var plan=MoldEngineeringPlan.from(row);boolean mapped=com.yuewei.plm.module.moldsharing.MoldShareMappingService.mappedMold(plan);
            validateTargets((Long)row.get("productLineId"),(Long)row.get("phoneModelId"),input.executionIntent(),input.targetItemId(),null,input.targetProjectId(),true);
            if(codes.reservedNewSet(id,text(row.get("generatedCodes")))!=null&&!Objects.equals(row.get("targetItemId"),input.targetItemId()))throw invalid("加开原刻码已在正式审批冻结，不能改为另一主档；请核对原目标");
            if(mapped){
                if(!"new_set".equals(input.executionIntent()))throw invalid("已提交的共模加开不能改为新开");
                var corrected=new LinkedHashMap<>(row);corrected.put("targetItemId",input.targetItemId());corrected.put("targetProjectId",input.targetProjectId());requireReferencedTargets(corrected,plan);
                codes.validateV2(id,text(row.get("generatedCodes")),plan,codes.config(text(row.get("tipo"))));
            }else if("new_set".equals(input.executionIntent())){
                String segment=repo.jdbc().queryForObject("select coalesce(nullif(engraved_code,''),phone_model_code) from plm_collaboration_item where item_id=?",String.class,input.targetItemId());
                if(segment==null||MoldApplicationForms.codes(text(row.get("generatedCodes"))).stream().anyMatch(code->!com.yuewei.plm.common.util.ProductBusinessCodeGenerator.moldPhoneCode(code).equals(segment)))throw invalid("正式审批原刻码与所选主档不一致，请核对原申请，不能改写已提交的刻码");
            }
            repo.jdbc().update("update plm_mold_application set execution_intent=?,target_item_id=?,target_project_id=?,provisioning_status='pending',provisioning_error=null,version_no=version_no+1,updated_at=now() where application_id=?",input.executionIntent(),input.targetItemId(),input.targetProjectId(),id);audit("MOLD_APPLICATION_TARGETS_CORRECT",id,input,request,actor);
        });autoProvision(id,false);return detail(id);
    }
    public Map<String,Object> registerDingTalkCodes(long id,long version,String reason,HttpServletRequest request){
        return registerDingTalkCodes(id,version,reason,null,null,request);
    }
    public Map<String,Object> registerDingTalkCodes(long id,long version,String reason,List<String> requestedMoldCodes,HttpServletRequest request){
        return registerDingTalkCodes(id,version,reason,requestedMoldCodes,null,request);
    }
    public Map<String,Object> registerDingTalkCodes(long id,long version,String reason,List<String> requestedMoldCodes,
                                                     PhoneCombinationRegistration phoneCombinationRegistration,HttpServletRequest request){
        convertPermission();if(text(reason)==null)throw invalid("请填写编码关联依据");var actor=access.actor();
        tx().executeWithoutResult(tx->{
            var row=require(id,true);if(((Number)row.get("version")).longValue()!=version)throw new BusinessException(40901,"申请已更新，请刷新");
            if(!"dingtalk".equals(row.get("sourceSystem")))throw invalid("此操作只适用于钉钉发起的申请");
            if(!"RUNNING".equals(row.get("remoteStatus")))throw invalid("请先同步为钉钉审批进行中的申请");
            if(row.get("moldSetId")!=null||row.get("itemId")!=null)throw invalid("申请已关联模具资料，不能再切换为新编码自动建档");
            if(Set.of("paused","terminated").contains(Objects.toString(row.get("executionStatus"),"")))throw invalid("开模执行已暂停或终止，不能启用自动建档");
            if(row.get("executionResolution") instanceof JsonNode resolution&&resolution.path("historicalAssociation").path("associationOnly").asBoolean())throw invalid("历史资料关联不授予自动建档权限");

            if(isDingTalkNewProductMoldFlow(row)) {
                registerDingTalkNewProductCodes(id,row,reason,requestedMoldCodes,phoneCombinationRegistration,request,actor);
                return;
            }
            if(requestedMoldCodes!=null&&!requestedMoldCodes.isEmpty())throw invalid("型号开模审批应使用已按实例号生成的 PLM 编码预留");

            String instance=text(row.get("instanceId"));if(instance==null)throw invalid("钉钉实例标识缺失，请先同步审批");
            String linkedRequest=text(row.get("dingtalkCodeRequestId"));
            var reservations=repo.jdbc().queryForList("""
                select r.request_id as "requestId",r.application_id as "applicationId",r.phone_code_item_id as "phoneCodeItemId",
                       c.code_value as "phoneModelCode",r.response::text as "response"
                  from plm_mold_code_reservation r
                  join plm_code_item c on c.code_item_id=r.phone_code_item_id and c.code_type='phone_model' and c.deleted_flag=0
                 where (r.request_id=? or r.request_id=? or r.response->>'requestId'=? )
                   and r.reservation_state='active'
                   and (r.application_id is null or r.application_id=?)
                 order by r.created_at desc,r.request_id desc
                 for update of r
                """,instance,instance+":mold",instance,id);
            if(linkedRequest!=null)reservations.removeIf(reservation->!linkedRequest.equals(reservation.get("requestId")));
            if(reservations.size()!=1)throw invalid("未找到唯一匹配此钉钉实例的 PLM 编码预留，请核对审批实例号和预留记录");
            var reservation=reservations.get(0);String requestId=Objects.toString(reservation.get("requestId"));
            Object linkedApplication=reservation.get("applicationId");if(linkedApplication!=null&&((Number)linkedApplication).longValue()!=id)throw invalid("编码预留已关联到其他申请");
            JsonNode response=repo.node(reservation.get("response"));String responseRequest=text(response.path("requestId"));
            if(responseRequest!=null&&!responseRequest.equals(instance)&&!responseRequest.equals(requestId))throw invalid("编码预留中的钉钉实例标识不匹配");
            String resolutionStatus=response.path("resolutionStatus").asText();
            if("reuse".equals(resolutionStatus)||response.path("reuseExisting").asBoolean(false)||response.path("compatibility").isObject()||response.path("newSetMaster").isObject())throw invalid("此预留是已有模具复用或加开关系，请使用已有实物套关联流程");
            if(!resolutionStatus.isBlank()&&!"new".equals(resolutionStatus))throw invalid("编码预留状态不允许关联到待审批单");

            String reservedCodes=text(response.path("generatedCodes"));if(!hasValidCodes(reservedCodes))throw invalid("PLM 编码预留没有有效的完整模具编码");
            requireActiveDingTalkReservation(requestId,codes(reservedCodes));
            if(hasValidCodes(text(row.get("generatedCodes")))&&!new TreeSet<>(codes(text(row.get("generatedCodes")))).equals(new TreeSet<>(codes(reservedCodes))))throw invalid("申请中已有模具编码与 PLM 预留不一致，请先核对冲突");
            var configurations=codes.config(text(row.get("tipo")));long configuredLine=((Number)configurations.get("productLineId")).longValue();
            String configuredPrefix=text(configurations.get("productSpecificCode"));
            var productRows=repo.jdbc().queryForList("select product_specific_code from plm_product where product_id=? and product_type='product_line' and deleted_flag=0",configuredLine);
            if(productRows.size()!=1||!Objects.equals(configuredPrefix,text(productRows.get(0).get("product_specific_code"))))throw invalid("Tipo 配置与 PLM 产品特定编码不一致，请先核对产品线配置");
            Long reservedLine=response.path("productLineId").canConvertToLong()?response.path("productLineId").longValue():null;
            if(reservedLine==null||reservedLine!=configuredLine||row.get("productLineId") instanceof Number currentLine&&currentLine.longValue()!=configuredLine)throw invalid("申请、编码预留和 Tipo 配置的产品线不一致");
            if(!configuredPrefix.equals(text(response.path("productSpecificCode"))))throw invalid("编码预留的产品特定码与 PLM 产品线不一致");

            Long phoneCodeItemId=((Number)reservation.get("phoneCodeItemId")).longValue();String phoneCode=text(reservation.get("phoneModelCode"));
            if(!Objects.equals(phoneCode,text(response.path("phoneModelCode"))))throw invalid("编码预留中的手机码与 PLM 手机编码记录不一致");
            Long responsePhoneCodeItem=response.path("phoneCodeItemId").canConvertToLong()?response.path("phoneCodeItemId").longValue():null;
            if(responsePhoneCodeItem!=null&&!responsePhoneCodeItem.equals(phoneCodeItemId))throw invalid("编码预留中的手机编码记录与其数据库关联不一致");
            if(row.get("phoneCodeItemId") instanceof Number currentPhoneCode&&currentPhoneCode.longValue()!=phoneCodeItemId)throw invalid("申请手机编码与 PLM 编码预留不一致");
            Long responsePhoneModel=response.path("phoneModelId").canConvertToLong()?response.path("phoneModelId").longValue():null;
            Long phoneModelId=row.get("phoneModelId") instanceof Number currentPhone?currentPhone.longValue():responsePhoneModel;
            if(phoneModelId==null||responsePhoneModel!=null&&!responsePhoneModel.equals(phoneModelId))throw invalid("编码预留与申请缺少一致的标准手机身份");
            boolean combinedMarking=hasDingTalkPhoneCombinationMarking(row);
            String combinationMarking=dingTalkPhoneCombinationMarking(row);
            boolean selectedPhoneMatchesMarking=dingTalkMarkingMatchesSelectedPhone(
                row,phoneModelId,phoneCodeItemId,phoneCode);
            DingTalkPhoneModelCombinationService.Combination phoneCombination=combinedMarking
                ?combinationMarking==null?null:phoneCombinations.resolve(configuredLine,combinationMarking):null;
            if(phoneCombinationRegistration!=null) {
                phoneCombination=registerDingTalkPhoneCombination(configuredLine,row,phoneModelId,phoneCombinationRegistration,reason,actor);
                selectedPhoneMatchesMarking=true;
            }
            if(phoneCombination!=null){
                var base=phoneCombination.moldCodeBase();
                if(base.phoneModelId()!=phoneModelId||base.codeItemId()!=phoneCodeItemId||!base.phoneModelCode().equals(phoneCode))
                    throw invalid("PLM 组合型号的模具编码基准与审批预留手机身份不一致");
                selectedPhoneMatchesMarking=true;
                repo.jdbc().update("update plm_mold_code_reservation set response=jsonb_set(coalesce(response,'{}'::jsonb),'{phoneModelGroup}',?::jsonb,true) where request_id=? and (application_id is null or application_id=?)",repo.json(phoneCombination.snapshot()),requestId,id);
            }
            boolean autoProvision=selectedPhoneMatchesMarking;

            var allowedMaterials=new ArrayList<String>();((JsonNode)configurations.get("materials")).forEach(material->allowedMaterials.add(material.path("code").asText()));
            var moldCodes=codes(reservedCodes);var observedMaterials=new TreeSet<String>();
            for(String moldCode:moldCodes){var parts=codes.parseMoldCode(moldCode,configuredPrefix,allowedMaterials,phoneCode);observedMaterials.add(parts.materialCode());}
            if(moldCodes.size()!=allowedMaterials.size()||!observedMaterials.equals(new TreeSet<>(allowedMaterials)))throw invalid("编码预留未完整覆盖 Tipo 配置的材质，不能启用自动建档");

            var registration=new LinkedHashMap<String,Object>();registration.put("requestId",requestId);registration.put("instanceId",instance);registration.put("productLineId",configuredLine);registration.put("phoneModelId",phoneModelId);registration.put("phoneCodeItemId",phoneCodeItemId);registration.put("phoneModelCode",phoneCode);registration.put("generatedCodes",reservedCodes);registration.put("manualCodeRegistration",true);registration.put("reason",reason.trim());registration.put("actorId",actor.userId());registration.put("actorName",actor.displayName());registration.put("registeredAt",OffsetDateTime.now().toString());registration.put("automaticProvisioningEnabled",autoProvision);
            if(!autoProvision)registration.put("automaticProvisioningBlockedReason","编码已登记，但审批组合印字没有匹配到 PLM 明确登记的手机成员关系");
            if(phoneCombination!=null)registration.put("phoneModelGroup",phoneCombination.snapshot());
            int linked=repo.jdbc().update("update plm_mold_code_reservation set application_id=? where request_id=? and (application_id is null or application_id=?)",id,requestId,id);
            if(linked!=1)throw invalid("编码预留已被其他操作修改，请刷新后重试");
            repo.jdbc().update("""
                update plm_mold_application
                   set dingtalk_code_request_id=?,dingtalk_auto_provision=?,product_line_id=?,phone_model_id=?,phone_code_item_id=?,
                       generated_codes=?,execution_intent='new',provisioning_status=?,provisioning_error=?,
                       execution_resolution_json=jsonb_set(coalesce(execution_resolution_json,'{}'::jsonb),'{dingtalkCodeRegistration}',?::jsonb,true),
                       version_no=version_no+1,updated_at=now(),updated_by=?
                 where application_id=?
                """,requestId,autoProvision,configuredLine,phoneModelId,phoneCodeItemId,reservedCodes,autoProvision?"pending":"blocked",autoProvision?null:"编码已登记，但审批组合印字没有匹配到 PLM 明确登记的手机成员关系",repo.json(registration),actor.username(),id);
            audit("MOLD_APPLICATION_DINGTALK_CODES_REGISTER",id,registration,request,actor);
        });
        return detail(id);
    }
    private void registerDingTalkNewProductCodes(long id,Map<String,Object> row,String reason,List<String> requestedMoldCodes,
                                                  PhoneCombinationRegistration phoneCombinationRegistration,
                                                  HttpServletRequest request,com.yuewei.plm.common.security.CurrentUser actor) {
        String instance=text(row.get("instanceId"));if(instance==null||instance.length()>123)throw invalid("钉钉实例标识缺失或过长，请先同步审批");
        String defaultRequestId=instance+":mold";
        var candidateRequestIds=new LinkedHashSet<String>();candidateRequestIds.add(instance);candidateRequestIds.add(defaultRequestId);
        String linkedRequestId=text(row.get("dingtalkCodeRequestId"));if(linkedRequestId!=null)candidateRequestIds.add(linkedRequestId);
        String requestId=defaultRequestId;
        JsonNode form=row.get("form") instanceof JsonNode value?value:repo.node("{}");
        String productName=text(form.path("productName"));
        Long currentLine=row.get("productLineId") instanceof Number value?value.longValue():null;
        var configuration=codes.dingTalkNewProductConfig(currentLine,productName);
        long productLine=((Number)configuration.get("productLineId")).longValue();
        if(currentLine!=null&&currentLine!=productLine)throw invalid("申请产品线与钉钉产品名称不一致");
        String prefix=text(configuration.get("productSpecificCode"));
        if(requestedMoldCodes==null||requestedMoldCodes.isEmpty())throw invalid("请输入与此新产品开模申请对应的完整模具编码");
        var moldCodes=new TreeSet<String>();
        for(String raw:requestedMoldCodes){
            String code=text(raw);if(code!=null)code=code.toUpperCase(Locale.ROOT);
            if(code==null||!com.yuewei.plm.common.util.ProductBusinessCodeGenerator.isCompleteMoldCode(code))throw invalid("请输入完整模具编码，每个编码单独一行");
            if(!moldCodes.add(code.toUpperCase(Locale.ROOT)))throw invalid("模具编码不能重复");
        }
        JsonNode materials=(JsonNode)configuration.get("materials");var allowedMaterials=new TreeSet<String>();
        materials.forEach(material->allowedMaterials.add(material.path("code").asText()));
        if(moldCodes.size()!=allowedMaterials.size())throw invalid("登记编码数量与 PLM 产品线材质数量不一致");
        String expectedHole=com.yuewei.plm.common.util.ManufacturingHole.moldMarker(text(form.path("holeType")));
        if(expectedHole.isBlank())throw invalid("新产品开模申请孔型缺失或不明确，不能登记完整模具编码");
        String phoneCode=null;var observedMaterials=new TreeSet<String>();
        repo.jdbc().queryForObject("select pg_advisory_xact_lock(66817399)",(rs,n)->true);
        repo.jdbc().queryForObject("select pg_advisory_xact_lock(610131102)",(rs,n)->true);
        for(String code:moldCodes){
            var parts=codes.parseMoldCode(code,prefix,new ArrayList<>(allowedMaterials),null);
            if(!expectedHole.equals(com.yuewei.plm.common.util.ProductBusinessCodeGenerator.moldHoleMarker(code)))throw invalid("模具编码孔型与钉钉申请孔型不一致");
            if(phoneCode==null)phoneCode=parts.phoneModelCode();else if(!phoneCode.equals(parts.phoneModelCode()))throw invalid("一条新产品开模申请的模具编码必须使用同一基准手机码");
            observedMaterials.add(parts.materialCode());
            var catalog=repo.jdbc().queryForList("""
                select product_mold_code_id as \"productMoldCodeId\",product_id as \"productLineId\",inventory_id as \"inventoryId\",deleted_flag as \"deletedFlag\"
                  from plm_product_mold_code where upper(mold_code)=? for update
                """,code);
            if(catalog.size()>1)throw invalid("模具编码在 PLM 模具目录中重复，请先核对目录");
            if(!catalog.isEmpty()){
                var existingCatalog=catalog.get(0);
                if(((Number)existingCatalog.get("deletedFlag")).intValue()!=0)throw invalid("模具编码已作为历史目录记录保留，不能重新占用");
                if(((Number)existingCatalog.get("productLineId")).longValue()!=productLine)throw invalid("模具编码已归属其他 PLM 产品线");
                long catalogId=((Number)existingCatalog.get("productMoldCodeId")).longValue();
                if(repo.jdbc().queryForObject("select count(*) from plm_collaboration_mold_part where product_mold_code_id=?",Long.class,catalogId)>0)
                    throw invalid("模具编码已关联现有实物套，应核对并关联该套，不能为审批另建实物套");
                if(existingCatalog.get("inventoryId")!=null)throw invalid("模具编码已有库存记录，应核对现有实物资料后再处理");
            }
            if(repo.jdbc().queryForObject("select count(*) from plm_inventory where upper(inventory_code)=?",Long.class,code)>0)
                throw invalid("模具编码已有库存记录，应核对现有实物资料后再处理");
            if(repo.jdbc().queryForObject("""
                select count(*) from plm_collaboration_mold_part part
                  join plm_collaboration_mold_set mold_set on mold_set.mold_set_id=part.mold_set_id
                 where upper(btrim(part.original_mold_code))=?
                """,Long.class,code)>0
                ||repo.jdbc().queryForObject("select count(*) from plm_collaboration_item where upper(btrim(engraved_code))=?",Long.class,code)>0)
                throw invalid("模具编码已保留在实物套或模具主档的原始刻码中，不能重复登记");
            if(repo.jdbc().queryForObject("""
                select count(*) from plm_mold_application a
                 where a.application_id<>? and a.deleted_flag=0
                   and exists(select 1 from regexp_split_to_table(coalesce(a.generated_codes,''),'[[:space:]/，,、;；]+') existing(code)
                               where upper(btrim(existing.code))=?)
                """,Long.class,id,code)>0)throw invalid("模具编码已登记到其他开模申请，不能重复绑定");
            String otherReservationIds=String.join(",",Collections.nCopies(candidateRequestIds.size(),"?"));
            var reservationArgs=new ArrayList<Object>(candidateRequestIds);reservationArgs.add(code);reservationArgs.add(code);
            String reservationSql="""
                select count(*) from plm_mold_code_reservation r
                 where r.request_id not in (%s)
                   and (exists(select 1 from regexp_split_to_table(coalesce(r.response->>'generatedCodes',''),'[[:space:]/，,、;；]+') existing(code)
                                where upper(btrim(existing.code))=?)
                     or exists(select 1 from jsonb_array_elements(case when jsonb_typeof(r.response->'moldCodes')='array' then r.response->'moldCodes' else '[]'::jsonb end) part
                                where upper(part->>'code')=?))
                """.formatted(otherReservationIds);
            if(repo.jdbc().queryForObject(reservationSql,Long.class,reservationArgs.toArray())>0)throw invalid("模具编码预留已关联到其他申请，不能重复绑定");
        }
        if(!observedMaterials.equals(allowedMaterials))throw invalid("登记模具编码没有完整覆盖 PLM 产品线的材质配置");
        String registeredPhoneCode=phoneCode;
        Long phoneCodeItemId=null,phoneModelId=null;
        var phones=repo.jdbc().queryForList("""
            select c.code_item_id as \"phoneCodeItemId\",c.code_value as \"phoneModelCode\",c.status as \"phoneCodeStatus\",
                   m.id as \"phoneModelId\"
              from plm_code_item c join plm_phone_model_member m on m.code_item_id=c.code_item_id
             where c.code_type='phone_model' and c.code_value=? and c.deleted_flag=0
               and m.status='enabled' and m.deleted_flag=0
             order by m.id
            """,registeredPhoneCode);
        if(phones.size()!=1)throw invalid("模具编码的手机码没有唯一对应到 PLM 标准手机身份");
        var phone=phones.get(0);if(!"enabled".equals(phone.get("phoneCodeStatus")))throw invalid("模具编码对应的手机码已停用");
        phoneCodeItemId=((Number)phone.get("phoneCodeItemId")).longValue();phoneModelId=((Number)phone.get("phoneModelId")).longValue();
        if(text(row.get("model"))==null)throw invalid("钉钉新产品开模申请缺少手机型号，无法核对模具编码");
        if(row.get("phoneCodeItemId") instanceof Number currentCode&&currentCode.longValue()!=phoneCodeItemId)throw invalid("申请手机码与登记模具编码中的手机码不一致");
        if(row.get("phoneModelId") instanceof Number currentPhone&&currentPhone.longValue()!=phoneModelId)throw invalid("申请标准手机身份与登记模具编码不一致");
        boolean selectedPhoneMatchesMarking=true;
        try{codes.references().requireSelectedPhone(phoneModelId,phoneCodeItemId,registeredPhoneCode,codingModel(row));}
        catch(BusinessException mismatch){
            boolean combined=hasDingTalkPhoneCombinationMarking(row);
            if(!combined||!"型号名称与明确选择的标准手机不一致，请核对资料".equals(mismatch.getMessage()))throw mismatch;
            selectedPhoneMatchesMarking=false;
        }
        boolean combinedMarking=hasDingTalkPhoneCombinationMarking(row);
        String combinationMarking=dingTalkPhoneCombinationMarking(row);
        if(combinedMarking)selectedPhoneMatchesMarking=dingTalkMarkingMatchesSelectedPhone(
            row,phoneModelId,phoneCodeItemId,registeredPhoneCode);
        DingTalkPhoneModelCombinationService.Combination phoneCombination=combinedMarking
            ?combinationMarking==null?null:phoneCombinations.resolve(productLine,combinationMarking):null;
        if(phoneCombinationRegistration!=null) {
            phoneCombination=registerDingTalkPhoneCombination(productLine,row,phoneModelId,phoneCombinationRegistration,reason,actor);
            selectedPhoneMatchesMarking=true;
        }
        if(phoneCombination!=null){
            var base=phoneCombination.moldCodeBase();
            if(base.phoneModelId()!=phoneModelId||base.codeItemId()!=phoneCodeItemId||!base.phoneModelCode().equals(registeredPhoneCode))
                throw invalid("PLM 组合型号的模具编码基准与审批预留手机身份不一致");
            selectedPhoneMatchesMarking=true;
        }
        String generated=String.join(" / ",moldCodes);
        var moldParts=new ArrayList<Map<String,Object>>();
        for(String code:moldCodes){
            var parts=codes.parseMoldCode(code,prefix,new ArrayList<>(allowedMaterials),registeredPhoneCode);
            moldParts.add(Map.of("code",code,"materialCode",parts.materialCode(),"partType",com.yuewei.plm.common.util.ProductBusinessCodeGenerator.moldPartType(parts.materialCode())));
        }
        var response=new LinkedHashMap<String,Object>();response.put("requestId",instance);response.put("resolutionStatus","new");response.put("productLineId",productLine);response.put("productSpecificCode",prefix);response.put("phoneModelId",phoneModelId);response.put("phoneCodeItemId",phoneCodeItemId);response.put("phoneModelCode",registeredPhoneCode);response.put("generatedCodes",generated);response.put("moldCodes",moldParts);response.put("manualCodeRegistration",true);
        if(phoneCombination!=null)response.put("phoneModelGroup",phoneCombination.snapshot());
        var fingerprint=Map.of("applicationId",id,"instanceId",instance,"productLineId",productLine,"productSpecificCode",prefix,"phoneModelId",phoneModelId,"phoneCodeItemId",phoneCodeItemId,"generatedCodes",generated);
        String requestHash=MoldApplicationMedia.hash(repo.json(fingerprint).getBytes(java.nio.charset.StandardCharsets.UTF_8));
        String candidatePlaceholders=String.join(",",Collections.nCopies(candidateRequestIds.size(),"?"));
        var reservationLookupArgs=new ArrayList<Object>(candidateRequestIds);reservationLookupArgs.add(id);
        String reservationLookupSql="""
            select request_id as "requestId",request_hash as "requestHash",application_id as "applicationId",
                   phone_code_item_id as "phoneCodeItemId",reservation_state as "reservationState",response::text as response
              from plm_mold_code_reservation
             where request_id in (%s) or application_id=?
             order by created_at desc,request_id
             for update
            """.formatted(candidatePlaceholders);
        var prior=repo.jdbc().queryForList(reservationLookupSql,reservationLookupArgs.toArray());
        if(prior.size()>1)throw invalid("此钉钉实例对应多个 PLM 编码预留，请管理员核对");
        if(!prior.isEmpty()){
            var reservation=prior.get(0);
            requestId=text(reservation.get("requestId"));
                if(!"active".equals(reservation.get("reservationState")))throw invalid("此钉钉实例的 PLM 编码预留已释放或失效，不能关联到审批");
            if(requestId==null||!candidateRequestIds.contains(requestId))throw invalid("申请已关联不属于当前钉钉实例的编码预留");
            Object linked=reservation.get("applicationId");if(linked!=null&&((Number)linked).longValue()!=id)throw invalid("此钉钉实例的编码预留已关联到其他申请");
            if(text(reservation.get("requestHash"))==null||!Objects.equals(phoneCodeItemId,reservation.get("phoneCodeItemId") instanceof Number value?value.longValue():null))
                throw invalid("此钉钉实例的编码预留缺少请求摘要或 PLM 手机编码关联");
            var previous=repo.node(reservation.get("response"));
            String previousRequest=text(previous.path("requestId"));
            if(previousRequest!=null&&!instance.equals(previousRequest)&&!requestId.equals(previousRequest))throw invalid("编码预留中的钉钉实例标识不匹配");
            String previousInstance=text(previous.path("instanceId"));
            if(previousInstance!=null&&!instance.equals(previousInstance))throw invalid("编码预留中的审批实例标识不匹配");
            Long previousPhoneCodeItem=previous.path("phoneCodeItemId").canConvertToLong()?previous.path("phoneCodeItemId").longValue():null;
            if(!"new".equals(previous.path("resolutionStatus").asText())
                ||!new TreeSet<>(codes(text(previous.path("generatedCodes")))).equals(moldCodes)
                ||!Objects.equals(productLine,previous.path("productLineId").isNumber()?previous.path("productLineId").longValue():null)
                ||!Objects.equals(prefix,text(previous.path("productSpecificCode")))
                ||!Objects.equals(phoneModelId,previous.path("phoneModelId").isNumber()?previous.path("phoneModelId").longValue():null)
                ||!Objects.equals(registeredPhoneCode,text(previous.path("phoneModelCode")))
                ||previousPhoneCodeItem!=null&&!Objects.equals(phoneCodeItemId,previousPhoneCodeItem))
                throw invalid("此钉钉实例已有不同产品线、手机身份或模具编码的预留，不能覆盖");
            if(previous.path("moldCodes").isArray()&&!previous.path("moldCodes").isEmpty()){
                var previousParts=new TreeSet<String>();previous.path("moldCodes").forEach(part->{String code=text(part.path("code"));if(code!=null)previousParts.add(code.toUpperCase(Locale.ROOT));});
                if(!previousParts.equals(moldCodes))throw invalid("编码预留的模具部件明细与编码列表不一致");
            }
        }else{
            requestId=defaultRequestId;
            repo.jdbc().update("insert into plm_mold_code_reservation(request_id,request_hash,application_id,phone_code_item_id,response,created_by) values(?,?,?,?,?::jsonb,?)",requestId,requestHash,id,phoneCodeItemId,repo.json(response),actor.username());
            for(String code:moldCodes)repo.jdbc().update("insert into plm_mold_code_reservation_code(request_id,code_value,reservation_kind,state) values(?,?,'new','active')",requestId,code);
            repo.jdbc().update("insert into plm_mold_code_reservation_event(request_id,action,actor,reason) values(?,'reserved',?,?)",requestId,actor.username(),reason.trim());
        }
            requireActiveDingTalkReservation(requestId,moldCodes);
        boolean autoProvision=selectedPhoneMatchesMarking;
        String blockedReason=autoProvision?null:"编码已登记，但模具印字不能唯一对应所选 PLM 手机身份；请工程核对组合型号及建档范围";
        var registration=new LinkedHashMap<String,Object>();registration.put("requestId",requestId);registration.put("instanceId",instance);registration.put("processCode",row.get("processCode"));registration.put("productName",productName);registration.put("productLineId",productLine);registration.put("productSpecificCode",prefix);registration.put("phoneModelId",phoneModelId);registration.put("phoneCodeItemId",phoneCodeItemId);registration.put("phoneModelCode",registeredPhoneCode);registration.put("generatedCodes",generated);registration.put("manualCodeRegistration",true);registration.put("reason",reason.trim());registration.put("actorId",actor.userId());registration.put("actorName",actor.displayName());registration.put("registeredAt",OffsetDateTime.now().toString());registration.put("automaticProvisioningEnabled",autoProvision);if(blockedReason!=null)registration.put("automaticProvisioningBlockedReason",blockedReason);
        if(phoneCombination!=null)registration.put("phoneModelGroup",phoneCombination.snapshot());
        if(hasValidCodes(text(row.get("generatedCodes")))&&!new TreeSet<>(codes(text(row.get("generatedCodes")))).equals(moldCodes))throw invalid("申请已有模具编码与本次登记不一致，请先核对冲突");
        if(text(row.get("dingtalkCodeRequestId"))!=null&&!requestId.equals(row.get("dingtalkCodeRequestId")))throw invalid("申请已关联另一编码预留，不能覆盖");
        var reservationMetadata=new LinkedHashMap<String,Object>();reservationMetadata.put("manualCodeRegistration",true);reservationMetadata.put("registrationInstanceId",instance);if(phoneCombination!=null)reservationMetadata.put("phoneModelGroup",phoneCombination.snapshot());
        int linked=repo.jdbc().update("update plm_mold_code_reservation set application_id=?,response=response||?::jsonb where request_id=? and (application_id is null or application_id=?)",id,repo.json(reservationMetadata),requestId,id);
        if(linked!=1)throw invalid("编码预留已被其他操作修改，请刷新后重试");
        repo.jdbc().update("""
            update plm_mold_application
               set dingtalk_code_request_id=?,dingtalk_auto_provision=?,product_line_id=?,phone_model_id=?,phone_code_item_id=?,
                   generated_codes=?,execution_intent='new',provisioning_status=?,provisioning_error=?,
                   execution_resolution_json=jsonb_set(coalesce(execution_resolution_json,'{}'::jsonb),'{dingtalkCodeRegistration}',?::jsonb,true),
                   version_no=version_no+1,updated_at=now(),updated_by=?
             where application_id=?
            """,requestId,autoProvision,productLine,phoneModelId,phoneCodeItemId,generated,autoProvision?"pending":"blocked",blockedReason,repo.json(registration),actor.username(),id);
        if(productCodeRegistry!=null)productCodeRegistry.markReferenced(productLine,prefix);
        audit("MOLD_APPLICATION_DINGTALK_CODES_REGISTER",id,registration,request,actor);
    }
    boolean isDingTalkNewProductMoldFlow(Map<String,Object> row){return "dingtalk".equals(row.get("sourceSystem"))&&Objects.equals(props.getResearchProcessCode(),row.get("processCode"));}
    private DingTalkPhoneModelCombinationService.Combination registerDingTalkPhoneCombination(long productLineId,Map<String,Object> row,
            long reservedBasePhoneModelId,PhoneCombinationRegistration input,String registrationReason,
            com.yuewei.plm.common.security.CurrentUser actor) {
        boolean combined=hasDingTalkPhoneCombinationMarking(row);String marking=dingTalkPhoneCombinationMarking(row);
        if(!combined||marking==null)throw invalid("仅当钉钉型号印字对应组合型号时，才能登记组合成员关系");
        if(!DingTalkPhoneModelCombinationService.normalize(marking).equals(DingTalkPhoneModelCombinationService.normalize(input.combinationName())))
            throw invalid("组合关系印字必须与钉钉审批中的型号或模具印字完全一致");
        if(input.moldCodeBasePhoneModelId()==null||input.moldCodeBasePhoneModelId()!=reservedBasePhoneModelId)
            throw invalid("所选模具编码基准与预留编码的手机身份不一致");
        if(input.phoneModelIds()==null||!input.phoneModelIds().contains(reservedBasePhoneModelId))
            throw invalid("组合成员必须包含模具编码预留对应的基准手机");
        String basis=text(input.registrationBasis());if(basis==null)basis=text(registrationReason);
        return phoneCombinations.register(new DingTalkPhoneModelCombinationService.Registration(productLineId,
            marking,input.phoneModelIds(),reservedBasePhoneModelId,basis,actor.username()));
    }
    private void requireActiveDingTalkReservation(String requestId,Collection<String> expectedCodes) {
        try {
            codes.requireActiveReservation(requestId,expectedCodes);
        } catch(BusinessException invalidReservation) {
            throw invalid("PLM 模具编码预留已释放、冲突、不完整或不存在，不能关联到钉钉审批");
        }
    }
    boolean hasDingTalkPhoneCombinationMarking(Map<String,Object> row){
        JsonNode form=row.get("form") instanceof JsonNode value?value:repo.node("{}");
        return containsPhoneSlash(text(row.get("model")))||containsPhoneSlash(text(form.path("moldMarking")));
    }
    private boolean dingTalkMarkingMatchesSelectedPhone(Map<String,Object> row,long phoneModelId,long phoneCodeItemId,String phoneCode){
        if(!hasDingTalkPhoneCombinationMarking(row))return true;
        String marking=dingTalkPhoneCombinationMarking(row);
        if(marking==null)return false;
        try{
            codes.references().requireSelectedPhone(phoneModelId,phoneCodeItemId,phoneCode,marking);
            return true;
        }catch(BusinessException mismatch){
            if("型号名称与明确选择的标准手机不一致，请核对资料".equals(mismatch.getMessage()))return false;
            throw mismatch;
        }
    }
    String dingTalkPhoneCombinationMarking(Map<String,Object> row){
        JsonNode form=row.get("form") instanceof JsonNode value?value:repo.node("{}");
        String model=text(row.get("model"));String marking=text(form.path("moldMarking"));
        boolean modelCombined=containsPhoneSlash(model);boolean markingCombined=containsPhoneSlash(marking);
        if(modelCombined&&markingCombined&&!DingTalkPhoneModelCombinationService.normalize(model).equals(DingTalkPhoneModelCombinationService.normalize(marking)))return null;
        return markingCombined?marking:modelCombined?model:null;
    }
    private static boolean containsPhoneSlash(String value){return value!=null&&(value.contains("/")||value.contains("／"));}
    public Map<String,Object> retryProvision(long id,long version,HttpServletRequest request){convertPermission();var row=require(id,false);if(!researchSubmission(row))requireModelExecution(row);if(((Number)row.get("version")).longValue()!=version)throw new BusinessException(40901,"申请已更新，请刷新");if(!Boolean.TRUE.equals(row.get("approvalGranted")))throw invalid("钉钉审批尚未确认通过");boolean directDingTalk="dingtalk".equals(row.get("sourceSystem"))&&Boolean.TRUE.equals(row.get("dingtalkAutoProvision"));if(!"plm".equals(row.get("sourceSystem"))&&!directDingTalk)throw invalid("历史申请请先确认目标后转入，不能自动批量创建");if(directDingTalk&&(!"COMPLETED".equals(row.get("remoteStatus"))||!Set.of("agree","approve").contains(Objects.toString(row.get("remoteResult"),"").toLowerCase(Locale.ROOT))))throw invalid("钉钉审批流程尚未最终通过，PLM 会在流程通过后自动建档");autoProvision(id,!directDingTalk);return detail(id);}
    private void enrichResearchCoding(Map<String,Object> row){
        if(!(row.get("sourceSnapshot") instanceof JsonNode source)||!source.path("research").isObject())return;
        var coding=row.get("executionResolution") instanceof JsonNode resolution&&resolution.path("researchCoding").isObject()?resolution.path("researchCoding").deepCopy():repo.node("{}");
        var object=(com.fasterxml.jackson.databind.node.ObjectNode)coding;
        if(!object.has("status"))object.put("status",Boolean.TRUE.equals(row.get("approvalGranted"))?"pending":"awaiting_approval");
        if(!object.has("materialCodes")){var known=codes.researchMaterials((Long)row.get("productLineId"));object.set("materialCodes",repo.node(repo.json(known.get("materialCodes"))));}
        if(!object.has("operationCode"))object.put("operationCode","");
        if(!object.has("missingFields"))object.set("missingFields",repo.node("[]"));
        if(!object.has("missingMessages"))object.set("missingMessages",repo.node("[]"));
        for(String field:List.of("generatedMoldCodes","generatedProductCodes","products"))if(!object.has(field))object.set(field,repo.node("[]"));
        if(text(row.get("provisioningError"))!=null){object.put("status","pending");var messages=object.withArray("missingMessages");if(!messages.toString().contains(row.get("provisioningError").toString()))messages.add(row.get("provisioningError").toString());}
        boolean writable=canMaintainResearchCoding(row);row.put("canMaintainResearchCoding",writable);
        object.set("operationOptions",repo.node(repo.json(writable&&productCoding!=null?productCoding.operationOptions():List.of())));row.put("researchCoding",object);
    }
    private boolean canMaintainResearchCoding(Map<String,Object> row){
        if(!(row.get("sourceSnapshot") instanceof JsonNode source)||!source.path("research").isObject()||!access.hasPermission("mold-application:create")||!access.hasPermission("project:write")||!access.canMaintainEngineeringData()||Set.of("paused","terminated").contains(Objects.toString(row.get("executionStatus"),""))||Set.of("rejected","withdrawn","terminated").contains(Objects.toString(row.get("businessStatus"),""))||"TERMINATED".equals(row.get("remoteStatus")))return false;
        Long project=(Long)row.get("productLineId");if(project==null||productDevelopment!=null&&!productDevelopment.canEditResearchMoldDraft(project))return false;
        var matches=repo.jdbc().queryForList("select p.product_id from plm_product p left join plm_product_development_state s on s.product_id=p.product_id where p.product_id=? and p.development_mode='launch_v1' and p.deleted_flag=0 and p.lock_status not in ('frozen','abandoned') and p.status<>'archived' and coalesce((s.data->'revision'->>'stage')::int,p.current_step_no)=5",project);
        return matches.size()==1;
    }
    public Map<String,Object> saveResearchCoding(long id,ResearchCoding input,HttpServletRequest request){
        createPermission();if(input==null)throw invalid("请提交本次编码资料");var initial=require(id,false);
        var plan=MoldEngineeringPlan.normalize(json,input.engineeringPlan());
        tx().executeWithoutResult(status->{lockPhones((Long)initial.get("phoneModelId"));lockResearchProject(initial);var row=require(id,true);assertResearchScope(row);
            if(!canMaintainResearchCoding(row))throw new BusinessException(40103,"请在原新品第5步由有权工程人员维护开模材质与工序");
            if(((Number)row.get("version")).longValue()!=input.version())throw new BusinessException(40901,"申请已更新，请刷新后保存编码资料");
            var resolution=row.get("executionResolution") instanceof JsonNode node?node.deepCopy():repo.node("{}");var coding=resolution.path("researchCoding").isObject()?resolution.path("researchCoding").deepCopy():repo.node("{}");
            boolean usesSubmittedReservation=!"draft".equals(row.get("status"))&&MoldApplicationRepository.expectsSubmittedResearchReservation(row);
            if(usesSubmittedReservation&&plan!=null&&!plan.equals(MoldEngineeringPlan.normalize(json,MoldEngineeringPlan.original(row))))
                throw invalid("送审后不能修改已确认的模具工程规格和编码基准");
            if(MoldEngineeringPlan.present(plan)&&!usesSubmittedReservation) {
                if(text(input.reason())==null)throw invalid("请填写工程办理方案确认原因");MoldEngineeringPlan.requireCoding(plan);
                long anchor=plan.path("codePhoneModelId").asLong();
                if(row.get("moldSetId")!=null&&anchor>0&&!Objects.equals(anchor,row.get("phoneModelId")))throw invalid("已有实物的刻码基准不能随兼容范围变更");
                if(anchor>0){var member=codes.references().requireEnabledModels(List.of(anchor)).get(anchor);if(member.get("codeItemId")==null)throw invalid("制造基准手机编码待核对");repo.jdbc().update("update plm_mold_application set phone_model_id=?,phone_code_item_id=? where application_id=?",anchor,member.get("codeItemId"),id);}
                ((com.fasterxml.jackson.databind.node.ObjectNode)resolution).set("engineeringPlan",plan);
                audit("MOLD_APPLICATION_ENGINEERING_CONFIRM",id,Map.of("before",Objects.requireNonNullElse(MoldEngineeringPlan.from(row),json.nullNode()),"after",plan,"reason",input.reason()),request,access.actor());
            }
            var materials=new TreeSet<String>();
            if(input.materialCodes()==null){var stored=coding.has("materialCodes")?coding.path("materialCodes"):coding.path("m").path("materialCodes");stored.forEach(value->materials.add(value.asText()));if(materials.isEmpty()&&hasValidCodes(text(row.get("generatedCodes"))))for(String code:MoldApplicationForms.codes(text(row.get("generatedCodes"))))materials.add(code.substring(3,5));if(materials.isEmpty()){var known=codes.researchMaterials((Long)row.get("productLineId"));if(text(known.get("conflict"))==null)for(Object code:(List<?>)known.get("materialCodes"))materials.add(code.toString());}}
            else for(String code:input.materialCodes()){if(com.yuewei.plm.common.util.ProductBusinessCodeGenerator.moldPartType(code)==null)throw invalid("开模材质须为10或20");materials.add(code);}
            if(usesSubmittedReservation&&input.materialCodes()!=null){
                String submittedCodes=repo.submittedResearchMoldCodes(row);
                if(submittedCodes==null)throw invalid("找不到本次送审的模具编码预留，请核对原申请");
                var submittedMaterials=new TreeSet<String>();
                for(String code:MoldApplicationForms.codes(submittedCodes))
                    submittedMaterials.add(codes.parseMoldCode(code,null,null,null).materialCode());
                if(!materials.equals(submittedMaterials))throw invalid("送审后不能修改已预留模具编码对应的材质");
            }
            String operation=input.operationCode()==null?text(coding.path("operationCode")):text(input.operationCode());if(input.operationCode()!=null&&operation!=null)operation=productCoding.requireOperationCode(operation);
            var made=new ArrayList<String>();coding.path("m").path("materialCodes").forEach(value->made.add(value.asText()));if(!materials.containsAll(made))throw invalid("已建档的模具材质须保留，不能在编码资料中取消原模具身份");
            var before=coding.deepCopy();var values=(com.fasterxml.jackson.databind.node.ObjectNode)coding;values.set("materialCodes",repo.node(repo.json(materials)));if(input.materialCodes()!=null)values.put("materialSource","explicit");values.put("operationCode",Objects.toString(operation,""));values.put("status","pending");
            ((com.fasterxml.jackson.databind.node.ObjectNode)resolution).set("researchCoding",coding);
            repo.jdbc().update("update plm_mold_application set execution_resolution_json=?::jsonb,provisioning_status=case when mold_set_id is not null then provisioning_status else 'pending' end,version_no=version_no+1,updated_at=now(),updated_by=? where application_id=?",repo.json(resolution),access.actor().username(),id);
            audit("MOLD_APPLICATION_RESEARCH_CODING_SAVE",id,Map.of("before",before,"after",coding),request,access.actor());
        });autoProvision(id,false);return detail(id);
    }
    record ResearchPhoneSelection(Long phoneModelId,long projectVersion) {}
    ResearchPhoneSelection researchPhoneSelection(Map<String,Object> row){
        var plan=MoldEngineeringPlan.from(row);if(MoldEngineeringPlan.present(plan))return new ResearchPhoneSelection(plan.hasNonNull("codePhoneModelId")?plan.path("codePhoneModelId").asLong():null,-1);
        if(row.get("phoneModelId")!=null)return new ResearchPhoneSelection((Long)row.get("phoneModelId"),-1);
        long project=((Number)row.get("productLineId")).longValue();var versions=repo.jdbc().queryForList("select coalesce((data->>'version')::bigint,0) as version from plm_product_development_state where product_id=?",project);long version=versions.isEmpty()?0:((Number)versions.get(0).get("version")).longValue();
        var context=Objects.requireNonNull(productDevelopment,"ProductDevelopmentService is required for research phone scope").moldApplicationPreviewContext(project,null,version);
        return new ResearchPhoneSelection((Long)context.get("phoneModelId"),version);
    }
    void linkAuthorizedResearchMold(long project,long application){Objects.requireNonNull(productDevelopment,"ProductDevelopmentService is required for research mold links").linkAuthorizedResearchMold(project,application);}
    public void retryResearchProject(long projectId){
        access.requireProduct(projectId);
        if(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()&&org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive()){
            org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(new org.springframework.transaction.support.TransactionSynchronization(){@Override public void afterCommit(){retryResearchProjectNow(projectId,true);}});
        }else retryResearchProjectNow(projectId,false);
    }
    private void retryResearchProjectNow(long projectId,boolean afterCommit){
        var lookup=tx();if(afterCommit)lookup.setPropagationBehavior(org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        var ids=lookup.execute(status->repo.jdbc().queryForList("select application_id from plm_mold_application where product_line_id=? and source_system='plm' and source_snapshot_json->'researchSubmission'->>'mode'='research' and approval_granted and (provisioning_status in ('pending','blocked') or execution_resolution_json->'researchCoding'->>'status'='pending') and execution_status not in ('paused','terminated') and deleted_flag=0 order by application_id",Long.class,projectId));
        // Release one application's phone/project locks before starting the next phone.
        for(Long id:ids)autoProvision(id,false,afterCommit);
    }
    private void autoProvision(long id){autoProvision(id,true);}
    private void autoProvision(long id,boolean applicantContext){autoProvision(id,applicantContext,false);}
    private void autoProvision(long id,boolean applicantContext,boolean afterCommit){
        var fresh=tx();fresh.setPropagationBehavior(org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        try{if(afterCommit)fresh.executeWithoutResult(status->provisionAsActor(id,applicantContext));else provisionAsActor(id,applicantContext);}
        catch(Exception failure){if(afterCommit)fresh.executeWithoutResult(status->recordProvisioningFailure(id,failure));else recordProvisioningFailure(id,failure);}
    }
    private void provisionAsActor(long id,boolean applicantContext){
        var rows=repo.jdbc().queryForList("""
            select applicant_id,source_system from plm_mold_application
             where application_id=? and approval_granted
               and (source_system<>'dingtalk' or (remote_status='COMPLETED' and lower(coalesce(remote_result,'')) in ('agree','approve')))
               and ((source_system='plm' and authorization_json->>'evidenceSource' in ('task','approval_node') and nullif(authorization_json->>'taskId','') is not null)
                 or (source_system='dingtalk' and dingtalk_auto_provision and dingtalk_code_request_id is not null
                     and authorization_json->>'evidenceSource' in ('task','operation')
                     and (nullif(authorization_json->>'taskId','') is not null or nullif(authorization_json->>'operationKey','') is not null)))
               and coalesce(source_snapshot_json->'engineeringPlan'->>'handling','')<>'shared_existing'
               and (mold_set_id is null or source_snapshot_json->'researchSubmission'->>'mode'='research')
               and (provisioning_status in ('pending','blocked') or execution_resolution_json->'researchCoding'->>'status'='pending')
               and execution_status not in ('paused','terminated')
            """,id);if(rows.isEmpty()||conversion==null)return;
        var previous=CurrentUserContext.get();try{
            boolean dingtalk="dingtalk".equals(rows.get(0).get("source_system"));
            if(dingtalk){var actorRows=repo.jdbc().queryForList("select user_id,username,display_name from sys_user where all_permissions=true and status='active' and deleted_flag=0 order by user_id limit 1");if(actorRows.size()!=1)throw invalid("没有可用的系统工程账号，钉钉审批无法自动建档");var who=actorRows.get(0);CurrentUserContext.set(new CurrentUser(((Number)who.get("user_id")).longValue(),who.get("username").toString(),who.get("display_name").toString(),true));}
            else if(applicantContext){var actorRows=repo.jdbc().queryForList("select user_id,username,display_name,all_permissions from sys_user where user_id=? and status='active' and deleted_flag=0",rows.get(0).get("applicant_id"));if(actorRows.size()!=1)throw invalid("申请人的真实账号已停用，请工程核对");var who=actorRows.get(0);CurrentUserContext.set(new CurrentUser(((Number)who.get("user_id")).longValue(),who.get("username").toString(),who.get("display_name").toString(),Boolean.TRUE.equals(who.get("all_permissions"))));}
            conversion.convertAutomatically(id);
        }
        finally{if(previous.isPresent())CurrentUserContext.set(previous.get());else CurrentUserContext.clear();}
    }
    private void recordProvisioningFailure(long id,Exception failure){String message=failure instanceof BusinessException?failure.getMessage():"自动建档失败，请工程核对目标后重试";repo.jdbc().update("update plm_mold_application set provisioning_status=case when mold_set_id is not null and source_snapshot_json->'researchSubmission'->>'mode'='research' then provisioning_status else 'blocked' end,provisioning_error=?,updated_at=now() where application_id=? and (mold_set_id is null or source_snapshot_json->'researchSubmission'->>'mode'='research')",message.length()>512?message.substring(0,512):message,id);}
    public void formalizeInternalApprovalNode(long id,long approvalInstanceId,long taskId,String nodeCode,long approverUserId){
        var task=repo.jdbc().queryForList("select t.status,i.application_id,i.status as instance_status from plm_mold_approval_task t join plm_mold_approval_instance i on i.instance_id=t.instance_id where t.task_id=? and t.instance_id=?",taskId,approvalInstanceId);
        if(task.size()!=1||!"approved".equals(task.get(0).get("status"))||!Objects.equals(((Number)task.get(0).get("application_id")).longValue(),id))throw invalid("编码建档动作没有对应的已通过审批节点");
        var actorRows=repo.jdbc().queryForList("select user_id,username,display_name from sys_user where user_id=? and status='active' and deleted_flag=0",approverUserId);
        if(actorRows.size()!=1)throw invalid("审批节点操作人已停用，编码建档动作待核对");
        var approver=actorRows.get(0);
        var systemRows=repo.jdbc().queryForList("select user_id,username,display_name from sys_user where all_permissions=true and status='active' and deleted_flag=0 order by user_id limit 1");
        if(systemRows.size()!=1)throw invalid("没有可用的系统工程账号，编码建档动作无法执行");
        var system=systemRows.get(0);var previous=CurrentUserContext.get();
        try{
            CurrentUserContext.set(new CurrentUser(((Number)system.get("user_id")).longValue(),system.get("username").toString(),Objects.toString(system.get("display_name"),system.get("username").toString()),true));
            tx().executeWithoutResult(status->{
                var row=require(id,true);
                if(!"plm".equals(row.get("sourceSystem")))throw invalid("只有 PLM 内部审批申请可以执行编码建档");
                if(Boolean.TRUE.equals(row.get("approvalGranted")))return;
                var proof=new LinkedHashMap<String,Object>();proof.put("evidenceSource","approval_node");proof.put("taskId",Long.toString(taskId));proof.put("approvalInstanceId",Long.toString(approvalInstanceId));proof.put("nodeCode",nodeCode);proof.put("approverUserId",Long.toString(approverUserId));proof.put("approverName",Objects.toString(approver.get("display_name"),Objects.toString(approver.get("username"),"")));proof.put("approvedAt",OffsetDateTime.now().toString());
                repo.jdbc().update("update plm_mold_application set approval_granted=true,status='completed',remote_status='COMPLETED',remote_result='agree',approval_no=coalesce(nullif(approval_no,''),?),authorization_json=coalesce(authorization_json,'{}'::jsonb)||?::jsonb,provisioning_status=case when mold_set_id is null then 'pending' else provisioning_status end,updated_at=now(),updated_by=? where application_id=?", "PLM-"+approvalInstanceId,repo.json(proof),system.get("username"),id);
                conversion.convertAutomatically(id);
                repo.jdbc().update("update plm_mold_application set approval_granted=false,status='submitted',remote_status='RUNNING',remote_result=null,source_finished_at=null,updated_at=now(),updated_by=? where application_id=? and source_system='plm'",system.get("username"),id);
                audit("MOLD_APPLICATION_INTERNAL_NODE_CODE_FORMALIZE",id,proof,null,access.actor());
            });
        }finally{if(previous.isPresent())CurrentUserContext.set(previous.get());else CurrentUserContext.clear();}
    }
    public void grantInternalApproval(long id,long approvalInstanceId,long taskId){
        var actor=access.actor();
        tx().executeWithoutResult(transaction->{
            var row=require(id,true);
            if(!"plm".equals(row.get("sourceSystem")))throw invalid("只有PLM内部审批申请可以生成系统授权");
            var proof=Map.of("evidenceSource","approval_node","taskId",Long.toString(taskId),"approvalInstanceId",Long.toString(approvalInstanceId),
                "approverUserId",Long.toString(actor.userId()),"approverName",actor.displayName(),"approvedAt",OffsetDateTime.now().toString());
            repo.jdbc().update("update plm_mold_application set status='completed',remote_status='COMPLETED',remote_result='agree',approval_granted=true,source_finished_at=now(),authorization_json=coalesce(authorization_json,'{}'::jsonb)||?::jsonb,provisioning_status=case when mold_set_id is null then 'pending' else provisioning_status end,updated_at=now(),updated_by=? where application_id=?",repo.json(proof),actor.username(),id);
        });
        if(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()&&org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive()){
            org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(new org.springframework.transaction.support.TransactionSynchronization(){@Override public void afterCommit(){autoProvision(id);}});
        }else autoProvision(id);
    }
    public Map<String,Object> resolve(long id,Resolution input,HttpServletRequest request){
        convertPermission();if(text(input.reason())==null)throw invalid("请填写工程处理原因");if(!Set.of("resume","terminate").contains(input.action()))throw invalid("处理方式无效");var actor=access.actor();return tx().execute(tx->{var row=require(id,true);if(((Number)row.get("version")).longValue()!=input.version())throw new BusinessException(40901,"申请已更新，请刷新");if(row.get("executionResolution") instanceof JsonNode resolution&&resolution.path("historicalAssociation").path("associationOnly").asBoolean())throw invalid("此申请仅补历史关联，不授予执行；新增执行须通过PLM申请");if(!"paused".equals(row.get("executionStatus")))throw invalid("只可处理暂停的申请");var proof=Map.of("action",input.action(),"reason",input.reason(),"actorId",actor.userId(),"actorName",actor.displayName(),"resolvedAt",OffsetDateTime.now().toString(),"approvalState",row.get("executionException") instanceof JsonNode exception?exception.path("key").asText():"");repo.jdbc().update("update plm_mold_application set execution_status=?,execution_resolution_json=coalesce(execution_resolution_json,'{}'::jsonb)||?::jsonb,version_no=version_no+1,updated_at=now() where application_id=?","resume".equals(input.action())?"active":"terminated",repo.json(proof),id);audit("MOLD_APPLICATION_EXECUTION_RESOLVE",id,proof,request,actor);if("resume".equals(input.action())&&row.get("moldSetId") instanceof Number moldSetId&&crmScheduleSync!=null)crmScheduleSync.enqueueCurrent(moldSetId.longValue(),"approval-execution-resumed");return detail(id);});
    }
    @Scheduled(fixedDelayString="${app.mold-application.sync-interval-ms:900000}",initialDelayString="${app.mold-application.sync-initial-delay-ms:900000}")
    public void scheduled(){if(props.isEnabled()&&props.isReadSyncEnabled()){try{sync(Instant.now().minus(Duration.ofDays(3)),Instant.now());}catch(Exception ignored){}for(Long id:repo.jdbc().queryForList("select application_id from plm_mold_application where ((source_system='plm' and source_snapshot_json->'researchSubmission'->>'mode'='research') or (source_system='dingtalk' and dingtalk_auto_provision and remote_status='COMPLETED' and lower(coalesce(remote_result,'')) in ('agree','approve'))) and approval_granted and (provisioning_status in ('pending','blocked') or execution_resolution_json->'researchCoding'->>'status'='pending') and execution_status not in ('paused','terminated') and deleted_flag=0 order by application_id",Long.class))autoProvision(id);}}
    @Override public void run(ApplicationArguments args)throws Exception{
        if(!props.isEnabled()||props.getImportDirectory().isBlank())return;
        backupImport.run(Path.of(props.getImportDirectory()),props.getProcessCode());
    }
}
