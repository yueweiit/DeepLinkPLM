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

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@EnabledIfEnvironmentVariable(named="PLM_CRM_CATALOG_TEST_URL", matches="jdbc:postgresql://127\\.0\\.0\\.1:15527/plm_catalog_test")
class CrmCatalogPostgresTest {
    @Test void capturesAdoptionAndOnlyReleasedModelSkusAndPersistsStableExternalIds() throws Exception {
        String schema="catalog_"+UUID.randomUUID().toString().replace("-","");
        String url=System.getenv("PLM_CRM_CATALOG_TEST_URL");
        var admin=new JdbcTemplate(new DriverManagerDataSource(url,"postgres",""));
        admin.execute("create schema "+schema);
        try {
            var jdbc=new JdbcTemplate(new DriverManagerDataSource(url+"?currentSchema="+schema,"postgres",""));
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
            for (String name : List.of("V20261201_1200__crm_catalog_sync.sql","V20261201_2200__crm_catalog_legacy_receipt.sql")) {
                var migration=new ClassPathResource("db/migration/"+name);
                try (var stream=migration.getInputStream()) {
                    jdbc.execute(new String(stream.readAllBytes(), StandardCharsets.UTF_8));
                }
            }
            jdbc.execute("""
                    insert into plm_phone_brand(id,name) values(1,'Apple');
                    insert into plm_code_item(code_item_id,code_type,code_value) values(101,'phone_model','0121'),(102,'phone_model','0122');
                    insert into plm_phone_model_member(id,code_item_id,brand_id,model_name) values(11,101,1,'A'),(22,102,1,'B');
                    insert into plm_product(product_id,product_type,status,product_name,product_code,product_specific_code,sales_status)
                      values(35,'product_line','released','示例产品','MBA','BA','on_sale');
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
            var bindingWorkflow = new CrmCatalogWorkflow(bindingCrm,store,data,json);
            var service = new CrmCatalogService(bindingCrm,data,store,bindingWorkflow,access,json);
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
            var sku=data.skus(line,null,null,"").get(0);
            assertThat(sku.phoneCode()).isEqualTo("0122");
            assertThat(sku.itemCode()).isEqualTo("NBA4030012201");
            assertThat(data.ordinaryMolds(35,sku)).extracting(CrmCatalogData.Mold::id).containsExactly(90L);
            store.ordinary(35,230);
            assertThat(store.legacySkuId("230")).isNull();
            store.rememberLegacySku("230","crm-230");
            assertThat(store.legacySkuId("230")).isEqualTo("crm-230");
            assertThat(store.receipts(35)).isEmpty();
            store.molds("230",List.of(90L));
            store.receipt(35,new CrmCatalogReceipt("230","crm-230",sku.itemCode(),null,"2",true));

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
            var response=json.createObjectNode().put("productId","crm-product").put("productSeriesId","crm-series")
                    .put("syncStatus","SYNCED");
            var confirmedSkus=response.putArray("skus");
            confirmedSkus.addObject().put("externalSkuId","230").put("skuId","crm-230")
                    .put("itemCode",sku.itemCode()).put("moldStatus","1");
            confirmedSkus.addObject().put("externalSkuId",black).put("skuId","crm-black")
                    .put("itemCode",sharedCode).put("moldStatus","1");
            when(crm.sync(any())).thenReturn(response);

            new CrmCatalogWorkflow(crm,store,data,json).run(job);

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
        } finally {
            admin.execute("drop schema "+schema+" cascade");
        }
    }
}
