package com.yuewei.plm.module.integration.crm.catalog;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yuewei.plm.common.util.ProductBusinessCodeGenerator;
import com.yuewei.plm.module.pilot.PilotAccessService;
import com.yuewei.plm.module.product.service.ResearchProductCodingService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.mockito.ArgumentCaptor;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@EnabledIfEnvironmentVariable(named="PLM_CRM_CATALOG_TEST_URL", matches="jdbc:postgresql://127\\.0\\.0\\.1:15527/plm_catalog_test")
class CrmCatalogPostgresTest {
    @Test void sharedMoldStatusIdentityCanReturnToAnEarlierValue() throws Exception {
        String schema = "crm_status_" + UUID.randomUUID().toString().replace("-", "");
        String url = System.getenv("PLM_CRM_CATALOG_TEST_URL");
        var admin = new JdbcTemplate(new DriverManagerDataSource(url,"postgres",""));
        admin.execute("create schema " + schema);
        try {
            var jdbc = new JdbcTemplate(new DriverManagerDataSource(url + "?currentSchema=" + schema,"postgres",""));
            try (var migration = new ClassPathResource("db/migration/V20261215_1200__dingtalk_connector_sync_identity.sql").getInputStream()) {
                jdbc.execute(new String(migration.readAllBytes(), StandardCharsets.UTF_8));
            }
            var json = new ObjectMapper();
            var coordinator = new com.yuewei.plm.module.moldapplication.DingTalkExternalSyncCoordinator(jdbc,json);
            String identity = "35|1122";
            var phone = json.createObjectNode().put("productLineId",35).put("phoneModelCode","1122");
            var molded = json.createObjectNode().put("productLineId",35).put("phoneModelCode","1122").put("moldStatus","1");
            var unmolded = molded.deepCopy().put("moldStatus","2");

            var first = coordinator.claim(statusClaim("status-1",identity,"dingtalk_all",phone,molded));
            assertThat(first).containsEntry("claimed",true);
            completeStatus(coordinator,"status-1",identity,(String)first.get("leaseToken"),json);
            assertThat(coordinator.claim(statusClaim("status-1-replay",identity,"plm",phone,molded)))
                    .containsEntry("claimed",false).containsEntry("status","completed");

            var second = coordinator.claim(statusClaim("status-2",identity,"plm",phone,unmolded));
            assertThat(second).containsEntry("claimed",true);
            completeStatus(coordinator,"status-2",identity,(String)second.get("leaseToken"),json);
            var returned = coordinator.claim(statusClaim("status-3",identity,"dingtalk_all",phone,molded));
            assertThat(returned).containsEntry("claimed",true);
        } finally {
            admin.execute("drop schema " + schema + " cascade");
        }
    }

    private static com.yuewei.plm.module.moldapplication.DingTalkExternalSyncCoordinator.ClaimRequest statusClaim(
            String requestId,String identity,String source,com.fasterxml.jackson.databind.JsonNode phone,
            com.fasterxml.jackson.databind.JsonNode payload) {
        return new com.yuewei.plm.module.moldapplication.DingTalkExternalSyncCoordinator.ClaimRequest(
                "crm","https://crm.example","sku_mold_status",identity,requestId,requestId,
                identity,source,phone,payload);
    }

    private static void completeStatus(com.yuewei.plm.module.moldapplication.DingTalkExternalSyncCoordinator coordinator,
                                       String requestId,String identity,String lease,
                                       ObjectMapper json) {
        coordinator.complete(new com.yuewei.plm.module.moldapplication.DingTalkExternalSyncCoordinator.CompleteRequest(
                "crm","https://crm.example","sku_mold_status",identity,requestId,lease,"completed",null,
                json.createObjectNode().put("moldStatus","1"),""));
    }

    @Test void serializesBothCreatorsAndPreservesAnUnacknowledgedWriteAcrossRestart() throws Exception {
        String schema = "sku_write_" + UUID.randomUUID().toString().replace("-", "");
        String url = System.getenv("PLM_CRM_CATALOG_TEST_URL");
        var admin = new JdbcTemplate(new DriverManagerDataSource(url,"postgres",""));
        admin.execute("create schema " + schema);
        var executor = Executors.newFixedThreadPool(2);
        try {
            var ds = new DriverManagerDataSource(url + "?currentSchema=" + schema, "postgres", "");
            var jdbc = new JdbcTemplate(ds);
            try (var migration = new ClassPathResource("db/migration/V20261214_1200__crm_ordinary_sku_write_coordination.sql")
                    .getInputStream()) {
                jdbc.execute(new String(migration.readAllBytes(), StandardCharsets.UTF_8));
            }
            var transactions = new TransactionTemplate(new DataSourceTransactionManager(ds));
            var writes = new CrmSkuWriteCoordinator(jdbc);
            String code = "NBA4030012201";
            String organization = "https://crm.example|org";
            var start = new CountDownLatch(1);
            Callable<CrmSkuWriteCoordinator.Lease> both = () -> {
                start.await();
                try {
                    return transactions.execute(status -> writes.claim(organization, List.of(code), true));
                } catch (CrmCatalogClient.Failure busy) {
                    assertThat(busy).hasMessageContaining("正在同步");
                    return null;
                }
            };
            var connector = executor.submit(both);
            var plm = executor.submit(() -> {
                start.await();
                try {
                    return transactions.execute(status -> writes.claim(organization, List.of(code), false));
                } catch (CrmCatalogClient.Failure busy) {
                    assertThat(busy).hasMessageContaining("正在同步");
                    return null;
                }
            });
            start.countDown();
            var first = connector.get(5, TimeUnit.SECONDS);
            var second = plm.get(5, TimeUnit.SECONDS);
            assertThat(first == null).isNotEqualTo(second == null);
            if (first != null) writes.beginConnector(first.token());
            else writes.begin(second, List.of(code));
            var other = writes.claim("https://crm.example|other-org", List.of(code), false);
            assertThat(other.needsReadBack()).isEmpty();
            jdbc.update("update plm_crm_ordinary_sku_write set lease_until=clock_timestamp() - interval '1 second'");
            var restarted = new CrmSkuWriteCoordinator(jdbc);
            var retry = restarted.claim(organization, List.of(code), false);
            assertThat(retry.needsReadBack()).containsExactly(code);
            assertThatThrownBy(() -> restarted.begin(retry, List.of(code))).hasMessageContaining("许可已失效");
            restarted.release(retry.token());
            assertThat(restarted.confirmAbsent(organization, code)).isTrue();
            var allowed = restarted.claim(organization, List.of(code), true);
            restarted.beginConnector(allowed.token());
            restarted.finishConnector(allowed.token(), true);
            assertThat(restarted.claim(organization, List.of(code), false).needsReadBack()).isEmpty();
        } finally {
            executor.shutdownNow();
            admin.execute("drop schema " + schema + " cascade");
        }
    }

    @Test void capturesAdoptionAndOnlyReleasedModelSkusAndPersistsStableExternalIds() throws Exception {
        String schema="catalog_"+UUID.randomUUID().toString().replace("-","");
        String url=System.getenv("PLM_CRM_CATALOG_TEST_URL");
        var admin=new JdbcTemplate(new DriverManagerDataSource(url,"postgres",""));
        admin.execute("create schema "+schema);
        try {
            var jdbc=new JdbcTemplate(new DriverManagerDataSource(url+"?currentSchema="+schema,"postgres",""));
            prepareCatalogSchema(jdbc);
            jdbc.execute("""
                    insert into plm_phone_brand(id,name) values(1,'Apple');
                    insert into plm_code_item(code_item_id,code_type,code_value) values(101,'phone_model','0121'),(102,'phone_model','0122');
                    insert into plm_phone_model_member(id,code_item_id,brand_id,model_name) values(11,101,1,'A'),(22,102,1,'B');
                    insert into plm_product(product_id,product_type,development_mode,status,product_name,product_code,product_specific_code,sales_status)
                      values(35,'product_line','launch_v1','archived','示例产品','MBA','BA','on_sale');
                    insert into plm_product_development_state(product_id,data)
                      values(35,'{"launched":{"releaseId":"release-35"},"currentReleaseId":"release-35","revision":{}}');
                    insert into plm_product(product_id,parent_product_id,product_type,status,phone_model_member_id)
                      values(99,35,'model_variant','released',22);
                    insert into plm_product(product_id,parent_product_id,product_type,status,finished_product_code,phone_model_member_id,
                      phone_model_code,color_code,color)
                      values(230,99,'sku','draft','NBA4030012201',22,'0122','01','黑色');
                    insert into plm_collaboration_item(item_id,product_line_id) values(8,35),(9,35);
                    insert into plm_collaboration_mold_set(mold_set_id,item_id,set_name,actual_mexico_arrival_date)
                      values(90,8,'确认采用的套',null),(91,9,'其他模具',current_date);
                    insert into plm_mold_share_confirmation values(1,35,22,90);
                    """);
            jdbc.update("insert into plm_crm_catalog_product(product_id,crm_product_id,crm_series_id) values(35,'crm-product','crm-series')");
            jdbc.update("insert into plm_crm_catalog_sku(external_sku_id,product_id,local_sku_id,crm_sku_id,crm_item_code,paired_item_code) values('230',35,230,'crm-230','NBA4030012201','NBA4030012201')");
            jdbc.update("""
                    insert into plm_crm_catalog_job(product_id,request_id,action,payload,state,result)
                    values(35,'pair-old','SKU_PAIRING','{}'::jsonb,'done',
                      '{"crmProductId":"crm-product","primaryCrmProductId":"crm-product","relatedCrmProductIds":["crm-print"],
                        "mappings":[{"externalSkuId":"230","itemCode":"NBA4030012201","primarySkuId":"crm-230",
                          "sampleSkuIds":["crm-230","crm-print-sku"],"relatedSkuIds":["crm-230","crm-print-sku"]}]}'::jsonb),
                          (35,'pair-new','SKU_PAIRING','{}'::jsonb,'done',
                      '{"crmProductId":"crm-product","primaryCrmProductId":"crm-product",
                        "mappings":[{"externalSkuId":"230","itemCode":"NBA4030012201","primarySkuId":"crm-230",
                          "sampleSkuIds":["crm-230"],"relatedSkuIds":["crm-230"]}]}'::jsonb)
                    """);
            var pairingMigration=new ClassPathResource("db/migration/V20261223_1000__crm_catalog_multi_product_sku_pairing.sql");
            try (var stream=pairingMigration.getInputStream()) {
                jdbc.execute(new String(stream.readAllBytes(), StandardCharsets.UTF_8));
            }
            assertThat(jdbc.queryForObject("select count(*) from plm_crm_catalog_product_scope where product_id=35 and crm_product_id='crm-print' and scope_kind='RELATED' and mapping_status='ACTIVE'",Integer.class))
                    .isEqualTo(1);
            assertThat(jdbc.queryForObject("select count(*) from plm_crm_catalog_sku_pairing where product_id=35 and external_sku_id='230' and crm_sku_id='crm-print-sku' and mapping_status='ACTIVE'",Integer.class))
                    .isZero();
            jdbc.update("""
                    insert into plm_crm_catalog_sku_pairing(product_id,external_sku_id,crm_sku_id,role,mapping_status,mapping_reason)
                    values(35,'230','crm-print-sku','RELATED','REVIEW_REQUIRED','历史重复绑定，等待人工重新确认')
                    """);
            var pairingStore = new CrmCatalogStore(jdbc,new ObjectMapper());
            pairingStore.confirmSkuPairing(35,"230","crm-print-sku","RELATED");
            assertThat(jdbc.queryForObject("select mapping_status from plm_crm_catalog_sku_pairing where product_id=35 and external_sku_id='230' and crm_sku_id='crm-print-sku'",String.class))
                    .isEqualTo("ACTIVE");
            jdbc.update("delete from plm_crm_catalog_sku where external_sku_id='230'");
            var json=new ObjectMapper();
            var store=new CrmCatalogStore(jdbc,json);
            var coding=mock(ResearchProductCodingService.class);
            when(coding.finishedOperationCodes(35)).thenReturn(Set.of("4030"));
            var data=new CrmCatalogData(jdbc,new ProductBusinessCodeGenerator(),coding);
            var bindingCrm = mock(CrmCatalogClient.class);
            when(bindingCrm.ready()).thenReturn(true);
            when(bindingCrm.result(35)).thenReturn(json.nullNode(), json.createObjectNode()
                    .put("productId","crm-product").put("productSeriesId","crm-series").put("publication","UNKNOWN"));
            var access = mock(PilotAccessService.class);
            when(access.visibleSqlClause("product","s.product_id")).thenReturn("true");
            var bindingWorkflow = new CrmCatalogWorkflow(bindingCrm,store,data,json,new CrmSkuWriteCoordinator(jdbc),
                    new com.yuewei.plm.module.moldapplication.DingTalkExternalSyncCoordinator(jdbc,json));
            var service = new CrmCatalogService(bindingCrm,data,store,bindingWorkflow,access,json,mock(CrmSkuBindingTasks.class));
            var bindingInput = json.createObjectNode().put("action","UPDATE").put("requestId","bind-test")
                    .put("existingCrmProductId","crm-product");
            assertThat(data.skus(data.product(35),99L,null,"")).isEmpty();
            assertThatThrownBy(() -> service.submit(99,bindingInput)).hasMessageContaining("正式普通 SKU");
            long bindingTask = (long) service.submit(99,bindingInput.put("bindProductOnly",true)).get("jobId");
            var bindingJob = store.claim();
            assertThat(bindingJob.id()).isEqualTo(bindingTask);
            bindingWorkflow.run(bindingJob);
            verify(bindingCrm).bindProduct(json.createObjectNode().put("externalSystem","PLM")
                    .put("externalProductId","35").put("crmProductId","crm-product"));
            verify(bindingCrm,never()).sync(any());
            assertThat(store.product(35).crmProductId()).isEqualTo("crm-product");
            assertThat(store.latest(35)).singleElement().satisfies(row -> assertThat(row)
                    .containsEntry("action","BIND_PRODUCT").containsEntry("state","done"));
            assertThat(store.modelStatus(35)).hasSize(1);
            assertThat(store.modelsToSync()).isEmpty();
            jdbc.update("update plm_product set status='released' where product_id=230");
            assertThat(store.modelsToSync()).containsExactly(new CrmCatalogStore.PendingModel(35,22,2));
            jdbc.update("insert into plm_mold_application(product_line_id,phone_model_id,mold_set_id,project_id) values(35,22,90,99)");
            assertThat(store.modelsToSync()).containsExactly(new CrmCatalogStore.PendingModel(35,22,3));

            var line=data.product(35);
            assertThat(line.launched()).isTrue();
            var sku=data.skus(line,null,null,"").get(0);
            assertThat(sku.phoneCode()).isEqualTo("0122");
            assertThat(sku.itemCode()).isEqualTo("NBA4030012201");
            assertThat(data.connectorSku(line,230,"NBA4030012201").itemCode()).isEqualTo("NBA4030012201");
            assertThat(data.ordinaryMolds(35,sku)).extracting(CrmCatalogData.Mold::id).containsExactly(90L);
            store.ordinary(35,230);
            assertThat(store.legacySkuId("230")).isNull();
            store.rememberLegacySku("230","crm-230");
            assertThat(store.legacySkuId("230")).isEqualTo("crm-230");
            assertThat(store.receipts(35)).isEmpty();
            store.molds("230",List.of(90L));
            store.receipt(35,new CrmCatalogReceipt("230","crm-230",sku.itemCode(),null,"2",true));

            store.rememberScope(35,"crm-print","RELATED");
            store.rememberSkuPairing(35,"230","crm-print-sku","RELATED");
            jdbc.update("update plm_crm_catalog_sku_pairing set mapping_status='REVIEW_REQUIRED',mapping_reason='本次确认未保留该附加 CRM SKU' where product_id=35 and external_sku_id='230' and crm_sku_id='crm-print-sku'");
            var pairingPayload=json.createObjectNode().put("batchId","pair-readd");
            long pairingTask=store.enqueue(35,"pair-readd","SKU_PAIRING",pairingPayload,null);
            var pairingJob=store.claim();
            assertThat(pairingJob.id()).isEqualTo(pairingTask);
            jdbc.update("update plm_crm_catalog_product_scope set mapping_status='REVIEW_REQUIRED',mapping_reason='需人工重新确认' where product_id=35 and crm_product_id='crm-print'");
            var pairingResult=json.createObjectNode().put("crmProductId","crm-product").put("productSeriesId","crm-series");
            pairingResult.putArray("relatedCrmProductIds").add("crm-print");
            store.completePairing(pairingJob,pairingResult,List.of(
                    new CrmSkuPairing.Receipt("230","crm-230",sku.itemCode(),List.of("crm-print-sku"))), true);
            assertThat(jdbc.queryForObject("select mapping_status from plm_crm_catalog_sku_pairing where product_id=35 and external_sku_id='230' and crm_sku_id='crm-print-sku'",String.class))
                    .isEqualTo("ACTIVE");
            assertThat(jdbc.queryForObject("select scope_kind from plm_crm_catalog_product_scope where product_id=35 and crm_product_id='crm-print'",String.class))
                    .isEqualTo("RELATED");
            assertThat(jdbc.queryForObject("select mapping_status from plm_crm_catalog_product_scope where product_id=35 and crm_product_id='crm-print'",String.class))
                    .isEqualTo("ACTIVE");

            jdbc.update("""
                    insert into plm_finished_product_mapping values
                       (7,35,'NBA4030J012101','precision',11,'0121','01','active'),
                       (8,35,'NBA4030J012102','precision',11,'0121','02','active')
                    """);
            jdbc.execute("""
                    insert into plm_finished_product_mapping_sku values(7,231,11),(7,230,22);
                    insert into plm_mold_entity_identity values(1,90,'active','standard'),(2,90,'active','standard');
                    insert into plm_mold_entity_code_mapping values(10,1,22,'active','MBA10J0122'),(20,2,22,'active','MBA20J0122');
                    insert into plm_finished_product_mapping_mold_basis values
                      (7,1,90,null,11,'MBA10J0121','10'),(7,2,90,null,11,'MBA20J0121','20'),
                      (7,1,90,10,22,'MBA10J0122','10'),(7,2,90,20,22,'MBA20J0122','20');
                    """);
            var mapped = data.mappings(35).get(0);
            assertThat(mapped.structure()).isEqualTo("standard");
            assertThat(mapped.moldSetIds()).containsExactly(90L);
            var style=store.style(35,"precision",11,"standard","J0121");
            assertThat(store.style(35,"precision",11,"standard","J0121")).isEqualTo(style);
            var differentStructure=store.style(35,"precision",11,"alternate","J0121");
            assertThat(differentStructure.externalId()).isNotEqualTo(style.externalId());
            assertThat(differentStructure.segment()).startsWith("J0121-");
            String black=store.shared(35,style,7,"black");
            assertThat(store.shared(35,style,7,"black")).isEqualTo(black);
            assertThat(store.shared(35,style,8,"clear")).isNotEqualTo(black);
            assertThat(store.shared(35,style,7,"black-with-version")).isNotEqualTo(black);
            String sharedCode="CRM-J012101";
            store.molds(black,List.of(90L));
            store.receipt(35,new CrmCatalogReceipt(black,"crm-black",sharedCode,null,"2",true));
            assertThat(store.receipts(35)).extracting(row -> row.get("moldStatus")).containsOnly("2");
            assertThat(store.productsWithArrivals()).isEmpty();
            jdbc.update("update plm_collaboration_mold_set set actual_mexico_arrival_date=(now() at time zone 'Asia/Shanghai')::date+1 where mold_set_id=90");
            assertThat(store.productsWithArrivals()).isEmpty();
            jdbc.update("update plm_collaboration_mold_set set actual_mexico_arrival_date=current_date where mold_set_id=90");
            assertThat(store.productsWithArrivals()).containsExactly(35L);
            assertThat(store.dueSkuLinks(35)).extracting(row -> row.get("external_sku_id")).containsExactlyInAnyOrder("230",black);

            long task=store.enqueue(35,"arrive-test","MOLD_STATUS",json.createObjectNode(),null);
            assertThat(store.enqueue(35,"arrive-test","MOLD_STATUS",json.createObjectNode(),null)).isEqualTo(task);
            var job=store.claim();
            assertThat(job.id()).isEqualTo(task);
            var crm=mock(CrmCatalogClient.class);
            when(crm.target()).thenReturn("https://crm.example");
            var response=json.createObjectNode().put("productId","crm-product").put("productSeriesId","crm-series")
                    .put("syncStatus","SYNCED");
            var confirmedSkus=response.putArray("skus");
            confirmedSkus.addObject().put("externalSkuId","230").put("skuId","crm-230")
                    .put("itemCode",sku.itemCode()).put("moldStatus","1");
            confirmedSkus.addObject().put("externalSkuId",black).put("skuId","crm-black")
                    .put("itemCode",sharedCode).put("moldStatus","1");
            when(crm.sync(any())).thenReturn(response);

            new CrmCatalogWorkflow(crm,store,data,json,new CrmSkuWriteCoordinator(jdbc),
                    new com.yuewei.plm.module.moldapplication.DingTalkExternalSyncCoordinator(jdbc,json)).run(job);

            var update=ArgumentCaptor.forClass(ObjectNode.class);
            verify(crm).sync(update.capture());
            assertThat(update.getValue().path("skus")).containsExactlyInAnyOrder(
                    json.createObjectNode().put("externalSkuId","230").put("moldStatus","1"),
                    json.createObjectNode().put("externalSkuId",black).put("moldStatus","1"));
            assertThat(store.productsWithArrivals()).isEmpty();
            assertThat(store.latest(35)).filteredOn(row -> "MOLD_STATUS".equals(row.get("action")))
                    .singleElement().satisfies(row -> assertThat(row).containsEntry("state","done"));
            store.receipt(35,new CrmCatalogReceipt(black,"crm-black",sharedCode,null,null,false));
            assertThat(store.receipts(35)).filteredOn(row -> black.equals(row.get("externalSkuId")))
                    .singleElement().satisfies(row -> assertThat(row).containsEntry("crmSkuId","crm-black")
                            .containsEntry("itemCode",sharedCode).containsEntry("moldStatus","1"));
            jdbc.update("update plm_mold_entity_code_mapping set status='inactive' where mapping_code_id=20");
            assertThat(data.mappingMolds(7)).isEmpty();

            var publish = json.createObjectNode().put("action","PUBLISH").put("requestId","archived-line-publish");
            long primaryReplacementTask = store.enqueue(35,"pair-primary-replacement","SKU_PAIRING",
                    json.createObjectNode(),null);
            var primaryReplacementJob = store.claim();
            assertThat(primaryReplacementJob.id()).isEqualTo(primaryReplacementTask);
            store.rememberSkuPairing(35,"230","crm-230-new","RELATED");
            var replacementResult = json.createObjectNode().put("crmProductId","crm-product")
                    .put("productSeriesId","crm-series");
            replacementResult.putArray("relatedCrmProductIds").add("crm-print");
            store.completePairing(primaryReplacementJob,replacementResult,List.of(
                    new CrmSkuPairing.Receipt("230","crm-230-new",sku.itemCode(),List.of("crm-print-sku"))),true);
            assertThat(jdbc.queryForObject("select mapping_status from plm_crm_catalog_sku_pairing where product_id=35 and external_sku_id='230' and crm_sku_id='crm-230' and role='PRIMARY'",String.class))
                    .isEqualTo("REVIEW_REQUIRED");
            assertThat(jdbc.queryForObject("select mapping_status from plm_crm_catalog_sku_pairing where product_id=35 and external_sku_id='230' and crm_sku_id='crm-230-new' and role='PRIMARY'",String.class))
                    .isEqualTo("ACTIVE");
            assertThat(jdbc.queryForObject("select mapping_status from plm_crm_catalog_sku_pairing where product_id=35 and external_sku_id='230' and crm_sku_id='crm-print-sku' and role='RELATED'",String.class))
                    .isEqualTo("ACTIVE");

            long oldPrimaryRelatedTask = store.enqueue(35,"pair-old-primary-related","SKU_PAIRING",
                    json.createObjectNode(),null);
            var oldPrimaryRelatedJob = store.claim();
            assertThat(oldPrimaryRelatedJob.id()).isEqualTo(oldPrimaryRelatedTask);
            var oldPrimaryRelatedResult = json.createObjectNode().put("crmProductId","crm-product")
                    .put("productSeriesId","crm-series");
            oldPrimaryRelatedResult.putArray("relatedCrmProductIds").add("crm-print");
            store.completePairing(oldPrimaryRelatedJob,oldPrimaryRelatedResult,List.of(
                    new CrmSkuPairing.Receipt("230","crm-230-new",sku.itemCode(),
                            List.of("crm-print-sku","crm-230"))),true);
            assertThat(jdbc.queryForObject("select role from plm_crm_catalog_sku_pairing where product_id=35 and external_sku_id='230' and crm_sku_id='crm-230'",String.class))
                    .isEqualTo("RELATED");
            assertThat(jdbc.queryForObject("select mapping_status from plm_crm_catalog_sku_pairing where product_id=35 and external_sku_id='230' and crm_sku_id='crm-230'",String.class))
                    .isEqualTo("ACTIVE");

            long stalePairingTask = store.enqueue(35,"pair-stale-confirmation","SKU_PAIRING",json.createObjectNode(),null);
            var stalePairingJob = store.claim();
            assertThat(stalePairingJob.id()).isEqualTo(stalePairingTask);
            var stalePairingResult = json.createObjectNode().put("crmProductId","crm-product")
                    .put("productSeriesId","crm-series");
            stalePairingResult.putArray("relatedCrmProductIds").add("crm-print");
            store.completePairing(stalePairingJob,stalePairingResult,List.of(
                    new CrmSkuPairing.Receipt("230","crm-230-new",sku.itemCode(),List.of("crm-print-sku"))),false);
            assertThat(jdbc.queryForObject("select mapping_status from plm_crm_catalog_sku_pairing where product_id=35 and external_sku_id='230' and crm_sku_id='crm-230-new'",String.class))
                    .isEqualTo("REVIEW_REQUIRED");
            assertThat(jdbc.queryForObject("select mapping_status from plm_crm_catalog_sku_pairing where product_id=35 and external_sku_id='230' and crm_sku_id='crm-print-sku'",String.class))
                    .isEqualTo("REVIEW_REQUIRED");
            assertThat(service.submit(35,publish)).containsKey("jobId");
        } finally {
            admin.execute("drop schema "+schema+" cascade");
        }
    }
    static void prepareCatalogSchema(JdbcTemplate jdbc) throws java.io.IOException {
        jdbc.execute("""
                create table plm_product(
                  product_id bigint primary key,parent_product_id bigint,product_type text,project_kind text,development_mode text,
                  status text not null,deleted_flag integer not null default 0,master_data_status text not null default 'active',
                  lock_status text,product_name text,product_code text,product_specific_code text,sales_status text,
                  finished_product_code text,phone_model_member_id bigint,phone_model_code text,color_code text,color text
                );
                create table plm_product_development_state(product_id bigint primary key,data jsonb not null);
                create table plm_phone_model_member(id bigint primary key,code_item_id bigint,brand_id bigint,
                  model_name text,deleted_flag integer not null default 0,status text default 'enabled');
                create table plm_phone_brand(id bigint primary key,name text,deleted_flag integer not null default 0,status text default 'enabled');
                create table plm_code_item(code_item_id bigint primary key,code_type text,code_value text,
                  status text default 'enabled',deleted_flag integer not null default 0);
                create table plm_finished_product_mapping(mapping_id bigint primary key,product_line_id bigint,
                  mapping_code text,hole_type text,reference_phone_model_id bigint,reference_phone_model_code text,color_code text,status text);
                create table plm_finished_product_mapping_sku(mapping_id bigint,product_id bigint,phone_model_id bigint);
                create table plm_finished_product_mapping_mold_basis(mapping_id bigint,entity_id bigint,mold_set_id bigint,
                  mapping_code_id bigint,phone_model_id bigint,mapping_code text,material_code text);
                create table plm_mold_entity_identity(entity_id bigint,mold_set_id bigint,status text,structure_description text);
                create table plm_mold_entity_code_mapping(mapping_code_id bigint,entity_id bigint,phone_model_id bigint,status text,mapping_code text);
                create table plm_collaboration_mold_set(mold_set_id bigint primary key,item_id bigint,set_name text,
                  master_data_status text default 'active',deleted_flag integer default 0,actual_mexico_arrival_date date);
                create table plm_collaboration_item(item_id bigint primary key,product_line_id bigint,master_data_status text default 'active',deleted_flag int default 0);
                create table plm_collaboration_item_project(item_id bigint,project_id bigint);
                create table plm_collaboration_phone_set_compatibility(item_id bigint,mold_set_id bigint,phone_model_id bigint,pc_confirmed boolean,tpu_confirmed boolean);
                create table plm_mold_share_confirmation(confirmation_id bigint primary key,product_line_id bigint,phone_model_id bigint,mold_set_id bigint);
                create table plm_mold_application(product_line_id bigint,phone_model_id bigint,mold_set_id bigint,project_id bigint,deleted_flag int default 0);
                """);
        for (String name : List.of("V20261201_1200__crm_catalog_sync.sql",
                "V20261201_2200__crm_catalog_legacy_receipt.sql",
                "V20261215_1200__dingtalk_connector_sync_identity.sql",
                "V20261221_1100__crm_catalog_sku_pairing.sql")) {
            var migration=new ClassPathResource("db/migration/"+name);
            try (var stream=migration.getInputStream()) {
                jdbc.execute(new String(stream.readAllBytes(), StandardCharsets.UTF_8));
            }
        }
    }

}
