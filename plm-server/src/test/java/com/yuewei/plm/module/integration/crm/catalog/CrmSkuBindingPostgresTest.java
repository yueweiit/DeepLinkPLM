package com.yuewei.plm.module.integration.crm.catalog;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.yuewei.plm.common.security.CurrentUser;
import com.yuewei.plm.common.util.ProductBusinessCodeGenerator;
import com.yuewei.plm.module.moldapplication.DingTalkExternalSyncCoordinator;
import com.yuewei.plm.module.moldapplication.MoldApplicationProperties;
import com.yuewei.plm.module.moldapplication.MoldApplicationService;
import com.yuewei.plm.module.moldapplication.MoldApprovalDispatchProperties;
import com.yuewei.plm.module.moldapplication.MoldApprovalDispatchWorker;
import com.yuewei.plm.module.moldapplication.MoldApprovalWorkflowService;
import com.yuewei.plm.module.moldapplication.MoldDingTalkClient;
import com.yuewei.plm.module.notification.SystemNotificationService;
import com.yuewei.plm.module.pilot.PilotAccessService;
import com.yuewei.plm.module.product.service.ResearchProductCodingService;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@EnabledIfEnvironmentVariable(named = "PLM_CRM_CATALOG_TEST_URL", matches = "jdbc:postgresql://127\\.0\\.0\\.1:15527/plm_catalog_test")
class CrmSkuBindingPostgresTest {
    private static final String TARGET = "https://crm.example";
    private static final String BLACK = "NBA4030012201";
    private static final String CLEAR = "NBA4030012202";
    private final ObjectMapper json = new ObjectMapper();
    private final ProductBusinessCodeGenerator codes = new ProductBusinessCodeGenerator();

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void approvalWaitsForAllBindingsWhileLegacySuccessAndHumanApprovalProceed(boolean sameNodeActions) throws Exception {
        String url = System.getenv("PLM_CRM_CATALOG_TEST_URL");
        String schema = "crm_binding_" + UUID.randomUUID().toString().replace("-", "");
        var admin = new JdbcTemplate(new DriverManagerDataSource(url, "postgres", ""));
        admin.execute("create schema " + schema);
        var source = new DriverManagerDataSource(url + "?currentSchema=" + schema, "postgres", "");
        var jdbc = new JdbcTemplate(source);
        try {
            CrmCatalogPostgresTest.prepareCatalogSchema(jdbc);
            prepareApprovalSchema(jdbc);
            migrate(jdbc, "V20261223_1000__crm_catalog_multi_product_sku_pairing.sql",
                    "V20261224_1100__mold_approval_and_research_flow_templates.sql",
                    "V20261224_1200__mold_approval_dispatch.sql",
                    "V20261224_2100__mold_approval_action_dependencies.sql");
            jdbc.execute("""
                    insert into plm_mold_approval_workflow(workflow_id,source_type,workflow_name,status)
                        values(1,'model','CRM SKU Binding','published');
                    insert into plm_mold_approval_instance(instance_id,application_id,workflow_id,workflow_version,
                        source_type,status,workflow_snapshot,submitted_by)
                        values(1,1,1,1,'model','in_progress',
                           '{"nodes":[
                               {"stepNo":1,"nodeCode":"SYNC","name":"同步编码","resolvedUserIds":[1],"actions":["CRM_SKU_SYNC"]},
                               {"stepNo":2,"nodeCode":"MOLDED","name":"确认开模","resolvedUserIds":[1],"actions":["CRM_MARK_MOLDED"]}
                           ]}',1);
                    insert into plm_mold_approval_task(instance_id,step_no,node_code,node_name,approver_user_id)
                        values(1,1,'SYNC','同步编码',1);
                    """);
            if (sameNodeActions) {
                jdbc.update("""
                        update plm_mold_approval_instance
                           set workflow_snapshot=jsonb_set(jsonb_set(workflow_snapshot,'{nodes,0,actions}',
                               '["CRM_MARK_MOLDED","CRM_SKU_SYNC"]'),'{nodes,1,actions}','[]')
                         where instance_id=1
                        """);
            }

            var transactions = new DataSourceTransactionManager(source);
            var tx = new TransactionTemplate(transactions);
            var ledger = new DingTalkExternalSyncCoordinator(jdbc, json);
            tx.executeWithoutResult(ignored -> recordSuccessfulDelivery(ledger, BLACK, "crm-black"));
            migrate(jdbc, "V20261224_2200__crm_sku_binding_reconciliation.sql");

            var crm = mock(CrmCatalogClient.class);
            when(crm.configured()).thenReturn(true);
            when(crm.ready()).thenReturn(true);
            when(crm.target()).thenReturn(TARGET);
            when(crm.result(35)).thenReturn(json.readTree("""
                    {"productId":"crm-product","productSeriesId":"series","skus":[]}
                    """));
            when(crm.series("series")).thenReturn(json.readTree("""
                    {"id":"series","organizationId":"org","seriesCode":"NBA4030","seriesNameZh":"亮甲 2.0"}
                    """));
            when(crm.models()).thenReturn(json.readTree("""
                    [{"id":"phone","modelCode":"0122","status":"ACTIVE"}]
                    """));
            var remoteBlack = candidate(BLACK, "crm-black");
            var remoteClear = candidate(CLEAR, "crm-clear");
            when(crm.skuPage("series", "", 1)).thenReturn(page(remoteBlack, remoteClear));
            when(crm.bindSkus(any())).thenReturn(json.createObjectNode(), binding("230", "crm-black"),
                    binding("231", "crm-clear"));

            var coding = mock(ResearchProductCodingService.class);
            when(coding.finishedOperationCodes(35)).thenReturn(Set.of("4030"));
            var data = new CrmCatalogData(jdbc, codes, coding);
            var storeProxy = new ProxyFactory(new CrmCatalogStore(jdbc, json));
            storeProxy.setProxyTargetClass(true);
            storeProxy.addAdvice(new TransactionInterceptor(transactions, new AnnotationTransactionAttributeSource(false)));
            var store = (CrmCatalogStore) storeProxy.getProxy();
            var tasks = new CrmSkuBindingTasks(jdbc, json, crm);
            var worker = new CrmSkuBindingWorker(tasks, new DingTalkCrmSkuDelivery(crm, data, store,
                    new CrmSkuWriteCoordinator(jdbc)), crm, json);
            try {
                assertThat(tasks.receipts(35)).singleElement().satisfies(receipt -> {
                    assertThat(receipt.itemCode()).isEqualTo(BLACK);
                    assertThat(receipt.status()).isEqualTo("waiting");
                });
                worker.runPending();
                assertThat(tasks.receipts(35)).singleElement().satisfies(receipt ->
                        assertThat(receipt.reason()).contains("等待 PLM 建立正式成品 SKU"));
                assertThat(jdbc.queryForObject("select state from plm_external_sync_identity where entity_code=?",
                        String.class, BLACK)).isEqualTo("completed");

                tx.executeWithoutResult(ignored -> recordSuccessfulDelivery(ledger, CLEAR, "crm-clear"));
                worker.runPending();
                assertThat(tasks.receipts(35)).extracting(CrmSkuBindingTasks.Receipt::itemCode)
                        .containsExactly(BLACK, CLEAR);
                verify(crm, times(0)).bindSkus(any());

                verifyApprovalDispatch(jdbc, tx, crm, data, store, ledger, tasks, worker, remoteBlack, remoteClear);
            } finally {
                worker.stop();
            }
        } finally {
            admin.execute("drop schema " + schema + " cascade");
        }
    }

    private void verifyApprovalDispatch(JdbcTemplate jdbc, TransactionTemplate tx, CrmCatalogClient crm,
                                        CrmCatalogData data, CrmCatalogStore store, DingTalkExternalSyncCoordinator ledger,
                                        CrmSkuBindingTasks tasks, CrmSkuBindingWorker worker,
                                        JsonNode remoteBlack, JsonNode remoteClear) throws Exception {
        var access = mock(PilotAccessService.class);
        when(access.actor()).thenReturn(new CurrentUser(1L, "tester", "Test User", true));
        when(access.hasPermission(anyString())).thenReturn(true);
        when(access.visibleSqlClause("product", "s.product_id")).thenReturn("true");
        var applications = mock(MoldApplicationService.class);
        var notifications = mock(SystemNotificationService.class);
        var workflows = new MoldApprovalWorkflowService(jdbc, json, access, applications, notifications);
        long firstTask = jdbc.queryForObject("select task_id from plm_mold_approval_task where instance_id=1", Long.class);
        var afterFirstDecision = tx.execute(ignored -> workflows.decide(firstTask, "approve", ""));
        assertThat(afterFirstDecision).containsEntry("currentStep", 2).containsEntry("status", "in_progress");
        assertThat(actionStatus(jdbc, "CRM_SKU_SYNC")).isEqualTo("pending");
        long nextTask = jdbc.queryForObject("select task_id from plm_mold_approval_task where step_no=2", Long.class);
        var afterFinalDecision = tx.execute(ignored -> workflows.decide(nextTask, "approve", ""));
        assertThat(afterFinalDecision).containsEntry("status", "approved");
        verify(applications).grantInternalApproval(1, 1, nextTask);

        var connector = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var posted = new CopyOnWriteArrayList<String>();
        connector.createContext("/plm/approval-events", request -> {
            try (request) {
                posted.add(json.readTree(request.getRequestBody()).path("actionCode").asText());
                reply(request, "{\"status\":\"accepted\"}");
            }
        });
        var delivery = json.createObjectNode().put("state", "done").put("crmBaseUrl", TARGET);
        delivery.putArray("crmSkuCodes").add(BLACK).add(CLEAR);
        connector.createContext("/plm/approval-delivery-status", request -> {
            try (request) {
                reply(request, delivery.toString());
            }
        });
        connector.start();
        var settings = new MoldApprovalDispatchProperties();
        settings.setConnectorUrl("http://127.0.0.1:" + connector.getAddress().getPort());
        var formSettings = new MoldApplicationProperties();
        formSettings.setConnectorToken("test-approval");
        var dispatch = new MoldApprovalDispatchWorker(jdbc, json, formSettings, settings, applications, workflows,
                mock(MoldDingTalkClient.class), notifications, tasks);
        try {
            dispatchDue(jdbc, dispatch);
            dispatchDue(jdbc, dispatch);
            dispatchDue(jdbc, dispatch);
            assertThat(posted).containsExactly("CRM_SKU_SYNC");
            assertThat(actionStatus(jdbc, "CRM_SKU_SYNC")).isEqualTo("waiting_binding");
            assertThat(actionStatus(jdbc, "CRM_MARK_MOLDED")).isEqualTo("waiting_dependency");

            jdbc.update("update plm_product set status='released' where product_id=230");
            runBindingsDue(jdbc, worker);
            assertThat(jdbc.queryForObject("select count(*) from plm_crm_catalog_sku", Integer.class)).isZero();
            assertThat(tasks.receipts(35).get(0).reason()).contains("回执不完整");
            runBindingsDue(jdbc, worker);
            dispatchDue(jdbc, dispatch);
            assertThat(tasks.receipts(35).get(0).status()).isEqualTo("bound");
            assertThat(actionStatus(jdbc, "CRM_SKU_SYNC")).isEqualTo("waiting_binding");

            jdbc.update("update plm_product set status='released' where product_id=231");
            when(crm.skuPage("series", "", 1)).thenReturn(page(remoteBlack, remoteClear, candidate(CLEAR, "crm-conflict")));
            runBindingsDue(jdbc, worker);
            dispatchDue(jdbc, dispatch);
            assertThat(tasks.receipts(35).get(1).reason()).contains("有多条候选");
            assertThat(actionStatus(jdbc, "CRM_SKU_SYNC")).isEqualTo("pending_review");
            assertThat(actionStatus(jdbc, "CRM_MARK_MOLDED")).isEqualTo("waiting_dependency");
            assertThat(posted).containsExactly("CRM_SKU_SYNC");

            when(crm.skuPage("series", "", 1)).thenReturn(page(remoteBlack, remoteClear));
            var workflow = new CrmCatalogWorkflow(crm, store, data, json, new CrmSkuWriteCoordinator(jdbc), ledger);
            var catalog = new CrmCatalogService(crm, data, store, workflow, access, json, tasks);
            long taskId = tasks.receipts(35).get(1).bindingTaskId();
            assertThat(catalog.status(99)).containsKey("skuBindingTasks");
            catalog.retrySkuBinding(99, taskId);
            runBindingsDue(jdbc, worker);
            dispatchDue(jdbc, dispatch);
            assertThat(actionStatus(jdbc, "CRM_SKU_SYNC")).isEqualTo("completed");
            dispatchDue(jdbc, dispatch);
            dispatchDue(jdbc, dispatch);
            assertThat(actionStatus(jdbc, "CRM_MARK_MOLDED")).isEqualTo("completed");
            assertThat(posted).containsExactly("CRM_SKU_SYNC", "CRM_MARK_MOLDED");

            runBindingsDue(jdbc, worker);
            assertThat(tasks.receipts(35)).extracting(CrmSkuBindingTasks.Receipt::status).containsExactly("bound", "bound");
            assertThat(jdbc.queryForObject("""
                    select count(*) from plm_crm_catalog_sku_pairing where role='PRIMARY' and mapping_status='ACTIVE'
                    """, Integer.class)).isEqualTo(2);
            verify(crm, times(3)).bindSkus(any());
        } finally {
            ReflectionTestUtils.invokeMethod(dispatch, "stop");
            connector.stop(0);
        }
    }

    private static void prepareApprovalSchema(JdbcTemplate jdbc) {
        jdbc.execute("""
                create table sys_user(user_id bigint primary key,username text,display_name text);
                insert into sys_user values(1,'tester','Test User');
                alter table plm_mold_application
                    add application_id bigint primary key, add applicant_id bigint references sys_user(user_id),
                    add title text, add model text, add tipo text, add generated_codes text,
                    add execution_intent text, add form_data jsonb not null default '{}',
                    add source_snapshot_json jsonb, add execution_resolution_json jsonb, add phone_code_item_id bigint;
                create table plm_mold_approval_cc_recipient(cc_id bigint primary key,instance_id bigint,step_no integer,
                    node_code text,node_name text,recipient_user_id bigint,created_at timestamptz);
                insert into plm_phone_brand(id,name) values(1,'Apple');
                insert into plm_code_item(code_item_id,code_type,code_value) values(102,'phone_model','0122');
                insert into plm_phone_model_member(id,code_item_id,brand_id,model_name) values(22,102,1,'Phone 0122');
                insert into plm_product(product_id,product_type,status,product_name,product_specific_code)
                    values(35,'product_line','released','亮甲 2.0','BA');
                insert into plm_product(product_id,parent_product_id,product_type,status,phone_model_member_id)
                    values(99,35,'model_variant','released',22);
                insert into plm_product(product_id,parent_product_id,product_type,status,finished_product_code,
                    phone_model_member_id,phone_model_code,color_code,color)
                    values (230,99,'sku','draft','NBA4030012201',22,'0122','01','黑色'),
                           (231,99,'sku','draft','NBA4030012202',22,'0122','02','透明');
                insert into plm_mold_application(application_id,applicant_id,product_line_id,phone_model_id,phone_code_item_id,model,tipo)
                    values(1,1,35,22,102,'Phone 0122','BA');
                """);
    }

    private void recordSuccessfulDelivery(DingTalkExternalSyncCoordinator ledger, String code, String crmSkuId) {
        var parts = codes.parseProductStateCode(code);
        var identity = json.createObjectNode().put("productLineId", 35).put("itemCode", code).put("kind", "finished")
                .put("productSpecificCode", parts.productSpecificCode()).put("phoneModelCode", parts.phoneModelCode())
                .put("colorCode", parts.colorCode());
        String reference = "delivery-" + code;
        var claim = ledger.claim(new DingTalkExternalSyncCoordinator.ClaimRequest("crm", TARGET, "sku", code,
                reference, "test-dingtalk", code, "dingtalk_all", identity, json.createObjectNode()));
        ledger.complete(new DingTalkExternalSyncCoordinator.CompleteRequest("crm", TARGET, "sku", code,
                reference, (String) claim.get("leaseToken"), "completed", crmSkuId, json.createObjectNode(), ""));
    }

    private JsonNode candidate(String code, String id) {
        var parts = codes.parseProductStateCode(code);
        return json.createObjectNode().put("id", id).put("itemCode", code).put("organizationId", "org")
                .put("productSeriesId", "series").put("modelCode", "0122").put("phoneModelId", "phone")
                .put("colorShortCode", parts.colorCode()).put("colorCode", parts.colorCode());
    }

    private JsonNode page(JsonNode... rows) {
        var result = json.createObjectNode().put("total", rows.length);
        result.putArray("records").addAll(List.of(rows));
        return result;
    }

    private JsonNode binding(String externalSkuId, String crmSkuId) {
        var result = json.createObjectNode().put("productSeriesId", "series");
        result.putArray("mappings").addObject().put("externalSkuId", externalSkuId).put("crmSkuId", crmSkuId);
        return result;
    }

    private static void runBindingsDue(JdbcTemplate jdbc, CrmSkuBindingWorker worker) {
        jdbc.update("update plm_crm_catalog_external_sku_binding set next_attempt_at=now()");
        worker.runPending();
    }

    private static void dispatchDue(JdbcTemplate jdbc, MoldApprovalDispatchWorker dispatch) {
        jdbc.update("update plm_mold_approval_action_outbox set next_attempt_at=now()");
        ReflectionTestUtils.invokeMethod(dispatch, "dispatchActions");
    }

    private static String actionStatus(JdbcTemplate jdbc, String action) {
        return jdbc.queryForObject("select status from plm_mold_approval_action_outbox where action_code=?",
                String.class, action);
    }

    private static void reply(HttpExchange http, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        http.getResponseHeaders().set("Content-Type", "application/json");
        http.sendResponseHeaders(200, bytes.length);
        http.getResponseBody().write(bytes);
    }

    private static void migrate(JdbcTemplate jdbc, String... migrations) throws IOException {
        for (String migration : migrations) {
            try (var stream = new ClassPathResource("db/migration/" + migration).getInputStream()) {
                jdbc.execute(new String(stream.readAllBytes(), StandardCharsets.UTF_8));
            }
        }
    }
}
