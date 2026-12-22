package com.yuewei.plm.module.moldapplication;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.cfg.JsonNodeFeature;
import com.yuewei.plm.common.exception.BusinessException;
import com.yuewei.plm.common.util.ProductBusinessCodeGenerator;
import java.nio.charset.StandardCharsets;
import java.util.*;
import com.yuewei.plm.module.moldreference.PhoneModelReferenceRepository;
import com.yuewei.plm.module.moldreference.PhoneModelReferenceService;
import com.yuewei.plm.module.pilot.PilotAccessService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static com.yuewei.plm.module.moldapplication.MoldApplicationForms.*;

@Service
public class MoldApplicationCodes {
    @Autowired private com.yuewei.plm.module.moldsharing.MoldShareMappingService moldSharing;
    @org.springframework.beans.factory.annotation.Autowired
    private com.yuewei.plm.module.product.identity.ProductCodeReservationService identities;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.yuewei.plm.module.integration.dingtalk.service.UnifiedDingTalkCodingService unifiedCoding;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private DingTalkPhoneModelCombinationService phoneCombinations;
    private final MoldApplicationRepository repo;private final MoldApplicationProperties props;
    private final ProductBusinessCodeGenerator generator;private final ObjectMapper json;
    private final PhoneModelReferenceService references;
    @Autowired public MoldApplicationCodes(MoldApplicationRepository repo,MoldApplicationProperties props,ProductBusinessCodeGenerator generator,ObjectMapper json,PhoneModelReferenceService references) {this.repo=repo;this.props=props;this.generator=generator;this.json=json;this.references=references;}
    public MoldApplicationCodes(MoldApplicationRepository repo,MoldApplicationProperties props,ProductBusinessCodeGenerator generator,ObjectMapper json) {this(repo,props,generator,json,new PhoneModelReferenceService(repo.jdbc(),json,new PhoneModelReferenceRepository(repo.jdbc()),new PilotAccessService(repo.jdbc(),json),null));}
    PhoneModelReferenceService references() {return references;}
    ProductBusinessCodeGenerator.MoldCodeParts parseMoldCode(String code,String productSpecificCode,List<String> materials,String phoneCode) {
        return generator.parseMoldCode(code,productSpecificCode,materials,phoneCode);
    }
    public record Request(@com.fasterxml.jackson.annotation.JsonAlias("request_id") String requestId,String tipo,@com.fasterxml.jackson.annotation.JsonAlias("phone_model") String model,Long phoneCodeItemId,Long applicationId,
                          Long phoneModelId,Long itemId,Long moldSetId,String compatibilityDigest,Boolean isNewModel) {
        public Request(String requestId,String tipo,String model,Long phoneCodeItemId,Long applicationId) {this(requestId,tipo,model,phoneCodeItemId,applicationId,null,null,null,null,false);}
        public Request(String requestId,String tipo,String model,Long phoneCodeItemId,Long applicationId,Long phoneModelId,Long itemId,Long moldSetId,String compatibilityDigest) {
            this(requestId,tipo,model,phoneCodeItemId,applicationId,phoneModelId,itemId,moldSetId,compatibilityDigest,false);
        }
    }
    private record LegacyRequest(String requestId,String tipo,String model,Long phoneCodeItemId,Long applicationId) {}
    public Map<String,Object> config(String tipo) {
        var rows=repo.jdbc().queryForList("select tipo,product_line_id as \"productLineId\",product_specific_code as \"productSpecificCode\",material_codes::text as \"materialsJson\",version_no as version from plm_mold_application_config where tipo=? and active=true",tipo);
        if(rows.size()!=1)throw invalid("此 Tipo 尚未配置产品线和材质编码，请管理员核对配置");
        var result=rows.get(0);var materials=repo.node(result.remove("materialsJson"));
        for(var material:materials)requireMaterialPart(material.path("code").asText(),material.path("partType").asText());
        result.put("materials",materials);return result;
    }
    public Map<String,Object> dingTalkNewProductConfig(Long productLineId,String productName) {
        if(text(productName)==null)throw invalid("新产品开模申请缺少产品名称");
        var products=repo.jdbc().queryForList("""
            select product_id as \"productLineId\",product_name as \"productName\",
                   product_specific_code as \"productSpecificCode\"
              from plm_product p
             where (?::bigint is null or p.product_id=?)
               and p.product_type='product_line' and p.deleted_flag=0
               and (lower(btrim(p.product_name))=lower(btrim(?)) or exists(
                    select 1 from unnest(coalesce(p.application_aliases::text[],array[]::text[])) alias
                     where lower(btrim(alias))=lower(btrim(?))))
            order by p.product_id
            """,productLineId,productLineId,productName,productName);
        if(products.size()!=1)throw invalid("钉钉新产品名称与已关联的 PLM 产品线不一致，请先核对产品资料");
        var product=products.get(0);String prefix=text(product.get("productSpecificCode"));
        if(prefix==null||!prefix.matches("[A-Z]{2}"))throw invalid("产品线产品特定编码待补齐，不能登记模具编码");
        long resolvedLine=((Number)product.get("productLineId")).longValue();
        com.yuewei.plm.module.masterdata.ProductMoldLifecycleService.requireActive(repo.jdbc(),"product",resolvedLine);
        requireUnambiguousProductSpecificCode(resolvedLine,prefix);
        var declared=researchMaterials(resolvedLine);
        if(text(declared.get("conflict"))!=null)throw invalid(text(declared.get("conflict")));
        var materialCodes=(List<?>)declared.get("materialCodes");
        if(materialCodes.isEmpty())throw invalid("产品线材质资料待补齐，不能登记模具编码");
        var materials=new ArrayList<Map<String,String>>();
        for(Object value:materialCodes){String code=value.toString();String part=ProductBusinessCodeGenerator.moldPartType(code);requireMaterialPart(code,part);materials.add(Map.of("code",code,"partType",part));}
        var result=new LinkedHashMap<String,Object>();result.put("tipo",productName);result.put("productLineId",resolvedLine);result.put("productSpecificCode",prefix);result.put("materials",json.valueToTree(materials));result.put("version",0L);return result;
    }
    private void requireUnambiguousProductSpecificCode(long productLineId,String prefix){
        boolean conflict=Boolean.TRUE.equals(repo.jdbc().queryForObject("""
            select (select count(*) from plm_product p
                     where p.product_type='product_line' and p.deleted_flag=0
                       and coalesce(p.master_data_status,'active')='active'
                       and coalesce(p.status,'')<>'abandoned'
                       and coalesce(p.lock_status,'') not in ('frozen','abandoned')
                       and upper(btrim(p.product_specific_code))=?)>1
                or exists(select 1 from plm_product_specific_code_registry
                           where specific_code=? and state in ('reserved','referenced')
                             and product_id is distinct from ?::bigint)
                or exists(select 1 from plm_product_code_reservation
                           where specific_code=? and state in ('proposed','confirmed','invalid_held')
                             and product_id is distinct from ?::bigint)
                or exists(select 1 from plm_product_identity_evidence
                           where code=? and owner_id is distinct from ?::bigint)
            """,Boolean.class,prefix,prefix,productLineId,prefix,productLineId,prefix,productLineId));
        if(conflict)throw invalid("产品特定编码存在重复或历史占用，请先核对 PLM 编码台账");
    }
    public Map<String,Object> researchMaterials(long project){
        Set<String> configured=null;
        for(var row:repo.jdbc().queryForList("select material_codes::text as materials from plm_mold_application_config where product_line_id=? and active=true",project)){
            var current=new TreeSet<String>();
            for(var material:repo.node(row.get("materials"))){String code=material.path("code").asText();try{requireMaterialPart(code,material.path("partType").asText());}catch(BusinessException invalid){return Map.of("materialCodes",List.of(),"conflict","原产品开模材质配置待核对");}current.add(code);}
            if(current.isEmpty()||configured!=null&&!configured.equals(current))return Map.of("materialCodes",List.of(),"conflict","原产品存在不一致的开模材质配置，请核对后自动续办");configured=current;
        }
        var products=repo.jdbc().queryForList("select material from plm_product where product_id=? and deleted_flag=0",project);var declared=new TreeSet<String>();
        if(products.size()==1&&text(products.get(0).get("material"))!=null){var tokens=text(products.get(0).get("material")).toUpperCase(Locale.ROOT).split("[\\s+＋/、,，;；|&-]+");if(Arrays.stream(tokens).allMatch(value->Set.of("PC","TPU").contains(value)))for(String value:tokens)declared.add("PC".equals(value)?"20":"10");}
        if(configured!=null&&!declared.isEmpty()&&!configured.equals(declared))return Map.of("materialCodes",List.of(),"conflict","原产品材质与开模材质配置冲突，请核对后自动续办");
        return Map.of("materialCodes",new ArrayList<>(configured==null?declared:configured),"conflict","");
    }
    public Map<String,Object> researchConfig(long project){
        var products=repo.jdbc().queryForList("select product_specific_code from plm_product where product_id=? and product_type='product_line' and deleted_flag=0",project);
        if(products.size()!=1)throw invalid("新品项目产品线不存在或已删除");
        String prefix=text(products.get(0).get("product_specific_code"));
        if(prefix==null||!prefix.matches("[A-Z]{2}"))throw invalid("产品特定编码待补齐，不能生成模具编码");
        var declared=researchMaterials(project);
        if(text(declared.get("conflict"))!=null)throw invalid(text(declared.get("conflict")));
        var materialCodes=(List<?>)declared.get("materialCodes");
        if(materialCodes.isEmpty())throw invalid("产品线开模材质待补齐，不能生成模具编码");
        var materials=new ArrayList<Map<String,String>>();
        for(Object value:materialCodes){String code=value.toString();materials.add(Map.of("code",code,"partType",ProductBusinessCodeGenerator.moldPartType(code)));}
        var config=new LinkedHashMap<String,Object>();config.put("productLineId",project);config.put("productSpecificCode",prefix);
        config.put("materials",json.valueToTree(materials));config.put("version",0L);return config;
    }
    public List<Map<String,Object>> configs(){return repo.jdbc().queryForList("select c.tipo,c.product_line_id as \"productLineId\",p.product_name as \"productName\",c.product_specific_code as \"productSpecificCode\",c.material_codes::text as \"materialsJson\",c.version_no as version from plm_mold_application_config c join plm_product p on p.product_id=c.product_line_id where c.active=true order by c.tipo").stream().peek(r->r.put("materials",repo.node(r.remove("materialsJson")))).toList();}
    void requireOnSaleProduct(Long line,String tipo) {
        var ids=new TreeSet<Long>();if(line!=null)ids.add(line);
        if(text(tipo)!=null)ids.addAll(repo.jdbc().queryForList("select product_line_id from plm_mold_application_config where tipo=? and active=true",Long.class,tipo));
        if(ids.isEmpty())return;
        new com.yuewei.plm.module.productionmetadata.ProductSalesPolicy(repo.jdbc()).requireMoldDevelopmentEligible(ids);
    }
    @Transactional
    public void saveConfig(String tipo,long line,String productCode,List<Map<String,String>> materials,Long version,String actor) {
        if(text(tipo)==null||tipo.length()>255||productCode==null||!productCode.matches("[A-Z]{2}"))throw invalid("Tipo 或产品特定编码无效");
        var rows=repo.jdbc().queryForList("select product_specific_code from plm_product where product_id=? and product_type='product_line' and deleted_flag=0",line);
        if(rows.size()!=1||!productCode.equals(text(rows.get(0).get("product_specific_code"))))throw invalid("产品特定编码须与所选产品线一致");
        if(materials==null||materials.isEmpty()||materials.size()>8)throw invalid("请配置材质编码和对应部件");
        Set<String> codes=new HashSet<>(),parts=new HashSet<>();
        for(var m:materials){if(m==null)throw invalid("材质配置无效");String code=m.get("code"),part=m.get("partType");requireMaterialPart(code,part);if(!codes.add(code)||!parts.add(part))throw invalid("材质须为两位编码，PC/TPU 部件不可重复");}
        repo.jdbc().queryForObject("select pg_advisory_xact_lock(610131101)",(rs,n)->true);
        var existing=repo.jdbc().queryForList("select version_no from plm_mold_application_config where tipo=? for update",tipo);
        if(!existing.isEmpty()&&(version==null||((Number)existing.get(0).get("version_no")).longValue()!=version))throw new BusinessException(40901,"配置已更新，请刷新后确认");
        repo.jdbc().update("""
            insert into plm_mold_application_config(tipo,product_line_id,product_specific_code,material_codes,updated_by)
            values(?,?,?,?::jsonb,?) on conflict(tipo) do update set product_line_id=excluded.product_line_id,
            product_specific_code=excluded.product_specific_code,material_codes=excluded.material_codes,version_no=plm_mold_application_config.version_no+1,
            updated_by=excluded.updated_by,updated_at=now()
            """,tipo,line,productCode,repo.json(materials),actor);
    }
    private static void requireMaterialPart(String code,String part) {
        if(part==null||!part.equals(ProductBusinessCodeGenerator.moldPartType(code)))throw invalid("材质编码须统一为 TPU=10、PC=20，请核对开模配置");
    }

    /** Read-only generation path. It validates identity and conflicts without creating a draft or reservation. */
    public Map<String,Object> preview(Request request,Map<String,Object> config,JsonNode plan,Long newSetItemId,long applicationId) {
        return preview(request,config,plan,newSetItemId,null,applicationId);
    }

    public Map<String,Object> preview(Request request,Map<String,Object> config,JsonNode plan,Long newSetItemId,
                                      Long newSetMoldSetId,long applicationId) {
        if(request==null||config==null)throw invalid("编码预览资料不完整");
        if(text(request.model())==null||request.model().length()>255)throw invalid("请填写型号");
        long productLine=((Number)config.get("productLineId")).longValue();
        String prefix=text(config.get("productSpecificCode"));
        if(prefix==null||!prefix.matches("[A-Z]{2}"))throw invalid("产品特定编码待补齐，不能生成模具编码");
        if(request.phoneModelId()==null||request.phoneCodeItemId()==null)throw invalid("请先选择有 PLM 四位手机码的标准手机和编码基准");
        var selected=references.requireSelectedPhone(request.phoneModelId(),request.phoneCodeItemId(),null,request.model());
        String phoneCode=text(selected.get("phoneModelCode"));
        if(phoneCode==null||!phoneCode.matches("[0-9]{4}"))throw invalid("编码基准手机缺少有效的四位手机码");

        boolean v2=plan!=null&&plan.path("codeRuleVersion").asInt()==2;
        if(v2) {
            MoldEngineeringPlan.requireCoding(plan);
            if(!Set.of("new","new_set").contains(plan.path("handling").asText()))throw invalid("当前办理方式不生成新模具编码");
            var holes=new TreeSet<String>();plan.path("specifications").forEach(spec->holes.add(spec.path("holeType").asText()));
            if(holes.size()!=1)throw invalid("不同孔型须分开预览和预留模具编码");
            if(!MoldEngineeringPlan.phones(plan).contains(request.phoneModelId())&&!MoldEngineeringPlan.usesSourceMoldCodes(plan))
                throw invalid("编码基准不属于本次适用手机范围");
            MoldEngineeringPlan.requireCombinationBaseMember(plan);
            if(plan.path("saveAsReusableCombination").asBoolean(false)) {
                if(phoneCombinations!=null) {
                    String combinationName=text(plan.path("phoneCombinationName"));
                    var existing=phoneCombinations.resolve(productLine,combinationName);
                    if(existing!=null) {
                        var ids=new HashSet<>(MoldEngineeringPlan.phones(plan));
                        var existingIds=existing.members().stream().map(DingTalkPhoneModelCombinationService.Member::phoneModelId).collect(java.util.stream.Collectors.toSet());
                        if(!ids.equals(existingIds)||existing.moldCodeBasePhoneModelId()!=request.phoneModelId())
                            throw new BusinessException(40901,"同一产品线和组合印字已登记了其他成员或编码基准");
                    }
                }
            }
            if("new".equals(plan.path("handling").asText()))moldSharing.requireUnmappedNew(productLine,plan);
        }
        if(newSetItemId!=null) {
            var item=repo.jdbc().queryForList("select product_line_id as \"productLineId\",coalesce(nullif(engraved_code,''),phone_model_code) as \"engravedCode\" from plm_collaboration_item where item_id=? and deleted_flag=0",newSetItemId);
            if(item.size()!=1||((Number)item.get(0).get("productLineId")).longValue()!=productLine)throw invalid("加开主档与产品线不一致");
            if(!v2&&!phoneCode.equals(phoneCodeFromOriginal(text(item.get(0).get("engravedCode")))))throw invalid("加开编码基准必须沿用已核实模具主档的原刻手机码");
            if(v2&&newSetMoldSetId==null)throw invalid("加开一套须选择已核实的原实物套");
        }

        List<Map<String,Object>> generated=new ArrayList<>();
        String hole=v2?plan.path("specifications").get(0).path("holeType").asText():null;
        List<Map<String,Object>> mappings=List.of();
        if(v2&&com.yuewei.plm.module.moldsharing.MoldShareMappingService.mappedMold(plan))
            mappings=moldSharing.resolvePlan(productLine,plan);
        Map<String,String> sourceSetCodes=v2&&newSetItemId!=null&&mappings.isEmpty()
            ?existingSetMoldCodes(newSetItemId,newSetMoldSetId,config,phoneCode):Map.of();
        for(JsonNode material:(JsonNode)config.get("materials")) {
            String materialCode=material.path("code").asText();String code;
            if(!mappings.isEmpty()) {
                if(newSetItemId==null||((Number)mappings.get(0).get("itemId")).longValue()!=newSetItemId)throw invalid("加开须沿用共模映射中已确认的原主档");
                code=null;for(var snapshot:(List<Map<String,Object>>)mappings.get(0).get("mappingSnapshots"))if(materialCode.equals(snapshot.get("materialCode")))code=Objects.toString(snapshot.get("moldCode"),null);
                if(code==null)throw invalid("本次材质缺少已确认的同孔型共模编码");
            } else if(!sourceSetCodes.isEmpty()) {
                code=sourceSetCodes.get(materialCode);
                if(code==null)throw invalid("所选原实物套缺少本次材质对应的原刻模具码");
            } else {
                code=v2?generator.generateMoldCode(prefix,materialCode,phoneCode,hole):generator.generateMoldCode(prefix,materialCode,phoneCode);
            }
            generated.add(Map.of("code",code,"materialCode",materialCode,"partType",material.path("partType").asText()));
        }
        String generatedCodes=String.join(" / ",generated.stream().map(item->item.get("code").toString()).toList());
        var conflicts=codeConflicts(generated.stream().map(item->item.get("code").toString()).toList(),productLine,applicationId,newSetItemId,newSetMoldSetId);
        var result=new LinkedHashMap<String,Object>();
        result.put("productLineId",productLine);result.put("productSpecificCode",prefix);result.put("phoneModelId",request.phoneModelId());
        result.put("phoneCodeItemId",selected.get("codeItemId"));result.put("phoneModelName",selected.get("modelName"));result.put("phoneModelCode",phoneCode);result.put("materials",generated);
        result.put("holeType",hole);result.put("generatedCodes",generatedCodes);result.put("conflicts",conflicts);result.put("available",conflicts.isEmpty());
        result.put("resolutionStatus",newSetItemId==null?"new_preview":"new_set_preview");
        if(v2)result.put("codeRuleVersion",2);
        return result;
    }

    private Map<String,String> existingSetMoldCodes(long itemId,long moldSetId,Map<String,Object> config,String phoneCode) {
        var parts=repo.jdbc().queryForList("""
            select part.part_type as "partType",
                   coalesce(nullif(upper(btrim(catalog.mold_code)),''),
                            nullif(upper(btrim(part.original_mold_code)),''),
                            nullif(upper(btrim(inventory.inventory_code)),'')) as "moldCode"
              from plm_collaboration_mold_set set_row
              join plm_collaboration_mold_part part on part.mold_set_id=set_row.mold_set_id
              left join plm_product_mold_code catalog on catalog.product_mold_code_id=part.product_mold_code_id and catalog.deleted_flag=0
              left join plm_inventory inventory on inventory.inventory_id=part.inventory_id
             where set_row.mold_set_id=? and set_row.item_id=? and set_row.deleted_flag=0
             order by part.part_type
            """,moldSetId,itemId);
        if(parts.isEmpty())throw invalid("所选原实物套没有可核验的 PC/TPU 模具部件");
        var result=new LinkedHashMap<String,String>();
        for(JsonNode material:(JsonNode)config.get("materials")) {
            String materialCode=material.path("code").asText();
            String partType=material.path("partType").asText();
            var matches=parts.stream().filter(part->partType.equals(part.get("partType"))).toList();
            if(matches.size()!=1)throw invalid("所选原实物套的"+partType+"部件缺失或存在重复，不能沿用模具码");
            String code=text(matches.get(0).get("moldCode"));
            if(code==null)throw invalid("所选原实物套的"+partType+"原刻模具码待核对");
            try {
                var parsed=generator.parseMoldCode(code,text(config.get("productSpecificCode")),List.of(materialCode),phoneCode);
                if(!partType.equals(ProductBusinessCodeGenerator.moldPartType(parsed.materialCode())))throw invalid("所选原实物套部件材质与编码不一致");
            } catch(BusinessException mismatch) {
                throw invalid("所选原实物套的"+partType+"模具码与产品、材质或编码基准不一致");
            }
            result.put(materialCode,code.toUpperCase(Locale.ROOT));
        }
        return Map.copyOf(result);
    }

    private String phoneCodeFromOriginal(String original) {
        if(original==null)return null;
        if(original.matches("[0-9]{4}"))return original;
        try{return ProductBusinessCodeGenerator.moldPhoneCode(original);}
        catch(BusinessException incomplete){throw invalid("已有模具主档原刻码不是完整模具码或四位手机码，不能加开");}
    }

    private List<String> codeConflicts(List<String> moldCodes,long productLine,Long applicationId,Long newSetItemId,Long newSetMoldSetId) {
        var conflicts=new ArrayList<String>();
        for(String code:moldCodes) {
            boolean sameSet=newSetItemId!=null&&newSetMoldSetId!=null&&Boolean.TRUE.equals(repo.jdbc().queryForObject("""
                select exists(select 1 from plm_collaboration_mold_set s
                    join plm_collaboration_mold_part part on part.mold_set_id=s.mold_set_id
                    left join plm_product_mold_code catalog on catalog.product_mold_code_id=part.product_mold_code_id and catalog.deleted_flag=0
                    left join plm_inventory inventory on inventory.inventory_id=part.inventory_id
                   where s.mold_set_id=? and s.item_id=? and s.deleted_flag=0
                      and upper(coalesce(nullif(btrim(catalog.mold_code),''),nullif(btrim(part.original_mold_code),''),nullif(btrim(inventory.inventory_code),'')))=?)
                """,Boolean.class,newSetMoldSetId,newSetItemId,code));
            boolean otherCatalog=Boolean.TRUE.equals(repo.jdbc().queryForObject("""
                select exists(select 1 from plm_product_mold_code catalog
                 where upper(btrim(catalog.mold_code))=?
                   and (catalog.deleted_flag is distinct from 0 or catalog.product_id is distinct from ? or not exists(
                       select 1 from plm_collaboration_mold_part part
                       join plm_collaboration_mold_set mold_set on mold_set.mold_set_id=part.mold_set_id
                       where part.product_mold_code_id=catalog.product_mold_code_id
                         and mold_set.mold_set_id=? and mold_set.item_id=? and mold_set.deleted_flag=0)))
                """,Boolean.class,code,productLine,newSetMoldSetId,newSetItemId));
            if(Boolean.TRUE.equals(repo.jdbc().queryForObject("select exists(select 1 from plm_product_mold_code where upper(btrim(mold_code))=?)",Boolean.class,code))
                &&(!sameSet||otherCatalog))
                conflicts.add(code+" 已在 PLM 模具目录中登记");
            boolean otherInventory=Boolean.TRUE.equals(repo.jdbc().queryForObject("""
                select exists(select 1 from plm_inventory inventory
                 where upper(btrim(inventory.inventory_code))=? and not exists(
                     select 1 from plm_collaboration_mold_part part
                     join plm_collaboration_mold_set mold_set on mold_set.mold_set_id=part.mold_set_id
                     where part.inventory_id=inventory.inventory_id and mold_set.mold_set_id=?
                       and mold_set.item_id=? and mold_set.deleted_flag=0))
                """,Boolean.class,code,newSetMoldSetId,newSetItemId));
            if(otherInventory)
                conflicts.add(code+" 已有关联库存");
            var applications=repo.jdbc().queryForList("""
                select application_id,item_id,target_item_id,execution_intent as "executionIntent" from plm_mold_application
                 where deleted_flag=0 and (?::bigint is null or application_id<>?)
                   and exists(select 1 from regexp_split_to_table(coalesce(generated_codes,''),'[[:space:]/，,、;；]+') item
                               where upper(btrim(item))=?)
                """,applicationId,applicationId,code);
            for(var application:applications) {
                boolean sameTarget=newSetItemId!=null
                    &&(Objects.equals(newSetItemId,application.get("item_id") instanceof Number n?n.longValue():null)
                        ||"new_set".equals(application.get("executionIntent"))
                            &&Objects.equals(newSetItemId,application.get("target_item_id") instanceof Number n?n.longValue():null));
                if(!sameTarget)conflicts.add(code+" 已被另一条开模申请使用");
            }
            var reservations=repo.jdbc().queryForList("""
                select code.state,code.reservation_kind,code.owner_item_id,reservation.application_id as "applicationId",
                       application.item_id as "applicationItemId",application.target_item_id as "applicationTargetItemId",
                       application.execution_intent as "executionIntent"
                  from plm_mold_code_reservation_code code
                  join plm_mold_code_reservation reservation on reservation.request_id=code.request_id
                  left join plm_mold_application application on application.application_id=reservation.application_id
                 where code.code_value=? and code.state in ('active','conflict') and reservation.reservation_state='active'
                   and (?::bigint is null or reservation.application_id is distinct from ?)
                """,code,applicationId,applicationId);
            for(var reservation:reservations) {
                boolean sameTarget=newSetItemId!=null
                    &&(Objects.equals(newSetItemId,reservation.get("applicationItemId") instanceof Number n?n.longValue():null)
                        ||"new_set".equals(reservation.get("reservation_kind"))
                            &&(Objects.equals(newSetItemId,reservation.get("owner_item_id") instanceof Number n?n.longValue():null)
                                ||"new_set".equals(reservation.get("executionIntent"))
                                    &&Objects.equals(newSetItemId,reservation.get("applicationTargetItemId") instanceof Number n?n.longValue():null)));
                if(!sameTarget)conflicts.add(code+" 已被其他有效编码预留占用");
            }
            if(newSetItemId!=null&&!sameSet)conflicts.add(code+" 与所选加开主档的现有实物关系不匹配");
            boolean otherOriginalReference=Boolean.TRUE.equals(repo.jdbc().queryForObject("""
                select exists(
                    select 1 from plm_collaboration_mold_part part
                    join plm_collaboration_mold_set mold_set on mold_set.mold_set_id=part.mold_set_id
                    where upper(btrim(part.original_mold_code))=?
                      and (?::bigint is null or mold_set.item_id<>?)
                ) or exists(
                    select 1 from plm_collaboration_item item
                    where upper(btrim(item.engraved_code))=?
                      and (?::bigint is null or item.item_id<>?)
                )
                """,Boolean.class,code,newSetItemId,newSetItemId,code,newSetItemId,newSetItemId));
            if(otherOriginalReference)conflicts.add(code+" 已作为其他模具主档或实物套的原始刻码保留");
        }
        return conflicts.stream().distinct().toList();
    }

    public String previewFingerprint(Object context) {
        try {
            // PostgreSQL jsonb can reorder object fields when the draft is saved.
            byte[] canonical = json.writer()
                .with(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
                .with(JsonNodeFeature.WRITE_PROPERTIES_SORTED)
                .writeValueAsBytes(context);
            return MoldApplicationMedia.hash(canonical);
        } catch (JsonProcessingException e) {
            throw invalid("编码预览资料无法序列化");
        }
    }

    @Transactional
    public Map<String,Object> reserve(Request request,String actor) {return reserve(request,actor,null);}
    @Transactional
    public Map<String,Object> reserve(Request request,String actor,Long newSetItemId) {
        return reserve(request,actor,newSetItemId,null);
    }
    @Transactional
    public Map<String,Object> reserve(Request request,String actor,Long newSetItemId,Long newSetMoldSetId) {
        return reserveConfigured(request,actor,newSetItemId,newSetMoldSetId,config(request.tipo()),false);
    }
    @Transactional
    public Map<String,Object> reserveResearch(Request request,long project,List<String> materialCodes,String actor,Long newSetItemId) {
        return reserveResearch(request,project,materialCodes,actor,newSetItemId,null);
    }
    @Transactional
    public Map<String,Object> reserveResearch(Request request,long project,List<String> materialCodes,String actor,
                                              Long newSetItemId,Long newSetMoldSetId) {
        if(request.phoneModelId()==null||request.phoneCodeItemId()==null)throw invalid("标准手机及原编码待补齐，不能自动分配新编号");
        references.requireSelectedPhone(request.phoneModelId(),request.phoneCodeItemId(),null,request.model());
        var products=repo.jdbc().queryForList("select product_specific_code from plm_product where product_id=? and product_type='product_line' and development_mode='launch_v1' and deleted_flag=0",project);
        if(products.size()!=1)throw invalid("原新品项目不存在");String prefix=text(products.get(0).get("product_specific_code"));
        if(identities!=null&&identities.isManaged(project))prefix=identities.pinForResearch(project,"开模编码预留："+request.requestId());
        if(prefix==null||!prefix.matches("[A-Z]{2}"))throw invalid("产品特定编码待补齐");
        if(materialCodes==null||materialCodes.isEmpty())throw invalid("请选择开模材质");
        List<Map<String,String>> materials=new ArrayList<>();for(String code:new TreeSet<>(materialCodes)){String part=ProductBusinessCodeGenerator.moldPartType(code);requireMaterialPart(code,part);materials.add(Map.of("code",code,"partType",part));}
        return reserveConfigured(request,actor,newSetItemId,newSetMoldSetId,
            Map.of("productLineId",project,"productSpecificCode",prefix,"materials",json.valueToTree(materials)),true);
    }
    private Map<String,Object> reserveConfigured(Request request,String actor,Long newSetItemId,Long newSetMoldSetId,
                                                  Map<String,Object> config,boolean research) {
        if(request.requestId()==null||!request.requestId().matches("[A-Za-z0-9:_-]{8,128}"))throw invalid("请提供有效请求ID");
        if(text(request.model())==null||request.model().length()>255)throw invalid("请填写型号");
        // Always acquire product locks before global code locks, including the legacy path.
        requireOnSaleProduct(((Number)config.get("productLineId")).longValue(),null);
        lockReservationCodes();
        boolean reuse=request.itemId()!=null||request.moldSetId()!=null||request.compatibilityDigest()!=null;
        JsonNode plan=null;
        if(request.applicationId()!=null) {
            var saved=repo.jdbc().queryForList("select source_snapshot_json::text as source,execution_resolution_json::text as resolution from plm_mold_application where application_id=? and deleted_flag=0",request.applicationId());
            if(saved.size()==1){var resolution=repo.node(saved.get(0).get("resolution"));plan=resolution.path("engineeringPlan").isObject()?resolution.path("engineeringPlan"):repo.node(saved.get(0).get("source")).path("engineeringPlan");}
        }
        boolean v2=plan!=null&&plan.path("codeRuleVersion").asInt()==2;
        List<Map<String,Object>> mappings=List.of();String hole=null;
            if(v2){MoldEngineeringPlan.requireCoding(plan);var holes=new TreeSet<String>();plan.path("specifications").forEach(spec->holes.add(spec.path("holeType").asText()));if(holes.size()!=1)throw invalid("不同孔型须分开预览和预留模具编码");if("new".equals(plan.path("handling").asText()))moldSharing.requireUnmappedNew(((Number)config.get("productLineId")).longValue(),plan);hole=plan.path("specifications").get(0).path("holeType").asText();if(com.yuewei.plm.module.moldsharing.MoldShareMappingService.mappedMold(plan))mappings=moldSharing.resolvePlan(((Number)config.get("productLineId")).longValue(),plan);}
        Object fingerprint=reuse||request.phoneModelId()!=null?request:new LegacyRequest(request.requestId(),request.tipo(),request.model(),request.phoneCodeItemId(),request.applicationId());
        if(v2)fingerprint=Map.of("request",fingerprint,"engineeringPlan",plan);
        if(newSetItemId!=null)fingerprint=Map.of("request",fingerprint,"newSetItemId",newSetItemId,
            "newSetMoldSetId",newSetMoldSetId==null?0L:newSetMoldSetId);
        if(research)fingerprint=Map.of("request",fingerprint,"config",config);
        String hash=MoldApplicationMedia.hash(repo.json(fingerprint).getBytes(StandardCharsets.UTF_8));
        var prior=repo.jdbc().queryForList("select request_hash,response::text response,reservation_state as state from plm_mold_code_reservation where request_id=?",request.requestId());
        if(!prior.isEmpty()) {
            if(!hash.equals(prior.get(0).get("request_hash")))throw new BusinessException(40901,"请求ID已对应另一份编码申请");
            if(!"active".equals(prior.get(0).get("state")))throw new BusinessException(40901,"该请求的编码预留已释放或替代，请重新预览确认");
            return json.convertValue(repo.node(prior.get(0).get("response")),new com.fasterxml.jackson.core.type.TypeReference<Map<String,Object>>(){});
        }
        Long phoneId=request.phoneCodeItemId();Map<String,Object> phone;
        Map<String,Object> selectedPhone=null;
        if(request.phoneModelId()!=null){if(phoneId==null)throw invalid("标准手机原编码待核对，不能自动分配新编号");selectedPhone=references.requireSelectedPhone(request.phoneModelId(),phoneId,null,request.model());}
        if(reuse) {
            if(request.phoneModelId()==null||request.itemId()==null||request.moldSetId()==null||phoneId==null)throw invalid("请明确选择标准手机、共模档案和完整实物套");
            var match=references.requireCompatibility(((Number)config.get("productLineId")).longValue(),request.phoneModelId(),request.itemId(),request.moldSetId(),request.compatibilityDigest());
            if(((Number)match.get("codeItemId")).longValue()!=phoneId)throw invalid("所选手机原编码记录与共模成员不一致，不能替换原刻码");
            var parts=(JsonNode)match.get("parts");var originals=new ArrayList<Map<String,Object>>();
            for(var part:parts) {
                String code=part.path("code").asText();String partType=part.path("partType").asText();
                boolean configured=false;for(var material:(JsonNode)config.get("materials"))if(material.path("partType").asText().equals(partType)&&material.path("code").asText().equals(code.substring(3,5)))configured=true;
                if(!code.substring(1,3).equals(config.get("productSpecificCode"))||!configured)throw invalid("原PC/TPU刻码与申请款式材质配置不一致，不能复用");
                originals.add(Map.of("code",code,"materialCode",code.substring(3,5),"partType",partType));
            }
            var result=new LinkedHashMap<String,Object>();result.put("phoneCodeItemId",phoneId);result.put("phoneModelCode",match.get("phoneModelCode"));result.put("productLineId",config.get("productLineId"));result.put("productSpecificCode",config.get("productSpecificCode"));result.put("moldCodes",originals);result.put("generatedCodes",String.join(" / ",originals.stream().map(part->part.get("code").toString()).toList()));result.put("reuseExisting",true);result.put("reservationKind","reuse");result.put("compatibility",match);
            saveReservation(request,hash,phoneId,result,actor);return result;
        }
        if(phoneId==null) {
            if(!props.isCentralCodeEnabled())throw invalid("中央编码服务尚未启用，请先选择 PLM 已登记的手机型号");
            if(unifiedCoding==null)throw new BusinessException(50301,"PLM 统一手机编码服务暂不可用，请稍后重试");
            var resolved=unifiedCoding.resolvePhone(new com.yuewei.plm.module.integration.dingtalk.service.UnifiedDingTalkCodingService.PhoneRequest(
                request.requestId(),request.model(),null,request.isNewModel(),null,null));
            if(!"ready".equals(resolved.get("status")))throw invalid(Objects.toString(resolved.get("reason"),"请先在 PLM 登记手机型号"));
            if(!(resolved.get("phoneModelId") instanceof Number modelId)
                ||!(resolved.get("codeItemId") instanceof Number codeItemId))throw invalid("PLM 手机型号缺少标准手机或四位编码");
            phoneId=codeItemId.longValue();
            selectedPhone=references.requireSelectedPhone(modelId.longValue(),phoneId,null,request.model());
            phone=Map.of("code_item_id",phoneId,"code_value",Objects.toString(resolved.get("phoneModelCode")),"status","enabled");
        } else {
            var matches=repo.jdbc().queryForList("select code_item_id,code_value,code_name,status from plm_code_item where code_item_id=? and code_type='phone_model' and deleted_flag=0",phoneId);
            if(matches.size()!=1)throw invalid("请选择有效手机型号编码");phone=matches.get(0);
        }
        if(!"enabled".equals(phone.get("status")))throw invalid("手机型号编码已停用");
        phoneId=((Number)phone.get("code_item_id")).longValue();String phoneCode=phone.get("code_value").toString();
        if(!phoneCode.matches("\\d{4}"))throw invalid("手机型号编码必须为四位数字");
        Map<String,Object> newSetMaster=null;Map<String,String> sourceSetCodes=Map.of();String moldCodePhoneSegment=phoneCode;
        if(newSetItemId!=null&&mappings.isEmpty()){
            var master=repo.jdbc().queryForList("select item_id as \"itemId\",product_line_id as \"productLineId\",coalesce(nullif(engraved_code,''),phone_model_code) as \"engravedCode\" from plm_collaboration_item where item_id=? and deleted_flag=0",newSetItemId);
            if(master.size()!=1||!Objects.equals(master.get(0).get("productLineId"),config.get("productLineId")))throw invalid("加开主档与产品线配置不一致");
            String original=text(master.get(0).get("engravedCode"));
            if(v2) {
                if(newSetMoldSetId==null)throw invalid("加开一套须选择已核实的原实物套");
                String masterPhoneCode=null;
                if(original!=null)try{masterPhoneCode=phoneCodeFromOriginal(original);}catch(BusinessException incomplete){masterPhoneCode=null;}
                if(masterPhoneCode!=null&&!phoneCode.equals(masterPhoneCode))throw invalid("加开编码基准必须沿用已核实模具主档的原刻手机码");
                moldCodePhoneSegment=phoneCode;
                sourceSetCodes=existingSetMoldCodes(newSetItemId,newSetMoldSetId,config,phoneCode);
                var masterSnapshot=new LinkedHashMap<String,Object>(master.get(0));
                masterSnapshot.put("moldSetId",newSetMoldSetId);masterSnapshot.put("sourceMoldCodes",sourceSetCodes);
                newSetMaster=masterSnapshot;
            } else {
                moldCodePhoneSegment=Objects.toString(original,"");
                if(!moldCodePhoneSegment.matches("[0-9]{4}"))throw invalid("已有主档原刻码待核对，请先完善原刻码再加开");
                newSetMaster=master.get(0);
            }
        }
        List<Map<String,Object>> generated=new ArrayList<>();for(var material:(JsonNode)config.get("materials")) {
            String materialCode=material.path("code").asText();
            String value=v2&&sourceSetCodes.containsKey(materialCode)?sourceSetCodes.get(materialCode)
                :v2?generator.generateMoldCode(config.get("productSpecificCode").toString(),materialCode,moldCodePhoneSegment,hole)
                :generator.generateMoldCode(config.get("productSpecificCode").toString(),materialCode,moldCodePhoneSegment);
            if(!mappings.isEmpty()) {
                if(newSetItemId==null||((Number)mappings.get(0).get("itemId")).longValue()!=newSetItemId)throw invalid("共模加开须沿用已确认原主档");
                String mapped=null;for(var snapshot:(List<Map<String,Object>>)mappings.get(0).get("mappingSnapshots"))if(material.path("code").asText().equals(snapshot.get("materialCode")))mapped=snapshot.get("moldCode").toString();
                if(mapped==null)throw invalid("本次材质缺少同孔型共模映射");value=mapped;
            }
            generated.add(Map.of("code",value,"materialCode",material.path("code").asText(),"partType",material.path("partType").asText()));
        }
        var result=new LinkedHashMap<String,Object>();result.put("phoneCodeItemId",phoneId);result.put("phoneModelCode",phoneCode);result.put("productLineId",config.get("productLineId"));result.put("productSpecificCode",config.get("productSpecificCode"));result.put("moldCodes",generated);result.put("generatedCodes",String.join(" / ",generated.stream().map(g->g.get("code").toString()).toList()));result.put("reservationKind",newSetItemId==null?"new":"new_set");if(selectedPhone!=null){result.put("phoneModelId",request.phoneModelId());result.put("phoneSnapshot",selectedPhone);}
        if(v2){result.put("codeRuleVersion",2);result.put("holeType",hole);result.put("engineeringPlan",plan);result.put("moldSharingSnapshots",mappings);}
        if(newSetMaster!=null)result.put("newSetMaster",newSetMaster);
        requireAvailableMoldCodes(generated.stream().map(part->part.get("code").toString()).toList(),
            ((Number)config.get("productLineId")).longValue(),request.applicationId(),newSetItemId,newSetMoldSetId);
        saveReservation(request,hash,phoneId,result,actor);
        return result;
    }

    private void lockReservationCodes() {
        repo.jdbc().execute("select pg_advisory_xact_lock(66817399)");
        repo.jdbc().queryForObject("select pg_advisory_xact_lock(610131102)",(rs,n)->true);
    }

    private void requireAvailableMoldCodes(List<String> moldCodes,long productLine,Long applicationId,Long sourceItem,Long sourceSet) {
        var conflicts=codeConflicts(moldCodes,productLine,applicationId,sourceItem,sourceSet);
        if(!conflicts.isEmpty())throw new BusinessException(40901,String.join("；",conflicts));
    }

    record SubmittedMoldPart(String code,String materialCode,String partType) {}
    record SubmittedResearchReservation(String productSpecificCode,String phoneCode,long phoneCodeItemId,
                                        List<SubmittedMoldPart> parts) {}

    SubmittedResearchReservation requireSubmittedResearchReservation(Map<String,Object> application,String generatedCodes,JsonNode plan,
                                                                     Long sourceItem,Long sourceSet) {
        long applicationId=((Number)application.get("applicationId")).longValue();
        long project=((Number)application.get("productLineId")).longValue();
        requireOnSaleProduct(project,null);
        lockReservationCodes();
        var draftReservation=repo.activeResearchDraftReservation(application);
        if(draftReservation.isEmpty())throw invalid("找不到本次送审的唯一有效模具编码预留，请核对原申请");
        var response=repo.node(draftReservation.get("response"));
        if(!Objects.equals(generatedCodes,text(response.path("generatedCodes"))))
            throw invalid("送审模具编码与原预留不一致，请核对原申请");
        requireActiveReservation(draftReservation.get("request_id").toString(),MoldApplicationForms.codes(generatedCodes));
        var reserved=json.convertValue(response,new com.fasterxml.jackson.core.type.TypeReference<Map<String,Object>>(){});
        if(!(reserved.get("productLineId") instanceof Number line)||line.longValue()!=project
            ||!Integer.valueOf(2).equals(reserved.get("codeRuleVersion"))
            ||!Objects.equals(reserved.get("reservationKind"),plan.path("handling").asText())
            ||!(reserved.get("phoneModelId") instanceof Number phone)||!Objects.equals(application.get("phoneModelId"),phone.longValue())
            ||phone.longValue()!=plan.path("codePhoneModelId").asLong()
            ||!(reserved.get("phoneCodeItemId") instanceof Number codeItem)||!Objects.equals(application.get("phoneCodeItemId"),codeItem.longValue()))
            throw invalid("新品原预留的产品、办理方式或编码基准与申请不一致，请核对原申请");
        if(!json.valueToTree(reserved.get("engineeringPlan")).equals(plan))
            throw invalid("新品工程方案与送审预留不一致，请核对原申请");
        String prefix=text(reserved.get("productSpecificCode")),phoneCode=text(reserved.get("phoneModelCode"));
        if(prefix==null||!prefix.matches("[A-Z]{2}")||phoneCode==null||!phoneCode.matches("[0-9]{4}"))
            throw invalid("新品原预留的产品特定码或手机码无效，请核对原申请");
        var expected=MoldApplicationForms.codes(generatedCodes);
        var rawParts=json.valueToTree(reserved.get("moldCodes"));
        var parts=new ArrayList<SubmittedMoldPart>();
        var partTypes=new HashSet<String>();
        if(!rawParts.isArray()||rawParts.size()!=expected.size())throw invalid("新品原预留的模具部件明细不完整，请核对原申请");
        for(JsonNode part:rawParts){
            String code=text(part.path("code")),material=text(part.path("materialCode")),type=text(part.path("partType"));
            if(!expected.contains(code)||material==null||type==null||!partTypes.add(type)
                ||!type.equals(ProductBusinessCodeGenerator.moldPartType(material)))
                throw invalid("新品原预留的模具部件明细与送审编码不一致，请核对原申请");
            generator.parseMoldCode(code,prefix,List.of(material),phoneCode);
            parts.add(new SubmittedMoldPart(code,material,type));
        }
        if(application.get("moldSetId")==null){
            var standardPhone=references.requireEnabledModels(List.of(phone.longValue())).get(phone.longValue());
            references.requireSelectedPhone(phone.longValue(),codeItem.longValue(),phoneCode,text(standardPhone.get("modelName")));
            var config=researchConfig(project);
            if(!validateV2(applicationId,generatedCodes,plan,config,reserved))
                throw invalid("新品工程方案与送审预留不一致，请核对原申请");
            if(MoldEngineeringPlan.usesSourceMoldCodes(plan)&&(sourceItem==null||sourceSet==null
                ||!new HashSet<>(existingSetMoldCodes(sourceItem,sourceSet,config,phoneCode).values()).equals(new HashSet<>(expected))))
                throw invalid("加开原实物套的部件编码与送审预留不一致，请核对原申请");
            requireAvailableMoldCodes(expected,project,applicationId,sourceItem,sourceSet);
        }
        return new SubmittedResearchReservation(prefix,phoneCode,codeItem.longValue(),List.copyOf(parts));
    }

    private void saveReservation(Request request,String hash,Long phoneId,Map<String,Object> result,String actor) {
        repo.jdbc().update("insert into plm_mold_code_reservation(request_id,request_hash,application_id,phone_code_item_id,response,created_by) values(?,?,?,?,?::jsonb,?)",request.requestId(),hash,request.applicationId(),phoneId,repo.json(result),actor);
        String kind=Objects.toString(result.get("reservationKind"),"new");
        Long owner=result.get("newSetMaster") instanceof Map<?,?> master&&master.get("itemId") instanceof Number id?id.longValue():null;
        for(String code:MoldApplicationForms.codes(text(result.get("generatedCodes"))))
            repo.jdbc().update("insert into plm_mold_code_reservation_code(request_id,code_value,reservation_kind,owner_item_id,state) values(?,?,?,?,?)",
                request.requestId(),code,kind,owner,"active");
        repo.jdbc().update("insert into plm_mold_code_reservation_event(request_id,action,actor,reason) values(?,? ,?,?)",
            request.requestId(),"reuse".equals(kind)?"reused":"reserved",actor,null);
    }
    public Map<String,Object> reservedCompatibility(long applicationId,String generatedCodes) {
        var response=reservedSelection(applicationId,generatedCodes);Object value=response.get("compatibility");return value instanceof Map<?,?>?json.convertValue(value,new com.fasterxml.jackson.core.type.TypeReference<Map<String,Object>>(){}):null;
    }
    public Map<String,Object> reservedNewSet(long applicationId,String generatedCodes){var result=reservedSelection(applicationId,generatedCodes).get("newSetMaster");return result instanceof Map<?,?>?json.convertValue(result,new com.fasterxml.jackson.core.type.TypeReference<Map<String,Object>>(){}):null;}
    public Object reservedMoldSharing(long applicationId,String generatedCodes){return reservedSelection(applicationId,generatedCodes).getOrDefault("moldSharingSnapshots",List.of());}
    public Long reservedPhoneModelId(long applicationId,String generatedCodes) {
        var response=reservedSelection(applicationId,generatedCodes);Object value=response.get("phoneModelId");if(value==null&&response.get("compatibility") instanceof Map<?,?> compatible)value=compatible.get("phoneModelId");return value==null?null:((Number)value).longValue();
    }
    public void requireActiveReservation(long applicationId,String generatedCodes) {
        var rows=repo.jdbc().queryForList("""
            select request_id from plm_mold_code_reservation
             where application_id=? and reservation_state='active' and response->>'generatedCodes'=?
             order by created_at desc,request_id desc for update
            """,applicationId,generatedCodes);
        if(rows.size()!=1)throw invalid("模具编码没有唯一有效预留，请重新预览并确认编码");
        String requestId=rows.get(0).get("request_id").toString();
        requireActiveReservation(requestId,MoldApplicationForms.codes(generatedCodes));
    }
    public void requireActiveReservation(String requestId,Collection<String> expectedCodes) {
        var reservations=repo.jdbc().queryForList("select reservation_state from plm_mold_code_reservation where request_id=? for update",requestId);
        if(reservations.size()!=1||!"active".equals(reservations.get(0).get("reservation_state")))
            throw invalid("模具编码预留已释放、冲突或不存在，请重新预览并确认编码");

        var expectedValues=expectedCodes==null?List.<String>of():expectedCodes.stream()
            .filter(Objects::nonNull).map(code->code.strip().toUpperCase(Locale.ROOT)).toList();
        var expected=new TreeSet<>(expectedValues);
        var reserved=repo.jdbc().queryForList("select code_value,state from plm_mold_code_reservation_code where request_id=? order by code_value",requestId);
        var actual=new TreeSet<String>();
        boolean allActive=true;
        for(var row:reserved) {
            if(!"active".equals(row.get("state")))allActive=false;
            String code=text(row.get("code_value"));
            if(code!=null)actual.add(code.toUpperCase(Locale.ROOT));
        }
        if(expected.isEmpty()||expectedValues.size()!=expected.size()||reserved.size()!=expected.size()
            ||!allActive||!expected.equals(actual))
            throw invalid("模具编码预留明细已释放、冲突或不完整，请重新预览后确认");
    }
    public void supersedeDraftReservations(long applicationId,String actor,String reason) {
        var rows=repo.jdbc().queryForList("select request_id from plm_mold_code_reservation where application_id=? and reservation_state='active' for update",applicationId);
        for(var row:rows) {
            String requestId=row.get("request_id").toString();
            repo.jdbc().update("update plm_mold_code_reservation set reservation_state='superseded',released_at=now(),released_by=?,release_reason=? where request_id=? and reservation_state='active'",actor,reason,requestId);
            repo.jdbc().update("update plm_mold_code_reservation_code set state='superseded' where request_id=? and state in ('active','conflict')",requestId);
            repo.jdbc().update("insert into plm_mold_code_reservation_event(request_id,action,actor,reason) values(?,'superseded',?,?)",requestId,actor,reason);
        }
    }
    public int releaseDraftReservations(long applicationId,String actor,String reason) {
        var rows=repo.jdbc().queryForList("select request_id from plm_mold_code_reservation where application_id=? and reservation_state='active' for update",applicationId);
        for(var row:rows) {
            String requestId=row.get("request_id").toString();
            repo.jdbc().update("update plm_mold_code_reservation set reservation_state='released',released_at=now(),released_by=?,release_reason=? where request_id=? and reservation_state='active'",actor,reason,requestId);
            repo.jdbc().update("update plm_mold_code_reservation_code set state='released' where request_id=? and state in ('active','conflict')",requestId);
            repo.jdbc().update("insert into plm_mold_code_reservation_event(request_id,action,actor,reason) values(?,'released',?,?)",requestId,actor,reason);
        }
        return rows.size();
    }
    /** Release unbuilt DingTalk code reservations after PLM confirms rejection or withdrawal. */
    @Transactional
    public int releaseTerminatedDingTalkReservations(long applicationId) {
        var applications=repo.jdbc().queryForList("""
            select source_system,remote_status,remote_result,status,approval_granted,item_id,mold_set_id,
                   execution_exception_json->>'state' as exception_state,
                   execution_exception_json->>'reason' as exception_reason,generated_codes
              from plm_mold_application where application_id=? and deleted_flag=0
             for update
            """,applicationId);
        if(applications.size()!=1)return 0;
        var application=applications.get(0);
        if(!"dingtalk".equals(application.get("source_system"))
            ||application.get("item_id")!=null||application.get("mold_set_id")!=null)return 0;
        String remote=Objects.toString(application.get("remote_status"),"");
        String remoteResult=Objects.toString(application.get("remote_result"),"");
        String status=Objects.toString(application.get("status"),"");
        String exception=Objects.toString(application.get("exception_state"),"");
        boolean terminated="TERMINATED".equals(remote)||"terminated".equals(status)||"terminated".equals(exception);
        boolean rejected="rejected".equals(status)||"rejected".equals(exception)
            ||Set.of("refuse","reject","rejected").contains(remoteResult.toLowerCase(Locale.ROOT));
        if(!terminated&&!rejected)return 0;
        String generated=Objects.toString(application.get("generated_codes"),"").trim();
        if(!hasValidCodes(generated))return 0;
        Set<String> expected=new TreeSet<>(codes(generated));
        var reservations=repo.jdbc().queryForList("""
            select request_id,response::text as response
              from plm_mold_code_reservation
             where reservation_state='active'
               and application_id=?
             order by created_at,request_id for update
            """,applicationId);
        int released=0;
        String reason=Objects.toString(application.get("exception_reason"),"").trim();
        if(reason.isBlank())reason=terminated?"钉钉审批已撤回，释放未建档的模具编码预留":"钉钉审批已拒绝，释放未建档的模具编码预留";
        for(var reservation:reservations) {
            String requestId=Objects.toString(reservation.get("request_id"),"");
            JsonNode response=repo.node(reservation.get("response"));
            String reservedCodes=response.path("generatedCodes").asText("");
            if(!hasValidCodes(reservedCodes)||!expected.equals(new TreeSet<>(codes(reservedCodes))))continue;
            int releasedForRequest=0;
            for(String code:expected) {
                boolean catalog=Boolean.TRUE.equals(repo.jdbc().queryForObject(
                    "select exists(select 1 from plm_product_mold_code where upper(btrim(mold_code))=? and deleted_flag=0)",
                    Boolean.class,code));
                boolean inventory=Boolean.TRUE.equals(repo.jdbc().queryForObject(
                    "select exists(select 1 from plm_inventory where upper(btrim(inventory_code))=?)",
                    Boolean.class,code));
                if(catalog||inventory)continue;
                releasedForRequest+=repo.jdbc().update("""
                    update plm_mold_code_reservation_code set state='released'
                     where request_id=? and upper(btrim(code_value))=? and state in ('active','conflict')
                    """,requestId,code);
            }
            released+=releasedForRequest;
            boolean stillActive=Boolean.TRUE.equals(repo.jdbc().queryForObject("""
                select exists(select 1 from plm_mold_code_reservation_code
                               where request_id=? and state in ('active','conflict'))
                """,Boolean.class,requestId));
            if(!stillActive) {
                repo.jdbc().update("""
                    update plm_mold_code_reservation
                       set reservation_state='released',released_at=now(),released_by='dingtalk-sync',release_reason=?
                     where request_id=? and reservation_state='active'
                    """,reason,requestId);
            }
            if(releasedForRequest>0)repo.jdbc().update("""
                insert into plm_mold_code_reservation_event(request_id,action,actor,reason)
                values(?,'released','dingtalk-sync',?)
                """,requestId,reason);
        }
        return released;
    }
    /** Recheck the reserved context, without allocating any code or changing legacy fingerprints. */
    boolean validateV2(long applicationId,String generatedCodes,JsonNode plan,Map<String,Object> config) {
        if(plan==null||plan.path("codeRuleVersion").asInt()!=2)return false;
        return validateV2(applicationId,generatedCodes,plan,config,reservedSelection(applicationId,generatedCodes));
    }
    private boolean validateV2(long applicationId,String generatedCodes,JsonNode plan,Map<String,Object> config,Map<String,Object> reserved) {
        if("new".equals(plan.path("handling").asText()))moldSharing.requireUnmappedNew(((Number)config.get("productLineId")).longValue(),plan);
        if(!Objects.equals(json.valueToTree(reserved.get("engineeringPlan")),plan))throw invalid("工程规格已变化，请重新预留编码");
        var expected=new HashSet<String>();String phone=text(reserved.get("phoneModelCode"));
        var materials=new HashSet<String>();for(JsonNode material:(JsonNode)config.get("materials"))materials.add(material.path("code").asText());
        if(com.yuewei.plm.module.moldsharing.MoldShareMappingService.mappedMold(plan)){
            var mappings=moldSharing.resolvePlan(((Number)config.get("productLineId")).longValue(),plan);
            for(var snapshot:(List<Map<String,Object>>)mappings.get(0).get("mappingSnapshots"))if(materials.contains(snapshot.get("materialCode")))expected.add(snapshot.get("moldCode").toString());
        }else{
            if(reserved.get("newSetMaster") instanceof Map<?,?> master){
                var current=repo.jdbc().queryForList("select product_line_id as \"productLineId\",coalesce(nullif(engraved_code,''),phone_model_code) as \"engravedCode\" from plm_collaboration_item where item_id=? and deleted_flag=0",master.get("itemId"));
                if(current.size()!=1||!Objects.equals(master.get("engravedCode"),current.get(0).get("engravedCode")))throw invalid("加开原刻码已变化，请重新核对");
                var application=repo.jdbc().queryForList("select target_item_id as \"targetItemId\",target_mold_set_id as \"targetMoldSetId\" from plm_mold_application where application_id=? and deleted_flag=0",applicationId);
                Long itemId=application.size()==1&&application.get(0).get("targetItemId") instanceof Number value?value.longValue():null;
                Long setId=application.size()==1&&application.get(0).get("targetMoldSetId") instanceof Number value?value.longValue():null;
                Long reservedItemId=master.get("itemId") instanceof Number value?value.longValue():null;
                Long reservedSetId=master.get("moldSetId") instanceof Number value?value.longValue():null;
                if(!Objects.equals(itemId,reservedItemId)||!Objects.equals(setId,reservedSetId)||setId==null)throw invalid("加开所选原主档或实物套已变化，请重新核对");
                String original=text(current.get(0).get("engravedCode"));
                String masterPhoneCode=null;
                if(original!=null)try{masterPhoneCode=phoneCodeFromOriginal(original);}catch(BusinessException incomplete){masterPhoneCode=null;}
                if(masterPhoneCode!=null&&!Objects.equals(phone,masterPhoneCode))throw invalid("加开主档原刻手机码与所选实物套部件编码不一致");
                var currentCodes=existingSetMoldCodes(itemId,setId,config,phone);
                Map<String,String> reservedCodes=json.convertValue(master.get("sourceMoldCodes"),new com.fasterxml.jackson.core.type.TypeReference<Map<String,String>>(){});
                if(!Objects.equals(currentCodes,reservedCodes))throw invalid("加开所选原实物套的部件原刻码已变化，请重新预览确认");
                expected.addAll(currentCodes.values());
            }else for(String material:materials)expected.add(generator.generateMoldCode(config.get("productSpecificCode").toString(),material,phone,plan.path("specifications").get(0).path("holeType").asText()));
        }
        if(expected.size()!=materials.size()||!expected.equals(new HashSet<>(MoldApplicationForms.codes(generatedCodes))))throw invalid("预留编码与产品、材质或共模版本不一致，请重新核对");return true;
    }
    private Map<String,Object> reservedSelection(long applicationId,String generatedCodes) {var rows=repo.jdbc().queryForList("select response::text as response from plm_mold_code_reservation where application_id=? and reservation_state='active' and response->>'generatedCodes'=? order by created_at desc,request_id desc limit 1",applicationId,generatedCodes);return rows.isEmpty()?Map.of():json.convertValue(repo.node(rows.get(0).get("response")),new com.fasterxml.jackson.core.type.TypeReference<Map<String,Object>>(){});}
}
