package com.yuewei.plm.module.moldapplication;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.core.io.ClassPathResource;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class DingTalkExternalSyncCoordinatorTest {
    private final ObjectMapper json = new ObjectMapper();
    private final DingTalkExternalSyncCoordinator coordinator =
            new DingTalkExternalSyncCoordinator(mock(JdbcTemplate.class), json);

    @Test
    void canonicalizesPlmAndConnectorErpPayloadFieldNames() throws Exception {
        var plm = json.readTree("""
                {"itemCode":"NBA4030018501","itemName":"SM A17","itemGroup":"NBA4030",
                 "stockUnit":"个：pieza","specification":"黑色"}
                """);
        var connector = json.readTree("""
                {"item_code":"NBA4030018501","item_name":"SM A17","item_group":"NBA4030",
                 "stock_uom":"个：pieza","custom_specifications":"黑色","is_stock_item":1}
                """);

        assertThat(coordinator.canonicalRequestPayload("erp", "item", plm))
                .isEqualTo(coordinator.canonicalRequestPayload("erp", "item", connector));
    }

    @Test
    void canonicalErpPayloadStillDetectsARealFieldChange() throws Exception {
        var original = json.readTree("""
                {"itemCode":"NBA4030018501","itemName":"SM A17","itemGroup":"NBA4030",
                 "stockUnit":"个：pieza","specification":"黑色"}
                """);
        var changed = json.readTree("""
                {"item_code":"NBA4030018501","item_name":"SM A17","item_group":"NBA4030",
                 "stock_uom":"个：pieza","custom_specifications":"白色"}
                """);

        assertThat(coordinator.canonicalRequestPayload("erp", "item", original))
                .isNotEqualTo(coordinator.canonicalRequestPayload("erp", "item", changed));
    }

    @Test
    void conflictingIdentityRequestDoesNotPoisonTheCompletedClaim() throws Exception {
        var jdbc = mock(JdbcTemplate.class);
        var completedIdentityHash = java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest("finished|NBA4030018501".getBytes(StandardCharsets.UTF_8)));
        when(jdbc.queryForList(anyString(), any(Object[].class))).thenReturn(List.of());
        when(jdbc.queryForMap(anyString(), any(Object[].class))).thenReturn(Map.of(
                "state", "completed", "identityHash", completedIdentityHash));
        var external = new DingTalkExternalSyncCoordinator(jdbc, json);

        var result = external.claim(new DingTalkExternalSyncCoordinator.ClaimRequest(
                "erp", "https://erp.example", "item", "NBA4030018501", "approval-2", "approval-2",
                "finished|OTHER", "connector", json.createObjectNode().put("itemCode", "NBA4030018501"),
                json.createObjectNode().put("itemCode", "NBA4030018501")));

        assertThat(result).containsEntry("claimed", false).containsEntry("status", "review");
        verify(jdbc, never()).update(anyString(), any(Object[].class));
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "PLM_CRM_CATALOG_TEST_URL",
            matches = "jdbc:postgresql://127\\.0\\.0\\.1:15527/plm_catalog_test")
    void plmTakesOverEarlierConnectorErpWriteAndThenSkipsTheSamePayload() throws Exception {
        String schema = "external_sync_" + UUID.randomUUID().toString().replace("-", "");
        String url = System.getenv("PLM_CRM_CATALOG_TEST_URL");
        var admin = new JdbcTemplate(new DriverManagerDataSource(url, "postgres", ""));
        admin.execute("create schema " + schema);
        try {
            var jdbc = new JdbcTemplate(new DriverManagerDataSource(url + "?currentSchema=" + schema, "postgres", ""));
            try (var migration = new ClassPathResource(
                    "db/migration/V20261215_1200__dingtalk_connector_sync_identity.sql").getInputStream()) {
                jdbc.execute(new String(migration.readAllBytes(), StandardCharsets.UTF_8));
            }
            var external = new DingTalkExternalSyncCoordinator(jdbc, json);
            var identity = json.createObjectNode().put("kind", "finished").put("itemCode", "NBA4030018501");
            var connectorPayload = json.createObjectNode().put("item_code", "NBA4030018501")
                    .put("item_name", "旧连接器名称").put("item_group", "NBA4030")
                    .put("stock_uom", "个：pieza").put("custom_specifications", "黑色");
            var old = external.claim(claim("dingtalk_all", "approval-1", identity, connectorPayload));
            assertThat(old).containsEntry("claimed", true);
            complete(external, "approval-1", (String) old.get("leaseToken"), "NBA4030018501");

            var plmPayload = json.createObjectNode().put("itemCode", "NBA4030018501")
                    .put("itemName", "PLM核准名称").put("itemGroup", "NBA4030")
                    .put("stockUnit", "个：pieza").put("specification", "黑色");
            var corrected = external.claim(claim("plm", "approval-2", identity, plmPayload));
            assertThat(corrected).containsEntry("claimed", true);
            complete(external, "approval-2", (String) corrected.get("leaseToken"), "NBA4030018501");

            var connectorReplay = external.claim(claim("plm", "approval-3", identity,
                    json.createObjectNode().put("item_code", "NBA4030018501")
                            .put("item_name", "PLM核准名称").put("item_group", "NBA4030")
                            .put("stock_uom", "个：pieza").put("custom_specifications", "黑色")));
            assertThat(connectorReplay).containsEntry("claimed", false).containsEntry("status", "completed");
        } finally {
            admin.execute("drop schema " + schema + " cascade");
        }
    }

    private DingTalkExternalSyncCoordinator.ClaimRequest claim(String source, String requestId,
                                                               com.fasterxml.jackson.databind.JsonNode identity,
                                                               com.fasterxml.jackson.databind.JsonNode payload) {
        return new DingTalkExternalSyncCoordinator.ClaimRequest("erp", "https://erp.example", "item",
                "NBA4030018501", requestId, "approval-" + requestId,
                "finished|NBA4030018501", source, identity, payload);
    }

    private void complete(DingTalkExternalSyncCoordinator external, String requestId, String lease,
                          String code) {
        external.complete(new DingTalkExternalSyncCoordinator.CompleteRequest("erp", "https://erp.example",
                "item", code, requestId, lease, "completed", "erp-row",
                json.createObjectNode().put("itemCode", code), ""));
    }
}
