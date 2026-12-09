package com.yuewei.plm.module.moldreference;

import static org.assertj.core.api.Assertions.*;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.util.List;
import java.util.Map;
import java.util.Set;

class ProjectPhoneCodeLookupTest {
    private static final Map<String, Object> APPLE =
            Map.of("name", "Apple", "aliases", List.of("IP", "iPhone"));

    @Test
    void derivesNamesOnlyFromTheSelectedMemberAndItsRegisteredAliases() {
        var member =
                Map.<String, Object>of(
                        "modelName",
                        "Apple iPhone 18 Pro",
                        "originalCodeName",
                        "IP 17 Pro",
                        "aliases",
                        List.of("IP 18 Pro", "IP 17 PRO／18 PRO"));
        assertThat(ProjectPhoneCodeLookup.registeredNames(member, APPLE))
                .containsExactly("Apple iPhone 18 Pro", "IP 18 Pro");
    }

    /**
     * Dedicated disposable database with the installed legacy resolver and exercised registry
     * entries.
     */
    @Test
    @EnabledIfEnvironmentVariable(
            named = "PLM_PHONE_CODE_LOOKUP_TEST_URL",
            matches = "jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/product_and_model_management")
    void unchangedRegistryResolvesUniqueActiveAliasesIncludingLeadingZeros() {
        var registry =
                new ProjectPhoneCodeLookup(
                        System.getenv("PLM_PHONE_CODE_LOOKUP_TEST_URL"),
                        "postgres",
                        System.getenv("PLM_BOM_CATALOG_TEST_PASSWORD"));
        assertThat(registry.verify(Set.of("Apple iPhone 17 PRO", "IP 17 PRO"), "1144"))
                .isEqualTo("1144");
        assertThat(registry.verify(Set.of("Apple iPhone 18 Pro", "IP 18 Pro"), "1217"))
                .isEqualTo("1217");
        assertThat(registry.verify(Set.of("Samsung Galaxy Z Fold6", "SM Galaxy Z Fold6"), "1349"))
                .isEqualTo("1349");
        assertThat(registry.verify(Set.of("MT G37/G47 5G"), "1304")).isEqualTo("1304");
        assertThat(registry.verify(Set.of("Legacy zero"), "0071")).isEqualTo("0071");
        assertThatThrownBy(() -> registry.verify(Set.of("IP 17 PRO", "IP 18 PRO"), "1144"))
                .hasMessageContaining("冲突");
        assertThatThrownBy(() -> registry.verify(Set.of("Disabled entry"), "1299"))
                .hasMessageContaining("停用");
        assertThatThrownBy(() -> registry.verify(Set.of("Missing"), "0001"))
                .hasMessageContaining("没有匹配");
    }
}
