package com.yuewei.plm.module.moldapplication;

import com.yuewei.plm.module.project.ProjectRegistration;

import com.fasterxml.jackson.databind.JsonNode;
import com.yuewei.plm.common.exception.BusinessException;
import com.yuewei.plm.common.util.ProductCodeGenerator;
import com.yuewei.plm.module.masterdata.ProductMoldLifecycleService;
import com.yuewei.plm.module.moldsharing.MoldShareMappingService;
import com.yuewei.plm.module.workflow.service.WorkflowTemplateService;
import com.yuewei.plm.module.moldreference.MoldCompatibilityPolicy;
import com.yuewei.plm.repository.ProductRepository;
import com.yuewei.plm.repository.entity.Product;
import jakarta.servlet.http.HttpServletRequest;
import java.time.*;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import static com.yuewei.plm.module.moldapplication.MoldApplicationForms.*;

@Service @RequiredArgsConstructor
public class MoldApplicationConversion {
    private final MoldApplicationRepository repo;private final MoldApplicationService service;
    private final MoldApplicationCodes codes;private final ProductRepository products;
    private final ProductCodeGenerator productCodes;private final WorkflowTemplateService templates;
    private final com.yuewei.plm.module.pilot.PilotAccessService access;private final PlatformTransactionManager transactions;
    @org.springframework.beans.factory.annotation.Autowired private com.yuewei.plm.module.product.service.ResearchProductCodingService productCoding;
    @org.springframework.beans.factory.annotation.Autowired private com.yuewei.plm.module.manufacturing.ManufacturingIdentityService manufacturing;
    @org.springframework.beans.factory.annotation.Autowired private com.yuewei.plm.common.util.ProductBusinessCodeGenerator businessCodes;
    @org.springframework.beans.factory.annotation.Autowired private com.yuewei.plm.module.collaboration.CollaborationService collaboration;
    @org.springframework.beans.factory.annotation.Autowired private DingTalkPhoneModelCombinationService phoneCombinations;
    public record Convert(long version,String mode,Long projectId,Long itemId,Long moldSetId,boolean confirmCompatibility,Long phoneModelId,boolean reuseExisting,String compatibilityDigest) {
        public Convert(long version,String mode,Long projectId,Long itemId,Long moldSetId,boolean confirmCompatibility) {this(version,mode,projectId,itemId,moldSetId,confirmCompatibility,null,false,null);}
    }
    public record AssociationPreview(Long phoneModelId,Long productLineId) {}
    public record Association(long version,Long phoneModelId,long productLineId,Long projectId,Long itemId,Long moldSetId,String reason,boolean confirmPhoneCorrection) {}
    private Map<String,Object> historical(long id,boolean lock){
        service.convertPermission();var row=service.require(id,lock);
        if(!"dingtalk".equals(row.get("sourceSystem")))throw invalid("此入口仅核对历史申请；PLM新执行继续使用原建档流程");return row;
    }
    public Map<String,Object> associationPreview(long id,AssociationPreview selection){
        var row=historical(id,false);var lines=repo.jdbc().queryForList("select p.product_id as \"productId\",p.product_name as \"productName\" from plm_product p where p.product_type='product_line' and p.deleted_flag=0 and "+access.visibleSqlClause("product","p.product_id")+" order by p.product_name,p.product_id");
        Long line=selection.productLineId()==null?(Long)row.get("productLineId"):selection.productLineId();
        if(line==null)try{line=((Number)applicationConfig(row).get("productLineId")).longValue();}catch(BusinessException ignored){}
        Long phoneId=selection.phoneModelId()==null?(Long)row.get("phoneModelId"):selection.phoneModelId();Map<String,Object> phone=phoneId==null?null:codes.references().requireEnabledModels(List.of(phoneId)).get(phoneId);
        var projects=new ArrayList<Map<String,Object>>();var items=new ArrayList<Map<String,Object>>();var sets=new ArrayList<Map<String,Object>>();
        Map<String,Object> researchProject=null;
        if(line!=null){
            final long selectedLine=line;if(lines.stream().noneMatch(value->Objects.equals(value.get("productId"),selectedLine)))throw invalid("所选产品线不存在或未获授权");
            researchProject=researchAssociationProject(row,line);
            if(researchProject==null){
            projects.addAll(repo.jdbc().queryForList("select p.product_id as \"projectId\",p.product_name as \"productName\",p.model,p.phone_model_code as \"phoneModelCode\",p.phone_model_member_id as \"phoneModelId\",ip.item_id as \"linkedItemId\" from plm_product p left join plm_collaboration_item_project ip on ip.project_id=p.product_id where "+ProjectRegistration.modelCandidateSql("p")+" and p.deleted_flag=0 and p.parent_product_id=? and "+access.visibleSqlClause("product","p.product_id")+" order by p.product_id desc",line));
            for(var project:projects){String problem=phone==null?"请先选择标准手机":associationProjectProblem(project,phone);project.put("blockedReason",problem);}
            items.addAll(repo.jdbc().queryForList("select i.item_id as \"itemId\",coalesce(i.mold_name,i.style_name) as \"moldName\",i.compatible_models as \"compatibleModels\",coalesce(nullif(i.engraved_code,''),i.phone_model_code) as \"engravedCode\" from plm_collaboration_item i where i.deleted_flag=0 and i.product_line_id=? and "+access.visibleSqlClause("item","i.item_id")+" order by i.item_id desc",line));
            for(var project:projects)if(project.get("linkedItemId")!=null&&items.stream().noneMatch(item->Objects.equals(item.get("itemId"),project.get("linkedItemId")))){project.put("blockedReason","该项目已关联未获授权的模具主档，请联系工程或管理员核对");project.remove("linkedItemId");}
            sets.addAll(repo.jdbc().queryForList(associationSetSql()+" where i.product_line_id=? and i.deleted_flag=0 and s.deleted_flag=0 and "+access.visibleSqlClause("item","i.item_id")+" and "+access.visibleSqlClause("mold","s.mold_set_id")+" order by s.item_id,s.set_no",line));
            for(var set:sets)set.put("blockedReason",hasPhysicalFacts(set)?null:"该套仍属拟制或缺少实物事实，请先在模具详情核对实物");
            }
        }
        var result=new LinkedHashMap<String,Object>();result.put("application",service.detail(id));result.put("productLines",lines);result.put("selectedProductLineId",line);result.put("standardPhone",phone);result.put("projects",projects);result.put("items",items);result.put("sets",sets);result.put("researchProject",researchProject);return result;
    }
    private Map<String,Object> researchAssociationProject(Map<String,Object> row,long line){
        var values=repo.jdbc().queryForList("select product_id as \"projectId\",product_name as \"productName\" from plm_product where product_id=? and product_type='product_line' and development_mode='launch_v1' and deleted_flag=0",line);
        if(values.isEmpty())return null;
        if(!service.usesResearchProcess(row))throw invalid("新品项目须关联LEMOS-新产品开模审批，不能使用型号开模流程");
        return values.get(0);
    }
    private static String associationSetSql(){return """
        select s.mold_set_id as "moldSetId",s.item_id as "itemId",s.set_no as "setNo",s.set_name as "setName",s.opened_date as "openedDate",s.actual_ship_date as "actualShipDate",
          pc.physical_status as "pcPhysicalStatus",tpu.physical_status as "tpuPhysicalStatus",pc.status as "pcStatus",tpu.status as "tpuStatus",
          pc.factory_arrival_date as "pcArrival",tpu.factory_arrival_date as "tpuArrival",pc.acceptance_status as "pcAcceptanceStatus",tpu.acceptance_status as "tpuAcceptanceStatus",
          pc.acceptance_date as "pcAcceptanceDate",tpu.acceptance_date as "tpuAcceptanceDate",pc.original_mold_code as "pcCode",tpu.original_mold_code as "tpuCode"
        from plm_collaboration_mold_set s join plm_collaboration_item i on i.item_id=s.item_id
          left join plm_collaboration_mold_part pc on pc.mold_set_id=s.mold_set_id and pc.part_type='PC'
          left join plm_collaboration_mold_part tpu on tpu.mold_set_id=s.mold_set_id and tpu.part_type='TPU'
        """;}
    private static boolean hasPhysicalFacts(Map<String,Object> set){return !"unknown".equals(MoldCompatibilityPolicy.partState(set,"pc"))||!"unknown".equals(MoldCompatibilityPolicy.partState(set,"tpu"))||set.get("openedDate")!=null||set.get("actualShipDate")!=null;}
    private String associationProjectProblem(Map<String,Object> project,Map<String,Object> phone){
        Long identity=(Long)project.get("phoneModelId");long selected=((Number)phone.get("phoneModelId")).longValue();
        if(identity!=null)return identity==selected?null:"项目属于另一标准手机，请选择正确项目；不能按同码关联";
        if(phone.get("codeItemId")==null)return "该项目尚未关联标准手机且原编码不足，请先在历史手机关系核对确认项目身份";
        var original=new LinkedHashMap<String,Object>();original.put("phone_model_member_id",null);original.put("phone_model_code",project.get("phoneModelCode"));original.put("model",project.get("model"));
        try{requireProjectPhoneData(original,selected,((Number)phone.get("codeItemId")).longValue());return null;}catch(BusinessException failure){return failure.getMessage();}
    }
    /** Save every verified level independently. No physical stock, codes, costs or OA result is created. */
    public Map<String,Object> associateHistory(long id,Association input,HttpServletRequest request){
        var original=historical(id,false);
        if(input.version()<1||input.productLineId()<1||input.phoneModelId()!=null&&input.phoneModelId()<1)throw invalid("请选择有效的产品及关联资料");
        if(text(input.reason())==null||input.reason().trim().length()>4000)throw invalid("请填写4000字以内的历史关联核对原因");
        if(input.moldSetId()!=null&&input.itemId()==null)throw invalid("关联具体套时须明确所属主档");
        return new TransactionTemplate(transactions).execute(tx->{
            service.lockPhones((Long)original.get("phoneModelId"),input.phoneModelId());var row=historical(id,true);
            if(((Number)row.get("version")).longValue()!=input.version())throw new BusinessException(40901,"历史申请已更新，请刷新核对");
            access.requireProduct(input.productLineId());
            com.yuewei.plm.module.masterdata.ProductMoldLifecycleService.requireActive(repo.jdbc(),"product",input.productLineId());
            if(researchAssociationProject(row,input.productLineId())!=null){
                if(input.projectId()!=null&&!Objects.equals(input.projectId(),input.productLineId())||input.itemId()!=null||input.moldSetId()!=null)throw invalid("此处仅关联新品项目；模具及制造资料须另行工程确认");
                if(!Objects.equals(input.phoneModelId(),row.get("phoneModelId")))throw invalid("关联新品项目不改写原申请的手机范围，请保留原手机关联");
                var after=associationLinks(row);after.put("productLineId",input.productLineId());after.put("projectId",input.productLineId());
                return saveAssociation(id,row,after,input.reason(),request);
            }
            if(input.phoneModelId()==null)throw invalid("请选择标准手机和产品；项目、主档、套可分层补齐");
            if(row.get("phoneModelId")!=null&&!Objects.equals(row.get("phoneModelId"),input.phoneModelId())&&!input.confirmPhoneCorrection())throw invalid("历史申请已关联另一标准手机；更正须明确确认并保留原因");
            var phone=codes.references().requireEnabledModels(List.of(input.phoneModelId())).get(input.phoneModelId());
            if(input.itemId()!=null)com.yuewei.plm.module.masterdata.ProductMoldLifecycleService.requireActive(repo.jdbc(),"item",input.itemId());
            if(input.moldSetId()!=null)com.yuewei.plm.module.masterdata.ProductMoldLifecycleService.requireActive(repo.jdbc(),"mold_set",input.moldSetId());
            if(input.itemId()!=null){access.requireItem(input.itemId());var items=repo.jdbc().queryForList("select product_line_id from plm_collaboration_item where item_id=? and deleted_flag=0 for update",input.itemId());if(items.size()!=1||!Objects.equals(items.get(0).get("product_line_id"),input.productLineId()))throw invalid("模具主档与所选产品不一致");}
            if(input.projectId()!=null){
                access.requireProduct(input.projectId());
                var projects=repo.jdbc().queryForList("select product_id as \"projectId\",parent_product_id as \"productLineId\",phone_model_member_id as \"phoneModelId\",phone_model_code as \"phoneModelCode\",model from plm_product p where product_id=? and "+ProjectRegistration.modelCandidateSql("p")+" and deleted_flag=0 for update",input.projectId());
                if(projects.size()!=1||!Objects.equals(projects.get(0).get("productLineId"),input.productLineId()))throw invalid("项目与所选产品不一致");
                String problem=associationProjectProblem(projects.get(0),phone);if(problem!=null)throw invalid(problem);
                var owners=repo.jdbc().queryForList("select item_id from plm_collaboration_item_project where project_id=?",Long.class,input.projectId());
                if(!owners.isEmpty()&&input.itemId()!=null&&!owners.get(0).equals(input.itemId()))throw invalid("项目已关联其他主档，不能自动转移");
            }
            if(input.moldSetId()!=null){access.requireMold(input.moldSetId());var sets=repo.jdbc().queryForList(associationSetSql()+" where s.mold_set_id=? and s.deleted_flag=0 and i.deleted_flag=0 for update of s",input.moldSetId());if(sets.size()!=1||!Objects.equals(sets.get(0).get("itemId"),input.itemId()))throw invalid("具体套不属于所选主档");if(!hasPhysicalFacts(sets.get(0)))throw invalid("该套仍属拟制或缺少开工／实物事实，请先在模具详情补录依据");}
            var after=new LinkedHashMap<String,Object>();after.put("phoneCodeItemId",phone.get("codeItemId"));after.put("phoneModelId",input.phoneModelId());after.put("productLineId",input.productLineId());after.put("projectId",input.projectId());after.put("itemId",input.itemId());after.put("moldSetId",input.moldSetId());
            return saveAssociation(id,row,after,input.reason(),request);
        });
    }
    private Map<String,Object> saveAssociation(long id,Map<String,Object> row,Map<String,Object> after,String reason,HttpServletRequest request){
            var actor=access.actor();
            if(after.equals(associationLinks(row)))return service.detail(id);
            var proof=new LinkedHashMap<String,Object>();proof.put("associationOnly",true);proof.put("reason",reason.trim());proof.put("actorId",actor.userId());proof.put("actorName",actor.displayName());proof.put("associatedAt",OffsetDateTime.now().toString());proof.put("before",associationLinks(row));proof.put("after",after);
            var resolution=row.get("executionResolution") instanceof JsonNode value&&value.isObject()?(com.fasterxml.jackson.databind.node.ObjectNode)value.deepCopy():(com.fasterxml.jackson.databind.node.ObjectNode)repo.node("{}");resolution.set("historicalAssociation",repo.node(repo.json(proof)));
            if(after.get("itemId")!=null&&after.get("projectId")!=null)repo.jdbc().update("insert into plm_collaboration_item_project(item_id,project_id,linked_by) values(?,?,?) on conflict(project_id) do nothing",after.get("itemId"),after.get("projectId"),actor.username());
            repo.jdbc().update("update plm_mold_application set phone_model_id=?,phone_code_item_id=?,product_line_id=?,project_id=?,item_id=?,mold_set_id=?,execution_resolution_json=?::jsonb,version_no=version_no+1,updated_at=now(),updated_by=? where application_id=?",after.get("phoneModelId"),after.get("phoneCodeItemId"),after.get("productLineId"),after.get("projectId"),after.get("itemId"),after.get("moldSetId"),repo.json(resolution),actor.username(),id);
            service.audit("MOLD_APPLICATION_HISTORY_ASSOCIATE",id,proof,request,actor);return service.detail(id);
    }
    private static Map<String,Object> associationLinks(Map<String,Object> row){var value=new LinkedHashMap<String,Object>();for(String key:List.of("phoneModelId","phoneCodeItemId","productLineId","projectId","itemId","moldSetId"))value.put(key,row.get(key));return value;}
    private Map<String,Object> eligible(long id,boolean lock){var row=service.require(id,lock);service.requireModelExecution(row);if(row.get("projectId")!=null&&!hasPhoneCombinationRegistration(row))return row;
        if("reuse".equals(row.get("executionIntent")))throw invalid("沿用已有模具须通过明确的工程关系及项目关联办理，不从旧申请另建制造资料");
        if("new_set".equals(row.get("executionIntent"))&&!MoldEngineeringPlan.present(MoldEngineeringPlan.from(row)))throw invalid("加开一套前请补齐工程规格及原制造关系，不能从旧手机选择另建制造资料");
        if(!Boolean.TRUE.equals(row.get("approvalGranted"))||"TERMINATED".equals(row.get("remoteStatus")))throw invalid("申请尚未取得明确同意，或已终止");
        if(text(row.get("approvalNo"))==null)throw invalid("审批编号尚未同步完整，请先补拉再转换");
        if(!hasValidCodes(text(row.get("generatedCodes"))))throw invalid("历史申请缺少完整有效模具编码，须先在钉钉完善并同步；不能只转换其中部分编码");return row;}
    public Map<String,Object> preview(long id){return preview(id,false);}
    private Map<String,Object> preview(long id,boolean automatic){if(!automatic)service.convertPermission();var original=service.require(id,false);if(MoldApplicationService.researchSubmission(original)){var detail=service.detail(id);return Map.of("application",detail,"researchCoding",detail.get("researchCoding"));}var row=eligible(id,false);var config=applicationConfig(row);long line=((Number)config.get("productLineId")).longValue();access.requireProduct(line);
        List<String> codeValues=MoldApplicationForms.codes(text(row.get("generatedCodes")));Set<String> prefixes=new HashSet<>(),phoneCodes=new HashSet<>(),materials=new HashSet<>();for(String code:codeValues){var parts=businessCodes.parseMoldCode(code,null,null,null);prefixes.add(parts.productSpecificCode());materials.add(parts.materialCode());phoneCodes.add(parts.phoneModelCode());}
        var reservation=codes.reservedCompatibility(id,text(row.get("generatedCodes")));
        if(prefixes.size()!=1||!prefixes.contains(config.get("productSpecificCode"))||(phoneCodes.size()!=1&&reservation==null))throw invalid("审批模具编码与产品线配置不一致，须人工核对");
        var allowed=new HashSet<String>();for(var material:(JsonNode)config.get("materials"))allowed.add(material.path("code").asText());if(!allowed.containsAll(materials))throw invalid("审批材质编码尚未配置对应 PC/TPU 部件");
        String phoneCode=phoneCodes.iterator().next();Long codeItemId=row.get("phoneCodeItemId")==null?null:((Number)row.get("phoneCodeItemId")).longValue();
        var phone=repo.jdbc().queryForList("select code_item_id as \"codeItemId\",code_value as \"codeValue\",code_name as \"codeName\" from plm_code_item where code_type='phone_model' and "+(codeItemId==null?"code_value=?":"code_item_id=?")+" and deleted_flag=0",codeItemId==null?phoneCode:codeItemId);
        if(phone.size()!=1)throw invalid("四位型号编码尚未正确关联本地主数据，请管理员核对");
        phoneCode=phone.get(0).get("codeValue").toString();codeItemId=((Number)phone.get(0).get("codeItemId")).longValue();
        if(text(row.get("instanceId"))!=null&&repo.jdbc().queryForObject("select count(*) from plm_product where deleted_flag=0 and source_instance_id=? and (product_type<>'model_variant' or parent_product_id is distinct from ?)",Integer.class,row.get("instanceId"),line)>0)throw new BusinessException(40901,"同一审批实例已关联其他产品线或记录，请管理员人工核对");
        var matches=projectMatches(row,line,phoneCode,true);
        var items=repo.jdbc().queryForList("select i.item_id as \"itemId\",i.style_name as \"styleName\",i.compatible_models as \"compatibleModels\" from plm_collaboration_item i where i.deleted_flag=0 and i.product_line_id=? and (i.phone_model_code=? or lower(regexp_replace(btrim(i.compatible_models),'\\s+',' ','g'))=lower(regexp_replace(btrim(?),'\\s+',' ','g'))) and "+access.visibleSqlClause("item","i.item_id"),line,phoneCode,row.get("model"));
        if(row.get("targetItemId")!=null&&items.stream().noneMatch(item->Objects.equals(item.get("itemId"),row.get("targetItemId")))){access.requireItem(((Number)row.get("targetItemId")).longValue());items.addAll(repo.jdbc().queryForList("select item_id as \"itemId\",style_name as \"styleName\",compatible_models as \"compatibleModels\" from plm_collaboration_item where item_id=? and product_line_id=? and deleted_flag=0",row.get("targetItemId"),line));}
        var compatible=codes.references().compatibilityOptions(line,codeItemId,null);
        for(var match:compatible)if(items.stream().noneMatch(item->Objects.equals(item.get("itemId"),match.get("itemId"))))items.add(Map.of("itemId",match.get("itemId"),"styleName",match.get("styleName"),"compatibleModels",match.get("modelName")));
        List<Map<String,Object>> inventory=new ArrayList<>();for(String code:codeValues)inventory.addAll(repo.jdbc().queryForList("""
            select ? as "moldCode",i.inventory_id as "inventoryId",i.product_id as "inventoryProductId",
              mc.product_mold_code_id as "productMoldCodeId",mc.product_id as "moldProductId",
              part.mold_set_id as "moldSetId",s.item_id as "itemId"
            from (select 1) seed left join plm_inventory i on upper(i.inventory_code)=? and i.deleted_flag=0
              left join plm_product_mold_code mc on upper(mc.mold_code)=? and mc.deleted_flag=0
              left join plm_collaboration_mold_part part on part.product_mold_code_id=mc.product_mold_code_id
              left join plm_collaboration_mold_set s on s.mold_set_id=part.mold_set_id and s.deleted_flag=0
            """,code,code,code));
        var output=new LinkedHashMap<String,Object>();output.put("application",service.detail(id));output.put("config",config);output.put("phoneCode",phoneCode);output.put("phoneMatches",phone);output.put("projects",matches);output.put("items",items);output.put("moldMatches",inventory);output.put("compatibleMolds",compatible);output.put("reservedCompatibility",reservation);return output;
    }
    @SuppressWarnings("unchecked")
    public Map<String,Object> convertAutomatically(long id){
        var row=service.require(id,false);if(MoldApplicationService.researchSubmission(row))return provisionResearch(id);service.requireModelExecution(row);String intent=Objects.toString(row.get("executionIntent"),"new");
        if(!automaticApprovalEvidence(row))throw invalid("钉钉审批同意证据未完整核实，请补拉有效审批任务或操作记录");
        if(row.get("phoneModelId")==null)throw invalid("标准手机身份未确认，请工程核对");
        return convert(id,new Convert(((Number)row.get("version")).longValue(),row.get("targetProjectId")==null?"create":"link",(Long)row.get("targetProjectId"),(Long)row.get("targetItemId"),"reuse".equals(intent)?(Long)row.get("targetMoldSetId"):null,true,(Long)row.get("phoneModelId"),"reuse".equals(intent),"reuse".equals(intent)?Objects.toString(((Map<?,?>)codes.reservedCompatibility(id,text(row.get("generatedCodes")))).get("compatibilityDigest"),null):null),null,true);
    }
    private boolean automaticApprovalEvidence(Map<String,Object> row){
        if(!(row.get("authorization") instanceof JsonNode proof)||date(text(proof.path("approvedAt")))==null)return false;
        String source=Objects.toString(row.get("sourceSystem"),"");String evidence=proof.path("evidenceSource").asText();
        if("plm".equals(source))return Set.of("task","approval_node").contains(evidence)&&text(proof.path("taskId"))!=null;
        return "dingtalk".equals(source)&&Boolean.TRUE.equals(row.get("dingtalkAutoProvision"))
            &&Set.of("task","operation").contains(evidence)
            &&(text(proof.path("taskId"))!=null||text(proof.path("operationKey"))!=null);
    }
    public Map<String,Object> convert(long id,Convert input,HttpServletRequest request){var row=service.require(id,false);if(MoldApplicationService.researchSubmission(row)){service.convertPermission();if(((Number)row.get("version")).longValue()!=input.version())throw new BusinessException(40901,"申请已被更新，请刷新预览");return provisionResearch(id);}if("dingtalk".equals(row.get("sourceSystem")))throw invalid("历史申请请使用核对并关联已有资料，不创建新的项目或实物套");return convert(id,input,request,false);}
    private Map<String,Object> applicationConfig(Map<String,Object> row){
        if(service.isDingTalkNewProductMoldFlow(row)){
            JsonNode form=row.get("form") instanceof JsonNode value?value:repo.node("{}");
            Long line=row.get("productLineId") instanceof Number value?value.longValue():null;
            return codes.dingTalkNewProductConfig(line,text(form.path("productName")));
        }
        return codes.config(text(row.get("tipo")));
    }
    private String applicationProductName(Map<String,Object> row){
        String name;
        if(service.isDingTalkNewProductMoldFlow(row)){
            JsonNode form=row.get("form") instanceof JsonNode value?value:repo.node("{}");
            name=text(form.path("productName"));
        }else name=text(row.get("tipo"));
        if(name==null)throw invalid("开模申请缺少产品名称或 Tipo");
        return name;
    }
    private boolean manuallyRegisteredCodes(Map<String,Object> row){
        return row.get("executionResolution") instanceof JsonNode resolution
            &&resolution.path("dingtalkCodeRegistration").path("manualCodeRegistration").asBoolean(false);
    }
    private boolean hasPhoneCombinationRegistration(Map<String,Object> row){
        return row.get("executionResolution") instanceof JsonNode resolution
            &&resolution.path("dingtalkCodeRegistration").path("phoneModelGroup").isObject();
    }
    private boolean phoneCombinationAlreadyProvisioned(Map<String,Object> row){
        if(!(row.get("executionResolution") instanceof JsonNode resolution))return false;
        JsonNode provisioned=resolution.path("dingtalkComboProvisioning");
        return provisioned.path("itemId").canConvertToLong()&&provisioned.path("itemId").asLong()>0
            &&provisioned.path("moldSetId").canConvertToLong()&&provisioned.path("moldSetId").asLong()>0;
    }
    private Map<String,Object> convert(long id,Convert input,HttpServletRequest request,boolean automatic){
        if(!automatic)service.convertPermission();var actor=access.actor();return new TransactionTemplate(transactions).execute(tx->{
            var row=eligible(id,true);if(row.get("projectId")!=null&&(!hasPhoneCombinationRegistration(row)||phoneCombinationAlreadyProvisioned(row)))return service.detail(id);
            if(((Number)row.get("version")).longValue()!=input.version())throw new BusinessException(40901,"申请已被更新，请刷新预览");
            if(!input.confirmCompatibility())throw invalid("请确认产品线、兼容型号和模具编码");
            if(input.moldSetId()!=null&&!input.reuseExisting())throw invalid("已有实物套须明确选择已确认共模复用；加开一套应创建新套，不能仅按同码关联");
            if(input.mode()==null||!Set.of("create","link").contains(input.mode()))throw invalid("请选择新建项目或关联已有项目");
            repo.jdbc().queryForObject("select pg_advisory_xact_lock(610131103)",(rs,n)->true);
            var p=preview(id,automatic);var config=(Map<String,Object>)p.get("config");long line=((Number)config.get("productLineId")).longValue();String phone=p.get("phoneCode").toString();
            JsonNode registration=row.get("executionResolution") instanceof JsonNode state?state.path("dingtalkCodeRegistration"):repo.node("{}");
            JsonNode groupSnapshot=registration.path("phoneModelGroup");
            DingTalkPhoneModelCombinationService.Combination phoneCombination=groupSnapshot.isObject()
                ?phoneCombinations.requireCurrentSnapshot(line,groupSnapshot,service.dingTalkPhoneCombinationMarking(row)):null;
            if(phoneCombination!=null&&input.reuseExisting())throw invalid("该组合申请登记的是新模具关系，不能按已有共模套复用；请先核对实际模具套关系");
            var engineeringPlan=MoldEngineeringPlan.from(row);MoldEngineeringPlan.requireCoding(engineeringPlan);boolean newSet=MoldEngineeringPlan.present(engineeringPlan)&&"new_set".equals(engineeringPlan.path("handling").asText());
            var adopted=newSet?MoldEngineeringPlan.resolveReferenced(manufacturing,line,engineeringPlan):List.<Map<String,Object>>of();Map<String,Object> adoptedProducts=null;Long manufacturingProject=null;
            if(newSet){
                if(!"new_set".equals(row.get("executionIntent"))||!Objects.equals(input.itemId(),adopted.get(0).get("itemId"))||!Objects.equals(row.get("targetItemId"),adopted.get(0).get("itemId"))||row.get("targetMoldSetId")!=null&&!Objects.equals(row.get("targetMoldSetId"),adopted.get(0).get("moldSetId")))throw invalid("加开原主档及来源套须与工程制造关系一致");
                adoptedProducts=adoptedProducts(line,id,adopted);if(!"ready".equals(adoptedProducts.get("status")))throw invalid(String.join("；",((List<?>)adoptedProducts.get("missingMessages")).stream().map(Object::toString).toList()));
                var targets=new LinkedHashSet<Long>();for(var relation:adopted)targets.add(((Number)relation.get("manufacturingProductId")).longValue());if(targets.size()!=1)throw invalid("本申请涉及多个制造物料，请分别核对办理；不能以第一个手机或物料代表全部范围");manufacturingProject=targets.iterator().next();
                if(input.projectId()!=null&&!Objects.equals(input.projectId(),manufacturingProject))throw invalid("加开目标须沿用工程确认的原制造型号产品");
            }
            var matches=(List<Map<String,Object>>)p.get("projects");var items=(List<Map<String,Object>>)p.get("items");var molds=(List<Map<String,Object>>)p.get("moldMatches");
            int allMatches=projectMatches(row,line,phone,false).size();
            if(phoneCombination!=null){
                var base=phoneCombination.moldCodeBase();
                if(!Objects.equals(row.get("phoneModelId"),base.phoneModelId())||!Objects.equals(phone,base.phoneModelCode()))throw invalid("登记的组合成员或模具基准与当前申请不一致");
                if(molds.stream().anyMatch(m->m.get("inventoryId")!=null||m.get("moldSetId")!=null))throw invalid("组合申请的模具编码已关联实物套或库存，请核对是否应办理复用或加开");
                if(input.mode().equals("link")&&input.projectId()==null)throw invalid("组合型号关联项目时须明确选择模具基准手机对应的项目");
                if(input.mode().equals("create")&&input.projectId()!=null)throw invalid("新建组合型号项目时不能同时指定已有项目");
            }
            if(phoneCombination==null&&!newSet&&allMatches>matches.size())throw new BusinessException(40103,"存在未获授权的同型号项目，请管理员核对关联，不能重复新建");
            List<String> moldCodes=MoldApplicationForms.codes(text(row.get("generatedCodes")));Map<String,Object> reused=null;var newSetSnapshot=codes.reservedNewSet(id,text(row.get("generatedCodes")));if(newSetSnapshot!=null){String actual=repo.jdbc().queryForObject("select coalesce(nullif(engraved_code,''),phone_model_code) from plm_collaboration_item where item_id=? and deleted_flag=0",String.class,newSetSnapshot.get("itemId"));if(!Objects.equals(((Number)newSetSnapshot.get("itemId")).longValue(),input.itemId())||!Objects.equals(newSetSnapshot.get("engravedCode"),actual))throw invalid("加开原主档或刻码已变化，请工程核对；不能自动替换正式审批目标");}
            Long standardPhoneId=(Long)row.get("phoneModelId");if(standardPhoneId==null)standardPhoneId=codes.reservedPhoneModelId(id,text(row.get("generatedCodes")));
            if(standardPhoneId!=null&&input.phoneModelId()!=null&&!standardPhoneId.equals(input.phoneModelId()))throw invalid("明确选择的标准手机与原预留记录不同，不能自动换型号");
            if(standardPhoneId==null)standardPhoneId=input.phoneModelId();
            if(standardPhoneId==null)throw invalid("历史申请的标准手机身份待核对，请明确选择后转入");
            if(standardPhoneId!=null&&phoneCombination==null)codes.references().requireSelectedPhone(standardPhoneId,((Number)((List<Map<String,Object>>)p.get("phoneMatches")).get(0).get("codeItemId")).longValue(),phone,service.codingModel(row));
            if(input.reuseExisting()) {
                if(input.phoneModelId()==null||input.itemId()==null||input.moldSetId()==null)throw invalid("复用须明确选择标准手机、共模档案及适用实物套");
                reused=codes.references().requireCompatibility(line,input.phoneModelId(),input.itemId(),input.moldSetId(),input.compatibilityDigest());
                var selectedPhones=(List<Map<String,Object>>)p.get("phoneMatches");if(((Number)reused.get("codeItemId")).longValue()!=((Number)selectedPhones.get(0).get("codeItemId")).longValue())throw invalid("申请手机原编码与选择的兼容成员不一致");
                var reserved=(Map<String,Object>)p.get("reservedCompatibility");if(reserved!=null&&(!Objects.equals(reserved.get("compatibilityDigest"),reused.get("compatibilityDigest"))||((Number)reserved.get("phoneModelId")).longValue()!=input.phoneModelId()||((Number)reserved.get("itemId")).longValue()!=input.itemId()||((Number)reserved.get("moldSetId")).longValue()!=input.moldSetId()))throw new BusinessException(40901,"已确认审批的复用关系与原预留快照不一致，不能自动换套");
                var parts=(JsonNode)reused.get("parts");moldCodes=new ArrayList<>();for(var part:parts)moldCodes.add(part.path("code").asText());
            } else if(p.get("reservedCompatibility")!=null)throw invalid("申请已明确预留原模具，转入时必须复用该套，不得重新建模具");
            boolean manuallyRegistered=manuallyRegisteredCodes(row);
            if(phoneCombination==null&&!newSet&&"create".equals(input.mode())&&(!matches.isEmpty()||(!input.reuseExisting()&&!"new_set".equals(row.get("executionIntent"))&&!manuallyRegistered&&molds.stream().anyMatch(m->m.get("inventoryId")!=null||m.get("productMoldCodeId")!=null||m.get("moldSetId")!=null))))throw new BusinessException(40901,"相同型号或模具编码已存在，请关联已有记录");
            Map<Long,Long> comboProjects=phoneCombination==null?Map.of():ensureDingTalkComboProjects(phoneCombination,line,config,row,moldCodes,actor.username());
            long project;
            if(phoneCombination!=null){
                project=Objects.requireNonNull(comboProjects.get(phoneCombination.moldCodeBasePhoneModelId()));
                if(input.projectId()!=null&&!Objects.equals(input.projectId(),project))throw invalid("所选项目不是 PLM 组合关系登记的模具基准手机项目");
                if(row.get("projectId") instanceof Number existingProject&&existingProject.longValue()!=project)throw invalid("申请已关联另一 PLM 项目，不能自动替换为组合基准项目");
            }
            else if(newSet)project=manufacturingProject;
            else if("link".equals(input.mode())) {
                if(input.projectId()==null||matches.stream().noneMatch(m->Objects.equals(((Number)m.get("projectId")).longValue(),input.projectId())))throw invalid("请选择预览中的已有同型号项目");
                access.requireProduct(input.projectId());
                if(standardPhoneId!=null) requireProjectPhone(input.projectId(),standardPhoneId,((Number)((List<Map<String,Object>>)p.get("phoneMatches")).get(0).get("codeItemId")).longValue());
                project=input.projectId();
            }
            else {
                Product parent=products.selectById(line);String name=applicationProductName(row)+" "+row.get("model");
                String projectCode=productCodes.generate(name);
                Product value=new Product();value.setParentProductId(line);value.setProductCode(projectCode);value.setProductName(name);value.setProductType("model_variant");value.setSeriesName(parent.getSeriesName());value.setModel(text(row.get("model")));value.setProductSpecificCode(config.get("productSpecificCode").toString());value.setPhoneModelCode(phone);value.setPhoneModelMemberId(standardPhoneId);value.setVersionNo("A");value.setStatus("developing");value.setLockStatus("unlocked");value.setCurrentStepNo(1);value.setTimelineCurrentConfirmed(false);value.setSourceSystem("dingtalk");value.setSourceInstanceId(text(row.get("instanceId")));
                JsonNode form=(JsonNode)row.get("form");String expected=text(form.path("expectedDeliveryDate"));if(expected!=null)value.setExpectedDeliveryDate(LocalDate.parse(expected));
                var template=templates.findActiveTemplate("model_variant");if(template!=null){value.setWorkflowTemplateId(template.getWorkflowTemplateId());value.setWorkflowTemplateVersionNo(template.getVersionNo());}
                value.setCreatedBy(actor.username());value.setUpdatedBy(actor.username());value.setCreatedAt(LocalDateTime.now());value.setUpdatedAt(LocalDateTime.now());value.setDeletedFlag(0);products.insert(value);project=value.getProductId();
                repo.jdbc().update("""
                    insert into plm_project_requirement_form(project_id,ding_talk_approval_no,network_type,hole_type,mobile_function,tipo,priority,manufacturing_location,mold_marking,reference_url,remark,expected_delivery_date,product_specific_code,phone_model_code,mold_codes,status,created_by,updated_by)
                    values(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,'draft',?,?)
                    """,project,row.get("approvalNo"),text(form.path("networkType")),text(form.path("holeType")),text(form.path("mobileFunction")),row.get("tipo"),text(form.path("priority")),text(form.path("manufacturingLocation")),text(form.path("moldMarking")),text(form.path("website")),text(form.path("remark")),expected==null?null:LocalDate.parse(expected),config.get("productSpecificCode"),phone,String.join(" / ",moldCodes),actor.username(),actor.username());
            }
            if(!newSet&&phoneCombination==null)com.yuewei.plm.module.project.ProjectRegistration.registerConverted(repo.jdbc(),project);
            Long codeItemId=((Number)((List<Map<String,Object>>)p.get("phoneMatches")).get(0).get("codeItemId")).longValue();
            Long item=phoneCombination==null
                ?ensureMoldItem(row,line,applicationProductName(row),phone,codeItemId,input.itemId(),items,actor.username())
                :ensureComboMoldItem(row,line,phoneCombination,input.itemId(),actor.username());
            com.yuewei.plm.module.masterdata.ProductMoldLifecycleService.requireActive(repo.jdbc(),"product",line);
            List<Long> linkedProjects=phoneCombination==null?List.of(project):new ArrayList<>(comboProjects.values());
            for(Long linkedProject:linkedProjects){
                com.yuewei.plm.module.masterdata.ProductMoldLifecycleService.requireActive(repo.jdbc(),"product",linkedProject);
                if(phoneCombination!=null)com.yuewei.plm.module.project.ProjectRegistration.registerConverted(repo.jdbc(),linkedProject);
                var priorLinks=repo.jdbc().queryForList("select item_id from plm_collaboration_item_project where project_id=?",linkedProject);if(!priorLinks.isEmpty()&&((Number)priorLinks.get(0).get("item_id")).longValue()!=item)throw invalid("项目已经关联另一协作档案");
                repo.jdbc().update("insert into plm_collaboration_item_project(item_id,project_id,linked_by) values(?,?,?) on conflict(project_id) do nothing",item,linkedProject,actor.username());
            }
            Long set=ensureMoldSet(item,input.moldSetId(),phoneCombination!=null||"new_set".equals(row.get("executionIntent")),molds.stream().anyMatch(m->m.get("moldSetId")!=null),text(row.get("approvalNo")),actor.username());
            if(!input.reuseExisting())ensureMoldParts(line,set,config,moldCodes,applicationProductName(row)+" "+text(row.get("model")),actor.username());
            // This is an intended phone/set relation, retained on the application below.
            // Confirmed compatibility members require both PC and TPU evidence; never invent that evidence.
            Long sourceSet=newSet?Long.valueOf(((Number)adopted.get(0).get("moldSetId")).longValue()):(Long)row.get("targetMoldSetId");
            if(!input.reuseExisting()&&"new_set".equals(row.get("executionIntent"))&&sourceSet!=null)repo.jdbc().update("update plm_collaboration_mold_set set source_mold_set_id=? where mold_set_id=?",sourceSet,set);
            var resolution=row.get("executionResolution") instanceof JsonNode node?node.deepCopy():repo.node("{}");if(newSet){((com.fasterxml.jackson.databind.node.ObjectNode)resolution).set("manufacturingSnapshots",repo.node(repo.json(adopted)));((com.fasterxml.jackson.databind.node.ObjectNode)resolution).set("manufacturingCoding",repo.node(repo.json(adoptedProducts)));}
            if(phoneCombination!=null){
                var provisioned=new LinkedHashMap<String,Object>();provisioned.put("phoneModelGroup",phoneCombination.snapshot());provisioned.put("itemId",item);provisioned.put("moldSetId",set);provisioned.put("moldCodes",moldCodes);provisioned.put("members",phoneCombination.members().stream().map(member->{var value=new LinkedHashMap<String,Object>(member.snapshot());value.put("projectId",comboProjects.get(member.phoneModelId()));return value;}).toList());provisioned.put("physicalStatus","unknown");
                ((com.fasterxml.jackson.databind.node.ObjectNode)resolution).set("dingtalkComboProvisioning",repo.node(repo.json(provisioned)));
            }
            repo.jdbc().update("update plm_mold_application set project_id=?,item_id=?,mold_set_id=?,phone_model_id=?,execution_intent=?,execution_resolution_json=?::jsonb,status='converted',provisioning_status='ready',provisioning_error=null,execution_status='active',version_no=version_no+1,updated_at=now(),updated_by=? where application_id=?",project,item,set,standardPhoneId,input.reuseExisting()?"reuse":row.get("executionIntent"),repo.json(resolution),actor.username(),id);
            if(newSet)declareRequestedPhones(engineeringPlan,Map.of("itemId",item,"moldSetId",set),id);
            if(phoneCombination!=null)declarePhoneMembers(phoneCombination.members().stream().map(DingTalkPhoneModelCombinationService.Member::phoneModelId).toList(),Map.of("itemId",item,"moldSetId",set),id);
            var audit=new LinkedHashMap<String,Object>();audit.put("projectId",project);audit.put("itemId",item);audit.put("moldSetId",set);audit.put("mode",input.mode());audit.put("reuseExisting",input.reuseExisting());audit.put("originalApprovalCodes",row.get("generatedCodes"));audit.put("actualMoldCodes",moldCodes);if(reused!=null)audit.put("compatibility",reused);
            if(newSet)audit.put("manufacturingSnapshots",adopted);
            if(phoneCombination!=null)audit.put("phoneModelGroup",phoneCombination.snapshot());
            service.audit("MOLD_APPLICATION_CONVERT",id,audit,request,actor);return service.detail(id);
        });
    }
    private Map<String,Object> provisionResearch(long id){
        var initial=service.require(id,false);
        boolean hasSubmittedReservation=MoldApplicationRepository.expectsSubmittedResearchReservation(initial);
        var selectedPhone=hasSubmittedReservation?null:service.researchPhoneSelection(initial);
        return new TransactionTemplate(transactions).execute(tx->{
            var phoneLocks=new ArrayList<Long>();
            if(selectedPhone!=null)phoneLocks.add(selectedPhone.phoneModelId());
            phoneLocks.add((Long)initial.get("phoneModelId"));
            if(hasSubmittedReservation)
                phoneLocks.addAll(MoldEngineeringPlan.phones(MoldEngineeringPlan.original(initial)));
            service.lockPhones(phoneLocks.toArray(Long[]::new));
            service.lockResearchProject(initial);
            var row=service.require(id,true);requireTaskAuthorization(row);service.assertResearchScope(row);
            boolean usesSubmittedCodes=MoldApplicationRepository.expectsSubmittedResearchReservation(row);
            var engineeringPlan=usesSubmittedCodes?MoldEngineeringPlan.original(row):MoldEngineeringPlan.from(row);
            String submittedCodes=usesSubmittedCodes?repo.submittedResearchMoldCodes(row):null;
            if(usesSubmittedCodes){
                if(MoldApplicationRepository.hasResearchMoldCodeConflict(row))throw new BusinessException(40901,MoldApplicationRepository.RESEARCH_CODE_CONFLICT_MESSAGE);
                if(submittedCodes==null)throw invalid("找不到本次送审的有效模具编码预留，请核对原申请");
                if(!Objects.equals(row.get("executionIntent"),engineeringPlan.path("handling").asText()))throw invalid("申请办理方式与送审工程方案不一致，请核对原申请");
            }
            MoldEngineeringPlan.requireCoding(engineeringPlan);
            if(!MoldEngineeringPlan.present(engineeringPlan)){var form=(JsonNode)row.get("form");MoldEngineeringPlan.requireHoles(null,Map.of("holeType",form.path("holeType").asText(),"structureDescription",form.path("structureDescription").asText()));}
            boolean reuse=MoldEngineeringPlan.present(engineeringPlan)&&"reuse".equals(engineeringPlan.path("handling").asText());
            boolean newSet=MoldEngineeringPlan.present(engineeringPlan)&&"new_set".equals(engineeringPlan.path("handling").asText());
            if(!reuse&&!usesSubmittedCodes)completeResearchPhone(row,selectedPhone);
            long project=((Number)row.get("productLineId")).longValue();access.requireProduct(project);
            repo.jdbc().queryForObject("select pg_advisory_xact_lock(610131103)",(rs,n)->true);
            var resolution=row.get("executionResolution") instanceof JsonNode node?node.deepCopy():repo.node("{}");
            var previous=resolution.path("researchCoding");var state=new LinkedHashMap<String,Object>();previous.fields().forEachRemaining(e->state.put(e.getKey(),e.getValue()));
            boolean ownProductsForAddOn=usesSubmittedCodes&&newSet&&MoldShareMappingService.moldOnly(engineeringPlan);
            List<Map<String,Object>> adopted=List.of();
            if(usesSubmittedCodes&&newSet){
                // Coding retries for a filed mold-only add-on use the frozen scope.
                if(row.get("moldSetId")==null||!ownProductsForAddOn)adopted=service.requireReferencedTargets(row,engineeringPlan);
            }else if(reuse||newSet)adopted=MoldEngineeringPlan.resolveReferenced(manufacturing,project,engineeringPlan);
            if(newSet&&!adopted.isEmpty()&&(!Objects.equals(row.get("targetItemId"),adopted.get(0).get("itemId"))||row.get("targetMoldSetId")!=null&&!Objects.equals(row.get("targetMoldSetId"),adopted.get(0).get("moldSetId"))))throw invalid("加开原主档及来源套须与工程制造关系一致");
            Map<String,Object> m;
            Map<String,Object> prefix=Map.of();
            if(usesSubmittedCodes){
                m=fileSubmittedResearchMolds(row,project,engineeringPlan,submittedCodes);
                var submitted=((JsonNode)row.get("sourceSnapshot")).path("researchSubmission");
                if(!submitted.has("generatedCodes"))repo.jdbc().update("""
                    update plm_mold_application set source_snapshot_json=jsonb_set(source_snapshot_json,
                        '{researchSubmission,generatedCodes}',to_jsonb(?::text)) where application_id=?
                    """,submittedCodes,id);
                state.put("materialCodes",m.get("materialCodes"));
            }else{
                if(!reuse)prefix=productCoding.ensurePrefix(project,access.actor().username());
                List<String> materials=new ArrayList<>();previous.path("materialCodes").forEach(value->materials.add(value.asText()));
                if(materials.isEmpty()&&hasValidCodes(text(row.get("generatedCodes"))))for(String code:MoldApplicationForms.codes(text(row.get("generatedCodes"))))if(!materials.contains(code.substring(3,5)))materials.add(code.substring(3,5));
                boolean explicitMaterials="explicit".equals(previous.path("materialSource").asText());
                var known=codes.researchMaterials(project);if(materials.isEmpty()&&!explicitMaterials&&text(known.get("conflict"))==null)for(Object code:(List<?>)known.get("materialCodes"))materials.add(code.toString());
                state.put("materialCodes",materials);
                m=reuse?adoptedMold(adopted.get(0)):explicitMaterials||text(known.get("conflict"))==null?researchMolds(row,project,materials,previous.path("m"),prefix):pendingCoding("materialCodes",known.get("conflict").toString());
            }
            state.putIfAbsent("operationCode","");
            // A conflicting later basis cannot erase already filed mold identities.
            if(!"ready".equals(m.get("status"))&&row.get("moldSetId")!=null&&previous.path("m").path("codes").isArray()){
                m=new LinkedHashMap<>(m);var madeCodes=new ArrayList<String>();previous.path("m").path("codes").forEach(code->madeCodes.add(code.asText()));var madeMaterials=new ArrayList<String>();previous.path("m").path("materialCodes").forEach(code->madeMaterials.add(code.asText()));m.put("codes",madeCodes);m.put("materialCodes",madeMaterials);m.put("itemId",row.get("itemId"));m.put("moldSetId",row.get("moldSetId"));
            }
            if(!reuse&&(!usesSubmittedCodes||row.get("moldSetId")==null)&&MoldEngineeringPlan.present(engineeringPlan)&&"ready".equals(m.get("status"))&&!Boolean.TRUE.equals(m.get("reuseExisting")))declareRequestedPhones(engineeringPlan,m,id);
            if(newSet&&!usesSubmittedCodes&&"ready".equals(m.get("status"))){if(Objects.equals(m.get("moldSetId"),adopted.get(0).get("moldSetId")))throw invalid("加开须创建独立实物套，不能沿用来源套编号");repo.jdbc().update("update plm_collaboration_mold_set set source_mold_set_id=? where mold_set_id=?",adopted.get(0).get("moldSetId"),m.get("moldSetId"));}
            Long phone=(Long)row.get("phoneModelId");
            Map<String,Object> n;
            if(ownProductsForAddOn)n=ownProductsForAdditionalSet(project,id,engineeringPlan);
            else if(reuse||newSet)n=adoptedProducts(project,id,adopted);
            else if(phone==null||text(row.get("researchPhoneConflict"))!=null)n=pendingCoding("phoneModelId",Objects.toString(row.get("researchPhoneConflict"),"标准手机型号待补齐"));
            else n=newProducts(project,phone,id,row,engineeringPlan,usesSubmittedCodes);
            var fields=new LinkedHashSet<String>();var messages=new LinkedHashSet<String>();
            for(var result:List.of(m,n)){for(Object field:(List<?>)result.getOrDefault("missingFields",List.of()))fields.add(field.toString());for(Object message:(List<?>)result.getOrDefault("missingMessages",result.getOrDefault("missing",List.of())))messages.add(message.toString());}
            boolean moldReady="ready".equals(m.get("status"))||row.get("moldSetId")!=null&&previous.path("m").path("codes").isArray()&&!previous.path("m").path("codes").isEmpty();
            boolean ready=moldReady&&"ready".equals(m.get("status"))&&"ready".equals(n.get("status"));
            if(usesSubmittedCodes){
                String specific=m.get("productSpecificCode").toString();
                prefix=Map.of("productSpecificCode",specific,"productCodePrefix","N"+specific);
            }
            state.put("productSpecificCode",n.getOrDefault("productSpecificCode",prefix.getOrDefault("productSpecificCode","")));state.put("productCodePrefix",n.getOrDefault("productCodePrefix",prefix.getOrDefault("productCodePrefix","")));if(text(state.get("operationCode"))==null&&text(n.get("operationCode"))!=null)state.put("operationCode",n.get("operationCode"));
            state.put("status",ready?"ready":"pending");state.put("missingFields",new ArrayList<>(fields));state.put("missingMessages",new ArrayList<>(messages));state.put("m",m);state.put("n",n);
            state.put("generatedMoldCodes",m.getOrDefault("codes",List.of()));state.put("generatedProductCodes",n.getOrDefault("codes",List.of()));
            state.put("products",n.getOrDefault("products",List.of()));
            var next=repo.node(repo.json(state));boolean changed=!previous.equals(next);((com.fasterxml.jackson.databind.node.ObjectNode)resolution).set("researchCoding",next);
            if(!changed&&(!usesSubmittedCodes||row.get("provisioningError")==null)){if("ready".equals(m.get("status")))service.linkAuthorizedResearchMold(project,id);return service.detail(id);}
            Long item=(Long)row.get("itemId"),set=(Long)row.get("moldSetId");if(m.get("itemId") instanceof Number value)item=value.longValue();if(m.get("moldSetId") instanceof Number value)set=value.longValue();
            String generated=usesSubmittedCodes?submittedCodes:String.join(" / ",((List<?>)m.getOrDefault("codes",List.of())).stream().map(Object::toString).toList());
            repo.jdbc().update("update plm_mold_application set project_id=?,item_id=?,mold_set_id=?,generated_codes=coalesce(nullif(?,''),generated_codes),execution_resolution_json=?::jsonb,status=case when ? then 'converted' else status end,provisioning_status=?,provisioning_error=?,execution_status='active',version_no=version_no+1,updated_at=now(),updated_by=? where application_id=?",project,item,set,generated,repo.json(resolution),moldReady,moldReady?"ready":"blocked",moldReady?null:String.join("；",messages),access.actor().username(),id);
            if("ready".equals(m.get("status")))service.linkAuthorizedResearchMold(project,id);
            service.audit("MOLD_APPLICATION_RESEARCH_CODING_PROVISION",id,Map.of("before",previous,"after",next),null,access.actor());
            return service.detail(id);
        });
    }
    private Map<String,Object> fileSubmittedResearchMolds(Map<String,Object> application,long project,JsonNode plan,String submittedCodes) {
        boolean addOn=MoldEngineeringPlan.usesSourceMoldCodes(plan);
        Long sourceItem=addOn?(Long)application.get("targetItemId"):null;
        Long sourceSet=addOn?(Long)application.get("targetMoldSetId"):null;
        Long item=(Long)application.get("itemId"),set=(Long)application.get("moldSetId");
        if(addOn&&(sourceItem==null||sourceSet==null))throw invalid("加开须关联送审时核实的原模具主档和来源套");
        if(addOn&&set==null){
            lockResearchMoldItem(sourceItem,project);
            access.requireMold(sourceSet);
            ProductMoldLifecycleService.requireActive(repo.jdbc(),"mold_set",sourceSet);
            repo.jdbc().queryForList("select part_type from plm_collaboration_mold_part where mold_set_id=? order by part_type for share",sourceSet);
        }
        var reserved=codes.requireSubmittedResearchReservation(application,submittedCodes,plan,sourceItem,sourceSet);
        var values=reserved.parts().stream().map(MoldApplicationCodes.SubmittedMoldPart::code).toList();
        var materials=reserved.parts().stream().map(MoldApplicationCodes.SubmittedMoldPart::materialCode).toList();
        String actor=access.actor().username();
        if(set!=null){
            requireFiledResearchSet(project,item,set,sourceItem,sourceSet,reserved);
        }else{
            String productName=repo.jdbc().queryForObject("select product_name from plm_product where product_id=? and deleted_flag=0",String.class,project);
            if(addOn)item=sourceItem;
            else{
                var matches=repo.jdbc().queryForList("""
                    select item_id as "itemId" from plm_collaboration_item
                    where product_line_id=? and deleted_flag=0 and phone_model_code=? order by item_id
                    """,project,reserved.phoneCode());
                Long selected=(Long)application.get("targetItemId");
                if(selected==null&&matches.size()==1)selected=(Long)matches.get(0).get("itemId");
                item=ensureMoldItem(application,project,productName,reserved.phoneCode(),reserved.phoneCodeItemId(),selected,matches,actor);
                var identity=lockResearchMoldItem(item,project);
                if(!Objects.equals(reserved.phoneCode(),identity.get("phone_model_code"))
                    ||identity.get("phone_model_code_item_id") instanceof Number existing&&existing.longValue()!=reserved.phoneCodeItemId())
                    throw invalid("模具主档的编码基准与送审预留不一致");
            }
            set=insertMoldSet(item,sourceSet,text(application.get("approvalNo")),actor);
            var partMappings=reserved.parts().stream().map(part->Map.of("code",part.materialCode(),"partType",part.partType())).toList();
            ensureMoldParts(project,set,Map.of("productSpecificCode",reserved.productSpecificCode(),"materials",repo.node(repo.json(partMappings))),
                values,productName+" "+Objects.toString(application.get("model"),""),actor);
        }
        return Map.of("status","ready","codes",values,"itemId",item,"moldSetId",set,"materialCodes",materials,
            "productSpecificCode",reserved.productSpecificCode(),"reuseExisting",false,"missingFields",List.of(),"missingMessages",List.of());
    }

    private Map<String,Object> lockResearchMoldItem(long item,long project) {
        access.requireItem(item);
        var matches=repo.jdbc().queryForList("""
            select phone_model_code,phone_model_code_item_id from plm_collaboration_item
            where item_id=? and product_line_id=? and deleted_flag=0 and master_data_status='active' for update
            """,item,project);
        if(matches.size()!=1)throw invalid("模具主档已停用或不属于原新品项目");
        return matches.get(0);
    }

    private void requireFiledResearchSet(long project,Long item,long set,Long sourceItem,Long sourceSet,
                                         MoldApplicationCodes.SubmittedResearchReservation reserved) {
        if(item==null||sourceItem!=null&&!sourceItem.equals(item)||Objects.equals(sourceSet,set))
            throw invalid("已建模具套与送审主档或来源套不一致，请核对原申请");
        access.requireItem(item);
        access.requireMold(set);
        ProductMoldLifecycleService.requireActive(repo.jdbc(),"mold_set",set);
        var sets=repo.jdbc().queryForList("""
            select s.source_mold_set_id from plm_collaboration_mold_set s join plm_collaboration_item i on i.item_id=s.item_id
            where s.mold_set_id=? and s.item_id=? and i.product_line_id=? and s.deleted_flag=0 and i.deleted_flag=0 for share of s,i
            """,set,item,project);
        if(sets.size()!=1||!Objects.equals(sourceSet,sets.get(0).get("source_mold_set_id")))
            throw invalid("已建模具套的产品或来源套与送审记录不一致，请核对原申请");
        var filedParts=repo.jdbc().queryForList("""
            select p.part_type,p.original_mold_code,c.mold_code,c.product_id
            from plm_collaboration_mold_part p
            left join plm_product_mold_code c on c.product_mold_code_id=p.product_mold_code_id and c.deleted_flag=0
            where p.mold_set_id=?
            """,set);
        for(var part:reserved.parts()){
            boolean matches=filedParts.stream().anyMatch(filed->part.partType().equals(filed.get("part_type"))
                &&Objects.equals(project,filed.get("product_id"))&&part.code().equalsIgnoreCase(text(filed.get("mold_code")))
                &&part.code().equalsIgnoreCase(text(filed.get("original_mold_code"))));
            if(!matches)throw invalid("已建模具套的部件与送审编码不一致，请核对原申请");
        }
        if(filedParts.stream().filter(filed->text(filed.get("mold_code"))!=null||text(filed.get("original_mold_code"))!=null).count()!=reserved.parts().size())
            throw invalid("已建模具套有送审范围以外的部件编码，请核对原申请");
    }

    private Map<String,Object> adoptedMold(Map<String,Object> relation) {
        var values=new ArrayList<String>();var materials=new TreeSet<String>();for(JsonNode part:repo.node(repo.json(relation.get("parts")))){String code=part.path("code").asText();values.add(code);materials.add(businessCodes.parseMoldCode(code,null,List.of(),null).materialCode());}
        return Map.of("status","ready","codes",values,"itemId",relation.get("itemId"),"moldSetId",relation.get("moldSetId"),"materialCodes",new ArrayList<>(materials),"reuseExisting",true,"missingFields",List.of(),"missingMessages",List.of());
    }
    private void declareRequestedPhones(JsonNode plan,Map<String,Object> mold,long application) {
        declarePhoneMembers(MoldEngineeringPlan.phones(plan),mold,application);
    }
    private void declarePhoneMembers(Collection<Long> phoneModelIds,Map<String,Object> mold,long application) {
        long item=((Number)mold.get("itemId")).longValue(),set=((Number)mold.get("moldSetId")).longValue();
        var current=collaboration.item(item);var before=repo.node(repo.json(current.get("compatiblePhones")));var after=(com.fasterxml.jackson.databind.node.ArrayNode)before.deepCopy();
        boolean changed=false;
        for(long phone:phoneModelIds) {
            com.fasterxml.jackson.databind.node.ObjectNode member=null;
            for(JsonNode row:after)if(row.path("phoneModelId").asLong()==phone){member=(com.fasterxml.jackson.databind.node.ObjectNode)row;break;}
            if(member==null){member=after.addObject();member.put("phoneModelId",phone);member.putArray("setCompatibilities");}
            var fits=member.withArray("setCompatibilities");boolean declared=false;
            for(JsonNode fit:fits)if(fit.path("moldSetId").asLong()==set){declared=true;break;}
            if(!declared){fits.addObject().put("moldSetId",set).put("pcConfirmed",false).put("tpuConfirmed",false).putNull("pcEvidence").putNull("tpuEvidence");changed=true;}
        }
        if(!changed)return;
        var change=new com.yuewei.plm.module.collaboration.CollaborationTypes.CellChange("compatiblePhones",before,after,"来源开模申请 "+application+"：仅登记声明适用范围，PC／TPU适配待工程分别确认");
        var result=collaboration.saveMoldLedger(new com.yuewei.plm.module.collaboration.CollaborationTypes.BatchSave(List.of(new com.yuewei.plm.module.collaboration.CollaborationTypes.RowPatch("item",item,List.of(change)))),null).get(0);
        if(!"saved".equals(result.status()))throw new BusinessException("conflict".equals(result.status())?40901:"forbidden".equals(result.status())?40103:40001,result.message());
    }
    private Map<Long,Long> ensureDingTalkComboProjects(DingTalkPhoneModelCombinationService.Combination combination,
                                                        long line,Map<String,Object> config,Map<String,Object> row,
                                                        List<String> moldCodes,String actor) {
        String instance=text(row.get("instanceId"));
        if(instance==null)throw invalid("钉钉审批实例标识缺失，不能建立组合型号项目");
        var result=new LinkedHashMap<Long,Long>();
        for(var member:combination.members()) {
            codes.references().requireSelectedPhone(member.phoneModelId(),member.codeItemId(),member.phoneModelCode(),member.modelName());
            String sourceId=comboProjectSourceId(instance,((Number)row.get("applicationId")).longValue(),member.phoneModelId(),member.moldCodeBase());
            String sourceOwnerSql="""
                select p.product_id as "projectId",p.product_type as "productType",p.parent_product_id as "productLineId",
                       p.phone_model_member_id as "phoneModelId",p.phone_model_code as "phoneModelCode",p.model,
                       %s as "modelProject"
                  from plm_product p where p.source_system='dingtalk' and p.source_instance_id=? and p.deleted_flag=0
                 order by p.product_id for update
                """.formatted(ProjectRegistration.modelCandidateSql("p"));
            var sourceOwners=repo.jdbc().queryForList(sourceOwnerSql,sourceId);
            if(sourceOwners.stream().anyMatch(owner->!Boolean.TRUE.equals(owner.get("modelProject"))
                ||!"model_variant".equals(owner.get("productType"))
                ||!Objects.equals(owner.get("productLineId"),line)
                ||owner.get("phoneModelId") instanceof Number ownerPhone&&ownerPhone.longValue()!=member.phoneModelId()))
                throw invalid("钉钉实例来源标识已被其他产品或手机身份占用，组合建档已停止");
            var matches=repo.jdbc().queryForList("""
                select p.product_id as "projectId",p.phone_model_member_id as "phoneModelId",
                       p.phone_model_code as "phoneModelCode",p.model,p.source_instance_id as "sourceInstanceId"
                  from plm_product p
                 where p.deleted_flag=0 and p.parent_product_id=? and """+ProjectRegistration.modelCandidateSql("p")+"""
                    and (p.phone_model_member_id=? or (p.phone_model_member_id is null
                      and p.source_system='dingtalk' and p.source_instance_id=?))
                 order by p.product_id
                 for update
                """,line,member.phoneModelId(),sourceId);
            if(matches.size()>1)throw invalid("同一产品线下存在多个相同手机身份项目，组合建档已停止，请先核对");
            long project;
            if(matches.size()==1) {
                var existing=matches.get(0);
                requireProjectPhoneData(existing,member.phoneModelId(),member.codeItemId());
                project=((Number)existing.get("projectId")).longValue();
            } else {
                project=createDingTalkComboProject(line,config,row,member,sourceId,moldCodes,actor);
            }
            result.put(member.phoneModelId(),project);
        }
        return result;
    }
    private String comboProjectSourceId(String instance,long applicationId,long phoneModelId,boolean base) {
        return base?instance:"moldapp-"+applicationId+"-phone-"+phoneModelId;
    }
    private long createDingTalkComboProject(long line,Map<String,Object> config,Map<String,Object> row,
                                             DingTalkPhoneModelCombinationService.Member member,String sourceId,
                                             List<String> moldCodes,String actor) {
        Product parent=products.selectById(line);
        if(parent==null)throw invalid("组合型号所属产品线不存在");
        String name=applicationProductName(row)+" "+member.modelName();
        Product value=new Product();value.setParentProductId(line);value.setProductCode(productCodes.generate(name));value.setProductName(name);value.setProductType("model_variant");value.setSeriesName(parent.getSeriesName());value.setModel(member.modelName());value.setProductSpecificCode(config.get("productSpecificCode").toString());value.setPhoneModelCode(member.phoneModelCode());value.setPhoneModelMemberId(member.phoneModelId());value.setVersionNo("A");value.setStatus("developing");value.setLockStatus("unlocked");value.setCurrentStepNo(1);value.setTimelineCurrentConfirmed(false);value.setSourceSystem("dingtalk");value.setSourceInstanceId(sourceId);
        JsonNode form=(JsonNode)row.get("form");String expected=text(form.path("expectedDeliveryDate"));if(expected!=null)value.setExpectedDeliveryDate(LocalDate.parse(expected));
        var template=templates.findActiveTemplate("model_variant");if(template!=null){value.setWorkflowTemplateId(template.getWorkflowTemplateId());value.setWorkflowTemplateVersionNo(template.getVersionNo());}
        value.setCreatedBy(actor);value.setUpdatedBy(actor);value.setCreatedAt(LocalDateTime.now());value.setUpdatedAt(LocalDateTime.now());value.setDeletedFlag(0);products.insert(value);
        long project=value.getProductId();
        repo.jdbc().update("""
            insert into plm_project_requirement_form(project_id,ding_talk_approval_no,network_type,hole_type,mobile_function,tipo,priority,manufacturing_location,mold_marking,reference_url,remark,expected_delivery_date,product_specific_code,phone_model_code,mold_codes,status,created_by,updated_by)
            values(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,'draft',?,?)
            """,project,row.get("approvalNo"),text(form.path("networkType")),text(form.path("holeType")),text(form.path("mobileFunction")),row.get("tipo"),text(form.path("priority")),text(form.path("manufacturingLocation")),text(form.path("moldMarking")),text(form.path("website")),text(form.path("remark")),expected==null?null:LocalDate.parse(expected),config.get("productSpecificCode"),member.phoneModelCode(),String.join(" / ",moldCodes),actor,actor);
        return project;
    }
    private Long ensureComboMoldItem(Map<String,Object> row,long line,DingTalkPhoneModelCombinationService.Combination combination,Long selectedItemId,String actor) {
        var base=combination.moldCodeBase();
        if(selectedItemId!=null){
            access.requireItem(selectedItemId);
            com.yuewei.plm.module.masterdata.ProductMoldLifecycleService.requireActive(repo.jdbc(),"item",selectedItemId);
            var selected=repo.jdbc().queryForList("""
                select item_id as "itemId",mold_name as "moldName",compatible_models as "compatibleModels",
                       phone_model_code as "phoneModelCode",phone_model_code_item_id as "phoneCodeItemId"
                  from plm_collaboration_item
                 where item_id=? and product_line_id=? and deleted_flag=0 for update
                """,selectedItemId,line);
            if(selected.size()!=1||text(selected.get(0).get("moldName"))!=null
                ||!Objects.equals(DingTalkPhoneModelCombinationService.normalize(text(selected.get(0).get("compatibleModels"))),combination.normalizedName())
                ||!Objects.equals(text(selected.get(0).get("phoneModelCode")),base.phoneModelCode())
                ||selected.get(0).get("phoneCodeItemId") instanceof Number selectedCode&&selectedCode.longValue()!=base.codeItemId())
                throw invalid("所选模具主档与已登记的组合印字或基准手机不一致");
            if(selected.get(0).get("phoneCodeItemId")==null)repo.jdbc().update("update plm_collaboration_item set phone_model_code_item_id=? where item_id=? and phone_model_code_item_id is null",base.codeItemId(),selectedItemId);
            return selectedItemId;
        }
        var masters=repo.jdbc().queryForList("""
            select item_id as "itemId",compatible_models as "compatibleModels",phone_model_code as "phoneModelCode",
                   phone_model_code_item_id as "phoneCodeItemId"
              from plm_collaboration_item
             where product_line_id=? and deleted_flag=0 and mold_name is null
               and (phone_model_code_item_id=? or phone_model_code=?)
               and lower(regexp_replace(regexp_replace(btrim(compatible_models),'[[:space:]]*/[[:space:]]*','/','g'),'[[:space:]]+',' ','g'))=?
             order by item_id
             for update
            """,line,base.codeItemId(),base.phoneModelCode(),combination.normalizedName());
        if(masters.size()>1)throw invalid("模具主档存在多个同基准手机档案，组合审批不能自动选择");
        if(masters.size()==1){
            var master=masters.get(0);
            if(!Objects.equals(master.get("phoneModelCode"),base.phoneModelCode())
                ||master.get("phoneCodeItemId") instanceof Number code&&code.longValue()!=base.codeItemId())
                throw invalid("现有模具主档的基准手机身份与组合映射不一致");
            long item=((Number)master.get("itemId")).longValue();
            if(master.get("phoneCodeItemId")==null)repo.jdbc().update("update plm_collaboration_item set phone_model_code_item_id=? where item_id=? and phone_model_code_item_id is null",base.codeItemId(),item);
            return item;
        }
        var nameConflicts=repo.jdbc().queryForList("""
            select item_id as "itemId",phone_model_code as "phoneModelCode",
                   phone_model_code_item_id as "phoneCodeItemId"
              from plm_collaboration_item
             where product_line_id=? and deleted_flag=0
               and lower(regexp_replace(regexp_replace(btrim(compatible_models),'[[:space:]]*/[[:space:]]*','/','g'),'[[:space:]]+',' ','g'))=?
             for update
            """,line,combination.normalizedName());
        if(!nameConflicts.isEmpty())throw invalid("已有相同组合印字的模具主档，但基准手机关联不一致，请先核对");
        JsonNode form=(JsonNode)row.get("form");
        String notes="来源钉钉审批："+Objects.toString(row.get("approvalNo"),"")+"；组合型号成员按PLM登记关系保存";
        return repo.jdbc().queryForObject("""
            insert into plm_collaboration_item(product_line_id,style_name,compatible_models,phone_model_code,phone_model_code_item_id,sales_platform,reference_url,notes,created_by,updated_by)
            values(?,?,?,?,?,?,?,?,?,?) returning item_id
            """,Long.class,line,applicationProductName(row),combination.combinationName(),base.phoneModelCode(),base.codeItemId(),text(form.path("salesChannel")),text(form.path("website")),notes,actor,actor);
    }
    private Map<String,Object> adoptedProducts(long project,long application,List<Map<String,Object>> relations) {
        var rows=new LinkedHashMap<Long,Map<String,Object>>();var codes=new LinkedHashSet<String>();var prefixes=new LinkedHashSet<String>();var operations=new LinkedHashSet<String>();
        for(var relation:relations) {
            if(!Boolean.TRUE.equals(relation.get("sharedMaterial")))return pendingCoding("manufacturingProductId","已确认共模，但尚未确认共用生产物料，不生成另一套成品编码");
            var result=productCoding.provisionManufacturing(project,((Number)((Map<?,?>)relation.get("businessPhone")).get("phoneModelId")).longValue(),application,access.actor().username(),relation);
            if(!"ready".equals(result.get("status")))return result;
            for(Object raw:(List<?>)result.get("products")){var value=(Map<String,Object>)raw;rows.put(((Number)value.get("productId")).longValue(),value);}
            for(Object code:(List<?>)result.get("codes"))codes.add(code.toString());
            prefixes.add(result.get("productSpecificCode").toString());operations.add(Objects.toString(result.get("operationCode"),""));
        }
        var result=new LinkedHashMap<String,Object>();result.put("status","ready");result.put("products",new ArrayList<>(rows.values()));result.put("skuIds",new ArrayList<>(rows.keySet()));result.put("codes",new ArrayList<>(codes));result.put("generatedProductCodes",new ArrayList<>(codes));result.put("manufacturingSnapshots",relations);result.put("productSpecificCode",prefixes.size()==1?prefixes.iterator().next():"");result.put("productCodePrefix",prefixes.size()==1?"N"+prefixes.iterator().next():"");result.put("operationCode",operations.size()==1?operations.iterator().next():"");result.put("missingFields",List.of());result.put("missingMessages",List.of());return result;
    }
    private Map<String,Object> newProducts(long project,long phone,long application,Map<String,Object> row,JsonNode plan,boolean submittedPlan) {
        if(!MoldEngineeringPlan.present(plan)){var form=(JsonNode)row.get("form");return productCoding.provision(project,phone,application,access.actor().username(),com.yuewei.plm.common.util.ManufacturingHole.canonicalHole(form.path("holeType").asText()),form.path("structureDescription").asText(""));}
        var specs=new LinkedHashMap<String,JsonNode>();for(JsonNode spec:plan.path("specifications"))specs.put(spec.path("holeType").asText()+"\u001f"+spec.path("structureDescription").asText(),spec);
        if(specs.size()!=1)return pendingCoding("manufacturingProductId","多种结构共用模具不能自动视为同一成品，请工程逐项确认制造物料归属");
        var spec=specs.values().iterator().next();
        if(submittedPlan)return productCoding.provisionForSubmittedPlan(project,phone,application,access.actor().username(),spec.path("holeType").asText(),spec.path("structureDescription").asText());
        return productCoding.provision(project,phone,application,access.actor().username(),spec.path("holeType").asText(),spec.path("structureDescription").asText());
    }
    private Map<String,Object> ownProductsForAdditionalSet(long project,long application,JsonNode plan) {
        var specifications=new TreeMap<Long,JsonNode>();
        for(var spec:plan.path("specifications"))for(var phone:spec.path("phoneModelIds")) {
            var existing=specifications.putIfAbsent(phone.asLong(),spec);
            if(existing!=null&&(!existing.path("holeType").equals(spec.path("holeType"))
                ||!existing.path("structureDescription").equals(spec.path("structureDescription"))))
                return pendingCoding("manufacturingProductId","同一手机存在多个制造规格，请工程核对成品归属");
        }
        var products=new ArrayList<Object>();
        var skuIds=new LinkedHashSet<>();
        var codes=new LinkedHashSet<>();
        var fields=new LinkedHashSet<>();
        var messages=new LinkedHashSet<>();
        var operations=new LinkedHashSet<String>();
        var result=new LinkedHashMap<String,Object>();
        for(var entry:specifications.entrySet()) {
            var spec=entry.getValue();
            var coding=productCoding.provisionForSubmittedPlan(project,entry.getKey(),application,access.actor().username(),
                spec.path("holeType").asText(),spec.path("structureDescription").asText());
            result.putAll(coding);
            products.addAll((List<?>)coding.get("products"));
            skuIds.addAll((List<?>)coding.get("skuIds"));
            codes.addAll((List<?>)coding.get("codes"));
            fields.addAll((List<?>)coding.get("missingFields"));
            messages.addAll((List<?>)coding.get("missingMessages"));
            operations.add(Objects.toString(coding.get("operationCode"),""));
        }
        result.put("status",fields.isEmpty()?"ready":"pending");
        result.put("products",products);
        result.put("skuIds",List.copyOf(skuIds));
        result.put("codes",List.copyOf(codes));
        result.put("generatedProductCodes",List.copyOf(codes));
        result.put("operationCode",operations.size()==1?operations.iterator().next():"");
        result.put("missingFields",List.copyOf(fields));
        result.put("missingMessages",List.copyOf(messages));
        result.put("missing",List.copyOf(messages));
        return result;
    }

    private void completeResearchPhone(Map<String,Object> row,MoldApplicationService.ResearchPhoneSelection selected){
        if(row.get("phoneModelId")!=null&&row.get("phoneCodeItemId")!=null)return;
        if(selected.phoneModelId()==null)return;
        if(row.get("phoneModelId")==null&&!selected.equals(service.researchPhoneSelection(row))){row.put("researchPhoneConflict","原项目采用的手机范围刚发生变化，将按最新范围自动重试");return;}
        Map<String,Object> phone;
        try{phone=codes.references().requireSelectedPhone(selected.phoneModelId(),(Long)row.get("phoneCodeItemId"),null,text(row.get("model")));}
        catch(BusinessException conflict){row.put("researchPhoneConflict",conflict.getMessage());return;}
        var before=new LinkedHashMap<String,Object>();before.put("phoneModelId",row.get("phoneModelId"));before.put("phoneCodeItemId",row.get("phoneCodeItemId"));
        Long code=((Number)phone.get("codeItemId")).longValue();
        repo.jdbc().update("update plm_mold_application set phone_model_id=coalesce(phone_model_id,?),phone_code_item_id=coalesce(phone_code_item_id,?),version_no=version_no+1,updated_at=now(),updated_by=? where application_id=?",selected.phoneModelId(),code,access.actor().username(),row.get("applicationId"));
        row.put("phoneModelId",selected.phoneModelId());row.put("phoneCodeItemId",code);
        service.audit("MOLD_APPLICATION_RESEARCH_PHONE_LINK",((Number)row.get("applicationId")).longValue(),Map.of("before",before,"after",Map.of("phoneModelId",selected.phoneModelId(),"phoneCodeItemId",code),"projectVersion",selected.projectVersion()),null,access.actor());
    }
    private void requireTaskAuthorization(Map<String,Object> row){
        if(!"plm".equals(row.get("sourceSystem"))||!Boolean.TRUE.equals(row.get("approvalGranted"))||"TERMINATED".equals(row.get("remoteStatus"))||Set.of("paused","terminated").contains(Objects.toString(row.get("executionStatus"),"")))throw invalid("申请尚未取得有效同意，或执行已暂停／终止");
        if(!(row.get("authorization") instanceof JsonNode proof)||text(proof.path("taskId"))==null||date(text(proof.path("approvedAt")))==null)throw invalid("审批任务同意证据未完整核实，请补齐任务ID及同意时间");
        String evidence=proof.path("evidenceSource").asText();
        if("task".equals(evidence)){
            if(!EXECUTION_APPROVER_USER_ID.equals(proof.path("approverUserId").asText()))throw invalid("周汉琴任务同意证据未完整核实，请补拉任务ID及同意时间");
            return;
        }
        if(!"approval_node".equals(evidence))throw invalid("开模申请缺少可核验的内部审批节点凭证");
        long taskId,instanceId,applicationId;
        try{taskId=Long.parseLong(proof.path("taskId").asText());instanceId=Long.parseLong(proof.path("approvalInstanceId").asText());applicationId=((Number)row.get("applicationId")).longValue();}
        catch(Exception failure){throw invalid("内部审批节点凭证编号无效");}
        Integer valid=repo.jdbc().queryForObject("""
                select count(*) from plm_mold_approval_task t
                join plm_mold_approval_instance i on i.instance_id=t.instance_id
                where t.task_id=? and i.instance_id=? and i.application_id=? and i.source_type='research'
                  and t.status='approved' and i.status in ('in_progress','approved') and i.deleted_flag=0
                """,Integer.class,taskId,instanceId,applicationId);
        if(valid==null||valid!=1)throw invalid("内部审批任务未通过或与当前开模申请不匹配");
    }
    private Map<String,Object> researchMolds(Map<String,Object> row,long project,List<String> materials,JsonNode previous,Map<String,Object> prefix){
        if(materials.isEmpty())return pendingCoding("materialCodes","开模材质待补齐");
        Long phone=(Long)row.get("phoneModelId"),phoneCode=(Long)row.get("phoneCodeItemId");
        if(phone==null||phoneCode==null||text(row.get("researchPhoneConflict"))!=null)return pendingCoding("phoneModelId",Objects.toString(row.get("researchPhoneConflict"),"标准手机型号及原编码待补齐"));
        if(text(prefix.get("productSpecificCode"))==null)return pendingCoding("productSpecificCode","产品特定编码待补齐");
        if("ready".equals(previous.path("status").asText())&&row.get("moldSetId")!=null){
            var old=new TreeSet<String>();previous.path("materialCodes").forEach(value->old.add(value.asText()));
            if(old.equals(new TreeSet<>(materials))){access.requireItem((Long)row.get("itemId"));access.requireMold((Long)row.get("moldSetId"));com.yuewei.plm.module.masterdata.ProductMoldLifecycleService.requireActive(repo.jdbc(),"item",(Long)row.get("itemId"));com.yuewei.plm.module.masterdata.ProductMoldLifecycleService.requireActive(repo.jdbc(),"mold_set",(Long)row.get("moldSetId"));var retainedCodes=new ArrayList<String>();previous.path("codes").forEach(code->retainedCodes.add(code.asText()));return Map.of("status","ready","codes",retainedCodes,"itemId",row.get("itemId"),"moldSetId",row.get("moldSetId"),"materialCodes",materials,"reuseExisting",previous.path("reuseExisting").asBoolean(),"missingFields",List.of(),"missingMessages",List.of());}
        }
        String intent=Objects.toString(row.get("executionIntent"),"new");Map<String,Object> compatible=null;
        if(row.get("moldSetId")==null&&!"new_set".equals(intent)&&!MoldEngineeringPlan.present(MoldEngineeringPlan.from(row))){
            var options=codes.references().compatibilityOptions(project,phoneCode,null);
            var selected=options.stream().filter(value->Objects.equals(value.get("phoneModelId"),phone)).filter(value->row.get("targetItemId")==null||Objects.equals(value.get("itemId"),row.get("targetItemId"))).filter(value->row.get("targetMoldSetId")==null||Objects.equals(value.get("moldSetId"),row.get("targetMoldSetId"))).toList();
            if(selected.size()>1)return pendingCoding("moldSetId","存在多套已确认共模关系，请在原申请核对真实实物套");
            if(selected.size()==1)compatible=selected.get(0);else if("reuse".equals(intent))return pendingCoding("moldSetId","原共模关系及真实实物套待补齐");
        }
        Long item=(Long)row.get("targetItemId"),set=(Long)row.get("moldSetId");
        if(compatible!=null){item=((Number)compatible.get("itemId")).longValue();set=((Number)compatible.get("moldSetId")).longValue();}
        String digest=compatible==null?null:Objects.toString(compatible.get("compatibilityDigest"),null);
        var fingerprint=new LinkedHashMap<String,Object>();fingerprint.put("materials",materials);fingerprint.put("phone",phone);fingerprint.put("item",item);fingerprint.put("set",set);
        String request="research:"+row.get("applicationId")+":"+MoldApplicationMedia.hash(repo.json(fingerprint).getBytes(java.nio.charset.StandardCharsets.UTF_8)).substring(0,24);
        var reserved=codes.reserveResearch(new MoldApplicationCodes.Request(request,text(row.get("tipo")),service.codingModel(row),phoneCode,((Number)row.get("applicationId")).longValue(),phone,compatible==null?null:item,compatible==null?null:set,digest),project,materials,access.actor().username(),"new_set".equals(intent)?item:null,"new_set".equals(intent)?set:null);
        var values=MoldApplicationForms.codes(text(reserved.get("generatedCodes")));var matches=repo.jdbc().queryForList("select item_id as \"itemId\" from plm_collaboration_item where product_line_id=? and deleted_flag=0 and phone_model_code=?",project,reserved.get("phoneModelCode"));
        if(compatible==null&&row.get("itemId")!=null)item=(Long)row.get("itemId");else if(item==null&&matches.size()==1)item=((Number)matches.get(0).get("itemId")).longValue();
        if(item!=null){var selected=repo.jdbc().queryForList("select item_id as \"itemId\" from plm_collaboration_item where item_id=? and product_line_id=? and deleted_flag=0",item,project);if(selected.size()!=1)throw invalid("模具主档不属于原新品项目");matches=new ArrayList<>(selected);}
        String productName=repo.jdbc().queryForObject("select product_name from plm_product where product_id=? and deleted_flag=0",String.class,project);
        item=ensureMoldItem(row,project,productName,text(reserved.get("phoneModelCode")),phoneCode,item,matches,access.actor().username());
        boolean hasSets=repo.jdbc().queryForObject("select exists(select 1 from plm_collaboration_mold_set where item_id=? and deleted_flag=0)",Boolean.class,item);
        set=ensureMoldSet(item,set,"new_set".equals(intent),hasSets,text(row.get("approvalNo")),access.actor().username());
        if(compatible==null)ensureMoldParts(project,set,Map.of("materials",repo.node(repo.json(materials.stream().map(code->Map.of("code",code,"partType",com.yuewei.plm.common.util.ProductBusinessCodeGenerator.moldPartType(code))).toList()))),values,productName+" "+text(row.get("model")),access.actor().username());
        return Map.of("status","ready","codes",values,"itemId",item,"moldSetId",set,"materialCodes",materials,"reuseExisting",compatible!=null,"missingFields",List.of(),"missingMessages",List.of());
    }
    private Map<String,Object> pendingCoding(String field,String message){return Map.of("status","pending","missingFields",List.of(field),"missingMessages",List.of(message),"codes",List.of());}
    private Long ensureMoldItem(Map<String,Object> row,long line,String styleName,String phone,Long phoneCodeItem,Long selected,List<Map<String,Object>> matches,String actor){
        if(selected!=null){if(matches.stream().noneMatch(i->Objects.equals(i.get("itemId"),selected)))throw invalid("请选择匹配的协作档案");access.requireItem(selected);com.yuewei.plm.module.masterdata.ProductMoldLifecycleService.requireActive(repo.jdbc(),"item",selected);return selected;}
        if(!matches.isEmpty())throw new BusinessException(40901,"已有同型号协作档案，请明确选择关联");
        var names=repo.jdbc().queryForList("select product_line_id from plm_collaboration_item where deleted_flag=0 and mold_name is null and lower(btrim(style_name))=lower(btrim(?)) and lower(btrim(compatible_models))=lower(btrim(?))",styleName,row.get("model"));
        if(!names.isEmpty())throw new BusinessException(40901,names.stream().anyMatch(value->!Objects.equals(value.get("product_line_id"),line))?"同名同型号模具主档已归属其他产品，请核对原资料，不能自动关联":"已有同名同型号模具主档，请明确选择关联");
        var form=(JsonNode)row.get("form");
        return repo.jdbc().queryForObject("insert into plm_collaboration_item(product_line_id,style_name,compatible_models,phone_model_code,phone_model_code_item_id,sales_platform,reference_url,notes,created_by,updated_by) values(?,?,?,?,?,?,?,?,?,?) returning item_id",Long.class,line,styleName,row.get("model"),phone,phoneCodeItem,text(form.path("salesChannel")),text(form.path("website")),"来源开模申请："+row.get("approvalNo")+"；价格原值："+Objects.toString(text(form.path("phonePrice")),"未提供"),actor,actor);
    }
    private Long ensureMoldSet(long item,Long selected,boolean newSet,boolean hasExisting,String approval,String actor){
        if(selected!=null){com.yuewei.plm.module.masterdata.ProductMoldLifecycleService.requireActive(repo.jdbc(),"mold_set",selected);access.requireMold(selected);if(repo.jdbc().queryForObject("select count(*) from plm_collaboration_mold_set where mold_set_id=? and item_id=? and deleted_flag=0",Integer.class,selected,item)!=1)throw invalid("模具套不属于所选协作档案");return selected;}
        if(!newSet&&hasExisting)throw new BusinessException(40901,"模具编码已关联实物套，请选择已有模具套");
        return insertMoldSet(item,null,approval,actor);
    }
    private Long insertMoldSet(long item,Long sourceSet,String approval,String actor) {
        return repo.jdbc().queryForObject("""
            insert into plm_collaboration_mold_set(item_id,set_no,set_name,source_mold_set_id,created_by,updated_by)
            select ?,coalesce(max(set_no),0)+1,'开模申请 '||?, ?,?,? from plm_collaboration_mold_set where item_id=?
            returning mold_set_id
            """,Long.class,item,Objects.toString(approval,""),sourceSet,actor,actor,item);
    }
    private void ensureMoldParts(long line,long set,Map<String,Object> config,List<String> moldCodes,String name,String actor){
        for(String code:moldCodes){
            var codeParts=businessCodes.parseMoldCode(code,Objects.toString(config.get("productSpecificCode"),null),null,null);
            JsonNode material=null;for(var m:(JsonNode)config.get("materials"))if(m.path("code").asText().equals(codeParts.materialCode()))material=m;
            if(material==null)throw invalid("材质部件映射缺失");String part=material.path("partType").asText();
            var relations=repo.jdbc().queryForList("select product_mold_code_id,product_id from plm_product_mold_code where mold_code=?",code);Long relation;
            if(relations.isEmpty())relation=repo.jdbc().queryForObject("insert into plm_product_mold_code(product_id,mold_code,mold_prefix,product_code_prefix,product_specific_code,mold_name,status,created_by,updated_by) values(?,?,?,?,?,?,'active',?,?) returning product_mold_code_id",Long.class,line,code,"M"+codeParts.productSpecificCode(),"N"+codeParts.productSpecificCode(),codeParts.productSpecificCode(),name,actor,actor);
            else {if(((Number)relations.get(0).get("product_id")).longValue()!=line)throw invalid("模具编码已归属其他产品线");relation=((Number)relations.get(0).get("product_mold_code_id")).longValue();}
            var existing=repo.jdbc().queryForList("select product_mold_code_id,original_mold_code from plm_collaboration_mold_part where mold_set_id=? and part_type=?",set,part);
            if(!existing.isEmpty()&&((existing.get(0).get("product_mold_code_id")!=null&&!Objects.equals(existing.get(0).get("product_mold_code_id"),relation))||(text(existing.get(0).get("original_mold_code"))!=null&&!code.equalsIgnoreCase(text(existing.get(0).get("original_mold_code"))))))throw invalid("所选模具套部件已经关联另一编码");
            repo.jdbc().update("insert into plm_collaboration_mold_part(mold_set_id,part_type,product_mold_code_id,original_mold_code,physical_status) values(?,?,?,?,'unknown') on conflict(mold_set_id,part_type) do update set product_mold_code_id=excluded.product_mold_code_id,original_mold_code=excluded.original_mold_code",set,part,relation,code);
        }
    }
    private List<Map<String,Object>> projectMatches(Map<String,Object> row,long line,String phone,boolean scoped){
        var args=new ArrayList<Object>();args.add(line);String identity;
        if(row.get("phoneModelId")!=null){identity="(p.phone_model_member_id=? or (p.phone_model_member_id is null and p.source_instance_id=?))";args.add(row.get("phoneModelId"));args.add(row.get("instanceId"));}
        else {identity="(p.phone_model_code=? or lower(regexp_replace(btrim(p.model),'\\s+',' ','g'))=lower(regexp_replace(btrim(?),'\\s+',' ','g')) or p.source_instance_id=?)";args.add(phone);args.add(row.get("model"));args.add(row.get("instanceId"));}
        return repo.jdbc().queryForList("select p.product_id as \"projectId\",p.product_name as \"productName\",p.model,p.phone_model_code as \"phoneModelCode\",p.source_instance_id as \"sourceInstanceId\" from plm_product p where p.deleted_flag=0 and "+ProjectRegistration.modelCandidateSql("p")+" and p.parent_product_id=? and "+identity+(scoped?" and "+access.visibleSqlClause("product","p.product_id"):""),args.toArray());
    }
    /** New explicit selections cannot use a bare shared code to relink another phone's project. */
    private void requireProjectPhone(long projectId,long phoneModelId,long codeItemId) {
        var project=repo.jdbc().queryForMap("select phone_model_member_id,phone_model_code,model from plm_product where product_id=? and deleted_flag=0 for update",projectId);
        requireProjectPhoneData(project,phoneModelId,codeItemId);
    }
    private void requireProjectPhoneData(Map<String,Object> project,long phoneModelId,long codeItemId) {
        Object stored=project.get("phone_model_member_id");
        if(stored!=null) {
            if(((Number)stored).longValue()!=phoneModelId) throw invalid("已有项目属于另一标准手机成员，不能仅按相同编码关联");
            var selected=codes.references().requireEnabledModels(List.of(phoneModelId)).get(phoneModelId);
            if(!Objects.equals(selected.get("codeItemId"),codeItemId)||!Objects.equals(project.get("phone_model_code"),selected.get("phoneModelCode"))) throw invalid("已有项目原编码与所选标准手机不一致，请人工核对");
            return; // Its original model snapshot is not rewritten after a reference name changes.
        }
        String originalCode=text(project.get("phone_model_code"));
        if(originalCode==null) throw invalid("历史项目原编码缺失，请人工核对后关联标准手机");
        if(repo.jdbc().queryForObject("select count(*) from plm_code_item where code_type='phone_model' and code_value=? and code_item_id<>? and deleted_flag<>0",Long.class,originalCode,codeItemId)>0)
            throw invalid("历史项目缺少稳定手机关联且原码曾被重用，请人工核对原编码记录，不能按字符串关联");
        codes.references().requireSelectedPhone(phoneModelId,codeItemId,originalCode,text(project.get("model")));
    }
}
