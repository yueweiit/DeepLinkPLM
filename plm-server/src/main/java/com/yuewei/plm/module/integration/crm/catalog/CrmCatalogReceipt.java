package com.yuewei.plm.module.integration.crm.catalog;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.List;

record CrmCatalogReceipt(String externalSkuId, String crmSkuId, String itemCode, String modelId,
                         String moldStatus, boolean moldStatusReported) {
    static List<CrmCatalogReceipt> sync(JsonNode data) {
        return rows(data, "skuId");
    }

    static List<CrmCatalogReceipt> batch(JsonNode data) {
        return rows(data, "crmSkuId");
    }

    static CrmCatalogReceipt legacy(String externalSkuId, JsonNode data) {
        return fromRow(externalSkuId, required(data,"skuId"), required(data,"itemCode"), required(data,"modelId"),data);
    }

    private static List<CrmCatalogReceipt> rows(JsonNode data, String idField) {
        if (!data.path("skus").isArray()) {
            throw new CrmCatalogClient.Failure("CRM 回执缺少 SKU 清单", true, false);
        }
        var rows = new ArrayList<CrmCatalogReceipt>();
        for (JsonNode row : data.path("skus")) {
            String itemCode = "crmSkuId".equals(idField) ? required(row,"itemCode") : row.path("itemCode").asText("");
            rows.add(fromRow(required(row,"externalSkuId"),required(row,idField),itemCode,
                    row.path("phoneModelId").asText(null),row));
        }
        return rows;
    }

    private static CrmCatalogReceipt fromRow(String externalSkuId, String crmSkuId, String itemCode, String modelId, JsonNode row) {
        var value = row.path("moldStatus");
        String status = switch (value.asText("")) {
            case "1", "2" -> value.asText();
            default -> null;
        };
        return new CrmCatalogReceipt(externalSkuId,crmSkuId,itemCode,modelId,status,!value.isMissingNode());
    }

    static String required(JsonNode row, String field) {
        String value = row.path(field).asText("");
        if (value.isBlank()) throw new CrmCatalogClient.Failure("CRM 回执缺少 " + field, true, false);
        return value;
    }
}
