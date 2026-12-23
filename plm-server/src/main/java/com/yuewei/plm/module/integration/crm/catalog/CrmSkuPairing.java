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

    record Preview(String crmProductId, List<Long> skuIds, String primaryCrmProductId,
                   List<String> relatedCrmProductIds) {
        Preview(String crmProductId, List<Long> skuIds) {
            this(crmProductId, skuIds, crmProductId, List.of());
        }
        String primaryId() { return primaryCrmProductId == null || primaryCrmProductId.isBlank() ? crmProductId : primaryCrmProductId; }
    }
    record Selection(Long skuId, String primarySkuId, List<String> sampleSkuIds, String fingerprint,
                     List<String> relatedSkuIds) {
        Selection(Long skuId, String primarySkuId, List<String> sampleSkuIds, String fingerprint) {
            this(skuId, primarySkuId, sampleSkuIds, fingerprint, sampleSkuIds);
        }
        List<String> relatedIds() {
            return relatedSkuIds == null ? sampleSkuIds == null ? List.of() : sampleSkuIds : relatedSkuIds;
        }
    }
    record Submission(String crmProductId, String batchId, List<Selection> selections,
                      String primaryCrmProductId, List<String> relatedCrmProductIds) {
        Submission(String crmProductId, String batchId, List<Selection> selections) {
            this(crmProductId, batchId, selections, crmProductId, List.of());
        }
        String primaryId() { return primaryCrmProductId == null || primaryCrmProductId.isBlank() ? crmProductId : primaryCrmProductId; }
    }
    record Receipt(String externalSkuId, String primarySkuId, String itemCode, List<String> relatedSkuIds) {}

    static List<Long> skuIds(JsonNode request) {
        var ids = new ArrayList<Long>();
        request.path("selections").forEach(row -> ids.add(row.path("source").path("externalSkuId").asLong()));
        return ids;
    }

    static List<Receipt> verifiedReceipts(JsonNode request, JsonNode result) {
        if (!"CONFIRMED".equals(result.path("state").asText()) || !result.path("mappings").isArray()) {
            throw invalidReceipt();
        }
        for (String field : List.of("externalProductId", "crmProductId", "batchId")) {
            if (!required(request, field).equals(required(result, field))) throw invalidReceipt();
        }
        if (request.hasNonNull("primaryCrmProductId") && !request.path("primaryCrmProductId").equals(result.path("primaryCrmProductId"))) throw invalidReceipt();
        if (request.hasNonNull("relatedCrmProductIds") && !request.path("relatedCrmProductIds").equals(result.path("relatedCrmProductIds"))) throw invalidReceipt();
        var remaining = new HashMap<String, JsonNode>();
        request.path("selections").forEach(row -> remaining.put(row.path("source").path("externalSkuId").asText(), row));
        var receipts = new ArrayList<Receipt>();
        for (JsonNode row : result.path("mappings")) {
            String external = required(row, "externalSkuId");
            var selection = remaining.remove(external);
            if (selection == null || !row.path("itemCode").equals(selection.path("source").path("itemCode"))
                    || !row.path("primarySkuId").equals(selection.path("primarySkuId"))
                    || !aliases(row).equals(aliases(selection))) throw invalidReceipt();
            String primarySkuId = required(row, "primarySkuId");
            var related = aliases(row);
            related.removeIf(value -> primarySkuId.equals(value.asText()));
            receipts.add(new Receipt(external, primarySkuId, required(row, "itemCode"),
                    related.stream().map(JsonNode::asText).sorted().toList()));
        }
        if (!remaining.isEmpty()) throw invalidReceipt();
        return receipts;
    }

    private static HashSet<JsonNode> aliases(JsonNode row) {
        var values = new HashSet<JsonNode>();
        JsonNode related = row.path("relatedSkuIds").isArray() ? row.path("relatedSkuIds") : row.path("sampleSkuIds");
        if (!related.isArray()) throw invalidReceipt();
        related.forEach(values::add);
        if (values.size() != related.size()) throw invalidReceipt();
        return values;
    }

    private static CrmCatalogClient.Failure invalidReceipt() {
        return new CrmCatalogClient.Failure("CRM SKU 配对回执与提交内容不一致，请重试核对", true, false);
    }
}
