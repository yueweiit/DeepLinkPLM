package com.yuewei.plm.module.aiassistant;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuewei.plm.module.moldsales.MoldSalesAnalyticsService;
import java.util.List;
import java.util.Map;
import com.yuewei.plm.common.exception.BusinessException;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PlmAiAssistantServiceTest {
    private final PlmAiAssistantService service = new PlmAiAssistantService(null, new ObjectMapper(), null, null, null);

    @Test
    void parsesInclusiveDateBoundsAndMultipleDimensionsWithPrivateColorKeys() {
        var query = service.parseSalesPlan("""
            {"source":"all","startDate":"2026-12-01","endDate":"2026-12-31",
             "productKeys":["self:12","partner:45"],"modelCodes":["1121"],
             "colorKeys":["supplier:SUP-1:88","unmapped"],"groupBy":["model","color"]}
            """);

        assertThat(query.startDate()).isEqualTo("2026-12-01");
        assertThat(query.endDate()).isEqualTo("2026-12-31");
        assertThat(query.productKeys()).containsExactly("self:12", "partner:45");
        assertThat(query.modelCodes()).containsExactly("1121");
        assertThat(query.colorKeys()).containsExactly("supplier:SUP-1:88", "unmapped");
        assertThat(query.groupBy()).containsExactly("model", "color");
    }

    @Test
    void rejectsNonJsonSalesPlansInsteadOfRunningAnUnboundedQuery() {
        assertThatThrownBy(() -> service.parseSalesPlan("SELECT * FROM sales"))
            .isInstanceOf(BusinessException.class);
    }

    @Test
    void recognizesNaturalSalesQuestionsAboutHowAProductSells() {
        assertThat(PlmAiAssistantService.looksLikeSalesQuestion("iPhone 18卖的怎么样")).isTrue();
        assertThat(PlmAiAssistantService.looksLikeSalesQuestion("这个型号好不好卖")).isTrue();
    }

    @Test
    void routesKnownModelFollowUpsAndKeepsThePreviousSalesScope() {
        var previous = Map.<String, Object>of(
            "role", "assistant",
            "capability", "sales_analytics",
            "evidence", "[{\"type\":\"sales_statistics\",\"query\":{\"source\":\"self\",\"startDate\":\"2026-01-01\",\"endDate\":\"2026-12-31\",\"productKeys\":[\"self:12\"],\"modelCodes\":[\"1800\"],\"colorKeys\":[],\"groupBy\":[\"model\"]}}]");
        var options = Map.<String, Object>of("models", List.of(Map.of(
            "modelCode", "1801",
            "modelName", "iPhone 18 Pro",
            "aliases", List.of("Apple iPhone 18 Pro"))));
        var planned = new MoldSalesAnalyticsService.Query("", "", "all", List.of(), List.of(), List.of(),
            List.of("product", "model", "color"));

        assertThat(PlmAiAssistantService.isSalesFollowUp("Apple iPhone 18 Pro呢", List.of(previous), options)).isTrue();
        var query = service.applyKnownModel(planned, "Apple iPhone 18 Pro呢", List.of(previous), options);

        assertThat(query.source()).isEqualTo("self");
        assertThat(query.startDate()).isEqualTo("2026-01-01");
        assertThat(query.endDate()).isEqualTo("2026-12-31");
        assertThat(query.productKeys()).containsExactly("self:12");
        assertThat(query.modelCodes()).containsExactly("1801");
        assertThat(query.groupBy()).containsExactly("model");

        var firstQuestion = service.applyKnownModel(planned, "iPhone 18 Pro卖的怎么样", List.of(), options);
        assertThat(firstQuestion.modelCodes()).containsExactly("1801");
        assertThat(firstQuestion.groupBy()).containsExactly("model");
    }

    @Test
    void summarizesAColorQuestionByColorAndExpandsAColorComparisonFollowUp() {
        var selectedColor = new MoldSalesAnalyticsService.Query("", "", "all", List.of(), List.of(), List.of("02"),
            List.of("product", "model", "color"));
        var first = service.applyColorFollowUp(selectedColor, "我想知道negro这个颜色卖得怎么样", List.of());

        assertThat(first.colorKeys()).containsExactly("02");
        assertThat(first.groupBy()).containsExactly("color");
        var products = service.applyColorFollowUp(selectedColor, "哪些产品的negro颜色卖得好", List.of());
        assertThat(products.groupBy()).containsExactly("product", "color");

        var previous = Map.<String, Object>of(
            "role", "assistant",
            "capability", "sales_analytics",
            "evidence", "[{\"type\":\"sales_statistics\",\"query\":{\"source\":\"all\",\"startDate\":\"\",\"endDate\":\"\",\"productKeys\":[],\"modelCodes\":[],\"colorKeys\":[\"02\"],\"groupBy\":[\"color\"]}}]");
        var compare = service.applyColorFollowUp(selectedColor, "你觉得这个颜色热销吗？和所有颜色相比", List.of(previous));

        assertThat(compare.colorKeys()).isEmpty();
        assertThat(compare.groupBy()).containsExactly("color");
        var shortFollowUp = service.applyColorFollowUp(selectedColor, "统计全部的", List.of(previous));
        assertThat(shortFollowUp.colorKeys()).isEmpty();
        assertThat(shortFollowUp.groupBy()).containsExactly("color");
        assertThat(PlmAiAssistantService.isSalesFollowUp("统计全部的", List.of(previous))).isTrue();
    }
}
