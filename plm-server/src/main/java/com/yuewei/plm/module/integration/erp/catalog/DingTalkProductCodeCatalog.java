package com.yuewei.plm.module.integration.erp.catalog;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

/** Returns only product codes verified from PLM's formal product catalog. */
@Service
@RequiredArgsConstructor
public class DingTalkProductCodeCatalog {
    private final ErpCatalogSources sources;
    private final com.yuewei.plm.module.integration.dingtalk.service.UnifiedDingTalkCodingService coding;

    public List<Map<String, Object>> resolve(String modelName, String phoneModelCode,
                                             Long productLineId, String tipo) {
        if (!StringUtils.hasText(modelName) || phoneModelCode == null || !phoneModelCode.matches("[0-9]{4}")) {
            throw new com.yuewei.plm.common.exception.BusinessException(40001, "请提供型号名称及四位 PLM 手机码");
        }
        Map<String, Object> line = coding.resolveProductLine(tipo, productLineId, null);
        long resolvedProductLineId = ((Number) line.get("productLineId")).longValue();
        String productSpecificCode = String.valueOf(line.get("productSpecificCode") == null
            ? "" : line.get("productSpecificCode"));
        if (!productSpecificCode.matches("[A-Z]{2}")) {
            throw new com.yuewei.plm.common.exception.BusinessException(40001, "PLM 产品线缺少有效的产品特定编码");
        }
        List<Map<String, Object>> result = new ArrayList<>();
        append(result, ErpCatalogSources.Kind.FINISHED, modelName, phoneModelCode,
            resolvedProductLineId, productSpecificCode);
        append(result, ErpCatalogSources.Kind.SEMI_FINISHED, modelName, phoneModelCode,
            resolvedProductLineId, productSpecificCode);
        return List.copyOf(result);
    }

    private void append(List<Map<String, Object>> result, ErpCatalogSources.Kind kind,
                        String modelName, String phoneModelCode, long productLineId,
                        String productSpecificCode) {
        int offset = 0;
        while (offset < 5000) {
            ErpCatalogSources.Slice slice = sources.search(kind, modelName, offset, 250, productLineId);
            for (ErpCatalogSources.Source row : slice.rows()) {
                String code = row.code();
                if (code.length() != 13 || !code.substring(1, 3).equals(productSpecificCode)
                    || !code.substring(7, 11).equals(phoneModelCode)) continue;
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("code", code);
                item.put("label", row.label());
                item.put("productName", row.group() == null ? "" : row.group().label());
                item.put("productGroupCode", row.group() == null ? "" : row.group().code());
                item.put("productLineId", productLineId);
                item.put("productSpecificCode", productSpecificCode);
                item.put("operationCode", code.substring(3, 7));
                item.put("phoneModelCode", code.substring(7, 11));
                item.put("colorCode", code.substring(11, 13));
                item.put("colorName", row.specification());
                item.put("finishedProduct", kind == ErpCatalogSources.Kind.FINISHED);
                item.put("kind", kind.name().toLowerCase(java.util.Locale.ROOT));
                result.add(item);
            }
            if (!slice.hasMore()) break;
            offset += 250;
        }
    }
}
