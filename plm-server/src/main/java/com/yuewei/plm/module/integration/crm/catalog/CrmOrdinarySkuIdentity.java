package com.yuewei.plm.module.integration.crm.catalog;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.NullNode;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static com.yuewei.plm.module.integration.crm.catalog.CrmCatalogData.invalid;
import static com.yuewei.plm.module.integration.crm.catalog.CrmCatalogReceipt.required;

final class CrmOrdinarySkuIdentity {
    private CrmOrdinarySkuIdentity() {}

    static String organizationKey(CrmCatalogClient crm, JsonNode series) {
        return crm.target() + "|" + required(series, "organizationId");
    }

    static Map<String, JsonNode> modelsByCode(JsonNode models) {
        var result = new HashMap<String, JsonNode>();
        for (JsonNode phone : models) {
            String code = phone.path("modelCode").asText("");
            if (!code.matches("[0-9]{4}")) continue;
            if (result.putIfAbsent(code, phone) != null) result.put(code, NullNode.getInstance());
        }
        return result;
    }

    static JsonNode model(Map<String, JsonNode> models, String code) {
        var model = models.get(code);
        if (model != null && model.isNull()) throw invalid("CRM 存在多条相同的手机型号编码：" + code);
        if (model != null && !"ACTIVE".equals(model.path("status").asText())) {
            throw invalid("请先启用 CRM 中的手机型号 " + code);
        }
        return model;
    }

    static JsonNode boundModel(JsonNode models, String code, String modelId) {
        for (JsonNode model : models) {
            if (modelId.equals(model.path("id").asText()) && code.equals(model.path("modelCode").asText())
                    && "ACTIVE".equals(model.path("status").asText())) return model;
        }
        throw invalid("已绑定的 CRM SKU 型号编码或启用状态需核对：" + code);
    }

    static List<JsonNode> seriesSkus(CrmCatalogClient crm, String seriesId) {
        var rows = new ArrayList<JsonNode>();
        for (int page = 1; ; page++) {
            var result = crm.skuPage(seriesId, "", page);
            var records = result.path("records");
            var total = result.path("total");
            if (!records.isArray() || !total.isIntegralNumber() || total.asLong() < 0
                    || records.isEmpty() && rows.size() < total.asLong()) {
                throw new CrmCatalogClient.Failure("CRM SKU 清单不完整，请重试核对", true, false);
            }
            records.forEach(rows::add);
            if (rows.size() >= total.asLong()) return rows;
        }
    }

    static List<JsonNode> sameCode(List<JsonNode> rows, String code) {
        return rows.stream().filter(row -> code.equalsIgnoreCase(row.path("itemCode").asText("").strip())).toList();
    }

    static JsonNode uniqueMatch(List<JsonNode> rows, CrmCatalogData.Sku sku, JsonNode series, JsonNode model) {
        var candidates = sameCode(rows, sku.itemCode());
        if (candidates.isEmpty()) return null;
        if (candidates.size() != 1) throw invalid("CRM 成品码 " + sku.itemCode() + " 有多条候选，请人工核对");
        var candidate = candidates.get(0);
        String colorShort = candidate.path("colorShortCode").asText("");
        String color = candidate.path("colorCode").asText("");
        if (model == null || !sku.itemCode().equals(candidate.path("itemCode").asText())
                || !required(series,"id").equals(candidate.path("productSeriesId").asText())
                || !required(series,"organizationId").equals(candidate.path("organizationId").asText())
                || !required(model,"id").equals(candidate.path("phoneModelId").asText())
                || !sku.phoneCode().equals(candidate.path("modelCode").asText(sku.phoneCode()))
                || !sku.colorCode().equals(colorShort.isBlank() ? color : colorShort)
                || color.matches("[0-9]{2}") && !sku.colorCode().equals(color)) {
            throw invalid("CRM 同码 SKU 的系列、型号或颜色与 PLM 不一致：" + sku.itemCode());
        }
        return candidate;
    }
}
