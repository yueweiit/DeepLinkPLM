package com.yuewei.plm.module.integration.mes;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuewei.plm.module.integration.crm.openapi.CrmTokenCodec;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;

import static org.assertj.core.api.Assertions.assertThat;

@EnabledIfEnvironmentVariable(named = "PLM_MES_TEST_DB_URL", matches = "jdbc:postgresql://127\\.0\\.0\\.1:15531/plm_mes_test")
class MesMoldCodePostgresTest {
    private static final ObjectMapper JSON = new ObjectMapper().findAndRegisterModules();
    private static JdbcTemplate admin;
    private static JdbcTemplate jdbc;
    private static String schema;
    private static MesMoldCodeCatalog catalog;

    @BeforeAll
    static void loadFixture() throws Exception {
        String url = System.getenv("PLM_MES_TEST_DB_URL");
        schema = "mes_it_" + UUID.randomUUID().toString().replace("-", "");
        admin = new JdbcTemplate(new DriverManagerDataSource(url, "postgres", ""));
        admin.execute("create schema " + schema);
        jdbc = new JdbcTemplate(new DriverManagerDataSource(url + "?currentSchema=" + schema, "postgres", ""));
        try (var fixture = new ClassPathResource("mes/mold-codes.sql").getInputStream()) {
            jdbc.execute(new String(fixture.readAllBytes(), StandardCharsets.UTF_8));
        }
        catalog = new MesMoldCodeCatalog(jdbc, JSON);
    }

    @AfterAll
    static void removeFixture() {
        if (admin != null) admin.execute("drop schema " + schema + " cascade");
    }

    @Test
    void exportsCompleteCodesAcrossSourcesAndTraversesEveryPageOnce() {
        var all = new ArrayList<String>();
        String after = "";
        for (int pageNumber = 0; pageNumber < 10; pageNumber++) {
            var page = catalog.page("", "", after, 2);
            all.addAll(page.items().stream().map(MesMoldCodeCatalog.MoldCode::codeKey).toList());
            if (!page.hasMore()) {
                assertThat(page.nextCursor()).isNull();
                break;
            }
            assertThat(page.nextCursor()).isEqualTo(all.get(all.size() - 1));
            after = page.nextCursor();
        }
        assertThat(all).containsExactly("MBA101199", "MBA10J0185", "MBA20H0185", "MBA20J0185", "MBA301199",
            "MBD10D0185", "MFA10D0123", "MFA20H0092", "MZZ201999");

        var entries = catalog.page("BA", "0185", "", 50).items();
        assertThat(entries).extracting(MesMoldCodeCatalog.MoldCode::codeKey)
            .containsExactly("MBA10J0185", "MBA20H0185", "MBA20J0185");
        var tpu = entries.get(0);
        assertThat(tpu.moldCode()).isEqualTo("MBA10J0185");
        assertThat(tpu.originalCodes()).containsExactly("MBA10J0185", "mba10j0185");
        assertThat(tpu.sources()).containsExactly("ERP_CATALOG", "MOLD_ARCHIVE", "PHYSICAL_PART", "PRODUCT_REGISTRY");
        assertThat(tpu.material()).isEqualTo("TPU");
        assertThat(tpu.holeMarker()).isEqualTo("J");
        assertThat(tpu.referencePhoneModelCode()).isEqualTo("0185");
        assertThat(tpu.referencePhoneModels()).extracting(MesMoldCodeCatalog.Phone::phoneModelId).containsExactly("1", "2");
        assertThat(tpu.applicablePhones()).filteredOn(f -> f.phoneModelId().equals("1"))
            .extracting(MesMoldCodeCatalog.Fit::moldSetId).containsExactly("1000", "1001");
    }

    @Test
    void returnsOriginalCodeForSharedModelsAndKeepsEachMaterialIndependent() {
        var rows = catalog.page("BA", "0186", "", 20).items();
        assertThat(rows).extracting(MesMoldCodeCatalog.MoldCode::codeKey).containsExactly("MBA10J0185");
        assertThat(rows.get(0).applicablePhones()).filteredOn(f -> f.phoneModelCode().equals("0186"))
            .singleElement().satisfies(fit -> {
                assertThat(fit.mappingCode()).isEqualTo("MBA10J0186");
                assertThat(fit.relationshipType()).isEqualTo("ENGINEERING_MAPPING");
                assertThat(fit.holeType()).isEqualTo("precision");
                assertThat(fit.structureDescription()).isEqualTo("结构 A");
            });
        assertThat(catalog.page("BA", "0188", "", 20).items()).isEmpty();

        var legacy = catalog.page("BA", "0187", "", 20).items();
        assertThat(legacy).singleElement().satisfies(row -> {
            assertThat(row.moldCode()).isEqualTo("MBA101199");
            assertThat(row.holeMarker()).isNull();
            assertThat(row.referencePhoneModelCode()).isEqualTo("1199");
            assertThat(row.applicablePhones()).singleElement().satisfies(fit -> {
                assertThat(fit.holeType()).isEqualTo("precision");
                assertThat(fit.mappingCode()).isNull();
            });
        });
    }

    @Test
    void keepsUnlinkedAndConflictingOriginalsVisibleForReview() {
        var source = catalog.page("ZZ", "", "", 20).items().get(0);
        assertThat(source.moldCode()).isEqualTo("MZZ201999");
        assertThat(source.productId()).isNull();
        assertThat(source.associationStatus()).isEqualTo("NEEDS_REVIEW");
        assertThat(source.reviewReasons()).contains("PRODUCT_LINK_UNRESOLVED", "REFERENCE_PHONE_LINK_UNRESOLVED", "SOURCE_CATALOG_ONLY");
        assertThat(source.applicablePhones()).isEmpty();
        var conflict = catalog.page("BD", "0185", "", 20).items().get(0);
        assertThat(conflict.reviewReasons()).contains("PRODUCT_CODE_CONFLICT");
        assertThat(catalog.page("BA", "1199", "", 20).items()).filteredOn(row -> row.materialCode().equals("30"))
            .singleElement().satisfies(row -> {
                assertThat(row.material()).isNull();
                assertThat(row.reviewReasons()).contains("MATERIAL_CODE_CONFLICT");
            });
    }

    @Test
    void checksTheDedicatedServiceAccountInPostgres() throws Exception {
        for (long id : List.of(101L, 102L, 103L)) {
            var properties = new MesOpenApiProperties();
            properties.setEnabled(true);
            properties.setServiceUserId(id);
            properties.setTokenDigests(List.of(CrmTokenCodec.hash("mes-postgres-test-token")));
            var filter = new MesOpenApiSecurityConfig.MesBearerFilter(properties, jdbc, JSON);
            var request = new MockHttpServletRequest("GET", MesOpenApiSecurityConfig.MOLD_CODES_PATH);
            request.addHeader("Authorization", "Bearer mes-postgres-test-token");
            var response = new MockHttpServletResponse();
            filter.doFilter(request, response, (req, res) -> {
                assertThat(SecurityContextHolder.getContext().getAuthentication().getPrincipal()).isEqualTo(101L);
            });
            assertThat(response.getStatus()).isEqualTo(id == 101L ? 200 : 403);
            assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
        }
    }
}
