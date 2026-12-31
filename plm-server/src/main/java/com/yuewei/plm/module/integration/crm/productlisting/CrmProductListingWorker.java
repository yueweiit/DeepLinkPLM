package com.yuewei.plm.module.integration.crm.productlisting;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuewei.plm.module.integration.crm.catalog.CrmCatalogProperties;
import jakarta.annotation.PreDestroy;
import java.util.*;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import static com.yuewei.plm.module.partner.PartnerValues.*;

@Component
@Slf4j
public class CrmProductListingWorker {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final TransactionTemplate tx;
    private final CrmCatalogProperties catalogProperties;
    private final CrmProductListingProperties properties;
    private final List<CrmProductListingClient> clients;
    private final AtomicBoolean running = new AtomicBoolean();
    private final java.util.concurrent.ExecutorService executor = Executors.newSingleThreadExecutor(task -> {
        var thread = new Thread(task, "plm-crm-partner-listing");
        thread.setDaemon(true);
        return thread;
    });

    public CrmProductListingWorker(JdbcTemplate jdbc, ObjectMapper json, PlatformTransactionManager transactions,
                                   CrmCatalogProperties catalogProperties, CrmProductListingProperties properties,
                                   List<CrmProductListingClient> clients) {
        this.jdbc = jdbc;
        this.json = json;
        this.tx = new TransactionTemplate(transactions);
        this.catalogProperties = catalogProperties;
        this.properties = properties;
        this.clients = clients;
    }

    @Scheduled(fixedDelayString="${plm.integrations.crm.product-listing.poll-ms:10000}")
    void poll() {
        if (!catalogProperties.isEnabled() || !running.compareAndSet(false, true)) return;
        executor.execute(() -> {
            try {
                tick();
            } catch (RuntimeException failure) {
                log.warn("合作商品 CRM 推送任务暂未继续，type={}", failure.getClass().getSimpleName());
            } finally {
                running.set(false);
            }
        });
    }

    @PreDestroy
    void stop() { executor.shutdownNow(); }

    public void tick() {
        if (!catalogProperties.isEnabled() || clients.size() != 1 || !clients.get(0).ready()) return;
        var task=claim();if(task==null)return;
        long id=number(task.get("task_id"));String token=text(task.get("lease_token"));
        var snapshot=decode(json,task.get("snapshot"));
        var delivery = new CrmProductListingClient.Delivery(id, number(task.get("product_id")));
        var client = clients.get(0);
        boolean retry=false;
        try {
            // A remote acceptance with a failed local writeback is repaired from the
            // frozen task receipt. The current PLM source may have changed after CRM
            // accepted the request, so this branch must run before source validation.
            if ("RECEIPT_PENDING".equals(text(task.get("remote_status")))) {
                if (renew(id, token)) repairReceipts(task, snapshot, token);
                return;
            }
            if(!sourcesUnchanged(task,snapshot)) { sourceChanged(id,token);return; }
            String crmId=text(task.get("crm_product_id"));
            if(snapshot.containsKey("publication")) {
                if(renew(id,token)) publish(task, snapshot, delivery, client, crmId, token);
                return;
            }
            if(crmId.isEmpty()) {
                if(!renew(id,token))return;
                crmId=externalId(client.upsertProduct(delivery,map(snapshot.get("product"))));
                remoteProductAccepted(id,token,crmId,null);
                if(jdbc.update("update plm_crm_listing_task set crm_product_id=?,updated_at=now() where task_id=? and lease_token=?::uuid and status='processing'",crmId,id,token)!=1)return;
            }
            for(var sku:maps(snapshot.get("skus"))) {
                long skuId=number(sku.get("internalSkuId"));
                long specId=number(sku.get("specId"));
                if(alreadyProcessed(id,specId,skuId))continue;
                if(!sourcesUnchanged(task,snapshot)) { sourceChanged(id,token);return; }
                if(!renew(id,token))return;
                try {
                    var receipt=client.upsertSku(delivery,crmId,sku);
                    remoteAccepted(id,token,sku,receipt.crmSkuId(),receipt.itemCode(),receipt.listed());
                    skuResult(id,token,skuId,specId,"synced",externalId(receipt.crmSkuId()),receipt.itemCode(),receipt.listed(),"","");
                } catch(RuntimeException e) {
                    boolean receiptPending=e instanceof ReceiptWritebackException;
                    boolean transientFailure=receiptPending || !(e instanceof CrmProductListingClient.DeliveryException d)||d.retryable();retry|=transientFailure;
                    String errorCode=receiptPending?"RECEIPT_PENDING":transientFailure?"CRM_UNAVAILABLE":"CRM_REJECTED";
                    if (receiptPending) jdbc.update("update plm_crm_listing_task set remote_status='RECEIPT_PENDING',updated_at=now() where task_id=? and lease_token=?::uuid and status='processing'",id,token);
                    skuResult(id,token,skuId,specId,"failed",null,"",false,errorCode,deliveryMessage(e));
                }
            }
            finish(id,token,retry);
        } catch(RuntimeException e) {
            boolean transientFailure=!(e instanceof CrmProductListingClient.DeliveryException d)||d.retryable();
            String errorCode=e instanceof ReceiptWritebackException?"RECEIPT_PENDING":transientFailure?"CRM_UNAVAILABLE":"CRM_REJECTED";
            if (e instanceof ReceiptWritebackException) jdbc.update("update plm_crm_listing_task set remote_status='RECEIPT_PENDING',updated_at=now() where task_id=? and lease_token=?::uuid and status='processing'",id,token);
            fail(id,token,transientFailure,errorCode,deliveryMessage(e));
        }
    }

    Map<String,Object> claim() {
        return tx.execute(s->{
            // Recover crashed leases using the original task and remote idempotency keys.
            jdbc.update("update plm_crm_listing_task set status=case when attempts>=? then 'failed' else 'pending' end,lease_token=null,lease_until=null,error_code='LEASE_EXPIRED',error_message='投递结果待核对',updated_at=now() where status='processing' and lease_until<now()",maxAttempts());
            var rows=jdbc.queryForList("""
                    select t.task_id from plm_crm_listing_task t join plm_partner_record p on p.record_id=t.product_id
                    where t.status='pending' and t.next_attempt_at<=now()
                      and not exists(select 1 from plm_crm_listing_task busy where busy.product_id=t.product_id and busy.status='processing')
                    order by t.task_id limit 1 for update of p,t skip locked
                    """);
            if(rows.isEmpty())return null;long id=number(rows.get(0).get("task_id"));
            String token=UUID.randomUUID().toString();
            return jdbc.queryForList("""
                    update plm_crm_listing_task t set status='processing',attempts=attempts+1,lease_token=?::uuid,
                        lease_until=now()+interval '5 minutes',updated_at=now() where t.task_id=?
                      and not exists(select 1 from plm_crm_listing_task busy where busy.product_id=t.product_id and busy.status='processing')
                    returning task_id,listing_id,product_id,snapshot::text,lease_token,crm_product_id,remote_status,remote_receipt::text
                    """,token,id).stream().findFirst().orElse(null);
        });
    }
    private int maxAttempts() { return Math.max(1,Math.min(10,properties.getMaxAttempts())); }
    private boolean renew(long id,String token) { return jdbc.update("update plm_crm_listing_task set lease_until=now()+interval '5 minutes' where task_id=? and lease_token=?::uuid and status='processing'",id,token)==1; }
    private String externalId(String id) { require(id!=null&&!id.isBlank()&&id.length()<=255,"CRM 未返回有效标识");return id; }

    private boolean sourcesUnchanged(Map<String,Object> task,Map<String,Object> snapshot) {
        if(!Boolean.TRUE.equals(jdbc.queryForObject("select exists(select 1 from plm_partner_record l join plm_partner_record p on p.record_id=l.parent_record_id where l.record_id=? and l.deleted_flag=0 and (l.status='not_connected' or (? and l.status='listed')) and p.deleted_flag=0 and p.status<>'inactive' and l.version=? and p.version=?)",Boolean.class,number(task.get("listing_id")),snapshot.containsKey("publication"),number(snapshot.get("listingVersion")),number(snapshot.get("productVersion")))))return false;
        for(var sku:maps(snapshot.get("skus"))) {
            long skuId=number(sku.get("internalSkuId")),specId=number(sku.get("specId"));
            if(specId<=0||!Boolean.TRUE.equals(jdbc.queryForObject("select exists(select 1 from plm_partner_spec where spec_id=? and record_id=? and deleted_flag=0 and coalesce(data->>'internalSkuId','0')=?)",Boolean.class,specId,number(map(snapshot.get("product")).get("productId")),Long.toString(skuId))))return false;
            if(skuId>0) {
                if(!Boolean.TRUE.equals(jdbc.queryForObject("select exists(select 1 from plm_product where product_id=? and product_type='sku' and deleted_flag=0 and master_data_status='active' and master_data_version=?)",Boolean.class,skuId,number(sku.get("masterDataVersion")))))return false;
                if(!jdbc.queryForList("with recursive parents as (select product_id,parent_product_id,deleted_flag,master_data_status,array[product_id] as path from plm_product where product_id=? union all select p.product_id,p.parent_product_id,p.deleted_flag,p.master_data_status,a.path||p.product_id from plm_product p join parents a on p.product_id=a.parent_product_id where not p.product_id=any(a.path)) select product_id from parents where deleted_flag<>0 or master_data_status<>'active'",skuId).isEmpty())return false;
            }
            long phoneId=number(sku.get("phoneModelId"));
            if(phoneId>0&&!Boolean.TRUE.equals(jdbc.queryForObject("select exists(select 1 from plm_phone_model_member m join plm_phone_brand b on b.id=m.brand_id join plm_code_item c on c.code_item_id=m.code_item_id where m.id=? and m.status='enabled' and b.status='enabled' and c.deleted_flag=0 and c.code_value=?)",Boolean.class,phoneId,text(sku.get("phoneModelCode")))))return false;
            long supplierColorId=number(sku.get("supplierColorId")),standardColorId=number(sku.get("standardColorId"));
            if(supplierColorId>0) {
                String source=text(sku.get("colorCodeSource"));if(source.isBlank())source="PLM_STANDARD";
                String expectedCode="SUPPLIER_PRIVATE".equals(source)?text(sku.get("privateColorCode")):text(sku.get("standardColorCode"));
                if(expectedCode.isBlank()&&"PLM_STANDARD".equals(source))expectedCode=text(sku.get("colorCode"));
                String colorSql="""
                        select exists(
                          select 1 from plm_supplier_color sc
                          left join plm_code_item ci on ci.code_item_id=case when sc.data->>'standardColorId' ~ '^[0-9]+$' then (sc.data->>'standardColorId')::bigint end and ci.code_type='color' and ci.status='enabled' and ci.deleted_flag=0
                          left join plm_supplier_color_encoding_config cfg on cfg.supplier_code=sc.supplier_code
                          where sc.color_id=? and sc.supplier_code=? and sc.status='active'
                            and coalesce(cfg.source_mode,'PLM_STANDARD')=?
                            and case when ?='SUPPLIER_PRIVATE' then sc.private_color_code=?
                                     else (sc.data->>'standardColorId')=? and ci.code_value=? end
                        )
                        """;
                if(expectedCode.isBlank()||!Boolean.TRUE.equals(jdbc.queryForObject(colorSql,Boolean.class,supplierColorId,text(sku.get("supplierCode")),source,source,expectedCode,Long.toString(standardColorId),expectedCode)))return false;
            }
            var evidence=map(sku.get("evidence"));
            if(!Boolean.TRUE.equals(jdbc.queryForObject("select exists(select 1 from plm_partner_record where record_id=? and kind='inspection' and status='signed' and deleted_flag=0 and data->>'basisHash'=? and jsonb_exists(data,'referenceSample'))",Boolean.class,number(evidence.get("inspectionId")),text(evidence.get("inspectionHash")))))return false;
            String catalogKey=text(evidence.get("sourceCatalogSpecKey"));
            if(catalogKey.isBlank())catalogKey=text(evidence.get("catalogSpecKey"));
            List<Map<String,Object>> newer;
            if("MODEL_RANGE".equals(text(evidence.get("evidenceMode")))) {
                newer=jdbc.queryForList("""
                        select q.record_id from plm_partner_record q
                        where q.kind='inspection' and q.deleted_flag=0 and q.status in ('pending_signature','signed')
                          and q.record_id>? and q.supplier_code=? and q.data->>'catalogStyleId'=?
                          and exists(select 1 from jsonb_array_elements(coalesce(q.data->'resultSnapshot'->'scope','[]'::jsonb)) x
                                     where x->>'colorId'=? and x->>'catalogConfigurationKey'=?)
                        """,number(evidence.get("inspectionId")),text(sku.get("supplierCode")),
                        text(sku.get("catalogStyleId")),Long.toString(number(sku.get("colorId"))),text(sku.get("catalogConfigurationKey")));
            } else {
                String scope=catalogKey.isEmpty()?"x->>'specId'=?":"x->>'catalogSpecKey'=?";
                newer=jdbc.queryForList("select record_id from plm_partner_record q where q.kind='inspection' and q.deleted_flag=0 and q.status in ('pending_signature','signed') and q.record_id>? and q.supplier_code=? and exists(select 1 from jsonb_array_elements(coalesce(q.data->'resultSnapshot'->'scope','[]'::jsonb)) x where "+scope+")",number(evidence.get("inspectionId")),text(sku.get("supplierCode")),catalogKey.isEmpty()?text(evidence.get("specId")):catalogKey);
            }
            if(!newer.isEmpty())return false;
        }
        var publication=map(snapshot.get("publication"));
        if ("PLM_DYNAMIC".equalsIgnoreCase(text(publication.get("catalogMode")))) {
            var current=jdbc.queryForList("""
                    select upper(trim(sp.short_code)) as short_code,
                           lpad(cs.supplier_style_number::text,3,'0') as style_number
                    from plm_crm_listing_task t
                    join plm_partner_record l on l.record_id=t.listing_id and l.deleted_flag=0
                    join plm_partner_catalog_style cs on cs.style_id=(l.data->>'catalogStyleId')::bigint
                    join plm_supplier_profile sp on sp.supplier_code=l.supplier_code and sp.deleted_flag=0
                    where t.task_id=?
                    """,number(task.get("task_id")));
            if (current.size()!=1) return false;
            String shortCode=text(current.get(0).get("short_code"));
            String styleNumber=text(current.get(0).get("style_number"));
            for (var sku:maps(snapshot.get("skus"))) {
                if (!shortCode.equalsIgnoreCase(text(sku.get("supplierShortCode")))
                        || !styleNumber.equals(text(sku.get("supplierStyleNumber")))) return false;
            }
        }
        for(var photo:maps(map(snapshot.get("product")).get("photos")))if(!Boolean.TRUE.equals(jdbc.queryForObject("select exists(select 1 from plm_attachment where attachment_id=? and deleted_flag=0 and version_no=? and checksum is not distinct from ?)",Boolean.class,number(photo.get("id")),text(photo.get("version")),photo.get("checksum"))))return false;
        return true;
    }

    private void publish(Map<String,Object> task, Map<String,Object> snapshot, CrmProductListingClient.Delivery delivery,
                         CrmProductListingClient client, String crmId, String token) {
        var skus = maps(snapshot.get("skus"));
        var publication = json.convertValue(snapshot.get("publication"), CrmListingPublication.class);
        var receipt = client.publish(delivery,map(snapshot.get("product")),skus,publication,crmId);
        long id = delivery.taskId();
        String productId = externalId(receipt.crmProductId());
        boolean listed = skus.stream().allMatch(sku -> {
            var acknowledged = receipt.skus().get(specIdentity(sku));
            return acknowledged != null && acknowledged.listed();
        });
        if(jdbc.update("update plm_crm_listing_task set crm_product_id=?,updated_at=now() where task_id=? and lease_token=?::uuid and status='processing'",productId,id,token)!=1)return;
        // Persist the complete remote receipt before touching local SKU records. If a local
        // write fails, RECEIPT_PENDING can replay this receipt without creating CRM SKUs again.
        remoteProductAccepted(id,token,productId,receipt);
        for(var sku : skus) {
            var remote = receipt.skus().get(specIdentity(sku));
            if(remote==null) throw new CrmProductListingClient.DeliveryException(true,"CRM 暂未返回全部 SKU 的上架回执");
            remoteAccepted(id,token,sku,remote.crmSkuId(),remote.itemCode(),remote.listed());
        }
        var publishedSkus = new LinkedHashMap<String,Object>();
        for(var sku : skus) {
            long skuId = number(sku.get("internalSkuId")),specId=number(sku.get("specId"));
            long identity=specIdentity(sku);
            var remote = receipt.skus().get(identity);
            skuResult(id,token,skuId,specId,"synced",externalId(remote.crmSkuId()),remote.itemCode(),listed,"","");
            publishedSkus.put(Long.toString(identity),Map.of("phoneModelId",number(sku.get("phoneModelId")),
                    "modelName",text(sku.get("phoneModelName")),"phoneModelCode",text(sku.get("phoneModelCode")),
                    "color",text(sku.get("color")),"itemCode",remote.itemCode()));
        }
        if(!listed) {
            fail(id,token,true,"CRM_PUBLICATION_PENDING","CRM 已接收，等待商城确认发布");
            return;
        }
        int updated = jdbc.update("""
                update plm_partner_record set status='listed', version=version+1, updated_at=now(),
                   data=data||jsonb_build_object('status','listed','channel','CRM','reason','CRM 已确认上架',
                     'publishedSkus',coalesce(data->'publishedSkus','{}'::jsonb)||cast(? as jsonb))
                 where record_id=? and kind='listing' and deleted_flag=0 and version=? and status in ('not_connected','listed')
                """,encode(json,publishedSkus),number(task.get("listing_id")),number(snapshot.get("listingVersion")));
        if (updated != 1) {
            fail(id,token,false,"SOURCE_CHANGED","CRM 已确认上架，PLM 上架资料在提交期间有变更，请重新确认");
            return;
        }
        finish(id,token,false);
    }
    private static String deliveryMessage(RuntimeException failure) {
        return failure instanceof CrmProductListingClient.DeliveryException ? failure.getMessage() : "CRM 未确认接收，请核对或重试";
    }

    private void remoteProductAccepted(long taskId, String token, String crmProductId, CrmProductListingClient.PublicationReceipt receipt) {
        var payload = json.createObjectNode().put("crmProductId", crmProductId);
        if(receipt!=null){payload.put("imageStatus",receipt.imageStatus());payload.set("imageUrls",json.valueToTree(receipt.imageUrls()));}
        jdbc.update("update plm_crm_listing_task set remote_status='REMOTE_ACCEPTED',remote_receipt=coalesce(remote_receipt,'{}'::jsonb)||cast(? as jsonb),updated_at=now() where task_id=? and lease_token=?::uuid and status='processing'",
                json.createObjectNode().set("_product", payload).toString(), taskId, token);
    }

    private void remoteAccepted(long taskId, String token, Map<String,Object> sku, String crmSkuId, String itemCode,
                                boolean listed) {
        long identity = specIdentity(sku);
        var payload = json.createObjectNode().put("crmSkuId", crmSkuId)
                .put("itemCode", itemCode == null ? "" : itemCode).put("listed", listed);
        var envelope = json.createObjectNode().set(Long.toString(identity), payload);
        jdbc.update("update plm_crm_listing_task set remote_status='REMOTE_ACCEPTED',remote_receipt=coalesce(remote_receipt,'{}'::jsonb)||cast(? as jsonb),updated_at=now() where task_id=? and lease_token=?::uuid and status='processing'",
                envelope.toString(), taskId, token);
    }

    private void repairReceipts(Map<String,Object> task, Map<String,Object> snapshot, String token) {
        long id=number(task.get("task_id"));
        var receipt=map(decode(json,task.get("remote_receipt")));
        try {
            boolean publication=snapshot.containsKey("publication");
            boolean listed=true;
            var publishedSkus=new LinkedHashMap<String,Object>();
            for (var sku : maps(snapshot.get("skus"))) {
                long identity=specIdentity(sku);
                var remote=map(receipt.get(Long.toString(identity)));
                require(!remote.isEmpty(),"CRM 已接收但缺少 SKU 回执，请核对 CRM 后再重试");
                long skuId=number(sku.get("internalSkuId")),specId=number(sku.get("specId"));
                boolean remoteListed=Boolean.TRUE.equals(remote.get("listed"));
                listed&=remoteListed;
                String remoteItemCode=text(remote.get("itemCode"));
                skuResult(id,token,skuId,specId,"synced",externalId(text(remote.get("crmSkuId"))),remoteItemCode,remoteListed,"","");
                if (publication) {
                    publishedSkus.put(Long.toString(identity),Map.of("phoneModelId",number(sku.get("phoneModelId")),
                            "modelName",text(sku.get("phoneModelName")),"phoneModelCode",text(sku.get("phoneModelCode")),
                            "color",text(sku.get("color")),"itemCode",remoteItemCode));
                }
            }
            if (publication && !listed) {
                fail(id,token,true,"CRM_PUBLICATION_PENDING","CRM 已接收，等待商城确认发布");
                return;
            }
            if (publication) {
                int updated=markListingPublished(task,snapshot,publishedSkus);
                if (updated!=1) {
                    fail(id,token,false,"SOURCE_CHANGED","CRM 已确认上架，PLM 上架资料在提交期间有变更，请重新确认");
                    return;
                }
            }
            finish(id,token,false);
        } catch (RuntimeException failure) {
            fail(id,token,true,"RECEIPT_PENDING",deliveryMessage(failure));
        }
    }

    private int markListingPublished(Map<String,Object> task, Map<String,Object> snapshot,
                                     Map<String,Object> publishedSkus) {
        return jdbc.update("""
                update plm_partner_record set status='listed', version=version+1, updated_at=now(),
                   data=data||jsonb_build_object('status','listed','channel','CRM','reason','CRM 已确认上架',
                     'publishedSkus',coalesce(data->'publishedSkus','{}'::jsonb)||cast(? as jsonb))
                 where record_id=? and kind='listing' and deleted_flag=0 and version=? and status in ('not_connected','listed')
                """,encode(json,publishedSkus),number(task.get("listing_id")),number(snapshot.get("listingVersion")));
    }
    private boolean alreadyProcessed(long taskId,long specId,long skuId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("select exists(select 1 from plm_crm_listing_sku where task_id=? and (spec_id=? or (spec_id is null and internal_sku_id=?)) and (status='synced' or (status='failed' and error_code='CRM_REJECTED')))",Boolean.class,taskId,specId,skuId));
    }
    private static long specIdentity(Map<String,Object> sku) {
        long specId=number(sku.get("specId"));
        return specId>0?specId:number(sku.get("internalSkuId"));
    }
    private void skuResult(long id,String token,long sku,long specId,String status,String remote,String itemCode,boolean listed,String code,String message) {
        tx.executeWithoutResult(transaction -> saveSkuResult(id,token,sku,specId,status,remote,itemCode,listed,code,message));
    }
    private void saveSkuResult(long id,String token,long sku,long specId,String status,String remote,String itemCode,boolean listed,String code,String message) {
        jdbc.update("update plm_crm_listing_sku set status=?,crm_sku_id=coalesce(?,crm_sku_id),listing_status=case when ? then 'listed' else listing_status end,error_code=?,error_message=?,updated_at=now() where task_id=? and (spec_id=? or (spec_id is null and internal_sku_id=?)) and exists(select 1 from plm_crm_listing_task where task_id=? and lease_token=?::uuid and status='processing')",status,remote,listed,code,message,id,specId,sku,id,token);
        if("synced".equals(status)&&itemCode!=null&&!itemCode.isBlank()) {
            boolean occupied=Boolean.TRUE.equals(jdbc.queryForObject("select exists(select 1 from plm_partner_spec where code=? and spec_id<>? and deleted_flag=0)",Boolean.class,itemCode,specId));
            if(occupied)throw new ReceiptWritebackException("CRM 返回货号已被其他合作规格占用："+itemCode);
            int saved=jdbc.update("""
                    update plm_partner_spec set code=?,data=jsonb_set(coalesce(data,'{}'::jsonb),'{code}',to_jsonb(?::text),true)
                    where spec_id=? and deleted_flag=0 and coalesce(data->>'internalSkuId','0')=?
                      and record_id=(select product_id from plm_crm_listing_task where task_id=? and lease_token=?::uuid and status='processing')
                    """,itemCode,itemCode,specId,Long.toString(sku),id,token);
            if(saved!=1)throw new ReceiptWritebackException("CRM 货号已确认，但 PLM 合作规格关联已变化，请核对规格记录");
            var taskSnapshot=jdbc.queryForMap("select snapshot::text from plm_crm_listing_task where task_id=? and lease_token=?::uuid and status='processing'",id,token);
            var publication=map(decode(json,taskSnapshot.get("snapshot")).get("publication"));
            if ("PLM_DYNAMIC".equalsIgnoreCase(text(publication.get("catalogMode")))) {
                jdbc.update("""
                        update plm_partner_spec
                        set crm_item_code=?, crm_item_code_revision=?, crm_item_code_hash=?
                        where spec_id=? and deleted_flag=0 and record_id=(select product_id from plm_crm_listing_task where task_id=? and lease_token=?::uuid and status='processing')
                        """,itemCode,number(publication.get("templateRevision")),text(publication.get("templateHash")),specId,id,token);
            }
            int projected=jdbc.update("""
                    update plm_partner_record product
                    set data=jsonb_set(product.data,'{specs}',(
                        select jsonb_agg(case when value->>'id'=? then jsonb_set(value,'{code}',to_jsonb(?::text),true) else value end order by ordinal)
                        from jsonb_array_elements(coalesce(product.data->'specs','[]'::jsonb)) with ordinality as rows(value,ordinal)
                    ),true)
                    where product.record_id=(select product_id from plm_crm_listing_task where task_id=? and lease_token=?::uuid and status='processing')
                      and exists(select 1 from jsonb_array_elements(coalesce(product.data->'specs','[]'::jsonb)) spec where spec->>'id'=?)
                    """,Long.toString(specId),itemCode,id,token,Long.toString(specId));
            if(projected!=1)throw new ReceiptWritebackException("CRM 货号已确认，但合作商品规格清单已变化，请核对");
        }
    }
    private static final class ReceiptWritebackException extends CrmProductListingClient.DeliveryException {
        private ReceiptWritebackException(String message){super(false,message);}
    }
    private void sourceChanged(long id,String token) {
        fail(id,token,false,"SOURCE_CHANGED","资料或质检依据已变化，请重新确认");
    }
    private void fail(long id,String token,boolean retry,String code,String message) {
        tx.executeWithoutResult(transaction -> {
            var state=jdbc.queryForList("update plm_crm_listing_task t set status=case when ? and attempts<? then 'pending' when exists(select 1 from plm_crm_listing_sku s where s.task_id=t.task_id and s.status='synced') then 'partial' else 'failed' end,remote_status=case when t.remote_status='RECEIPT_PENDING' then 'RECEIPT_PENDING' when ? then 'REMOTE_ACCEPTED' when ? then 'CRM_REJECTED' else t.remote_status end,next_attempt_at=now()+least(900,30*attempts)*interval '1 second',error_code=?,error_message=?,lease_token=null,lease_until=null,updated_at=now() where task_id=? and lease_token=?::uuid and status='processing' returning status",retry,maxAttempts(),code.equals("CRM_UNAVAILABLE")||code.equals("RECEIPT_PENDING"),code.equals("CRM_REJECTED"),code,message,id,token);
            if(!state.isEmpty()&&!"pending".equals(state.get(0).get("status"))) {
                jdbc.update("update plm_crm_listing_sku set listing_status='listing_failed',status=case when status='synced' then status else 'failed' end,error_code=?,error_message=?,updated_at=now() where task_id=? and listing_status='listing'",code,message,id);
            }
        });
    }
    private void finish(long id,String token,boolean retry) {
        jdbc.update("update plm_crm_listing_task t set status=case when not exists(select 1 from plm_crm_listing_sku s where s.task_id=t.task_id and s.status<>'synced') then 'synced' when ? and attempts<? then 'pending' when exists(select 1 from plm_crm_listing_sku s where s.task_id=t.task_id and s.status='synced') then 'partial' else 'failed' end,remote_status=case when not exists(select 1 from plm_crm_listing_sku s where s.task_id=t.task_id and s.status<>'synced') then 'SYNCED' when t.remote_status='RECEIPT_PENDING' then 'RECEIPT_PENDING' else t.remote_status end,next_attempt_at=now()+least(900,30*attempts)*interval '1 second',error_code='',error_message='',lease_token=null,lease_until=null,updated_at=now() where task_id=? and lease_token=?::uuid and status='processing'",retry,maxAttempts(),id,token);
    }
}
