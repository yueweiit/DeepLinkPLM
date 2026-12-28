package com.yuewei.plm.module.notification;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuewei.plm.infrastructure.http.SafeHttpTransport;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;

@Component
public class DingTalkRobotNotificationClient {
    private final ObjectMapper json;
    private final HttpClient http = SafeHttpTransport.client();
    private String cachedClientId;
    private String cachedSecretFingerprint;
    private String cachedToken;
    private long tokenExpiresAt;

    public DingTalkRobotNotificationClient(ObjectMapper json) {
        this.json = json;
    }

    public void sendPrivate(String robotCode, String clientId, String clientSecret, String userId,
                            String title, String message) {
        String recipient = Objects.toString(userId, "").trim();
        if (recipient.isBlank()) throw new DeliveryFailure(false, "收件账号未绑定钉钉 UserID");
        String token = accessToken(clientId, clientSecret);
        String markdown = "# " + Objects.toString(title, "PLM 通知") + "\n\n" + Objects.toString(message, "");
        String parameters;
        try {
            parameters = json.writeValueAsString(Map.of("title", Objects.toString(title, "PLM 通知"), "text", markdown));
        } catch (Exception failure) {
            throw new DeliveryFailure(false, "PLM 通知内容无法编码");
        }
        var body = Map.of("robotCode", required(robotCode, "未配置钉钉机器人 RobotCode"),
                "userIds", List.of(recipient), "msgKey", "sampleMarkdown", "msgParam", parameters);
        JsonNode response = request("https://api.dingtalk.com/v1.0/robot/oToMessages/batchSend", body, token);
        String code = response.path("code").asText(response.path("errcode").asText(""));
        boolean accepted = !response.path("processQueryKey").asText("").isBlank()
                || !response.path("task_id").asText("").isBlank()
                || response.path("success").asBoolean(false)
                || "0".equals(code) || "200".equals(code);
        if (!accepted) {
            throw new DeliveryFailure(true, "钉钉机器人未返回单聊发送编号，请核对发送结果后重试");
        }
    }

    public void sendGroup(String webhook, String signSecret, String title, String message, List<String> atUserIds) {
        URI endpoint = webhook(webhook);
        if (signSecret != null && !signSecret.isBlank()) endpoint = signed(endpoint, signSecret);
        var atIds = new LinkedHashSet<String>();
        if (atUserIds != null) for (String id : atUserIds) if (id != null && !id.isBlank()) atIds.add(id.trim());
        var markdown = Map.of("title", Objects.toString(title, "PLM 通知"),
                "text", "# " + Objects.toString(title, "PLM 通知") + "\n\n" + Objects.toString(message, ""));
        var payload = new java.util.LinkedHashMap<String, Object>();
        payload.put("msgtype", "markdown");
        payload.put("markdown", markdown);
        payload.put("at", Map.of("atUserIds", new ArrayList<>(atIds), "isAtAll", false));
        JsonNode response = request(endpoint.toString(), payload, null);
        if (response.path("errcode").asInt(-1) != 0) throw new DeliveryFailure(false, "钉钉群机器人拒绝通知（" + response.path("errcode").asText("unknown") + "）");
    }

    private synchronized String accessToken(String clientId, String clientSecret) {
        String safeClientId = required(clientId, "未配置钉钉机器人 Client ID");
        String safeSecret = required(clientSecret, "未配置钉钉机器人 Client Secret");
        String fingerprint;
        try {
            fingerprint = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                    .digest(safeSecret.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception failure) {
            throw new DeliveryFailure(false, "钉钉机器人凭证校验失败");
        }
        if (safeClientId.equals(cachedClientId) && fingerprint.equals(cachedSecretFingerprint)
                && cachedToken != null && System.currentTimeMillis() < tokenExpiresAt) return cachedToken;
        // DingTalk's v1.0 token endpoint names these application credentials appKey/appSecret.
        // The PLM settings keep the user-facing Client ID/Client Secret names for compatibility.
        JsonNode response = request("https://api.dingtalk.com/v1.0/oauth2/accessToken",
                Map.of("appKey", safeClientId, "appSecret", safeSecret), null);
        String token = response.path("accessToken").asText("");
        if (token.isBlank()) throw new DeliveryFailure(false, "钉钉机器人凭证未能换取访问令牌");
        long expiresIn = response.path("expireIn").asLong(7200);
        cachedClientId = safeClientId;
        cachedSecretFingerprint = fingerprint;
        cachedToken = token;
        tokenExpiresAt = System.currentTimeMillis() + Math.max(60, expiresIn - 120) * 1000;
        return token;
    }

    private JsonNode request(String address, Object payload, String token) {
        try {
            var request = HttpRequest.newBuilder(URI.create(address)).timeout(Duration.ofSeconds(20))
                    .header("Content-Type", "application/json").header("Accept", "application/json");
            if (token != null) request.header("x-acs-dingtalk-access-token", token);
            request.POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(payload)));
            HttpResponse<byte[]> response = http.send(request.build(), SafeHttpTransport.boundedBody(1024 * 1024));
            JsonNode body;
            try {
                body = json.readTree(response.body());
            } catch (Exception invalid) {
                throw new DeliveryFailure(response.statusCode() >= 500 || response.statusCode() < 300,
                        "钉钉机器人返回无效响应");
            }
            if (body == null || body.isNull()) body = json.createObjectNode();
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new DeliveryFailure(response.statusCode() >= 500,
                        remoteFailure("钉钉机器人请求失败", response.statusCode(), body));
            }
            if (body.has("errcode") && body.path("errcode").asInt(0) != 0) {
                throw new DeliveryFailure(false, remoteFailure("钉钉机器人拒绝请求", response.statusCode(), body));
            }
            if (body.has("code") && !body.path("code").asText().equals("0")
                    && !body.path("code").asText().equals("200")) {
                throw new DeliveryFailure(false, remoteFailure("钉钉机器人拒绝请求", response.statusCode(), body));
            }
            return body;
        } catch (DeliveryFailure failure) {
            throw failure;
        } catch (Exception failure) {
            if (failure instanceof InterruptedException) Thread.currentThread().interrupt();
            throw new DeliveryFailure(true, "钉钉机器人请求未确认，请核对发送结果后重试");
        }
    }

    private String remoteFailure(String prefix, int status, JsonNode body) {
        String code = firstText(body, "code", "errcode");
        String message = firstText(body, "message", "errmsg");
        String requestId = firstText(body, "requestid", "requestId");
        var detail = new StringBuilder(prefix).append("（HTTP ").append(status);
        if (!code.isBlank()) detail.append("，").append(clip(code, 120));
        if (!message.isBlank()) detail.append("：").append(clip(message, 400));
        if (!requestId.isBlank()) detail.append("，requestId=").append(clip(requestId, 120));
        return detail.append("）").toString();
    }

    private static String firstText(JsonNode body, String... names) {
        for (String name : names) {
            String value = body.path(name).asText("").replaceAll("[\\r\\n]", " ").trim();
            if (!value.isBlank()) return value;
        }
        return "";
    }

    private static String clip(String value, int max) {
        return value.length() <= max ? value : value.substring(0, max);
    }

    private static URI webhook(String value) {
        try {
            URI endpoint = URI.create(Objects.toString(value, "").trim());
            if (!"https".equalsIgnoreCase(endpoint.getScheme()) || !"oapi.dingtalk.com".equalsIgnoreCase(endpoint.getHost())
                    || endpoint.getUserInfo() != null || endpoint.getFragment() != null
                    || endpoint.getPort() != -1 && endpoint.getPort() != 443
                    || !"/robot/send".equals(endpoint.getRawPath()) || endpoint.getRawQuery() == null
                    || !endpoint.getRawQuery().matches("access_token=[A-Za-z0-9_-]+")) {
                throw new DeliveryFailure(false, "钉钉群机器人地址必须是官方 HTTPS 机器人地址");
            }
            return endpoint;
        } catch (IllegalArgumentException invalid) {
            throw new DeliveryFailure(false, "钉钉群机器人地址无效");
        }
    }

    private static URI signed(URI endpoint, String secret) {
        try {
            long timestamp = System.currentTimeMillis();
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] signature = mac.doFinal((timestamp + "\n" + secret).getBytes(StandardCharsets.UTF_8));
            String sign = URLEncoder.encode(Base64.getEncoder().encodeToString(signature), StandardCharsets.UTF_8);
            String separator = endpoint.getRawQuery() == null ? "?" : "&";
            return URI.create(endpoint + separator + "timestamp=" + timestamp + "&sign=" + sign);
        } catch (Exception failure) {
            throw new DeliveryFailure(false, "钉钉群机器人加签失败");
        }
    }

    private static String required(String value, String message) {
        String result = Objects.toString(value, "").trim();
        if (result.isBlank()) throw new DeliveryFailure(false, message);
        return result;
    }

    public static final class DeliveryFailure extends RuntimeException {
        private final boolean uncertain;
        public DeliveryFailure(boolean uncertain, String message) {
            super(message);
            this.uncertain = uncertain;
        }
        public boolean uncertain() { return uncertain; }
    }
}
