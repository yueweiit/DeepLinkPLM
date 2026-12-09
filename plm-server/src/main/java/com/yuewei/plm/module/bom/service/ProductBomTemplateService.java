package com.yuewei.plm.module.bom.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yuewei.plm.module.bom.entity.ProductBom;
import com.yuewei.plm.module.bom.entity.ProductBomRouteColor;
import com.yuewei.plm.module.bom.entity.ProductProductionColorDecision;
import com.yuewei.plm.module.bom.repository.ProductBomRepository;
import com.yuewei.plm.module.masterdata.MasterDataAdoption;
import com.yuewei.plm.module.pilot.PilotAccessService;
import com.yuewei.plm.module.process.dto.ProcessOperationDTO;
import com.yuewei.plm.module.process.dto.ProcessRouteSaveDTO;
import com.yuewei.plm.module.process.service.ProcessRouteInheritanceService;
import com.yuewei.plm.module.process.service.ProcessRouteService;
import com.yuewei.plm.module.process.vo.ProcessOperationVO;
import com.yuewei.plm.repository.entity.Product;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import static com.yuewei.plm.module.masterdata.MasterDataSnapshot.invalid;
import static com.yuewei.plm.module.masterdata.MasterDataSnapshot.require;

@Service
@RequiredArgsConstructor
public class ProductBomTemplateService {
    private static final String VERSION = "V1";
    private static final Set<String> OPERATION_IDENTITY_FIELDS = Set.of(
        "productSpecificCode", "phoneModelCode", "colorCode", "businessOperationCode",
        "businessOperationCodeManualFlag", "generatedFinishedProductCode", "codeGenerationContext"
    );
    private static final String ROUTE_HAS_MATERIALS = """
        exists (select 1 from plm_product_bom_item i
                 where i.product_bom_id=b.product_bom_id and i.deleted_flag=0
                   and case when b.source_type in ('mes_baseline','mes_derivative','mes_candidate','engineering_graph')
                     then exists (select 1 from plm_bom_item_target t where t.product_bom_item_id=i.product_bom_item_id
                                    and t.product_bom_route_id=r.product_bom_route_id)
                     else i.product_bom_route_id=r.product_bom_route_id end)
        """;
    private final JdbcTemplate jdbc;
    private final ProductBomRepository boms;
    private final ProcessRouteService processes;
    private final ProcessRouteInheritanceService processInheritance;
    private final BomInheritanceService inheritance;
    private final BomStructureService structure;
    private final PilotAccessService access;
    private final ObjectMapper json;

    public record Option(long bomId, String name, String versionNo, String colors, String routeName, String templateName) {}
    public record ConfiguredTemplate(long templateId, long sourceBomId, String templateName,
                                     String bomName, String versionNo, boolean enabled, int revision) {}
    public record Configuration(List<ConfiguredTemplate> templates, List<Option> sources) {}
    public record SaveTemplate(@Positive long sourceBomId, @NotBlank @Size(max = 120) String templateName,
                               @NotNull Boolean enabled, @Positive Integer revision) {}
    private record SourceColor(long id, long routeId, long processId, Long codeId, String code) {}
    private record SourceRoute(long processId, List<ProductBomRouteColor> colors) {}
    private record CopiedProcess(long id, String code, String name, Map<Long, Long> nodes) {}

    @Transactional(readOnly = true)
    public List<Option> options(long productId) {
        authorize(productId);
        return available(productId, true);
    }

    @Transactional(readOnly = true)
    public Configuration configuration(long productId) {
        authorize(productId);
        requireProductLine(productId);
        return new Configuration(configured(productId), available(productId, false));
    }

    @Transactional
    public long save(long productId, Long templateId, SaveTemplate input) {
        authorize(productId);
        requireProductLine(productId);
        require(input != null && input.sourceBomId() > 0 && StringUtils.hasText(input.templateName())
            && input.templateName().strip().length() <= 120 && input.enabled() != null, "请填写模板名称并选择来源 BOM");
        requireSourceProduct(productId, input.sourceBomId());
        BomConfirmationState.lock(jdbc, input.sourceBomId());
        var existing = templateId == null ? null : configured(productId).stream()
            .filter(template -> template.templateId() == templateId).findFirst()
            .orElseThrow(() -> invalid("模板不存在或不属于所选产品"));
        if (existing == null || existing.sourceBomId() != input.sourceBomId() || input.enabled()) {
            require(available(productId, false).stream().anyMatch(option -> option.bomId() == input.sourceBomId()),
                "请选择该产品可套用的通用 BOM 版本");
        }
        String name = input.templateName().strip();
        String operator = access.actor().username();
        try {
            if (existing == null) {
                return Objects.requireNonNull(jdbc.queryForObject("""
                    insert into plm_product_bom_template(product_id,source_bom_id,template_name,enabled,updated_by)
                    values (?,?,?,?,?) returning template_id
                    """, Long.class, productId, input.sourceBomId(), name, input.enabled(), operator));
            }
            int changed = jdbc.update("""
                update plm_product_bom_template
                   set source_bom_id=?,template_name=?,enabled=?,revision=revision+1,updated_at=now(),updated_by=?
                 where template_id=? and product_id=? and revision=?
                """, input.sourceBomId(), name, input.enabled(), operator, templateId, productId, input.revision());
            require(changed == 1, "模板配置已更新，请重新打开后保存");
            return templateId;
        } catch (DuplicateKeyException duplicate) {
            throw invalid("这个 BOM 版本已经配置为模板");
        }
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public ProductBom lockTemplate(long parentId, long templateId) {
        authorize(parentId);
        requireSourceProduct(parentId, templateId);
        BomConfirmationState.lock(jdbc, templateId);
        require(available(parentId, true).stream().anyMatch(option -> option.bomId() == templateId),
            "所选 BOM 模板已失效或有机型专用料，请重新选择产品通用 BOM");
        return boms.selectById(templateId);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public long apply(Product model, ProductBom source, List<ProductProductionColorDecision> colors) {
        require(Objects.equals(source.getProductId(), model.getParentProductId()), "BOM 模板不属于所选产品");
        long templateId = source.getProductBomId();
        boolean graph = BomStructureService.structured(source);
        var routes = matchingRoutes(templateId, colors);
        requireMaterials(templateId, routes.keySet(), graph);
        var sourceProcessIds = routes.values().stream().map(SourceRoute::processId).distinct().toList();
        sourceProcessIds.forEach(access::requireProcess);
        if (!graph) {
            var processIds = processInheritance.inheritProcesses(sourceProcessIds, model, access.actor().username());
            var routeColors = new LinkedHashMap<Long,List<ProductBomRouteColor>>();
            routes.forEach((routeId, route) -> routeColors.put(routeId, route.colors()));
            return inheritance.inheritProductTemplate(templateId, model.getProductId(), routeColors, processIds).getProductBomId();
        }
        var copied = new HashMap<Long, CopiedProcess>();
        var targetRoutes = new ArrayList<BomStructureService.TemplateRoute>();
        for (var entry : routes.entrySet()) {
            var route = entry.getValue();
            var process = copied.computeIfAbsent(route.processId(),
                id -> copyProcess(model, id, copied.size() + 1));
            targetRoutes.add(new BomStructureService.TemplateRoute(entry.getKey(),
                process.id(), process.code(), process.name(), process.nodes(), route.colors()));
        }
        return structure.copyProductTemplate(source, model, targetRoutes);
    }

    private void authorize(long productId) {
        access.requireEngineeringMaintenance();
        access.requirePermission("bom:write");
        access.requireProduct(productId);
    }

    private void requireProductLine(long productId) {
        require(Boolean.TRUE.equals(jdbc.queryForObject("""
            select exists(select 1 from plm_product where product_id=? and product_type='product_line' and deleted_flag=0)
            """, Boolean.class, productId)), "请选择产品系列");
    }

    private void requireSourceProduct(long productId, long sourceBomId) {
        require(Boolean.TRUE.equals(jdbc.queryForObject("""
            select exists(select 1 from plm_product_bom where product_bom_id=? and product_id=?)
            """, Boolean.class, sourceBomId, productId)), "请选择该产品可套用的通用 BOM 版本");
    }

    private List<ConfiguredTemplate> configured(long productId) {
        return jdbc.query("""
            select t.template_id,t.source_bom_id,t.template_name,b.bom_name,b.version_no,t.enabled,t.revision
              from plm_product_bom_template t join plm_product_bom b on b.product_bom_id=t.source_bom_id
             where t.product_id=? order by t.enabled desc,t.template_name,t.template_id
            """, (rs, row) -> new ConfiguredTemplate(rs.getLong(1), rs.getLong(2), rs.getString(3),
                rs.getString(4), rs.getString(5), rs.getBoolean(6), rs.getInt(7)), productId);
    }

    private List<Option> available(long productId, boolean forModel) {
        // A product template cannot assign another phone's explicitly scoped materials.
        return jdbc.query("""
            select b.product_bom_id, b.bom_name, b.version_no, coverage.colors, coverage.route_name, template.template_name
              from plm_product_bom b join plm_product p using (product_id)
              left join plm_product_bom_template template
                on template.product_id=b.product_id and template.source_bom_id=b.product_bom_id
              join lateral (
                select string_agg(distinct k.code_name, ' / ' order by k.code_name) as colors,
                       case when count(distinct r.process_id)=1 then min(r.route_name) end as route_name
                  from plm_product_bom_route r
                  join plm_process route on route.process_id=r.process_id and route.process_type='routing'
                  join plm_product_bom_route_color c using (product_bom_route_id)
                  join plm_code_item k on k.code_type='color' and k.status='enabled' and k.deleted_flag=0
                   and (c.code_item_id=k.code_item_id or (c.code_item_id is null and c.color_code=k.code_value))
                   and (c.color_code is null or c.color_code=k.code_value)
                  join plm_product_production_color_decision d on d.product_id=b.product_id
                   and d.selected_flag=1 and d.status='confirmed' and d.deleted_flag=0
                   and (d.code_item_id=k.code_item_id or (d.code_item_id is null and d.color_code=k.code_value))
                   and (d.color_code is null or d.color_code=k.code_value)
                 where r.product_bom_id=b.product_bom_id and r.status='active' and r.deleted_flag=0
                   and c.status='active' and c.deleted_flag=0 and route.deleted_flag=0 and route.status<>'archived'
                   and
            """ + ROUTE_HAS_MATERIALS + """
              ) coverage on coverage.colors is not null
             where b.product_id=? and p.product_type='product_line' and p.deleted_flag=0
               and b.deleted_flag=0 and b.bom_type<>'test'
               and (not ? or template.enabled or not exists (
                    select 1 from plm_product_bom_template configured where configured.product_id=b.product_id))
               and ((b.bom_scope='formal' and b.status='released')
                    or (b.source_type='mes_baseline' and b.status='frozen' and
                       (template.template_id is not null or b.product_bom_id in (
            """ + BomConfirmationState.ACTIVE_MES_BASELINES + """
                    ))))
               and not exists (select 1 from plm_bom_item_target t
                               join plm_product_bom_item i using (product_bom_item_id)
                               join plm_product_bom_route r on r.product_bom_route_id=t.product_bom_route_id
                                where t.product_bom_id=b.product_bom_id and t.article_codes is not null
                                  and i.deleted_flag=0 and r.status='active' and r.deleted_flag=0)
             order by b.updated_at desc, b.product_bom_id desc
            """, (rs, row) -> new Option(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5),
                rs.getString(6)), productId, forModel);
    }

    private Map<Long,SourceRoute> matchingRoutes(long templateId, List<ProductProductionColorDecision> decisions) {
        var byId = decisions.stream().filter(color -> color.getCodeItemId() != null)
            .collect(Collectors.toMap(ProductProductionColorDecision::getCodeItemId, color -> color));
        var byCode = decisions.stream().filter(color -> StringUtils.hasText(color.getColorCode()))
            .collect(Collectors.toMap(ProductProductionColorDecision::getColorCode, color -> color, (first, second) -> first));
        var sourceColors = jdbc.query("""
            select c.product_bom_route_color_id, r.product_bom_route_id, r.process_id, c.code_item_id, c.color_code
              from plm_product_bom_route r join plm_product_bom_route_color c using (product_bom_route_id)
              join plm_product_bom b on b.product_bom_id=r.product_bom_id
              join plm_process p on p.process_id=r.process_id and p.process_type='routing'
             where r.product_bom_id=? and r.status='active' and r.deleted_flag=0
               and c.status='active' and c.deleted_flag=0 and p.deleted_flag=0 and p.status<>'archived'
               and
            """ + ROUTE_HAS_MATERIALS + """
             order by r.product_bom_route_id, c.product_bom_route_color_id
            """, (rs, row) -> new SourceColor(rs.getLong(1), rs.getLong(2), rs.getLong(3),
                rs.getObject(4,Long.class), rs.getString(5)), templateId);
        var routes = new LinkedHashMap<Long,SourceRoute>();
        var assigned = new HashSet<Long>();
        for (var color : sourceColors) {
            var decision = color.codeId() != null ? byId.get(color.codeId()) : null;
            if (decision == null) decision = byCode.get(color.code());
            if (decision == null) continue;
            var current = confirmedColor(decision);
            if ((color.codeId() != null && !current.getCodeItemId().equals(color.codeId()))
                || (StringUtils.hasText(color.code()) && !current.getColorCode().equals(color.code()))) continue;
            require(assigned.add(current.getCodeItemId()), "模板颜色 " + current.getColorName() + " 有重复的路线关联，请先确认");
            var copy = new ProductBomRouteColor();
            copy.setProductBomRouteColorId(color.id());
            copy.setCodeItemId(current.getCodeItemId());
            copy.setColorCode(current.getColorCode());
            copy.setColorName(current.getColorName());
            routes.computeIfAbsent(color.routeId(), id -> new SourceRoute(color.processId(), new ArrayList<>())).colors().add(copy);
        }
        // Production recipes can be released per color. Copy only the scope of the selected recipe.
        require(!routes.isEmpty(), "模板没有匹配的投产颜色，请更换 BOM 模板");
        return routes;
    }

    private ProductBomRouteColor confirmedColor(ProductProductionColorDecision decision) {
        var candidates = jdbc.query("""
            select code_item_id, code_value, code_name
              from plm_code_item
             where code_type='color' and status='enabled' and deleted_flag=0
               and (code_item_id=? or code_value=?)
             for share
            """, (rs, row) -> {
                var color = new ProductBomRouteColor();
                color.setCodeItemId(rs.getLong(1));
                color.setColorCode(rs.getString(2));
                color.setColorName(rs.getString(3));
                return color;
            }, decision.getCodeItemId(), decision.getColorCode());
        require(candidates.size() == 1, "已确认投产颜色的编码无效，请先核对颜色");
        var color = candidates.get(0);
        require((decision.getCodeItemId() == null || decision.getCodeItemId().equals(color.getCodeItemId()))
            && (!StringUtils.hasText(decision.getColorCode()) || decision.getColorCode().equals(color.getColorCode())),
            "已确认投产颜色的编码无效，请先核对颜色");
        return color;
    }

    private void requireMaterials(long templateId, Set<Long> routes, boolean graph) {
        var items = jdbc.queryForList("""
            select distinct r.product_bom_route_id, i.inventory_id, i.item_code
              from plm_product_bom_route r
              join plm_product_bom_item i on i.product_bom_id=r.product_bom_id and i.deleted_flag=0
             where r.product_bom_id=? and r.status='active' and r.deleted_flag=0
            """ + (graph ? """
               and exists (select 1 from plm_bom_item_target t
                            where t.product_bom_item_id=i.product_bom_item_id
                              and t.product_bom_route_id=r.product_bom_route_id)
            """ : " and i.product_bom_route_id=r.product_bom_route_id"), templateId);
        var covered = new LinkedHashSet<Long>();
        for (var item : items) {
            long routeId = ((Number) item.get("product_bom_route_id")).longValue();
            if (!routes.contains(routeId)) continue;
            covered.add(routeId);
            var inventoryId = (Number) item.get("inventory_id");
            MasterDataAdoption.requireInventory(jdbc, inventoryId == null ? null : inventoryId.longValue(),
                (String) item.get("item_code"), null, null);
        }
        require(covered.containsAll(routes), "模板工艺路线缺少通用用料");
    }

    @SuppressWarnings("unchecked")
    private CopiedProcess copyProcess(Product model, long sourceId, int sequence) {
        var source = processes.getById(sourceId);
        var sourceOperations = source.getOperations();
        require(source.getGraph() != null && sourceOperations.stream().allMatch(operation -> operation.getNodeCode() != null),
            "模板的工艺路线缺少节点关系");
        var nodeCodes = sourceOperations.stream().collect(Collectors.toMap(ProcessOperationVO::getProcessId, ProcessOperationVO::getNodeCode));
        var graphEdges = (List<Map<String, Object>>) source.getGraph().get("edges");
        var dto = new ProcessRouteSaveDTO();
        dto.setProcessName(source.getProcessName());
        dto.setVersionNo(VERSION + "-T" + sequence);
        dto.setApplicableModel(model.getModel());
        dto.setLinkedBomVersionNo(VERSION);
        dto.setSourceProcessId(sourceId);
        dto.setSourceRouteCode(source.getSourceRouteCode());
        dto.setRemark(source.getRemark());
        dto.setOperations(sourceOperations.stream().map(this::operation).toList());
        dto.setEdges(graphEdges.stream().map(edge -> new ProcessRouteSaveDTO.Edge(
            nodeCodes.get(((Number) edge.get("fromNodeId")).longValue()),
            nodeCodes.get(((Number) edge.get("toNodeId")).longValue()),
            (Integer) edge.get("edgeNo"), (String) edge.get("relationType"), (String) edge.get("label"),
            edge.get("condition") == null ? null : json.valueToTree(edge.get("condition"))
        )).toList());
        var target = processes.create(model.getProductId(), dto, null);
        var targetIds = target.getOperations().stream()
            .collect(Collectors.toMap(ProcessOperationVO::getSequenceNo, ProcessOperationVO::getProcessId));
        var nodes = sourceOperations.stream().collect(Collectors.toMap(
            ProcessOperationVO::getProcessId, operation -> Objects.requireNonNull(targetIds.get(operation.getSequenceNo()))));
        return new CopiedProcess(target.getProcessId(), target.getProcessCode(), target.getProcessName(), nodes);
    }

    private ProcessOperationDTO operation(ProcessOperationVO source) {
        var dto = new ProcessOperationDTO();
        dto.setNodeCode(source.getNodeCode());
        dto.setLocalNodeCode(source.getLocalNodeCode());
        dto.setSequenceNo(source.getSequenceNo());
        dto.setPositionX(source.getPositionX());
        dto.setPositionY(source.getPositionY());
        dto.setOperationMasterProcessId(source.getOperationMasterProcessId());
        dto.setOperationCode(source.getOperationCode());
        dto.setProcessName(source.getProcessName());
        dto.setStandardTimeMins(source.getStandardTimeMins());
        dto.setQualityRequirement(source.getQualityRequirement());
        dto.setRemark(source.getRemark());
        if (source.getProcessParamJson() != null) {
            try {
                var config = json.readTree(source.getProcessParamJson());
                require(config instanceof ObjectNode, "模板节点配置须为 JSON 对象");
                ((ObjectNode) config).remove(OPERATION_IDENTITY_FIELDS);
                dto.setProcessParamJson(config.toString());
            } catch (com.fasterxml.jackson.core.JsonProcessingException invalid) {
                throw invalid("模板节点配置 JSON 无效");
            }
        }
        return dto;
    }
}
