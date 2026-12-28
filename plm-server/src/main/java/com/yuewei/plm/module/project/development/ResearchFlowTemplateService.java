package com.yuewei.plm.module.project.development;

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

import java.util.*;

@Service
@RequiredArgsConstructor
public class ResearchFlowTemplateService {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final PilotAccessService access;

    public List<Map<String,Object>> list(boolean includeDrafts) {
        access.requireDomesticView();
        if (includeDrafts) access.requirePermission("approval:view");
        else if (!access.hasPermission("approval:view")) access.requirePermission("project:view");
        String status = includeDrafts ? "" : " and status='published'";
        var rows = jdbc.queryForList("""
                select template_id as "templateId",template_name as "templateName",version_no as "versionNo",
                       status,default_flag as "defaultFlag",nodes::text as nodes,description,updated_at as "updatedAt"
                  from plm_research_flow_template
                 where deleted_flag=0
                """ + status + " order by template_name,version_no desc");
        rows.forEach(row -> row.put("nodes", read(row.get("nodes"))));
        return rows;
    }

    public Map<String,Object> options() {
        access.requireDomesticView();
        access.requirePermission("approval:write");
        return Map.of(
                "owners", jdbc.queryForList("select user_id as \"userId\",coalesce(display_name,user_name,username) as name from sys_user where status='active' and deleted_flag=0 order by display_name,user_name,username"),
                "nodeTypes", List.of(Map.of("value","SYSTEM","label","系统研发节点"),Map.of("value","MANUAL","label","人工完成节点")),
                "systemActions", List.of(
                        Map.of("value","INITIATIVE_3D","label","立项与画3D产品图"),
                        Map.of("value","PRINT_SAMPLE","label","3D打印与样品确认"),
                        Map.of("value","MOLD_DESIGN","label","模具设计与开模"),
                        Map.of("value","PILOT","label","试产"),
                        Map.of("value","MOLD_TRANSFER","label","发模")
                ),
                "legacyStages", List.of(
                        Map.of("value",1,"label","立项"),Map.of("value",2,"label","采用开发型号与3D图纸"),
                        Map.of("value",3,"label","登记本轮实际收样"),Map.of("value",4,"label","确认代表样"),
                        Map.of("value",5,"label","确认设计与开模"),Map.of("value",6,"label","逐套试模与验证"),
                        Map.of("value",7,"label","试产与技术资料"),Map.of("value",8,"label","确认实际发模批次")
                )
        );
    }

    @Transactional
    public Map<String,Object> save(Long templateId, Map<String,Object> input) {
        permission();
        var actor = access.actor();
        var normalized = normalize(input);
        if (templateId == null) {
            Long version = jdbc.queryForObject("select coalesce(max(version_no),0)+1 from plm_research_flow_template where template_name=? and deleted_flag=0",Long.class,normalized.get("templateName"));
            templateId = jdbc.queryForObject("""
                    insert into plm_research_flow_template(template_name,version_no,status,default_flag,nodes,description,created_by,updated_by)
                    values(?,?,'draft',false,?::jsonb,?,?,?) returning template_id
                    """,Long.class,normalized.get("templateName"),version,write(normalized.get("nodes")),normalized.get("description"),actor.username(),actor.username());
        } else {
            var row = row(templateId);
            if (!"draft".equals(row.get("status"))) throw invalid("已发布模板请复制后编辑新版本");
            jdbc.update("update plm_research_flow_template set template_name=?,nodes=?::jsonb,description=?,updated_at=now(),updated_by=? where template_id=? and status='draft'",
                    normalized.get("templateName"),write(normalized.get("nodes")),normalized.get("description"),actor.username(),templateId);
        }
        return detail(templateId);
    }

    @Transactional
    public Map<String,Object> copy(long templateId) {
        permission();
        var source = row(templateId);
        Long version = jdbc.queryForObject("select coalesce(max(version_no),0)+1 from plm_research_flow_template where template_name=? and deleted_flag=0",Long.class,source.get("templateName"));
        Long next = jdbc.queryForObject("""
                insert into plm_research_flow_template(template_name,version_no,status,default_flag,nodes,description,created_by,updated_by)
                select template_name,?,'draft',false,nodes,description,?,? from plm_research_flow_template where template_id=? returning template_id
                """,Long.class,version,access.actor().username(),access.actor().username(),templateId);
        return detail(next);
    }

    @Transactional
    public Map<String,Object> publish(long templateId) {
        permission();
        var row = row(templateId);
        if (!"draft".equals(row.get("status"))) throw invalid("只有草稿流程可以发布");
        JsonNode nodes = read(row.get("nodes"));
        if (!nodes.isArray() || nodes.isEmpty()) throw invalid("研发流程至少需要一个节点");
        var actor = access.actor();
        jdbc.update("update plm_research_flow_template set status='published',default_flag=false,updated_at=now(),updated_by=? where template_id=? and status='draft'",actor.username(),templateId);
        return detail(templateId);
    }

    @Transactional
    public Map<String,Object> setDefault(long templateId) {
        permission();
        var row = row(templateId);
        if (!"published".equals(row.get("status"))) throw invalid("只有已发布流程可以设为默认");
        var actor = access.actor();
        jdbc.update("update plm_research_flow_template set default_flag=false,updated_at=now(),updated_by=? where default_flag and deleted_flag=0",actor.username());
        jdbc.update("update plm_research_flow_template set default_flag=true,updated_at=now(),updated_by=? where template_id=? and status='published'",actor.username(),templateId);
        return detail(templateId);
    }

    public Map<String,Object> detail(long templateId) {
        viewPermission();
        var result = row(templateId);
        result.put("nodes",read(result.get("nodes")));
        return result;
    }

    public Map<String,Object> simulate(long templateId) {
        viewPermission();
        var result = detail(templateId);
        var nodes = read(result.get("nodes"));
        var steps = new ArrayList<Map<String,Object>>();
        int step = 1;
        for (JsonNode node : nodes) {
            steps.add(Map.of(
                    "stepNo", step++,
                    "nodeCode", node.path("nodeCode").asText(),
                    "name", node.path("name").asText(),
                    "nodeType", node.path("nodeType").asText("SYSTEM"),
                    "systemAction", node.path("systemAction").asText(""),
                    "requiredMaterials", node.path("requiredMaterials"),
                    "status", "pending"));
        }
        result.put("simulation", Map.of("status", "pending", "currentStep", 1, "steps", steps));
        return result;
    }

    @Transactional
    public Map<String,Object> migrateLegacy(long legacyTemplateId) {
        permission();
        var templateRows = jdbc.queryForList("""
                select workflow_template_id as "workflowTemplateId",template_name as "templateName",
                       flow_type as "flowType",description
                  from plm_workflow_template
                 where workflow_template_id=? and deleted_flag=0
                """, legacyTemplateId);
        if (templateRows.size() != 1) throw invalid("旧研发时间线模板不存在");
        var template = templateRows.get(0);
        var legacyNodes = jdbc.queryForList("""
                select step_no as "stepNo",node_code as "nodeCode",node_name as "nodeName",
                       required_file_category as "requiredFileCategory"
                  from plm_workflow_template_node
                 where workflow_template_id=? and deleted_flag=0 and enabled_flag=1
                 order by step_no
                """, legacyTemplateId);
        if (legacyNodes.isEmpty()) throw invalid("旧研发时间线模板没有可迁移节点");

        String sourceName = Objects.toString(template.get("templateName"), "旧研发时间线模板").trim();
        String migratedName = (sourceName + "（新品研发流程）");
        if (migratedName.length() > 128) migratedName = migratedName.substring(0, 128);
        String description = "从旧研发时间线模板 #" + legacyTemplateId + " 迁移，历史项目继续保留原模板快照。";
        String[] codes = {"INIT_3D", "PRINT_SAMPLE", "MOLD_DESIGN", "PILOT", "MOLD_TRANSFER"};
        String[] names = {"立项与画3D产品图", "3D打印与样品确认", "模具设计与开模", "试产", "发模"};
        String[] actions = {"INITIATIVE_3D", "PRINT_SAMPLE", "MOLD_DESIGN", "PILOT", "MOLD_TRANSFER"};
        int[][] stageGroups = {{1, 2}, {3, 4}, {5, 6}, {7}, {8}};
        List<Map<String,Object>> nodes = new ArrayList<>();
        for (int index = 0; index < codes.length; index++) {
            var materials = new LinkedHashSet<String>();
            for (var legacy : legacyNodes) {
                int step = ((Number) legacy.get("stepNo")).intValue();
                boolean inGroup = false;
                for (int stage : stageGroups[index]) if (step == stage) inGroup = true;
                if (inGroup) {
                    String nodeName = Objects.toString(legacy.get("nodeName"), "").trim();
                    if (!nodeName.isBlank()) materials.add(nodeName);
                }
            }
            var node = new LinkedHashMap<String,Object>();
            node.put("stepNo", index + 1);
            node.put("nodeCode", codes[index]);
            node.put("name", names[index]);
            node.put("nodeType", "SYSTEM");
            node.put("systemAction", actions[index]);
            node.put("legacyStages", Arrays.stream(stageGroups[index]).boxed().toList());
            node.put("description", "由旧研发时间线第 " + Arrays.stream(stageGroups[index]).mapToObj(String::valueOf).collect(java.util.stream.Collectors.joining("、")) + " 阶段合并而来");
            node.put("ownerUserId", null);
            node.put("requiredMaterials", new ArrayList<>(materials));
            nodes.add(node);
        }
        var input = new LinkedHashMap<String,Object>();
        input.put("templateName", migratedName);
        input.put("description", description);
        input.put("nodes", nodes);
        return save(null, input);
    }

    private Map<String,Object> row(long id) {
        var rows=jdbc.queryForList("""
                select template_id as "templateId",template_name as "templateName",version_no as "versionNo",
                       status,default_flag as "defaultFlag",nodes::text as nodes,description,updated_at as "updatedAt"
                  from plm_research_flow_template where template_id=? and deleted_flag=0
                """,id);
        if(rows.size()!=1)throw invalid("新品研发流程模板不存在");
        return rows.get(0);
    }

    private Map<String,Object> normalize(Map<String,Object> input) {
        String name=Objects.toString(input.get("templateName"),"").trim();
        if(name.isBlank()||name.length()>128)throw invalid("流程名称必填且不能超过128字");
        JsonNode rawNodes=json.valueToTree(input.get("nodes"));
        if(rawNodes==null||!rawNodes.isArray()||rawNodes.isEmpty()||rawNodes.size()>8)throw invalid("研发流程节点数量须在1至8之间");
        ArrayNode nodes=json.createArrayNode();var codes=new HashSet<String>();var usedStages=new HashSet<Integer>();int position=0;
        for(JsonNode raw:rawNodes){
            String code=raw.path("nodeCode").asText("").trim().toUpperCase(Locale.ROOT);
            String nodeName=raw.path("name").asText(raw.path("nodeName").asText("")).trim();
            if(!code.matches("[A-Z0-9_]{2,96}")||!codes.add(code)||nodeName.isBlank()||nodeName.length()>128)throw invalid("节点编码和名称必填，节点编码不能重复");
            String type=raw.path("nodeType").asText("SYSTEM").toUpperCase(Locale.ROOT);
            if(!Set.of("SYSTEM","MANUAL").contains(type))throw invalid("节点类型无效");
            String systemAction=raw.path("systemAction").asText("").trim().toUpperCase(Locale.ROOT);
            if("SYSTEM".equals(type)&&!Set.of("INITIATIVE_3D","PRINT_SAMPLE","MOLD_DESIGN","PILOT","MOLD_TRANSFER").contains(systemAction))throw invalid("系统研发节点须选择已有的研发办理能力");
            if("MANUAL".equals(type))systemAction="";
            Long owner=null;if(raw.path("ownerUserId").canConvertToLong()&&raw.path("ownerUserId").asLong()>0)owner=raw.path("ownerUserId").asLong();
            if(owner!=null&&jdbc.queryForObject("select count(*) from sys_user where user_id=? and status='active' and deleted_flag=0",Integer.class,owner)!=1)throw invalid("节点负责人账号已停用或不存在");
            var stageNode=raw.path("legacyStages");var legacyStages=json.createArrayNode();
            if(!stageNode.isArray()||stageNode.isEmpty())throw invalid("每个流程节点须关联至少一个原有研发能力阶段");
            for(JsonNode value:stageNode){int n=value.asInt(-1);if(n<1||n>8||!usedStages.add(n))throw invalid("原研发阶段映射须在1至8之间且不能重复");legacyStages.add(n);}
            var required=raw.path("requiredMaterials");var requiredMaterials=json.createArrayNode();var uniqueMaterials=new LinkedHashSet<String>();
            if(required.isArray())for(JsonNode value:required){String text=value.asText("").trim();if(!text.isBlank()){if(text.length()>128)throw invalid("必需资料名称不能超过128字");uniqueMaterials.add(text);}}
            uniqueMaterials.forEach(requiredMaterials::add);
            var node=json.createObjectNode().put("stepNo",++position).put("nodeCode",code).put("name",nodeName).put("nodeType",type).put("systemAction",systemAction);
            node.put("description",raw.path("description").asText(""));if(owner==null)node.putNull("ownerUserId");else node.put("ownerUserId",owner);
            node.set("legacyStages",legacyStages);node.set("requiredMaterials",requiredMaterials);nodes.add(node);
        }
        if(usedStages.size()!=8)throw invalid("研发流程须完整映射原有八项研发能力，以保留现有办理能力和历史资料");
        String description=Objects.toString(input.get("description"),"").trim();if(description.length()>1000)throw invalid("流程说明不能超过1000字");
        return Map.of("templateName",name,"nodes",nodes,"description",description);
    }

    private void permission(){access.requireDomesticView();access.requirePermission("approval:write");}
    private void viewPermission(){access.requireDomesticView();access.requirePermission("approval:view");}
    private JsonNode read(Object value){try{return json.readTree(Objects.toString(value,"null"));}catch(Exception failure){return json.createArrayNode();}}
    private String write(Object value){try{return json.writeValueAsString(value);}catch(Exception failure){throw new IllegalStateException("无法保存研发流程模板",failure);}}
    private static BusinessException invalid(String message){return new BusinessException(40001,message);}
}
