package com.yuewei.plm.module.integration.erp.catalog;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuewei.plm.common.exception.BusinessException;
import com.yuewei.plm.infrastructure.http.SafeHttpTransport;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

@Component
class ErpCatalogClient {
    private static final String METHOD = "/api/method/crm_integration.crm_integration.api.";
    private static final int MAX_RESPONSE_BYTES = 2 * 1024 * 1024;
    private final ErpCatalogProperties properties;
    private final ObjectMapper json;
    private final HttpClient http = SafeHttpTransport.client();

    ErpCatalogClient(ErpCatalogProperties properties, ObjectMapper json) {
        this.properties = properties;
        this.json = json;
    }

    boolean enabled() {
        return properties.isEnabled();
    }

    boolean configured() {
        try {
            baseUrl();
            return tokenPart(properties.getApiKey()) && tokenPart(properties.getApiSecret());
        } catch (IllegalArgumentException invalidUrl) {
            return false;
        }
    }

    String target() {
        if (!configured()) throw new BusinessException(40001, "ERPNext 站点地址或认证配置不完整");
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(baseUrl().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException(unavailable);
        }
    }

    /** Canonical site identity shared with both connectors' external-write leases. */
    String syncTarget() {
        if (!configured()) throw new BusinessException(40001, "ERPNext 站点地址或认证配置不完整");
        return baseUrl();
    }

    Optional<Item> item(String code) {
        return exact(page("C9", "query_items", Map.of("item_code", code, "page_size", 2), this::readItem),
                code, Item::code, "C9");
    }

    Optional<Group> group(String name) {
        return exact(page("C10", "query_item_groups", Map.of("item_group", name, "page_size", 2), this::readGroup),
                name, Group::name, "C10");
    }

    Page<Group> groups(String keyword, String parent, Boolean branch, int page) {
        var filters = new LinkedHashMap<String, Object>();
        filters.put("page", page);
        filters.put("page_size", 30);
        if (!keyword.isBlank()) filters.put("keyword", keyword);
        if (parent != null) filters.put("parent_item_group", parent);
        if (branch != null) filters.put("is_group", branch ? 1 : 0);
        return page("C10", "query_item_groups", filters, this::readGroup);
    }

    Receipt createItem(ItemData item) {
        var fields = json.createObjectNode()
                .put("item_code", item.code())
                .put("item_name", item.label())
                .put("item_group", item.group())
                .put("stock_uom", item.unit());
        if (!item.specification().isEmpty()) fields.put("custom_specifications", item.specification());
        var message = request("C5", "create_item_from_crm", Map.of(), fields);
        return receipt("C5", message, "item_code", true);
    }

    Receipt updateItem(String currentName, ItemData item) {
        if (!enabled()) throw new BusinessException(40001, "ERP 主数据同步尚未启用");
        if (!configured()) throw new BusinessException(40001, "ERPNext 站点地址或认证配置不完整");
        var fields = json.createObjectNode()
                .put("item_code", item.code())
                .put("item_name", item.label())
                .put("item_group", item.group())
                .put("stock_uom", item.unit());
        if (!item.specification().isEmpty()) fields.put("custom_specifications", item.specification());
        URI uri = URI.create(baseUrl() + "/api/resource/Item/" + encode(currentName));
        var request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(8))
                .header("Accept", "application/json")
                .header("Content-Type", "application/json")
                .header("Authorization", "token " + properties.getApiKey() + ":" + properties.getApiSecret())
                .PUT(HttpRequest.BodyPublishers.ofString(fields.toString()));
        try {
            var response = http.send(request.build(), SafeHttpTransport.boundedBody(MAX_RESPONSE_BYTES));
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new ErpFailure("Item update", response.statusCode(), errorType(response.body()));
            }
            JsonNode root = json.readTree(response.body());
            JsonNode data = root == null ? null : root.path("data");
            String code = data == null ? "" : data.path("item_code").asText("");
            if (!item.code().equals(code)) throw failure("Item update");
            return new Receipt(code, false);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw failure("Item update");
        } catch (IOException transportFailure) {
            throw failure("Item update");
        }
    }

    Receipt createGroup(String name, String parent, boolean branch) {
        var fields = json.createObjectNode().put("item_group_name", name).put("is_group", branch ? 1 : 0);
        if (!parent.isEmpty()) fields.put("parent_item_group", parent);
        var message = request("C7", "create_item_group_from_crm", Map.of(), fields);
        return receipt("C7", message, "name", true);
    }

    Receipt updateGroup(String current, Map<String, String> fields) {
        var message = request("C8", "update_item_group_from_crm", Map.of(),
                Map.of("item_group", current, "group_data", fields));
        return receipt("C8", message, "name", false);
    }

    private <T> Page<T> page(String api, String method, Map<String, ?> filters, Function<JsonNode, T> decoder) {
        JsonNode message = request(api, method, filters, null);
        JsonNode data = message.path("data");
        JsonNode hasMore = message.path("has_more");
        if (!"success".equals(message.path("status").asText()) || !data.isArray() || !hasMore.isBoolean()
                || data.size() > (int) filters.get("page_size")) throw failure(api);
        JsonNode next = message.path("next_page");
        Integer nextPage = null;
        int current = filters.get("page") instanceof Integer number ? number : 1;
        if (hasMore.asBoolean()) {
            if (!next.isIntegralNumber() || !next.canConvertToInt() || next.asInt() != current + 1) throw failure(api);
            nextPage = next.asInt();
        } else if (!next.isNull()) {
            throw failure(api);
        }
        List<T> rows = new ArrayList<>();
        data.forEach(row -> rows.add(decoder.apply(row)));
        return new Page<>(List.copyOf(rows), nextPage);
    }

    private <T> Optional<T> exact(Page<T> page, String key, Function<T, String> identity, String api) {
        if (page.rows().isEmpty() && page.nextPage() == null) return Optional.empty();
        if (page.rows().size() != 1 || page.nextPage() != null
                || !key.equals(identity.apply(page.rows().get(0)))) {
            throw new BusinessException(40901, "ERP " + api + " 返回多条或原编码不同的记录，请核对身份");
        }
        return Optional.of(page.rows().get(0));
    }

    private static Receipt receipt(String api, JsonNode message, String key, boolean acceptExists) {
        String status = message.path("status").asText();
        if (!"success".equals(status) && !(acceptExists && "exists".equals(status))) throw failure(api);
        return new Receipt(required(api, message, key), "exists".equals(status));
    }

    private Item readItem(JsonNode row) {
        return new Item(required("C9", row, "name"), required("C9", row, "item_code"),
                required("C9", row, "item_name"), required("C9", row, "item_group"),
                required("C9", row, "stock_uom"), flag("C9", row, "disabled"),
                row.path("custom_specifications").asText(""));
    }

    private Group readGroup(JsonNode row) {
        return new Group(required("C10", row, "name"), row.path("parent_item_group").asText(""),
                flag("C10", row, "is_group"), row.path("creation").asText(""), row.path("modified").asText(""));
    }

    private JsonNode request(String api, String method, Map<String, ?> filters, Object body) {
        if (!enabled()) throw new BusinessException(40001, "ERP 主数据同步尚未启用");
        if (!configured()) throw new BusinessException(40001, "ERPNext 站点地址或认证配置不完整");
        String query = filters.entrySet().stream().map(it -> it.getKey() + "=" + encode(it.getValue().toString()))
                .collect(Collectors.joining("&"));
        URI uri = URI.create(baseUrl() + METHOD + method + (query.isEmpty() ? "" : "?" + query));
        var request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(8))
                .header("Accept", "application/json")
                .header("Authorization", "token " + properties.getApiKey() + ":" + properties.getApiSecret());
        try {
            if (body == null) request.GET();
            else request.header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
            var response = http.send(request.build(), SafeHttpTransport.boundedBody(MAX_RESPONSE_BYTES));
            int status = response.statusCode();
            if (status < 200 || status >= 300) throw new ErpFailure(api, status, errorType(response.body()));
            JsonNode root = json.readTree(response.body());
            if (root == null || !root.path("message").isObject()) throw failure(api);
            return root.get("message");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw failure(api);
        } catch (IOException transportFailure) {
            throw failure(api);
        }
    }

    private String errorType(byte[] body) {
        try {
            JsonNode root = json.readTree(body);
            String type = root == null ? "" : root.path("exc_type").asText("");
            return type.matches("[A-Za-z][A-Za-z0-9_.]{0,63}") ? type : "";
        } catch (IOException malformed) {
            return "";
        }
    }

    String baseUrl() {
        return SafeHttpTransport.endpoint(properties.getBaseUrl().strip()).toASCIIString().replaceAll("/+$", "");
    }

    private static boolean tokenPart(String value) {
        return value != null && !value.isEmpty() && value.chars().allMatch(c -> c > 32 && c < 127 && c != ':');
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private static boolean flag(String api, JsonNode row, String field) {
        JsonNode value = row.path(field);
        return switch (value.asText()) {
            case "1", "true" -> true;
            case "0", "false" -> false;
            default -> throw failure(api);
        };
    }

    private static String required(String api, JsonNode row, String field) {
        JsonNode value = row.path(field);
        if (!value.isTextual() || value.textValue().isBlank()) throw failure(api);
        return value.textValue();
    }

    private static ErpFailure failure(String api) {
        return new ErpFailure(api, 0, "");
    }

    record Page<T>(List<T> rows, Integer nextPage) {}
    record Group(String name, String parent, boolean branch, String created, String modified) {}
    record Item(String name, String code, String label, String group, String unit, boolean disabled, String specification) {}
    record ItemData(String code, String label, String group, String unit, String specification) {}
    record Receipt(String key, boolean exists) {}

    static final class ErpFailure extends RuntimeException {
        private final int status;
        private final String type;

        ErpFailure(String api, int status, String type) {
            super(status == 0 ? "ERP " + api + " 连接中断或响应无法核验"
                    : "ERP " + api + " 请求失败（HTTP " + status + (type.isEmpty() ? "" : " / " + type) + "）");
            this.status = status;
            this.type = type;
        }

        boolean retryable() {
            return status == 0 || status >= 500 || status == 408 || status == 429
                    || status == 409 || type.endsWith("DuplicateEntryError");
        }
    }
}
