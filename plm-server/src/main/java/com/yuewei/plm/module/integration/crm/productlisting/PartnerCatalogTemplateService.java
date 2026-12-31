package com.yuewei.plm.module.integration.crm.productlisting;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuewei.plm.module.partner.PartnerValues;
import com.yuewei.plm.module.pilot.PilotAccessService;
import java.util.*;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import static com.yuewei.plm.module.partner.PartnerValues.*;

/** CRUD for PLM-owned partner catalog templates. Definitions are stored as an immutable revision snapshot. */
@Service
@RequiredArgsConstructor
public class PartnerCatalogTemplateService {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final PilotAccessService access;

    public List<Map<String,Object>> list(String supplierCode) {
        access.requireDomesticView();
        access.requirePermission("partner:view");
        if (supplierCode == null || supplierCode.isBlank()) {
            return jdbc.queryForList("""
                    select template_id as \"id\",supplier_code as \"supplierCode\",revision,name_zh as \"name\",
                           name_en as \"nameEn\",name_es as \"nameEs\",definition,coding_rule as \"codingRule\",
                           sales,active from plm_partner_catalog_template where active order by supplier_code,template_id,revision desc
                    """).stream().map(this::normalize).toList();
        }
        return jdbc.queryForList("""
                select template_id as \"id\",supplier_code as \"supplierCode\",revision,name_zh as \"name\",
                       name_en as \"nameEn\",name_es as \"nameEs\",definition,coding_rule as \"codingRule\",
                       sales,active from plm_partner_catalog_template
                 where supplier_code=? and active order by revision desc
                """, supplierCode.strip()).stream().map(this::normalize).toList();
    }

    public Map<String,Object> findActive(String supplierCode, String templateId, int revision) {
        var rows = templateId == null || templateId.isBlank()
                ? jdbc.queryForList("""
                    select template_id as \"id\",supplier_code as \"supplierCode\",revision,name_zh as \"name\",
                           name_en as \"nameEn\",name_es as \"nameEs\",definition,coding_rule as \"codingRule\",
                           sales,active from plm_partner_catalog_template
                     where supplier_code=? and active order by revision desc limit 1
                    """, supplierCode)
                : jdbc.queryForList("""
                    select template_id as \"id\",supplier_code as \"supplierCode\",revision,name_zh as \"name\",
                           name_en as \"nameEn\",name_es as \"nameEs\",definition,coding_rule as \"codingRule\",
                           sales,active from plm_partner_catalog_template
                     where supplier_code=? and template_id=? and revision=?
                    """, supplierCode, templateId, revision);
        return rows.size() == 1 ? normalize(rows.get(0)) : Map.of();
    }

    public Map<String,Object> findEnabledRevision(String supplierCode, String templateId, int revision) {
        var rows = jdbc.queryForList("""
                select template_id as "id",supplier_code as "supplierCode",revision,name_zh as "name",
                       name_en as "nameEn",name_es as "nameEs",definition,coding_rule as "codingRule",
                       sales,active from plm_partner_catalog_template
                 where supplier_code=? and template_id=? and revision=? and active
                """, supplierCode, templateId, revision);
        return rows.size() == 1 ? normalize(rows.get(0)) : Map.of();
    }

    @Transactional
    public Map<String,Object> save(Map<String,Object> input) {
        access.requireDomesticView();
        access.requirePermission("partner:write");
        String id = required(input.get("id"), "模板编号");
        String supplier = required(input.get("supplierCode"), "供应商");
        int revision = (int) number(input.getOrDefault("revision", 1));
        String name = required(input.get("name"), "中文模板名称");
        require(id.matches("[A-Za-z0-9_-]{1,64}"), "模板编号格式无效");
        require(revision > 0, "模板版本无效");
        require(jdbc.queryForObject("select exists(select 1 from plm_supplier_profile where supplier_code=? and deleted_flag=0)", Boolean.class, supplier), "供应商不存在或已停用");
        String nameEn = required(input.get("nameEn"), "英文模板名称");
        String nameEs = required(input.get("nameEs"), "西语模板名称");
        Map<String,Object> definition = normalizeDefinition(input.get("definition"));
        Map<String,Object> codingRule = normalizeCodingRule(input.get("codingRule"), definition);
        Object sales = input.getOrDefault("sales", Map.of());
        boolean active = !Boolean.FALSE.equals(input.get("active"));
        String definitionJson=encode(json,definition),ruleJson=encode(json,codingRule),salesJson=encode(json,sales);
        var existing=jdbc.queryForList("select supplier_code,name_zh,name_en,name_es,definition::text,coding_rule::text,sales::text,active from plm_partner_catalog_template where template_id=? and revision=?",id,revision);
        if(existing.isEmpty()) {
            Integer latest=jdbc.queryForObject("select coalesce(max(revision),0) from plm_partner_catalog_template where template_id=?",Integer.class,id);
            require(revision>Objects.requireNonNullElse(latest,0),"模板版本必须高于已有版本，请使用新的版本号");
        } else {
            var row=existing.get(0);
            boolean same=supplier.equals(text(row.get("supplier_code")))&&name.equals(text(row.get("name_zh")))
                    &&nameEn.equals(text(row.get("name_en")))&&nameEs.equals(text(row.get("name_es")))
                    &&signature(json,parseJson(row.get("definition"))).equals(signature(json,definition))
                    &&signature(json,parseJson(row.get("coding_rule"))).equals(signature(json,codingRule))
                    &&signature(json,parseJson(row.get("sales"))).equals(signature(json,sales));
            require(same,"已发布的模板版本不可覆盖，请增加版本号");
        }
        if (active) jdbc.update("update plm_partner_catalog_template set active=false,updated_at=now(),updated_by=? where supplier_code=?",access.actorId(),supplier);
        if(existing.isEmpty()) jdbc.update("""
                insert into plm_partner_catalog_template(template_id,supplier_code,revision,name_zh,name_en,name_es,definition,coding_rule,sales,active,created_by,updated_by)
                values(?,?,?,?,?,?,?::jsonb,?::jsonb,?::jsonb,?,?,?)
                """, id, supplier, revision, name, nameEn, nameEs, definitionJson, ruleJson, salesJson, active, access.actorId(), access.actorId());
        else jdbc.update("update plm_partner_catalog_template set active=?,updated_by=?,updated_at=now() where template_id=? and revision=?",active,access.actorId(),id,revision);
        var saved=jdbc.queryForList("select template_id as \"id\",supplier_code as \"supplierCode\",revision,name_zh as \"name\",name_en as \"nameEn\",name_es as \"nameEs\",definition,coding_rule as \"codingRule\",sales,active from plm_partner_catalog_template where supplier_code=? and template_id=? and revision=?",supplier,id,revision);
        return saved.size()==1?normalize(saved.get(0)):Map.of();
    }

    private Map<String,Object> normalizeDefinition(Object raw) {
        require(raw instanceof Map<?,?>,"字段定义必须为 JSON 对象");
        var definition=new LinkedHashMap<>(map(raw));
        var groups=maps(definition.get("codeGroups"));
        var rawFields=maps(definition.get("fields"));
        require(!rawFields.isEmpty()&&rawFields.size()<=100,"模板至少需要一个字段，最多100个");
        var ids=new HashSet<String>();var roles=new HashSet<String>();var fields=new ArrayList<Map<String,Object>>();
        for(var rawField:rawFields) {
            var field=new LinkedHashMap<>(rawField);
            String fieldId=required(field.get("id"),"字段编号");
            require(fieldId.matches("[A-Za-z0-9_-]{1,128}")&&ids.add(fieldId),"字段编号格式无效或重复："+fieldId);
            required(field.getOrDefault("name",field.get("nameZh")),"字段中文名称");
            required(field.get("nameEn"),"字段英文名称");required(field.get("nameEs"),"字段西语名称");
            String role=text(field.getOrDefault("role","OTHER")).toUpperCase(Locale.ROOT);
            require(Set.of("BRAND","MODEL","COLOR","OTHER").contains(role),"字段角色仅支持品牌、型号、颜色或其他："+fieldId);
            if(!"OTHER".equals(role))require(roles.add(role),"模板中的品牌、型号和颜色角色只能各配置一个");
            field.put("role",role);
            for(String flag:List.of("groupable","displayAsSwatch"))
                require(!field.containsKey(flag)||field.get(flag) instanceof Boolean,"字段属性 "+flag+" 必须是布尔值："+fieldId);
            if(Set.of("BRAND","MODEL").contains(role))require(Boolean.TRUE.equals(field.get("groupable")),"品牌和型号字段必须启用分组："+fieldId);
            String type=text(field.getOrDefault("type","TEXT")).toUpperCase(Locale.ROOT);
            require(Set.of("TEXT","SELECT","NUMBER").contains(type),"字段类型仅支持 TEXT、SELECT 或 NUMBER："+fieldId);
            require(!Boolean.TRUE.equals(field.get("displayAsSwatch"))||"SELECT".equals(type),"颜色色板属性只适用于选择字段："+fieldId);
            if("COLOR".equals(role))require("SELECT".equals(type)&&Boolean.TRUE.equals(field.get("displayAsSwatch")),"颜色字段必须是启用色板的选择字段："+fieldId);
            field.put("type",type);
            if("SELECT".equals(type)) {
                var options=maps(field.get("options"));
                if(options.isEmpty()) {
                    String groupId=text(field.get("codeGroupId"));
                    var group=groups.stream().filter(item->groupId.equals(text(item.get("id")))).findFirst().orElse(Map.of());
                    options=maps(group.get("options"));
                }
                String source=text(field.getOrDefault("source",field.get("valueSource"))).toUpperCase(Locale.ROOT);
                boolean dynamicField=Set.of("BRAND","MODEL").contains(role)
                        || Set.of("PHONE_BRAND","PHONE_MODEL","PHONE_MODEL_CODE").contains(source);
                require(dynamicField||!options.isEmpty(),"选择字段缺少编码组选项："+text(field.get("name")));
                var normalizedOptions=new ArrayList<Map<String,Object>>();var optionIds=new HashSet<String>();var optionCodes=new HashSet<String>();
                for(var rawOption:options) {
                    var option=new LinkedHashMap<>(rawOption);
                    String optionId=required(option.get("id"),"选项稳定编号"),code=required(option.get("code"),"选项编码");
                    require(optionId.matches("[A-Za-z0-9_-]{1,128}")&&optionIds.add(optionId)&&optionCodes.add(code.toUpperCase(Locale.ROOT)),"选项编号或编码重复");
                    String zh=required(option.getOrDefault("name",option.get("nameZh")),"选项中文名称");
                    required(option.get("nameEn"),"选项英文名称");required(option.get("nameEs"),"选项西语名称");
                    option.put("name",zh);option.remove("nameZh");normalizedOptions.add(option);
                }
                field.put("options",normalizedOptions);
            }
            fields.add(field);
        }
        definition.put("fields",fields);
        return definition;
    }

    private Map<String,Object> normalizeCodingRule(Object raw,Map<String,Object> definition) {
        require(raw instanceof Map<?,?>,"编码规则必须为 JSON 对象");
        var rule=new LinkedHashMap<>(map(raw));var parts=maps(rule.get("parts"));
        require(!parts.isEmpty()&&parts.size()<=20,"编码规则至少需要一个组成段，最多20段");
        String separator=text(rule.get("separator"));require(separator.matches("[A-Za-z0-9_-]{0,8}"),"货号分隔符只能使用字母、数字、下划线或短横线");
        Set<String> fieldIds=new HashSet<>();for(var field:maps(definition.get("fields")))fieldIds.add(text(field.get("id")));
        Set<String> sources=Set.of("SUPPLIER_CODE","STYLE_NUMBER","PHONE_MODEL_CODE","COLOR_CODE","FIELD","LITERAL");
        var normalized=new ArrayList<Map<String,Object>>();
        for(var rawPart:parts) {
            var part=new LinkedHashMap<>(rawPart);String source=text(part.getOrDefault("source","FIELD")).toUpperCase(Locale.ROOT);
            require(sources.contains(source),"编码规则包含未知来源："+source);part.put("source",source);
            if("FIELD".equals(source))require(fieldIds.contains(required(part.get("fieldId"),"编码字段")),"编码规则引用了不存在的字段");
            if("LITERAL".equals(source))required(part.get("literal"),"固定编码段");
            long length=number(part.getOrDefault("length",0));require(length>=0&&length<=255,"编码段长度无效");
            String pattern=text(part.get("pattern"));if(!pattern.isBlank()){require(pattern.length()<=255,"编码段格式过长");try{Pattern.compile(pattern);}catch(RuntimeException failure){throw invalid("编码段格式无效："+source);}}
            normalized.add(part);
        }
        rule.put("parts",normalized);rule.put("separator",separator);return rule;
    }

    @SuppressWarnings("unchecked")
    private Map<String,Object> normalize(Map<String,Object> row) {
        var out = new LinkedHashMap<>(row);
        out.put("definition", parseJson(out.get("definition")));
        out.put("codingRule", parseJson(out.get("codingRule")));
        out.put("sales", parseJson(out.get("sales")));
        return out;
    }

    private Object parseJson(Object value) {
        if (value instanceof Map<?,?> || value instanceof List<?>) return value;
        try { return json.readValue(text(value), Object.class); } catch (Exception e) { return Map.of(); }
    }
}
