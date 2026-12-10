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
    private static final String ITEM_ON_ROUTE = """
        case when b.source_type in ('mes_baseline','mes_derivative','mes_candidate','engineering_graph')
             then exists (select 1 from plm_bom_item_target t where t.product_bom_item_id=i.product_bom_item_id
                           and t.product_bom_route_id=r.product_bom_route_id)
             else i.product_bom_route_id=r.product_bom_route_id end
        """;
    private static final String ROUTE_HAS_MATERIALS = """
        exists (select 1 from plm_product_bom_item i
                 where i.product_bom_id=b.product_bom_id and i.deleted_flag=0 and
        """ + ITEM_ON_ROUTE + ")";
    private final JdbcTemplate jdbc;
    private final ProductBomRepository boms;
    private final ProcessRouteService processes;
    private final ProcessRouteInheritanceService processInheritance;
    private final BomInheritanceService inheritance;
    private final BomStructureService structure;
    private final PilotAccessService access;
    private final ObjectMapper json;

    public record Option(long bomId, String name, String versionNo, String colors, String routeName, String templateName, Long processId, String routeCode, boolean defaultForRoute, boolean defaultForProduct, boolean engineering) {
        public Option(long bomId,String name,String versionNo,String colors,String routeName,String templateName,Long processId,String routeCode,boolean defaultForRoute,boolean defaultForProduct) {
            this(bomId,name,versionNo,colors,routeName,templateName,processId,routeCode,defaultForRoute,defaultForProduct,false);
        }
    }
    public record ProductTemplate(long productId, String productName, String productCode, Long defaultBomId) {}
    public record DefaultSelection(@Positive long sourceBomId, @Positive long processId) {}
    public record Material(long itemId, long routeId, String routeName, String nodeName, String code, String name, String quantity, String unit, Long inventoryId, Long nodeId, String unitRaw, String unitCn, String unitEs,String specification,java.math.BigDecimal lossRate,String remark) {}
    public record Preview(String outputQuantity,List<Material> items) {}
    public record ConfiguredTemplate(long templateId, long sourceBomId, String templateName,
                                     String bomName, String versionNo, boolean enabled, int revision) {}
    public record Configuration(List<ConfiguredTemplate> templates, List<Option> sources, List<Draft> drafts,List<RecipeColor> recipeColors) {}
    public record RecipeColor(long bomId,long processId,long routeId,long colorId,String colorName) {}
    public record Draft(long bomId, long processId, long colorId, String name, String color, int revision) {}
    public record SaveTemplate(@Positive long sourceBomId, @NotBlank @Size(max = 120) String templateName,
                               @NotNull Boolean enabled, @Positive Integer revision) {}
    private record SourceColor(long id, long routeId, long processId, Long codeId, String code) {}
    private record SourceRoute(long processId, List<ProductBomRouteColor> colors) {}
    private record CopiedProcess(long id, String code, String name, Map<Long, Long> nodes) {}

    @Transactional(readOnly = true)
    public List<Option> options(long productId, boolean byRoute) {
        authorize(productId);
        return available(productId, true, byRoute);
    }

    @Transactional(readOnly = true)
    public Configuration configuration(long productId) {
        authorize(productId);
        requireProductLine(productId);
        return new Configuration(configured(productId), available(productId, false, true), jdbc.query("""
            select e.bom_id,e.process_id,e.color_id,b.bom_name,k.code_name,e.revision
              from plm_engineering_bom_template e join plm_product_bom b on b.product_bom_id=e.bom_id
              join plm_code_item k on k.code_item_id=e.color_id
             where e.product_id=? and e.state='draft' and b.deleted_flag=0 order by e.bom_id desc
            """, (rs,i)->new Draft(rs.getLong(1),rs.getLong(2),rs.getLong(3),rs.getString(4),rs.getString(5),rs.getInt(6)),productId), jdbc.query("""
            select distinct b.product_bom_id,r.process_id,r.product_bom_route_id,r.code_item_id,r.code_name
            from plm_product_bom b cross join lateral (select r.process_id,r.product_bom_route_id,k.code_item_id,k.code_name
            """+ELIGIBLE_ROUTES+"""
            ) r
            where b.product_id=? and b.deleted_flag=0 and b.status in ('frozen','released')
            order by b.product_bom_id,r.process_id,r.product_bom_route_id,r.code_item_id
            """,(rs,i)->new RecipeColor(rs.getLong(1),rs.getLong(2),rs.getLong(3),rs.getLong(4),rs.getString(5)),productId));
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
            require(available(productId, false, true).stream().anyMatch(option -> option.bomId() == input.sourceBomId()),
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
    public ProductBom lockTemplate(long parentId, long templateId, Long processId) {
        authorize(parentId);
        requireSourceProduct(parentId, templateId);
        BomConfirmationState.lock(jdbc, templateId);
        require(available(parentId, true, processId!=null).stream().anyMatch(option -> option.bomId() == templateId && (processId==null || Objects.equals(option.processId(),processId))),
            "所选 BOM 模板已失效或有机型专用料，请重新选择产品通用 BOM");
        return boms.selectById(templateId);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public long apply(Product model, ProductBom source, List<ProductProductionColorDecision> colors, Long processId) {
        require(Objects.equals(source.getProductId(), model.getParentProductId()), "BOM 模板不属于所选产品");
        long templateId = source.getProductBomId();
        boolean graph = BomStructureService.structured(source);
        var engineering = engineeringColors(templateId);
        var routes = matchingRoutes(templateId, engineering.isEmpty() ? colors : engineering, processId);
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

    public boolean engineerConfirmed(long bomId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("select exists(select 1 from plm_engineering_bom_template where bom_id=? and state='confirmed')", Boolean.class,bomId));
    }

    private List<ProductProductionColorDecision> engineeringColors(long bomId) {
        // Only the route color is inherited by the BOM draft. This value is never inserted as a production decision.
        return jdbc.query("""
            select k.code_item_id,k.code_value,k.code_name from plm_engineering_bom_template e
              join plm_code_item k on k.code_item_id=e.color_id and k.code_type='color' and k.status='enabled' and k.deleted_flag=0
             where e.bom_id=? and e.state='confirmed'
            """,(rs,i)->{
                var choice=new ProductProductionColorDecision();
                choice.setCodeItemId(rs.getLong(1)); choice.setColorCode(rs.getString(2)); choice.setColorName(rs.getString(3));
                return choice;
            },bomId);
    }

    void authorize(long productId) {
        access.requireEngineeringMaintenance();
        access.requirePermission("bom:write");
        access.requireProduct(productId);
    }

    void requireProductLine(long productId) {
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

    private static final String ELIGIBLE_ROUTES = """
                  from plm_product_bom_route r
                  join plm_process route on route.process_id=r.process_id and route.process_type='routing'
                  join plm_product_bom_route_color c using (product_bom_route_id)
                  join plm_code_item k on k.code_type='color' and k.status='enabled' and k.deleted_flag=0
                   and (c.code_item_id=k.code_item_id or (c.code_item_id is null and c.color_code=k.code_value))
                   and (c.color_code is null or c.color_code=k.code_value)
                  left join plm_product_production_color_decision d on d.product_id=b.product_id
                   and d.selected_flag=1 and d.status='confirmed' and d.deleted_flag=0
                   and (d.code_item_id=k.code_item_id or (d.code_item_id is null and d.color_code=k.code_value))
                   and (d.color_code is null or d.color_code=k.code_value)
                 where (d.product_id is not null or exists(select 1 from plm_engineering_bom_template et
                           where et.bom_id=b.product_bom_id and et.state='confirmed' and et.process_id=r.process_id and et.color_id=k.code_item_id))
                   and r.product_bom_id=b.product_bom_id and r.status='active' and r.deleted_flag=0
                   and c.status='active' and c.deleted_flag=0 and route.deleted_flag=0 and route.status<>'archived'
                   and
            """ + ROUTE_HAS_MATERIALS + "\n";

    // Same-product recipes share a template only when they refer to the same process. MES supplies the preferred route.
    private static String sourceQuery(String scope, boolean byRoute) {
        // The original API returns the combined colors of the whole BOM and omits a route when several apply.
        String groups = byRoute
            ? "group by r.process_id having count(distinct c.product_bom_route_color_id)=count(distinct k.code_item_id)"
            : "having count(*)>0";
        return """
            with sources as (
              select b.product_id,b.product_bom_id,b.bom_name,b.version_no,b.bom_code,b.source_type,b.updated_at,template.template_name,
                     (eng.bom_id is not null) as engineering,coverage.*,coalesce(pin.source_bom_id=b.product_bom_id,false) as pinned,
                     exists(select 1 from plm_master_data_source m join plm_process original on original.process_id=m.object_id
                          and original.product_id=b.product_id where m.source_system='mes' and m.source_kind='product_route_binding'
                          and m.object_type='process' and (m.object_id=coverage.process_id or m.source_code=coverage.route_code)
                          and m.source_status='enabled' and m.source_data->>'is_default'='true') as mes_default,
                     coalesce(template.enabled,eng.bom_id is not null or not exists(select 1 from plm_product_bom_template x where x.product_id=b.product_id)) as usable,
                     exists(select 1 from plm_product_bom_route_formal_selection f where f.product_bom_id=b.product_bom_id
                          and f.product_bom_route_id=any(coverage.route_ids) and f.status='active' and f.deleted_flag=0) as confirmed,
                     exists(select 1 from plm_product_bom n join plm_product_bom_route_formal_selection f on f.product_bom_id=n.product_bom_id
                          join plm_product_bom_route newer on newer.product_bom_route_id=f.product_bom_route_id
                          where n.product_id=b.product_id and n.product_bom_id<>b.product_bom_id and n.deleted_flag=0
                            and n.status='released' and coalesce(n.source_product_bom_id,n.product_bom_id)=coalesce(b.source_product_bom_id,b.product_bom_id)
                            and (f.process_id=coverage.process_id or newer.route_code=coverage.route_code)
                            and newer.deleted_flag=0 and newer.status='active' and f.status='active' and f.deleted_flag=0) as superseded
                from plm_product_bom b join plm_product p using(product_id)
                left join plm_engineering_bom_template eng on eng.bom_id=b.product_bom_id
                left join plm_product_bom_template template on template.product_id=b.product_id and template.source_bom_id=b.product_bom_id
                join lateral (
                  select case when count(distinct r.process_id)=1 then min(r.process_id) end as process_id,
                         case when count(distinct r.process_id)=1 then min(r.route_code) end as route_code,
                         case when count(distinct r.process_id)=1 then min(r.route_name) end as route_name,
                         max(r.binding_priority) as binding_priority,array_agg(distinct r.product_bom_route_id) as route_ids,
                         min(k.code_value) as first_color,string_agg(distinct k.code_name,' / ' order by k.code_name) as colors
            """ + ELIGIBLE_ROUTES + groups + """

                     and bool_and(not exists(select 1 from plm_product_bom_item i
                         where i.product_bom_id=b.product_bom_id and i.deleted_flag=0 and
            """ + ITEM_ON_ROUTE + """
                           and (select case when count(*)=0 then i.inventory_id is not null
                                  else count(*)<>1 or not bool_and(inv.deleted_flag=0 and inv.lifecycle_status='active') end
                                  from plm_inventory inv where (i.inventory_id is not null and inv.inventory_id=i.inventory_id)
                                     or (i.inventory_id is null and inv.inventory_code=nullif(trim(i.item_code),''))))
                     )
                ) coverage on true
                left join plm_product_bom_template_default pin on pin.product_id=b.product_id and pin.process_id=coverage.process_id
               where (%s) and p.product_type='product_line' and p.deleted_flag=0 and b.deleted_flag=0 and b.bom_type<>'test'
                 and ((eng.state='confirmed' and b.status='frozen') or (eng.bom_id is null and b.bom_scope='formal' and b.status='released') or (b.source_type='mes_baseline' and b.status='frozen'
                      and (template.template_id is not null or pin.source_bom_id=b.product_bom_id or b.product_bom_id in (
            """.formatted(scope) + BomConfirmationState.ACTIVE_MES_BASELINES + """
                      ))))
                 and not exists(select 1 from plm_bom_item_target t join plm_product_bom_item i using(product_bom_item_id)
                       join plm_product_bom_route r on r.product_bom_route_id=t.product_bom_route_id
                      where t.product_bom_id=b.product_bom_id and t.article_codes is not null and i.deleted_flag=0
                        and r.status='active' and r.deleted_flag=0
            """ + (byRoute ? " and r.process_id=coverage.process_id" : "") + """
                    )
            ), by_route as (
              select sources.*,usable and (pinned or not superseded) and row_number() over(partition by product_id,process_id
                order by usable desc,pinned desc,superseded,engineering,confirmed desc,(source_type='mes_baseline') desc,
                         binding_priority desc nulls last,first_color,bom_code,product_bom_id)=1 as route_default
                from sources
            ), ranked as (
              select by_route.*, route_default and row_number() over(partition by product_id
                order by route_default desc,engineering,mes_default desc,confirmed desc,(source_type='mes_baseline') desc,
                         binding_priority desc nulls last,route_code,process_id,product_bom_id)=1 as chosen from by_route)
            """;
    }

    private List<Option> available(long productId, boolean forModel, boolean byRoute) {
        String order = byRoute ? "chosen desc,mes_default desc,route_code,process_id,route_default desc,first_color,bom_code"
            : "updated_at desc,product_bom_id desc";
        return jdbc.query(sourceQuery("p.product_id=?",byRoute) + """
            select product_bom_id,bom_name,version_no,colors,route_name,template_name,process_id,route_code,route_default,chosen,engineering
              from ranked where not ? or usable order by
            """ + order, (rs,row)->new Option(rs.getLong(1),rs.getString(2),rs.getString(3),rs.getString(4),rs.getString(5),
                rs.getString(6),rs.getObject(7,Long.class),rs.getString(8),rs.getBoolean(9),rs.getBoolean(10),rs.getBoolean(11)),productId,forModel);
    }

    @Transactional(readOnly=true)
    public List<ProductTemplate> directory() {
        access.requireEngineeringMaintenance();
        access.requirePermission("bom:write");
        String scope=access.visibleSqlClause("product","p.product_id");
        return jdbc.query(sourceQuery(scope,true) + """
            select p.product_id,p.product_name,p.product_code,r.product_bom_id
              from plm_product p left join ranked r on r.product_id=p.product_id and r.chosen
             where p.product_type='product_line' and p.deleted_flag=0 and (%s)
             order by r.product_bom_id is null,p.product_name,p.product_id
            """.formatted(scope),(rs,row)->new ProductTemplate(rs.getLong(1),rs.getString(2),
                rs.getString(3),rs.getObject(4,Long.class)));
    }

    @Transactional
    public void setDefault(long productId,long sourceBomId,long processId) {
        authorize(productId);
        requireSourceProduct(productId,sourceBomId);
        BomConfirmationState.lock(jdbc,sourceBomId);
        require(available(productId,true,true).stream().anyMatch(option->option.bomId()==sourceBomId && Objects.equals(option.processId(),processId)),
            "请选择该产品可套用的通用 BOM 版本");
        jdbc.update("""
            insert into plm_product_bom_template_default(product_id,process_id,source_bom_id,updated_by) values(?,?,?,?)
            on conflict(product_id,process_id) do update set source_bom_id=excluded.source_bom_id,
               updated_by=excluded.updated_by,updated_at=now()
            """,productId,processId,sourceBomId,access.actor().username());
    }

    @Transactional(readOnly=true)
    public Preview preview(long productId,long sourceBomId,long processId) {
        authorize(productId);
        require(available(productId,false,true).stream().anyMatch(option->option.bomId()==sourceBomId && Objects.equals(option.processId(),processId)),
            "请选择该产品可套用的通用 BOM 版本");
        String output=jdbc.queryForObject("select quantity::text from plm_product_bom where product_bom_id=?",
            String.class,sourceBomId);
        var items=jdbc.query("""
            select i.product_bom_item_id,r.product_bom_route_id,r.route_name,n.process_name,i.item_code,i.item_name,
                   i.quantity::text,coalesce(nullif(i.uom_code,''),i.unit),i.inventory_id,t.process_id,i.unit_raw,i.unit_cn,i.unit_es,i.specification,i.loss_rate,i.remark
              from plm_product_bom b
              join lateral (select distinct r.product_bom_route_id,r.route_name
            """ + ELIGIBLE_ROUTES + """
                and r.process_id=?
              ) r on true
              join plm_product_bom_item i on i.product_bom_id=b.product_bom_id and i.deleted_flag=0
              left join plm_bom_item_target t on t.product_bom_item_id=i.product_bom_item_id
                         and t.product_bom_route_id=r.product_bom_route_id and t.article_codes is null
              left join plm_process n on n.process_id=t.process_id
             where b.product_bom_id=? and
            """ + ITEM_ON_ROUTE + """
             order by r.product_bom_route_id,i.line_no,i.product_bom_item_id
            """,(rs,row)->new Material(rs.getLong(1),rs.getLong(2),rs.getString(3),rs.getString(4),rs.getString(5),
                rs.getString(6),rs.getString(7),rs.getString(8),rs.getObject(9,Long.class),rs.getObject(10,Long.class),
                rs.getString(11),rs.getString(12),rs.getString(13),rs.getString(14),rs.getBigDecimal(15),rs.getString(16)),processId,sourceBomId);
        return new Preview(output,items);
    }

    private Map<Long,SourceRoute> matchingRoutes(long templateId, List<ProductProductionColorDecision> decisions, Long processId) {
        var byId = decisions.stream().filter(color -> color.getCodeItemId() != null)
            .collect(Collectors.toMap(ProductProductionColorDecision::getCodeItemId, color -> color));
        var byCode = decisions.stream().filter(color -> StringUtils.hasText(color.getColorCode()))
            .collect(Collectors.toMap(ProductProductionColorDecision::getColorCode, color -> color, (first, second) -> first));
        var sourceColors = jdbc.query("""
            select c.product_bom_route_color_id, r.product_bom_route_id, r.process_id, c.code_item_id, c.color_code
              from plm_product_bom_route r join plm_product_bom_route_color c using (product_bom_route_id)
              join plm_product_bom b on b.product_bom_id=r.product_bom_id
              join plm_process p on p.process_id=r.process_id and p.process_type='routing'
             where r.product_bom_id=? and (?::bigint is null or r.process_id=?) and r.status='active' and r.deleted_flag=0
               and c.status='active' and c.deleted_flag=0 and p.deleted_flag=0 and p.status<>'archived'
               and
            """ + ROUTE_HAS_MATERIALS + """
             order by r.product_bom_route_id, c.product_bom_route_color_id
            """, (rs, row) -> new SourceColor(rs.getLong(1), rs.getLong(2), rs.getLong(3),
                rs.getObject(4,Long.class), rs.getString(5)), templateId,processId,processId);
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

    private CopiedProcess copyProcess(Product model, long sourceId, int sequence) {
        var source = processes.getById(sourceId);
        var sourceOperations = source.getOperations();
        require(source.getGraph()!=null && sourceOperations.stream().allMatch(operation -> operation.getNodeCode()!=null),"模板的工艺路线缺少节点关系");
        var dto=com.yuewei.plm.module.process.service.RouteTemplateSnapshot.copy(source,json);
        dto.setVersionNo(VERSION + "-T" + sequence);
        dto.setApplicableModel(model.getModel());
        dto.setLinkedBomVersionNo(VERSION);
        dto.setSourceProcessId(sourceId);
        dto.setSourceRouteCode(source.getSourceRouteCode());
        dto.setRemark(source.getRemark());
        var target = processes.create(model.getProductId(), dto, null);
        var targetIds = target.getOperations().stream()
            .collect(Collectors.toMap(ProcessOperationVO::getSequenceNo, ProcessOperationVO::getProcessId));
        var nodes = sourceOperations.stream().collect(Collectors.toMap(
            ProcessOperationVO::getProcessId, operation -> Objects.requireNonNull(targetIds.get(operation.getSequenceNo()))));
        return new CopiedProcess(target.getProcessId(), target.getProcessCode(), target.getProcessName(), nodes);
    }

}
