package com.yuewei.plm.module.integration.erp.catalog;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

final class ErpCatalogTestSite implements AutoCloseable {
    static final String PREFIX = "/api/method/crm_integration.crm_integration.api.";
    private final ObjectMapper json = new ObjectMapper();
    private final HttpServer server;
    final Map<String, ObjectNode> groups = new TreeMap<>();
    final Map<String, ObjectNode> items = new TreeMap<>();
    final List<Call> calls = new ArrayList<>();
    volatile int unavailableCreates;
    volatile int rejectedCreates;
    volatile boolean loseCreateReply;
    volatile boolean loseRenameReply;
    volatile String nextItemCode;

    ErpCatalogTestSite() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handle);
        server.start();
    }

    ErpCatalogProperties properties() {
        var properties = new ErpCatalogProperties();
        properties.setEnabled(true);
        properties.setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort());
        properties.setApiKey("fixture-key");
        properties.setApiSecret("fixture-secret");
        return properties;
    }

    synchronized void group(String name, String parent, boolean branch) {
        groups.put(name, json.createObjectNode().put("name", name).put("item_group_name", name)
                .put("parent_item_group", parent).put("is_group", branch ? 1 : 0)
                .put("creation", "creation-" + name).put("modified", "v1"));
    }

    synchronized void item(String code, String label, String group, String unit) {
        items.put(code, json.createObjectNode().put("name", code).put("item_code", code)
                .put("item_name", label).put("item_group", group).put("stock_uom", unit).put("disabled", 0));
    }

    synchronized List<Call> calls(String method) {
        return calls.stream().filter(call -> call.method().equals(method)).toList();
    }

    private synchronized void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            String path = exchange.getRequestURI().getPath();
            byte[] bytes = exchange.getRequestBody().readAllBytes();
            JsonNode body = bytes.length == 0 ? null : json.readTree(bytes);
            var params = query(exchange.getRequestURI().getRawQuery());
            String method = path.startsWith(PREFIX) ? path.substring(PREFIX.length()) : "unknown";
            String auth = exchange.getRequestHeaders().getFirst("Authorization");
            calls.add(new Call(method, exchange.getRequestMethod(), auth, params, body));
            if (!"token fixture-key:fixture-secret".equals(auth)) {
                respond(exchange, 403, Map.of("exc_type", "AuthenticationError", "exception", "private fixture message"));
                return;
            }
            switch (method) {
                case "query_item_groups" -> page(exchange, groups, "item_group", params);
                case "query_items" -> page(exchange, items, "item_code", params);
                case "create_item_from_crm" -> createItem(exchange, body);
                case "create_item_group_from_crm" -> createGroup(exchange, body);
                case "update_item_group_from_crm" -> updateGroup(exchange, body);
                default -> respond(exchange, 404, Map.of("exc_type", "DoesNotExistError"));
            }
        }
    }

    private void page(HttpExchange exchange, Map<String, ObjectNode> source, String key, Map<String, String> params) throws IOException {
        var rows = source.values().stream().filter(row -> !params.containsKey(key)
                        || params.get(key).equals(row.path("name").asText()))
                .filter(row -> !params.containsKey("keyword") || row.path("name").asText().contains(params.get("keyword")))
                .filter(row -> !params.containsKey("is_group") || row.path("is_group").asText().equals(params.get("is_group")))
                .filter(row -> !params.containsKey("parent_item_group")
                        || row.path("parent_item_group").asText().equals(params.get("parent_item_group")))
                .toList();
        int page = Integer.parseInt(params.getOrDefault("page", "1"));
        int size = Integer.parseInt(params.getOrDefault("page_size", "20"));
        int end = Math.min(rows.size(), page * size);
        int start = Math.min(end, (page - 1) * size);
        boolean more = rows.size() > end;
        var message = json.createObjectNode().put("status", "success").put("has_more", more);
        message.set("data", json.valueToTree(rows.subList(start, end)));
        if (more) message.put("next_page", page + 1);
        else message.putNull("next_page");
        respond(exchange, 200, Map.of("message", message));
    }

    private void createItem(HttpExchange exchange, JsonNode body) throws IOException {
        if (rejectedCreates > 0) {
            rejectedCreates--;
            respond(exchange, 417, Map.of("exc_type", "ValidationError"));
            return;
        }
        if (unavailableCreates > 0) {
            unavailableCreates--;
            respond(exchange, 503, Map.of("exc_type", "OperationalError"));
            return;
        }
        String code = body.path("item_code").asText();
        boolean exists = items.containsKey(code);
        if (!exists) {
            code = nextItemCode == null ? code : nextItemCode;
            nextItemCode = null;
            item(code, body.path("item_name").asText(), body.path("item_group").asText(), body.path("stock_uom").asText());
            if (body.has("custom_specifications")) items.get(code).set("custom_specifications", body.get("custom_specifications"));
        }
        if (loseCreateReply) {
            loseCreateReply = false;
            respond(exchange, 503, Map.of("exc_type", "OperationalError"));
            return;
        }
        respond(exchange, 200, Map.of("message", Map.of("status", exists ? "exists" : "success", "item_code", code)));
    }

    private void createGroup(HttpExchange exchange, JsonNode body) throws IOException {
        String name = body.path("item_group_name").asText();
        boolean exists = groups.containsKey(name);
        if (!exists) group(name, body.path("parent_item_group").asText("Root"), body.path("is_group").asInt() == 1);
        respond(exchange, 200, Map.of("message", Map.of("status", exists ? "exists" : "success", "name", name)));
    }

    private void updateGroup(HttpExchange exchange, JsonNode body) throws IOException {
        String old = body.path("item_group").asText();
        JsonNode changes = body.get("group_data");
        ObjectNode row = groups.remove(old);
        if (row == null) {
            respond(exchange, 404, Map.of("exc_type", "DoesNotExistError"));
            return;
        }
        String name = changes.path("item_group_name").asText(old);
        row.put("name", name).put("item_group_name", name).put("modified", "v2");
        if (changes.has("parent_item_group")) row.set("parent_item_group", changes.get("parent_item_group"));
        groups.put(name, row);
        items.values().stream().filter(item -> item.path("item_group").asText().equals(old))
                .forEach(item -> item.put("item_group", name));
        if (loseRenameReply) {
            loseRenameReply = false;
            respond(exchange, 503, Map.of("exc_type", "OperationalError"));
            return;
        }
        respond(exchange, 200, Map.of("message", Map.of("status", "success", "name", name)));
    }

    private void respond(HttpExchange exchange, int status, Object body) throws IOException {
        byte[] encoded = json.writeValueAsBytes(body);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, encoded.length);
        exchange.getResponseBody().write(encoded);
    }

    private static Map<String, String> query(String raw) {
        Map<String, String> result = new TreeMap<>();
        if (raw != null) {
            for (String pair : raw.split("&")) {
                String[] parts = pair.split("=", 2);
                if (parts.length == 2) result.put(parts[0], URLDecoder.decode(parts[1], StandardCharsets.UTF_8));
            }
        }
        return result;
    }

    @Override
    public void close() {
        server.stop(0);
    }

    record Call(String method, String httpMethod, String auth, Map<String, String> query, JsonNode body) {}
}
