package com.yuewei.plm.module.masterdata;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yuewei.plm.common.security.CurrentUser;
import com.yuewei.plm.module.bom.entity.ProductBom;
import com.yuewei.plm.module.bom.repository.ProductBomRepository;
import com.yuewei.plm.module.bom.service.BomStructureService;
import com.yuewei.plm.module.operationlog.service.OperationLogCreateCommand;
import com.yuewei.plm.module.operationlog.service.OperationLogService;
import com.yuewei.plm.module.pilot.PilotAccessService;
import com.yuewei.plm.repository.entity.Product;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.BeanPropertyRowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.transaction.support.TransactionTemplate;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@EnabledIfEnvironmentVariable(named="PLM_BOM_CATALOG_TEST_URL",matches="jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/plm_bom_catalog_it")
class MesBomRefreshPostgresTest {
    private static final CurrentUser ENGINEER = new CurrentUser(1L,"engineer","Engineer",true);
    private final ObjectMapper json=new ObjectMapper();
    @TempDir Path temporary;
    JdbcTemplate admin,jdbc;
    String schema;
    TransactionTemplate transaction;
    MesBomRefreshService refresh;
    MasterDataImportService imports;
    PilotAccessService access;
    OperationLogService audit;
    ObjectNode source;
    Path capture,exporter;

    @BeforeEach void setup() throws Exception {
        String url=System.getenv("PLM_BOM_CATALOG_TEST_URL"),password=System.getenv("PLM_BOM_CATALOG_TEST_PASSWORD");
        admin=new JdbcTemplate(new DriverManagerDataSource(url,"postgres",password));
        schema="mes_bom_"+UUID.randomUUID().toString().replace("-","");
        admin.execute("create schema "+schema);
        var ds=new DriverManagerDataSource(url+"?currentSchema="+schema,"postgres",password);
        jdbc=new JdbcTemplate(ds);
        transaction=new TransactionTemplate(new DataSourceTransactionManager(ds));
        migrate("V20260710_1000__m4_bom_process_attachment.sql");
        jdbc.execute("""
            alter table plm_product_bom add column quantity numeric(18,6) not null default 1,
                add column output_inventory_code text,add column output_inventory_name text,
                add column conversion_rate numeric,add column is_active integer;
            alter table plm_process add column operation_master_process_id bigint, add column lock_status text;
            alter table plm_process add check(process_type in ('routing','operation','change','quality_gate','sample_process','operation_master','route_template','route_template_operation'));
            create table sys_user(user_id bigint primary key);
            create table plm_product(product_id bigint primary key,product_name text,deleted_flag int default 0);
            create table plm_phone_model_member(id bigint primary key);
            create table plm_phone_brand(id bigint primary key);
            create table plm_partner_record(record_id bigint primary key);
            create table plm_partner_spec(spec_id bigint primary key);
            create table plm_code_item(code_item_id bigint primary key,code_type text,code_value text,status text,deleted_flag int default 0);
            create table plm_inventory(inventory_id bigserial primary key,inventory_code text unique,inventory_name text,inventory_type text,
                stock_uom text,status text,created_by text,updated_by text,deleted_flag int default 0,lifecycle_status text default 'active');
            create table plm_operation_log(action text,business_type text,business_id text,result text,detail_json text,deleted_flag int default 0,log_id bigserial);
            """);
        migrate("V20260713_1140__m4_bom_legacy_compatibility.sql","V20260718_1100__bom_workbench_route_cost_import.sql",
            "V20260720_1001__bom_route_formal_selection.sql","V20260721_1000__bom_item_supplier_price_snapshot.sql",
            "V20260730_1100__bom_color_variant_group.sql","V20261016_1700__crm_mes_master_data_alignment.sql",
            "V20261016_1720__engineering_bom_incomplete_drafts.sql",
            "V20261209_1000__bom_exact_source_revision.sql","V20261209_1030__product_bom_template_configuration.sql",
            "V20261209_1730__sku_bom_revision.sql");
        jdbc.execute("""
            alter table plm_master_data_source add column partner_spec_id bigint;
            alter table plm_product_bom_route_color add column code_item_id bigint,add column color_code varchar(64);
            insert into sys_user values(1);
            insert into plm_product(product_id,product_name) values(7,'产品甲'),(8,'产品乙');
            insert into plm_code_item values(11,'color','01','enabled',0);
            insert into plm_inventory(inventory_id,inventory_code,inventory_name,stock_uom) values(20,'MAT-A','本地物料名','g');
            insert into plm_process(process_id,product_id,process_code,process_name,process_type,parent_process_id)
               values(100,7,'ROUTE-A-LOCAL','包装路线','routing',null),(200,7,'NODE-A-LOCAL','包装','operation',100);
            """);
        source=(ObjectNode)json.readTree("""
            {"formatVersion":1,"complete":true,"organizationId":"org","capturedAt":"2026-12-07T00:00:00Z",
             "crm":{"series":[{"id":"p","organizationId":"org","seriesCode":"NHA4030"}],
                    "brands":[{"id":"brand","organizationId":"org"}],
                    "phones":[{"id":"m","organizationId":"org","phoneBrandId":"brand"}],
                    "colors":[],"skus":[{"id":"s","organizationId":"org","productSeriesId":"p","phoneModelId":"m",
                      "itemCode":"NHA4030005201","colorShortCode":"01","colorNameZh":"黑色"}]},
             "shop":{"listedSkuIds":["s"]},
             "mes":{"products":[{"id":"product","product_code":"NHA4030"}],"item_codes":[],"item_colors":[],
               "boms":[{"id":"b","bom_code":"BOM-A","parent_code":"NHA4030","parent_name":"甲","version":"V1",
                         "is_active":true,"output_qty":"1","currency":"CNY"}],
               "bom_bindings":[{"id":"bb","bom_code":"BOM-A","product_code":"NHA4030","status":"enabled","priority":100,
                    "condition_json":{"workbook_scope":{"route_codes":["ROUTE-A"],"article_codes":["NHA4030005201"]}}}],
               "bom_items":[{"id":"i","bom_code":"BOM-A","component_row_id":"row-a","line_no":1,"child_code":"MAT-A","child_code_normalized":"MAT-A",
                    "child_name":"MES 物料名称","quantity":"0.12345678","unit":"g","unit_price":"2.25",
                    "route_targets":{"ROUTE-A":{"node_code":"NODE-A","process_code":"PACK","article_codes":["NHA4030005201"]}}}],
               "routes":[{"id":"r","route_code":"ROUTE-A","route_name":"包装路线","product_code":"NHA4030"}],
               "route_bindings":[{"id":"rb","route_code":"ROUTE-A","product_code":"NHA4030","status":"enabled","condition_json":null}],
               "nodes":[{"id":"n","node_code":"NODE-A","route_code":"ROUTE-A","operation_code":"PACK"}],
               "edges":[],"operations":[{"id":"o","operation_code":"PACK"}],
               "materials":[{"id":"material","material_code":"MAT-A","unit":"g","material_name":"MES 物料名称"}],
               "effective_units":{"MAT-A":"g"},"unit_projections":[]}}
            """);
        var baseline=Files.createDirectory(temporary.resolve("baseline"));
        byte[] sourceBytes=json.writeValueAsBytes(source);
        Files.write(baseline.resolve("source.json"),sourceBytes);
        String hash=MasterDataSnapshotStore.sha256(sourceBytes);
        Files.writeString(baseline.resolve("manifest.json"),json.createObjectNode().put("formatVersion",1)
            .put("complete",true).put("sourceFile","source.json").put("sha256",hash).put("organizationId","org").put("listedSkuCount",1).toString());
        jdbc.update("""
            insert into plm_master_data_import(import_id,actor_id,snapshot_name,source_hash,original_hash,preview,status,committed_at)
                values (?,1,'baseline',?,repeat('0',64),'{}','committed','2026-12-07'),
                       (?,1,'other-product',repeat('a',64),repeat('0',64),'{}','committed','2026-12-08')
            """,UUID.randomUUID(),hash,UUID.randomUUID());
        installSource("mes_product","product",7,"NHA4030",source.path("mes").path("products").get(0),hash);
        installSource("process_flows","process",100,"ROUTE-A",source.path("mes").path("routes").get(0),hash);
        installSource("process_flow_steps","process",200,"NODE-A",source.path("mes").path("nodes").get(0),hash);
        installSource("product_route_binding","process",100,"ROUTE-A",source.path("mes").path("route_bindings").get(0),hash);
        installSource("material_items","inventory",20,"MAT-A",source.path("mes").path("materials").get(0),hash);
        access=mock(PilotAccessService.class);
        when(access.requireEngineeringMaintenance()).thenReturn(ENGINEER);
        when(access.actor()).thenReturn(ENGINEER);
        when(access.actorId()).thenReturn(1L);
        audit=mock(OperationLogService.class);
        when(audit.logRequired(any(),eq(ENGINEER))).thenAnswer(call->{
            OperationLogCreateCommand command=call.getArgument(0);
            jdbc.update("insert into plm_operation_log values (?,?,?,'success',?,0)",command.getAction(),
                command.getBusinessType(),command.getBusinessId(),command.getDetailJson());
            return 1L;
        });
        var store=new MasterDataSnapshotStore(new MockEnvironment().withProperty("APP_MASTER_DATA_ENABLED","true")
            .withProperty("APP_MASTER_DATA_SNAPSHOT_ROOT",temporary.toString()),json);
        var proxy=new ProxyFactory(new MasterDataImportService(jdbc,json,store,access,null,null,audit));
        proxy.setProxyTargetClass(true);
        proxy.addAdvice(new TransactionInterceptor(transaction.getTransactionManager(), new AnnotationTransactionAttributeSource()));
        imports=(MasterDataImportService)proxy.getProxy();
        refresh=new MesBomRefreshService(imports,json);
        exporter=temporary.resolve("mes_fixture.py");
        capture=temporary.resolve("mes_fixture.json");
        Files.writeString(exporter,"""
            import sys
            from pathlib import Path
            assert sys.argv[1:] == ['--mes-product=NHA4030']
            print(Path(__file__).with_suffix('.json').read_text())
            """);
        ReflectionTestUtils.setField(refresh,"exporter",exporter.toString());
    }

    @AfterEach void cleanup() {
        if (schema!=null) admin.execute("drop schema "+schema+" cascade");
    }

    @Test void pullsOnlyThisProductsBomAndKeepsItsApprovedVersionAndExactTemplateSource() throws Exception {
        assertThat(pull("2026-12-09T01:00:00Z",source)).isEqualTo(new MasterDataImportService.MesBomRefreshResult(1,1,0));
        long old=baselineId();
        jdbc.update("update plm_product_bom set status='released' where product_bom_id=?",old);
        jdbc.update("""
            insert into plm_product_bom_route_formal_selection(product_id,product_bom_id,product_bom_route_id,process_id,
               selection_batch_no,confirmed_at,confirmed_by)
            select product_id,product_bom_id,product_bom_route_id,process_id,'formal',now(),'engineer'
            from plm_product_bom_route where product_bom_id=?
            """,old);
        var newer=source.deepCopy();
        ((ObjectNode)newer.path("mes").path("boms").get(0)).put("version","V2");
        ((ObjectNode)newer.path("mes").path("bom_items").get(0)).put("quantity","1.12345678");
        ((ObjectNode)newer.path("mes").path("nodes").get(0)).put("position_x",120).put("position_y",230);
        ((ObjectNode)newer.path("mes").path("routes").get(0)).put("scenario","PACKING");
        ((ObjectNode)newer.path("mes").path("route_bindings").get(0)).put("scenario","PACKING");
        assertThat(pull("2026-12-09T01:01:00Z",newer)).isEqualTo(new MasterDataImportService.MesBomRefreshResult(1,1,0));
        long latest=baselineId();
        assertThat(latest).isNotEqualTo(old);
        assertThat(pull("2026-12-09T01:02:00Z",newer)).isEqualTo(new MasterDataImportService.MesBomRefreshResult(1,0,0));
        assertThat(jdbc.queryForObject("select source_product_bom_id from plm_product_bom where product_bom_id=?",Long.class,latest)).isEqualTo(old);
        assertThat(jdbc.queryForObject("select status from plm_product_bom where product_bom_id=?",String.class,old)).isEqualTo("released");
        assertThat(jdbc.queryForObject("select product_bom_id from plm_product_bom_route_formal_selection where status='active'",Long.class)).isEqualTo(old);
        assertThat(jdbc.queryForObject("select inventory_name from plm_inventory where inventory_id=20",String.class)).isEqualTo("本地物料名");
        assertThat(jdbc.queryForObject("select count(*) from plm_master_data_import",Long.class)).isEqualTo(2);

        var boms=mock(ProductBomRepository.class);
        when(boms.selectById(any())).thenAnswer(call->bom(call.getArgument(0)));
        var structure=new BomStructureService(jdbc,json,access,boms,audit);
        long draft=transaction.execute(status->structure.copyVersion(bom(latest),"V2-D1")).getProductBomId();
        assertThat(bom(draft).getStatus()).isEqualTo("draft");
        assertThat(jdbc.queryForObject("select source_baseline_bom_id from plm_product_bom where product_bom_id=?",Long.class,draft)).isEqualTo(latest);
        assertThat(jdbc.queryForObject("select quantity from plm_product_bom_item where product_bom_id=?",BigDecimal.class,draft)).isEqualByComparingTo("1.12345678");
        assertThat(jdbc.queryForObject("select process_id from plm_bom_item_target where product_bom_id=?",Long.class,draft)).isEqualTo(200);
    }

    @Test void retiresMissingSourceAndRejectsOlderCaptureOrUnalignedProcess() throws Exception {
        pull("2026-12-09T01:00:00Z",source);
        long old=baselineId();
        var different=source.deepCopy();
        ((ObjectNode)different.path("mes").path("routes").get(0)).put("route_name","changed");
        assertThatThrownBy(()->pull("2026-12-09T01:01:00Z",different)).hasMessageContaining("对齐 MES 工艺");
        assertThat(baselineId()).isEqualTo(old);
        var empty=source.deepCopy();
        for(String field:List.of("boms","bom_bindings","bom_items"))((ArrayNode)empty.path("mes").path(field)).removeAll();
        assertThat(pull("2026-12-09T01:02:00Z",empty).retiredSources()).isEqualTo(1);
        assertThat(pull("2026-12-09T01:04:00Z",empty).retiredSources()).isZero();
        assertThatThrownBy(()->pull("2026-12-09T01:03:00Z",source)).hasMessageContaining("已有更新");
        assertThat(bom(old).getStatus()).isEqualTo("frozen");
        var preview=transaction.execute(status->imports.preview(new MasterDataImportService.PreviewRequest("baseline",List.of("NHA4030"))));
        assertThatThrownBy(()->transaction.execute(status->imports.commit(new MasterDataImportService.CommitRequest(
            (UUID)preview.get("importId"),preview.get("sourceHash").toString(),preview.get("originalHash").toString(),"alignment"),null)))
            .hasMessageContaining("已有更新");
    }

    @Test void batchReadsOnceCommitsByProductAndKeepsPinnedTemplatesAndEditedDrafts() throws Exception {
        pull("2026-12-09T01:00:00Z",source);
        long original=baselineId();
        jdbc.update("""
            insert into plm_product_bom_template(product_id,source_bom_id,template_name,enabled,revision,updated_by)
            values(7,?,'原模板',false,3,'engineer')
            """,original);
        var boms=mock(ProductBomRepository.class);
        when(boms.selectById(any())).thenAnswer(call->bom(call.getArgument(0)));
        var structure=new BomStructureService(jdbc,json,access,boms,audit);
        long draft=transaction.execute(status->structure.copyVersion(bom(original),"V1-D1")).getProductBomId();
        jdbc.update("update plm_product_bom_item set quantity=22.13123456 where product_bom_id=?",draft);

        String hash=jdbc.queryForObject("select batch_hash from plm_master_data_source where source_kind='mes_product'",String.class);
        installSource("mes_product","product",8,"SECOND",json.createObjectNode().put("id","p2").put("product_code","SECOND"),hash);
        var changed=(ObjectNode)source.path("mes").deepCopy();
        ((ObjectNode)changed.path("bom_items").get(0)).put("quantity","2.00000001");
        var failed=changed.deepCopy();
        ((ObjectNode)failed.path("products").get(0)).put("product_code","SECOND");
        var captureJson=json.createObjectNode().put("capturedAt","2026-12-09T01:04:00Z");
        var products=captureJson.putObject("products");
        products.set("NHA4030",changed);
        products.set("SECOND",failed);
        Files.writeString(capture,captureJson.toString());
        Files.writeString(exporter,"""
            import json, sys
            from pathlib import Path
            assert len(sys.argv)==2 and json.loads(sys.argv[1].split('=',1)[1])==['NHA4030','SECOND']
            assert sys.argv[1].startswith('--mes-batch=')
            with Path(__file__).with_suffix('.calls').open('a') as calls: print('batch',file=calls)
            print(Path(__file__).with_suffix('.json').read_text())
            """);
        when(access.visibleSqlClause("product","p.product_id")).thenReturn("true");

        var first=refresh.refreshAll(null);
        assertThat(first).hasSize(2);
        assertThat(first.get(0).result()).isEqualTo(new MasterDataImportService.MesBomRefreshResult(1,1,0));
        assertThat(first.get(1).productId()).isEqualTo(8);
        assertThat(first.get(1).error()).contains("涉及多个产品");
        assertThat(Files.readAllLines(temporary.resolve("mes_fixture.calls"))).containsExactly("batch");
        assertThat(refresh.refreshAll(null).get(0).result().newVersions()).isZero();
        assertThat(jdbc.queryForObject("select count(*) from plm_product_bom where product_id=8",Long.class)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from plm_product_bom_template where source_bom_id=? and not enabled and revision=3 and template_name='原模板'",Long.class,original)).isOne();
        assertThat(jdbc.queryForObject("select quantity from plm_product_bom_item where product_bom_id=?",BigDecimal.class,original)).isEqualByComparingTo("0.12345678");
        assertThat(jdbc.queryForObject("select quantity from plm_product_bom_item where product_bom_id=?",BigDecimal.class,draft)).isEqualByComparingTo("22.13123456");
        assertThat(jdbc.queryForObject("select quantity from plm_product_bom_item where product_bom_id=?",BigDecimal.class,baselineId())).isEqualByComparingTo("2.00000001");

        // Fail after the first product has inserted a version and its first route. Its sibling must still commit.
        var duplicate=(ObjectNode)changed.path("bom_bindings").get(0).deepCopy();
        ((ArrayNode)changed.path("bom_bindings")).add(duplicate.put("id","duplicate-route-binding"));
        var second=failed.deepCopy();
        ((ObjectNode)second.path("products").get(0)).put("id","p2");
        for(String collection:List.of("boms","bom_bindings","bom_items"))((ArrayNode)second.path(collection)).removeAll();
        products.set("SECOND",second);
        Files.writeString(capture,captureJson.put("capturedAt","2026-12-09T01:04:30Z").toString());
        var partial=refresh.refreshAll(null);
        assertThat(partial.get(0).error()).contains("多个绑定");
        assertThat(partial.get(1).result()).isEqualTo(new MasterDataImportService.MesBomRefreshResult(0,0,0));
        assertThat(jdbc.queryForObject("select count(*) from plm_product_bom where source_type='mes_baseline' and product_id=7",Long.class)).isEqualTo(2);
        assertThat(jdbc.queryForObject("select count(*) from plm_operation_log where action='MES_BOM_REFRESH' and business_id='8'",Long.class)).isOne();
        when(access.visibleSqlClause("product","p.product_id")).thenReturn("p.product_id=8");
        Files.writeString(exporter,"""
            import json, sys
            assert json.loads(sys.argv[1].split('=',1)[1])==['SECOND']
            print('{"capturedAt":"2026-12-09T01:05:00Z","products":{}}')
            """);
        var scoped=refresh.refreshAll(null);
        assertThat(scoped).hasSize(1);
        assertThat(scoped.get(0).productId()).isEqualTo(8);
        assertThat(scoped.get(0).error()).contains("未返回");
        when(access.visibleSqlClause("product","p.product_id")).thenReturn("false");
        assertThat(refresh.refreshAll(null)).isEmpty();
    }

    @Test void refreshPreservesNewerSharedMaterialMetadataAndChecksMesOwnership() throws Exception {
        jdbc.update("""
            update plm_master_data_source set observed_at='2026-12-09T03:00:00Z',source_data='{"material_name":"较新资料"}'
             where source_kind='material_items'
            """);
        pull("2026-12-09T02:00:00Z",source);
        assertThat(jdbc.queryForObject("select source_data->>'material_name' from plm_master_data_source where source_kind='material_items'",String.class))
            .isEqualTo("较新资料");
        long original=baselineId();
        var other=source.deepCopy();
        ((ObjectNode)other.path("mes").path("products").get(0)).put("id","different");
        assertThatThrownBy(()->pull("2026-12-09T02:01:00Z",other)).hasMessageContaining("产品归属");
        jdbc.update("update plm_product_bom set product_id=8 where product_bom_id=?",original);
        assertThatThrownBy(()->pull("2026-12-09T02:02:00Z",source)).hasMessageContaining("配方已关联其他产品");
        assertThat(baselineId()).isEqualTo(original);
    }

    @Test void movingOnlyTheDiagramKeepsTheSameBomAndOriginalNode() throws Exception {
        pull("2026-12-09T01:00:00Z",source);
        long initial=baselineId();
        var moved=source.deepCopy();
        ((ObjectNode)moved.path("mes").path("nodes").get(0)).put("position_x",250).put("updated_at","2026-12-09T01:01:00Z");
        assertThat(pull("2026-12-09T01:02:00Z",moved).newVersions()).isZero();
        assertThat(baselineId()).isEqualTo(initial);
        assertThat(jdbc.queryForObject("select process_id from plm_bom_item_target where product_bom_id=?",Long.class,initial)).isEqualTo(200);
        ((ObjectNode)moved.path("mes").path("nodes").get(0)).putObject("config_json").putObject("reportingRule").put("mode","none");
        assertThatThrownBy(()->pull("2026-12-09T01:03:00Z",moved)).hasMessageContaining("对齐 MES 工艺");
    }

    @Test void batchStagesExactGraphsAndScopedRecipesAndKeepsInstalledSourcesAndLatestObservation() throws Exception {
        pull("2026-12-09T01:00:00Z",source);
        long original=baselineId();
        var mes=(ObjectNode)source.path("mes").deepCopy();
        ((ObjectNode)mes.path("bom_items").get(0)).put("quantity","1.00000001");
        mes.withArray("operations").addObject().put("id","o2").put("operation_code","INJ")
            .put("operation_name","注塑").put("version","V2");
        mes.withArray("routes").addObject().put("id","r2").put("route_code","ROUTE-B").put("product_code","NHA4030")
            .put("route_name","新注塑路线").put("version","V1");
        for (int i=1;i<=2;i++) mes.withArray("nodes").addObject().put("id","n-b"+i).put("node_code","B"+i)
            .put("route_code","ROUTE-B").put("operation_code","INJ").put("step_no",i).put("step_name","注塑"+i).putObject("config_json").put("reporting","none");
        mes.withArray("edges").addObject().put("id","e-b").put("route_code","ROUTE-B").put("from_node_code","B1")
            .put("to_node_code","B2").put("relation_type","finish_to_start").put("edge_no",1);
        var routeBinding=mes.withArray("route_bindings").addObject().put("id","rb-b").put("route_code","ROUTE-B")
            .put("product_code","NHA4030").put("status","enabled");
        routeBinding.putObject("condition_json").putArray("color_names").add("黑色");
        var other=(ObjectNode)mes.path("boms").get(0).deepCopy();
        mes.withArray("boms").add(other.put("id","b2").put("bom_code","BOM-B"));
        var binding=(ObjectNode)mes.path("bom_bindings").get(0).deepCopy();
        ((ArrayNode)binding.at("/condition_json/workbook_scope/route_codes")).removeAll().add("ROUTE-B");
        mes.withArray("bom_bindings").add(binding.put("id","b-bb").put("bom_code","BOM-B"));
        var item=(ObjectNode)mes.path("bom_items").get(0).deepCopy();
        item.putObject("route_targets").putObject("ROUTE-B").put("node_code","B2").put("process_code","INJ");
        mes.withArray("bom_items").add(item.put("id","i-b").put("bom_code","BOM-B"));
        when(access.visibleSqlClause("product","p.product_id")).thenReturn("true");
        Files.writeString(exporter,"""
            from pathlib import Path
            import json,sys
            assert json.loads(sys.argv[1].split('=',1)[1])==['NHA4030']
            print(Path(__file__).with_suffix('.json').read_text())
            """);
        var first=batchCapture("2026-12-09T01:01:00Z",mes);
        assertThat(first.newCandidateBoms()).isEqualTo(2);
        assertThat(first.newCandidateRoutes()).isOne();
        assertThat(baselineId()).isEqualTo(original);
        assertThat(jdbc.queryForObject("select count(*) from plm_master_data_source where source_kind='process_flows'",Long.class)).isOne();
        long firstB=jdbc.queryForObject("select object_id from plm_master_data_source where source_kind='bom_candidate_revision' and source_code='BOM-B'",Long.class);
        assertThat(bom(firstB).getBomScope()).isEqualTo("candidate");
        assertThat(bom(firstB).getSourceType()).isEqualTo("mes_candidate");
        assertThat(jdbc.queryForObject("select count(*) from plm_process_edge",Long.class)).isOne();
        assertThat(jdbc.queryForObject("select count(*) from plm_bom_item_target t join plm_process n on n.process_id=t.process_id where t.product_bom_id=? and n.process_name='注塑2'",Long.class,firstB)).isOne();
        assertThat(jdbc.queryForObject("select count(*) from plm_product_bom_route_formal_selection",Long.class)).isZero();
        var requests=List.<java.util.Map<String,Object>>of(java.util.Map.of("sourceId","s","seriesCode","NHA4030","itemCode","NHA4030005201","colorNameZh","黑色"));
        var visible=BomCatalogRecipes.find(jdbc,json,requests,"true").get("s");
        assertThat(BomCatalogRecipes.applicable(visible,false)).extracting(row->row.get("bomId")).containsExactly(original);
        assertThat(BomCatalogRecipes.applicable(visible,true)).filteredOn(row->"pending".equals(row.get("engineeringState"))).hasSize(3);
        var changed=mes.deepCopy();
        ((ObjectNode)changed.path("bom_items").get(1)).put("quantity","3.00000002");
        assertThat(batchCapture("2026-12-09T01:02:00Z",changed).newCandidateBoms()).isOne();
        assertThatThrownBy(()->com.yuewei.plm.module.bom.service.BomConfirmationState.requireCurrentCandidate(jdbc,firstB)).hasMessageContaining("替代");
        var repeated=batchCapture("2026-12-09T01:03:00Z",mes);
        assertThat(repeated.newCandidateBoms()).isZero();
        assertThat(repeated.newCandidateRoutes()).isZero();
        com.yuewei.plm.module.bom.service.BomConfirmationState.requireCurrentCandidate(jdbc,firstB);
        var withoutBinding=mes.deepCopy();
        ((ArrayNode)withoutBinding.path("bom_bindings")).remove(1);
        var incomplete=batchCapture("2026-12-09T01:04:00Z",withoutBinding);
        assertThat(incomplete.missingRoutes()).containsExactly("BOM-B");
        assertThat(incomplete.candidateBoms()).isOne();
        assertThat(incomplete.retiredSources()).isZero();
        assertThatThrownBy(()->com.yuewei.plm.module.bom.service.BomConfirmationState.requireCurrentCandidate(jdbc,firstB)).hasMessageContaining("替代");
        assertThat(jdbc.queryForObject("select quantity from plm_product_bom_item where product_bom_id=?",BigDecimal.class,original)).isEqualByComparingTo("0.12345678");
    }
    private MasterDataImportService.MesBomRefreshResult batchCapture(String time,ObjectNode mes) throws Exception {
        var value=json.createObjectNode().put("capturedAt",time);
        value.putObject("products").set("NHA4030",mes);
        Files.writeString(capture,value.toString());
        var row=refresh.refreshAll(null).get(0);
        assertThat(row.error()).isNull();
        return row.result();
    }

    private void migrate(String... files) {
        for(String file:files)new ResourceDatabasePopulator(new ClassPathResource("db/migration/"+file)).execute(jdbc.getDataSource());
    }
    private MasterDataImportService.MesBomRefreshResult pull(String time, ObjectNode root) throws Exception {
        var value=json.createObjectNode().put("capturedAt",time);
        value.set("mes",root.path("mes"));
        Files.writeString(capture,value.toString());
        return transaction.execute(status->refresh.refresh(7,null));
    }
    private long baselineId() {
        return jdbc.queryForObject("select object_id from plm_master_data_source where source_kind='bom_main'",Long.class);
    }
    private ProductBom bom(long id) {
        return jdbc.queryForObject("select * from plm_product_bom where product_bom_id=?",new BeanPropertyRowMapper<>(ProductBom.class),id);
    }
    private void installSource(String kind,String type,long id,String code,JsonNode row,String batch) throws Exception {
        String hash=MasterDataSnapshotStore.sha256(json.writeValueAsBytes(List.of(row)));
        jdbc.update("""
            insert into plm_master_data_source(source_system,organization_id,source_kind,source_id,object_type,object_id,
                source_code,source_status,source_hash,source_data,observed_at,batch_hash)
            values('mes','org',?,?,?,?,?,?,?,?::jsonb,?,?)
            """,kind,row.get("id").asText(),type,id,code,row.path("status").asText(null),hash,row.toString(),
            OffsetDateTime.parse("2026-12-07T00:00:00Z"),batch);
    }
}
