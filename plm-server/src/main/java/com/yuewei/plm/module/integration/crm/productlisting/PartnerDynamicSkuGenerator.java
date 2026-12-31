package com.yuewei.plm.module.integration.crm.productlisting;

import java.util.*;
import static com.yuewei.plm.module.partner.PartnerValues.*;

/** Generates partner item codes from a frozen PLM template definition. */
final class PartnerDynamicSkuGenerator {
    private PartnerDynamicSkuGenerator() {}

    static Result generate(Map<String,Object> template, Map<String,Object> sku) {
        var rule = map(template.get("codingRule"));
        var rawParts = rule.get("parts");
        var parts = maps(rawParts);
        if (parts.isEmpty()) {
            parts = List.of(
                    Map.of("source", "SUPPLIER_CODE"),
                    Map.of("source", "STYLE_NUMBER"),
                    Map.of("source", "PHONE_MODEL_CODE"),
                    Map.of("source", "COLOR_CODE"));
        }
        String separator = text(rule.get("separator"));
        var code = new StringBuilder();
        for (var part : parts) {
            String source = text(part.getOrDefault("source", "FIELD"));
            String value = switch (source) {
                case "SUPPLIER_CODE" -> text(sku.get("supplierShortCode"));
                case "STYLE_NUMBER" -> text(sku.get("supplierStyleNumber"));
                case "PHONE_MODEL_CODE" -> text(sku.get("phoneModelCode"));
                case "COLOR_CODE" -> text(sku.get("colorCode"));
                case "LITERAL" -> text(part.get("literal"));
                case "FIELD" -> fieldCode(template, text(part.get("fieldId")), sku);
                default -> throw invalid("合作产品编码规则包含未知来源 " + source);
            };
            require(!value.isBlank(), "合作产品编码段缺少值：" + source);
            if ("COLOR_CODE".equals(source)) require(value.matches("[0-9]{2}"), "合作产品颜色编码必须为两位数字");
            String pattern = text(part.get("pattern"));
            if (!pattern.isBlank()) require(value.matches(pattern), "合作产品编码段格式无效：" + source);
            long length = number(part.getOrDefault("length", 0));
            if (length > 0) require(value.length() == length, "合作产品编码段长度无效：" + source);
            if (code.length() > 0) code.append(separator);
            code.append(value);
        }
        String itemCode = code.toString().toUpperCase(Locale.ROOT);
        require(itemCode.length() <= 255 && itemCode.matches("[A-Z0-9_-]+"), "合作产品完整货号格式无效");

        var values = new LinkedHashMap<String,String>();
        var labels = new LinkedHashMap<String,Map<String,String>>();
        var definition = map(template.get("definition"));
        var fields = maps(definition.get("fields"));
        if (fields.isEmpty()) fields = maps(template.get("fields"));
        for (var field : fields) {
            String id = required(field.get("id"), "合作规格字段编号");
            String role = text(field.get("role")).toUpperCase(Locale.ROOT);
            String source = text(field.getOrDefault("source", field.get("valueSource"))).toUpperCase(Locale.ROOT);
            String type = text(field.getOrDefault("type", "TEXT")).toUpperCase(Locale.ROOT);
            String value;
            if ("BRAND".equals(role) || "PHONE_BRAND".equals(source)) value = text(sku.get("phoneBrandName"));
            else if (modelField(role, source))
                value = "SELECT".equals(type) ? text(sku.get("phoneModelCode")) : text(sku.get("phoneModelName"));
            else if (colorField(role, source))
                value = "SELECT".equals(type) ? text(sku.get("colorCode")) : text(sku.get("colorNameZh"));
            else value = fieldText(sku.get(id), "zh");
            if (Boolean.TRUE.equals(field.get("required"))) require(!value.isBlank(), "合作规格缺少必填字段 " + text(field.get("name")));
            boolean dynamicSelect = "SELECT".equals(type) && dynamicField(role, source);
            var option = dynamicSelect ? null : selectOption(field, value, definition);
            if ("SELECT".equalsIgnoreCase(text(field.get("type"))) && !value.isBlank()) {
                if (!dynamicSelect) {
                    require(option != null, "合作规格字段 " + text(field.get("name")) + " 缺少对应选项");
                    value = text(option.getOrDefault("id", option.get("code")));
                    require(!value.isBlank(), "合作规格字段 " + text(field.get("name")) + " 选项缺少稳定编号");
                }
            }
            if (!value.isBlank()) values.put(id, value);
            var label = new LinkedHashMap<String,String>();
            if (option != null) {
                label.put("zh", text(option.getOrDefault("name", option.getOrDefault("nameZh", value))));
                label.put("en", text(option.getOrDefault("nameEn", option.getOrDefault("name", value))));
                label.put("es", text(option.getOrDefault("nameEs", option.getOrDefault("name", value))));
            } else if ("BRAND".equals(role) || "PHONE_BRAND".equals(source)) {
                label.put("zh", text(sku.getOrDefault("phoneBrandNameZh", sku.get("phoneBrandName"))));
                label.put("en", text(sku.get("phoneBrandNameEn")));
                label.put("es", text(sku.get("phoneBrandNameEs")));
            } else if (modelField(role, source)) {
                label.put("zh", text(sku.getOrDefault("phoneModelNameZh", sku.get("phoneModelName"))));
                label.put("en", text(sku.get("phoneModelNameEn")));
                label.put("es", text(sku.get("phoneModelNameEs")));
            } else if (colorField(role, source)) {
                label.put("zh", text(sku.get("colorNameZh")));
                label.put("en", text(sku.get("colorNameEn")));
                label.put("es", text(sku.get("colorNameEs")));
            } else {
                label.put("zh", fieldText(sku.get(id), "zh").isBlank() ? value : fieldText(sku.get(id), "zh"));
                label.put("en", fieldText(sku.get(id), "en"));
                label.put("es", fieldText(sku.get(id), "es"));
            }
            if ("TEXT".equalsIgnoreCase(text(field.get("type"))) && !value.isBlank()) {
                require(!text(label.get("zh")).isBlank() && !text(label.get("en")).isBlank() && !text(label.get("es")).isBlank(),
                        "合作规格字段 " + text(field.get("name")) + " 需要填写中文、英文和西语值");
            }
            labels.put(id, label);
        }
        return new Result(itemCode, values, labels);
    }

    private static Map<String,Object> selectOption(Map<String,Object> field, String value, Map<String,Object> definition) {
        if (value.isBlank() || !"SELECT".equalsIgnoreCase(text(field.get("type")))) return null;
        var options = maps(field.get("options"));
        if (options.isEmpty()) {
            String groupId = text(field.get("codeGroupId"));
            options = maps(definition.get("codeGroups")).stream()
                    .filter(group -> groupId.equals(text(group.get("id"))))
                    .findFirst().map(group -> maps(group.get("options"))).orElse(List.of());
        }
        return options.stream()
                .filter(candidate -> value.equals(text(candidate.get("id")))
                        || value.equals(text(candidate.get("code")))
                        || value.equals(text(candidate.get("name")))
                        || value.equals(text(candidate.get("nameEn")))
                        || value.equals(text(candidate.get("nameEs"))))
                .findFirst().orElse(null);
    }

    private static boolean dynamicField(String role, String source) {
        return brandField(role, source) || modelField(role, source) || colorField(role, source);
    }

    private static boolean brandField(String role, String source) {
        return "BRAND".equals(role) || "PHONE_BRAND".equals(source);
    }

    private static boolean modelField(String role, String source) {
        return "MODEL".equals(role) || Set.of("PHONE_MODEL", "PHONE_MODEL_CODE").contains(source);
    }

    private static boolean colorField(String role, String source) {
        return "COLOR".equals(role) || Set.of("COLOR", "COLOR_CODE", "COLOR_ENCODING").contains(source);
    }

    private static String fieldCode(Map<String,Object> template, String fieldId, Map<String,Object> sku) {
        var definition = map(template.get("definition"));
        var fields = maps(definition.get("fields"));
        if (fields.isEmpty()) fields = maps(template.get("fields"));
        var field = fields.stream().filter(candidate -> fieldId.equals(text(candidate.get("id")))).findFirst()
                .orElseThrow(() -> invalid("合作产品编码规则引用了不存在的规格字段 " + fieldId));
        String role = text(field.get("role")).toUpperCase(Locale.ROOT);
        String source = text(field.getOrDefault("source", field.get("valueSource"))).toUpperCase(Locale.ROOT);
        String value;
        if ("BRAND".equals(role) || "PHONE_BRAND".equals(source)) value = text(sku.get("phoneBrandName"));
        else if (modelField(role, source)) value = text(sku.get("phoneModelCode"));
        else if (colorField(role, source)) value = text(sku.get("colorCode"));
        else {
            Object raw = sku.get(fieldId);
            value = raw instanceof Map<?,?> ? fieldText(raw, "zh") : text(raw);
        }
        if ("SELECT".equalsIgnoreCase(text(field.get("type"))) && !value.isBlank() && !dynamicField(role, source)) {
            var option = selectOption(field, value, definition);
            require(option != null, "编码字段 " + text(field.get("name")) + " 的选项不属于当前模板");
            return text(option.getOrDefault("code", option.get("id")));
        }
        return value;
    }

    private static String fieldText(Object raw, String locale) {
        if (raw instanceof Map<?,?>) {
            var value = map(raw);
            return switch (locale) {
                case "zh" -> text(value.getOrDefault("zh", value.getOrDefault("nameZh", value.get("name"))));
                case "en" -> text(value.getOrDefault("en", value.get("nameEn")));
                case "es" -> text(value.getOrDefault("es", value.get("nameEs")));
                default -> "";
            };
        }
        return locale.equals("zh") ? text(raw) : "";
    }

    record Result(String itemCode, Map<String,String> values, Map<String,Map<String,String>> labels) {}
}
