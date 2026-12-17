package com.yuewei.plm.module.integration.dingtalk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuewei.plm.common.exception.BusinessException;
import com.yuewei.plm.common.util.ProductBusinessCodeGenerator;
import com.yuewei.plm.module.integration.dingtalk.service.UnifiedDingTalkCodingService;
import com.yuewei.plm.module.moldapplication.MoldApplicationProperties;
import com.yuewei.plm.module.moldapplication.DingTalkPhoneModelCombinationService;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.test.util.ReflectionTestUtils;

class UnifiedDingTalkCodingServiceTest {
    @Test
    void unregisteredNewPhoneStaysUnassignedWhenAutomaticIssueIsOff() {
        JdbcTemplate jdbc = jdbcWithNoKnownPhones();
        MoldApplicationProperties properties = new MoldApplicationProperties();
        UnifiedDingTalkCodingService service = service(jdbc, properties);

        var result = service.resolvePhone(new UnifiedDingTalkCodingService.PhoneRequest(
            "approval:phone:1", "Samsung A17", null, true, "Samsung", "4G"));

        assertThat(result).containsEntry("status", "missing")
            .containsEntry("phoneModelCode", "")
            .containsEntry("created", false)
            .containsEntry("reason", "未找到手机型号编码，请先在 PLM 登记手机型号");
        assertThat(executedSql(jdbc)).noneMatch(sql -> sql.contains("insert into plm_code_item"));
    }

    @Test
    void phoneLookupUsesTheSubmittedBrandToDisambiguateModelNames() {
        JdbcTemplate jdbc = jdbcWithNoKnownPhones();
        UnifiedDingTalkCodingService service = service(jdbc, new MoldApplicationProperties());

        service.resolvePhone(new UnifiedDingTalkCodingService.PhoneRequest(
            "approval:phone:brand", "Samsung A17", null, false, "Samsung", "4G"));

        Object[] lookupArgs = mockingDetails(jdbc).getInvocations().stream()
            .filter(invocation -> invocation.getArgument(0, String.class)
                .contains("lower(regexp_replace(btrim(b.name)"))
            .map(invocation -> java.util.Arrays.stream(invocation.getArguments()).skip(1).toArray())
            .findFirst()
            .orElseThrow();
        assertThat(lookupArgs).containsExactly(
            "samsung a17", "samsung a17", "samsung a17", "samsung a17", "samsung a17",
            "samsung", "samsung");
    }

    @Test
    void automaticIssueCreatesThePhoneCodeAndStandardPhoneMemberTogether() {
        JdbcTemplate jdbc = jdbcWithNoKnownPhones();
        MoldApplicationProperties properties = new MoldApplicationProperties();
        properties.setPhoneCodeAutoIssue(true);
        UnifiedDingTalkCodingService service = service(jdbc, properties);

        var result = service.resolvePhone(new UnifiedDingTalkCodingService.PhoneRequest(
            "approval:phone:2", "Samsung Galaxy A17 4G", null, true, "Samsung", "4G", "SM A17 4G"));

        assertThat(result).containsEntry("status", "ready")
            .containsEntry("phoneModelCode", "1300")
            .containsEntry("phoneModelId", 72L)
            .containsEntry("codeItemId", 71L)
            .containsEntry("codeItemIds", List.of(71L))
            .containsEntry("canonicalName", "Samsung Galaxy A17 4G")
            .containsEntry("networkType", "4G")
            .containsEntry("created", true);
        verify(jdbc).queryForObject(contains("insert into plm_code_item"), eq(Long.class), eq("1300"),
            eq("SM A17 4G"), anyString(), anyString());
        verify(jdbc).queryForObject(contains("insert into plm_phone_model_member"), eq(Long.class), eq(70L),
            eq("Samsung Galaxy A17 4G"), eq("SM A17 4G"), eq(71L), eq("4G"), anyString(), anyString(), anyString(), anyString());
        assertThat(executedSql(jdbc)).anyMatch(sql -> sql.contains("insert into plm_mold_model_alias"));
    }

    @Test
    void sameApprovalUsesItsExistingCodeWhenLegacyGenerationRecordedOnlyTheMoldMarking() throws Exception {
        JdbcTemplate jdbc = jdbcWithNoKnownPhones();
        var json = new ObjectMapper();
        String id = "approval:phone:legacy";
        var before = new UnifiedDingTalkCodingService.PhoneRequest(id, "SM A17 4G", null, true, "Samsung", "4G");
        var snapshot = json.writeValueAsString(before);
        assertThat(snapshot).doesNotContain("factoryName");
        var digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest(snapshot.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        when(jdbc.queryForList(contains("from plm_dingtalk_phone_request"), eq(id)))
            .thenReturn(List.of(Map.of("request_hash", java.util.HexFormat.of().formatHex(digest),
                "response", "{\"status\":\"ready\",\"phoneModelCode\":\"0185\"}")));

        var result = service(jdbc, new MoldApplicationProperties()).resolvePhone(
            new UnifiedDingTalkCodingService.PhoneRequest(id, "Samsung Galaxy A17 4G", null, true, "Samsung", "4G", "SM A17 4G"));

        assertThat(result).containsEntry("phoneModelCode", "0185");
        assertThat(executedSql(jdbc)).noneMatch(sql -> sql.contains("insert into plm_code_item"));
    }

    @Test
    void slashCombinationIsNotAutomaticallyIssuedAsOnePhoneModel() {
        JdbcTemplate jdbc = jdbcWithNoKnownPhones();
        MoldApplicationProperties properties = new MoldApplicationProperties();
        properties.setPhoneCodeAutoIssue(true);
        UnifiedDingTalkCodingService service = service(jdbc, properties);

        var result = service.resolvePhone(new UnifiedDingTalkCodingService.PhoneRequest(
            "approval:phone:combined", "IP 17 Pro / 18 Pro", null, true, "Apple", "5G"));

        assertThat(result).containsEntry("status", "missing")
            .containsEntry("created", false)
            .containsEntry("phoneModelCode", "")
            .containsEntry("reason", "组合型号须先在 PLM 登记明确的手机成员关系，不能按组合名称分配单机型编码");
        assertThat(executedSql(jdbc)).noneMatch(sql -> sql.contains("insert into plm_code_item"));
    }

    @Test
    void legacyConnectorMoldResolutionAlsoCreatesTheSharedReservationRecord() {
        JdbcTemplate jdbc = jdbcForMoldResolution();
        UnifiedDingTalkCodingService service = service(jdbc, new MoldApplicationProperties());

        var result = service.resolveLegacyMold(new UnifiedDingTalkCodingService.MoldResolutionRequest(
            "approval:mold:1", "亮甲", "IP 17 Pro", "IP 17 Pro", 10L, 72L,
            "1360", false, "5G", "new", "large", "", null, null,
            null, null, null, null, 2));

        assertThat(result).containsEntry("resolutionStatus", "new")
            .containsEntry("generatedCodes", "MBA10D1360");
        assertThat(executedSql(jdbc))
            .anyMatch(sql -> sql.contains("insert into plm_mold_code_reservation"))
            .anyMatch(sql -> sql.contains("insert into plm_dingtalk_mold_resolution"))
            .anyMatch(sql -> sql.contains("pg_advisory_xact_lock(610131102)"))
            .anyMatch(sql -> sql.contains("from plm_mold_code_reservation_code code")
                && sql.contains("reservation.reservation_state='active'"));
    }

    @Test
    void legacyConnectorRejectsAnAlreadyReservedMoldCodeBeforeSavingAnotherReservation() {
        JdbcTemplate jdbc = jdbcForMoldResolution();
        when(jdbc.queryForList(contains("from plm_mold_code_reservation_code code"),
            eq(String.class), any(Object[].class))).thenReturn(List.of("MBA10D1360 / MBA20D1360"));
        UnifiedDingTalkCodingService service = service(jdbc, new MoldApplicationProperties());

        var request = new UnifiedDingTalkCodingService.MoldResolutionRequest(
            "approval:mold:already-reserved", "亮甲", "IP 17 Pro", "IP 17 Pro", 10L, 72L,
            "1360", false, "5G", "new", "large", "", null, null,
            null, null, null, null, 2);

        assertThatThrownBy(() -> service.resolveLegacyMold(request))
            .hasMessageContaining("MBA10D1360 / MBA20D1360")
            .hasMessageContaining("已在 PLM 目录、库存、申请或有效预留中占用");
        assertThat(executedSql(jdbc)).noneMatch(sql -> sql.contains("insert into plm_mold_code_reservation("));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void legacyConnectorTurnsAReservationWriteConflictIntoABusinessError(boolean duplicateCode) {
        JdbcTemplate jdbc = jdbcForMoldResolution();
        var reservationWrite = when(jdbc.update(contains("insert into plm_mold_code_reservation_code"),
            any(Object[].class)));
        if (duplicateCode) {
            reservationWrite.thenThrow(new DuplicateKeyException("ux_mold_code_reservation_active_new"));
        } else {
            reservationWrite.thenReturn(0);
        }
        UnifiedDingTalkCodingService service = service(jdbc, new MoldApplicationProperties());

        var request = new UnifiedDingTalkCodingService.MoldResolutionRequest(
            "approval:mold:reservation-race", "亮甲", "IP 17 Pro", "IP 17 Pro", 10L, 72L,
            "1360", false, "5G", "new", "large", "", null, null,
            null, null, null, null, 2);

        assertThatThrownBy(() -> service.resolveLegacyMold(request))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("MBA10D1360")
            .hasMessageContaining("已被其他请求预留或重复登记");
        assertThat(executedSql(jdbc)).anyMatch(sql -> sql.contains("on conflict(request_id,code_value) do update")
            && sql.contains("where plm_mold_code_reservation_code.state in ('released','superseded')"));
    }

    @Test
    void phoneGroupResolutionUsesAWriteCapableTransactionForItsShareLock() throws Exception {
        var method = UnifiedDingTalkCodingService.class.getMethod("resolvePhoneGroup",
            UnifiedDingTalkCodingService.PhoneGroupRequest.class);
        Transactional transaction = method.getAnnotation(Transactional.class);

        assertThat(transaction).isNotNull();
        assertThat(transaction.readOnly()).isFalse();
    }

    @Test
    void legacyConnectorCanGenerateMoldCodeForAnArchivedProductLine() {
        JdbcTemplate jdbc = jdbcForMoldResolution();
        when(jdbc.queryForList(contains("select p.product_id as \"productLineId\""), any(Object[].class)))
            .thenReturn(List.of(new java.util.LinkedHashMap<>(Map.of(
                "productLineId", 10L, "productName", "亮甲 2.0", "productSpecificCode", "BA",
                "declaredMaterials", "TPU", "status", "archived"))));
        UnifiedDingTalkCodingService service = service(jdbc, new MoldApplicationProperties());

        var result = service.resolveLegacyMold(new UnifiedDingTalkCodingService.MoldResolutionRequest(
            "approval:mold:archived-line", "亮甲 2.0", "IP 17 Pro", "IP 17 Pro", 10L, 72L,
            "1360", false, "5G", "new", "large", "", null, null,
            null, null, null, null, 2));

        assertThat(result).containsEntry("resolutionStatus", "new")
            .containsEntry("generatedCodes", "MBA10D1360");
    }

    @Test
    void approvalConfirmsTheReservationMadeByGenerationWithTheSameInstanceId() throws Exception {
        JdbcTemplate jdbc = jdbcForMoldResolution();
        UnifiedDingTalkCodingService service = service(jdbc, new MoldApplicationProperties());
        var generated = service.resolveLegacyMold(new UnifiedDingTalkCodingService.MoldResolutionRequest(
            "approval-verified-1", "亮甲", "IP 17 PRO", "IP 17 PRO", 10L, 72L,
            "1360", true, "5G", "new", "large", "", null, null,
            null, null, null, null, 2));
        String stored = new ObjectMapper().writeValueAsString(generated);
        when(jdbc.queryForList(contains("from plm_mold_code_reservation"), any(Object[].class)))
            .thenReturn(List.of(Map.of("response", stored, "request_hash", "original-generation-hash")));

        var approved = new UnifiedDingTalkCodingService.MoldResolutionRequest(
            "approval-verified-1", "亮甲2.0", "another display name", "another display name", null, null,
            null, true, "5G", "new", "large", "", null, null,
            List.of("10"), null, null, List.of("MBA10D1360"), 2);
        assertThatThrownBy(() -> service.resolveLegacyMold(approved)).hasMessageContaining("同一请求ID");
        assertThat(service.verifyApprovedMold(approved, "Apple"))
            .containsEntry("generatedCodes", "MBA10D1360").containsEntry("resolutionStatus", "new");

        var conflicts = new UnifiedDingTalkCodingService.MoldResolutionRequest(
            "approval-verified-1", "亮甲2.0", "IP 17 PRO", "IP 17 PRO", 10L, 72L,
            "1360", true, "5G", "new", "precision", "", null, null,
            List.of("10"), null, null, List.of("MBA10J1360"), 2);
        assertThatThrownBy(() -> service.verifyApprovedMold(conflicts, "Apple"))
            .hasMessageContaining("与已登记的 PLM 编码预留不一致");
        assertThat(executedSql(jdbc).stream().filter(sql -> sql.contains("insert into plm_mold_code_reservation(")))
            .hasSize(1);
    }

    @Test
    void approvalReusesItsManuallyRegisteredReservationAndRejectsAConflictingPhone() throws Exception {
        JdbcTemplate jdbc = jdbcForMoldResolution();
        UnifiedDingTalkCodingService service = service(jdbc, new MoldApplicationProperties());
        String stored = """
            {"requestId":"manual-approval", "resolutionStatus":"new", "productLineId":10,
             "phoneModelId":72, "phoneModelCode":"1360", "generatedCodes":"MBA101360",
             "moldCodes":[{"code":"MBA101360","materialCode":"10"}], "manualCodeRegistration":true}
            """;
        when(jdbc.queryForList(contains("r.request_id in (?,?)"), eq("manual-approval"), eq("manual-approval"),
            eq("manual-approval:mold"))).thenReturn(List.of(Map.of("response", "{}", "linked", false),
                Map.of("response", stored, "linked", true)));
        var approved = new UnifiedDingTalkCodingService.MoldResolutionRequest(
            "manual-approval", "亮甲", "审批型号", "审批型号", null, null,
            null, false, null, "new", "large", null, null, null,
            null, null, null, List.of("MBA101360"), null);
        assertThat(service.verifyApprovedMold(approved, null))
            .containsEntry("generatedCodes", "MBA101360").containsEntry("manualCodeRegistration", true);

        var conflict = new UnifiedDingTalkCodingService.MoldResolutionRequest(
            "manual-approval", "亮甲", "审批型号", "审批型号", null, 73L,
            "1361", false, null, "new", "large", null, null, null,
            null, null, null, List.of("MBA101360"), null);
        assertThatThrownBy(() -> service.verifyApprovedMold(conflict, null))
            .hasMessageContaining("手机型号与 PLM 模具编码预留不一致");
        assertThat(executedSql(jdbc)).noneMatch(sql -> sql.contains("insert into plm_mold_code_reservation"));
    }

    @Test
    void legacyMoldResolutionKeepsTheNineDigitRuleEvenWhenItIncludesAHoleType() {
        JdbcTemplate jdbc = jdbcForMoldResolution();
        UnifiedDingTalkCodingService service = service(jdbc, new MoldApplicationProperties());

        var result = service.resolveLegacyMold(new UnifiedDingTalkCodingService.MoldResolutionRequest(
            "approval:mold:legacy", "亮甲", "IP 17 Pro", "IP 17 Pro", 10L, 72L,
            "1360", false, "5G", "new", "large", "", null, null,
            null, null, null, null, null));

        assertThat(result).containsEntry("resolutionStatus", "new")
            .containsEntry("generatedCodes", "MBA101360");
    }

    @Test
    void moldResolutionRejectsSubmittedCodesThatDifferFromPlmGeneration() {
        JdbcTemplate jdbc = jdbcForMoldResolution();
        UnifiedDingTalkCodingService service = service(jdbc, new MoldApplicationProperties());
        var request = new UnifiedDingTalkCodingService.MoldResolutionRequest(
            "approval:mold:mismatch", "亮甲", "IP 17 Pro", "IP 17 Pro", 10L, 72L,
            "1360", false, "5G", "new", "large", "", null, null,
            null, null, null, List.of("MBA10J1360"), 2);

        assertThatThrownBy(() -> service.resolveLegacyMold(request))
            .hasMessageContaining("与 PLM 主数据或共模关系核验结果不一致");
        assertThat(executedSql(jdbc)).noneMatch(sql -> sql.contains("insert into plm_mold_code_reservation"));
    }

    @Test
    void catalogKeepsHistoricalMoldPrefixesSeparateFromCompleteMoldCodes() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForList(anyString(), any(Object[].class))).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0, String.class);
            if (sql.contains("m.product_mold_code_id as \"id\"")) {
                return List.of(
                    new java.util.LinkedHashMap<>(java.util.Map.of(
                        "id", 1L, "moldCode", "MTQ10", "productSpecificCode", "TQ")),
                    new java.util.LinkedHashMap<>(java.util.Map.of(
                        "id", 2L, "moldCode", "MTQ10D1360", "productSpecificCode", "TQ")));
            }
            return List.of();
        });

        Map<String, Object> result = service(jdbc, new MoldApplicationProperties()).catalog(null);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> molds = (List<Map<String, Object>>) result.get("molds");

        assertThat(molds).extracting(row -> row.get("moldCode")).containsExactly("MTQ10", "MTQ10D1360");
        assertThat(molds.get(0)).containsEntry("completeMoldCode", false)
            .containsEntry("identityStatus", "historical_prefix")
            .containsEntry("phoneModelCode", "");
        assertThat(molds.get(1)).containsEntry("completeMoldCode", true)
            .containsEntry("identityStatus", "verified")
            .containsEntry("phoneModelCode", "1360");
    }

    @Test
    void catalogIncludesManufacturingRelationVersionAndItsMoldAndSkuIdentities() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForList(anyString(), any(Object[].class))).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0, String.class);
            if (sql.contains("from plm_manufacturing_relation r")) {
                Map<String, Object> relation = new java.util.LinkedHashMap<>();
                relation.put("relationId", 41L);
                relation.put("relationVersion", 3L);
                relation.put("productLineId", 10L);
                relation.put("phoneModelId", 72L);
                relation.put("phoneModelCode", "1360");
                relation.put("holeType", "large");
                relation.put("sharedMaterial", false);
                relation.put("skuIdsJson", "[]");
                relation.put("skusJson", "[]");
                relation.put("moldPartsJson", "[{\"partType\":\"TPU\",\"moldCode\":\"MTQ10D1360\"}]");
                return List.of(relation);
            }
            return List.of();
        });

        Map<String, Object> result = service(jdbc, new MoldApplicationProperties()).catalog(null);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> relations = (List<Map<String, Object>>) result.get("manufacturingRelations");
        assertThat(relations).hasSize(1);
        assertThat(relations.get(0)).containsEntry("relationId", 41L)
            .containsEntry("relationVersion", 3L)
            .containsEntry("phoneModelCode", "1360")
            .containsEntry("holeType", "large")
            .containsEntry("sharedMaterial", false)
            .containsEntry("skuIds", List.of());
        assertThat((List<?>) relations.get(0).get("moldParts"))
            .singleElement()
            .asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.MAP)
            .containsEntry("partType", "TPU")
            .containsEntry("moldCode", "MTQ10D1360");
    }

    @Test
    void phoneGroupResolutionReturnsOnlyExplicitPlmMembers() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForList(anyString(), any(Object[].class))).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0, String.class);
            if (sql.contains("select p.product_id as \"productLineId\"")) {
                return List.of(new java.util.LinkedHashMap<>(Map.of(
                    "productLineId", 10L, "productName", "亮甲",
                    "productSpecificCode", "BA", "declaredMaterials", "TPU")));
            }
            if (sql.contains("from plm_phone_model_combination\n")) {
                return List.of(combination(1L, 17L));
            }
            if (sql.contains("from plm_phone_model_combination_member member")) {
                return List.of(
                    combinationMember(17L, "IP 17 Pro", "1144", 170L, true),
                    combinationMember(18L, "IP 18 Pro", "1145", 180L, false));
            }
            return List.of();
        });
        when(jdbc.queryForList(org.mockito.ArgumentMatchers.contains("material_codes::text"),
            eq(String.class), any(Object[].class))).thenReturn(List.of());
        when(jdbc.queryForObject(anyString(), eq(Long.class), any(Object[].class))).thenReturn(1L);
        when(jdbc.queryForObject(anyString(), eq(Boolean.class), any(Object[].class))).thenReturn(false);

        Map<String, Object> result = service(jdbc, new MoldApplicationProperties()).resolvePhoneGroup(
            new UnifiedDingTalkCodingService.PhoneGroupRequest(10L, null, "IP 17 Pro / 18 Pro"));

        assertThat(result).containsEntry("status", "ready")
            .containsEntry("combinationId", 1L)
            .containsEntry("moldCodeBasePhoneModelId", 17L)
            .containsEntry("phoneModelCodes", List.of("1144", "1145"));
        assertThat(result.get("members")).isEqualTo(List.of(
            Map.of("phoneModelId", 17L, "modelName", "IP 17 Pro", "phoneModelCode", "1144",
                "codeItemId", 170L, "brandName", "Apple", "networkType", "5G", "moldCodeBase", true),
            Map.of("phoneModelId", 18L, "modelName", "IP 18 Pro", "phoneModelCode", "1145",
                "codeItemId", 180L, "brandName", "Apple", "networkType", "5G", "moldCodeBase", false)));
    }

    @Test
    void multiPhoneReuseReturnsTheRequestedRelationAndVersion() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForList(anyString(), any(Object[].class))).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0, String.class);
            if (sql.contains("select p.product_id as \"productLineId\"")) {
                return List.of(new java.util.LinkedHashMap<>(Map.of(
                    "productLineId", 10L, "productName", "亮甲",
                    "productSpecificCode", "BA", "declaredMaterials", "TPU")));
            }
            if (sql.contains("from plm_phone_model_combination\n")) {
                return List.of(combination(1L, 17L));
            }
            if (sql.contains("from plm_phone_model_combination_member member")) {
                return List.of(
                    combinationMember(17L, "IP 17 Pro", "1144", 170L, true),
                    combinationMember(18L, "IP 18 Pro", "1145", 180L, false));
            }
            if (sql.contains("from plm_mold_entity_code_mapping m")) {
                return List.of(
                    Map.of("phoneModelId", 17L, "materialCode", "10", "mappingCode", "MBA10D1144",
                        "entityId", 501L, "moldSetId", 700L, "primaryCode", "MBA10D1144", "relationId", 101L),
                    Map.of("phoneModelId", 18L, "materialCode", "10", "mappingCode", "MBA10D1145",
                        "entityId", 501L, "moldSetId", 700L, "primaryCode", "MBA10D1144", "relationId", 101L));
            }
            if (sql.contains("from plm_manufacturing_relation")) {
                return List.of(
                    Map.of("relationId", 101L, "version", 3L, "phoneModelId", 17L,
                        "moldSetId", 700L, "itemId", 1L),
                    Map.of("relationId", 202L, "version", 5L, "phoneModelId", 18L,
                        "moldSetId", 700L, "itemId", 1L));
            }
            if (sql.contains("from plm_collaboration_mold_part part")) {
                return List.of(Map.of("partType", "TPU", "materialCode", "10", "code", "MBA10D1144",
                    "physicalStatus", "confirmed", "partStatus", "ready"));
            }
            if (sql.contains("from plm_mold_code_reservation")
                || sql.contains("from plm_dingtalk_mold_resolution")) {
                return List.of();
            }
            return List.of();
        });
        when(jdbc.queryForList(org.mockito.ArgumentMatchers.contains("material_codes::text"),
            eq(String.class), any(Object[].class))).thenReturn(List.of());
        when(jdbc.queryForObject(anyString(), eq(Long.class), any(Object[].class))).thenReturn(1L);
        when(jdbc.queryForObject(anyString(), eq(Boolean.class), any(Object[].class))).thenReturn(false);
        when(jdbc.queryForObject(anyString(), eq(Object.class), any(Object[].class))).thenReturn(1L);
        when(jdbc.update(anyString(), any(Object[].class))).thenReturn(1);

        var result = service(jdbc, new MoldApplicationProperties()).resolveLegacyMold(
            new UnifiedDingTalkCodingService.MoldResolutionRequest(
                "approval:mold:group-version", "亮甲", "IP 17 Pro / 18 Pro", "IP 17 Pro / 18 Pro",
                10L, null, null, false, "5G", "reuse", "large", "", 202L, 5L,
                List.of("10"), null, List.of("1144", "1145"), List.of("MBA10D1144"), 2));

        assertThat(result).containsEntry("resolutionStatus", "reuse")
            .containsEntry("relationId", 202L)
            .containsEntry("relationVersion", 5L)
            .containsEntry("relationIds", List.of(101L, 202L))
            .containsEntry("relationVersions", List.of(3L, 5L));
    }

    private UnifiedDingTalkCodingService service(JdbcTemplate jdbc, MoldApplicationProperties properties) {
        var service = new UnifiedDingTalkCodingService(jdbc, new ObjectMapper(),
            new ProductBusinessCodeGenerator(), properties);
        ReflectionTestUtils.setField(service, "phoneCombinations", new DingTalkPhoneModelCombinationService(jdbc));
        return service;
    }

    private JdbcTemplate jdbcWithNoKnownPhones() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForList(anyString(), any(Object[].class))).thenReturn(List.of());
        when(jdbc.queryForObject(anyString(), eq(Object.class), any(Object[].class))).thenReturn(1L);
        when(jdbc.queryForObject(anyString(), eq(Integer.class))).thenReturn(1299);
        AtomicLong ids = new AtomicLong(70L);
        when(jdbc.queryForObject(anyString(), eq(Long.class), any(Object[].class)))
            .thenAnswer(invocation -> ids.getAndIncrement());
        when(jdbc.update(anyString(), any(Object[].class))).thenReturn(1);
        return jdbc;
    }

    private JdbcTemplate jdbcForMoldResolution() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForList(anyString(), any(Object[].class))).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0, String.class);
            if (sql.contains("p.product_id as \"productLineId\"")) {
                return List.of(new java.util.LinkedHashMap<>(java.util.Map.of(
                    "productLineId", 10L, "productName", "亮甲",
                    "productSpecificCode", "BA", "declaredMaterials", "TPU")));
            }
            if (sql.contains("m.id as \"phoneModelId\"")) {
                return List.of(java.util.Map.of("phoneModelId", 72L, "modelName", "IP 17 Pro",
                    "codeItemId", 70L, "phoneModelCode", "1360", "brandName", "Apple", "networkType", "5G"));
            }
            return List.of();
        });
        when(jdbc.queryForList(org.mockito.ArgumentMatchers.contains("material_codes::text"),
            eq(String.class), any(Object[].class))).thenReturn(List.of());
        when(jdbc.queryForObject(anyString(), eq(Object.class), any(Object[].class))).thenReturn(1L);
        when(jdbc.queryForObject(anyString(), eq(Long.class), any(Object[].class))).thenReturn(1L);
        when(jdbc.queryForObject(anyString(), eq(Boolean.class), any(Object[].class))).thenReturn(false);
        when(jdbc.update(anyString(), any(Object[].class))).thenReturn(1);
        return jdbc;
    }

    private List<String> executedSql(JdbcTemplate jdbc) {
        return mockingDetails(jdbc).getInvocations().stream()
            .map(invocation -> invocation.getArgument(0))
            .filter(String.class::isInstance)
            .map(String.class::cast)
            .toList();
    }

    private Map<String, Object> phoneGroupMember(long itemId, long phoneId, String modelName,
                                                  String phoneCode, long codeItemId) {
        Map<String, Object> row = new java.util.LinkedHashMap<>();
        row.put("itemId", itemId);
        row.put("phoneModelId", phoneId);
        row.put("modelName", modelName);
        row.put("phoneStatus", "enabled");
        row.put("phoneDeletedFlag", 0);
        row.put("networkType", "5G");
        row.put("brandName", "Apple");
        row.put("brandStatus", "enabled");
        row.put("codeItemId", codeItemId);
        row.put("phoneModelCode", phoneCode);
        row.put("pcConfirmed", true);
        row.put("tpuConfirmed", true);
        row.put("evidence", "同一实物套试模确认");
        return row;
    }

    private Map<String, Object> combination(long id, long basePhoneId) {
        return Map.of("combinationId", id, "productLineId", 10L,
            "combinationName", "IP 17 Pro / 18 Pro", "normalizedName", "ip 17 pro/18 pro",
            "versionNo", 1, "moldCodeBasePhoneModelId", basePhoneId);
    }

    private Map<String, Object> combinationMember(long phoneId, String name, String code,
                                                  long codeItemId, boolean base) {
        return Map.ofEntries(
            Map.entry("phoneModelId", phoneId), Map.entry("memberOrder", base ? 1 : 2),
            Map.entry("codeItemId", codeItemId), Map.entry("modelName", name),
            Map.entry("phoneStatus", "enabled"), Map.entry("phoneDeletedFlag", 0),
            Map.entry("networkType", "5G"), Map.entry("brandName", "Apple"),
            Map.entry("brandStatus", "enabled"), Map.entry("brandDeletedFlag", 0),
            Map.entry("phoneModelCode", code), Map.entry("codeStatus", "enabled"),
            Map.entry("codeDeletedFlag", 0));
    }
}
