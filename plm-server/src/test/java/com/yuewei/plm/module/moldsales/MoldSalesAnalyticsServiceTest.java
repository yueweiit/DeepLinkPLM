package com.yuewei.plm.module.moldsales;

import com.yuewei.plm.common.exception.BusinessException;
import com.yuewei.plm.module.pilot.PilotAccessService;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class MoldSalesAnalyticsServiceTest {
    private JdbcTemplate jdbc;
    private PilotAccessService access;
    private MoldSalesService moldSales;
    private MoldSalesAnalyticsService service;

    @BeforeEach
    void setUp() {
        jdbc = mock(JdbcTemplate.class);
        access = mock(PilotAccessService.class);
        moldSales = mock(MoldSalesService.class);
        when(access.hasPermission("collaboration:view")).thenReturn(true);
        when(access.hasPermission("partner:view")).thenReturn(true);
        when(access.isExternal()).thenReturn(false);
        when(access.visibleSqlClause(anyString(), anyString())).thenReturn("true");
        when(moldSales.finishedProfiles()).thenReturn(Set.of());
        service = new MoldSalesAnalyticsService(jdbc, access, moldSales);
    }

    @Test
    void queryUsesInclusiveDatesAndExactProductModelAndPrivateColorKeys() {
        when(jdbc.queryForList(anyString(), any(Object[].class))).thenReturn(List.of());

        var result = service.query(new MoldSalesAnalyticsService.Query(
            "2026-12-01", "2026-12-31", "all", List.of("self:12", "partner:45"), List.of("1121"),
            List.of("02", "supplier:SUP-1:88", "unmapped"), List.of("model", "color")
        ));

        var sql = org.mockito.ArgumentCaptor.forClass(String.class);
        var args = org.mockito.ArgumentCaptor.forClass(Object[].class);
        verify(jdbc).queryForList(sql.capture(), args.capture());
        assertThat(sql.getValue()).contains(
            "business_date >= ?", "business_date <= ?", "\"productKey\" in (?,?)",
            "\"modelCode\" in (?)", "\"colorKey\" in (?,?) or \"colorKey\" is null",
            "supplier_color_key", "group by source,\"modelCode\",\"modelName\",\"colorCode\",\"colorKey\",\"colorName\""
        );
        assertThat(args.getValue()).containsExactly(
            "self", "partner", LocalDate.parse("2026-12-01"), LocalDate.parse("2026-12-31"),
            "self:12", "partner:45", "1121", "02", "supplier:SUP-1:88"
        );
        assertThat(result).containsEntry("startDate", "2026-12-01").containsEntry("endDate", "2026-12-31");
    }

    @Test
    void optionsIncludeMaintainedModelsWithoutSalesAndPreserveAliases() {
        when(jdbc.queryForList(anyString())).thenReturn(List.of(
            Map.of("source", "partner", "productKey", "partner:45", "productName", "合作壳",
                "productLineId", 0L, "developmentMode", "partner", "modelCode", "1121", "modelName", "机型 A",
                "colorCode", "02", "colorKey", "supplier:SUP-1:88", "colorName", "蓝色 · SUP-1")
        ), List.of(Map.of("modelCode", "1801", "catalogName", "Apple iPhone 18 Pro",
            "memberName", "iPhone 18 Pro", "brandName", "Apple", "modelAlias", "iPhone 18P")));

        var result = service.options();

        @SuppressWarnings("unchecked")
        var products = (List<Map<String, Object>>) result.get("products");
        @SuppressWarnings("unchecked")
        var colors = (List<Map<String, Object>>) result.get("colors");
        @SuppressWarnings("unchecked")
        var models = (List<Map<String, Object>>) result.get("models");
        var optionSql = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(jdbc, org.mockito.Mockito.times(2)).queryForList(optionSql.capture());
        assertThat(products).singleElement().satisfies(product -> assertThat(product)
            .containsEntry("source", "partner").containsEntry("productKey", "partner:45"));
        assertThat(colors).singleElement().satisfies(color -> assertThat(color)
            .containsEntry("filterKey", "supplier:SUP-1:88").containsEntry("colorCode", "02"));
        assertThat(models).hasSize(2).anySatisfy(model -> assertThat(model)
            .containsEntry("modelCode", "1801").containsEntry("modelName", "Apple iPhone 18 Pro")
            .containsEntry("aliases", List.of("Apple iPhone 18 Pro", "iPhone 18 Pro", "iPhone 18P")));
        assertThat(optionSql.getAllValues().get(1)).contains("to_jsonb(m)->>'deleted_flag'", "to_jsonb(b)->>'deleted_flag'")
            .doesNotContain("m.deleted_flag", "b.deleted_flag");
    }

    @Test
    void inaccessibleSalesSourceIsRejectedBeforeRunningAQuery() {
        when(access.hasPermission("collaboration:view")).thenReturn(false);
        when(access.hasPermission("partner:view")).thenReturn(true);

        assertThatThrownBy(() -> service.query(new MoldSalesAnalyticsService.Query(
            null, null, "self", List.of(), List.of(), List.of(), List.of("product")
        ))).isInstanceOf(BusinessException.class);

        verifyNoInteractions(jdbc);
    }
}
