package com.yuewei.plm.module.moldapplication;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class DingTalkPhoneModelCombinationServiceTest {
    @Test
    void previewValidationAcceptsMultipleEnabledMembersWithoutWriting() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForList(anyString(), any(Object[].class))).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            if (sql.contains("from plm_product where product_id")) return List.of(Map.of("product_id", 50L));
            if (sql.contains("from plm_phone_model_member phone")) return List.of(
                member(1, "1121"), member(2, "1122"), member(3, "1123"));
            return List.of();
        });
        var service = new DingTalkPhoneModelCombinationService(jdbc);

        service.validateRegistration(new DingTalkPhoneModelCombinationService.Registration(
            50, "IP 17 PRO/18 PRO/19 PRO", List.of(1L, 2L, 3L), 1L, "审批印字及工程规格已核对", "engineer"));

        assertThat(org.mockito.Mockito.mockingDetails(jdbc).getInvocations())
            .extracting(invocation -> invocation.getArgument(0, String.class).toLowerCase())
            .noneMatch(sql -> sql.startsWith("insert") || sql.startsWith("update") || sql.startsWith("delete"));
    }

    @Test
    void previewValidationRejectsInactiveMemberBeforeReservationCanBeConfirmed() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForList(anyString(), any(Object[].class))).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            if (sql.contains("from plm_product where product_id")) return List.of(Map.of("product_id", 50L));
            if (sql.contains("from plm_phone_model_member phone")) return List.of(
                member(1, "1121"), Map.of("phoneModelId", 2L, "phoneStatus", "disabled", "phoneDeletedFlag", 0,
                    "brandStatus", "enabled", "brandDeletedFlag", 0, "codeStatus", "enabled",
                    "codeDeletedFlag", 0, "phoneModelCode", "1122"));
            return List.of();
        });
        var service = new DingTalkPhoneModelCombinationService(jdbc);

        assertThatThrownBy(() -> service.validateRegistration(new DingTalkPhoneModelCombinationService.Registration(
            50, "IP 17 PRO/18 PRO", List.of(1L, 2L), 1L, "审批印字及工程规格已核对", "engineer")))
            .hasMessageContaining("启用状态");
        assertThat(org.mockito.Mockito.mockingDetails(jdbc).getInvocations())
            .extracting(invocation -> invocation.getArgument(0, String.class).toLowerCase())
            .noneMatch(sql -> sql.startsWith("insert") || sql.startsWith("update") || sql.startsWith("delete"));
    }

    private static Map<String, Object> member(long id, String code) {
        return Map.of("phoneModelId", id, "phoneStatus", "enabled", "phoneDeletedFlag", 0,
            "brandStatus", "enabled", "brandDeletedFlag", 0, "codeStatus", "enabled",
            "codeDeletedFlag", 0, "phoneModelCode", code);
    }
}
