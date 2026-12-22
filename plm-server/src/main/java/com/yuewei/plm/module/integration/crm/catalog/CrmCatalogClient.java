package com.yuewei.plm.module.integration.crm.catalog;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;
import org.springframework.web.util.UriComponentsBuilder;

import java.io.IOException;
import java.net.ConnectException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpConnectTimeoutException;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;

@Component
public class CrmCatalogClient {
    static final String SYSTEM = "PLM";
    private static final String PRODUCT = "/api/external/product";
    private static final String V2 = PRODUCT + "/v2";
    private static final String SKU_PAIRING = V2 + "/identity/sku-pairing";
    private static final int CRM_RESULT_HOLDER_SUCCESS = 100200;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
            .version(HttpClient.Version.HTTP_1_1).build();
    private final CrmCatalogProperties properties;
    private final ObjectMapper json;

    public CrmCatalogClient(CrmCatalogProperties properties, ObjectMapper json) {
        this.properties = properties;
        this.json = json;
    }

    public boolean ready() {
        return properties.isEnabled() && configured();
    }

    boolean configured() { return !properties.getBaseUrl().isBlank() && !properties.getApiKey().isBlank(); }

    String target() { return properties.getBaseUrl().strip().replaceAll("/+$", ""); }

    JsonNode catalog() { return get(V2 + "/catalog", Map.of()); }
    JsonNode models() { return post(PRODUCT + "/model/list", Map.of()); }
    JsonNode brands() { return get(PRODUCT + "/brand/list", Map.of("status", "ACTIVE")); }
    JsonNode skuPage(String series, String phone, int page) {
        return post(PRODUCT + "/sku/list", Map.of("productSeriesId", series, "phoneModelId", phone,
                "page", page, "pageSize", 100));
    }

    record ColorTranslations(String english, String spanish) {}

    Map<String, ColorTranslations> colorTranslationsByCode() {
        var colors = new HashMap<String, ColorTranslations>();
        long received = 0;
        for (int page = 1; ; page++) {
            var result = post(PRODUCT + "/color/list", Map.of("page", page, "pageSize", 100));
            var records = result.path("records");
            var total = result.path("total");
            if (!records.isArray() || !total.isIntegralNumber() || total.asLong() < 0
                    || (records.isEmpty() && received < total.asLong())) {
                throw new Failure("CRM 颜色清单不完整，请重试", true, false);
            }
            for (JsonNode row : records) {
                String code = row.path("colorShortCode").textValue();
                if (code == null || !code.matches("[0-9]{2}")) continue;
                var names = new ColorTranslations(row.path("colorNameEn").asText("").strip(),
                        row.path("colorNameEs").asText("").strip());
                if (colors.putIfAbsent(code, names) != null) {
                    throw new Failure("CRM 颜色清单出现重复短码 " + code + "，请重试核对", true, false);
                }
            }
            received += records.size();
            if (received >= total.asLong()) return colors;
        }
    }

    JsonNode series(String id) {
        return call(uri(PRODUCT + "/series").pathSegment(id).build().encode().toUri(), null);
    }

    JsonNode sku(String id) {
        return call(uri(PRODUCT + "/sku").pathSegment(id).build().encode().toUri(), null);
    }

    JsonNode candidates(String keyword, int page) {
        return get(V2 + "/identity/product-candidates",
                Map.of("externalSystem", SYSTEM, "keyword", keyword, "page", page, "pageSize", 30));
    }

    JsonNode result(long product) {
        return result(Long.toString(product));
    }

    JsonNode result(String externalProductId) {
        try {
            return get(V2 + "/result", Map.of("externalSystem", SYSTEM, "externalProductId", externalProductId));
        } catch (Failure failure) {
            if (failure.missingIdentity()) return json.nullNode();
            throw failure;
        }
    }

    JsonNode bindProduct(Object body) { return post(V2 + "/identity/product-bind", body); }
    JsonNode bindSkus(Object body) { return post(V2 + "/identity/sku-bind", body); }
    JsonNode previewPairing(Object body) { return post(SKU_PAIRING + "/preview", body); }
    JsonNode confirmPairing(Object body) { return post(SKU_PAIRING, body); }
    JsonNode pairingResult(long productId, String batchId) {
        return get(SKU_PAIRING + "/result", Map.of("externalProductId", productId, "batchId", batchId));
    }
    JsonNode legacySku(Object body) { return post(PRODUCT + "/sku/upsert", body); }
    JsonNode sync(Object body) { return post(V2 + "/sync", body); }
    JsonNode retry(long product) { return retry(Long.toString(product)); }
    JsonNode retry(String externalProductId) {
        return post(V2 + "/retry", Map.of("externalSystem", SYSTEM, "externalProductId", externalProductId));
    }
    JsonNode previewStyle(Object body) { return post(V2 + "/style/preview", body); }
    JsonNode saveStyle(Object body) { return post(V2 + "/style/upsert", body); }
    JsonNode sources(long product, String style) {
        return get(V2 + "/style/sku-sources", Map.of("externalSystem", SYSTEM,
                "externalProductId", Long.toString(product), "externalStyleId", style));
    }
    JsonNode previewBatch(Object body) { return post(V2 + "/style/sku-batch/preview", body); }
    JsonNode createBatch(Object body) { return post(V2 + "/style/sku-batch", body); }

    static Map<String, String> identity(long product) {
        return Map.of("externalSystem", SYSTEM, "externalProductId", Long.toString(product));
    }

    private JsonNode get(String path, Map<String, ?> parameters) {
        var builder = uri(path);
        parameters.forEach((key, value) -> builder.queryParam(key, value));
        return call(builder.build().encode().toUri(), null);
    }

    private JsonNode post(String path, Object body) {
        return call(uri(path).build().encode().toUri(), body);
    }

    private UriComponentsBuilder uri(String path) {
        if (!configured()) throw new Failure("CRM 商品接口尚未配置", false, false);
        return UriComponentsBuilder.fromUriString(target()).path(path);
    }

    private JsonNode call(URI uri, Object body) {
        try {
            var request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(20))
                    .header("Accept", "application/json").header("X-API-Key", properties.getApiKey());
            if (body != null) {
                request.header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(body)));
            }
            var response = http.send(request.build(), HttpResponse.BodyHandlers.ofByteArray());
            int status = response.statusCode();
            JsonNode envelope;
            try {
                envelope = json.readTree(response.body());
                if (envelope != null && envelope.path("code").asInt() == CRM_RESULT_HOLDER_SUCCESS) {
                    envelope = envelope.path("data");
                }
            } catch (IOException invalid) {
                throw new Failure("CRM 返回无法读取（HTTP " + status + "）", status >= 500, false);
            }
            if (status < 200 || status >= 300 || envelope == null || envelope.path("code").asInt() != 200) {
                String message = envelope == null ? "" : envelope.path("message").asText("").strip();
                boolean missing = "外部标识尚未建档".equals(message);
                if (message.isBlank()) message = "请求未成功（HTTP " + status + "）";
                message = message.replace(properties.getApiKey(), "[已隐藏]");
                if (message.length() > 600) message = message.substring(0, 600);
                int applicationCode = envelope == null ? 0 : envelope.path("code").asInt();
                boolean rejected = status < 500 && status != 408 && applicationCode != 408
                        && (status >= 400 || applicationCode >= 400 && applicationCode < 500);
                throw new Failure("CRM " + message, status >= 500 || status == 429 || applicationCode == 429,
                        missing, rejected);
            }
            if (!envelope.hasNonNull("data")) {
                throw new Failure("CRM 回执缺少处理结果", true, false);
            }
            return envelope.get("data");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new Failure("CRM 同步中断，可使用原任务重试", true, false);
        } catch (HttpConnectTimeoutException | ConnectException unavailable) {
            throw new Failure("CRM 连接尚未建立，可使用原任务重试", true, false, true);
        } catch (IOException network) {
            throw new Failure("CRM 暂时无法连接，可使用原任务重试", true, false);
        }
    }

    static class Failure extends RuntimeException {
        private final boolean retryable;
        private final boolean missingIdentity;
        private final boolean rejected;

        Failure(String message, boolean retryable, boolean missingIdentity) {
            this(message, retryable, missingIdentity, false);
        }

        Failure(String message, boolean retryable, boolean missingIdentity, boolean rejected) {
            super(message);
            this.retryable = retryable;
            this.missingIdentity = missingIdentity;
            this.rejected = rejected;
        }

        boolean retryable() { return retryable; }
        boolean missingIdentity() { return missingIdentity; }
        boolean rejected() { return rejected; }
    }
}
