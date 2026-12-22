package com.yuewei.plm.module.integration.crm.catalog;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;

import static com.yuewei.plm.module.integration.crm.catalog.CrmCatalogReceipt.required;

final class CrmSkuPairing {
    static final String ACTION = "SKU_PAIRING";
    static final int MAX_SKUS = 1000;

    private CrmSkuPairing() {}

    record Source(String externalSkuId, String itemCode, String phoneCode, String colorCode,
                  String phoneName, String colorName, String version) {
        static Source of(CrmCatalogData.Sku sku) {
            return new Source(Long.toString(sku.id()), sku.itemCode(), sku.phoneCode(), sku.colorCode(),
                    sku.phoneName(), sku.colorName(), "");
        }
    }

    record Preview(String crmProductId, List<Long> skuIds) {}
    record Selection(Long skuId, String primarySkuId, List<String> sampleSkuIds, String fingerprint) {}
    record Submission(String crmProductId, String batchId, List<Selection> selections) {}

    static List<Long> skuIds(JsonNode request) {
        var ids = new ArrayList<Long>();
        request.path("selections").forEach(row -> ids.add(row.path("source").path("externalSkuId").asLong()));
        return ids;
    }

    static List<CrmCatalogReceipt> verifiedReceipts(JsonNode request, JsonNode result) {
        if (!"CONFIRMED".equals(result.path("state").asText()) || !result.path("mappings").isArray()) {
            throw invalidReceipt();
        }
        for (String field : List.of("externalProductId", "crmProductId", "batchId")) {
            if (!required(request, field).equals(required(result, field))) throw invalidReceipt();
        }
        var remaining = new HashMap<String, JsonNode>();
        request.path("selections").forEach(row -> remaining.put(row.path("source").path("externalSkuId").asText(), row));
        var receipts = new ArrayList<CrmCatalogReceipt>();
        for (JsonNode row : result.path("mappings")) {
            String external = required(row, "externalSkuId");
            var selection = remaining.remove(external);
            if (selection == null || !row.path("itemCode").equals(selection.path("source").path("itemCode"))
                    || !row.path("primarySkuId").equals(selection.path("primarySkuId"))
                    || !aliases(row).equals(aliases(selection))) throw invalidReceipt();
            receipts.add(new CrmCatalogReceipt(external, required(row, "primarySkuId"), required(row, "itemCode"),
                    null, null, false));
        }
        if (!remaining.isEmpty()) throw invalidReceipt();
        return receipts;
    }

    private static HashSet<JsonNode> aliases(JsonNode row) {
        var values = new HashSet<JsonNode>();
        if (!row.path("sampleSkuIds").isArray()) throw invalidReceipt();
        row.path("sampleSkuIds").forEach(values::add);
        if (values.size() != row.path("sampleSkuIds").size()) throw invalidReceipt();
        return values;
    }

    private static CrmCatalogClient.Failure invalidReceipt() {
        return new CrmCatalogClient.Failure("CRM SKU 配对回执与提交内容不一致，请重试核对", true, false);
    }
}
