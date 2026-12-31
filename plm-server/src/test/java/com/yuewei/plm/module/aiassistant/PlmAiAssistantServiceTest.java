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
            "aliases", List.of("Apple iPhone 18 Pro")), Map.of("modelCode", "1152", "modelName", "Apple iPhone 17")));
        var planned = new MoldSalesAnalyticsService.Query("", "", "all", List.of(), List.of(), List.of(),
            List.of("product", "model", "color"));

        assertThat(PlmAiAssistantService.isSalesFollowUp("Apple iPhone 18 Pro呢", List.of(previous), options)).isTrue();
        assertThat(PlmAiAssistantService.isSalesFollowUp("Apple iPhone 18 Pro好看吗", List.of(previous), options)).isFalse();
        assertThat(PlmAiAssistantService.isSalesFollowUp("我只要型号代码1152的", List.of(previous), options)).isTrue();
        var query = service.applyKnownModel(planned, "Apple iPhone 18 Pro呢", List.of(previous), options);

        assertThat(query.source()).isEqualTo("self");
        assertThat(query.startDate()).isEqualTo("2026-01-01");
        assertThat(query.endDate()).isEqualTo("2026-12-31");
        assertThat(query.productKeys()).containsExactly("self:12");
        assertThat(query.modelCodes()).containsExactly("1801");
        assertThat(query.groupBy()).containsExactly("model");

        var misparsedColor = new MoldSalesAnalyticsService.Query("", "", "all", List.of(), List.of(), List.of("18"), List.of("color"));
        var firstQuestion = service.applyKnownModel(misparsedColor, "iPhone 18 Pro卖的怎么样", List.of(), options);
        assertThat(firstQuestion.modelCodes()).containsExactly("1801");
        assertThat(firstQuestion.colorKeys()).isEmpty();
        assertThat(firstQuestion.groupBy()).containsExactly("model");
    }

    @Test
    void resolvesAStandaloneModelGenerationFromTheLastModelFamilyAndClearsNumericColorGuess() {
        var previous = Map.<String, Object>of(
            "role", "assistant",
            "capability", "sales_analytics",
            "evidence", "[{\"type\":\"sales_statistics\",\"query\":{\"source\":\"all\",\"startDate\":\"\",\"endDate\":\"\",\"productKeys\":[],\"modelCodes\":[\"1800\"],\"colorKeys\":[],\"groupBy\":[\"model\"]}}]");
        var options = Map.<String, Object>of("models", List.of(
            Map.of("modelCode", "1800", "modelName", "Apple iPhone 18 Pro"),
            Map.of("modelCode", "1700", "modelName", "Apple iPhone 17"),
            Map.of("modelCode", "1701", "modelName", "Apple iPhone 17 Pro")));
        var planned = new MoldSalesAnalyticsService.Query("", "", "all", List.of(), List.of(), List.of("17"), List.of("color"));

        assertThat(PlmAiAssistantService.isSalesFollowUp("17的销量呢", List.of(previous), options)).isTrue();
        var modelQuery = service.applyKnownModel(planned, "17的销量呢", List.of(previous), options);
        var query = service.applySalesFollowUpContext(modelQuery, "17的销量呢", List.of(previous), options);

        assertThat(query.modelCodes()).containsExactly("1700", "1701");
        assertThat(query.colorKeys()).isEmpty();
        assertThat(query.groupBy()).containsExactly("model");
    }

    @Test
    void resolvesAModelFamilyFromItsNameAndGenerationWithoutAnExactVariantName() {
        var options = Map.<String, Object>of("models", List.of(
            Map.of("modelCode", "1800", "modelName", "Apple iPhone 18 Pro Max", "aliases", List.of("iPhone 18 Pro Max")),
            Map.of("modelCode", "1801", "modelName", "Apple iPhone 18 Pro", "aliases", List.of("iPhone 18 Pro"))));
        var planned = new MoldSalesAnalyticsService.Query("", "", "all", List.of(), List.of(), List.of(), List.of("product", "model", "color"));

        var query = service.applyKnownModel(planned, "iPhone 18卖的怎么样", List.of(), options);

        assertThat(query.modelCodes()).containsExactly("1800", "1801");
        assertThat(query.groupBy()).containsExactly("model");
    }

    @Test
    void rerunsARequestedProductBreakdownWhenTheUserSaysCheckIt() {
        var previous = Map.<String, Object>of(
            "role", "assistant",
            "capability", "sales_analytics",
            "evidence", "[{\"type\":\"sales_statistics\",\"query\":{\"source\":\"all\",\"startDate\":\"\",\"endDate\":\"\",\"productKeys\":[\"self:12\"],\"modelCodes\":[\"1152\"],\"colorKeys\":[],\"groupBy\":[\"model\"]}}]");
        var pendingBreakdown = Map.<String, Object>of("role", "user", "content", "按产品区分");
        var rejectedBreakdown = Map.<String, Object>of("role", "assistant", "capability", "chat", "content", "好的");
        var retry = Map.<String, Object>of("role", "user", "content", "查一下");
        var history = List.of(previous, pendingBreakdown, rejectedBreakdown, retry);
        var planned = new MoldSalesAnalyticsService.Query("", "", "all", List.of(), List.of(), List.of(), List.of("model"));

        assertThat(PlmAiAssistantService.isSalesFollowUp("查一下", history)).isTrue();
        var query = service.applySalesFollowUpContext(planned, "查一下", history, Map.of("models", List.of()));

        assertThat(query.modelCodes()).containsExactly("1152");
        assertThat(query.productKeys()).containsExactly("self:12");
        assertThat(query.groupBy()).containsExactly("product");
    }

    @Test
    void findsProductsForAQuestionAboutWhichProductsSold() {
        var previous = Map.<String, Object>of(
            "role", "assistant",
            "capability", "sales_analytics",
            "evidence", "[{\"type\":\"sales_statistics\",\"query\":{\"source\":\"all\",\"startDate\":\"\",\"endDate\":\"\",\"productKeys\":[\"self:12\"],\"modelCodes\":[\"1152\"],\"colorKeys\":[],\"groupBy\":[\"model\"]}}]");
        var planned = new MoldSalesAnalyticsService.Query("", "", "all", List.of(), List.of(), List.of(), List.of("model"));
        var query = service.applySalesFollowUpContext(planned, "都是哪些产品卖的？", List.of(previous), Map.of("models", List.of()));

        assertThat(query.productKeys()).isEmpty();
        assertThat(query.modelCodes()).containsExactly("1152");
        assertThat(query.groupBy()).containsExactly("product");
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
