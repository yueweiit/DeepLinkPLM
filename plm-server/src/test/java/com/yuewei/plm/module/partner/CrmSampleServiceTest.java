package com.yuewei.plm.module.partner;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuewei.plm.common.security.CurrentUser;
import com.yuewei.plm.module.integration.crm.openapi.CrmApiException;
import com.yuewei.plm.module.operationlog.service.OperationLogService;
import com.yuewei.plm.module.pilot.PilotAccessService;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.transaction.support.TransactionTemplate;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static com.yuewei.plm.module.partner.PartnerValues.*;

class CrmSampleServiceTest {
    @Test void departmentConfirmationAndExactCodes() {
        var body=new HashMap<String,Object>(Map.of("department","B","borrowerDept","A"));
        assertThatThrownBy(()->CrmSampleService.confirm(body)).hasMessageContaining("确认");
        body.put("confirmedBy","u");body.put("confirmedByDepartment","B");CrmSampleService.confirm(body);
        assertThat(CrmSampleSources.matches(Map.of("phoneCode","0012"),Map.of("phoneCode","12"))).isFalse();
        assertThat(CrmSampleSources.matches(Map.of("colorCode","02"),Map.of("colorCode","01"))).isFalse();
    }

    @Nested @EnabledIfEnvironmentVariable(named="PLM_CRM_SAMPLE_TEST",matches="isolated")
    class PostgreSql {
        String schema="sample_"+UUID.randomUUID().toString().replace("-","");
        JdbcTemplate db,admin;
        TransactionTemplate tx;
        PartnerStore store;
        CrmSampleService api;
        @BeforeEach void setup()throws Exception{
            String url="jdbc:postgresql://127.0.0.1:15937/crm_samples_test";
            admin=new JdbcTemplate(new DriverManagerDataSource(url,"postgres","local_sample_test"));
            admin.execute("create schema "+schema);
            var ds=new DriverManagerDataSource(url+"?currentSchema="+schema,"postgres","local_sample_test");
            db=new JdbcTemplate(ds);tx=new TransactionTemplate(new DataSourceTransactionManager(ds));
            db.execute("""
              create table plm_partner_record(record_id bigserial primary key,kind text,code text,name text,status text default 'draft',
               data jsonb default '{}',version bigint default 0,site text,external_id text,customer_id bigint,source_project_id bigint,
               supplier_code text,parent_record_id bigint,owner_user_id bigint,created_by text,updated_by text,updated_at timestamptz default now(),
               deleted_flag int default 0,sample_identity_id bigint);
              create table plm_partner_revision(record_id bigint,revision bigint,data jsonb,created_by text);
              create table plm_partner_event(event_id bigserial primary key,record_id bigint,action text,data jsonb,request_id text,
               created_by text,actor_id bigint,created_at timestamptz default now(),unique(record_id,request_id));
              create table plm_sample_identity(identity_id bigint primary key,identity_key text unique,source_type text,basis jsonb);
              create table plm_supplier_profile(supplier_code text,short_code text,supplier_name text,data jsonb default '{}');
              create table plm_partner_file(record_id bigint,attachment_id bigint,purpose text);
              create table plm_attachment(attachment_id bigint,file_name text,content_type text,deleted_flag int);
              create table plm_customer(customer_id bigserial primary key,customer_code text,customer_name text,customer_type text,status text,version int,created_by text,updated_by text,deleted_flag int default 0);
              create table plm_product(product_id bigint primary key,product_type text,product_name text,product_code text,finished_product_code text,phone_model_code text,master_data_status text default 'active',
               deleted_flag int default 0,lock_status text,status text default 'released',color text,color_code text,parent_product_id bigint,
               phone_model_member_id bigint,project_kind text,development_mode text);
              create table plm_phone_model_member(id bigint,model_name text,code_item_id bigint,status text,deleted_flag int);
              create table plm_code_item(code_item_id bigint,code_type text,code_value text,deleted_flag int,status text default 'enabled');
              create table plm_partner_spec(spec_id bigint,record_id bigint,data jsonb,deleted_flag int);
              create table plm_crm_catalog_sku(crm_sku_id text,local_sku_id bigint,finished_mapping_id bigint,external_sku_id text);
              create table plm_crm_listing_sku(crm_sku_id text,internal_sku_id bigint,status text);
              create table plm_finished_product_mapping(mapping_id bigint,status text);
              create table plm_finished_product_mapping_sku(mapping_id bigint,product_id bigint);
              insert into plm_product(product_id,product_type,product_name,product_code,color_code,parent_product_id,phone_model_member_id)
                 values(1,'model_variant','A','P',null,3,10),(2,'sku','A 黑','N','01',1,10),(3,'product_line','A','L',null,null,null);
              insert into plm_phone_model_member values(10,'型号',1,'enabled',0);
              insert into plm_code_item values(1,'phone_model','0012',0);
              insert into plm_crm_catalog_sku values('sku1',2,null,'external-1');
              """);
            try(var c=ds.getConnection()){ScriptUtils.executeSqlScript(c,new ClassPathResource("db/migration/V20261217_1100__crm_sample_custody.sql"));
                ScriptUtils.executeSqlScript(c,new ClassPathResource("db/migration/V20261218_1100__sample_mapping_per_product.sql"));}
            var access=mock(PilotAccessService.class);when(access.actorId()).thenReturn(7L);when(access.actor()).thenReturn(new CurrentUser(7L,"qa","验收",false));
            when(access.visibleSqlClause(anyString(),anyString())).thenReturn("true");
            store=new PartnerStore(db,new ObjectMapper(),access,mock(OperationLogService.class));api=new CrmSampleService(store);
            write("sync-001","departments",Map.of("items",List.of(Map.of("id","A","name","一部","active",true),Map.of("id","B","name","二部","active",true))));
        }
        @AfterEach void teardown(){admin.execute("drop schema "+schema+" cascade");}
        Map<String,Object> write(String key,String action,Map<String,Object> in){
            return tx.execute(s->api.write("org1",key,action,in));
        }
        Map<String,Object> base(){
            return new LinkedHashMap<>(Map.of("actorId","sales","department","B","bin","R1","site","CN","custodian","张三","date","2026-01-01"));
        }
        Map<String,Object> receipt(){
            var in=base();in.putAll(Map.of("lineId","L1","orderId","O1","qty",4,"shipped",6,"sku","sku1","phoneCode","0012","colorCode","01"));return in;
        }
        @Test void sharedCatalogSelectionNeverNarrowsLaterReceipts(){
            db.update("insert into plm_product(product_id,product_type,product_name,product_code,color_code,parent_product_id,phone_model_member_id) values(4,'model_variant','B','P2',null,3,11),(5,'sku','B black','N2','01',4,11)");
            db.update("insert into plm_phone_model_member values(11,'B',2,'enabled',0)");
            db.update("insert into plm_code_item values(2,'phone_model','0013',0)");
            db.update("insert into plm_finished_product_mapping values(50,'active')");
            db.update("insert into plm_finished_product_mapping_sku values(50,2),(50,5)");
            db.update("insert into plm_crm_catalog_sku values('shared-crm-id',null,50,'shared-key')");
            var first=receipt();
            first.putAll(Map.of("sku","shared-crm-id","externalSkuId","shared-key","lineId","line-shared-1","qty",1,"skuVersion","v1"));
            first.remove("phoneCode");
            assertThat(maps(api.resolve("org1",first).get("items"))).hasSize(2);
            first.put("selectedProductId",2);
            var a=write("shared-receipt-1","receipts",first);
            var next=new LinkedHashMap<>(first);
            next.put("lineId","line-shared-2");next.put("orderId","another-order");next.remove("selectedProductId");
            assertThat(maps(api.resolve("org1",next).get("items"))).extracting(r->r.get("phoneCode")).containsExactly("0012","0013");
            assertThatThrownBy(()->write("shared-receipt-2","receipts",next)).hasMessageContaining("未唯一");
            next.put("selectedProductId",5);
            var b=write("shared-receipt-3","receipts",next);
            assertThat(b.get("identityId")).isNotEqualTo(a.get("identityId"));
            assertThat(db.queryForObject("select count(*) from plm_crm_sample_mapping",Integer.class)).isEqualTo(2);
            next.put("phoneCode","0012");
            assertThatThrownBy(()->write("shared-receipt-4","receipts",next)).hasMessageContaining("未唯一");
            next.remove("selectedProductId");
            assertThat(write("shared-receipt-5","receipts",next)).containsEntry("identityId",a.get("identityId"));
        }

        @Test void domesticPendingTransferNeedsExplicitMatchAndStaysInDestinationTotals(){
            long identity=store.create("sample_identity","local identity");
            db.update("update plm_partner_record set status='active',data=jsonb_build_object('name',name,'status','active','domain','model','modelProductId',3,'phoneModelId',10,'sourceType','model') where record_id=?",identity);
            db.update("insert into plm_sample_identity(identity_id,identity_key,source_type,basis) values(?, 'model:3:10:local-v1', 'model','{}')",identity);
            long batch=store.create("sample","warehouse sample");
            db.update("update plm_partner_record set sample_identity_id=?,data=jsonb_build_object('name',name,'status','active') where record_id=?",identity,batch);
            store.event(batch,"receive",Map.of("qty",5,"date","2026-01-01","location","A","site","CN"),"local-rcv");
            var position=maps(SampleLedger.replay(store.events(batch)).view().get("positions")).get(0);
            var out=base();out.putAll(Map.of("items",List.of(Map.of("identityId",identity,"batchId",batch,"qty",2,"positionKey",position.get("positionKey")))));
            write("dispatch-check","dispatch",out);
            var ledger=new SampleIdentityQuery(store,"true");
            var transfer=maps(api.read("org1","transfers",null,Map.of()).get("items")).get(0);
            assertThat(transfer.get("sku")).isNull();
            var accept=base();
            accept.putAll(Map.of("transferId",transfer.get("transferId"),"goodQty",1,"identityId",identity,"sku","sku1","seriesId","series"));
            assertThatThrownBy(()->write("accept-unmatched","receive",accept)).hasMessageContaining("SKU");
            for(var filter:List.of(Map.of("site","CN"),Map.of("site","CN","salesDepartment","B"))){
                var row=maps(ledger.page(filter).get("content")).get(0);
                assertThat(map(row.get("balances"))).containsEntry("inTransit",2L);
            }
            assertThat(maps(ledger.page(Map.of("site","MX")).get("content"))).isEmpty();
            write("match-01","match-transfer",accept);
            write("match-01","match-transfer",accept);
            assertThatThrownBy(()->write("match-02","match-transfer",accept)).hasMessageContaining("刷新");
            assertThat(maps(api.read("org1","transfers",null,Map.of()).get("items")).get(0)).containsEntry("sku","sku1");
            write("accepted-01","receive",accept);
            assertThat(map(maps(ledger.page(Map.of("site","CN")).get("content")).get(0).get("balances"))).containsEntry("inTransit",1L);
            assertThat(map(ledger.detail(identity).get("balances"))).containsEntry("inTransit",1L);
            assertThat(maps(api.read("org1","lots",null,Map.of()).get("items")).get(0)).containsEntry("sku","sku1");
            write("accepted-02","receive",accept);
            assertThat(map(ledger.detail(identity).get("balances"))).containsEntry("inTransit",0L);
        }

        @Test void withdrawalReservesTheOriginalKeyAndCannotUndoACompletedReceipt(){
                  var in=receipt();
                  assertThat(write("withdraw-01","withdraw-receipt",in)).containsEntry("withdrawn",true);
                  assertThatThrownBy(()->write("withdraw-01","receipts",in)).isInstanceOf(CrmApiException.class);
                  var committed=write("withdraw-02","receipts",in);
                  assertThat(write("withdraw-02","withdraw-receipt",in).get("lotId").toString()).isEqualTo(committed.get("lotId").toString());
                  assertThat(maps(api.read("org1","lots",null,Map.of()).get("items"))).hasSize(1);
        }

        @Test void concurrencyRetryQuotaAndLoan()throws Exception{
            var pool=Executors.newFixedThreadPool(2);
            try{
                var result=pool.invokeAll(List.of((Callable<Map<String,Object>>)()->write("receipt1","receipts",receipt()),()->write("receipt1","receipts",receipt())));
                long id=number(result.get(0).get().get("lotId"));
                assertThat(number(result.get(1).get().get("lotId"))).isEqualTo(id);
                var in=receipt();in.put("qty",3);
                assertThatThrownBy(()->write("receipt1","receipts",in)).isInstanceOf(CrmApiException.class);
                assertThatThrownBy(()->write("receipt2","receipts",in)).hasMessageContaining("已发货");
                in.put("qty",2);in.put("department","A");write("receipt2","receipts",in);
                assertThat(db.queryForObject("select count(*) from plm_sample_identity",Integer.class)).isOne();
                var loan=base();loan.putAll(Map.of("lotId",id,"qty",3,"borrowerDept","A","due","2026-01-05","customerId","C1","customerName","测试客户","customerType","company"));
                assertThatThrownBy(()->write("loan-111","loans",loan)).hasMessageContaining("确认");
                loan.put("confirmedBy","u");loan.put("confirmedByDepartment","B");
                var loanId=write("loan-111","loans",loan).get("loanId");
                assertThatThrownBy(()->write("loan-222","loans",loan)).hasMessageContaining("不足");
                loan.putAll(Map.of("qty",2,"damaged",1,"reason","坏","loanId",loanId));write("return11","returns",loan);
                assertThatThrownBy(()->write("return22","returns",loan)).hasMessageContaining("待还");
                loan.put("qty",1);loan.put("damaged",0);write("writeoff","losses",loan);
                var stock=maps(api.read("org1","lots",id,Map.of()).get("items")).get(0);
                assertThat(stock).containsEntry("available",2L).containsEntry("damaged",1L).containsEntry("lost",1L).containsEntry("borrowed",0L);
                assertThat(maps(api.read("org1","loans",null,Map.of()).get("items"))).hasSize(1);
                assertThat(maps(api.read("org1","changes",null,Map.of()).get("items"))).hasSize(5);
                assertThat(maps(api.read("another","lots",null,Map.of()).get("items"))).isEmpty();
                assertThat(api.operation("org1","receipt1")).containsEntry("found",true);
            }finally{pool.shutdownNow();}
        }
        @Test void sourceFollowsProductLineAndProjectWithoutGuessingFromNames(){
            var request=receipt();
            var ordinary=maps(api.resolve("org1",request).get("items")).get(0);
            assertThat(ordinary).containsEntry("modelProductId",3L).containsEntry("domain","model");
            db.update("update plm_product set development_mode='launch_v1' where product_id=3");
            assertThat(maps(api.resolve("org1",request).get("items")).get(0)).containsEntry("domain","research");
            db.update("update plm_product set project_kind='model_extension' where product_id=1");
            assertThat(maps(api.resolve("org1",request).get("items")).get(0)).containsEntry("domain","model");
            db.update("insert into plm_partner_record(record_id,kind,code,name,supplier_code) values(50,'product','PP-50','同名产品','S1')");
            db.update("insert into plm_partner_spec values(88,50,'{\"internalSkuId\":2}',0)");
            assertThat(maps(api.resolve("org1",request).get("items")).get(0)).containsEntry("domain","partner");
            db.update("update plm_product set phone_model_code='1122' where product_id=2");
            assertThat(maps(api.resolve("org1",request).get("items"))).isEmpty();
        }
        @Test void ledgerAndDetailKeepSalesStockSeparateFromLocalActions(){
            var sale=write("receipt1","receipts",receipt());
            long identity=number(sale.get("identityId"));
            var more=receipt();more.put("qty",2);more.put("department","A");write("receipt2","receipts",more);
            var loan=base();loan.putAll(Map.of("lotId",sale.get("lotId"),"qty",1,"borrowerDept","B","due","2026-02-01",
                "customerId","C1","customerName","测试客户","customerType","company"));
            write("loan-111","loans",loan);
            var ledger=new SampleIdentityQuery(store,"true");
            var detail=ledger.detail(identity);
            assertThat(map(detail.get("balances"))).containsEntry("available",5L).containsEntry("borrowed",1L);
            assertThat(map(detail.get("localBalances"))).containsEntry("available",0L);
            var lot=maps(detail.get("salesLots")).get(0);
            assertThat(maps(lot.get("loans")).get(0).get("borrower")).isNull();
            when(store.access.hasPermission("customer:view")).thenReturn(true);
            var privileged=maps(ledger.detail(identity).get("salesLots")).get(0);
            assertThat(maps(privileged.get("loans")).get(0)).containsEntry("borrower","测试客户");
            var onlyB=maps(ledger.page(Map.of("salesDepartment","B")).get("content")).get(0);
            assertThat(map(onlyB.get("balances"))).containsEntry("available",3L).containsEntry("borrowed",1L);
            var restricted=maps(new SampleIdentityQuery(store,"false",true).detail(identity).get("salesLots"));
            assertThat(restricted).allSatisfy(row->assertThat(row).doesNotContainKeys("orderNo","custodian","loans"));
        }
        @Test void crossSiteDispatchAndPartialReceiptNeverDuplicateStock(){
            long id=number(write("receipt1","receipts",receipt()).get("identityId"));
            long batch=store.create("sample","原样品");
            db.update("update plm_partner_record set sample_identity_id=?,data=jsonb_build_object('name',name,'status','active') where record_id=?",id,batch);
            store.event(batch,"receive",Map.of("qty",6,"date","2026-01-01","location","A","site","CN"),"original");
            var position=maps(SampleLedger.replay(store.events(batch)).view().get("positions")).get(0);
            var out=base();out.putAll(Map.of("site","MX","tracking","QA1","items",List.of(Map.of("identityId",id,"batchId",batch,"qty",5,"positionKey",position.get("positionKey")))));
            write("dispatch1","dispatch",out);
            var ledger=new SampleIdentityQuery(store,"true");
            var department=Map.of("salesDepartment","B","site","MX");
            var before=maps(ledger.page(department).get("content")).get(0);
            assertThat(map(before.get("balances"))).containsEntry("inTransit",5L).containsEntry("onhand",0L);
            assertThat(map(ledger.detail(id).get("balances"))).containsEntry("inTransit",5L).containsEntry("available",5L);
            var transfer=maps(api.read("org1","transfers",null,Map.of()).get("items")).get(0);
            var accept=base();accept.putAll(Map.of("site","MX","transferId",transfer.get("transferId"),"goodQty",2,"damaged",1,"reason","破损"));
            write("accept-1","receive",accept);write("accept-1","receive",accept);
            assertThat(SampleLedger.replay(store.events(batch)).view()).containsEntry("inTransit",2L).containsEntry("onhand",1L);
            accept.putAll(Map.of("goodQty",1,"damaged",0,"lossQty",1));
            write("accept-2","receive",accept);
            assertThatThrownBy(()->write("accept-3","receive",accept)).hasMessageContaining("在途");
            assertThat(SampleLedger.replay(store.events(batch)).view()).containsEntry("inTransit",0L).containsEntry("onhand",1L);
            var after=maps(ledger.page(department).get("content")).get(0);
            assertThat(map(after.get("balances"))).containsEntry("inTransit",0L).containsEntry("onhand",4L).containsEntry("damaged",1L);
            assertThat(db.queryForObject("select sum(received) from plm_crm_sample_lot where site='MX'",Long.class)).isEqualTo(4);
        }
    }
}
