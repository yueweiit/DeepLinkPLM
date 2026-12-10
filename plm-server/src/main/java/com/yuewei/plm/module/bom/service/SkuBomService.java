package com.yuewei.plm.module.bom.service;

import static com.yuewei.plm.module.masterdata.MasterDataSnapshot.require;

import com.yuewei.plm.common.constant.ErrorCodeConstants;
import com.yuewei.plm.common.exception.BusinessException;
import com.yuewei.plm.module.bom.repository.ProductBomRepository;
import com.yuewei.plm.module.bom.service.impl.JdbcBomMaterialLookup;
import com.yuewei.plm.module.masterdata.MasterDataCatalogService;
import com.yuewei.plm.module.masterdata.MasterDataCatalogService.EditScope;
import com.yuewei.plm.module.masterdata.MasterDataImportService;
import com.yuewei.plm.module.operationlog.service.OperationLogCreateCommand;
import com.yuewei.plm.module.operationlog.service.OperationLogService;
import com.yuewei.plm.module.pilot.PilotAccessService;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

import lombok.RequiredArgsConstructor;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class SkuBomService {
    public static final String TYPE = "sku_recipe";
    private final JdbcTemplate jdbc;
    private final MasterDataCatalogService catalog;
    private final BomStructureService structure;
    private final ProductBomRepository boms;
    private final PilotAccessService access;
    private final OperationLogService audit;

    public record Line(
            Long itemId,
            Long inventoryId,
            @Positive long nodeId,
            @NotNull @Positive @Digits(integer = 16, fraction = 8) BigDecimal quantity) {}

    public record Save(
            @Positive long bomId,
            @Positive long routeId,
            @NotBlank String revision,
            @NotNull UUID requestId,
            @NotEmpty List<@Valid @NotNull Line> items) {}

    public record Receipt(long bomId, long routeId) {}

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Map<String, Object> open(String source, long bom, long route) {
        var scope = resolve(source, bom, route, true);
        return Map.of("recipe", catalog.recipeMaterials(scope), "revision", revision(scope));
    }

    @Transactional
    public Receipt save(String source, Save input) {
        lockSku(source, input.bomId(), input.routeId());
        var scope = resolve(source, input.bomId(), input.routeId(), false);
        var recipe = scope.recipe();
        String code = (String) recipe.get("routeCode");
        var retried =
                jdbc.query(
                        """
                        select bom_id,route_id from plm_sku_bom_revision where request_id=? and
                        (organization_id,source_id,product_id,article,route_code)=(?,?,?,?,?)
                        """,
                        (rs, n) -> new Receipt(rs.getLong(1), rs.getLong(2)),
                        input.requestId(),
                        scope.org(),
                        source,
                        scope.productId(),
                        scope.article(),
                        code);
        if (!retried.isEmpty()) return retried.get(0);
        boolean editing = "draft".equals(recipe.get("skuState"));
        if (!revision(scope).equals(input.revision())
                || !editing
                        && jdbc.queryForObject(
                                """
select exists(select from plm_sku_bom_revision where
(organization_id,source_id,product_id,article,route_code)=(?,?,?,?,?)
     and (state='draft' or state='confirmed' and bom_id<>?))
""",
                                Boolean.class,
                                scope.org(),
                                source,
                                scope.productId(),
                                scope.article(),
                                code,
                                input.bomId())) throw conflict();
        if (input.items().stream().anyMatch(line -> line.itemId() == null))
            access.requirePermission("inventory:view");
        var target = editing ? new Receipt(input.bomId(), input.routeId()) : create(scope, input);
        saveLines(scope, target, input, editing);
        if (editing)
            jdbc.update(
                    "update plm_sku_bom_revision set revision=revision+1,request_id=? where"
                        + " bom_id=?",
                    input.requestId(),
                    target.bomId());
        log("SKU_BOM_SAVE", target.bomId(), input.routeId());
        return target;
    }

    @Transactional
    public void confirm(String source, long bom, long route, String expectedRevision) {
        access.requireEngineeringMaintenance();
        access.requirePermission("bom:publish");
        lockSku(source, bom, route);
        var scope = catalog.editScope(source, bom, route, false);
        require("draft".equals(scope.recipe().get("skuState")), "请选择此型号和颜色的草稿");
        access.requireProduct(scope.productId());
        var preview = catalog.confirmationScope(source, bom, route);
        if (!expectedRevision.equals(preview.get("revision"))) throw conflict();
        BomStructureService.requireOutput(boms.selectById(bom));
        require(
                jdbc.queryForObject(
                        """
select exists(select from plm_product_bom_route r join plm_process p on p.process_id=r.process_id
    where r.product_bom_route_id=? and r.product_bom_id=? and r.deleted_flag=0 and r.status='active'
      and p.deleted_flag=0 and coalesce(p.status,'') not in ('archived','disabled','inactive'))
""",
                        Boolean.class,
                        route,
                        bom),
                "请选择有效的工艺路线");
        require(
                jdbc.queryForObject(
                        """
select exists(select from plm_product_bom_item i join plm_bom_item_target t using(product_bom_item_id)
  where t.product_bom_route_id=? and i.deleted_flag=0)
  and not exists(select from plm_product_bom_item i left join plm_process n on n.process_id=
      (select t.process_id from plm_bom_item_target t where t.product_bom_item_id=i.product_bom_item_id and t.product_bom_route_id=?)
    where i.product_bom_id=? and i.deleted_flag=0 and
        (i.quantity<=0 or i.quantity is null or nullif(trim(i.uom_code),'') is null or n.deleted_flag is distinct from 0))
""",
                        Boolean.class,
                        route,
                        route,
                        bom),
                "请补齐有效工序、用量和单位");
        jdbc.update(
                """
                update plm_sku_bom_revision set state='history' where state='confirmed' and
                (organization_id,source_id,product_id,article,route_code)=(?,?,?,?,?)
                """,
                scope.org(),
                source,
                scope.productId(),
                scope.article(),
                scope.recipe().get("routeCode"));
        jdbc.update(
                "update plm_sku_bom_revision set state='confirmed',revision=revision+1 where"
                    + " bom_id=?",
                bom);
        String actor = access.actor().username();
        jdbc.update(
                """
update plm_product_bom set status='released',bom_scope='formal',confirmed_at=now(),confirmed_by=?,
  released_at=now(),released_by=?,updated_at=now(),updated_by=? where product_bom_id=?
""",
                actor,
                actor,
                actor,
                bom);
        log("SKU_BOM_CONFIRM", bom, route);
    }

    private void lockSku(String source, long bom, long route) {
        var scope = catalog.editScope(source, bom, route, false);
        jdbc.execute(
                "select pg_advisory_xact_lock_shared("
                        + MasterDataImportService.SOURCE_IMPORT_LOCK
                        + ")");
        jdbc.queryForList(
                "select product_id from plm_product where product_id=? for update",
                scope.productId());
        BomConfirmationState.lock(jdbc, bom);
    }

    private EditScope resolve(String source, long bom, long route, boolean resume) {
        access.requireEngineeringMaintenance();
        access.requirePermission("bom:write");
        access.requirePermission("project:view");
        var scope = catalog.editScope(source, bom, route, resume);
        access.requireProduct(scope.productId());
        long owner = (Long) scope.recipe().get("projectId");
        require(
                Boolean.TRUE.equals(
                        jdbc.queryForObject(
                                """
select exists(select from plm_product where product_id=? and product_type='model_variant'
      and deleted_flag=0 and (product_id=? or parent_product_id=?))
""",
                                Boolean.class,
                                scope.productId(),
                                owner,
                                owner)),
                "当前品目与所属型号或产品线的关系待核对");
        return scope;
    }

    private String revision(EditScope scope) {
        var recipe = scope.recipe();
        return "draft".equals(recipe.get("skuState"))
                ? String.valueOf(recipe.get("revision"))
                : structure.fingerprint((Long) recipe.get("bomId"));
    }

    private Receipt create(EditScope scope, Save input) {
        String routeCode = (String) scope.recipe().get("routeCode");
        var number =
                jdbc.queryForObject(
                        """
                        select count(*)+1 from plm_sku_bom_revision where
                             (organization_id,source_id,product_id,article,route_code)=(?,?,?,?,?)
                        """,
                        Long.class,
                        scope.org(),
                        scope.sourceId(),
                        scope.productId(),
                        scope.article(),
                        routeCode);
        var header =
                structure.draftFields(
                        boms.selectById(input.bomId()), scope.productId(), "V" + number);
        header.put("bom_type", TYPE);
        header.put("source_type", "engineering_graph");
        header.put("output_inventory_code", scope.article());
        header.put(
                "output_inventory_name",
                StringUtils.hasText(scope.articleName())
                        ? scope.articleName()
                        : jdbc.queryForObject(
                                "select product_name from plm_product where product_id=?",
                                String.class,
                                scope.productId()));
        header.put("source_baseline_bom_id", null);
        header.put("calculated_at", null);
        header.put("test_total_cost", null);
        long bom = structure.cloneRow("plm_product_bom", "product_bom_id", input.bomId(), header);
        long route =
                structure.cloneRow(
                        "plm_product_bom_route",
                        "product_bom_route_id",
                        input.routeId(),
                        Map.of(
                                "product_bom_id",
                                bom,
                                "product_id",
                                scope.productId(),
                                "source_product_bom_route_id",
                                input.routeId(),
                                "shared_bom_group_code",
                                "BOM-" + bom,
                                "variant_source_type",
                                "copied"));
        jdbc.update(
                "update plm_product_bom_route set"
                    + " article_codes=array[?]::text[],binding_condition=null,source_binding_id=null"
                    + " where product_bom_route_id=?",
                scope.article(),
                route);
        jdbc.update(
                """
insert into plm_sku_bom_revision(bom_id,route_id,product_id,organization_id,source_id,article,route_code,
    base_bom_id,base_route_id,state,request_id) values(?,?,?,?,?,?,?,?,?,'draft',?)
""",
                bom,
                route,
                scope.productId(),
                scope.org(),
                scope.sourceId(),
                scope.article(),
                routeCode,
                input.bomId(),
                input.routeId(),
                input.requestId());
        return new Receipt(bom, route);
    }

    private void saveLines(EditScope scope, Receipt target, Save input, boolean editing) {
        long process = (Long) scope.recipe().get("processId");
        var nodes =
                new HashSet<>(
                        jdbc.queryForList(
                                "select process_id from plm_process where parent_process_id=? and"
                                    + " deleted_flag=0",
                                Long.class,
                                process));
        var originals =
                new HashSet<>(
                        jdbc.queryForList(
                                """
select i.product_bom_item_id from plm_bom_item_target t join plm_product_bom_item i using(product_bom_item_id)
where t.product_bom_route_id=? and i.deleted_flag=0 and (t.article_codes is null or ?=any(t.article_codes))
""",
                                Long.class,
                                input.routeId(),
                                scope.article()));
        String actor = access.actor().username();
        // Release old line numbers inside the transaction; retained draft rows keep their
        // identities.
        if (editing)
            jdbc.update(
                    "update plm_product_bom_item set deleted_flag=1,updated_at=now(),updated_by=?"
                        + " where product_bom_id=? and deleted_flag=0",
                    actor,
                    target.bomId());
        int order = 0;
        String version =
                jdbc.queryForObject(
                        "select version_no from plm_product_bom where product_bom_id=?",
                        String.class,
                        target.bomId());
        for (var line : input.items()) {
            order++;
            require(nodes.contains(line.nodeId()), "请选择当前路线的投料工序");
            long id;
            if (line.itemId() != null) {
                require(originals.remove(line.itemId()), "物料行已变化，请重新打开");
                id =
                        editing
                                ? line.itemId()
                                : structure.cloneRow(
                                        "plm_product_bom_item",
                                        "product_bom_item_id",
                                        line.itemId(),
                                        Map.of(
                                                "product_bom_id",
                                                target.bomId(),
                                                "product_bom_route_id",
                                                target.routeId(),
                                                "product_id",
                                                scope.productId(),
                                                "line_no",
                                                order,
                                                "version_no",
                                                version,
                                                "shared_bom_group_code",
                                                "BOM-" + target.bomId(),
                                                "status",
                                                "draft"));
                jdbc.update(
                        """
update plm_product_bom_item set line_no=?,line_cost_snapshot=case when quantity=? then line_cost_snapshot
    else round(unit_cost_snapshot*?,6) end,quantity=?,deleted_flag=0,updated_at=now(),updated_by=?
  where product_bom_item_id=?
""",
                        order,
                        line.quantity(),
                        line.quantity(),
                        line.quantity(),
                        actor,
                        id);
            } else {
                var found =
                        jdbc.queryForList(
                                """
insert into plm_product_bom_item(product_bom_id,product_bom_route_id,product_id,version_no,shared_bom_group_code,line_no,
    inventory_id,item_code,item_name,quantity,unit,uom_code,created_by,updated_by)
select ?,?,?,?,?,?,inventory_id,inventory_code,inventory_name,?,resolved_unit,resolved_unit,?,? from (select *,%s as resolved_unit from plm_inventory) inventory
where inventory_id=? and deleted_flag=0 and lifecycle_status='active' and resolved_unit is not null
returning product_bom_item_id
"""
                                        .formatted(JdbcBomMaterialLookup.EFFECTIVE_UNIT),
                                Long.class,
                                target.bomId(),
                                target.routeId(),
                                scope.productId(),
                                version,
                                "BOM-" + target.bomId(),
                                order,
                                line.quantity(),
                                actor,
                                actor,
                                line.inventoryId());
                require(found.size() == 1, "请选择有计量单位的有效物料");
                id = found.get(0);
            }
            jdbc.update(
                    """
insert into plm_bom_item_target(product_bom_item_id,product_bom_id,product_bom_route_id,route_process_id,process_id,article_codes)
values(?,?,?,?,?,array[?]::text[]) on conflict(product_bom_item_id,product_bom_route_id) do update set process_id=excluded.process_id
""",
                    id,
                    target.bomId(),
                    target.routeId(),
                    process,
                    line.nodeId(),
                    scope.article());
        }
    }

    private BusinessException conflict() {
        return new BusinessException(ErrorCodeConstants.CODE_CONFLICT, "配方已变更，请重新打开核对");
    }

    private void log(String action, long bom, long route) {
        audit.logRequired(
                OperationLogCreateCommand.builder()
                        .action(action)
                        .businessType("PRODUCT_BOM")
                        .businessId(Long.toString(bom))
                        .detailJson("{\"routeId\":" + route + "}")
                        .build(),
                access.actor());
    }
}
