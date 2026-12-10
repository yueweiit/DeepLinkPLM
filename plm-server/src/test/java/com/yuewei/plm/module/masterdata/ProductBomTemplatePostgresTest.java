package com.yuewei.plm.module.masterdata;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuewei.plm.common.security.CurrentUser;
import com.yuewei.plm.common.security.CurrentUserContext;
import com.yuewei.plm.module.bom.dto.BomRouteColorDTO;
import com.yuewei.plm.module.bom.dto.BomRouteSaveDTO;
import com.yuewei.plm.module.bom.dto.ProductBomItemDTO;
import com.yuewei.plm.module.bom.entity.ProductBom;
import com.yuewei.plm.module.bom.entity.ProductProductionColorDecision;
import com.yuewei.plm.module.bom.repository.ProductBomCostSnapshotRepository;
import com.yuewei.plm.module.bom.repository.ProductBomItemRepository;
import com.yuewei.plm.module.bom.repository.ProductBomRepository;
import com.yuewei.plm.module.bom.repository.ProductBomRouteColorRepository;
import com.yuewei.plm.module.bom.repository.ProductBomRouteRepository;
import com.yuewei.plm.module.bom.service.BomStructureService;
import com.yuewei.plm.module.bom.service.ProductBomTemplateService;
import com.yuewei.plm.module.bom.service.ProductBomWorkflowService;
import com.yuewei.plm.module.bom.service.EngineeringRecipeService;
import com.yuewei.plm.module.bom.service.SkuBomService;
import com.yuewei.plm.module.code.entity.CodeItem;
import com.yuewei.plm.module.code.service.CodeItemService;
import com.yuewei.plm.module.operationlog.service.OperationLogCreateCommand;
import com.yuewei.plm.module.operationlog.service.OperationLogService;
import com.yuewei.plm.module.pilot.PilotAccessService;
import com.yuewei.plm.module.process.dto.ProcessRouteSaveDTO;
import com.yuewei.plm.module.process.vo.ProcessRouteVO;
import com.yuewei.plm.module.process.repository.ProcessRepository;
import com.yuewei.plm.module.process.service.ProcessGraphSupport;
import com.yuewei.plm.module.process.service.impl.ProcessRouteServiceImpl;
import com.yuewei.plm.repository.ProductRepository;
import com.yuewei.plm.repository.entity.Product;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.BeanPropertyRowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionTemplate;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@EnabledIfEnvironmentVariable(named="PLM_BOM_CATALOG_TEST_URL",matches="jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/plm_bom_catalog_it")
class ProductBomTemplatePostgresTest {
    private static final CurrentUser ENGINEER = new CurrentUser(1L,"engineer","Engineer",true);
    private final ObjectMapper json=new ObjectMapper();
    JdbcTemplate admin,jdbc;
    String schema;
    TransactionTemplate transaction;
    PilotAccessService access;
    OperationLogService audit;

    @BeforeEach void setup() {
        String url=System.getenv("PLM_BOM_CATALOG_TEST_URL"),password=System.getenv("PLM_BOM_CATALOG_TEST_PASSWORD");
        admin=new JdbcTemplate(new DriverManagerDataSource(url,"postgres",password));
        schema="template_bom_"+UUID.randomUUID().toString().replace("-","");
        admin.execute("create schema "+schema);
        var ds=new DriverManagerDataSource(url+"?currentSchema="+schema,"postgres",password);
        jdbc=new JdbcTemplate(ds);
        transaction=new TransactionTemplate(new DataSourceTransactionManager(ds));
        migrate("V20260710_1000__m4_bom_process_attachment.sql");
        jdbc.execute("""
            alter table plm_product_bom add column quantity numeric(18,6) not null default 1,
                add column output_inventory_code text,add column output_inventory_name text,
                add column conversion_rate numeric,add column is_active integer;
            alter table plm_process add column operation_master_process_id bigint;
            create table sys_user(user_id bigint primary key);
            create table plm_product(product_id bigint primary key,deleted_flag int default 0);
            create table plm_phone_model_member(id bigint primary key);
            create table plm_phone_brand(id bigint primary key);
            create table plm_partner_record(record_id bigint primary key);
            create table plm_partner_spec(spec_id bigint primary key);
            create table plm_code_item(code_item_id bigint primary key,code_type text,code_value text,status text,deleted_flag int default 0);
            create table plm_inventory(inventory_id bigserial primary key,inventory_code text unique,inventory_name text,inventory_type text,
                stock_uom text,status text,created_by text,updated_by text,deleted_flag int default 0,lifecycle_status text default 'active');
            create table plm_operation_log(action text,business_type text,business_id text,result text,detail_json text,deleted_flag int default 0);
            """);
        migrate("V20260713_1140__m4_bom_legacy_compatibility.sql","V20260718_1100__bom_workbench_route_cost_import.sql",
            "V20260720_1001__bom_route_formal_selection.sql","V20260721_1000__bom_item_supplier_price_snapshot.sql",
            "V20260730_1100__bom_color_variant_group.sql","V20261016_1700__crm_mes_master_data_alignment.sql",
            "V20261016_1720__engineering_bom_incomplete_drafts.sql",
            "V20260719_1000__bom_production_confirmation.sql",
            "V20261209_1030__product_bom_template_configuration.sql","V20261209_1430__product_default_bom.sql","V20261209_1530__engineering_templates.sql");
        jdbc.execute("""
            alter table plm_product_bom_route_color add column code_item_id bigint,add column color_code varchar(64);
            insert into sys_user values(1);
            insert into plm_product(product_id) values(7),(8);
            insert into plm_code_item values(11,'color','01','enabled',0);
            insert into plm_inventory(inventory_id,inventory_code,inventory_name,stock_uom) values(20,'MAT-A','本地物料名','g');
            insert into plm_process(process_id,product_id,process_code,process_name,process_type,parent_process_id)
               values(100,7,'ROUTE-A-LOCAL','包装路线','routing',null),(200,7,'NODE-A-LOCAL','包装','operation',100);
            """);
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
    }

    @AfterEach void cleanup() {
        if (schema!=null) admin.execute("drop schema "+schema+" cascade");
    }

    @Test void listsOneDefaultPerProductAndCopiesOnlyEligibleMaterialsInTheirOriginalUnits() {
        long initial=createSingleColorTemplate();
        jdbc.execute("""
            alter table plm_product add column product_type text,add column product_name text,add column product_code text;
            update plm_product set product_type='product_line',product_name='产品'||product_id,product_code='P'||product_id;
            insert into plm_product(product_id,product_type) values(9,'product_line'),(10,'model_variant');
            update plm_bom_item_target set article_codes=null;
            insert into plm_product_bom(product_bom_id,product_id,bom_code,bom_name,bom_type,version_no,status,bom_scope,source_type,quantity)
              values(62,7,'BOM-ALT','另一配方','mbom','V1','released','formal','erp',2);
            insert into plm_process(process_id,product_id,process_code,process_name,process_type,parent_process_id,node_code)
              values(101,7,'R-UV','UV路线','routing',null,null),(202,7,'UV-N','UV打印','operation',101,'UV-N');
            insert into plm_product_bom_route(product_bom_route_id,product_bom_id,product_id,process_id,route_code,route_name,shared_bom_group_code,route_variant_no)
              values(92,62,7,100,'ROUTE-A','包装路线','ALT','BASE'),(93,60,7,101,'R-UV','UV路线','UV','BASE');
            insert into plm_product_bom_route_color(product_bom_id,product_bom_route_id,code_item_id,color_code,color_name)
              values(60,93,11,'01','标准黑');
            insert into plm_product_bom_item(product_bom_item_id,product_bom_id,product_bom_route_id,product_id,inventory_id,line_no,item_code,item_name,quantity,unit,uom_code)
              values(83,60,93,7,20,2,'MAT-A','UV原料',0.02000001,'g','g');
            insert into plm_bom_item_target(product_bom_item_id,product_bom_id,product_bom_route_id,route_process_id,process_id)
              values(83,60,93,101,202);
            insert into plm_master_data_source(source_system,organization_id,source_kind,source_id,object_type,object_id,
                source_status,source_hash,source_data,observed_at,batch_hash)
              values('mes','org','product_route_binding','87','process',100,'enabled',repeat('d',64),'{"is_default":true}',now(),repeat('b',64));
            insert into plm_product_bom_route_color(product_bom_id,product_bom_route_id,code_item_id,color_code,color_name)
              values(62,92,11,'01','标准黑');
            insert into plm_product_bom_item(product_bom_id,product_bom_route_id,product_id,inventory_id,line_no,item_code,item_name,quantity,unit,uom_code)
              values(62,92,7,20,1,'MAT-A','原料',2.34000001,'旧单位','g');
            """);
        when(access.visibleSqlClause("product","p.product_id")).thenReturn("p.product_id in (7,8)");
        var templates = new ProductBomTemplateService(jdbc,null,null,null,null,null,access,json);
        assertThat(templates.directory()).containsExactly(new ProductBomTemplateService.ProductTemplate(7,"产品7","P7",initial),
            new ProductBomTemplateService.ProductTemplate(8,"产品8","P8",null));
        var material=templates.preview(7,initial,100).items().get(0);
        assertThat(material.code()).isEqualTo("MAT-A");
        assertThat(material.quantity()).isEqualTo("0.12345678");
        assertThat(material.unit()).isEqualTo("g");
        assertThat(templates.preview(7,initial,100).items()).hasSize(1);
        assertThat(templates.preview(7,initial,101).items()).singleElement().satisfies(uv->{
            assertThat(uv.nodeName()).isEqualTo("UV打印");
            assertThat(uv.quantity()).isEqualTo("0.02000001");
        });
        jdbc.update("update plm_bom_item_target set article_codes='{SKU-UV}' where product_bom_route_id=93");
        assertThat(templates.options(7,false)).extracting(ProductBomTemplateService.Option::bomId).doesNotContain(initial);
        assertThat(templates.options(7,true).stream().filter(o->o.bomId()==initial).map(ProductBomTemplateService.Option::processId))
            .containsExactly(100L);
        jdbc.update("update plm_bom_item_target set article_codes=null where product_bom_route_id=93");
        var second=templates.preview(7,62,100);
        assertThat(new BigDecimal(second.outputQuantity())).isEqualByComparingTo("2");
        assertThat(second.items()).singleElement().satisfies(row -> {
            assertThat(row.quantity()).isEqualTo("2.34000001");
            assertThat(row.unit()).isEqualTo("g");
        });
        assertThatThrownBy(()->templates.preview(8,initial,100)).hasMessageContaining("该产品");
        transaction.executeWithoutResult(tx->templates.setDefault(7,62,100));
        assertThat(templates.directory().get(0).defaultBomId()).isEqualTo(62L);
        assertThat(templates.options(7,true).stream().filter(ProductBomTemplateService.Option::defaultForProduct)
            .map(ProductBomTemplateService.Option::bomId)).containsExactly(62L);
        transaction.executeWithoutResult(tx->templates.setDefault(7,initial,101));
        assertThat(templates.options(7,true).stream().filter(ProductBomTemplateService.Option::defaultForRoute)
            .map(ProductBomTemplateService.Option::bomId)).containsExactlyInAnyOrder(62L,initial);
        assertThatThrownBy(()->transaction.executeWithoutResult(tx->templates.setDefault(7,62,101))).hasMessageContaining("该产品");
        assertThat(templates.configuration(7).templates()).isEmpty();
        assertThatThrownBy(()->transaction.executeWithoutResult(tx->templates.setDefault(8,62,100))).hasMessageContaining("该产品");
        jdbc.update("delete from plm_product_bom_template_default where product_id=7 and process_id=100");
        jdbc.update("update plm_product_bom set source_product_bom_id=? where product_bom_id=62",initial);
        jdbc.update("""
            insert into plm_product_bom_route_formal_selection(product_id,product_bom_id,product_bom_route_id,process_id,
                selection_batch_no,status,confirmed_at,confirmed_by) values(7,62,92,100,'batch','active',now(),'engineer')
            """);
        assertThat(templates.directory().get(0).defaultBomId()).isEqualTo(62L);
        jdbc.update("update plm_product_bom set status='archived' where product_bom_id=62");
        assertThat(templates.directory().get(0).defaultBomId()).isEqualTo(initial);
        jdbc.execute("""
            insert into plm_product_bom_route(product_bom_route_id,product_bom_id,product_id,process_id,route_code,route_name,shared_bom_group_code,route_variant_no)
              values(94,60,7,101,'R-UV','UV路线','UV','SECOND');
            insert into plm_product_bom_route_color(product_bom_id,product_bom_route_id,code_item_id,color_code,color_name)
              values(60,94,11,'01','原黑色名称');
            insert into plm_bom_item_target(product_bom_item_id,product_bom_id,product_bom_route_id,route_process_id,process_id)
              values(83,60,94,101,202);
            """);
        assertThat(templates.options(7,true)).noneMatch(o->o.processId()==101);
        jdbc.update("update plm_product_bom_route_color set code_item_id=12,color_code='02',color_name='透明' where product_bom_route_id=94");
        assertThat(templates.options(7,true).stream().filter(o->o.processId()==101)).hasSize(1);
        assertThat(templates.preview(7,initial,101).items()).extracting(ProductBomTemplateService.Material::routeId).containsExactly(93L,94L);
        var legacy=templates.options(7,false).stream().filter(o->o.bomId()==initial).findFirst().orElseThrow();
        assertThat(legacy.routeName()).isNull();
        assertThat(legacy.processId()).isNull();
        assertThat(legacy.colors().split(" / ")).containsExactlyInAnyOrder("标准黑","透明");
        jdbc.update("update plm_inventory set lifecycle_status='inactive' where inventory_id=20");
        assertThat(templates.options(7,true)).isEmpty();
    }

    @Test void usesAProductTemplateForANewModelAndSavesExactQuantityAgainstTheNewRoute() throws Exception {
        long original = createSingleColorTemplate();
        jdbc.execute("""
            alter table plm_product add column product_type text;
            update plm_product set product_type=case when product_id=7 then 'product_line' else 'model_variant' end;
            alter table plm_process alter column process_param_json type jsonb using process_param_json::jsonb;
            update plm_process set process_param_json='{"sourceRouteCode":"ROUTE-A"}' where process_id=100;
            update plm_process set node_code='NODE-A',sequence_no=10,
                process_param_json='{"operationCode":"PACK","speed":3,"phoneModelCode":"0052"}' where process_id=200;
            insert into plm_process(process_id,product_id,process_code,process_name,process_type,parent_process_id,
                node_code,sequence_no,process_param_json)
              values(201,7,'REVIEW','复核','operation',100,'NODE-B',20,'{"operationCode":"REVIEW"}');
            insert into plm_process_edge(route_id,from_process_id,to_process_id,edge_no,relation_type,condition_json)
              values(100,200,201,1,'finish_to_start','{"ok":true}');
            """);
        migrate("V20260718_1001__process_operation_business_code.sql","V20260727_1310__process_operation_code_context.sql");
        var session = templateMappers();
        var boms = session.getMapper(ProductBomRepository.class);
        var routes = session.getMapper(ProductBomRouteRepository.class);
        var processes = session.getMapper(ProcessRepository.class);
        var productRepository = mock(ProductRepository.class);
        var model = new Product();
        model.setProductId(8L);
        model.setParentProductId(7L);
        model.setProductType("model_variant");
        model.setProductName("新型号");
        model.setModel("测试机型");
        model.setPhoneModelCode("0053");
        model.setFinishedProductCode("NHA4030005301");
        when(productRepository.selectById(8L)).thenReturn(model);
        var routeWriter = new ProcessRouteServiceImpl(productRepository,processes,boms,routes,audit,null,json);
        ReflectionTestUtils.setField(routeWriter,"sourceGraph",new MasterDataCatalogService(jdbc,json,access,null));
        ReflectionTestUtils.setField(routeWriter,"graphSupport",new ProcessGraphSupport(jdbc,json,access,audit));
        var structure = new BomStructureService(jdbc,json,access,boms,audit);
        var templates = new ProductBomTemplateService(jdbc,boms,routeWriter,null,null,structure,access,json);
        var confirmedColor = new ProductProductionColorDecision();
        confirmedColor.setCodeItemId(11L);
        confirmedColor.setColorCode("01");
        confirmedColor.setColorName("旧颜色名称");

        assertThat(templates.options(7,true)).isEmpty();
        assertThatThrownBy(() -> transaction.execute(tx -> templates.lockTemplate(7,original,null)))
            .hasMessageContaining("机型专用料");
        jdbc.update("update plm_bom_item_target set article_codes=null where product_bom_id=?",original);
        jdbc.update("update plm_product_bom_item set line_no=10 where product_bom_id=?",original);
        assertThat(templates.options(7,true)).containsExactly(new ProductBomTemplateService.Option(
            original, "产品模板", "MES-V2", "标准黑", "包装路线", null, 100L, "ROUTE-A", true, true));
        assertThat(templates.options(8,true)).isEmpty();
        jdbc.update("insert into plm_product(product_id,product_type) values (9,'model_variant'),(10,'product_line')");
        String name = "亮甲 2.0 通用用料";
        var setting = new ProductBomTemplateService.SaveTemplate(original, name, true, null);
        long template = transaction.execute(tx -> templates.save(7, null, setting));
        assertThat(templates.options(7,true)).extracting(ProductBomTemplateService.Option::templateName).containsExactly(name);
        assertThat(templates.configuration(7).templates()).containsExactly(
            new ProductBomTemplateService.ConfiguredTemplate(template, original, name, "产品模板", "MES-V2", true, 1));
        assertThat(templates.options(10,true)).isEmpty();
        assertThatThrownBy(() -> transaction.execute(tx -> templates.save(10, null, setting)))
            .hasMessageContaining("该产品可套用");
        assertThatThrownBy(() -> transaction.execute(tx -> templates.save(7, null, setting)))
            .hasMessageContaining("已经配置");
        transaction.execute(tx -> templates.save(7, template,
            new ProductBomTemplateService.SaveTemplate(original, name, false, 1)));
        assertThat(templates.options(7,true)).isEmpty();
        assertThatThrownBy(() -> transaction.execute(tx -> templates.lockTemplate(7, original,null)))
            .hasMessageContaining("已失效");
        assertThatThrownBy(() -> transaction.execute(tx -> templates.save(7, template,
            new ProductBomTemplateService.SaveTemplate(original, name, true, 1))))
            .hasMessageContaining("已更新");
        transaction.execute(tx -> templates.save(7, template,
            new ProductBomTemplateService.SaveTemplate(original, name, true, 2)));

        // Both process templates can use the same color. Their input rows must stay in their own drafts.
        jdbc.execute("""
            insert into plm_process(process_id,product_id,process_code,process_name,process_type,parent_process_id,
                node_code,sequence_no,process_param_json)
              values(101,7,'UV-ROUTE','UV打印路线','routing',null,null,null,'{"sourceRouteCode":"UV-ROUTE"}'),
                    (209,7,'UV-NODE','UV打印','operation',101,'UV-NODE',10,'{"operationCode":"UV-PRINT"}');
            insert into plm_product_bom_route(product_bom_route_id,product_bom_id,product_id,process_id,route_code,route_name,shared_bom_group_code,route_variant_no)
              values(93,60,7,101,'UV-ROUTE','UV打印路线','UV','BASE');
            insert into plm_product_bom_route_color(product_bom_id,product_bom_route_id,code_item_id,color_code,color_name)
              values(60,93,11,'01','标准黑');
            insert into plm_product_bom_item(product_bom_item_id,product_bom_id,product_bom_route_id,product_id,inventory_id,line_no,item_code,item_name,quantity,unit,uom_code)
              values(83,60,93,7,20,11,'MAT-A','UV原料',0.02000001,'g','g');
            insert into plm_bom_item_target(product_bom_item_id,product_bom_id,product_bom_route_id,route_process_id,process_id)
              values(83,60,93,101,209);
            """);
        var fingerprint = structure.fingerprint(original);
        var otherColor = new ProductProductionColorDecision();
        otherColor.setCodeItemId(12L);
        otherColor.setColorCode("02");
        long draft = transaction.execute(tx -> templates.apply(
            model, templates.lockTemplate(7,original,100L), List.of(confirmedColor,otherColor),100L));
        var header = bom(draft);
        assertThat(header.getProductId()).isEqualTo(8L);
        assertThat(header.getStatus()).isEqualTo("draft");
        assertThat(header.getOutputInventoryCode()).isEqualTo("NHA4030005301");
        var route = jdbc.queryForMap("select * from plm_product_bom_route where product_bom_id=?",draft);
        long routeId = ((Number)route.get("product_bom_route_id")).longValue();
        long processId = ((Number)route.get("process_id")).longValue();
        assertThat(processId).isNotEqualTo(100L);
        assertThat(route.get("article_codes")).isNull();
        var target = jdbc.queryForMap("select * from plm_bom_item_target where product_bom_id=?",draft);
        long nodeId = ((Number)target.get("process_id")).longValue();
        assertThat(nodeId).isNotEqualTo(200L);
        assertThat(jdbc.queryForObject("select condition_json->>'ok' from plm_process_edge where from_process_id=? and route_id=?",String.class,nodeId,processId)).isEqualTo("true");
        assertThat(jdbc.queryForObject("select process_param_json->>'phoneModelCode' from plm_process where process_id=?",String.class,nodeId)).isNull();
        assertThat(jdbc.queryForObject("select process_param_json->>'speed' from plm_process where process_id=?",String.class,nodeId)).isEqualTo("3");
        assertThat(jdbc.queryForObject("select color_name from plm_product_bom_route_color where product_bom_id=?",String.class,draft)).isEqualTo("标准黑");

        var items = session.getMapper(ProductBomItemRepository.class);
        var originalItem = items.selectById(((Number)target.get("product_bom_item_id")).longValue());
        assertThat(originalItem.getQuantity()).isEqualByComparingTo("0.12345678");
        var item = new ProductBomItemDTO();
        item.setProductBomItemId(originalItem.getProductBomItemId());
        item.setInventoryId(originalItem.getInventoryId());
        item.setItemCode(originalItem.getItemCode());
        item.setItemName(originalItem.getItemName());
        item.setQuantity(new BigDecimal("1.23456789"));
        item.setUnit(originalItem.getUnit());
        item.setLineNo(1);
        item.setNodeId(nodeId);
        var color = new CodeItem();
        color.setCodeItemId(11L);
        color.setCodeValue("01");
        color.setCodeName("标准黑");
        var codes = mock(CodeItemService.class);
        when(codes.requireEnabledColor(11L,"01")).thenReturn(color);
        var edit = new BomRouteSaveDTO();
        edit.setOriginalHash(structure.fingerprint(draft));
        edit.setProductBomRouteId(routeId);
        edit.setProcessId(processId);
        var colorSelection = new BomRouteColorDTO();
        colorSelection.setCodeItemId(11L);
        colorSelection.setCodeValue("01");
        edit.setColorItems(List.of(colorSelection));
        edit.setItems(List.of(item));
        var workflow = new ProductBomWorkflowService(boms,routes,session.getMapper(ProductBomRouteColorRepository.class),items,
            session.getMapper(ProductBomCostSnapshotRepository.class),null,null,codes,processes,null,access,
            mock(com.yuewei.plm.module.partner.SupplierProfileService.class),jdbc);
        ReflectionTestUtils.setField(workflow,"structure",structure);
        CurrentUserContext.set(new CurrentUser(1L,"engineer","Engineer",false));
        try {
            transaction.executeWithoutResult(tx -> workflow.saveRoutes(draft,List.of(edit)));
        } finally {
            CurrentUserContext.clear();
        }
        assertThat(jdbc.queryForObject("select quantity from plm_product_bom_item where product_bom_id=? and deleted_flag=0",BigDecimal.class,draft)).isEqualByComparingTo("1.23456789");
        assertThat(jdbc.queryForObject("select unit_cost_snapshot from plm_product_bom_item where product_bom_id=? and deleted_flag=0",BigDecimal.class,draft)).isEqualByComparingTo("2.25");
        assertThat(jdbc.queryForObject("select unit=uom_code from plm_product_bom_item where product_bom_id=? and deleted_flag=0",Boolean.class,draft)).isTrue();
        var anotherModel = new Product();
        anotherModel.setProductId(9L);
        anotherModel.setParentProductId(7L);
        anotherModel.setProductType("model_variant");
        anotherModel.setProductName("第二个型号");
        anotherModel.setModel("另一测试机型");
        anotherModel.setPhoneModelCode("0054");
        anotherModel.setFinishedProductCode("NHA4030005401");
        when(productRepository.selectById(9L)).thenReturn(anotherModel);
        long secondDraft = transaction.execute(tx -> templates.apply(
            anotherModel, templates.lockTemplate(7,original,101L), List.of(confirmedColor),101L));
        assertThat(bom(secondDraft).getOutputInventoryCode()).isEqualTo("NHA4030005401");
        assertThat(jdbc.queryForObject("select quantity from plm_product_bom_item where product_bom_id=? and deleted_flag=0",
            BigDecimal.class,secondDraft)).isEqualByComparingTo("0.02000001");
        assertThat(structure.fingerprint(original)).isEqualTo(fingerprint);
    }

    @Test void engineersNewColorWithoutProductionConfirmationAndCopiesItsExactRecipeToANewModel() throws Exception {
        var source=createSingleColorTemplate();
        migrate("V20261012_1320__bom_amount_unknown.sql");
        jdbc.execute("""
            alter table plm_product add column product_type text,add column product_name text,add column product_code text;
            update plm_product set product_type='product_line',product_code='NBA',product_name='亮甲 2.0' where product_id=7;
            update plm_product set product_type='model_variant' where product_id=8;
            alter table plm_process alter column process_param_json type jsonb using process_param_json::jsonb;
            update plm_process set node_code='NODE1',sequence_no=10,process_param_json='{"operationCode":"PACK","speed":3}' where process_id=200;
            update plm_bom_item_target set article_codes=null;
            insert into plm_code_item(code_item_id,code_type,code_value,status,code_name) values(13,'color','03','enabled','蓝色');
            """);
        migrate("V20260718_1001__process_operation_business_code.sql","V20260727_1310__process_operation_code_context.sql");
        var session=templateMappers();
        var boms=session.getMapper(ProductBomRepository.class);
        var routes=session.getMapper(ProductBomRouteRepository.class);
        var colors=session.getMapper(ProductBomRouteColorRepository.class);
        var items=session.getMapper(ProductBomItemRepository.class);
        var costs=session.getMapper(ProductBomCostSnapshotRepository.class);
        var processes=session.getMapper(ProcessRepository.class);
        var products=mock(ProductRepository.class);
        var parent=new Product();parent.setProductId(7L);parent.setProductName("亮甲 2.0");parent.setProductType("product_line");
        var model=new Product();model.setProductId(8L);model.setProductName("新型号");model.setProductType("model_variant");model.setParentProductId(7L);
        when(products.selectById(7L)).thenReturn(parent);when(products.selectById(8L)).thenReturn(model);
        var routeWriter=new ProcessRouteServiceImpl(products,processes,boms,routes,audit,null,json);
        var graph=new ProcessGraphSupport(jdbc,json,access,audit);
        ReflectionTestUtils.setField(routeWriter,"sourceGraph",new MasterDataCatalogService(jdbc,json,access,null));
        ReflectionTestUtils.setField(routeWriter,"graphSupport",graph);
        var structure=new BomStructureService(jdbc,json,access,boms,audit);
        var catalog=new ProductBomTemplateService(jdbc,boms,routeWriter,null,null,structure,access,json);
        var code=new CodeItem();code.setCodeItemId(13L);code.setCodeValue("03");code.setCodeName("蓝色");
        var codes=mock(CodeItemService.class);when(codes.requireEnabledColor(13L,"03")).thenReturn(code);
        var suppliers=mock(com.yuewei.plm.module.partner.SupplierProfileService.class);
        var workflow=new ProductBomWorkflowService(boms,routes,colors,items,costs,null,null,codes,processes,null,access,suppliers,jdbc);
        ReflectionTestUtils.setField(workflow,"structure",structure);
        var headers=new com.yuewei.plm.module.bom.service.impl.ProductBomServiceImpl(products,boms,items,routes,colors,costs,
            mock(com.yuewei.plm.module.bom.repository.ProductBomRouteFormalSelectionRepository.class),processes,audit,null,access,jdbc,suppliers);
        var recipes=new EngineeringRecipeService(jdbc,catalog,headers,workflow,boms,structure,access);
        var item=new ProductBomItemDTO();item.setInventoryId(20L);item.setItemCode("MAT-A");item.setItemName("原料");item.setLineNo(1);
        item.setNodeId(200L);item.setQuantity(new BigDecimal("0.02345678"));item.setUnit("g");
        var request=new EngineeringRecipeService.Save(UUID.randomUUID(),"亮甲蓝",100,13,source,null,new BigDecimal("2.5"),List.of(item),null);
        var original=structure.fingerprint(source);
        CurrentUserContext.set(ENGINEER);
        try {
            var draft=transaction.execute(tx->recipes.save(7,null,request,null));
            assertThat(transaction.execute(tx->recipes.save(7,null,request,null)).bomId()).isEqualTo(draft.bomId());
            var duplicate=new EngineeringRecipeService.Save(UUID.randomUUID(),"重复",100,13,source,null,BigDecimal.ONE,List.of(item),null);
            assertThatThrownBy(()->transaction.execute(tx->recipes.save(7,null,duplicate,null))).hasMessageContaining("已有草稿");
            assertThat(catalog.options(7,true)).noneMatch(s->s.bomId()==draft.bomId());
            assertThatThrownBy(()->transaction.executeWithoutResult(tx->headers.deleteVersion(draft.bomId(),null))).isInstanceOf(Exception.class);
            var ordinaryCopies=new com.yuewei.plm.module.bom.service.BomInheritanceService(products,boms,routes,colors,items,costs,processes);
            assertThatThrownBy(()->transaction.execute(tx->ordinaryCopies.copyVersion(draft.bomId(),"V2",List.of()))).hasMessageContaining("BOM 模板");
            assertThatThrownBy(()->transaction.execute(tx->workflow.freeze(draft.bomId()))).hasMessageContaining("BOM 模板");
            assertThatThrownBy(()->transaction.execute(tx->workflow.publish(draft.bomId()))).hasMessageContaining("BOM 模板");
            transaction.executeWithoutResult(tx->recipes.confirm(7,draft.bomId(),new EngineeringRecipeService.Confirm(1)));
            assertThat(catalog.options(7,true)).anyMatch(s->s.bomId()==draft.bomId() && s.engineering() && !s.defaultForRoute());
            assertThat(catalog.preview(7,draft.bomId(),100).items().get(0).quantity()).isEqualTo("0.02345678");
            long child=transaction.execute(tx->catalog.apply(model,catalog.lockTemplate(7,draft.bomId(),100L),List.of(),100L));
            assertThat(bom(child).getBomType()).isEqualTo("EBOM");
            assertThat(bom(child).getQuantity()).isEqualByComparingTo("2.5");
            assertThat(jdbc.queryForObject("select color_code from plm_product_bom_route_color where product_bom_id=? and deleted_flag=0",String.class,child)).isEqualTo("03");
            assertThat(jdbc.queryForObject("select count(*) from plm_product_production_color_decision where code_item_id=13",Integer.class)).isZero();
            assertThat(jdbc.queryForObject("select count(*) from plm_product_bom_route_formal_selection",Integer.class)).isZero();
            assertThat(structure.fingerprint(source)).isEqualTo(original);
            verify(access).requirePermission("bom:publish");
            assertThatThrownBy(()->transaction.execute(tx->recipes.save(7,null,duplicate,null))).hasMessageContaining("已有配方");
            var revision=new EngineeringRecipeService.Save(UUID.randomUUID(),"蓝色二版",100,13,draft.bomId(),draft.bomId(),BigDecimal.ONE,List.of(item),null);
            var next=transaction.execute(tx->recipes.save(7,null,revision,null));
            assertThat(next.bomId()).isNotEqualTo(draft.bomId());
        } finally { CurrentUserContext.clear(); }
    }

    @Test void createsIndependentV1RoutesAndPublishesOnlyAnExplicitlyConfirmedGenericSnapshot() throws Exception {
        jdbc.execute("""
            alter table plm_product add column product_type text,add column product_code text,add column product_name text;
            update plm_product set product_type='product_line',product_name='新品',product_code='P7';
            alter table plm_process alter column process_param_json type jsonb using process_param_json::jsonb
            """);
        migrate("V20260718_1001__process_operation_business_code.sql","V20260727_1310__process_operation_code_context.sql");
        var session=templateMappers();
        var products=mock(ProductRepository.class);
        var product=new Product();product.setProductId(7L);product.setProductName("透甲 2.0");product.setProductType("product_line");
        when(products.selectById(7L)).thenReturn(product);
        var writer=new ProcessRouteServiceImpl(products,session.getMapper(ProcessRepository.class),session.getMapper(ProductBomRepository.class),
            session.getMapper(ProductBomRouteRepository.class),audit,null,json);
        var graph=new ProcessGraphSupport(jdbc,json,access,audit);
        ReflectionTestUtils.setField(writer,"sourceGraph",new MasterDataCatalogService(jdbc,json,access,null));
        ReflectionTestUtils.setField(writer,"graphSupport",graph);
        var library=new com.yuewei.plm.module.process.service.EngineeringRouteLibrary(jdbc,writer,access,graph,json);
        var dto=new com.yuewei.plm.module.process.dto.ProcessRouteSaveDTO();
        dto.setProcessName("无 UV");dto.setVersionNo("V1");
        var pack=new com.yuewei.plm.module.process.dto.ProcessOperationDTO();
        pack.setNodeCode("P");pack.setOperationCode("PACK");pack.setProcessName("包装");pack.setSequenceNo(20);
        pack.setProcessParamJson("{\"speed\":4,\"phoneModelCode\":\"1144\"}");
        var inject=new com.yuewei.plm.module.process.dto.ProcessOperationDTO();
        inject.setNodeCode("I");inject.setOperationCode("INJECT");inject.setProcessName("注塑");inject.setSequenceNo(10);
        dto.setOperations(List.of(inject,pack));
        dto.setEdges(List.of(new com.yuewei.plm.module.process.dto.ProcessRouteSaveDTO.Edge("I","P",1,"finish_to_start",null,json.readTree("{\"ok\":true}"))));
        when(access.visibleSqlClause("product","p.product_id")).thenReturn("true");
        CurrentUserContext.set(ENGINEER);
        try {
            assertThat(library.products()).anyMatch(r->r.productId()==8 && r.processId()==null);
            dto.setCreationId(UUID.randomUUID());
            pack.setPositionX(new java.math.BigDecimal("250")); pack.setPositionY(new java.math.BigDecimal("75"));
            var workers = Executors.newFixedThreadPool(2);
            var start = new CyclicBarrier(2);
            String requestBody = json.writeValueAsString(dto);
            Callable<ProcessRouteVO> submit = () -> {
                CurrentUserContext.set(ENGINEER);
                try {
                    var request = json.readValue(requestBody, ProcessRouteSaveDTO.class);
                    start.await(10, TimeUnit.SECONDS);
                    return transaction.execute(tx -> writer.create(7L, request, null));
                } finally { CurrentUserContext.clear(); }
            };
            ProcessRouteVO first;
            try {
                var original = workers.submit(submit);
                var duplicate = workers.submit(submit);
                first = original.get(20, TimeUnit.SECONDS);
                assertThat(duplicate.get(20, TimeUnit.SECONDS).getProcessId()).isEqualTo(first.getProcessId());
            } finally { workers.shutdownNow(); }
            var retried = transaction.execute(tx -> writer.create(7L, dto, null));
            assertThat(retried.getProcessId()).isEqualTo(first.getProcessId());
            assertThat(retried.getOperations().get(1).getPositionX()).isEqualByComparingTo("250");
            assertThat(retried.getOperations().get(1).getPositionY()).isEqualByComparingTo("75");
            dto.setProcessName("UV");dto.setFinalSelected(true);
            assertThatThrownBy(()->transaction.execute(tx->writer.create(7L,dto,null))).hasMessageContaining("这次提交已处理");
            dto.setCreationId(UUID.randomUUID());
            var second=transaction.execute(tx->writer.create(7L,dto,null));
            assertThat(first.getProcessCode()).isNotEqualTo(second.getProcessCode());
            assertThat(first.getVersionNo()).isEqualTo(second.getVersionNo());
            assertThat(library.list()).isEmpty();
            assertThatThrownBy(()->library.publish(first.getProcessId(),"通用",first.getGraphOriginalHash())).hasMessageContaining("先工程确认");
            var entry=library.publish(second.getProcessId(),"通用 UV",second.getGraphOriginalHash());
            assertThat(library.publish(second.getProcessId(),"通用 UV",second.getGraphOriginalHash())).isEqualTo(entry);
            var copy=library.read(entry.templateId());
            assertThat(copy.getEdges()).hasSize(1);assertThat(copy.getEdges().get(0).condition().get("ok").asBoolean()).isTrue();
            assertThat(copy.getOperations().get(1).getProcessParamJson()).contains("speed").doesNotContain("1144");
            assertThat(copy.getSourceProcessId()).isNull();
            var applied=transaction.execute(tx->writer.create(7L,copy,null));
            assertThat(applied.getProcessId()).isNotEqualTo(second.getProcessId());
            assertThat(applied.getOperations()).hasSize(2);
        } finally {CurrentUserContext.clear();}
    }

    @Test void createsAndConfirmsStandardOperationTogetherAndRollsBackAConfirmationFailure() throws Exception {
        jdbc.execute("""
            alter table plm_process alter column process_param_json type jsonb using process_param_json::jsonb,
                alter column product_id drop not null
            """);
        migrate("V20260718_1000__process_operation_master_and_templates.sql",
            "V20260718_1001__process_operation_business_code.sql", "V20260727_1310__process_operation_code_context.sql");
        var service = new com.yuewei.plm.module.process.service.impl.ProcessOperationMasterServiceImpl(
            templateMappers().getMapper(ProcessRepository.class), audit, json);
        var dto = new com.yuewei.plm.module.process.dto.ProcessOperationMasterSaveDTO();
        dto.setProcessCode("QA-COLOR"); dto.setProcessName("染色"); dto.setProcessCategory("后处理"); dto.setOperationType("加工");
        dto.setConfirmOnCreate(true);
        var master = transaction.execute(tx -> service.create(dto));
        assertThat(master.getStatus()).isEqualTo("confirmed");
        assertThatThrownBy(() -> transaction.execute(tx -> service.create(dto))).hasMessageContaining("already exists");
        org.mockito.Mockito.doThrow(new IllegalStateException("confirm failed")).when(audit).logSuccess(
            org.mockito.ArgumentMatchers.argThat(c -> c != null && c.getAction().equals(
                com.yuewei.plm.module.operationlog.constant.OperationActionConstants.PROCESS_OPERATION_MASTER_CONFIRM)));
        dto.setProcessCode("QA-RETRY");
        assertThatThrownBy(() -> transaction.execute(tx -> service.create(dto))).hasMessageContaining("confirm failed");
        assertThat(jdbc.queryForObject("select count(*) from plm_process where process_code='QA-RETRY'", Long.class)).isZero();
    }

    private SqlSessionTemplate templateMappers() throws Exception {
        var configuration = new MybatisConfiguration();
        configuration.setMapUnderscoreToCamelCase(true);
        configuration.addMapper(ProcessRepository.class);
        configuration.addMapper(ProductBomRepository.class);
        configuration.addMapper(ProductBomItemRepository.class);
        configuration.addMapper(ProductBomRouteRepository.class);
        configuration.addMapper(ProductBomRouteColorRepository.class);
        configuration.addMapper(ProductBomCostSnapshotRepository.class);
        var factory = new MybatisSqlSessionFactoryBean();
        factory.setDataSource(jdbc.getDataSource());
        factory.setConfiguration(configuration);
        return new SqlSessionTemplate(factory.getObject());
    }

    private void migrate(String... files) {
        for(String file:files)new ResourceDatabasePopulator(new ClassPathResource("db/migration/"+file)).execute(jdbc.getDataSource());
    }
    private long createSingleColorTemplate() {
        jdbc.execute("""
            alter table plm_code_item add column code_name text;
            update plm_code_item set code_name='标准黑' where code_item_id=11;
            insert into plm_code_item(code_item_id,code_type,code_value,status,code_name)
                values(12,'color','02','enabled','透明');
            alter table plm_product_production_color_decision add column code_item_id bigint, add column color_code text;
            insert into plm_product_bom(product_bom_id,product_id,bom_code,bom_name,bom_type,version_no,
                status,bom_scope,source_type,quantity,frozen_flag)
                values(60,7,'BOM-A','产品模板','mbom','MES-V2','frozen','formal','mes_baseline',1,1);
            insert into plm_master_data_source(source_system,organization_id,source_kind,source_id,object_type,object_id,
                source_hash,source_data,observed_at,batch_hash)
                values('mes','org','bom_main','61','bom',60,repeat('a',64),'{}',now(),repeat('b',64));
            insert into plm_product_bom_route(product_bom_route_id,product_bom_id,product_id,process_id,route_code,route_name,
                shared_bom_group_code,route_variant_no,article_codes)
                values(90,60,7,100,'ROUTE-A','包装路线','BOM-A','MES-61','{NHA4030005201}');
            insert into plm_product_bom_route_color(product_bom_id,product_bom_route_id,code_item_id,color_code,color_name)
                values(60,90,11,'01','黑色');
            insert into plm_product_production_color_decision(product_id,code_item_id,color_code,color_name,product_bom_id,
                product_bom_route_id,decision_batch_no,confirmed_at,confirmed_by)
                values(7,11,'01','黑色',60,90,'colors',now(),'engineer'),(7,12,'02','透明',60,90,'colors',now(),'engineer');
            insert into plm_product_bom_item(product_bom_item_id,product_bom_id,product_bom_route_id,product_id,
                inventory_id,line_no,item_code,item_name,quantity,unit,uom_code,unit_cost_snapshot,component_row_id)
                values(80,60,90,7,20,10,'MAT-A','原料',0.12345678,'g','g',2.25,'original-row');
            insert into plm_bom_item_target(product_bom_item_id,product_bom_id,product_bom_route_id,route_process_id,
                process_id,article_codes) values(80,60,90,100,200,'{NHA4030005201}');
            """);
        return 60L;
    }

    @Test void knightBlackHasOneDraftAndOneConfirmedSkuAcross333Articles() throws Exception {
        createSingleColorTemplate();
        migrate("V20261209_1000__bom_exact_source_revision.sql","V20261209_1730__sku_bom_revision.sql",
            "V20261012_1320__bom_amount_unknown.sql");
        jdbc.execute("""
            alter table plm_product add column parent_product_id bigint,add column product_type text,add column product_name text,
              add column production_status text,add column status text,add column sales_status text,add column development_mode text,add column lock_status text;
            alter table plm_phone_model_member add column code_item_id bigint;
            alter table plm_process alter column process_param_json type jsonb using process_param_json::jsonb;
            alter table plm_operation_log add column log_id bigserial;
            alter table plm_inventory add column purchase_uom text,add column sales_uom text;
            update plm_product set product_name='骑士',product_type='product_line',status='archived',sales_status='on_sale' where product_id=7;
            insert into plm_product(product_id,parent_product_id,product_type,product_name)
              select 1000+n,7,'model_variant','Redmi Note 17 Pro Max' from generate_series(1,333) n;
            insert into plm_master_data_import(import_id,actor_id,snapshot_name,source_hash,original_hash,preview,status,committed_at)
              values(gen_random_uuid(),1,'catalog',repeat('b',64),repeat('a',64),'{}','committed',now());
            insert into plm_master_data_source(source_system,organization_id,source_kind,source_id,object_type,object_id,source_code,
               source_status,source_hash,source_data,observed_at,batch_hash) values
              ('mes','org','product_route_binding','binding','process',100,'ROUTE-A','enabled',repeat('a',64),
               '{"product_code":"SER","route_code":"ROUTE-A","condition_json":null}',now(),repeat('b',64));
            insert into plm_master_data_source(source_system,organization_id,source_kind,source_id,object_type,object_id,
                source_hash,source_data,observed_at,batch_hash)
              select 'mes','org',kind,alias,typ,ident,repeat('a',64),'{}',now(),repeat('b',64)
              from (values ('material_items','inventory',20),('process_flow_steps','process',200)) x(kind,typ,ident)
              cross join (values('a'),('b')) y(alias);
            update plm_master_data_source set source_code='original' where source_kind='bom_main';
            insert into plm_master_data_source(source_system,organization_id,source_kind,source_id,object_type,object_id,source_code,
                source_hash,source_data,observed_at,batch_hash)
              select 'crm','org','product_sku','sku-'||n,'product',1000+n,case n when 1 then 'NFA4020129602' else 'sibling-'||n end,
                repeat('a',64),jsonb_build_object('seriesCode','SER','modelName','Redmi Note 17 Pro Max','colorNameZh',
                case n when 1 then '黑色' else '红色' end,'productSeriesId','catalog-knight','_plmLineId',7),now(),repeat('b',64)
                from generate_series(1,333) n;
            update plm_product_bom set output_inventory_code='SER',output_inventory_name='骑士' where product_bom_id=60;
            update plm_product_bom_route set article_codes=(select array_agg(source_code) from plm_master_data_source where source_kind='product_sku') where product_bom_route_id=90;
            update plm_product_bom_item set item_name='副牌 PC 透明',quantity=18.5 where product_bom_item_id=80;
            update plm_bom_item_target set article_codes=null;
            insert into plm_product_bom_item(product_bom_item_id,product_bom_id,product_bom_route_id,product_id,inventory_id,line_no,item_code,item_name,quantity,unit,uom_code)
              select 200+n,60,90,7,20,10+n,'MAT-'||n,'物料'||n,n+0.12345678,'g','g' from generate_series(1,17) n;
            insert into plm_bom_item_target(product_bom_item_id,product_bom_id,product_bom_route_id,route_process_id,process_id)
              select 200+n,60,90,100,200 from generate_series(1,17) n;
            """);
        when(access.visibleSqlClause(anyString(),anyString())).thenReturn("true");
        when(access.hasPermission(anyString())).thenReturn(true);
        when(access.canMaintainEngineeringData()).thenReturn(true);
        var catalog=new MasterDataCatalogService(jdbc,json,access,mock(MasterDataSnapshotStore.class));
        var boms=templateMappers().getMapper(ProductBomRepository.class);
        var structure=new BomStructureService(jdbc,json,access,boms,audit);
        var service=new SkuBomService(jdbc,catalog,structure,boms,access,audit);
        var sharedBefore=structure.fingerprint(60);
        var before=transaction.execute(tx->siblingRecipes(catalog));
        assertThat(before).hasSize(332);
        String productKey=catalog.bomProducts(new MasterDataCatalogService.Query()).getContent().get(0).get("key").toString();
        assertThat(catalog.modelActions(productKey,true)).containsEntry("canCreate",true).containsEntry("canApply",true);
        when(access.hasPermission("documents:write")).thenReturn(false);
        assertThat(catalog.modelActions(productKey,true)).containsEntry("canCreate",false).containsEntry("canApply",true);
        when(access.hasPermission("mold-application:create")).thenReturn(false);
        assertThat(catalog.modelActions(productKey,true)).containsEntry("canApply",false);

        var opened=service.open("sku-1",60,90);
        assertThat(countScoped()).isZero();
        var materials=json.valueToTree(opened.get("recipe")).path("items");
        assertThat(materials.size()).isEqualTo(18);
        assertThat(json.valueToTree(opened.get("recipe")).path("graph").path("nodes").size()).isOne();
        var lines=new java.util.ArrayList<SkuBomService.Line>();
        for(var material:materials)lines.add(new SkuBomService.Line(material.path("id").asLong(),null,material.path("nodeId").asLong(),
            material.path("id").asLong()==80?new BigDecimal("19"):new BigDecimal(material.path("quantity").asText())));
        var input=new SkuBomService.Save(60,90,(String)opened.get("revision"),UUID.randomUUID(),lines);
        var saved=transaction.execute(tx->service.save("sku-1",input));
        var retried=transaction.execute(tx->service.save("sku-1",input));
        assertThat(retried).isEqualTo(saved);
        assertThat(countScoped()).isOne();
        var resumed=service.open("sku-1",60,90);
        var draft=json.valueToTree(resumed.get("recipe"));
        assertThat(draft.path("bomId").asLong()).isEqualTo(saved.bomId());
        assertThat(new BigDecimal(draft.path("items").get(0).path("quantity").asText())).isEqualByComparingTo("19");
        assertThat(catalog.manufacturing("sku-1").get(0).get("bomId")).isEqualTo(60L);
        assertThatThrownBy(()->transaction.execute(tx->service.save("sku-2",new SkuBomService.Save(saved.bomId(),saved.routeId(),"1",UUID.randomUUID(),lines)))).hasMessageContaining("配方");
        // A second editor can save from the current draft only. Keep eight decimal places, units and row identities.
        var edited=new java.util.ArrayList<SkuBomService.Line>();
        for(var row:draft.path("items"))edited.add(new SkuBomService.Line(row.path("id").asLong(),null,row.path("nodeId").asLong(),
            edited.isEmpty()?new BigDecimal("19.00000001"):new BigDecimal(row.path("quantity").asText())));
        edited.add(new SkuBomService.Line(null,20L,200,new BigDecimal("0.00000001")));
        var change=new SkuBomService.Save(saved.bomId(),saved.routeId(),(String)resumed.get("revision"),UUID.randomUUID(),edited);
        assertThat(transaction.<SkuBomService.Receipt>execute(tx->service.save("sku-1",change))).isEqualTo(saved);
        assertThat(transaction.<SkuBomService.Receipt>execute(tx->service.save("sku-1",change))).isEqualTo(saved);
        assertThatThrownBy(()->transaction.execute(tx->service.save("sku-1",new SkuBomService.Save(saved.bomId(),saved.routeId(),
            change.revision(),UUID.randomUUID(),edited)))).hasMessageContaining("重新打开");
        var changed=service.open("sku-1",60,90);
        var itemRows=json.valueToTree(changed.get("recipe")).path("items");
        assertThat(itemRows.size()).isEqualTo(19);
        assertThat(new BigDecimal(itemRows.get(0).path("quantity").asText())).isEqualByComparingTo("19.00000001");
        assertThat(itemRows.get(18).path("unit").asText()).isEqualTo("g");
        edited.remove(18);
        edited.set(0,new SkuBomService.Line(edited.get(0).itemId(),null,200,new BigDecimal("19")));
        transaction.executeWithoutResult(tx->service.save("sku-1",new SkuBomService.Save(saved.bomId(),saved.routeId(),
            (String)changed.get("revision"),UUID.randomUUID(),edited)));
        var preview=catalog.confirmationScope("sku-1",saved.bomId(),saved.routeId());
        jdbc.update("update plm_process set status='archived' where process_id=100");
        assertThatThrownBy(()->transaction.executeWithoutResult(tx->service.confirm("sku-1",saved.bomId(),saved.routeId(),preview.get("revision").toString()))).hasMessageContaining("工艺路线");
        jdbc.update("update plm_process set status='locked' where process_id=100");
        jdbc.update("update plm_product_bom set quantity=0 where product_bom_id=?",saved.bomId());
        assertThatThrownBy(()->transaction.executeWithoutResult(tx->service.confirm("sku-1",saved.bomId(),saved.routeId(),preview.get("revision").toString()))).hasMessageContaining("基准产量");
        jdbc.update("update plm_product_bom set quantity=1 where product_bom_id=?",saved.bomId());
        assertThat(preview).containsEntry("count",1).containsEntry("removedCount",0);
        transaction.executeWithoutResult(tx->service.confirm("sku-1",saved.bomId(),saved.routeId(),preview.get("revision").toString()));
        assertThat(catalog.manufacturing("sku-1").get(0).get("bomId")).isEqualTo(saved.bomId());
        var after=transaction.execute(tx->siblingRecipes(catalog));
        assertThat(after).isEqualTo(before);
        assertThat(structure.fingerprint(60)).isEqualTo(sharedBefore);
        assertThatThrownBy(()->transaction.execute(tx->service.save("sku-1",new SkuBomService.Save(60,90,input.revision(),UUID.randomUUID(),lines)))).hasMessageContaining("重新打开");
        assertThat(countScoped()).isOne();
        assertThat(json.valueToTree(service.open("sku-1",60,90).get("recipe")).path("bomId").asLong()).isEqualTo(saved.bomId());
        // Both engineers opened the same shared recipe before either saved their own SKU draft.
        var gate=new java.util.concurrent.CyclicBarrier(2);
        var workers=Executors.newFixedThreadPool(2);
        try {
            java.util.concurrent.Callable<String> concurrentSave=()->{
                gate.await(5,java.util.concurrent.TimeUnit.SECONDS);
                try {
                    transaction.executeWithoutResult(tx->service.save("sku-2",new SkuBomService.Save(60,90,input.revision(),UUID.randomUUID(),lines)));
                    return "saved";
                } catch(com.yuewei.plm.common.exception.BusinessException changedRecipe) {
                    return changedRecipe.getMessage();
                }
            };
            var one=workers.submit(concurrentSave);
            var two=workers.submit(concurrentSave);
            assertThat(List.of(one.get(15,java.util.concurrent.TimeUnit.SECONDS),two.get(15,java.util.concurrent.TimeUnit.SECONDS)))
                .containsExactlyInAnyOrder("saved","配方已变更，请重新打开核对");
            assertThat(countScoped()).isEqualTo(2);
        } finally {workers.shutdownNow();}
    }

    private List<String> siblingRecipes(MasterDataCatalogService catalog) {
        var recipes=new java.util.ArrayList<String>();
        for(int i=2;i<=333;i++)recipes.add(json.valueToTree(catalog.manufacturing("sku-"+i)).toString());
        return recipes;
    }
    private int countScoped(){return jdbc.queryForObject("select count(*) from plm_sku_bom_revision",Integer.class);}

    private ProductBom bom(long id) {
        return jdbc.queryForObject("select * from plm_product_bom where product_bom_id=?",new BeanPropertyRowMapper<>(ProductBom.class),id);
    }
}
