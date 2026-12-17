package com.yuewei.plm.module.integration.erp.catalog;

import com.yuewei.plm.common.exception.BusinessException;
import com.yuewei.plm.common.util.ProductBusinessCodeGenerator;
import com.yuewei.plm.module.integration.dingtalk.service.UnifiedDingTalkCodingService;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

@Service
@RequiredArgsConstructor
public class DingTalkProductCodeCatalog {
    private static final String CONNECTOR_STOCK_UNIT = "个：pieza";
    private final ErpCatalogSources sources;
    private final UnifiedDingTalkCodingService coding;
    private final ProductBusinessCodeGenerator codes;
    private final ErpCatalogStore store;
    private final ErpCatalogClient erp;

    public List<Map<String, Object>> resolve(String modelName, String phoneModelCode,
                                             Long productLineId, String tipo) {
        if (!StringUtils.hasText(modelName) || phoneModelCode == null || !phoneModelCode.matches("[0-9]{4}")) {
            throw new BusinessException(40001, "请提供型号名称及四位 PLM 手机码");
        }
        Map<String, Object> line = coding.resolveProductLine(tipo, productLineId, null);
        long resolvedProductLineId = ((Number) line.get("productLineId")).longValue();
        String productSpecificCode = String.valueOf(line.get("productSpecificCode") == null
            ? "" : line.get("productSpecificCode"));
        if (!productSpecificCode.matches("[A-Z]{2}")) {
            throw new BusinessException(40001, "PLM 产品线缺少有效的产品特定编码");
        }
        List<Map<String, Object>> result = new ArrayList<>();
        append(result, ErpCatalogSources.Kind.FINISHED, phoneModelCode,
            resolvedProductLineId, productSpecificCode);
        append(result, ErpCatalogSources.Kind.SEMI_FINISHED, phoneModelCode,
            resolvedProductLineId, productSpecificCode);
        return List.copyOf(result);
    }

    private void append(List<Map<String, Object>> result, ErpCatalogSources.Kind kind,
                        String phoneModelCode, long productLineId, String productSpecificCode) {
        int offset = 0;
        while (true) {
            ErpCatalogSources.Slice slice = sources.search(kind, phoneModelCode, offset, 250, productLineId);
            for (ErpCatalogSources.Source row : slice.rows()) {
                var parts = codes.parseProductStateCode(row.code());
                if (!parts.productSpecificCode().equals(productSpecificCode)
                    || !parts.phoneModelCode().equals(phoneModelCode)) continue;
                Map<String, Object> item = item(row, productLineId);
                item.put("productName", row.group().label());
                item.put("productSpecificCode", productSpecificCode);
                item.put("operationCode", parts.operationCode());
                item.put("phoneModelCode", parts.phoneModelCode());
                item.put("colorCode", parts.colorCode());
                item.put("colorName", row.specification());
                item.put("finishedProduct", kind == ErpCatalogSources.Kind.FINISHED);
                if (kind == ErpCatalogSources.Kind.FINISHED) item.put("skuId", row.id());
                result.add(item);
            }
            if (!slice.hasMore()) break;
            offset += 250;
        }
    }

    public List<Map<String, Object>> molds(Map<String, Object> verified, Long requestedLine, String tipo) {
        if (!(verified.get("moldCodes") instanceof List<?> moldCodes) || moldCodes.isEmpty()) return List.of();
        Long lineId = verified.get("productLineId") instanceof Number id ? id.longValue() : requestedLine;
        var line = coding.resolveProductLine(tipo, lineId, null);
        long productId = ((Number) line.get("productLineId")).longValue();
        var items = new ArrayList<Map<String, Object>>();
        for (Object row : moldCodes) {
            String code = Objects.toString(row instanceof Map<?, ?> mold ? mold.get("code") : row, "");
            items.add(item(moldSource(code, line, productId), productId));
        }
        return List.copyOf(items);
    }

    private ErpCatalogSources.Source moldSource(String code, Map<String, Object> line, long productId) {
        var parts = codes.parseMoldCode(code, Objects.toString(line.get("productSpecificCode"), ""), List.of("10", "20"), null);
        var kind = ErpCatalogSources.Kind.MOLD;
        return sources.findProductionItem(kind, code, productId).orElseGet(() ->
                new ErpCatalogSources.Source(kind, "", code, sources.phoneFactoryName(parts.phoneModelCode()).orElse(""), "",
                        ProductBusinessCodeGenerator.moldPartType(parts.materialCode()),
                        new ErpCatalogSources.GroupSource("mold:" + productId + ":" + parts.materialCode(),
                                "M" + parts.productSpecificCode() + parts.materialCode(), Objects.toString(line.get("productName"), ""), false)));
    }

    public Map<String, Object> resolveErpItem(long productId, String kind, String code) {
        if (productId <= 0 || !StringUtils.hasText(code)) throw new BusinessException(40001, "请提供产品线及完整 ERP 物料编码");
        var itemKind = productionKind(kind);
        var source = itemKind == ErpCatalogSources.Kind.MOLD
                ? moldSource(code, coding.resolveProductLine(null, productId, null), productId)
                : sources.findProductionItem(itemKind, code, productId).orElse(null);
        if (source == null || source.label().isBlank()) return waiting("等待 PLM 提供物料及对应手机码的工厂简称");
        var resolved = item(source, productId);
        resolved.put("status", "ready");
        return resolved;
    }

    private Map<String, Object> item(ErpCatalogSources.Source source, long productId) {
        var result = new LinkedHashMap<String, Object>();
        result.put("code", source.code());
        result.put("label", source.label());
        result.put("erpItemName", source.label());
        result.put("sourceId", source.id());
        result.put("productLineId", productId);
        result.put("kind", source.kind().name().toLowerCase(Locale.ROOT));
        result.put("productGroupCode", source.group().code());
        result.put("erpStockUnit", unit(source));
        result.put("erpSpecification", source.specification().strip());
        if (erp.enabled() && erp.configured()) {
            result.put("erpBaseUrl", erp.baseUrl());
            store.groupBinding(erp.target(), source.group().key()).ifPresent(name -> result.put("erpItemGroup", name));
        }
        return result;
    }

    @Transactional(timeout = 90)
    public Map<String, Object> reconcile(long productId, String kind, String code, String targetSite, String groupName) {
        if (!erp.enabled() || !erp.configured()) return waiting("等待 PLM 配置 ERP 目录连接");
        if (!erp.baseUrl().equals(targetSite)) throw ErpCatalogService.conflict("连接器与 PLM 的 ERP 站点不一致");
        var itemKind = productionKind(kind);
        if (!StringUtils.hasText(code) || !StringUtils.hasText(groupName)) {
            throw new BusinessException(40001, "ERP 物料编码及分组不能为空");
        }
        String target = erp.target();
        store.lockTarget(target);
        var source = sources.findProductionItem(itemKind, code, productId).orElse(null);
        if (source == null) return waiting("等待 PLM 正式物料或模具档案");
        try {
            var actual = erp.item(code).orElse(null);
            if (actual == null) return waiting("等待 ERP 同码物料可查询");
            String boundGroup = store.groupBinding(target, source.group().key()).orElse("");
            if (!boundGroup.isEmpty() ? !boundGroup.equals(groupName)
                    : !groupName.toUpperCase(Locale.ROOT).startsWith(source.group().code())) {
                throw ErpCatalogService.conflict("ERP 分组与 PLM 分组对应关系不一致");
            }
            var group = erp.group(groupName).orElse(null);
            if (group == null || group.branch()) throw ErpCatalogService.conflict("ERP 物料组不存在或不是末级分组");
            var plan = new ErpCatalogPlan(ErpCatalogPlan.Action.LINK_ITEM, source, groupName, group.parent(),
                    false, unit(source), source.specification().strip(), group, actual.name());
            ErpCatalogService.requireItemMatch(actual, plan);
            if (!plan.specification().equals(actual.specification())) {
                throw ErpCatalogService.conflict("ERP 同码物料的规格与 PLM 不一致");
            }
            var binding = store.itemBinding(target, code).orElse(null);
            if (binding != null && !binding.awaitingResult()
                    && (!binding.verified() || !actual.name().equals(binding.name()) || !actual.code().equals(binding.code()))) {
                throw ErpCatalogService.conflict("ERP 同码物料的原身份已变化，请重新核对");
            }
            store.bindGroup(target, source.group().key(), groupName);
            store.bindItem(target, code, actual.code(), actual.name(), true);
            return Map.of("status", "linked", "itemCode", actual.code());
        } catch (ErpCatalogClient.ErpFailure failure) {
            if (failure.retryable()) return waiting(failure.getMessage());
            throw ErpCatalogService.conflict(failure.getMessage());
        }
    }

    private static String unit(ErpCatalogSources.Source source) {
        return StringUtils.hasText(source.unit()) ? source.unit().strip() : CONNECTOR_STOCK_UNIT;
    }

    private static ErpCatalogSources.Kind productionKind(String kind) {
        return switch (Objects.toString(kind, "")) {
            case "finished" -> ErpCatalogSources.Kind.FINISHED;
            case "semi_finished" -> ErpCatalogSources.Kind.SEMI_FINISHED;
            case "mold" -> ErpCatalogSources.Kind.MOLD;
            default -> throw new BusinessException(40001, "ERP 同步物料类型无效");
        };
    }

    private static Map<String, Object> waiting(String reason) {
        return Map.of("status", "waiting", "reason", reason);
    }
}
