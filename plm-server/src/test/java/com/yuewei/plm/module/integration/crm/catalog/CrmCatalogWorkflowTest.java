package com.yuewei.plm.module.integration.crm.catalog;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yuewei.plm.common.exception.BusinessException;
import com.yuewei.plm.module.pilot.PilotAccessService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class CrmCatalogWorkflowTest {
    private final ObjectMapper json = new ObjectMapper();
    private final CrmCatalogClient crm = mock(CrmCatalogClient.class);
    private final CrmCatalogStore store = mock(CrmCatalogStore.class);
    private final CrmCatalogData data = mock(CrmCatalogData.class);
    private final CrmCatalogWorkflow workflow = new CrmCatalogWorkflow(crm,store,data,json);
    private final CrmCatalogData.Product product = new CrmCatalogData.Product(35,"亮甲 2.0","MBA","BA",true,true);

    @BeforeEach void setup() {
        when(data.product(35)).thenReturn(product);
        when(data.ordinaryMolds(eq(35L),any())).thenReturn(List.of());
        when(crm.catalog()).thenReturn(read("""
                [{"id":"template","kind":"SPEC_TEMPLATE","sales":{"mold":true}}]
                """));
        when(crm.models()).thenReturn(read("""
                [{"id":"phone-1","phoneBrandId":"brand-1","modelCode":"1121","status":"ACTIVE"},
                 {"id":"phone-2","phoneBrandId":"brand-1","modelCode":"1122","status":"ACTIVE"}]
                """));
        when(crm.series("series")).thenReturn(read("""
                {"seriesNameZh":"亮甲 2.0","seriesCode":"NBA4030","catalogConfig":{"sales":{"mold":true}}}
                """));
    }

    @Test void ordinaryNewProductPublishesCatalogSettingsWithTheOwnCodeAndZeroPrice() {
        var sku = sku(230,22,"1122","01");
        var service = newProductService();
        when(data.skus(product,null,null," and true")).thenReturn(List.of(sku));
        when(data.skus(product,null,null,"")).thenReturn(List.of(sku));
        when(crm.result(35)).thenReturn(json.nullNode());
        var result = result("PUBLISHED","SYNCED",sku);
        ((ObjectNode)result.path("skus").get(0)).put("moldStatus","2");
        when(crm.sync(any())).thenReturn(result);
        service.submit(35, (ObjectNode) read("""
                {"requestId":"launch-details","action":"PUBLISH","createProduct":true,"name":" 保护壳 ",
                  "seriesNameEn":"Phone case","seriesNameEs":"Funda","descriptionZh":"中文说明",
                  "descriptionEn":"English description","descriptionEs":"Descripción","hasVersion":true,
                  "catalog":{"templateId":"template","source":"SELF_DEVELOPED","supplierIds":["supplier"],
                    "tagIds":["tag"],"sales":{"orderModes":["NO_PRINT","PC_PRINT_X2"]}},
                  "skus":[{"skuId":230,"specValues":{"color":"black-id"}}],"mappingIds":[]}
                """));
        var queued = ArgumentCaptor.forClass(ObjectNode.class);
        verify(store).enqueue(eq(35L),eq("launch-details"),eq("PUBLISH"),queued.capture(),eq(18L));
        var job = job("PUBLISH",queued.getValue().toString());
        workflow.run(job);
        var captor = ArgumentCaptor.forClass(ObjectNode.class);
        verify(crm).sync(captor.capture());
        var sent = captor.getValue();
        assertThat(sent.path("action").asText()).isEqualTo("PUBLISH");
        assertThat(sent.path("externalProductId").asText()).isEqualTo("35");
        assertThat(sent.path("seriesCode").asText()).isEqualTo("NBA4030");
        assertThat(sent.path("name").asText()).isEqualTo("保护壳");
        assertThat(sent.path("seriesNameEn").asText()).isEqualTo("Phone case");
        assertThat(sent.path("seriesNameEs").asText()).isEqualTo("Funda");
        assertThat(sent.path("descriptionZh").asText()).isEqualTo("中文说明");
        assertThat(sent.path("descriptionEn").asText()).isEqualTo("English description");
        assertThat(sent.path("descriptionEs").asText()).isEqualTo("Descripción");
        assertThat(sent.path("hasVersion").booleanValue()).isTrue();
        assertThat(sent.at("/catalog/tagIds")).isEqualTo(read("[\"tag\"]"));
        assertThat(sent.at("/catalog/sales/orderModes")).isEqualTo(read("[\"NO_PRINT\",\"PC_PRINT_X2\"]"));
        assertThat(sent.at("/skus/0/phoneModelId").asText()).isEqualTo("phone-2");
        assertThat(sent.at("/skus/0/itemCode").asText()).isEqualTo("NBA4030112201");
        assertThat(sent.at("/skus/0/basePrice").isIntegralNumber()).isTrue();
        assertThat(sent.at("/skus/0/basePrice").asInt()).isZero();
        assertThat(sent.at("/skus/0/moldStatus").asText()).isEqualTo("2");
        verify(store).receipt(35,new CrmCatalogReceipt("230","crm-230","NBA4030112201",null,"2",true));
        verify(store).complete(job,result,true);
    }

    @Test void printingOrderModesRequirePrintingSupportWhenCreatingProduct() {
        var service = newProductService();
        var request = (ObjectNode) read("""
                {"requestId":"launch-details","action":"PUBLISH","createProduct":true,"hasVersion":false,
                  "catalog":{"templateId":"template","sales":{"orderModes":["PC_PRINT"]}}}
                """);

        assertThatThrownBy(() -> service.submit(35,request)).hasMessageContaining("请先启用商品打印款");
        verify(store,never()).enqueue(anyLong(),any(),any(),any(),any());
    }

    @Test void aProductCanBeSavedWithoutOrderModesBeforePublication() {
        var sku = sku(230,22,"1122","01");
        var service = newProductService();
        when(data.skus(product,null,null," and true")).thenReturn(List.of(sku));
        var request = (ObjectNode) read("""
                {"requestId":"launch-details","action":"PUBLISH","createProduct":true,
                  "catalog":{"templateId":"template","sales":{"orderModes":[]}},"skus":[{"skuId":230}]}
                """);

        assertThatThrownBy(() -> service.submit(35,request)).hasMessageContaining("至少一种可用下单方式");
        verify(store,never()).enqueue(anyLong(),any(),any(),any(),any());

        service.submit(35,request.put("action","UPDATE"));
        var queued = ArgumentCaptor.forClass(ObjectNode.class);
        verify(store).enqueue(eq(35L),eq("launch-details"),eq("UPDATE"),queued.capture(),eq(18L));
        assertThat(queued.getValue().at("/catalog/sales/orderModes")).isEqualTo(read("[]"));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false,true})
    void publicationRequiresAnEffectiveOrderModeFromTheTemplateOrExistingCrmProduct(boolean linked) {
        when(data.skus(product,null,null,"")).thenReturn(List.of());
        CrmCatalogStore.Job job;
        if (linked) {
            when(crm.result(35)).thenReturn(result("UNPUBLISHED","SYNCED"));
            var config = read("{\"sales\":{\"orderModes\":[]}}");
            when(store.read(config.toString())).thenReturn(config);
            when(crm.series("series")).thenReturn(json.createObjectNode()
                    .put("hasVersion",false).put("catalogConfig",config.toString()));
            job = job("PUBLISH","{}");
        } else {
            when(crm.result(35)).thenReturn(json.nullNode());
            when(crm.catalog()).thenReturn(read("""
                    [{"id":"template","revision":3,"sales":{"orderModes":["PC_PRINT"]}}]
                    """));
            job = job("PUBLISH","{\"createProduct\":true,\"catalog\":{\"templateId\":\"template\",\"templateRevision\":3}}");
        }

        assertThatThrownBy(() -> workflow.run(job)).hasMessageContaining("至少一种可用下单方式");
        verify(crm,never()).sync(any());
    }

    @Test void shopRetryResumesTheSamePublicationAfterCrmOrderModesAreCorrected() {
        var remote = result("UNKNOWN","FAILED");
        var published = result("PUBLISHED","SYNCED");
        when(crm.result(35)).thenReturn(remote);
        when(crm.series("series")).thenReturn(
                read("{\"hasVersion\":true,\"catalogConfig\":{\"sales\":{\"orderModes\":[]}}}"),
                read("{\"hasVersion\":true,\"catalogConfig\":{\"sales\":{\"orderModes\":[\"PC_PRINT\"]}}}"));
        when(crm.retry(35)).thenReturn(published);
        var job = new CrmCatalogStore.Job(1,35,"PUBLISH",json.createObjectNode(),"shop",2,UUID.randomUUID());

        assertThatThrownBy(() -> workflow.run(job)).hasMessageContaining("至少一种可用下单方式");
        verify(crm,never()).retry(35);

        workflow.run(job);

        verify(crm).retry(35);
        verify(crm,never()).sync(any());
        verify(store).complete(job,published,true);
    }

    @Test void existingDingTalkSkuRequiresAnExplicitBindingAndKeepsItsIdentity() {
        var sku = sku(230,22,"1122","01");
        when(data.skus(product,null,null,"")).thenReturn(List.of(sku));
        when(crm.result(35)).thenReturn(result("PUBLISHED","SYNCED"));
        when(crm.skuPage("series","",1)).thenReturn(read("""
                {"total":1,"records":[{"id":"crm-230","itemCode":"NBA4030112201","phoneModelId":"phone-2"}]}
                """));
        var unconfirmed = job("UPDATE", """
                {"skus":[{"skuId":230,"itemCode":"NBA4030112201"}],"mappingIds":[]}
                """);
        assertThatThrownBy(() -> workflow.run(unconfirmed)).isInstanceOf(BusinessException.class)
                .hasMessageContaining("显式绑定该 SKU");
        verify(crm,never()).sync(any());

        var done = result("PUBLISHED","SYNCED",sku);
        when(crm.sync(any())).thenReturn(done);
        var confirmed = job("UPDATE", """
                {"skus":[{"skuId":230,"itemCode":"NBA4030112201","crmSkuId":"crm-230"}],"mappingIds":[]}
                """);
        workflow.run(confirmed);
        var bind = ArgumentCaptor.forClass(ObjectNode.class);
        verify(crm).bindSkus(bind.capture());
        assertThat(bind.getValue().at("/mappings/0/crmSkuId").asText()).isEqualTo("crm-230");
        assertThat(bind.getValue().at("/mappings/0/externalSkuId").asText()).isEqualTo("230");
        verify(crm,never()).legacySku(any());
        verify(store).complete(confirmed,done,true);
    }

    @Test void bindingRetryRecoversAnExistingCrmLinkWithoutWritingSkus() {
        var remote = result("UNKNOWN","PENDING",sku(230,22,"1122","01"));
        when(crm.result(35)).thenReturn(remote);
        var job = job("UPDATE","{\"bindProductOnly\":true,\"existingCrmProductId\":\"crm-product\"}");

        workflow.run(job);

        verify(store).rememberProduct(35,"crm-product","series",json.createObjectNode());
        verify(store).complete(job,json.createObjectNode(),true);
        verify(store,never()).receipt(anyLong(),any());
        verify(crm,never()).bindProduct(any());
        verify(crm,never()).sync(any());
    }

    @Test void doesNotBindASecondCrmProductWhenAnExistingLinkIsMissingRemotely() {
        when(store.product(35)).thenReturn(new CrmCatalogStore.ProductLink("crm-current","series",json.createObjectNode()));
        when(crm.result(35)).thenReturn(json.nullNode());
        var job = job("UPDATE","{\"bindProductOnly\":true,\"existingCrmProductId\":\"crm-product\"}");

        assertThatThrownBy(() -> workflow.run(job)).hasMessageContaining("已绑定另一 CRM 商品");
        verify(crm,never()).bindProduct(any());
    }

    @Test void legacyCreationSuppliesCrmModelIdAndItsOrdinarySkuIsExplicitlyBound() {
        var sku = sku(230,22,"1122","01");
        when(data.skus(product,null,22L,"")).thenReturn(List.of(sku));
        when(data.ordinaryMolds(35,sku)).thenReturn(List.of(new CrmCatalogData.Mold(90,"实物套",true)));
        when(data.arrived(List.of(90L))).thenReturn(true);
        when(crm.result(35)).thenReturn(result("PUBLISHED","SYNCED"));
        when(crm.models()).thenReturn(read("[]"),read("""
                [{"id":"phone-2","phoneBrandId":"brand-1","modelCode":"1122","status":"ACTIVE"}]
                """));
        when(crm.skuPage("series","",1)).thenReturn(read("{\"total\":0,\"records\":[]}"));
        when(crm.brands()).thenReturn(read("""
                [{"id":"brand-1","brandName":"Apple"}]
                """));
        when(crm.legacySku(any())).thenReturn(read("""
                {"action":"CREATED","skuId":"crm-230","modelId":"phone-2","itemCode":"NBA4030112201"}
                """));
        when(crm.sku("crm-230")).thenReturn(read("{\"productSeriesId\":\"series\"}"));
        when(crm.sync(any())).thenReturn(result("PUBLISHED","SYNCED",sku));
        var job = job("MODEL","{\"phoneId\":22,\"revision\":3}");
        workflow.run(job);
        verify(store).rememberLegacySku("230","crm-230");
        var bind = ArgumentCaptor.forClass(ObjectNode.class);
        verify(crm).bindSkus(bind.capture());
        assertThat(bind.getValue().at("/mappings/0/crmSkuId").asText()).isEqualTo("crm-230");
        var request = ArgumentCaptor.forClass(ObjectNode.class);
        verify(crm).sync(request.capture());
        assertThat(request.getValue().at("/skus/0/phoneModelId").asText()).isEqualTo("phone-2");
        assertThat(request.getValue().at("/skus/0/moldStatus").asText()).isEqualTo("1");
        verify(store).finishModel(job,null);
    }

    @Test void legacyUpsertReturningSomeoneElsesSkuRequiresExplicitBinding() {
        var sku=sku(230,22,"1122","01");
        when(data.skus(product,null,22L,"")).thenReturn(List.of(sku));
        when(crm.result(35)).thenReturn(result("PUBLISHED","SYNCED"));
        when(crm.models()).thenReturn(read("[]"));
        when(crm.skuPage("series","",1)).thenReturn(read("{\"total\":0,\"records\":[]}"));
        when(crm.brands()).thenReturn(read("[{\"id\":\"brand-1\",\"brandName\":\"Apple\"}]"));
        when(crm.legacySku(any())).thenReturn(read("""
                {"action":"UNCHANGED","skuId":"crm-230","modelId":"phone-2","itemCode":"NBA4030112201"}
                """));

        assertThatThrownBy(() -> workflow.run(job("MODEL","{\"phoneId\":22,\"revision\":3}")))
                .isInstanceOf(BusinessException.class).hasMessageContaining("显式绑定");
        verify(store,never()).rememberLegacySku(anyString(),anyString());
        verify(crm,never()).bindSkus(any());
    }

    @Test void confirmedLegacyReceiptCanResumeBindingWithoutRunningTheOldUpsertAgain() {
        var sku=sku(230,22,"1122","01");
        when(data.skus(product,null,22L,"")).thenReturn(List.of(sku));
        when(crm.result(35)).thenReturn(result("PUBLISHED","SYNCED"));
        when(store.legacySkuId("230")).thenReturn("crm-230");
        when(crm.skuPage("series","",1)).thenReturn(read("""
                {"total":1,"records":[{"id":"crm-230","itemCode":"NBA4030112201","phoneModelId":"phone-2"}]}
                """));
        when(crm.sync(any())).thenReturn(result("PUBLISHED","SYNCED",sku));
        var retry=new CrmCatalogStore.Job(1,35,"MODEL",(ObjectNode) read("{\"phoneId\":22,\"revision\":3}"),
                "ordinary_skus",2,UUID.randomUUID());

        workflow.run(retry);

        verify(crm,never()).legacySku(any());
        verify(crm).bindSkus(argThat(value -> value instanceof JsonNode row &&
                "crm-230".equals(row.at("/mappings/0/crmSkuId").asText())));
        verify(store).finishModel(retry,null);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true,false})
    void oneSharedStyleCoversTwoPhonesAndThreeRealSpecifications(boolean batchReportsMoldStatus) {
        var blackA=sku(101,11,"1121","01");
        var blackB=sku(102,22,"1122","01");
        var clearA=sku(103,11,"1121","02");
        var clearB=sku(104,22,"1122","02");
        var black = new CrmCatalogData.Mapping(7,"NBA4030J112101","precision",11,"1121","01",
                List.of(101L,102L),List.of(11L,22L),List.of(90L),"standard");
        var clear = new CrmCatalogData.Mapping(8,"NBA4030J112102","precision",11,"1121","02",
                List.of(103L,104L),List.of(11L,22L),List.of(90L),"standard");
        when(data.mappings(35)).thenReturn(List.of(black,clear));
        when(data.skus(product,null,null,"")).thenReturn(List.of(blackA,blackB,clearA,clearB));
        when(data.arrived(List.of(90L))).thenReturn(true);
        var prepared = result("UNPUBLISHED","SYNCED",blackA,blackB,clearA,clearB);
        var batchCommitted = prepared.deepCopy();
        batchCommitted.putArray("styles").addObject().put("externalStyleId","style-9").put("revision",1).put("status","INACTIVE");
        var withShared = batchCommitted.deepCopy();
        for (String id : List.of("shared-a","shared-b","shared-c")) {
            var row = batchCommitted.withArray("skus").addObject().put("externalSkuId",id)
                    .put("skuId","crm-"+id).put("itemCode","CRM-"+id).put("moldStatus","2");
            withShared.withArray("skus").add(row.deepCopy().put("moldStatus","1"));
        }
        when(crm.result(35)).thenReturn(json.nullNode(),prepared,batchCommitted);
        var published = withShared.deepCopy().put("publication","PUBLISHED");
        when(crm.sync(any())).thenReturn(prepared,withShared,published);
        when(store.style(35,"precision",11,"standard","J1121")).thenReturn(new CrmCatalogStore.Style(9,"style-9","J1121"));
        when(store.shared(eq(35L),any(),eq(7L),eq("black-1"))).thenReturn("shared-a");
        when(store.shared(eq(35L),any(),eq(7L),eq("black-2"))).thenReturn("shared-b");
        when(store.shared(eq(35L),any(),eq(8L),eq("clear-1"))).thenReturn("shared-c");
        when(crm.previewStyle(any())).thenReturn(read("{\"previewFingerprint\":\"style-proof\"}"));
        when(crm.saveStyle(any())).thenReturn(read("{\"styleId\":\"crm-style\",\"revision\":1}"));
        when(crm.sources(35,"style-9")).thenReturn(read("""
                [{"specificationKey":"black-1","sources":[{"externalSkuId":"101"},{"externalSkuId":"102"}]},
                 {"specificationKey":"black-2","sources":[{"externalSkuId":"102"}]},
                 {"specificationKey":"clear-1","sources":[{"externalSkuId":"103"},{"externalSkuId":"104"}]}]
                """));
        when(crm.previewBatch(any())).thenReturn(read("{\"previewFingerprint\":\"sku-proof\"}"));
        var batchResponse = read("""
                {"skus":[{"externalSkuId":"shared-a","crmSkuId":"crm-shared-a","itemCode":"CRM-shared-a"},
                         {"externalSkuId":"shared-b","crmSkuId":"crm-shared-b","itemCode":"CRM-shared-b"},
                         {"externalSkuId":"shared-c","crmSkuId":"crm-shared-c","itemCode":"CRM-shared-c"}]}
                """);
        if (batchReportsMoldStatus) batchResponse.path("skus").forEach(row -> ((ObjectNode)row).put("moldStatus","2"));
        when(crm.createBatch(any())).thenReturn(batchResponse);
        var chosen = result("UNPUBLISHED","SYNCED",blackA,blackB,clearA,clearB).path("skus").deepCopy();
        ((com.fasterxml.jackson.databind.node.ArrayNode) chosen).forEach(row -> ((ObjectNode)row)
                .put("skuId",row.path("externalSkuId").asLong()));
        ObjectNode jobPayload = json.createObjectNode().put("createProduct",true);
        jobPayload.putObject("catalog").put("templateId","template");
        jobPayload.putArray("mappingIds").add(7).add(8);
        jobPayload.set("skus",chosen);
        var job = new CrmCatalogStore.Job(1,35,"PUBLISH",jobPayload,"pending",1,UUID.randomUUID());
        workflow.run(job);

        var style = ArgumentCaptor.forClass(ObjectNode.class);
        verify(crm,times(2)).saveStyle(style.capture());
        assertThat(style.getAllValues()).extracting(row -> row.path("externalStyleId").asText())
                .containsExactly("style-9","style-9");
        assertThat(style.getAllValues()).extracting(row -> row.path("status").asText()).containsExactly("INACTIVE","ACTIVE");
        assertThat(style.getValue().path("phoneModelIds").size()).isEqualTo(2);
        var batch = ArgumentCaptor.forClass(ObjectNode.class);
        verify(crm).createBatch(batch.capture());
        assertThat(batch.getValue().path("items").size()).isEqualTo(3);
        batch.getValue().path("items").forEach(row -> {
            assertThat(row.path("basePrice").asInt()).isZero();
            assertThat(row.path("moldStatus").asText()).isEqualTo("2");
        });
        verify(crm,times(batchReportsMoldStatus ? 3 : 4)).result(35);
        var sequence = inOrder(store,crm);
        sequence.verify(crm).createBatch(any());
        sequence.verify(store).receipt(35,new CrmCatalogReceipt("shared-a","crm-shared-a","CRM-shared-a",null,"2",true));
        sequence.verify(crm).sync(argThat(request -> request instanceof JsonNode body
                && "shared-a".equals(body.at("/skus/0/externalSkuId").asText())
                && "1".equals(body.at("/skus/0/moldStatus").asText())));
        sequence.verify(store,atLeastOnce()).receipt(35,new CrmCatalogReceipt("shared-a","crm-shared-a","CRM-shared-a",null,"1",true));
        verify(store).complete(job,published,true);
    }

    @Test void retryRestoresAnAlreadyMoldedSharedReceiptBeforeAnyNewWrite() {
        var mapping = new CrmCatalogData.Mapping(7,"NBA4030J112101","precision",11,"1121","01",
                List.of(101L,102L),List.of(11L,22L),List.of(90L),"standard");
        when(data.mappings(35)).thenReturn(List.of(mapping));
        var remote = result("UNPUBLISHED","SYNCED");
        remote.withArray("skus").addObject().put("externalSkuId","shared-7").put("skuId","crm-7")
                .put("itemCode","NBA4030J112101").put("moldStatus","1");
        when(crm.result(35)).thenReturn(remote);
        when(crm.sync(any())).thenThrow(new CrmCatalogClient.Failure("CRM 后续同步中断",true,false));
        var retry = new CrmCatalogStore.Job(1,35,"UPDATE",(ObjectNode)read("{\"mappingIds\":[7]}"),
                "shared_skus",2,UUID.randomUUID());

        assertThatThrownBy(() -> workflow.run(retry)).isInstanceOf(CrmCatalogClient.Failure.class);

        var sequence = inOrder(crm,store);
        sequence.verify(crm).result(35);
        sequence.verify(store).receipt(35,new CrmCatalogReceipt("shared-7","crm-7","NBA4030J112101",null,"1",true));
        sequence.verify(crm).sync(any());
    }

    @Test void colorsWithDifferentApplicableModelsCannotBePutIntoTheSameSharedStyle() {
        var black=new CrmCatalogData.Mapping(7,"NBA4030J112101","precision",11,"1121","01",
                List.of(101L,102L,105L),List.of(11L,22L,33L),List.of(90L),"standard");
        var clear=new CrmCatalogData.Mapping(8,"NBA4030J112102","precision",11,"1121","02",
                List.of(103L,104L),List.of(11L,22L),List.of(90L),"standard");
        when(data.mappings(35)).thenReturn(List.of(black,clear));
        when(crm.result(35)).thenReturn(result("PUBLISHED","SYNCED"));

        assertThatThrownBy(() -> workflow.run(job("PUBLISH","{\"mappingIds\":[7,8]}")))
                .isInstanceOf(BusinessException.class).hasMessageContaining("各颜色需确认相同的适用型号");
        verify(crm,never()).sync(any());
    }

    @Test void updatingAnExistingSharedStyleDoesNotRemoveApplicableModels() {
        var normalA=sku(101,11,"1121","01");
        var normalB=sku(102,22,"1122","01");
        var black=new CrmCatalogData.Mapping(7,"NBA4030J112101","precision",11,"1121","01",
                List.of(101L,102L),List.of(11L,22L),List.of(90L),"standard");
        when(data.skus(product,null,null,"")).thenReturn(List.of(normalA,normalB));
        when(data.mappings(35)).thenReturn(List.of(black));
        var existing=result("PUBLISHED","SYNCED",normalA,normalB);
        existing.withArray("styles").addObject().put("externalStyleId","style-9").put("status","ACTIVE").put("revision",2)
                .putArray("phoneModelIds").add("phone-1").add("phone-2").add("other-phone");
        when(crm.result(35)).thenReturn(existing);
        when(crm.sync(any())).thenReturn(existing);
        when(store.style(35,"precision",11,"standard","J1121")).thenReturn(new CrmCatalogStore.Style(9,"style-9","J1121"));

        assertThatThrownBy(() -> workflow.run(job("UPDATE","{\"mappingIds\":[7]}")))
                .isInstanceOf(BusinessException.class).hasMessageContaining("现有适用型号");
        verify(crm,never()).previewStyle(any());
        verify(crm,never()).createBatch(any());
    }

    @Test void crmAcceptingARecordDoesNotMarkShopAsPublished() {
        var sku=sku(230,22,"1122","01");
        when(data.skus(product,null,null,"")).thenReturn(List.of(sku));
        when(crm.result(35)).thenReturn(json.nullNode());
        var pending = result("UNKNOWN","FAILED",sku);
        when(crm.sync(any())).thenReturn(pending);
        var job=job("PUBLISH","{\"createProduct\":true,\"skus\":[{\"skuId\":230,\"itemCode\":\"NBA4030112201\"}]}");
        workflow.run(job);
        verify(store).complete(job,pending,false);
    }

    @Test void batchAndOrdinaryResponseFieldsAreDistinct() {
        assertThat(CrmCatalogReceipt.batch(read("""
                {"skus":[{"externalSkuId":"shared-7","crmSkuId":"crm-7","itemCode":"NBA4030J112101","moldStatus":"1"}]}
                """))).containsExactly(new CrmCatalogReceipt("shared-7","crm-7","NBA4030J112101",null,"1",true));
        assertThatThrownBy(() -> CrmCatalogReceipt.batch(read("""
                {"skus":[{"externalSkuId":"shared-7","skuId":"crm-7","itemCode":"NBA4030J112101"}]}
                """))).hasMessageContaining("crmSkuId");
    }

    private CrmCatalogData.Sku sku(long id,long phone,String code,String color) {
        return new CrmCatalogData.Sku(id,99,"亮甲 2.0","NBA4030"+code+color,"NBA4030",phone,code,"手机 "+code,
                "Apple",color,"01".equals(color)?"黑色":"透明");
    }

    private CrmCatalogService newProductService() {
        var access = mock(PilotAccessService.class);
        when(access.visibleSqlClause("product","s.product_id")).thenReturn("true");
        when(access.actorId()).thenReturn(18L);
        when(data.productId(35)).thenReturn(35L);
        when(crm.ready()).thenReturn(true);
        return new CrmCatalogService(crm,data,store,workflow,access,json);
    }

    private ObjectNode result(String publication,String sync,CrmCatalogData.Sku... skus) {
        var result=json.createObjectNode().put("productId","crm-product").put("productSeriesId","series")
                .put("publication",publication).put("syncStatus",sync).put("acceptance","ACCEPTED");
        var rows=result.putArray("skus");
        for (var sku : skus) rows.addObject().put("externalSkuId",Long.toString(sku.id()))
                .put("skuId","crm-"+sku.id()).put("itemCode",sku.itemCode());
        result.putArray("styles");
        return result;
    }

    private CrmCatalogStore.Job job(String action,String payload) {
        return new CrmCatalogStore.Job(1,35,action,(ObjectNode)read(payload),"pending",1,UUID.randomUUID());
    }

    private JsonNode read(String raw) {
        try { return json.readTree(raw); } catch (java.io.IOException e) { throw new AssertionError(e); }
    }
}
