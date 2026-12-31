package com.yuewei.plm.module.moldsales;

import com.yuewei.plm.common.exception.BusinessException;
import com.yuewei.plm.module.moldreference.PhoneProductEvidence;
import com.yuewei.plm.module.moldreference.PhoneSelectionRelations;
import com.yuewei.plm.module.pilot.PilotAccessService;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class MoldSalesAnalyticsService {
    public record Query(
        String startDate,
        String endDate,
        String source,
        List<String> productKeys,
        List<String> modelCodes,
        List<String> colorKeys,
        List<String> groupBy
    ) {}

    private static final Set<String> SOURCES = Set.of("self", "partner", "all");
    private static final Set<String> DIMENSIONS = Set.of("product", "model", "color");

    private final JdbcTemplate jdbc;
    private final PilotAccessService access;
    private final MoldSalesService moldSales;

    public MoldSalesAnalyticsService(JdbcTemplate jdbc, PilotAccessService access, MoldSalesService moldSales) {
        this.jdbc = jdbc;
        this.access = access;
        this.moldSales = moldSales;
    }

    public Map<String, Object> options() {
        var sources = readableSources();
        String facts = "with " + PhoneSelectionRelations.members() + ", facts as (" + baseFactsSql(sources) + ") "
            + "select distinct source,\"productKey\",\"productName\",\"productLineId\",\"developmentMode\",\"modelCode\",\"modelName\",\"colorCode\",\"colorKey\",\"colorName\" from facts order by source,\"productName\",\"modelCode\",\"colorCode\"";
        var factRows = jdbc.queryForList(facts);
        var products = new LinkedHashMap<String, Map<String, Object>>();
        var models = new LinkedHashMap<String, Map<String, Object>>();
        var colors = new LinkedHashMap<String, Map<String, Object>>();
        var colorSources = new LinkedHashMap<String, LinkedHashSet<String>>();
        for (var row : factRows) {
            String productKey = text(row.get("productKey"));
            if (!productKey.isBlank()) {
                var product = new LinkedHashMap<String, Object>();
                product.put("productKey", productKey);
                product.put("source", text(row.get("source")));
                product.put("productName", text(row.get("productName")));
                product.put("productLineId", row.get("productLineId"));
                product.put("developmentMode", text(row.get("developmentMode")));
                products.putIfAbsent(productKey, product);
            }
            String modelCode = text(row.get("modelCode"));
            if (modelCode.matches("[0-9]{4}")) {
                var model = new LinkedHashMap<String, Object>();
                model.put("modelCode", modelCode);
                model.put("modelName", text(row.get("modelName")).isBlank() ? "编码 " + modelCode : text(row.get("modelName")));
                models.putIfAbsent(modelCode, model);
            }
            String colorCode = text(row.get("colorCode"));
            String colorKey = text(row.get("colorKey"));
            String filterKey = colorKey.isBlank() ? "unmapped" : colorKey;
            colorSources.computeIfAbsent(filterKey, ignored -> new LinkedHashSet<>()).add(text(row.get("source")));
            if (!colors.containsKey(filterKey)) {
                var color = new LinkedHashMap<String, Object>();
                color.put("colorCode", colorCode.isBlank() ? null : colorCode);
                color.put("colorKey", colorKey.isBlank() ? null : colorKey);
                color.put("colorName", text(row.get("colorName")).isBlank() ? "颜色待关联" : text(row.get("colorName")));
                color.put("filterKey", filterKey);
                colors.put(filterKey, color);
            }
        }
        addMaintainedModels(models);
        for (var color : colors.entrySet()) color.getValue().put("sources", List.copyOf(colorSources.get(color.getKey())));
        return Map.of(
            "products", List.copyOf(products.values()),
            "models", List.copyOf(models.values()),
            "colors", List.copyOf(colors.values()),
            "sources", sources,
            "dimensions", List.of("product", "model", "color")
        );
    }

    private void addMaintainedModels(Map<String, Map<String, Object>> models) {
        var rows = jdbc.queryForList("""
            select c.code_value as "modelCode",
                   coalesce(nullif(c.code_name_zh,''),nullif(c.code_name,''),c.code_value) as "catalogName",
                   m.model_name as "memberName",
                   b.name as "brandName",
                   model_alias.alias as "modelAlias"
            from plm_code_item c
            left join plm_phone_model_member m on m.code_item_id=c.code_item_id
                and coalesce((to_jsonb(m)->>'deleted_flag')::int,0)=0
            left join plm_phone_brand b on b.id=m.brand_id
                and coalesce((to_jsonb(b)->>'deleted_flag')::int,0)=0
            left join lateral unnest(coalesce(m.aliases, array[]::text[])) as model_alias(alias) on true
            where c.code_type='phone_model' and c.deleted_flag=0 and c.code_value ~ '^[0-9]{4}$'
            order by c.code_value, m.model_name, model_alias.alias
            """);
        var aliasesByCode = new LinkedHashMap<String, LinkedHashSet<String>>();
        for (var row : rows) {
            String code = text(row.get("modelCode"));
            if (!code.matches("[0-9]{4}")) continue;
            String catalogName = text(row.get("catalogName"));
            String memberName = text(row.get("memberName"));
            String brandName = text(row.get("brandName"));
            var model = models.computeIfAbsent(code, ignored -> {
                var value = new LinkedHashMap<String, Object>();
                value.put("modelCode", code);
                value.put("modelName", catalogName.isBlank() ? "编码 " + code : catalogName);
                return value;
            });
            if (text(model.get("modelName")).startsWith("编码 ") && !catalogName.isBlank()) {
                model.put("modelName", catalogName);
            }
            var aliases = aliasesByCode.computeIfAbsent(code, ignored -> new LinkedHashSet<>());
            addModelAlias(aliases, catalogName);
            addModelAlias(aliases, memberName);
            addModelAlias(aliases, text(row.get("modelAlias")));
            if (!brandName.isBlank() && !memberName.isBlank()) addModelAlias(aliases, brandName + " " + memberName);
        }
        aliasesByCode.forEach((code, aliases) -> {
            Map<String, Object> model = models.get(code);
            model.put("aliases", List.copyOf(aliases));
        });
    }

    private static void addModelAlias(Set<String> aliases, String value) {
        String normalized = value == null ? "" : value.trim();
        if (!normalized.isBlank()) aliases.add(normalized);
    }

    public Map<String, Object> query(Query query) {
        if (query == null) throw invalid("统计条件不能为空");
        String requestedSource = query.source() == null || query.source().isBlank() ? "self" : query.source();
        if (!SOURCES.contains(requestedSource)) throw invalid("统计来源无效");
        var sources = readableSources();
        if (requestedSource.equals("self") && !sources.contains("self")) throw denied("没有自有产品销量查看权限");
        if (requestedSource.equals("partner") && !sources.contains("partner")) throw denied("没有合作产品销量查看权限");
        var includedSources = requestedSource.equals("all") ? sources : List.of(requestedSource);
        if (includedSources.isEmpty()) throw denied("当前账号没有销量统计权限");

        LocalDate startDate = parseDate(query.startDate(), "开始日期");
        LocalDate endDate = parseDate(query.endDate(), "结束日期");
        if (startDate != null && endDate != null && startDate.isAfter(endDate)) throw invalid("开始日期不能晚于结束日期");

        List<String> productKeys = clean(query.productKeys(), 100, 160, "产品筛选");
        List<String> modelCodes = clean(query.modelCodes(), 100, 4, "型号筛选");
        List<String> colorKeys = clean(query.colorKeys(), 100, 160, "颜色筛选");
        if (modelCodes.stream().anyMatch(code -> !code.matches("[0-9]{4}"))) throw invalid("手机型号编码无效");
        if (colorKeys.stream().anyMatch(code -> !code.equals("unmapped")
            && !code.matches("[0-9]{2}")
            && !code.matches("supplier:[A-Za-z0-9_-]{1,32}:[A-Za-z0-9_-]{1,96}"))) throw invalid("颜色编码无效");
        var dimensions = clean(query.groupBy(), 3, 16, "分组维度");
        if (dimensions.isEmpty()) dimensions = List.of("product", "model", "color");
        if (!DIMENSIONS.containsAll(dimensions)) throw invalid("分组维度无效");

        var args = new ArrayList<Object>();
        var where = new ArrayList<String>();
        where.add("source in (" + placeholders(includedSources.size()) + ")");
        args.addAll(includedSources);
        if (startDate != null) {
            where.add("business_date >= ?");
            args.add(startDate);
        }
        if (endDate != null) {
            where.add("business_date <= ?");
            args.add(endDate);
        }
        addFilter(where, args, "\"productKey\"", productKeys);
        addFilter(where, args, "\"modelCode\"", modelCodes);
        if (colorKeys.contains("unmapped")) {
            var mappedColors = colorKeys.stream().filter(code -> !code.equals("unmapped")).toList();
            if (mappedColors.isEmpty()) where.add("\"colorKey\" is null");
            else {
                where.add("(\"colorKey\" in (" + placeholders(mappedColors.size()) + ") or \"colorKey\" is null)");
                args.addAll(mappedColors);
            }
        } else {
            addFilter(where, args, "\"colorKey\"", colorKeys);
        }

        var select = new ArrayList<String>();
        var groupColumns = new ArrayList<String>();
        select.add("source");
        groupColumns.add("source");
        if (dimensions.contains("product")) {
            select.add("\"productKey\"");
            select.add("\"productName\"");
            groupColumns.add("\"productKey\"");
            groupColumns.add("\"productName\"");
        } else {
            select.add("null::text as \"productKey\"");
            select.add("null::text as \"productName\"");
        }
        if (dimensions.contains("model")) {
            select.add("\"modelCode\"");
            select.add("\"modelName\"");
            groupColumns.add("\"modelCode\"");
            groupColumns.add("\"modelName\"");
        } else {
            select.add("null::text as \"modelCode\"");
            select.add("null::text as \"modelName\"");
        }
        if (dimensions.contains("color")) {
            select.add("\"colorCode\"");
            select.add("\"colorKey\"");
            select.add("\"colorName\"");
            groupColumns.add("\"colorCode\"");
            groupColumns.add("\"colorKey\"");
            groupColumns.add("\"colorName\"");
        } else {
            select.add("null::text as \"colorCode\"");
            select.add("null::text as \"colorKey\"");
            select.add("null::text as \"colorName\"");
        }
        select.add("count(distinct order_id) as \"orderCount\"");
        select.add("count(*) as \"lineCount\"");
        select.add("sum(quantity) as quantity");

        String sql = "with " + PhoneSelectionRelations.members() + ", facts as (" + baseFactsSql(includedSources) + ") select "
            + String.join(",", select)
            + " from facts where " + String.join(" and ", where)
            + " group by " + String.join(",", groupColumns)
            + " order by sum(quantity) desc,source,\"productName\",\"modelCode\",\"colorCode\",\"colorKey\"";
        var rows = jdbc.queryForList(sql, args.toArray());
        return Map.of(
            "rows", rows,
            "source", requestedSource,
            "startDate", startDate == null ? "" : startDate.toString(),
            "endDate", endDate == null ? "" : endDate.toString(),
            "groupBy", dimensions
        );
    }

    private List<String> readableSources() {
        var result = new ArrayList<String>();
        if (access.hasPermission("collaboration:view") && !access.isExternal()) result.add("self");
        if (access.hasPermission("partner:view")) result.add("partner");
        return result;
    }

    private String baseFactsSql(List<String> sources) {
        var selects = new ArrayList<String>();
        if (sources.contains("self")) selects.add(selfFactsSql());
        if (sources.contains("partner")) selects.add(partnerFactsSql());
        if (selects.isEmpty()) return "select null::text source, null::text as \"productKey\", null::text as \"productName\", null::bigint as \"productLineId\", null::text as \"developmentMode\", null::text as \"modelCode\", null::text as \"modelName\", null::text as \"colorCode\", null::text as \"colorKey\", null::text as \"colorName\", null::date business_date, null::numeric quantity, null::text order_id where false";
        return String.join(" union all ", selects);
    }

    private String selfFactsSql() {
        String lineVisible = access.visibleSqlClause("product", "line.product_id");
        String itemVisible = access.visibleSqlClause("item", "i.item_id");
        String eligible = MoldSalesRules.factEligibleSql(moldSales.finishedProfiles());
        return "select 'self'::text source,'self:'||line.product_id::text as \"productKey\",line.product_name as \"productName\","
            + "line.product_id as \"productLineId\",coalesce(line.development_mode,'') as \"developmentMode\","
            + "f.phone_code as \"modelCode\",coalesce(model.code_name,'') as \"modelName\",sku.color_code as \"colorCode\",sku.color_code as \"colorKey\","
            + "coalesce(nullif(color.code_name_zh,''),color.code_name,case when sku.color_code is null then '颜色待关联' else sku.color_code end) as \"colorName\","
            + "f.business_date,f.quantity,f.order_id from plm_mold_sales_fact f "
            + "join plm_product line on line.product_type='product_line' and line.deleted_flag=0 and line.product_specific_code=f.style_code "
            + "left join lateral (select case when count(distinct sku.color_code)=1 and min(sku.color_code) ~ '^[0-9]{2}$' then min(sku.color_code) end color_code "
            + "from plm_product sku left join plm_product sku_parent on sku_parent.product_id=sku.parent_product_id and sku_parent.deleted_flag=0 "
            + "left join plm_product sku_line on sku_line.product_id=case when sku_parent.product_type='product_line' then sku_parent.product_id else sku_parent.parent_product_id end "
            + "and sku_line.product_type='product_line' and sku_line.deleted_flag=0 where sku.deleted_flag=0 and sku.finished_product_code=f.item_code and "
            + PhoneProductEvidence.historicalSkuSql("sku") + " and sku.color_code ~ '^[0-9]{2}$' and sku.color_code=substring(sku.finished_product_code,12,2) "
            + "and exists (select 1 from plm_code_item sku_color where sku_color.code_type='color' and sku_color.code_value=sku.color_code and sku_color.deleted_flag=0) "
            + "and substring(sku.finished_product_code,2,2)=line.product_specific_code "
            + "and substring(sku.finished_product_code,8,4)=f.phone_code and sku_line.product_id=line.product_id) sku on true "
            + "left join plm_code_item model on model.code_type='phone_model' and model.code_value=f.phone_code and model.deleted_flag=0 "
            + "left join plm_code_item color on color.code_type='color' and color.code_value=sku.color_code and color.deleted_flag=0 "
            + "where " + eligible + " and (" + lineVisible + " or exists (select 1 from item_members im "
            + "join plm_collaboration_item i on i.item_id=im.item_id and i.deleted_flag=0 "
            + "join plm_phone_model_member member on member.id=im.phone_id "
            + "join plm_code_item member_code on member_code.code_item_id=member.code_item_id and member_code.code_type='phone_model' "
            + "where i.product_line_id=line.product_id and member_code.code_value=f.phone_code and " + itemVisible + ")) "
            + "and (select count(*) from plm_product root where root.deleted_flag=0 and root.product_type='product_line' and root.product_specific_code=f.style_code)=1";
    }

    private String partnerFactsSql() {
        String partnerVisible = access.visibleSqlClause("partner", "partner.record_id");
        return "select 'partner'::text source,'partner:'||partner.record_id::text as \"productKey\",partner.name as \"productName\","
            + "null::bigint as \"productLineId\",'partner'::text as \"developmentMode\",f.model_code as \"modelCode\",coalesce(model.code_name,'') as \"modelName\","
            + "f.color_code as \"colorCode\",case when nullif(f.supplier_color_key,'') is not null then 'supplier:'||f.supplier_color_key when color.code_item_id is not null then f.color_code end as \"colorKey\","
            + "case when nullif(f.supplier_color_key,'') is not null then coalesce(nullif(f.color_name,''),f.color_code,'颜色待关联')||' · '||split_part(f.supplier_color_key,':',1) when color.code_item_id is not null then coalesce(nullif(color.code_name_zh,''),color.code_name,f.color_code) else '颜色待关联' end as \"colorName\","
            + "f.business_date,f.quantity,f.order_id from plm_partner_sales_fact f "
            + "join plm_partner_record partner on partner.record_id=f.partner_id and partner.kind='product' and partner.deleted_flag=0 "
            + "join plm_partner_spec spec on spec.spec_id=f.partner_spec_id and spec.record_id=partner.record_id and spec.deleted_flag=0 "
            + "left join plm_code_item model on model.code_type='phone_model' and model.code_value=f.model_code and model.deleted_flag=0 "
            + "left join plm_code_item color on color.code_type='color' and color.code_value=f.color_code and color.deleted_flag=0 "
            + "where f.model_code ~ '^[0-9]{4}$' and (nullif(f.color_code,'') is null or f.color_code ~ '^[0-9]{2}$') and " + partnerVisible;
    }

    private static void addFilter(List<String> where, List<Object> args, String column, List<String> values) {
        if (values.isEmpty()) return;
        where.add(column + " in (" + placeholders(values.size()) + ")");
        args.addAll(values);
    }

    private static List<String> clean(List<String> values, int limit, int maxLength, String label) {
        if (values == null) return List.of();
        if (values.size() > limit) throw invalid(label + "过多");
        var result = new LinkedHashSet<String>();
        for (String value : values) {
            String normalized = value == null ? "" : value.trim();
            if (normalized.isEmpty()) continue;
            if (normalized.length() > maxLength) throw invalid(label + "无效");
            result.add(normalized);
        }
        return List.copyOf(result);
    }

    private static LocalDate parseDate(String value, String label) {
        if (value == null || value.isBlank()) return null;
        try {
            return LocalDate.parse(value.trim());
        } catch (DateTimeParseException failure) {
            throw invalid(label + "格式无效");
        }
    }

    private static String placeholders(int count) {
        return String.join(",", java.util.Collections.nCopies(count, "?"));
    }

    private static String text(Object value) {
        return Objects.toString(value, "");
    }

    private static BusinessException invalid(String message) {
        return new BusinessException(40001, message);
    }

    private static BusinessException denied(String message) {
        return new BusinessException(40103, message);
    }
}
