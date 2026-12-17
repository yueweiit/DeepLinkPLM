package com.yuewei.plm.module.integration.erp.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuewei.plm.common.security.CurrentUser;
import com.yuewei.plm.common.util.ProductBusinessCodeGenerator;
import com.yuewei.plm.module.integration.erp.catalog.ErpCatalogService.GroupMode;
import com.yuewei.plm.module.integration.erp.catalog.ErpCatalogService.GroupSelection;
import com.yuewei.plm.module.integration.erp.catalog.ErpCatalogService.ItemBatch;
import com.yuewei.plm.module.integration.erp.catalog.ErpCatalogService.ItemSelection;
import com.yuewei.plm.module.integration.erp.catalog.ErpCatalogService.SourceSelection;
import com.yuewei.plm.module.integration.erp.catalog.ErpCatalogSources.Kind;
import com.yuewei.plm.module.pilot.PilotAccessService;
import com.yuewei.plm.module.product.service.ResearchProductCodingService;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionTemplate;

@EnabledIfEnvironmentVariable(named = "PLM_ERP_CATALOG_TEST_URL",
        matches = "jdbc:postgresql://127\\.0\\.0\\.1:[1-9][0-9]{3,4}/plm_erp_catalog_test")
class ErpCatalogPostgresTest {
    private String schema;
    private JdbcTemplate admin;
    private JdbcTemplate jdbc;
    private AnnotationConfigApplicationContext context;
    private ErpCatalogTestSite site;
    private ErpCatalogService service;
    private ErpCatalogWorker worker;
    private ErpCatalogStore store;
    private PilotAccessService access;

    @BeforeEach
    void setup() throws Exception {
        String url = System.getenv("PLM_ERP_CATALOG_TEST_URL");
        schema = "erp_sync_" + UUID.randomUUID().toString().replace("-", "");
        admin = new JdbcTemplate(new DriverManagerDataSource(url, "postgres", ""));
        admin.execute("create schema " + schema);
        var ds = new DriverManagerDataSource(url + "?currentSchema=" + schema, "postgres", "");
        jdbc = new JdbcTemplate(ds);
        load("db/migration/V20260719_1000__bom_production_confirmation.sql");
        load("db/migration/V20260720_1001__bom_route_formal_selection.sql");
        load("db/migration/V20261210_1000__erp_catalog_sync.sql");
        load("erp/catalog-fixture.sql");
        site = new ErpCatalogTestSite();
        site.group("ERP 根组", "", true);
        site.group("聚合物 ERP", "ERP 根组", false);
        site.group("模具 TPU", "ERP 根组", false);
        access = mock(PilotAccessService.class);
        when(access.actor()).thenReturn(new CurrentUser(7L, "fixture-admin", "管理员", true));
        when(access.actorId()).thenReturn(7L);
        var coding = mock(ResearchProductCodingService.class);
        when(coding.finishedOperationCodes(1)).thenReturn(Set.of("4030"));
        context = new AnnotationConfigApplicationContext();
        context.registerBean(JdbcTemplate.class, () -> jdbc);
        context.registerBean(NamedParameterJdbcTemplate.class, () -> new NamedParameterJdbcTemplate(jdbc));
        context.registerBean(PlatformTransactionManager.class, () -> new DataSourceTransactionManager(ds));
        context.registerBean(ObjectMapper.class, () -> new ObjectMapper().findAndRegisterModules());
        context.registerBean(ErpCatalogProperties.class, site::properties);
        context.getBeanFactory().registerSingleton("pilotAccessService", access);
        context.getBeanFactory().registerSingleton("researchProductCodingService", coding);
        context.register(TransactionSupport.class, ProductBusinessCodeGenerator.class, ErpCatalogClient.class,
                ErpCatalogSources.class, ErpCatalogStore.class, ErpCatalogService.class, ErpCatalogWorkflow.class, ErpCatalogWorker.class);
        context.refresh();
        service = context.getBean(ErpCatalogService.class);
        store = context.getBean(ErpCatalogStore.class);
        worker = context.getBean(ErpCatalogWorker.class);
    }

    @AfterEach
    void close() {
        if (context != null) context.close();
        if (site != null) site.close();
        if (admin != null) admin.execute("drop schema " + schema + " cascade");
    }

    @Test
    void submitsOnceAndReadsBackAfterLossOfCreateReply() {
        bindInventoryGroup();
        var preview = items(item(Kind.MATERIAL, "20", "Kg", false));
        assertThat(preview.rows().get(0).code()).isEqualTo("000058");
        assertThat(site.calls("create_item_from_crm")).isEmpty();
        when(access.actorId()).thenReturn(8L);
        assertThatThrownBy(() -> service.confirm(preview.previewId())).hasMessageContaining("失效");
        when(access.actorId()).thenReturn(7L);
        assertThat(service.confirm(preview.previewId())).isEqualTo(1);
        assertThat(service.confirm(preview.previewId())).isEqualTo(1);
        site.loseCreateReply = true;
        worker.dispatch();
        assertThat(history()).first().satisfies(job -> {
            assertThat(job.state()).isEqualTo("succeeded");
            assertThat(job.result().erpKey()).isEqualTo("000058");
            assertThat(job.actor()).isEqualTo("fixture-admin");
        });
        assertThat(site.calls("create_item_from_crm")).hasSize(1);
        assertThat(items(item(Kind.MATERIAL, "20", "Kg", false)).rows().get(0).action()).isEqualTo(ErpCatalogPlan.Action.LINK_ITEM);
    }

    @Test
    void takesOfficialSkuConfirmedProcessColorAndBothMoldFormats() {
        assertThat(service.sources(Kind.FINISHED, "", 1).rows()).extracting(row -> row.source().code())
                .containsExactly("NBA4030018501");
        assertThat(service.sources(Kind.SEMI_FINISHED, "NBA1020018501", 1).rows()).extracting(row -> row.source().code())
                .containsExactly("NBA1020018501");
        assertThat(service.sources(Kind.MOLD, "", 1).rows()).extracting(row -> row.source().code())
                .containsExactly("MBA100185", "MBA10J0185");
        assertThat(service.sources(Kind.MATERIAL, "", 1).rows()).extracting(row -> row.source().code())
                .containsExactly("000058");
        run(group(Kind.PRODUCT_GROUP, "1", GroupMode.CREATE, "NBA 亮甲", "ERP 根组"));
        run(group(Kind.FINISHED, "3", GroupMode.CREATE, "NBA4030 成品", "NBA 亮甲"));
        run(group(Kind.SEMI_FINISHED, "40:90", GroupMode.CREATE, "NBA1020 注塑", "NBA 亮甲"));
        run(group(Kind.MOLD, "71", GroupMode.LINK, "模具 TPU", ""));
        run(items(item(Kind.FINISHED, "3", "个：pieza", false), item(Kind.SEMI_FINISHED, "40:90", "个：pieza", true),
                item(Kind.MOLD, "70", "个：pieza", false), item(Kind.MOLD, "71", "个：pieza", true)));
        assertThat(site.calls("create_item_from_crm")).extracting(call -> call.body().path("item_code").asText())
                .containsExactly("NBA4030018501", "NBA1020018501", "MBA100185", "MBA10J0185");
        assertThat(site.calls("create_item_from_crm")).extracting(call -> call.body().path("item_name").asText())
                .containsExactly("SM A17 5G", "SM A17 5G", "SM A17 5G", "SM A17 5G");
        assertThat(service.sources(Kind.FINISHED, "亮甲成品黑色", 1).rows()).hasSize(1);
        assertThat(service.sources(Kind.MOLD, "精孔模具", 1).rows()).hasSize(1);
        assertThat(service.sources(Kind.MOLD, "SM A17 5G", 1).rows()).hasSize(2);
        assertThat(site.calls("create_item_from_crm").get(3).body().path("custom_specifications").asText()).isEqualTo("TPU");
        assertThat(history().subList(0, 4)).allSatisfy(row -> assertThat(row.state()).isEqualTo("succeeded"));
    }

    @Test
    void includesArchivedProductLinesButKeepsArchivedVariantsAndSkusOutOfTheCatalog() {
        jdbc.update("update plm_product set status='archived' where product_id=1");

        assertThat(service.sources(Kind.PRODUCT_GROUP, "", 1).rows())
                .extracting(row -> row.source().id()).containsExactly("1");
        assertThat(service.sources(Kind.FINISHED, "", 1).rows())
                .extracting(row -> row.source().code()).containsExactly("NBA4030018501");
        assertThat(service.sources(Kind.SEMI_FINISHED, "", 1).rows())
                .extracting(row -> row.source().code()).containsExactly("NBA1020018501");
        assertThat(service.sources(Kind.MOLD, "", 1).rows())
                .extracting(row -> row.source().code()).containsExactly("MBA100185", "MBA10J0185");

        run(group(Kind.PRODUCT_GROUP, "1", GroupMode.CREATE, "NBA 亮甲", "ERP 根组"));

        jdbc.update("update plm_product set status='archived' where product_id=2");
        assertThat(service.sources(Kind.FINISHED, "", 1).rows()).isEmpty();
        assertThat(service.sources(Kind.SEMI_FINISHED, "", 1).rows()).isEmpty();
        assertThat(service.sources(Kind.MOLD, "", 1).rows())
                .extracting(row -> row.source().code()).containsExactly("MBA100185", "MBA10J0185");

        jdbc.update("update plm_product set status='released' where product_id=2");
        jdbc.update("update plm_product set status='archived' where product_id=3");
        assertThat(service.sources(Kind.FINISHED, "", 1).rows()).isEmpty();
    }

    @Test
    void reconcilesAConnectorUpdatedSkuAgainstTheSamePlmItemAndLeafGroup() {
        var coding = mock(com.yuewei.plm.module.integration.dingtalk.service.UnifiedDingTalkCodingService.class);
        when(coding.resolveProductLine("BA", 1L, null)).thenReturn(Map.of(
                "productLineId", 1L, "productSpecificCode", "BA", "productName", "亮甲"));
        var client = context.getBean(ErpCatalogClient.class);
        var connector = new DingTalkProductCodeCatalog(context.getBean(ErpCatalogSources.class), coding,
                context.getBean(ProductBusinessCodeGenerator.class), store, client);
        var catalog = connector.resolve("不同的型号简称", "0185", 1L, "BA");
        assertThat(catalog).hasSize(2).allSatisfy(item -> assertThat(item).containsEntry("erpItemName", "SM A17 5G"));
        var sku = catalog.stream().filter(row -> Boolean.TRUE.equals(row.get("finishedProduct"))).findFirst().orElseThrow();
        assertThat(sku).containsEntry("code", "NBA4030018501").containsEntry("skuId", "3")
                .containsEntry("phoneModelCode", "0185").containsEntry("colorCode", "01")
                .containsEntry("label", "SM A17 5G").containsEntry("erpItemName", "SM A17 5G");
        String group = "NBA4030 旧ERP末级组";
        site.group(group, "ERP 根组", false);
        String code = sku.get("code").toString();
        site.item(code, "旧名称", group, sku.get("erpStockUnit").toString());
        assertThatThrownBy(() -> connector.reconcile(1, "finished", code, client.baseUrl(), group))
                .hasMessageContaining("名称");
        assertThat(store.itemBinding(client.target(), code)).isEmpty();
        site.item(code, sku.get("label").toString(), group, sku.get("erpStockUnit").toString());
        site.items.get(code).put("custom_specifications", sku.get("erpSpecification").toString());
        assertThat(connector.reconcile(1, "finished", code, client.baseUrl(), group)).containsEntry("status", "linked");
        assertThat(store.itemBinding(client.target(), code)).hasValueSatisfying(binding -> assertThat(binding.verified()).isTrue());
        assertThat(store.groupBinding(client.target(), "process:1:4030")).contains(group);
    }

    @Test
    void approvedMoldOutsideTheArchiveUsesItsOwnBasePhoneCodeAndWaitsForAFactoryName() {
        var coding = mock(com.yuewei.plm.module.integration.dingtalk.service.UnifiedDingTalkCodingService.class);
        when(coding.resolveProductLine(null, 1L, null)).thenReturn(Map.of(
                "productLineId", 1L, "productSpecificCode", "BA", "productName", "亮甲"));
        var connector = new DingTalkProductCodeCatalog(context.getBean(ErpCatalogSources.class), coding,
                context.getBean(ProductBusinessCodeGenerator.class), store, context.getBean(ErpCatalogClient.class));
        String code = "MBA10J1121";
        var approval = Map.<String, Object>of("productLineId", 1L, "phoneModelCode", "0185", "moldCodes", List.of(code));
        assertThat(connector.resolveErpItem(1, "mold", code)).containsEntry("status", "waiting");
        assertThat(connector.molds(approval, null, null)).singleElement().satisfies(item ->
                assertThat(item).containsEntry("label", "").containsEntry("erpItemName", ""));

        jdbc.update("insert into plm_code_item(code_item_id,code_type,code_value,code_name,status) values(52,'phone_model','1121','基准机工厂简称','enabled')");

        assertThat(connector.molds(approval, null, null)).singleElement().satisfies(item ->
                assertThat(item).containsEntry("erpItemName", "基准机工厂简称").containsEntry("code", code));
        assertThat(connector.resolveErpItem(1, "mold", code))
                .containsEntry("status", "ready")
                .containsEntry("erpItemName", "基准机工厂简称").containsEntry("productGroupCode", "MBA10");
        assertThat(connector.resolveErpItem(1, "semi_finished", "NBA1020018501"))
                .containsEntry("erpItemName", "SM A17 5G");
    }

    @Test
    void reconcilesC8RenameAndMoveAndKeepsAllLocalReferencesCurrent() {
        bindInventoryGroup();
        run(items(item(Kind.MATERIAL, "20", "Kg", false)));
        site.group("替代父级", "ERP 根组", true);
        String target = context.getBean(ErpCatalogClient.class).target();
        store.bindGroup(target, "other-plm-group", "聚合物 ERP");
        site.loseRenameReply = true;
        run(group(Kind.INVENTORY_GROUP, "10", GroupMode.UPDATE, "新聚合物 ERP", "替代父级"));
        assertThat(history().get(0).result().previousKey()).isEqualTo("聚合物 ERP");
        assertThat(history().get(0).result().erpKey()).isEqualTo("新聚合物 ERP");
        assertThat(store.groupBinding(target, "other-plm-group")).contains("新聚合物 ERP");
        assertThat(items(item(Kind.MATERIAL, "20", "Kg", false)).rows().get(0).group()).isEqualTo("新聚合物 ERP");
        assertThat(site.calls("update_item_group_from_crm")).hasSize(1);
    }

    @Test
    void leavesERPAloneWhenTheSourceOrExistingFieldsDiffer() {
        bindInventoryGroup();
        site.item("000058", "旧物料名称", "聚合物 ERP", "Kg");
        var blocked = items(item(Kind.MATERIAL, "20", "Kg", false));
        assertThat(blocked.previewId()).isNull();
        assertThat(blocked.rows().get(0).issue()).contains("名称");
        site.items.clear();
        var preview = items(item(Kind.MATERIAL, "20", "Kg", false));
        jdbc.update("update plm_inventory set inventory_name='修改后的名称' where inventory_id=20");
        run(preview);
        assertThat(history().get(0).state()).isEqualTo("review");
        assertThat(site.calls("create_item_from_crm")).isEmpty();
    }

    @Test
    void retainsAGroupChangedAfterPreview() {
        bindInventoryGroup();
        var preview = group(Kind.INVENTORY_GROUP, "10", GroupMode.UPDATE, "新聚合物 ERP", "");
        site.groups.get("聚合物 ERP").put("modified", "external-v2");
        run(preview);
        assertThat(history().get(0).state()).isEqualTo("review");
        assertThat(site.calls("update_item_group_from_crm")).isEmpty();
    }

    @Test
    void doesNotGenerateASemiFinishedCodeWhenTheConfirmedRouteStoresAConflictingCode() {
        jdbc.update("update plm_process set business_operation_code='NBA20200185' where process_id=31");
        assertThat(service.sources(Kind.SEMI_FINISHED, "", 1).rows()).isEmpty();
        assertThat(site.calls("create_item_from_crm")).isEmpty();
    }

    @Test
    void usesTheFormalSelectionAndStopsUsingWithdrawnBomAndRouteVersions() {
        jdbc.update("update plm_process set status='draft' where process_id=31");
        assertThat(service.sources(Kind.SEMI_FINISHED, "", 1).rows()).extracting(row -> row.source().code())
                .containsExactly("NBA1020018501");
        jdbc.update("update plm_product_bom_route set status='archived' where product_bom_route_id=61");
        assertThat(service.sources(Kind.SEMI_FINISHED, "", 1).rows()).isEmpty();
        jdbc.update("update plm_product_bom_route set status='active' where product_bom_route_id=61");
        jdbc.update("update plm_product_bom set status='archived' where product_bom_id=60");
        assertThat(service.sources(Kind.SEMI_FINISHED, "", 1).rows()).isEmpty();
    }

    @Test
    void serializesTwoSubmittedTasksForTheSameErpCode() throws Exception {
        bindInventoryGroup();
        var one = items(item(Kind.MATERIAL, "20", "Kg", false));
        var two = items(item(Kind.MATERIAL, "20", "Kg", false));
        service.confirm(one.previewId());
        service.confirm(two.previewId());
        var workers = Executors.newFixedThreadPool(2);
        try {
            var first = workers.submit(worker::dispatch);
            var second = workers.submit(worker::dispatch);
            first.get(20, TimeUnit.SECONDS);
            second.get(20, TimeUnit.SECONDS);
        } finally {
            workers.shutdownNow();
        }
        assertThat(site.calls("create_item_from_crm")).hasSize(1);
        assertThat(history().subList(0, 2)).allSatisfy(job -> assertThat(job.state()).isEqualTo("succeeded"));
    }

    @Test
    void resumesTheOriginalJobAndBlocksRecreationOnErpRenumbering() {
        bindInventoryGroup();
        site.unavailableCreates = 1;
        run(items(item(Kind.MATERIAL, "20", "Kg", false)));
        var failed = history().get(0);
        assertThat(failed.state()).isEqualTo("failed");
        assertThat(failed.result().needsItemCheck()).isTrue();
        service.retry(Long.parseLong(failed.id()), true);
        site.nextItemCode = "SERIES-1";
        worker.dispatch();
        var reviewed = history().get(0);
        assertThat(reviewed.id()).isEqualTo(failed.id());
        assertThat(reviewed.attempts()).isEqualTo(2);
        assertThat(reviewed.state()).isEqualTo("review");
        assertThat(reviewed.result().erpKey()).isEqualTo("SERIES-1");
        assertThat(items(item(Kind.MATERIAL, "20", "Kg", false)).rows().get(0).issue()).contains("SERIES-1");
        assertThat(site.calls("create_item_from_crm")).hasSize(2);
    }

    @Test
    void onlyRechecksAfterAnUnacknowledgedCreateThatRenumberedTheItem() {
        bindInventoryGroup();
        site.nextItemCode = "SERIES-LOST";
        site.loseCreateReply = true;
        run(items(item(Kind.MATERIAL, "20", "Kg", false)));
        var pending = history().get(0);
        assertThat(pending.result().needsItemCheck()).isTrue();
        assertThat(site.items).containsOnlyKeys("SERIES-LOST");
        var next = items(item(Kind.MATERIAL, "20", "Kg", false));
        assertThat(next.previewId()).isNull();
        assertThat(next.rows().get(0).issue()).contains("原同步任务");
        service.retry(Long.parseLong(pending.id()), false);
        assertThat(history().get(0).state()).isEqualTo("queued");
        worker.dispatch();
        assertThat(history().get(0).result().needsItemCheck()).isTrue();
        assertThat(site.calls("create_item_from_crm")).hasSize(1);
    }

    @Test
    void keepsTheWriteReservationAfterTheDeliveryTransactionRollsBack() {
        String target = context.getBean(ErpCatalogClient.class).target();
        var transaction = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
        transaction.executeWithoutResult(status -> {
            store.startItemWrite(target, "000058");
            status.setRollbackOnly();
        });
        assertThat(store.itemBinding(target, "000058")).hasValueSatisfying(binding ->
                assertThat(binding.awaitingResult()).isTrue());
    }

    @Test
    void permitsAFreshPreviewAfterADefiniteC5Rejection() {
        bindInventoryGroup();
        site.rejectedCreates = 1;
        run(items(item(Kind.MATERIAL, "20", "unknown-uom", false)));
        assertThat(history().get(0).state()).isEqualTo("review");
        assertThat(history().get(0).result().needsItemCheck()).isFalse();
        assertThat(items(item(Kind.MATERIAL, "20", "Kg", false)).readyCount()).isEqualTo(1);
    }

    private void bindInventoryGroup() {
        run(group(Kind.INVENTORY_GROUP, "10", GroupMode.LINK, "聚合物 ERP", ""));
    }

    private ErpCatalogService.Preview group(Kind kind, String id, GroupMode mode, String name, String parent) {
        return service.previewGroup(new GroupSelection(new SourceSelection(kind, id), mode, name, parent));
    }

    private ItemSelection item(Kind kind, String id, String unit, boolean specification) {
        return new ItemSelection(new SourceSelection(kind, id), unit, specification);
    }

    private ErpCatalogService.Preview items(ItemSelection... records) {
        return service.previewItems(new ItemBatch(List.of(records)));
    }

    private void run(ErpCatalogService.Preview preview) {
        assertThat(preview.previewId()).withFailMessage("Preview was blocked: %s", preview.rows()).isNotNull();
        assertThat(service.confirm(preview.previewId())).isEqualTo(preview.readyCount());
        worker.dispatch();
    }

    private List<ErpCatalogStore.History> history() {
        return service.history(1).rows();
    }

    private void load(String path) throws Exception {
        try (var fixture = new ClassPathResource(path).getInputStream()) {
            jdbc.execute(new String(fixture.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    @Configuration
    @EnableTransactionManagement(proxyTargetClass = true)
    static class TransactionSupport {}
}
