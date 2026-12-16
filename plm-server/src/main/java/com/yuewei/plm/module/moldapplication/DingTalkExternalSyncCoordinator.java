package com.yuewei.plm.module.moldapplication;

import com.yuewei.plm.common.exception.BusinessException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

/** Cross-process lease shared by PLM sync workers and both DingTalk connectors. */
@Service
@RequiredArgsConstructor
public class DingTalkExternalSyncCoordinator {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public record ClaimRequest(String system, String target, String entityType, String entityCode,
                               String requestId, String approvalInstanceId, String identityKey,
                               String source, JsonNode identity, JsonNode requestPayload) {}

    public record CompleteRequest(String system, String target, String entityType, String entityCode,
                                  String requestId, String leaseToken, String status, String externalId,
                                  JsonNode responsePayload, String failureReason) {}

    @Transactional
    public Map<String, Object> claim(ClaimRequest request) {
        validate(request);
        String system = request.system().trim().toLowerCase();
        String target = request.target().trim().replaceAll("/+$", "");
        String entityType = request.entityType().trim().toLowerCase();
        String code = request.entityCode().trim().toUpperCase();
        String key = String.join("|", system, target, entityType, code);
        UUID token = UUID.randomUUID();
        String identityJson = write(request.identity());
        String payloadJson = write(canonicalRequestPayload(system, entityType, request.requestPayload()));
        List<Map<String, Object>> claimed = jdbc.queryForList("""
            insert into plm_external_sync_identity
                (identity_key,system,target,entity_type,entity_code,identity_key_hash,state,
                 lease_token,lease_until,request_id,approval_instance_id,source,identity_payload,request_payload)
            values(?,?,?,?,?,?,'in_progress',?,clock_timestamp()+interval '5 minutes',?,?,?,?::jsonb,?::jsonb)
            on conflict(identity_key) do update set
                state='in_progress',lease_token=excluded.lease_token,
                lease_until=clock_timestamp()+interval '5 minutes',request_id=excluded.request_id,
                approval_instance_id=excluded.approval_instance_id,source=excluded.source,
                identity_payload=excluded.identity_payload,request_payload=excluded.request_payload,
                response_payload='{}'::jsonb,failure_reason='',updated_at=clock_timestamp()
            where plm_external_sync_identity.identity_key_hash=excluded.identity_key_hash
              and (plm_external_sync_identity.state='failed'
                   or plm_external_sync_identity.state='in_progress' and plm_external_sync_identity.lease_until<=clock_timestamp()
                   or plm_external_sync_identity.state='completed' and (
                        excluded.source='plm' and excluded.system='erp' and excluded.entity_type='item'
                        and (plm_external_sync_identity.source<>'plm'
                             or plm_external_sync_identity.request_payload is distinct from excluded.request_payload)
                        or excluded.system='crm' and excluded.entity_type='sku_mold_status'
                           and plm_external_sync_identity.request_payload is distinct from excluded.request_payload
                   ))
            returning state,lease_token,external_id
            """, key, system, target, entityType, code, hash(required(request.identityKey(), "identityKey")), token,
            blankToNull(request.requestId()), blankToNull(request.approvalInstanceId()),
            cleanSource(request.source()), identityJson, payloadJson);
        if (!claimed.isEmpty()) {
            return Map.of("claimed", true, "status", "in_progress", "leaseToken", token.toString(), "identityKey", key);
        }
        Map<String, Object> current = jdbc.queryForMap("""
            select state,identity_key_hash as "identityHash",external_id as "externalId",source,
                   response_payload as "responsePayload",failure_reason as "failureReason"
              from plm_external_sync_identity where identity_key=?
            """, key);
        if (!hash(required(request.identityKey(), "identityKey")).equals(current.get("identityHash"))) {
            return Map.of("claimed", false, "status", "review", "identityKey", key,
                "reason", "同一外部编码对应的产品、型号或颜色身份不一致");
        }
        String state = String.valueOf(current.get("state"));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("claimed", false);
        result.put("status", state);
        result.put("identityKey", key);
        result.put("source", current.get("source"));
        if (current.get("externalId") != null) result.put("externalId", current.get("externalId"));
        if (current.get("failureReason") != null) result.put("reason", current.get("failureReason"));
        return result;
    }

    @Transactional
    public Map<String, Object> complete(CompleteRequest request) {
        if (request == null || !StringUtils.hasText(request.leaseToken())) throw invalid("缺少外部同步租约");
        String system = normalizeSystem(request.system());
        String target = required(request.target(), "target").replaceAll("/+$", "");
        String type = required(request.entityType(), "entityType").toLowerCase();
        String code = required(request.entityCode(), "entityCode").toUpperCase();
        String key = String.join("|", system, target, type, code);
        String status = required(request.status(), "status").toLowerCase();
        if (!List.of("completed", "failed", "review").contains(status)) throw invalid("外部同步状态无效");
        int updated = jdbc.update("""
            update plm_external_sync_identity
               set state=?,external_id=?,response_payload=?::jsonb,failure_reason=?,lease_token=null,
                   lease_until=null,updated_at=clock_timestamp()
             where identity_key=? and lease_token=?::uuid and state='in_progress'
               and lease_until>clock_timestamp()
            """, status, blankToNull(request.externalId()), write(request.responsePayload()),
            request.failureReason() == null ? "" : request.failureReason().substring(0, Math.min(1000, request.failureReason().length())),
            key, request.leaseToken());
        if (updated != 1) throw invalid("外部同步租约已失效，请重试原任务");
        return Map.of("recorded", true, "status", status, "identityKey", key);
    }

    private void validate(ClaimRequest request) {
        if (request == null) throw invalid("外部同步认领不能为空");
        normalizeSystem(request.system());
        required(request.target(), "target");
        required(request.entityType(), "entityType");
        required(request.entityCode(), "entityCode");
        required(request.requestId(), "requestId");
        required(request.identityKey(), "identityKey");
        if (!List.of("plm", "connector", "dingtalk", "dingtalk_all").contains(cleanSource(request.source()))) {
            throw invalid("外部同步来源无效");
        }
    }

    private String normalizeSystem(String value) {
        String system = required(value, "system").toLowerCase();
        if (!List.of("erp", "crm").contains(system)) throw invalid("外部同步目标须为 ERP 或 CRM");
        return system;
    }

    private String write(JsonNode value) {
        try { return json.writeValueAsString(value == null ? json.createObjectNode() : value); }
        catch (Exception error) { throw invalid("外部同步资料无法保存"); }
    }

    /**
     * PLM and the legacy connector serialize ERP Item fields with different JSON names.
     * Store the same semantic payload so a verified PLM retry only takes over when the
     * actual ERP values changed, rather than because one caller used snake_case.
     */
    JsonNode canonicalRequestPayload(String system, String entityType, JsonNode payload) {
        if (!"erp".equals(system) || !"item".equals(entityType)) {
            return payload == null ? json.createObjectNode() : payload;
        }
        JsonNode source = payload == null ? json.createObjectNode() : payload;
        ObjectNode canonical = json.createObjectNode();
        canonical.put("itemCode", firstText(source, "itemCode", "item_code"));
        canonical.put("itemName", firstText(source, "itemName", "item_name"));
        canonical.put("itemGroup", firstText(source, "itemGroup", "item_group"));
        canonical.put("stockUnit", firstText(source, "stockUnit", "stock_uom"));
        canonical.put("specification", firstText(source, "specification", "custom_specifications"));
        return canonical;
    }

    private static String firstText(JsonNode value, String... fields) {
        for (String field : fields) {
            JsonNode candidate = value.get(field);
            if (candidate != null && !candidate.isNull()) {
                String text = candidate.asText().trim();
                if (!text.isEmpty()) return text;
            }
        }
        return "";
    }

    private String hash(String value) {
        try {
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException error) { throw new IllegalStateException(error); }
    }

    private static String cleanSource(String source) {
        return StringUtils.hasText(source) ? source.trim().toLowerCase() : "connector";
    }

    private static String blankToNull(String value) { return StringUtils.hasText(value) ? value.trim() : null; }

    private static String required(String value, String field) {
        if (!StringUtils.hasText(value)) throw invalid(field + " 不能为空");
        return value.trim();
    }

    private static BusinessException invalid(String message) { return new BusinessException(40001, message); }
}
