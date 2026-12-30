package com.yuewei.plm.module.integration.crm.catalog;

import com.fasterxml.jackson.databind.JsonNode;
import com.yuewei.plm.common.exception.BusinessException;
import com.yuewei.plm.common.util.ProductBusinessCodeGenerator;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.yuewei.plm.module.integration.crm.catalog.CrmCatalogData.invalid;
import static com.yuewei.plm.module.integration.crm.catalog.CrmCatalogReceipt.required;

@Service
@RequiredArgsConstructor
public class DingTalkCrmSkuDelivery {
    private final CrmCatalogClient crm;
    private final CrmCatalogData data;
    private final CrmCatalogStore store;
    private final CrmSkuWriteCoordinator writes;

    public Map<String, Object> reconcileExternal(long productLineId, String itemCode,
                                                  String productSpecificCode, String phoneModelCode,
                                                  String colorCode, String productName, String brandName,
                                                  String modelName, String colorName) {
        return reconcileExternal(productLineId, itemCode, productSpecificCode, phoneModelCode, colorCode,
                productName, brandName, modelName, colorName, null, false);
    }

    public Map<String, Object> reconcileExternal(long productLineId, String itemCode,
                                                  String productSpecificCode, String phoneModelCode,
                                                  String colorCode, String productName, String brandName,
                                                  String modelName, String colorName,
                                                  String requestedCrmBaseUrl, boolean rememberReceipt) {
        return reconcileExternal(productLineId, itemCode, productSpecificCode, phoneModelCode, colorCode,
                requestedCrmBaseUrl, rememberReceipt, null);
    }

    Map<String, Object> bindCompletedReceipt(long productLineId, String itemCode, JsonNode identity,
                                            String target, String reportedSkuId) {
        if (reportedSkuId == null || reportedSkuId.isBlank() || reportedSkuId.length() > 32) {
            throw invalid("CRM 成品同步台账缺少有效的 CRM SKU ID");
        }
        if (!itemCode.equals(identity.path("itemCode").asText())) {
            throw invalid("CRM 成品码与同步台账记录不一致");
        }
        return reconcileExternal(productLineId, itemCode, identity.path("productSpecificCode").asText(),
                identity.path("phoneModelCode").asText(), identity.path("colorCode").asText(),
                target, true, reportedSkuId);
    }

    private Map<String, Object> reconcileExternal(long productLineId, String itemCode,
                                                  String productSpecificCode, String phoneModelCode,
                                                  String colorCode, String requestedCrmBaseUrl,
                                                  boolean rememberReceipt, String reportedSkuId) {
        if (productLineId <= 0 || itemCode == null || itemCode.isBlank()
                || productSpecificCode == null || !productSpecificCode.matches("[A-Z]{2}")
                || phoneModelCode == null || !phoneModelCode.matches("[0-9]{4}")
                || colorCode == null || !colorCode.matches("[A-Z0-9]{2}")) {
            throw invalid("CRM 同步核对缺少产品、手机码、颜色码或成品编码");
        }
        var codeGenerator = new ProductBusinessCodeGenerator();
        var parts = codeGenerator.parseProductStateCode(itemCode);
        String expectedSeriesCode = codeGenerator.generateProductLineCode(productSpecificCode, parts.operationCode());
        if (!parts.productSpecificCode().equals(productSpecificCode)
                || !parts.phoneModelCode().equals(phoneModelCode)
                || !parts.colorCode().equals(colorCode)) {
            throw invalid("连接器成品码与 PLM 产品、手机或颜色身份不一致：" + itemCode);
        }
        var line = data.product(productLineId);
        if (!productSpecificCode.equals(line.specificCode())) {
            throw invalid("连接器成品码与 PLM 产品线编码不一致：" + itemCode);
        }
        if (!crm.configured()) return waiting("等待 PLM 配置 CRM 目录连接");
        if (requestedCrmBaseUrl != null && !requestedCrmBaseUrl.isBlank()
                && !crm.target().equals(requestedCrmBaseUrl.trim().replaceAll("/+$", ""))) {
            throw invalid("连接器与 PLM 当前配置的 CRM 站点不一致");
        }
        CrmCatalogData.Sku sku = null;
        if (rememberReceipt) {
            var formalIds = data.formalSkuIds(line.id(), itemCode);
            if (formalIds.isEmpty()) return waiting("等待 PLM 建立正式成品 SKU");
            if (formalIds.size() != 1) throw invalid("PLM 存在多个同码正式成品 SKU：" + itemCode);
            sku = data.formalSku(line, formalIds.get(0), itemCode);
        }
        try {
            var link = crm.result(productLineId);
            if (link.isNull()) return waiting("等待 PLM 创建或绑定 CRM 产品系列");
            String seriesId = required(link, "productSeriesId");
            var series = crm.series(seriesId);
            String organizationId = required(series, "organizationId");
            if (!seriesId.equals(required(series, "id"))
                    || !expectedSeriesCode.equals(required(series, "seriesCode"))) {
                throw invalid("CRM 系列编码与本次成品编码的产品和工序段不一致，请核对产品关联");
            }
            var candidates = CrmOrdinarySkuIdentity.sameCode(
                    CrmOrdinarySkuIdentity.seriesSkus(crm, seriesId), itemCode);
            if (candidates.isEmpty() && reportedSkuId != null) {
                throw invalid("CRM 主产品系列中找不到回执成品码，请核对 CRM SKU 所属系列");
            }
            if (candidates.isEmpty()) return Map.of("status", "missing", "productSeriesId", seriesId,
                    "organizationId", organizationId);
            if (candidates.size() != 1) throw invalid("CRM 成品码 " + itemCode + " 有多条候选，请人工核对");
            var models = CrmOrdinarySkuIdentity.modelsByCode(crm.models());
            var model = CrmOrdinarySkuIdentity.model(models, phoneModelCode);
            if (model == null) return waiting("等待 CRM 登记手机型号 " + phoneModelCode);
            var candidate = candidates.get(0);
            String colorShort = candidate.path("colorShortCode").asText("");
            String candidateColor = candidate.path("colorCode").asText("");
            if (!itemCode.equals(candidate.path("itemCode").asText())
                    || !seriesId.equals(candidate.path("productSeriesId").asText())
                    || !organizationId.equals(candidate.path("organizationId").asText())
                    || !required(model, "id").equals(candidate.path("phoneModelId").asText())
                    || !phoneModelCode.equals(candidate.path("modelCode").asText(phoneModelCode))
                    || !colorCode.equals(colorShort.isBlank() ? candidateColor : colorShort)
                    || candidateColor.matches("[0-9]{2}") && !colorCode.equals(candidateColor)) {
                throw invalid("CRM 同码 SKU 的系列、型号或颜色与连接器成品资料不一致：" + itemCode);
            }
            String crmSkuId = required(candidate, "id");
            if (reportedSkuId != null && !reportedSkuId.equals(crmSkuId)) {
                throw invalid("同步台账的 CRM SKU ID 与主产品系列中的同码 SKU 不一致");
            }
            var result = new java.util.LinkedHashMap<String, Object>(Map.of("status", "existing", "skuId", crmSkuId,
                    "productSeriesId", seriesId, "organizationId", organizationId,
                    "crmBaseUrl", crm.target(), "seriesName", required(series, "seriesNameZh")));
            if (sku != null) {
                checkExistingCrmBinding(link, sku.id(), crmSkuId);
                rememberExternalReceipt(line, sku, required(link, "productId"), seriesId, crmSkuId);
                result.put("localSkuId", sku.id());
            }
            return result;
        } catch (CrmCatalogClient.Failure failure) {
            if (failure.retryable()) return waiting(failure.getMessage());
            throw new BusinessException(40901, failure.getMessage());
        }
    }

    private static void checkExistingCrmBinding(JsonNode link, long skuId, String crmSkuId) {
        String externalSkuId = Long.toString(skuId);
        for (var receipt : CrmCatalogReceipt.sync(link)) {
            if (externalSkuId.equals(receipt.externalSkuId()) && !crmSkuId.equals(receipt.crmSkuId())) {
                throw invalid("CRM 中的 PLM SKU ID 已关联其他 CRM SKU，请核对主绑定");
            }
            if (crmSkuId.equals(receipt.crmSkuId()) && !externalSkuId.equals(receipt.externalSkuId())) {
                throw invalid("CRM SKU ID 已关联其他 PLM 成品，请核对主绑定");
            }
        }
    }

    private void rememberExternalReceipt(CrmCatalogData.Product line, CrmCatalogData.Sku sku,
                                         String crmProductId, String seriesId, String crmSkuId) {
        store.withPairingSkuLock(() -> {
            var locked = data.lockPairingSkus(line, List.of(sku.id())).get(sku.id());
            if (locked == null || !sku.itemCode().equals(locked.itemCode())
                    || !sku.seriesCode().equals(locked.seriesCode()) || !sku.phoneId().equals(locked.phoneId())
                    || !sku.phoneCode().equals(locked.phoneCode()) || !sku.colorCode().equals(locked.colorCode())
                    || !data.formalSkuIds(line.id(), sku.itemCode()).equals(List.of(sku.id()))) {
                throw invalid("PLM 正式 SKU 身份已变化，请重新核验：" + sku.itemCode());
            }
        }, () -> {
            var link = store.product(line.id());
            if (link != null && (!crmProductId.equals(link.crmProductId()) || !seriesId.equals(link.seriesId()))) {
                throw invalid("PLM 已绑定的 CRM 主产品系列与同步回执不一致");
            }
            store.rememberProduct(line.id(), crmProductId, seriesId,
                    com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode());
            store.rememberScope(line.id(), crmProductId, "PRIMARY");
            store.rememberExternalReceipt(line.id(), sku.id(), sku.itemCode(), crmSkuId);

            String externalSkuId = Long.toString(sku.id());
            var response = crm.bindSkus(Map.of("externalSystem", CrmCatalogClient.SYSTEM,
                    "externalProductId", Long.toString(line.id()), "mappings",
                    List.of(Map.of("externalSkuId", externalSkuId, "crmSkuId", crmSkuId))));
            var mappings = response.path("mappings");
            if (!seriesId.equals(response.path("productSeriesId").asText()) || !mappings.isArray()
                    || mappings.size() != 1 || !externalSkuId.equals(mappings.get(0).path("externalSkuId").asText())
                    || !crmSkuId.equals(mappings.get(0).path("crmSkuId").asText())) {
                throw new CrmCatalogClient.Failure("CRM SKU 关联回执不完整，请重试核验", true, false);
            }
        });
    }

    private String expectedSeriesCode(String productSpecificCode, String itemCode) {
        var codeGenerator = new ProductBusinessCodeGenerator();
        var parts = codeGenerator.parseProductStateCode(itemCode);
        if (!productSpecificCode.equals(parts.productSpecificCode())) {
            throw invalid("CRM 同步成品码与 PLM 产品特定码不一致：" + itemCode);
        }
        return codeGenerator.generateProductLineCode(productSpecificCode, parts.operationCode());
    }

    /** Prepare a connector-owned upsert without creating a formal PLM SKU. */
    public Map<String, Object> prepareExternal(long productLineId, String itemCode,
                                                String productSpecificCode, String phoneModelCode,
                                                String colorCode, String productName, String brandName,
                                                String modelName, String colorName) {
        var current = reconcileExternal(productLineId, itemCode, productSpecificCode, phoneModelCode,
                colorCode, productName, brandName, modelName, colorName);
        if (!"missing".equals(current.get("status"))) return current;

        String seriesId;
        String organizationId;
        try {
            var link = crm.result(productLineId);
            if (link.isNull()) return waiting("等待 PLM 创建或绑定 CRM 产品系列");
            seriesId = required(link, "productSeriesId");
            var series = crm.series(seriesId);
            if (!expectedSeriesCode(productSpecificCode, itemCode).equals(required(series, "seriesCode"))) {
                throw invalid("CRM 系列编码与本次成品编码的产品和工序段不一致，请核对产品关联");
            }
            organizationId = required(series, "organizationId");
        } catch (CrmCatalogClient.Failure failure) {
            if (failure.retryable()) return waiting(failure.getMessage());
            throw new BusinessException(40901, failure.getMessage());
        }

        var lease = writes.claim(CrmOrdinarySkuIdentity.organizationKey(crm,
                crm.series(seriesId)), List.of(itemCode), true);
        boolean keepPermit = false;
        boolean outcomeKnown = true;
        try {
            current = reconcileExternal(productLineId, itemCode, productSpecificCode, phoneModelCode,
                    colorCode, productName, brandName, modelName, colorName);
            if ("existing".equals(current.get("status"))) {
                writes.finishConnector(lease.token(), true);
                return current;
            }
            if (!"missing".equals(current.get("status"))) return current;
            if (lease.needsReadBack().contains(itemCode)) {
                outcomeKnown = false;
                throw CrmSkuWriteCoordinator.unresolved(itemCode);
            }
            var payload = Map.of("itemCode", itemCode, "productName", productName,
                    "brandName", brandName, "modelName", modelName, "colorName", colorName);
            var response = new java.util.LinkedHashMap<String, Object>();
            response.put("status", "ready");
            response.put("permit", lease.token());
            response.put("payload", payload);
            response.put("productSeriesId", seriesId);
            response.put("organizationId", organizationId);
            response.put("crmBaseUrl", crm.target());
            keepPermit = true;
            return response;
        } finally {
            if (!keepPermit) writes.finishConnector(lease.token(), outcomeKnown);
        }
    }

    public Map<String, Object> prepare(long productId, long skuId, String itemCode) {
        var sku = data.connectorSku(data.product(productId), skuId, itemCode);
        if (!crm.configured()) return waiting("等待 PLM 配置 CRM 目录连接");
        try {
            var link = crm.result(productId);
            if (link.isNull()) return waiting("等待 PLM 创建或绑定 CRM 产品系列");
            var localLink = store.product(productId);
            String seriesId = required(link, "productSeriesId");
            if (localLink != null && !localLink.seriesId().equals(seriesId)) {
                throw invalid("CRM 产品系列的既有关联已变化，请核对");
            }
            var series = crm.series(seriesId);
            if (!seriesId.equals(required(series, "id"))) throw invalid("CRM 产品系列身份已变化");
            String name = required(series, "seriesNameZh");
            String organization = required(series, "organizationId");
            var lease = writes.claim(CrmOrdinarySkuIdentity.organizationKey(crm, series), List.of(itemCode), true);
            boolean keepPermit = false;
            try {
                var candidates = CrmOrdinarySkuIdentity.seriesSkus(crm, seriesId);
                var models = CrmOrdinarySkuIdentity.modelsByCode(crm.models());
                var model = CrmOrdinarySkuIdentity.model(models, sku.phoneCode());
                var match = CrmOrdinarySkuIdentity.uniqueMatch(candidates, sku, series, model);
                if (match != null) {
                    writes.verified(lease, itemCode);
                    return Map.of("status", "existing", "skuId", required(match, "id"),
                            "productSeriesId", seriesId, "organizationId", organization, "crmBaseUrl", crm.target(),
                            "seriesName", name);
                }
                if (lease.needsReadBack().contains(itemCode)) throw CrmSkuWriteCoordinator.unresolved(itemCode);
                if (!sku.seriesCode().equals(series.path("seriesCode").asText())) {
                    throw invalid("CRM 系列前缀与待建档普通成品码不一致：" + itemCode);
                }
                String brandName = model == null ? sku.brandName() : model.path("brandName").asText(sku.brandName());
                String modelName = sku.phoneName();
                if (brandName == null || brandName.isBlank() || modelName == null || modelName.isBlank()
                        || sku.colorName().isBlank()) throw invalid("PLM 成品缺少品牌、型号或颜色名称：" + itemCode);
                // The SKU endpoint looks up an existing CRM model by its registered name and brand.
                String modelLookupName = model == null ? modelName : required(model, "modelName");
                var payload = Map.of("itemCode", itemCode, "productName", name, "brandName", brandName,
                        "modelName", modelLookupName, "colorName", sku.colorName());
                var response = Map.<String, Object>of("status", "ready", "permit", lease.token(),
                        "payload", payload, "productSeriesId", seriesId, "organizationId", organization,
                        "crmBaseUrl", crm.target(), "seriesName", name);
                keepPermit = true;
                return response;
            } finally {
                if (!keepPermit) writes.release(lease.token());
            }
        } catch (CrmCatalogClient.Failure failure) {
            if (failure.retryable()) return waiting(failure.getMessage());
            throw new BusinessException(40901, failure.getMessage());
        }
    }

    public Map<String, Object> begin(UUID permit) {
        if (permit == null) throw invalid("缺少 CRM 建档许可");
        try {
            writes.beginConnector(permit);
            return Map.of("started", true);
        } catch (CrmCatalogClient.Failure failure) {
            throw new BusinessException(50301, failure.getMessage());
        }
    }

    public Map<String, Object> finish(UUID permit, boolean outcomeKnown) {
        if (permit == null) throw invalid("缺少 CRM 建档许可");
        writes.finishConnector(permit, outcomeKnown);
        return Map.of("recorded", true);
    }

    private static Map<String, Object> waiting(String reason) {
        return Map.of("status", "waiting", "reason", reason);
    }
}
