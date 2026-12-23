package com.yuewei.plm.module.integration.crm.catalog;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.yuewei.plm.module.integration.crm.productlisting.CrmProductListingClient;
import com.yuewei.plm.module.integration.crm.productlisting.CrmProductListingPhotos;
import com.yuewei.plm.module.integration.crm.productlisting.CrmProductListingProperties;
import com.yuewei.plm.module.integration.crm.productlisting.CrmListingPublication;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class CrmPartnerProductListingClientTest {
    private final ObjectMapper json = new ObjectMapper();
    private final CrmProductListingClient.Delivery delivery = new CrmProductListingClient.Delivery(90, 71);
    private final Map<String, Object> sku = Map.of("internalSkuId", 101, "skuCode", "nba4030018502",
            "skuName", "合作 SKU", "phoneModelCode", "0185", "colorCode", "02", "color", "黑色");

    @Test void sendsApprovedProductAndSkuThroughTheExistingExternalContractAndReusesTheReceipt() throws Exception {
        var writes = new ArrayList<JsonNode>();
        var resultQueries = new ArrayList<String>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/crm/api/external/product/", exchange -> {
            try {
                switch (exchange.getRequestURI().getPath().substring("/crm/api/external/product/".length())) {
                    case "v2/result" -> {
                        resultQueries.add(exchange.getRequestURI().getQuery());
                        if (writes.isEmpty()) write(exchange, 400, "{\"code\":400,\"message\":\"外部标识尚未建档\"}");
                        else write(exchange, 200, envelope(receipt(writes.size() > 1, "UNPUBLISHED")));
                    }
                    case "v2/catalog" -> write(exchange, 200, envelope(json.readTree("""
                            [{"kind":"SPEC_TEMPLATE","id":"standard","name":"手机壳标准规格","revision":2,
                              "active":true,"legacyPhone":true,"legacyCombo":false,"hasVersion":false}]
                            """)));
                    case "v2/sync" -> {
                        writes.add(json.readTree(exchange.getRequestBody()));
                        write(exchange, 200, envelope(receipt(writes.size() > 1, "UNPUBLISHED")));
                    }
                    case "model/list" -> write(exchange, 200, envelope(json.readTree("""
                            [{"id":"phone-0185","phoneBrandId":"brand-1","modelCode":"0185","status":"ACTIVE"}]
                            """)));
                    case "color/list" -> write(exchange, 200, envelope(json.readTree("""
                            {"total":1,"records":[{"colorShortCode":"02","colorNameEn":"Black","colorNameEs":"Negro"}]}
                            """)));
                    default -> write(exchange, 404, "{\"code\":404}");
                }
            } finally {
                exchange.close();
            }
        });
        server.start();
        try {
            var config = new CrmCatalogProperties();
            config.setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort() + "/crm");
            config.setApiKey("isolated-crm-key");
            var photos = mock(CrmProductListingPhotos.class);
            when(photos.configured()).thenReturn(true);
            var refs = List.<Map<String,Object>>of(Map.of("id", 81));
            when(photos.urls(90, refs)).thenReturn(List.of("https://plm.example/confirmed-photo"));
            var adapter = new CrmPartnerProductListingClient(new CrmCatalogClient(config, json), photos,
                    new CrmProductListingProperties(), json);

            assertThat(adapter.ready()).isTrue();
            assertThat(adapter.upsertProduct(delivery, Map.of("name", "合作商品", "introduction", "经确认的介绍", "photos", refs)))
                    .isEqualTo("crm-product");
            assertThat(adapter.upsertSku(delivery, "crm-product", sku)).isEqualTo(new CrmProductListingClient.SkuReceipt("crm-sku", false,"NBA4030018502"));
            assertThat(adapter.upsertSku(delivery, "crm-product", sku)).isEqualTo(new CrmProductListingClient.SkuReceipt("crm-sku", false,"NBA4030018502"));

            assertThat(resultQueries).hasSize(3).allSatisfy(query -> assertThat(query).contains("externalSystem=PLM", "externalProductId=partner-71"));
            assertThat(writes).hasSize(2).allSatisfy(body -> assertThat(body.path("action").asText()).isEqualTo("UPDATE"));
            var product = writes.get(0);
            assertThat(product.at("/catalog/source").asText()).isEqualTo("EXTERNAL_PURCHASE");
            assertThat(product.at("/catalog/templateId").asText()).isEqualTo("standard");
            assertThat(product.at("/catalog/templateRevision").asInt()).isEqualTo(2);
            assertThat(product.path("descriptionZh").asText()).isEqualTo("经确认的介绍");
            assertThat(product.path("mainImage").asText()).isEqualTo("https://plm.example/confirmed-photo");
            var row = writes.get(1).at("/skus/0");
            assertThat(row.path("externalSkuId").asText()).isEqualTo("partner-101");
            assertThat(row.path("itemCode").asText()).isEqualTo("nba4030018502");
            assertThat(row.path("phoneModelId").asText()).isEqualTo("phone-0185");
            assertThat(row.path("status").asText()).isEqualTo("INACTIVE");
            assertThat(row.path("colorNameZh").asText()).isEqualTo("黑色");
            assertThat(row.path("colorNameEn").asText()).isEqualTo("Black");
            assertThat(row.path("colorNameEs").asText()).isEqualTo("Negro");
        } finally {
            server.stop(0);
        }
    }

    @Test void rejectsConflictingReceiptsAndRecognizesOnlyConfirmedPublication() {
        var crm = mock(CrmCatalogClient.class);
        var adapter = new CrmPartnerProductListingClient(crm, mock(CrmProductListingPhotos.class),
                new CrmProductListingProperties(), json);
        var published = receipt(true, "PUBLISHED");
        ((com.fasterxml.jackson.databind.node.ObjectNode) published.at("/skus/0")).put("status", "ACTIVE");
        when(crm.result("partner-71")).thenReturn(published);

        assertThat(adapter.upsertSku(delivery,"crm-product",sku).listed()).isTrue();
        assertThatThrownBy(() -> adapter.upsertSku(delivery,"a-different-product",sku))
                .isInstanceOf(CrmProductListingClient.DeliveryException.class).hasMessageContaining("商品不一致");
        ((com.fasterxml.jackson.databind.node.ObjectNode) published.at("/skus/0")).put("itemCode", "DIFFERENT");
        assertThatThrownBy(() -> adapter.upsertSku(delivery,"crm-product",sku)).hasMessageContaining("编码与 PLM 不一致");
        verify(crm,never()).sync(any());
    }

    @Test void rejectsPartnerPublicationWhenTheChosenTemplateDoesNotUseTheFourCodeGroups() throws Exception {
        var crm=mock(CrmCatalogClient.class);
        var photos=mock(CrmProductListingPhotos.class);
        var adapter=new CrmPartnerProductListingClient(crm,photos,new CrmProductListingProperties(),json);
        var generic=Map.<String,Object>of("internalSkuId",101,"skuCode","NBA4030018502","skuName","合作挂绳");
        var input=new CrmListingPublication(null,"lace-template",3,"SELF_DEVELOPED",false,List.of("supplier-1"),List.of("tag-1"),
                new CrmListingPublication.Sales(false,true,List.of("NO_PRINT")),Map.of(101L,
                    new CrmListingPublication.Sku(new BigDecimal("55.25"),null,null,null,Map.of("length","30"))));
        when(crm.result("partner-71")).thenReturn(json.nullNode());
        when(crm.catalog()).thenReturn(json.readTree("""
                [{"kind":"SPEC_TEMPLATE","id":"lace-template","revision":3,"fields":[{"id":"length","name":"长度","required":true}]}]
                """));
        when(photos.urls(eq(90L),anyList())).thenReturn(List.of("https://plm.example/photo"));
        assertThatThrownBy(() -> adapter.publish(delivery,Map.of("name","合作商品","introduction","已确认介绍"),List.of(generic),input,""))
                .isInstanceOf(CrmProductListingClient.DeliveryException.class).hasMessageContaining("四段自动编码规则");
        verify(crm,never()).sync(any());
        verify(crm,never()).models();
    }

    @Test void publishesPartnerSkuUsingTemplateCodeGroupsAndStoresTheGeneratedReceiptCode() throws Exception {
        var crm=mock(CrmCatalogClient.class);
        var photos=mock(CrmProductListingPhotos.class);
        when(photos.urls(eq(90L),anyList())).thenReturn(List.of("https://plm.example/photo"));
        when(crm.colorTranslationsByCode()).thenReturn(Map.of("01",new CrmCatalogClient.ColorTranslations("Black","Negro")));
        var adapter=new CrmPartnerProductListingClient(crm,photos,new CrmProductListingProperties(),json);
        var supplier=new CrmListingPublication.CodeGroupValue("XD","熊大");
        var style=new CrmListingPublication.CodeGroupValue("001","保护壳");
        var phone=new CrmListingPublication.CodeGroupValue("1218","型号 1218");
        var color=new CrmListingPublication.CodeGroupValue("01","黑色");
        var groups=new java.util.LinkedHashMap<String,CrmListingPublication.CodeGroupValue>();
        // The request map can arrive in a different order from the CRM rule.
        // The adapter must still build the code in the rule's supplier/style/phone/color order.
        groups.put("style-group",style); groups.put("phone-group",phone);
        groups.put("supplier-group",supplier); groups.put("color-group",color);
        var input=new CrmListingPublication(null,"partner-template",4,"EXTERNAL_PURCHASE",false,List.of(),List.of(),
                new CrmListingPublication.Sales(false,false,List.of("NO_PRINT")),Map.of(101L,
                    new CrmListingPublication.Sku(new BigDecimal("42"),null,null,null,Map.of(),groups)));
        var partnerSku=Map.<String,Object>of("internalSkuId",101,"skuCode","NBA4030018502","skuName","合作 SKU",
                "phoneModelCode","1218","colorCode","01","color","黑色");
        var definitions=json.readTree("""
                [
                  {"kind":"SPEC_TEMPLATE","id":"partner-template","revision":4,"active":true,"codingMode":"AUTO","codingRuleId":"partner-rule",
                   "seriesCodeParts":["p1","p2"],"codeBindings":{"p3":"phone","p4":"color"},
                   "fields":[{"id":"brandName","type":"TEXT","required":true,"groupable":true,"valueSource":"PHONE_BRAND"},
                             {"id":"phone","type":"SELECT","codeGroupId":"phone-group","required":true,"groupable":true},
                             {"id":"color","type":"SELECT","codeGroupId":"color-group","required":true,"displayAsSwatch":true}]},
                  {"kind":"CODE_RULE","id":"partner-rule","separator":"","parts":[
                    {"id":"p1","source":"CODE_GROUP","codeGroupId":"supplier-group"},
                    {"id":"p2","source":"CODE_GROUP","codeGroupId":"style-group"},
                    {"id":"p3","source":"CODE_GROUP","codeGroupId":"phone-group"},
                    {"id":"p4","source":"CODE_GROUP","codeGroupId":"color-group"}]},
                  {"kind":"CODE_GROUP","id":"supplier-group"},
                  {"kind":"CODE_GROUP","id":"style-group"},
                  {"kind":"CODE_GROUP","id":"phone-group","masterSource":"PHONE_MODEL"},
                  {"kind":"CODE_GROUP","id":"color-group","masterSource":"COLOR_ENCODING"}
                ]
                """);
        when(crm.result("partner-71")).thenReturn(json.nullNode());
        when(crm.catalog()).thenReturn(definitions);
        var accepted=(ObjectNode)receipt(true,"PUBLISHED");
        ((ObjectNode)accepted.at("/skus/0")).put("itemCode","XD001121801").put("status","ACTIVE");
        when(crm.sync(any())).thenReturn(accepted);

        var outcome=adapter.publish(delivery,Map.of("name","合作商品","photos",List.of(Map.of("id",81))),List.of(partnerSku),input,"");

        assertThat(outcome.skus().get(101L).itemCode()).isEqualTo("XD001121801");
        var sent=ArgumentCaptor.forClass(ObjectNode.class);
        verify(crm).sync(sent.capture());
        var sentSku=sent.getValue().at("/skus/0");
        assertThat(sentSku.path("itemCode").asText()).isEmpty();
        assertThat(sentSku.at("/codeGroupValues/supplier-group/code").asText()).isEqualTo("XD");
        assertThat(sentSku.at("/codeGroupValues/style-group/code").asText()).isEqualTo("001");
        assertThat(sentSku.at("/codeGroupValues/phone-group/code").asText()).isEqualTo("1218");
        assertThat(sentSku.at("/codeGroupValues/color-group/code").asText()).isEqualTo("01");
    }

    @Test void reusesAnExistingGeneratedPartnerSkuAfterARepeatedSubmission() throws Exception {
        var crm=mock(CrmCatalogClient.class);
        var photos=mock(CrmProductListingPhotos.class);
        when(photos.urls(eq(90L),anyList())).thenReturn(List.of("https://plm.example/photo"));
        var adapter=new CrmPartnerProductListingClient(crm,photos,new CrmProductListingProperties(),json);
        var selected=new CrmListingPublication.Target("crm-product","crm-series","已有关联合作商品");
        var groups=new java.util.LinkedHashMap<String,CrmListingPublication.CodeGroupValue>();
        groups.put("style-group",new CrmListingPublication.CodeGroupValue("001","保护壳"));
        groups.put("phone-group",new CrmListingPublication.CodeGroupValue("1218","型号 1218"));
        groups.put("supplier-group",new CrmListingPublication.CodeGroupValue("XD","熊大"));
        groups.put("color-group",new CrmListingPublication.CodeGroupValue("01","黑色"));
        var input=new CrmListingPublication(selected,"partner-template",4,"EXTERNAL_PURCHASE",false,List.of(),List.of(),
                new CrmListingPublication.Sales(false,false,List.of("NO_PRINT")),Map.of(101L,
                    new CrmListingPublication.Sku(null,null,null,null,Map.of(),groups)));
        var partnerSku=Map.<String,Object>of("internalSkuId",101,"skuCode","NBA4030018502","skuName","合作 SKU",
                "phoneModelCode","1218","colorCode","01","color","黑色");
        when(crm.result("partner-71")).thenReturn(json.nullNode());
        when(crm.candidates("已有关联合作商品",1)).thenReturn(json.readTree("""
                {"total":1,"records":[{"crmProductId":"crm-product","productSeriesId":"crm-series","bindingStatus":"UNBOUND"}]}
                """));
        when(crm.series("crm-series")).thenReturn(json.readTree("""
                {"id":"crm-series","organizationId":"org","seriesNameZh":"已有关联合作商品","status":"ACTIVE","syncStatus":"SYNCED",
                 "catalogConfig":{"template":{"id":"partner-template","revision":4,"codingMode":"AUTO","codingRuleId":"partner-rule",
                   "seriesCodeParts":["p1","p2"],"codeBindings":{"p3":"phone","p4":"color"},"fields":[
                   {"id":"brandName","type":"TEXT","required":true,"groupable":true,"valueSource":"PHONE_BRAND"},
                   {"id":"phone","type":"SELECT","codeGroupId":"phone-group","required":true,"groupable":true},
                   {"id":"color","type":"SELECT","codeGroupId":"color-group","required":true,"displayAsSwatch":true}]}}}
                """));
        when(crm.skuPage("crm-series","",1)).thenReturn(json.readTree("""
                {"total":1,"records":[{"id":"crm-sku","itemCode":"XD001121801","productSeriesId":"crm-series","organizationId":"org",
                  "status":"ACTIVE","syncStatus":"SYNCED","basePrice":42,"specValues":{"brandName":"Apple","phone":"phone-1218","color":"color-01"}}]}
                """));
        when(crm.catalog()).thenReturn(json.readTree("""
                [{"kind":"CODE_RULE","id":"partner-rule","separator":"","parts":[
                  {"id":"p1","source":"CODE_GROUP","codeGroupId":"supplier-group"},
                  {"id":"p2","source":"CODE_GROUP","codeGroupId":"style-group"},
                  {"id":"p3","source":"CODE_GROUP","codeGroupId":"phone-group"},
                  {"id":"p4","source":"CODE_GROUP","codeGroupId":"color-group"}]},
                 {"kind":"CODE_GROUP","id":"supplier-group"},{"kind":"CODE_GROUP","id":"style-group"},
                 {"kind":"CODE_GROUP","id":"phone-group","masterSource":"PHONE_MODEL"},
                 {"kind":"CODE_GROUP","id":"color-group","masterSource":"COLOR_ENCODING"}]
                """));
        when(crm.bindProduct(any())).thenReturn(json.readTree("""
                {"crmProductId":"crm-product","productSeriesId":"crm-series"}
                """));
        var accepted=(ObjectNode)receipt(true,"PUBLISHED");
        ((ObjectNode)accepted.at("/skus/0")).put("itemCode","XD001121801").put("status","ACTIVE");
        when(crm.sync(any())).thenReturn(accepted);

        assertThat(adapter.publish(delivery,Map.of(),List.of(partnerSku),input,"").skus().get(101L).itemCode())
                .isEqualTo("XD001121801");
        verify(crm).bindSkus(Map.of("externalSystem","PLM","externalProductId","partner-71",
                "mappings",List.of(Map.of("externalSkuId","partner-101","crmSkuId","crm-sku"))));
    }

    @Test void retriesOnlyTheShopAfterCrmAlreadyAcceptedThePublication() throws Exception {
        var crm=mock(CrmCatalogClient.class);
        var adapter=new CrmPartnerProductListingClient(crm,mock(CrmProductListingPhotos.class),new CrmProductListingProperties(),json);
        var awaiting=(ObjectNode)receipt(true,"UNKNOWN");
        awaiting.put("desiredStatus","ACTIVE");
        ((ObjectNode)awaiting.at("/skus/0")).put("status","ACTIVE").put("syncStatus","FAILED");
        var published=(ObjectNode)awaiting.deepCopy().put("publication","PUBLISHED");
        ((ObjectNode)published.at("/skus/0")).put("syncStatus","SYNCED");
        when(crm.result("partner-71")).thenReturn(awaiting);
        when(crm.series("crm-series")).thenReturn(json.readTree("""
                {"id":"crm-series","organizationId":"org","status":"ACTIVE","syncStatus":"FAILED"}
                """));
        var skuPage = (ObjectNode) json.readTree("""
                {"total":2,"records":[{"id":"crm-sku","status":"ACTIVE","syncStatus":"FAILED"},
                  {"id":"other","itemCode":"OTHER-CODE","status":"ACTIVE","syncStatus":"PENDING"}]}
                """);
        when(crm.skuPage("crm-series","",1)).thenReturn(skuPage);
        when(crm.retry("partner-71")).thenReturn(published);

        assertThatThrownBy(() -> adapter.publish(delivery,Map.of(),List.of(sku),null,"crm-product"))
                .hasMessageContaining("OTHER-CODE");
        verify(crm,never()).retry(anyString());
        ((ObjectNode) skuPage.at("/records/1")).put("syncStatus","SYNCED");
        assertThat(adapter.publish(delivery,Map.of(),List.of(sku),null,"crm-product").skus().get(101L).listed()).isTrue();
        verify(crm).retry("partner-71");
        verify(crm,never()).sync(any());
    }

    @Test void bindsTheExistingProductAndItsUniqueMatchingSkuBeforePublishing() throws Exception {
        var crm=mock(CrmCatalogClient.class);
        var adapter=new CrmPartnerProductListingClient(crm,mock(CrmProductListingPhotos.class),new CrmProductListingProperties(),json);
        var selected=new CrmListingPublication.Target("crm-product","crm-series","CRM 已有款");
        var actual=Map.<String,Object>of("internalSkuId",101,"skuCode","NBA4030018502","skuName","已核对商品");
        var groups=new java.util.LinkedHashMap<String,CrmListingPublication.CodeGroupValue>();
        groups.put("supplier-group",new CrmListingPublication.CodeGroupValue("XD","熊大"));
        groups.put("style-group",new CrmListingPublication.CodeGroupValue("001","保护壳"));
        groups.put("phone-group",new CrmListingPublication.CodeGroupValue("1218","型号 1218"));
        groups.put("color-group",new CrmListingPublication.CodeGroupValue("01","黑色"));
        var input=new CrmListingPublication(selected,"lace-template",3,"SELF_DEVELOPED",false,List.of(),List.of(),
                new CrmListingPublication.Sales(false,true,List.of("NO_PRINT")),Map.of(101L,
                    new CrmListingPublication.Sku(null,null,null,null,Map.of(),groups)));
        when(crm.result("partner-71")).thenReturn(json.nullNode());
        when(crm.candidates("CRM 已有款",1)).thenReturn(json.readTree("""
                {"total":1,"records":[{"crmProductId":"crm-product","productSeriesId":"crm-series","bindingStatus":"UNBOUND"}]}
                """));
        when(crm.series("crm-series")).thenReturn(json.readTree("""
                {"id":"crm-series","organizationId":"org","seriesNameZh":"CRM 已有款","status":"ACTIVE","syncStatus":"SYNCED","mainImage":"existing",
                 "catalogConfig":{"source":"SELF_DEVELOPED","template":{"id":"lace-template","revision":3,"codingMode":"AUTO","codingRuleId":"partner-rule",
                    "seriesCodeParts":["p1","p2"],"codeBindings":{"p3":"phone","p4":"color"},"fields":[
                      {"id":"brandName","type":"TEXT","required":true,"groupable":true,"valueSource":"PHONE_BRAND"},
                      {"id":"phone","type":"SELECT","codeGroupId":"phone-group","required":true,"groupable":true},
                      {"id":"color","type":"SELECT","codeGroupId":"color-group","required":true,"displayAsSwatch":true}]}}}
                """));
        var skuPage = (ObjectNode) json.readTree("""
                {"total":2,"records":[{"id":"crm-sku","itemCode":"XD001121801","productSeriesId":"crm-series",
                  "organizationId":"org","basePrice":78,"specValues":{"brandName":"Apple","phone":"phone-1218","color":"color-01"}},
                  {"id":"other","itemCode":"OTHER-CODE","status":"ACTIVE","syncStatus":"PENDING"}]}
                """);
        when(crm.skuPage("crm-series","",1)).thenReturn(skuPage);
        when(crm.catalog()).thenReturn(json.readTree("""
                [{"kind":"CODE_RULE","id":"partner-rule","separator":"","parts":[
                  {"id":"p1","source":"CODE_GROUP","codeGroupId":"supplier-group"},
                  {"id":"p2","source":"CODE_GROUP","codeGroupId":"style-group"},
                  {"id":"p3","source":"CODE_GROUP","codeGroupId":"phone-group"},
                  {"id":"p4","source":"CODE_GROUP","codeGroupId":"color-group"}]},
                 {"kind":"CODE_GROUP","id":"supplier-group"},{"kind":"CODE_GROUP","id":"style-group"},
                 {"kind":"CODE_GROUP","id":"phone-group","masterSource":"PHONE_MODEL"},
                 {"kind":"CODE_GROUP","id":"color-group","masterSource":"COLOR_ENCODING"}]
                """));
        when(crm.bindProduct(any())).thenReturn(json.readTree("""
                {"crmProductId":"crm-product","productSeriesId":"crm-series"}
                """));
        var published=receipt(true,"PUBLISHED");
        ((ObjectNode)published.at("/skus/0")).put("itemCode","XD001121801").put("status","ACTIVE");
        when(crm.sync(any())).thenReturn(published);

        assertThatThrownBy(() -> adapter.publish(delivery,Map.of(),List.of(actual),input,""))
                .hasMessageContaining("OTHER-CODE");
        verify(crm,never()).bindProduct(any());
        verify(crm,never()).bindSkus(any());
        verify(crm,never()).sync(any());
        ((ObjectNode) skuPage.at("/records/1")).put("syncStatus","SYNCED");
        assertThat(adapter.publish(delivery,Map.of(),List.of(actual),input,"").skus().get(101L).listed()).isTrue();

        var order=inOrder(crm);
        order.verify(crm).bindProduct(Map.of("externalSystem","PLM","externalProductId","partner-71","crmProductId","crm-product"));
        order.verify(crm).bindSkus(Map.of("externalSystem","PLM","externalProductId","partner-71",
                "mappings",List.of(Map.of("externalSkuId","partner-101","crmSkuId","crm-sku"))));
        order.verify(crm).sync(argThat(value->value instanceof JsonNode command && "PUBLISH".equals(command.path("action").asText())
                && command.at("/skus/0/basePrice").isMissingNode() && command.at("/skus/0/productName").isMissingNode()
                && command.at("/catalog/source").asText().equals("SELF_DEVELOPED")));
    }

    @Test void rejectsLegacyPhoneTemplateForPartnerPublication() throws Exception {
        var crm = mock(CrmCatalogClient.class);
        var photos = mock(CrmProductListingPhotos.class);
        var adapter = new CrmPartnerProductListingClient(crm, photos,new CrmProductListingProperties(), json);
        when(crm.result("partner-71")).thenReturn(json.nullNode());
        when(crm.catalog()).thenReturn(json.readTree("""
                [{"kind":"SPEC_TEMPLATE","id":"standard","revision":2,"active":true,"codingMode":"AUTO","legacyPhone":true}]
                """));
        var input = new CrmListingPublication(null, "standard", 2, "EXTERNAL_PURCHASE", false,
                List.of(), List.of(),new CrmListingPublication.Sales(false,false,List.of("NO_PRINT")),
                Map.of(101L,new CrmListingPublication.Sku(BigDecimal.TEN,null,null,null,Map.of())));

        assertThatThrownBy(() -> adapter.publish(delivery,Map.of("name","合作商品"),List.of(sku),input,""))
                .isInstanceOf(CrmProductListingClient.DeliveryException.class).hasMessageContaining("四段自动编码规则");
        verify(crm,never()).sync(any());
        verify(photos,never()).urls(anyLong(),anyList());
    }
    private JsonNode receipt(boolean withSku, String publication) {
        var body = json.createObjectNode().put("externalSystem", "PLM").put("externalProductId", "partner-71")
                .put("productId", "crm-product").put("productSeriesId", "crm-series").put("acceptance", "ACCEPTED")
                .put("publication", publication).put("syncStatus", "SYNCED");
        var skus = body.putArray("skus");
        if (withSku) skus.addObject().put("externalSkuId", "partner-101").put("skuId", "crm-sku")
                .put("itemCode", "NBA4030018502").put("status", "INACTIVE").put("syncStatus", "SYNCED");
        return body;
    }

    private String envelope(JsonNode data) {
        return json.createObjectNode().put("code", 200).set("data", data).toString();
    }

    private static void write(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
    }
}
