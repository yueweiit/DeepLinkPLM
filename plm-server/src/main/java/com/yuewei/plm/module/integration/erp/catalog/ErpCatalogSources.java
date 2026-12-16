package com.yuewei.plm.module.integration.erp.catalog;

import com.yuewei.plm.common.exception.BusinessException;
import com.yuewei.plm.common.util.ProductBusinessCodeGenerator;
import com.yuewei.plm.module.product.service.ResearchProductCodingService;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
class ErpCatalogSources {
    private static final String INVENTORY_GROUP = """
            select g.material_group_id::text id,g.group_code code,g.display_name label,g.group_name extra
              from plm_material_group g where g.group_level=1 and g.deleted_flag=0 and g.status='active'
            """;
    private static final String PRODUCT_GROUP = """
            select line.product_id::text id,line.product_specific_code code,line.product_name label,line.product_code extra
              from plm_product line where line.product_type='product_line' and %s
            """.formatted(activeProductLine("line"));
    private static final String MATERIAL = """
            select i.inventory_id::text id,i.inventory_code code,i.inventory_name label,i.specification extra,
                   i.stock_uom unit,g.material_group_id::text group_id,g.group_code,g.display_name group_label
              from plm_inventory i
              left join plm_material_group g on g.material_group_id=i.material_group_id and g.deleted_flag=0
                   and g.status='active' and g.group_level=1
             where i.deleted_flag=0 and i.lifecycle_status='active'
               and i.inventory_type in ('material','packaging','finished','semi_finished')
               and not (btrim(i.inventory_code) ~* :completeMold)
               and not exists (select 1 from plm_product_mold_code m where m.deleted_flag=0 and m.mold_code=i.inventory_code)
               and not exists (select 1 from plm_mold_code_source m where m.mold_code=i.inventory_code)
               and not exists (select 1 from plm_finished_product_mapping f where f.mapping_code=i.inventory_code)
            """;
    private static final String FINISHED = """
            select sku.product_id::text id,sku.finished_product_code code,phone.code_name label,
                   concat_ws(' ',sku.product_name,line.product_name,model.model_name,sku.color) extra,
                   line.product_id line_id,line.product_name line_name,line.product_specific_code specific,
                   phone.code_value phone_code,sku.color_code,sku.color specification
              from plm_product sku
              join plm_product project on project.product_id=sku.parent_product_id
                   and project.product_type in ('product_line','model_variant') and %s
              join plm_product line on line.product_id=case when project.product_type='product_line'
                   then project.product_id else project.parent_product_id end and line.product_type='product_line' and %s
              join plm_phone_model_member model on model.id=coalesce(sku.phone_model_member_id,project.phone_model_member_id)
                   and model.status='enabled' and model.deleted_flag=0
              join plm_phone_brand brand on brand.id=model.brand_id and brand.status='enabled' and brand.deleted_flag=0
              join plm_code_item phone on phone.code_item_id=model.code_item_id and phone.code_type='phone_model'
                   and phone.status='enabled' and phone.deleted_flag=0
             where sku.product_type='sku' and sku.status='released' and %s
               and coalesce(nullif(sku.phone_model_code,''),phone.code_value)=phone.code_value
               and coalesce(nullif(sku.product_specific_code,''),line.product_specific_code)=line.product_specific_code
               and nullif(btrim(sku.finished_product_code),'') is not null
            """.formatted(active("project"), activeProductLine("line"), active("sku"));
    private static final String SEMI_FINISHED = """
            select concat(o.process_production_operation_selection_id,':',c.product_production_color_decision_id) id,
                   coalesce(nullif(op.operation_craft_code,''),op.process_param_json->>'operationCraftCode','') code,
                   phone.code_name label,
                   concat_ws(' ',concat_ws(' · ',line.product_name,model.model_name,c.color_name,op.process_name),
                             project.product_name,phone.code_value,c.color_code) extra,
                   line.product_id line_id,line.product_name line_name,line.product_specific_code specific,
                   phone.code_value phone_code,c.color_code,c.color_name specification,op.finished_product_flag,
                   coalesce(nullif(op.business_operation_code,''),op.process_param_json->>'businessOperationCode','') route_code
              from plm_process_production_operation_selection o
              join plm_product project on project.product_id=o.product_id and project.product_type='model_variant' and %s
              join plm_product line on line.product_id=project.parent_product_id and line.product_type='product_line' and %s
              join plm_process route on route.process_id=o.process_id and route.deleted_flag=0 and route.status<>'archived'
                   and (o.route_version_no is null or o.route_version_no=route.version_no)
              join plm_process op on op.process_id=o.operation_process_id and op.parent_process_id=route.process_id
                   and op.process_type='operation' and op.deleted_flag=0 and op.status not in ('archived','abandoned')
              join plm_product_bom_route_formal_selection f on f.product_id=project.product_id
                   and f.product_bom_route_id=o.product_bom_route_id and f.process_id=route.process_id
                   and f.selection_batch_no=o.selection_batch_no and f.deleted_flag=0 and f.status='active'
              join plm_product_bom bom on bom.product_bom_id=f.product_bom_id and bom.product_id=project.product_id
                   and bom.deleted_flag=0 and bom.status='released'
                   and (f.bom_version_no is null or f.bom_version_no=bom.version_no)
              join plm_product_bom_route bom_route on bom_route.product_bom_route_id=f.product_bom_route_id
                   and bom_route.product_bom_id=bom.product_bom_id and bom_route.product_id=project.product_id
                   and bom_route.process_id=route.process_id and bom_route.deleted_flag=0 and bom_route.status='active'
              join plm_product_production_color_decision c on c.product_id=project.product_id
                   and c.product_bom_route_id=f.product_bom_route_id and c.product_bom_id=f.product_bom_id
                   and c.status='confirmed' and c.selected_flag=1 and c.deleted_flag=0
              join plm_code_item color on color.code_item_id=c.code_item_id and color.code_type='color'
                   and color.code_value=c.color_code and color.status='enabled' and color.deleted_flag=0
              join plm_phone_model_member model on model.id=project.phone_model_member_id
                   and model.status='enabled' and model.deleted_flag=0
              join plm_phone_brand brand on brand.id=model.brand_id and brand.status='enabled' and brand.deleted_flag=0
              join plm_code_item phone on phone.code_item_id=model.code_item_id and phone.code_type='phone_model'
                   and phone.status='enabled' and phone.deleted_flag=0 and phone.code_value=project.phone_model_code
             where o.status='confirmed' and o.deleted_flag=0
               and project.product_specific_code=line.product_specific_code
            """.formatted(active("project"), activeProductLine("line"));
    // The fourth capture of the shared complete-code pattern is the base phone code in both mold formats.
    private static final String MOLD = """
            select m.product_mold_code_id::text id,m.mold_code code,phone.code_name label,
                   concat_ws(' ',line.product_name,coalesce(nullif(btrim(m.mold_name),''),
                             concat_ws(' · ',line.product_name,m.mold_code))) extra,
                   line.product_id line_id,line.product_name line_name,line.product_specific_code specific,
                   phone.code_value phone_code
              from plm_product_mold_code m
              join plm_product line on line.product_id=m.product_id and line.product_type='product_line' and %s
              join plm_code_item phone on phone.code_type='phone_model' and phone.status='enabled' and phone.deleted_flag=0
                   and phone.code_value=(regexp_match(btrim(m.mold_code),:completeMold,'i'))[4]
             where m.deleted_flag=0 and m.status='active'
            """.formatted(activeProductLine("line"));
    private static final String COMPLETE_MOLD = "^" + ProductBusinessCodeGenerator.COMPLETE_MOLD_CODE_REGEX + "$";

    private final NamedParameterJdbcTemplate jdbc;
    private final ProductBusinessCodeGenerator codes;
    private final ResearchProductCodingService productCoding;

    enum Kind {
        INVENTORY_GROUP, PRODUCT_GROUP, MATERIAL, FINISHED, SEMI_FINISHED, MOLD;

        boolean item() {
            return this != INVENTORY_GROUP && this != PRODUCT_GROUP;
        }
    }

    record GroupSource(String key, String code, String label, boolean branch) {}
    record Source(Kind kind, String id, String code, String label, String unit, String specification, GroupSource group) {}
    record Slice(List<Source> rows, boolean hasMore) {}

    Slice search(Kind kind, String keyword, int offset, int limit) {
        return search(kind, keyword, offset, limit, null);
    }

    Slice search(Kind kind, String keyword, int offset, int limit, Long productLineId) {
        var rows = load(kind, "", keyword, offset, limit + 1, productLineId, false);
        return new Slice(verified(kind, rows.stream().limit(limit).toList()), rows.size() > limit);
    }

    Source get(Kind kind, String id) {
        return verified(kind, load(kind, id, "", 0, 2, null)).stream().findFirst().orElseThrow(() ->
                new BusinessException(40901, "PLM 来源资料已变更、未正式确认或编码关系待核对"));
    }

    Optional<Source> findProductionItem(Kind kind, String code, long productLineId) {
        var rows = verified(kind, load(kind, "", code, 0, 3, productLineId, true)).stream()
                .filter(row -> code.equals(row.code())).toList();
        if (rows.size() > 1) throw new BusinessException(40901, "PLM 存在多个同码来源，请核对 " + code);
        return rows.stream().findFirst();
    }

    Optional<String> phoneFactoryName(String phoneCode) {
        return jdbc.queryForList("""
                select code_name from plm_code_item where code_type='phone_model' and status='enabled'
                  and deleted_flag=0 and code_value=:phoneCode
                """, Map.of("phoneCode", phoneCode), String.class).stream()
                .map(String::strip).filter(name -> !name.isEmpty()).findFirst();
    }

    private List<Map<String, Object>> load(Kind kind, String id, String keyword, int offset, int limit,
                                           Long productLineId) {
        return load(kind, id, keyword, offset, limit, productLineId, false);
    }

    private List<Map<String, Object>> load(Kind kind, String id, String keyword, int offset, int limit,
                                           Long productLineId, boolean exactCode) {
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("sourceId", id).addValue("keyword", keyword).addValue("completeMold", COMPLETE_MOLD)
                .addValue("offset", offset).addValue("limit", limit).addValue("productLineId", productLineId);
        String match = """
                (:keyword='' or strpos(lower(concat_ws(' ',code,label,extra)),lower(:keyword))>0)
                """;
        String lineFilter = "";
        if (productLineId != null && (kind == Kind.FINISHED || kind == Kind.SEMI_FINISHED || kind == Kind.MOLD)) {
            lineFilter = " and line_id=:productLineId";
        }
        if (exactCode) match = "code=:keyword";
        if (kind == Kind.SEMI_FINISHED && !keyword.isEmpty()) {
            match = semiFinishedMatch(keyword, match, params);
        }
        return jdbc.queryForList("select * from (" + select(kind) + ") candidates "
                        + "where (:sourceId='' or id=:sourceId) and (" + match + ")" + lineFilter
                        + " order by code,id limit :limit offset :offset", params);
    }

    private List<Source> verified(Kind kind, List<Map<String, Object>> rows) {
        var finals = new HashMap<Long, Set<String>>();
        return rows.stream().map(row -> verify(kind, row, finals)).filter(Objects::nonNull).toList();
    }

    private String semiFinishedMatch(String keyword, String otherwise, MapSqlParameterSource params) {
        try {
            var parts = codes.parseProductStateCode(keyword);
            params.addValue("specific", parts.productSpecificCode()).addValue("operation", parts.operationCode())
                    .addValue("phone", parts.phoneModelCode()).addValue("color", parts.colorCode());
            return "specific=:specific and code=:operation and phone_code=:phone and color_code=:color";
        } catch (BusinessException notFullCode) {
            return otherwise;
        }
    }

    private Source verify(Kind kind, Map<String, Object> row, Map<Long, Set<String>> finals) {
        String id = text(row, "id");
        String code = text(row, "code");
        String label = text(row, "label").strip();
        if (code.isBlank() || !code.equals(code.strip()) || label.isEmpty()) return null;
        try {
            return switch (kind) {
                case INVENTORY_GROUP -> new Source(kind, id, code, label, "", "",
                        new GroupSource("inventory:" + id, code, label, false));
                case PRODUCT_GROUP -> code.matches("[A-Z]{2}") ? new Source(kind, id, "N" + code, label, "", "",
                        new GroupSource("product:" + id, "N" + code, label, true)) : null;
                case MATERIAL -> new Source(kind, id, code, label, text(row, "unit"), text(row, "extra"),
                        inventoryGroup(row));
                case FINISHED, SEMI_FINISHED -> productionItem(kind, row, id, code, label, finals);
                case MOLD -> mold(row, id, code, label);
            };
        } catch (BusinessException invalidCode) {
            return null;
        }
    }

    private Source productionItem(Kind kind, Map<String, Object> row, String id, String code, String label,
                                  Map<Long, Set<String>> finals) {
        long line = ((Number) row.get("line_id")).longValue();
        String specific = text(row, "specific");
        String phone = text(row, "phone_code");
        String color = text(row, "color_code");
        String itemCode = kind == Kind.FINISHED ? code : codes.generateProductStateCode(specific, code, phone, color);
        var parts = codes.parseProductStateCode(itemCode);
        if (!parts.productSpecificCode().equals(specific) || !parts.phoneModelCode().equals(phone)
                || !parts.colorCode().equals(color)) return null;
        Set<String> finalOperations = finals.computeIfAbsent(line, productCoding::finishedOperationCodes);
        boolean finished = finalOperations.contains(parts.operationCode());
        if (finalOperations.isEmpty() || finished != (kind == Kind.FINISHED)
                || kind == Kind.SEMI_FINISHED && Boolean.TRUE.equals(row.get("finished_product_flag"))) return null;
        String groupCode = codes.generateProductLineCode(specific, parts.operationCode());
        String routeCode = text(row, "route_code");
        if (!routeCode.isEmpty() && !Set.of(groupCode, groupCode + phone, itemCode).contains(routeCode)) return null;
        var group = new GroupSource("process:" + line + ":" + parts.operationCode(), groupCode,
                text(row, "line_name"), false);
        return new Source(kind, id, itemCode, label, "", text(row, "specification"), group);
    }

    private Source mold(Map<String, Object> row, String id, String code, String label) {
        String specific = text(row, "specific");
        if (specific.isBlank()) return null;
        var parts = codes.parseMoldCode(code, specific, List.of("10", "20"), text(row, "phone_code"));
        String material = ProductBusinessCodeGenerator.moldPartType(parts.materialCode());
        String groupCode = "M" + parts.productSpecificCode() + parts.materialCode();
        var group = new GroupSource("mold:" + text(row, "line_id") + ":" + parts.materialCode(), groupCode,
                text(row, "line_name") + " " + material, false);
        return new Source(Kind.MOLD, id, code, label, "", material, group);
    }

    private static GroupSource inventoryGroup(Map<String, Object> row) {
        String groupId = text(row, "group_id");
        return groupId.isEmpty() ? null :
                new GroupSource("inventory:" + groupId, text(row, "group_code"), text(row, "group_label"), false);
    }

    private static String select(Kind kind) {
        return switch (kind) {
            case INVENTORY_GROUP -> INVENTORY_GROUP;
            case PRODUCT_GROUP -> PRODUCT_GROUP;
            case MATERIAL -> MATERIAL;
            case FINISHED -> FINISHED;
            case SEMI_FINISHED -> SEMI_FINISHED;
            case MOLD -> MOLD;
        };
    }

    private static String active(String alias) {
        return "%1$s.deleted_flag=0 and %1$s.master_data_status='active' and %1$s.status not in ('archived','abandoned') "
                .formatted(alias)
                + "and coalesce(" + alias + ".lock_status,'') not in ('frozen','abandoned')";
    }

    private static String activeProductLine(String alias) {
        return "%1$s.deleted_flag=0 and %1$s.master_data_status='active' and %1$s.status<>'abandoned' "
                .formatted(alias) + "and coalesce(" + alias + ".lock_status,'') not in ('frozen','abandoned')";
    }

    private static String text(Map<String, Object> row, String field) {
        return Objects.toString(row.get(field), "");
    }
}
