package com.yuewei.plm.module.integration.crm.catalog;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yuewei.plm.common.exception.BusinessException;
import com.yuewei.plm.module.integration.crm.productlisting.CrmProductListingClient;
import com.yuewei.plm.module.integration.crm.productlisting.CrmProductListingPhotos;
import com.yuewei.plm.module.integration.crm.productlisting.CrmProductListingProperties;
import com.yuewei.plm.module.integration.crm.productlisting.CrmListingPublication;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import static com.yuewei.plm.module.partner.PartnerValues.maps;
import static com.yuewei.plm.module.partner.PartnerValues.number;
import static com.yuewei.plm.module.partner.PartnerValues.text;

@Component
@RequiredArgsConstructor
class CrmPartnerProductListingClient implements CrmProductListingClient {
    private final CrmCatalogClient crm;
    private final CrmProductListingPhotos photos;
    private final CrmProductListingProperties properties;
    private final ObjectMapper json;

    @Override
    public boolean ready() {
        return crm.configured() && photos.configured();
    }

    private record Target(String productId, String seriesId, JsonNode series, JsonNode config, List<JsonNode> skus) {}

    @Override
    public JsonNode catalog() {
        try {
            return crm.catalog();
        } catch (CrmCatalogClient.Failure failure) {
            throw transportFailure(failure, "CRM 规格模板暂不可读取");
        }
    }

    @Override
    public JsonNode candidates(String keyword, int page) {
        try {
            return crm.candidates(keyword, page);
        } catch (CrmCatalogClient.Failure failure) {
            throw transportFailure(failure, "CRM 商品清单暂不可读取");
        }
    }

    @Override
    public Map<String, Object> publicationTarget(long productId, CrmListingPublication.Target selected) {
        String externalId = externalProductId(productId);
        try {
            var target = target(externalId, crm.result(externalId), selected);
            if (target == null) return Map.of();
            var skuOptions = new ArrayList<ObjectNode>();
            for (var sku : target.skus()) {
                var option = json.createObjectNode().put("itemCode", sku.path("itemCode").asText())
                        .put("version", sku.path("version").asText("")).put("comboName", sku.path("comboName").asText(""))
                        .put("moldStatus", sku.path("moldStatus").asText(""));
                if (sku.path("basePrice").isNumber() && sku.path("basePrice").decimalValue().signum() > 0) {
                    option.set("basePrice", sku.get("basePrice"));
                }
                option.set("specValues", readObject(sku.path("specValues")));
                skuOptions.add(option);
            }
            return Map.of("crmProductId", target.productId(), "productSeriesId", target.seriesId(),
                    "productName", target.series().path("seriesNameZh").asText(), "catalog", target.config(),
                    "hasVersion", target.series().path("hasVersion").asBoolean(), "skus", skuOptions);
        } catch (CrmCatalogClient.Failure failure) {
            throw transportFailure(failure, "CRM 商品规格暂不可读取");
        }
    }

    @Override
    public PublicationReceipt publish(Delivery delivery, Map<String, Object> product, List<Map<String, Object>> skus,
                                      CrmListingPublication publication, String previouslyAcceptedProductId) {
        String externalId = externalProductId(delivery);
        try {
            var prior = crm.result(externalId);
            if (!previouslyAcceptedProductId.isBlank()) {
                productId(prior, externalId, previouslyAcceptedProductId);
                if (!"ACTIVE".equals(prior.path("desiredStatus").asText())) {
                    throw new DeliveryException(false, "CRM 商品已经调整启用状态，请重新核对上架资料");
                }
                var retryTarget = publication == null ? null : target(externalId, prior, null);
                boolean dynamicRetry = publication != null && "PLM_DYNAMIC".equalsIgnoreCase(text(publication.catalogMode()));
                var retryOrder = publication == null || dynamicRetry ? List.<String>of()
                        : validatePartnerCodeTemplate(publicationTemplate(retryTarget, publication), publication);
                var receipt = publicationReceipt(prior, externalId, previouslyAcceptedProductId, skus, publication,
                        retryOrder);
                if (receipt.skus().values().stream().allMatch(SkuReceipt::listed)) return receipt;
                var selectedSkuIds = receipt.skus().values().stream().map(SkuReceipt::crmSkuId).collect(Collectors.toSet());
                requireSafePublicationScope(retryTarget == null ? target(externalId, prior, null) : retryTarget,
                        selectedSkuIds, true);
                return publicationReceipt(crm.retry(externalId), externalId, previouslyAcceptedProductId, skus,
                        publication, retryOrder);
            }

            var target = target(externalId, prior, publication.target());
            boolean dynamic = "PLM_DYNAMIC".equalsIgnoreCase(text(publication.catalogMode()));
            var template = dynamic ? json.valueToTree(publication.templateDefinition() == null ? Map.of() : publication.templateDefinition())
                    : publicationTemplate(target, publication);
            var codeGroupOrder = dynamic ? List.<String>of() : validatePartnerCodeTemplate(template, publication);
            var command = publicationCommand(delivery, product, publication, target, template);
            var rows = command.putArray("skus");
            Map<String, CrmCatalogClient.ColorTranslations> namedColors = null;
            boolean combo = template.path("legacyCombo").asBoolean();
            var phonesByCode = template.path("legacyPhone").asBoolean()
                    ? CrmOrdinarySkuIdentity.modelsByCode(crm.models()) : Map.<String, JsonNode>of();
            var mappings = new ArrayList<Map<String,String>>();
            var existingSkuIds = new HashSet<String>();
            var selectedCodes = new HashSet<String>();
            for (var sku : skus) {
                var input = publication.skus().get(localSkuKey(sku));
                String partnerCode = dynamic ? text(input == null ? "" : input.itemCode()) : expectedPartnerCode(input, codeGroupOrder);
                String code = partnerCode.isBlank() ? text(sku.get("skuCode")) : partnerCode;
                if (!selectedCodes.add(code.toUpperCase(Locale.ROOT))) {
                    throw new DeliveryException(false, "本次选择生成了重复货号 " + code + "，请核对合作款式、手机型号和颜色");
                }
                var row = publicationSku(sku, input, template, phonesByCode, publication.sales().mold());
                var saved = existingSku(prior, target, row, template, mappings, codeGroupOrder);
                if (!row.has("basePrice") && (saved == null || !saved.path("basePrice").isNumber()
                        || saved.path("basePrice").decimalValue().signum() <= 0)) {
                    throw new DeliveryException(false, "请为 SKU " + code + " 填写本次销售价");
                }
                if (saved != null) {
                    existingSkuIds.add(saved.path("id").asText());
                    if (!dynamic && row.path("codeGroupValues").isMissingNode()) row.remove("itemCode");
                    row.remove(List.of("productName", "phoneModelId", "phoneBrandId", "colorCode", "colorNameZh"));
                } else if (!dynamic && !combo && row.path("colorCode").asText().matches("[0-9]{2}")) {
                    if (namedColors == null) namedColors = crm.colorTranslationsByCode();
                    addColorTranslations(row, row.path("colorCode").asText(), namedColors);
                }
                rows.add(row);
            }
            if (target != null) requireSafePublicationScope(target, existingSkuIds, false);
            if (target != null && prior.isNull()) {
                var bound = crm.bindProduct(Map.of("externalSystem", CrmCatalogClient.SYSTEM,
                        "externalProductId", externalId, "crmProductId", target.productId()));
                if (!target.productId().equals(bound.path("crmProductId").asText())
                        || !target.seriesId().equals(bound.path("productSeriesId").asText())) {
                    throw new DeliveryException(false, "CRM 商品绑定回执与选中的商品不一致");
                }
            }
            if (!mappings.isEmpty()) crm.bindSkus(Map.of("externalSystem", CrmCatalogClient.SYSTEM,
                    "externalProductId", externalId, "mappings", mappings));
            return publicationReceipt(crm.sync(command), externalId, target == null ? "" : target.productId(), skus,
                    publication, codeGroupOrder);
        } catch (CrmCatalogClient.Failure failure) {
            throw transportFailure(failure, "CRM 拒绝上架，请核对所选模板、SKU 规格、售价或商品关联");
        }
    }

    private static void requireSafePublicationScope(Target target, Set<String> selectedSkuIds, boolean retrying) {
        boolean seriesActive = "ACTIVE".equals(target.series().path("status").asText());
        var activeSkus = target.skus().stream().filter(row -> "ACTIVE".equals(row.path("status").asText())).toList();
        if (retrying) {
            var activeIds = activeSkus.stream().map(row -> row.path("id").asText()).collect(Collectors.toSet());
            if (!seriesActive || !activeIds.containsAll(selectedSkuIds)) {
                throw new DeliveryException(false, "CRM 商品或所选 SKU 已调整启用状态，请重新核对上架资料");
            }
        }
        // CRM sends the whole series to the shop, including other active SKUs.
        boolean seriesVisible = seriesActive && (retrying || "SYNCED".equals(target.series().path("syncStatus").asText()));
        for (var sku : activeSkus) {
            if (!selectedSkuIds.contains(sku.path("id").asText())
                    && (!seriesVisible || !"SYNCED".equals(sku.path("syncStatus").asText()))) {
                throw new DeliveryException(false, "CRM 商品包含本次未选且未确认上架的启用 SKU "
                        + sku.path("itemCode").asText(sku.path("id").asText()) + "，请先核对上架范围");
            }
        }
    }

    private Target target(String externalId, JsonNode prior, CrmListingPublication.Target selected) {
        if (prior.isNull() && selected == null) return null;
        String productId = prior.isNull() ? selected.crmProductId() : productId(prior, externalId, "");
        String seriesId = prior.isNull() ? selected.productSeriesId() : prior.path("productSeriesId").asText();
        if (selected != null && (!productId.equals(selected.crmProductId()) || !seriesId.equals(selected.productSeriesId()))) {
            throw new DeliveryException(false, "合作商品已经关联其他 CRM 商品，请刷新后核对");
        }
        if (prior.isNull()) requireAvailableCandidate(externalId, selected);
        var series = crm.series(seriesId);
        if (!seriesId.equals(series.path("id").asText()) || series.path("organizationId").asText().isBlank()) {
            throw new DeliveryException(false, "CRM 商品系列待核对");
        }
        return new Target(productId, seriesId, series, readObject(series.path("catalogConfig")),
                CrmOrdinarySkuIdentity.seriesSkus(crm, seriesId));
    }

    private void requireAvailableCandidate(String externalId, CrmListingPublication.Target selection) {
        long inspected = 0;
        for (int page = 1; ; page++) {
            var candidates = crm.candidates(selection.productName(), page);
            var rows = candidates.path("records");
            if (!rows.isArray()) throw new DeliveryException(true, "CRM 商品清单待核对");
            for (var row : rows) {
                if (!selection.crmProductId().equals(row.path("crmProductId").asText())
                        || !selection.productSeriesId().equals(row.path("productSeriesId").asText())) continue;
                String bound = row.path("externalProductId").asText("");
                if (!bound.isBlank() && !externalId.equals(bound)) {
                    throw new DeliveryException(false, "选择的 CRM 商品已绑定其他 PLM 商品");
                }
                return;
            }
            inspected += rows.size();
            if (rows.isEmpty() || inspected >= candidates.path("total").asLong()) {
                throw new DeliveryException(false, "选择的 CRM 商品已经变化，请重新搜索绑定");
            }
        }
    }

    private JsonNode publicationTemplate(Target target, CrmListingPublication input) {
        if (target != null) {
            var current = target.config().path("template");
            if (!input.templateId().equals(current.path("id").asText())
                    || input.templateRevision() != current.path("revision").asInt()) {
                throw new DeliveryException(false, "CRM 商品的规格模板已变化，请刷新后重新选择 SKU");
            }
            return current;
        }
        for (var definition : crm.catalog()) {
            if ("SPEC_TEMPLATE".equals(definition.path("kind").asText()) && input.templateId().equals(definition.path("id").asText())
                    && input.templateRevision() == definition.path("revision").asInt() && definition.path("active").asBoolean(true)) {
                return definition;
            }
        }
        throw new DeliveryException(false, "CRM 规格模板已变化或停用，请重新选择");
    }

    private ObjectNode publicationCommand(Delivery delivery, Map<String,Object> product, CrmListingPublication input,
                                          Target target, JsonNode template) {
        if (input.sales().orderModes().stream().anyMatch(mode -> !CrmCatalogWorkflow.orderModeAvailable(mode, input.hasVersion()))) {
            throw new DeliveryException(false, "请核对所选下单方式与打印／版本设置");
        }
        if (target == null && template.path("legacyCombo").asBoolean()) {
            throw new DeliveryException(false, "请先在 CRM 配好商品套餐，再绑定该商品上架");
        }
        var request = command(externalProductId(delivery)).put("action", "PUBLISH").put("hasVersion", input.hasVersion());
        var images = photos.urls(delivery.taskId(), maps(product.get("photos")));
        request.put("mainImage", images.get(0)).put("images", String.join(",", images));
        if (target == null || input.updateProductTranslations()) {
            request.put("name", text(product.get("name")))
                    .put("seriesNameEn", text(product.get("nameEn")))
                    .put("seriesNameEs", text(product.get("nameEs")))
                    .put("descriptionZh", text(product.getOrDefault("descriptionZh", product.get("introduction"))))
                    .put("descriptionEn", text(product.get("descriptionEn")))
                    .put("descriptionEs", text(product.get("descriptionEs")));
        }
        var catalog = request.putObject("catalog").put("source", input.source());
        if ("PLM_DYNAMIC".equalsIgnoreCase(text(input.catalogMode()))) {
            catalog.put("mode", "PLM_DYNAMIC").put("templateOrigin", "PLM").put("codeGeneration", "PLM_SUPPLIED")
                    .put("plmTemplateId", text(input.templateId())).put("plmTemplateRevision", input.templateRevision())
                    .put("templateHash", text(input.templateHash()));
            catalog.set("templateDefinition", json.valueToTree(input.templateDefinition() == null ? Map.of() : input.templateDefinition()));
            catalog.set("codingRule", json.valueToTree(input.codingRule() == null ? Map.of() : input.codingRule()));
        } else if (target == null) catalog.put("templateId", input.templateId()).put("templateRevision", input.templateRevision());
        catalog.set("supplierIds", json.valueToTree(input.supplierIds()));
        catalog.set("tagIds", json.valueToTree(input.tagIds()));
        var sales = catalog.putObject("sales").put("mold", input.sales().mold())
                .put("production", "SELF_DEVELOPED".equals(input.source()) && input.sales().production())
                .put("printing", input.hasVersion());
        sales.set("orderModes", json.valueToTree(input.sales().orderModes()));
        return request;
    }

    private List<String> validatePartnerCodeTemplate(JsonNode template, CrmListingPublication publication) {
        String error = "CRM 合作产品模板需按供应商简码、款式顺序号、手机型号、颜色配置四段自动编码规则和规格字段";
        if (template.path("legacyPhone").asBoolean() || !"AUTO".equals(template.path("codingMode").asText())) {
            throw new DeliveryException(false, error);
        }
        String ruleId = template.path("codingRuleId").asText("");
        if (ruleId.isBlank()) throw new DeliveryException(false, error);
        var definitions = crm.catalog();
        var rules = new ArrayList<JsonNode>();
        for (var definition : definitions) {
            if ("CODE_RULE".equals(definition.path("kind").asText()) && ruleId.equals(definition.path("id").asText())) {
                rules.add(definition);
            }
        }
        if (rules.size() != 1) throw new DeliveryException(false, error);
        var rule = rules.get(0);
        var parts = rule.path("parts");
        if (!rule.path("separator").asText("").isBlank() || !parts.isArray() || parts.size() != 4) {
            throw new DeliveryException(false, error);
        }
        List<String> expectedSources = List.of("", "", "PHONE_MODEL", "COLOR_ENCODING");
        var groupIds = new LinkedHashSet<String>();
        var groupOrder = new ArrayList<String>();
        for (int index = 0; index < parts.size(); index++) {
            var part = parts.get(index);
            String partId = part.path("id").asText("");
            String groupId = part.path("codeGroupId").asText("");
            if (!"CODE_GROUP".equals(part.path("source").asText()) || partId.isBlank() || groupId.isBlank()
                    || !groupIds.add(groupId)) throw new DeliveryException(false, error);
            groupOrder.add(groupId);
            String fieldId = template.path("codeBindings").path(partId).asText("");
            boolean seriesCodePart = false;
            for (var seriesPart : template.path("seriesCodeParts")) {
                if (partId.equals(seriesPart.asText())) seriesCodePart = true;
            }
            JsonNode boundField = null;
            for (var field : template.path("fields")) {
                if (fieldId.equals(field.path("id").asText()) && groupId.equals(field.path("codeGroupId").asText())) {
                    boundField = field;
                    break;
                }
            }
            if (index < 2 ? !seriesCodePart || !fieldId.isBlank()
                    : seriesCodePart || boundField == null || !"SELECT".equals(boundField.path("type").asText())) {
                throw new DeliveryException(false, error);
            }
            if (index == 2 && !boundField.path("groupable").asBoolean()) {
                throw new DeliveryException(false, "CRM 合作产品模板的型号规格需要启用分组");
            }
            if (index == 3 && !boundField.path("displayAsSwatch").asBoolean()) {
                throw new DeliveryException(false, "CRM 合作产品模板的颜色规格需要启用色板展示");
            }
            var groups = new ArrayList<JsonNode>();
            for (var definition : definitions) {
                if ("CODE_GROUP".equals(definition.path("kind").asText())
                        && groupId.equals(definition.path("id").asText())) groups.add(definition);
            }
            if (groups.size() != 1 || !expectedSources.get(index).equals(groups.get(0).path("masterSource").asText(""))) {
                throw new DeliveryException(false, error);
            }
        }
        var brandFields = new ArrayList<JsonNode>();
        for (var field : template.path("fields")) {
            if ("PHONE_BRAND".equals(field.path("valueSource").asText())) brandFields.add(field);
        }
        if (brandFields.size() != 1 || !"TEXT".equals(brandFields.get(0).path("type").asText())
                || !brandFields.get(0).path("required").asBoolean()
                || !brandFields.get(0).path("groupable").asBoolean()) {
            throw new DeliveryException(false, "CRM 合作产品模板需要一个必填且可分组的自动品牌规格");
        }
        if (publication.skus() == null || publication.skus().isEmpty()) throw new DeliveryException(false, error);
        for (var sku : publication.skus().values()) {
            var values = sku.codeGroupValues();
            if (values == null || values.size() != groupIds.size() || !values.keySet().equals(groupIds)
                    || values.values().stream().anyMatch(value -> value.code().isBlank() || value.name().isBlank())
                    || !validPartnerCode(values, parts)) {
                throw new DeliveryException(false, error);
            }
        }
        return List.copyOf(groupOrder);
    }

    private static boolean validPartnerCode(Map<String,CrmListingPublication.CodeGroupValue> values, JsonNode parts) {
        String[] patterns = {"[A-Z0-9_-]{1,32}", "[0-9]{3}", "[0-9]{4}", "[0-9]{2}"};
        for (int index = 0; index < parts.size(); index++) {
            String groupId = parts.get(index).path("codeGroupId").asText();
            var value = values.get(groupId);
            if (value == null || !value.code().strip().toUpperCase(Locale.ROOT).matches(patterns[index])) return false;
        }
        return true;
    }

    private static final Set<String> PHONE_FIELDS = Set.of("brandName", "modelName", "phoneModelId", "phoneBrandId",
            "colorCode", "colorShortCode", "colorNameZh", "colorNameEn", "colorNameEs", "comboName", "version", "moldStatus");

    private ObjectNode publicationSku(Map<String,Object> sku, CrmListingPublication.Sku input, JsonNode template,
                                      Map<String,JsonNode> phones, boolean moldRequired) {
        String itemCode = text(sku.get("skuCode"));
        if (input == null) throw new DeliveryException(false, "请确认 SKU " + itemCode + " 的上架规格");
        if (moldRequired && input.moldStatus() == null) throw new DeliveryException(false, "请为 SKU " + itemCode + " 填写开模状态");
        var row = json.createObjectNode().put("externalSkuId", externalSkuId(sku))
                .put("status", "ACTIVE").put("productName", text(sku.get("skuName")));
        boolean generatedPartnerCode=input.codeGroupValues()!=null&&!input.codeGroupValues().isEmpty();
        boolean dynamic = template.path("mode").asText("").equals("PLM_DYNAMIC") || input.itemCode() != null && !input.itemCode().isBlank();
        if (dynamic && text(input.itemCode()).isBlank()) throw new DeliveryException(false, "PLM 动态模式缺少完整货号 " + itemCode);
        row.put("itemCode", dynamic ? text(input.itemCode()) : generatedPartnerCode ? "" : itemCode);
        if (input.basePrice() != null) row.put("basePrice", input.basePrice());
        if (input.moldStatus() != null) row.put("moldStatus", input.moldStatus());
        if (!text(input.version()).isEmpty()) row.put("version", text(input.version()));
        if (!text(input.comboName()).isEmpty()) row.put("comboName", text(input.comboName()));
        boolean phone = template.path("legacyPhone").asBoolean();
        if (phone) {
            var model = phone(phones, text(sku.get("phoneModelCode")));
            row.put("phoneModelId", model.path("id").asText()).put("phoneBrandId", model.path("phoneBrandId").asText());
        }
        String colorCode = text(sku.get("colorCode"));
        if (!colorCode.isBlank()) row.put("colorCode", colorCode).put("colorNameZh", text(sku.get("color")));
        var specifications = row.putObject("specValues");
        var allowed = new HashSet<String>();
        for (var field : template.path("fields")) {
            String key = field.path("id").asText();
            // The legacy phone template carries the brand through phoneBrandId.  A
            // PLM-owned dynamic template may define brand as a real generic field,
            // so keep it in specValues for that mode.
            if (phone && "PHONE_BRAND".equals(field.path("valueSource").asText())) continue;
            if (phone && PHONE_FIELDS.contains(key)) {
                if (("comboName".equals(key) || "version".equals(key)) && field.path("required").asBoolean()
                        && row.path(key).asText().isBlank()) throw missingSpec(itemCode, field);
                continue;
            }
            if(input.codeGroupValues()!=null&&input.codeGroupValues().containsKey(field.path("codeGroupId").asText()))continue;
            allowed.add(key);
            String value = text(input.specValues().get(key));
            if (field.path("required").asBoolean() && value.isEmpty()) throw missingSpec(itemCode, field);
            if (!value.isEmpty()) specifications.put(key, value);
        }
        if (!allowed.containsAll(input.specValues().keySet())) {
            throw new DeliveryException(false, "SKU " + itemCode + " 的规格字段与所选模板不一致");
        }
        if (input.specValueLabels() != null && !input.specValueLabels().isEmpty()) {
            row.set("specValueLabels", json.valueToTree(input.specValueLabels()));
        }
        if(generatedPartnerCode) {
            var codeGroups=row.putObject("codeGroupValues");
            input.codeGroupValues().forEach((groupId,value)->codeGroups.putObject(groupId)
                    .put("code",value.code()).put("name",value.name()));
        }
        return row;
    }

    private static DeliveryException missingSpec(String code, JsonNode field) {
        return new DeliveryException(false, "SKU " + code + " 缺少必填规格 " + field.path("name").asText());
    }

    private JsonNode existingSku(JsonNode prior, Target target, ObjectNode row, JsonNode template,
                                 List<Map<String,String>> mappings, List<String> codeGroupOrder) {
        if (target == null) return null;
        String suppliedCode = row.path("itemCode").asText();
        String code = suppliedCode.isBlank() ? expectedPartnerCode(row.path("codeGroupValues"), codeGroupOrder) : suppliedCode;
        String external = row.path("externalSkuId").asText();
        boolean generatedPartnerCode = row.path("codeGroupValues").isObject()&&!row.path("codeGroupValues").isEmpty();
        boolean dynamic = "PLM_DYNAMIC".equalsIgnoreCase(template.path("mode").asText("")) || !row.path("itemCode").asText("").isBlank();
        var bound = skuReceipt(prior, external, code, generatedPartnerCode || dynamic);
        var sameCode = bound == null ? CrmOrdinarySkuIdentity.sameCode(target.skus(), code)
                : target.skus().stream().filter(sku -> bound.crmSkuId().equals(sku.path("id").asText())
                && (generatedPartnerCode || dynamic || code.equalsIgnoreCase(sku.path("itemCode").asText().strip()))).toList();
        if (bound != null && sameCode.isEmpty()) throw new DeliveryException(false, "CRM 已绑定 SKU 不再属于该商品，请核对");
        if (sameCode.isEmpty()) return null;
        if (sameCode.size() != 1) throw new DeliveryException(false, "CRM 同码 SKU 有多条记录，请人工核对 " + code);
        var match = sameCode.get(0);
        boolean sameIdentity;
        if (template.path("legacyPhone").asBoolean()) {
            String color = match.path("colorShortCode").asText("");
            if (color.isBlank() || template.path("legacyCombo").asBoolean()) color = match.path("colorCode").asText("");
            sameIdentity = row.path("phoneModelId").asText().equals(match.path("phoneModelId").asText())
                    && row.path("colorCode").asText().equals(color)
                    && row.path("version").asText("").equals(match.path("version").asText(""));
        } else if (bound == null) {
            var actual = readObject(match.path("specValues"));
            var expected = row.path("specValues");
            var generatedGroups = row.path("codeGroupValues");
            sameIdentity = true;
            for (var field : template.path("fields")) {
                if (template.path("legacyPhone").asBoolean()
                        && "PHONE_BRAND".equals(field.path("valueSource").asText())) continue;
                String key = field.path("id").asText();
                if (generatedGroups.has(field.path("codeGroupId").asText())) continue;
                if (!expected.path(key).asText("").strip().equals(actual.path(key).asText("").strip())) sameIdentity = false;
            }
        } else sameIdentity = true;
        if (!sameIdentity || !target.seriesId().equals(match.path("productSeriesId").asText())
                || !target.series().path("organizationId").asText().equals(match.path("organizationId").asText())
                || match.path("id").asText().isBlank()) {
            throw new DeliveryException(false, "CRM 同码 SKU 的商品或规格与本次选择不一致 " + code);
        }
        if (bound == null) mappings.add(Map.of("externalSkuId", external, "crmSkuId", match.path("id").asText()));
        return match;
    }

    private PublicationReceipt publicationReceipt(JsonNode receipt, String externalId, String expected,
                                                   List<Map<String,Object>> selected, CrmListingPublication publication,
                                                   List<String> codeGroupOrder) {
        String productId = productId(receipt, externalId, expected);
        var acknowledgements = new LinkedHashMap<Long,SkuReceipt>();
        for (var sku : selected) {
            long id = localSkuKey(sku);
            var input=publication==null?null:publication.skus().get(id);
            String expectedCode=expectedPartnerCode(input, codeGroupOrder);
            if(expectedCode.isBlank())expectedCode=text(sku.get("skuCode"));
            var accepted = skuReceipt(receipt, externalSkuId(sku), expectedCode);
            if (accepted == null) throw new DeliveryException(true, "CRM 暂未返回全部 SKU 的上架回执");
            acknowledgements.put(id, accepted);
        }
        String imageStatus=receipt.path("imageStatus").asText("").strip();
        var imageUrls=new ArrayList<String>();if(receipt.path("imageUrls").isArray())receipt.path("imageUrls").forEach(value->imageUrls.add(value.asText("")));
        if(publication!=null&&"PLM_DYNAMIC".equalsIgnoreCase(text(publication.catalogMode()))&&!
                "ACCEPTED".equalsIgnoreCase(imageStatus)) throw new DeliveryException(false,"IMAGE_NOT_ACCEPTED: CRM 未确认接收商品图片");
        return new PublicationReceipt(productId, acknowledgements, imageStatus, imageUrls);
    }

    private static String expectedPartnerCode(CrmListingPublication.Sku input, List<String> codeGroupOrder) {
        if (input != null && !text(input.itemCode()).isBlank()) return text(input.itemCode()).strip().toUpperCase(Locale.ROOT);
        if(input==null||input.codeGroupValues()==null||input.codeGroupValues().isEmpty())return "";
        if (codeGroupOrder == null || codeGroupOrder.isEmpty()) {
            return input.codeGroupValues().values().stream().map(CrmListingPublication.CodeGroupValue::code)
                    .map(value->value.strip().toUpperCase(Locale.ROOT)).collect(Collectors.joining());
        }
        return codeGroupOrder.stream().map(input.codeGroupValues()::get).filter(java.util.Objects::nonNull)
                .map(CrmListingPublication.CodeGroupValue::code)
                .map(value->value.strip().toUpperCase(Locale.ROOT)).collect(Collectors.joining());
    }

    private static String expectedPartnerCode(JsonNode values, List<String> codeGroupOrder) {
        if(values==null||!values.isObject())return "";
        if (codeGroupOrder != null && !codeGroupOrder.isEmpty()) {
            return codeGroupOrder.stream().map(values::path)
                    .map(value -> value.path("code").asText("").strip().toUpperCase(Locale.ROOT))
                    .filter(code -> !code.isBlank()).collect(Collectors.joining());
        }
        var codes=new ArrayList<String>();
        values.fields().forEachRemaining(entry->{
            String code=entry.getValue().path("code").asText("").strip().toUpperCase(Locale.ROOT);
            if(!code.isBlank())codes.add(code);
        });
        return String.join("",codes);
    }

    private JsonNode readObject(JsonNode value) {
        if (value.isObject()) return value;
        try {
            var parsed = json.readTree(value.asText("{}"));
            if (parsed != null && parsed.isObject()) return parsed;
        } catch (com.fasterxml.jackson.core.JsonProcessingException invalid) {
            throw new DeliveryException(false, "CRM 商品规格配置无法读取，请核对");
        }
        return json.createObjectNode();
    }

    @Override
    public String upsertProduct(Delivery delivery, Map<String, Object> product) {
        String externalProductId = externalProductId(delivery);
        try {
            var previous = crm.result(externalProductId);
            String previousId = previous.isNull() ? "" : productId(previous, externalProductId, "");
            var images = photos.urls(delivery.taskId(), maps(product.get("photos")));
            var request = command(externalProductId).put("name", text(product.get("name")))
                    .put("seriesNameEn", text(product.get("nameEn")))
                    .put("seriesNameEs", text(product.get("nameEs")))
                    .put("descriptionZh", text(product.getOrDefault("descriptionZh", product.get("introduction"))))
                    .put("descriptionEn", text(product.get("descriptionEn")))
                    .put("descriptionEs", text(product.get("descriptionEs")))
                    .put("mainImage", images.get(0)).put("images", String.join(",", images));
            if (previousId.isBlank()) {
                var template = phoneTemplate();
                var catalog = request.put("hasVersion", false).putObject("catalog")
                        .put("source", "EXTERNAL_PURCHASE").put("templateId", template.path("id").asText());
                if (template.path("revision").isIntegralNumber()) {
                    catalog.put("templateRevision", template.path("revision").asInt());
                }
                catalog.putObject("sales").put("mold", false).put("production", false).put("printing", false)
                        .putArray("orderModes").add("NO_PRINT");
            }
            return productId(crm.sync(request), externalProductId, previousId);
        } catch (CrmCatalogClient.Failure failure) {
            throw transportFailure(failure, "CRM 拒绝合作商品资料，请核对规格模板及商品资料");
        }
    }

    @Override
    public SkuReceipt upsertSku(Delivery delivery, String crmProductId, Map<String, Object> sku) {
        String externalProductId = externalProductId(delivery);
        String externalSkuId = externalSkuId(sku);
        String itemCode = text(sku.get("skuCode"));
        try {
            var prior = crm.result(externalProductId);
            productId(prior, externalProductId, crmProductId);
            var existing = skuReceipt(prior, externalSkuId, itemCode);
            if (existing != null) return existing;

            var model = phone(text(sku.get("phoneModelCode")));
            var request = command(externalProductId);
            var row = request.putArray("skus").addObject()
                    .put("externalSkuId", externalSkuId).put("itemCode", itemCode)
                    .put("productName", text(sku.get("skuName")))
                    .put("phoneModelId", model.path("id").asText()).put("phoneBrandId", model.path("phoneBrandId").asText())
                    .put("colorCode", text(sku.get("colorCode"))).put("colorNameZh", text(sku.get("color")))
                    .put("status", "INACTIVE").put("basePrice", 0);
            addColorTranslations(row, text(sku.get("colorCode")));

            var result = crm.sync(request);
            productId(result, externalProductId, crmProductId);
            var receipt = skuReceipt(result, externalSkuId, itemCode);
            if (receipt == null) throw new DeliveryException(true, "CRM 暂未确认该 SKU，请重试核对");
            return receipt;
        } catch (CrmCatalogClient.Failure failure) {
            throw transportFailure(failure, "CRM 拒绝该 SKU，请核对同码商品及规格资料");
        }
    }

    private JsonNode phoneTemplate() {
        String configuredId = properties.getTemplateId().strip();
        var candidates = new ArrayList<JsonNode>();
        for (var template : crm.catalog()) {
            if (!"SPEC_TEMPLATE".equals(template.path("kind").asText()) || template.path("id").asText().isBlank()
                    || !template.path("active").asBoolean(true) || !template.path("legacyPhone").asBoolean()
                    || template.path("legacyCombo").asBoolean() || template.path("hasVersion").asBoolean()) continue;
            if (configuredId.isBlank() || configuredId.equals(template.path("id").asText())) candidates.add(template);
        }
        if (candidates.size() == 1) return candidates.get(0);
        if (configuredId.isBlank()) {
            var standard = candidates.stream().filter(template -> "手机壳标准规格".equals(template.path("name").asText())).toList();
            if (standard.size() == 1) return standard.get(0);
        }
        throw new DeliveryException(false, "请为合作商品配置一套已启用的 CRM 手机壳标准规格模板");
    }

    private JsonNode phone(String code) {
        return phone(CrmOrdinarySkuIdentity.modelsByCode(crm.models()), code);
    }

    private static JsonNode phone(Map<String,JsonNode> models, String code) {
        if (!code.matches("[0-9]{4}")) throw new DeliveryException(false, "PLM 的手机型号缺少有效四位编码");
        JsonNode model;
        try {
            model = CrmOrdinarySkuIdentity.model(models, code);
        } catch (BusinessException invalid) {
            throw new DeliveryException(false, invalid.getMessage());
        }
        if (model == null || model.path("id").asText().isBlank() || model.path("phoneBrandId").asText().isBlank()) {
            throw new DeliveryException(false, "请先在 CRM 核对手机型号编码 " + code + " 及品牌资料");
        }
        return model;
    }

    private void addColorTranslations(ObjectNode row, String code) {
        if (!code.matches("[0-9]{2}")) return;
        addColorTranslations(row, code, crm.colorTranslationsByCode());
    }

    private static void addColorTranslations(ObjectNode row, String code, Map<String,CrmCatalogClient.ColorTranslations> colors) {
        if (!code.matches("[0-9]{2}")) return;
        var names = colors.get(code);
        if (names == null || names.english().isBlank() || names.spanish().isBlank()) {
            throw new DeliveryException(false, "请补齐 CRM 颜色编码 " + code + " 的英文和西语名称后重试");
        }
        row.put("colorNameEn", names.english()).put("colorNameEs", names.spanish());
    }

    private static String productId(JsonNode receipt, String externalId, String expectedId) {
        String id = receipt.path("productId").asText();
        if (id.isBlank() || id.length() > 255 || receipt.path("productSeriesId").asText().isBlank()
                || !"ACCEPTED".equals(receipt.path("acceptance").asText())
                || !CrmCatalogClient.SYSTEM.equals(receipt.path("externalSystem").asText())
                || !externalId.equals(receipt.path("externalProductId").asText())) {
            throw new DeliveryException(true, "CRM 商品建档回执待核对");
        }
        if (!expectedId.isBlank() && !expectedId.equals(id)) {
            throw new DeliveryException(false, "CRM 商品关联与任务已核实的商品不一致");
        }
        return id;
    }

    private static SkuReceipt skuReceipt(JsonNode receipt, String externalSkuId, String itemCode) {
        return skuReceipt(receipt, externalSkuId, itemCode, false);
    }

    private static SkuReceipt skuReceipt(JsonNode receipt, String externalSkuId, String itemCode,
                                         boolean allowCodeChange) {
        if (receipt.isNull()) return null;
        var rows = receipt.path("skus");
        if (!rows.isArray()) throw new DeliveryException(true, "CRM SKU 清单待核对");
        var matches = new ArrayList<JsonNode>();
        for (var row : rows) {
            if (externalSkuId.equals(row.path("externalSkuId").asText())) matches.add(row);
        }
        if (matches.isEmpty()) return null;
        var match = matches.get(0);
        String skuId = match.path("skuId").asText();
        String acceptedCode = match.path("itemCode").asText().strip().toUpperCase(Locale.ROOT);
        if (matches.size() != 1 || !allowCodeChange&&acceptedCode.isBlank()
                || !allowCodeChange&&!itemCode.isBlank()&&!itemCode.toUpperCase(Locale.ROOT).equals(acceptedCode)
                || skuId.isBlank() || skuId.length() > 255) {
            throw new DeliveryException(false, itemCode.isBlank()?"CRM 未返回最终 SKU 货号，请核对": "CRM 已有关联 SKU 的编码与 PLM 不一致，请核对");
        }
        boolean listed = "PUBLISHED".equals(receipt.path("publication").asText())
                && "ACTIVE".equals(match.path("status").asText()) && "SYNCED".equals(match.path("syncStatus").asText());
        return new SkuReceipt(skuId, listed, acceptedCode);
    }

    private ObjectNode command(String externalProductId) {
        return json.createObjectNode().put("externalSystem", CrmCatalogClient.SYSTEM)
                .put("externalProductId", externalProductId).put("action", "UPDATE");
    }

    private static String externalProductId(Delivery delivery) {
        return externalProductId(delivery.productId());
    }

    private static String externalProductId(long productId) {
        return "partner-" + productId;
    }

    private static String externalSkuId(Map<String,Object> sku) {
        long internalSkuId=number(sku.get("internalSkuId"));
        if(internalSkuId>0)return "partner-"+internalSkuId;
        long specId=number(sku.get("specId"));
        if(specId>0)return "partner-spec-"+specId;
        throw new DeliveryException(false,"合作规格缺少稳定的 CRM SKU 身份");
    }

    private static long localSkuKey(Map<String,Object> sku) {
        long specId=number(sku.get("specId"));
        return specId>0?specId:number(sku.get("internalSkuId"));
    }

    private static DeliveryException transportFailure(CrmCatalogClient.Failure failure, String rejection) {
        return failure.retryable() ? new DeliveryException(true) : new DeliveryException(false, rejection);
    }
}
