package com.yuewei.plm.module.integration.erp.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuewei.plm.common.util.ProductBusinessCodeGenerator;
import com.yuewei.plm.module.integration.dingtalk.service.UnifiedDingTalkCodingService;
import com.yuewei.plm.module.product.service.ResearchProductCodingService;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;

class DingTalkProductCodeCatalogArchiveTest {
    @Test
    void erpCatalogAllowsArchivedProductLinesAndStillFiltersArchivedVariantsAndSkus() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.queryForList(anyString(), any(SqlParameterSource.class))).thenReturn(List.of());
        var sources = new ErpCatalogSources(jdbc, new ProductBusinessCodeGenerator(),
            mock(ResearchProductCodingService.class));

        sources.search(ErpCatalogSources.Kind.PRODUCT_GROUP, "", 0, 10);
        sources.search(ErpCatalogSources.Kind.FINISHED, "", 0, 10);

        ArgumentCaptor<String> queries = ArgumentCaptor.forClass(String.class);
        verify(jdbc, times(2)).queryForList(queries.capture(), any(SqlParameterSource.class));
        assertThat(queries.getAllValues().get(0))
            .contains("line.status<>'abandoned'")
            .doesNotContain("line.status not in ('archived','abandoned')");
        assertThat(queries.getAllValues().get(1))
            .contains("line.status<>'abandoned'")
            .contains("project.status not in ('archived','abandoned')")
            .contains("sku.status not in ('archived','abandoned')");
    }

    @Test
    void dingtalkApprovalCatalogRequestsArchivedProductSources() {
        ErpCatalogSources sources = mock(ErpCatalogSources.class);
        UnifiedDingTalkCodingService coding = mock(UnifiedDingTalkCodingService.class);
        when(coding.resolveProductLine("BA", 8L, null)).thenReturn(Map.of(
            "productLineId", 8L, "productSpecificCode", "BA", "productName", "亮甲 2.0"));
        when(sources.search(ErpCatalogSources.Kind.FINISHED, "1362", 0, 250, 8L))
            .thenReturn(new ErpCatalogSources.Slice(List.of(), false));
        when(sources.search(ErpCatalogSources.Kind.SEMI_FINISHED, "1362", 0, 250, 8L))
            .thenReturn(new ErpCatalogSources.Slice(List.of(), false));
        var catalog = new DingTalkProductCodeCatalog(sources, coding, new ProductBusinessCodeGenerator(),
            mock(ErpCatalogStore.class), mock(ErpCatalogClient.class));

        catalog.resolve("Xiaomi Redmi 17", "1362", 8L, "BA");

        verify(sources).search(ErpCatalogSources.Kind.FINISHED, "1362", 0, 250, 8L);
        verify(sources).search(ErpCatalogSources.Kind.SEMI_FINISHED, "1362", 0, 250, 8L);
    }
}
