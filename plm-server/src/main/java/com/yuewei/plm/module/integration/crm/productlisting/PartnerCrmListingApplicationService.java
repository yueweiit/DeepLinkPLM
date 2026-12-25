package com.yuewei.plm.module.integration.crm.productlisting;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuewei.plm.module.integration.crm.catalog.CrmCatalogProperties;
import com.yuewei.plm.module.partner.PartnerOperationsAccess;
import com.yuewei.plm.module.partner.PartnerStore;
import com.yuewei.plm.module.pilot.PilotAccessService;
import java.util.*;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static com.yuewei.plm.module.partner.PartnerValues.*;

@Service
@RequiredArgsConstructor
public class PartnerCrmListingApplicationService {
    private final PartnerCrmListingSnapshotFactory snapshots;
    private final PartnerStore store;
    private final PartnerOperationsAccess permissions;
    private final PilotAccessService access;
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final CrmCatalogProperties catalogProperties;
    private final List<CrmProductListingClient> clients;

    public Map<String,Object> capabilities() {
        access.requireDomesticView();
        access.requirePermission("partner:view");
        boolean enabled = catalogProperties.isEnabled();
        boolean authorized = access.hasPermission("partner:listing") && access.hasPermission("partner:listing:crm-push");
        boolean ready = clients.size() == 1 && clients.get(0).ready();
        String reason = !authorized ? "未获 CRM 外发权限"
                : !enabled ? "CRM 商品同步尚未启用" : !ready ? "请配置 CRM 连接和商品图片访问地址" : "";
        return Map.of("enabled", enabled, "adapterReady", ready, "authorized", authorized,
                "canSubmit", authorized && enabled && ready, "reason", reason);
    }

    @Transactional(readOnly=true, isolation=org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public Map<String,Object> options(long id) {
        var out=snapshots.options(id,false);out.putAll(capabilities());out.put("sync",sync(id));return out;
    }

    private void requirePush() {
        permissions.sales("listing");access.requirePermission("partner:listing:crm-push");
        var capability=capabilities();require(Boolean.TRUE.equals(capability.get("canSubmit")),text(capability.get("reason")));
    }

    public JsonNode catalog() {
        requirePush();
        return callCrm(() -> clients.get(0).catalog());
    }

    public JsonNode candidates(long id, String keyword, int page) {
        publicationProduct(id);
        require(keyword.length()<=255&&page>0,"CRM 商品查询条件无效");
        return callCrm(() -> clients.get(0).candidates(keyword.strip(), page));
    }

    public Map<String,Object> publicationTarget(long id,String crmProductId,String productSeriesId,String productName) {
        long product = publicationProduct(id);
        require(crmProductId.length()<=32&&productSeriesId.length()<=32&&productName.length()<=255,"CRM 商品参数无效");
        CrmListingPublication.Target selection = null;
        if(!crmProductId.isBlank()||!productSeriesId.isBlank()||!productName.isBlank()) {
            selection = new CrmListingPublication.Target(required(crmProductId,"CRM 商品"),
                    required(productSeriesId,"CRM 商品系列"),required(productName,"CRM 商品名称"));
        }
        var target = selection;
        return callCrm(() -> clients.get(0).publicationTarget(product,target));
    }

    private long publicationProduct(long id) {
        requirePush();
        var listing = store.load(id,"listing",false);
        return number(store.load(number(listing.get("productId")),"product",false).get("id"));
    }

    private static <T> T callCrm(Supplier<T> call) {
        try { return call.get(); }
        catch(CrmProductListingClient.DeliveryException e) { throw invalid(e.getMessage()); }
    }

    @Transactional
    public Map<String,Object> submit(String requestId,List<Map<String,Object>> items) {
        requirePush();require(items!=null&&!items.isEmpty()&&items.size()<=20,"每次请选择1至20条上架记录");
        var normalized=new ArrayList<Map<String,Object>>();var seen=new HashSet<Long>();
        for(var item:items) {
            long id=number(item.get("listingId"));require(id>0&&seen.add(id),"上架记录重复或无效");
            var specIds=phoneIds(item.get("specIds"));
            var legacySkuIds=phoneIds(item.get("internalSkuIds"));
            if(specIds.isEmpty()&&!legacySkuIds.isEmpty()) {
                var current=maps(snapshots.options(id,false).get("skus"));
                specIds=current.stream().filter(s->legacySkuIds.contains(number(s.get("internalSkuId"))))
                        .map(s->number(s.get("specId"))).filter(value->value>0).distinct().toList();
            }
            require(!specIds.isEmpty(),"请明确选择本次推送的合作规格");
            var selection = new LinkedHashMap<String,Object>(Map.of("listingId",id,"snapshotVersion",required(item.get("snapshotVersion"),"资料版本"),"specIds",specIds));
            if(item.get("publication") instanceof CrmListingPublication publication) {
                require(publication.skus().keySet().equals(new HashSet<>(specIds)),"请逐项核对本次所选合作规格的上架资料");
                if ("PLM_DYNAMIC".equalsIgnoreCase(text(publication.catalogMode()))) {
                    var currentOptions = snapshots.options(id, false);
                    var frozen = map(currentOptions.get("plmTemplate"));
                    require(!frozen.isEmpty(), "当前合作产品没有可用的 PLM 动态规格模板");
                    require(text(publication.templateId()).equals(text(frozen.get("id")))
                            && publication.templateRevision() == (int) number(frozen.get("revision")),
                            "PLM 规格模板已变化，请重新载入");
                    require(text(publication.templateHash()).equals(text(currentOptions.get("templateHash"))),
                            "PLM 规格模板内容已变化，请重新载入");
                    require(CrmListingDigest.of(json, publication.templateDefinition())
                                    .equals(CrmListingDigest.of(json, dynamicTemplateDefinition(frozen))),
                            "PLM 规格模板定义与版本摘要不一致，请重新载入");
                    require(CrmListingDigest.of(json, publication.codingRule())
                                    .equals(CrmListingDigest.of(json, map(frozen.get("codingRule")))),
                            "PLM 编码规则与版本摘要不一致，请重新载入");
                    for (long specId : specIds) {
                        var candidate = maps(currentOptions.get("skus")).stream()
                                .filter(s -> number(s.get("specId")) == specId).findFirst().orElseThrow();
                        var supplied = publication.skus().get(specId);
                        require(supplied != null && text(supplied.itemCode()).equals(text(candidate.get("itemCode"))),
                                "PLM 货号已变化，请重新载入并确认");
                    }
                }
                selection.put("publication",publication);
            }
            normalized.add(selection);
        }
        normalized.sort(Comparator.comparingLong(i->number(i.get("listingId"))));
        String hash=CrmListingDigest.of(json,Map.of("operation","submit","items",normalized));
        var replay=replay(requestId,hash);if(replay!=null)return replay;
        var tasks=new ArrayList<Long>();
        for(var item:normalized) {
            long id=number(item.get("listingId"));var current=snapshots.options(id,true);
            require(text(current.get("snapshotVersion")).equals(text(item.get("snapshotVersion"))),"上架资料已变化，请重新载入并核对 SKU");
            require(((List<?>)current.get("reasons")).isEmpty(),"商品资料不满足推送条件："+current.get("reasons"));
            boolean publishing = item.containsKey("publication");
            long productId = number(map(current.get("product")).get("productId"));
            require(!Boolean.TRUE.equals(jdbc.queryForObject("select exists(select 1 from plm_crm_listing_task where product_id=? and status in ('pending','processing'))",Boolean.class,productId)),"该合作商品已有待处理的 CRM 任务");
            if(!publishing) {
                require(!Boolean.TRUE.equals(jdbc.queryForObject("select exists(select 1 from plm_crm_listing_task where listing_id=? and snapshot_version=?)",Boolean.class,id,current.get("snapshotVersion"))),"本记录已有任务，请查看结果或重试失败任务");
            }
            var chosen=phoneIds(item.get("specIds"));var skus=new ArrayList<Map<String,Object>>();
            var published = phoneIds(current.get("publishedSpecIds"));
            for(long specId:chosen) {
                var candidate=maps(current.get("skus")).stream().filter(s->number(s.get("specId"))==specId).findFirst().orElseThrow(()->invalid("合作规格不属于本次已确认的上架范围"));
                require(Boolean.TRUE.equals(candidate.get("eligible")),text(candidate.get("reason")));
                require(!published.contains(specId),"选择的规格已通过本记录上架，请勾选尚未上架的规格");
                if(!publishing)require(number(candidate.get("internalSkuId"))>0,"尚未关联正式 SKU 的合作规格请使用一键上架 CRM");
                skus.add(candidate);
            }
            var snapshot=new LinkedHashMap<String,Object>(Map.of("product",current.get("product"),"skus",skus,"listingId",id,"listingVersion",current.get("listingVersion"),"productVersion",current.get("productVersion"),"snapshotVersion",current.get("snapshotVersion")));
            if(publishing) snapshot.put("publication",item.get("publication"));
            long task=jdbc.queryForObject("insert into plm_crm_listing_task(listing_id,product_id,snapshot_version,snapshot,created_by) values(?,?,?,?::jsonb,?) returning task_id",Long.class,id,productId,current.get("snapshotVersion"),encode(json,snapshot),access.actorId());
            for(long specId:chosen) {
                var candidate=skus.stream().filter(s->number(s.get("specId"))==specId).findFirst().orElseThrow();
                long internalSkuId=number(candidate.get("internalSkuId"));
                jdbc.update("insert into plm_crm_listing_sku(task_id,spec_id,internal_sku_id,listing_status) values(?,?,?,?)",task,specId,internalSkuId>0?internalSkuId:null,publishing?"listing":"not_listed");
            }
            store.event(id,publishing?"crm_listing_publish":"crm_listing_push",Map.of("taskId",task,"specIds",chosen,"snapshotVersion",current.get("snapshotVersion")),requestId);
            tasks.add(task);
        }
        remember(requestId,hash,tasks);return Map.of("taskIds",tasks,"status","pending");
    }

    private Map<String,Object> dynamicTemplateDefinition(Map<String,Object> frozen) {
        var definition = map(frozen.get("definition"));
        var out = new LinkedHashMap<String,Object>();
        out.put("id", text(frozen.get("id")));
        out.put("kind", "SPEC_TEMPLATE");
        out.put("name", text(frozen.get("name")));
        out.put("nameEn", text(frozen.get("nameEn")));
        out.put("nameEs", text(frozen.get("nameEs")));
        out.put("revision", (int) number(frozen.get("revision")));
        out.put("active", true);
        out.put("mode", "PLM_DYNAMIC");
        out.put("templateOrigin", "PLM");
        out.put("codeGeneration", "PLM_SUPPLIED");
        out.put("codingMode", "NONE");
        out.put("legacyPhone", false);
        out.put("legacyCombo", false);
        out.put("fields", definition.getOrDefault("fields", List.of()));
        out.put("sales", map(frozen.get("sales")));
        return out;
    }

    private Map<String,Object> replay(String requestId,String hash) {
        require(requestId!=null&&requestId.matches("[A-Za-z0-9_-]{8,80}"),"提交标识无效");
        jdbc.queryForList("select pg_advisory_xact_lock(hashtextextended(?,0))","crm-listing:"+access.actorId()+":"+requestId);
        var rows=jdbc.queryForList("select request_hash,task_ids::text from plm_crm_listing_request where actor_id=? and request_id=?",access.actorId(),requestId);
        if(rows.isEmpty())return null;var row=rows.get(0);require(hash.equals(text(row.get("request_hash"))),"提交标识已用于其他内容");
        var ids=phoneIds(decode(json,"{\"ids\":"+row.get("task_ids")+"}").get("ids"));
        for(long task:ids) {
            var saved=jdbc.queryForMap("select listing_id,product_id,snapshot::text from plm_crm_listing_task where task_id=?",task);
            store.load(number(saved.get("listing_id")),"listing",false);store.load(number(saved.get("product_id")),"product",false);
            for(var sku:maps(decode(json,saved.get("snapshot")).get("skus")))if(number(sku.get("internalSkuId"))>0)access.requireProduct(number(sku.get("internalSkuId")));
        }
        return Map.of("taskIds",ids,"replayed",true);
    }
    private void remember(String requestId,String hash,List<Long> tasks) {
        jdbc.update("insert into plm_crm_listing_request(actor_id,request_id,request_hash,task_ids) values(?,?,?,?::jsonb)",access.actorId(),requestId,hash,encode(json,tasks));
    }

    public Map<String,Object> sync(long id) {
        var listing=store.load(id,"listing",false);store.load(number(listing.get("productId")),"product",false);
        var tasks=jdbc.queryForList("select task_id as \"taskId\",status,remote_status as \"remoteStatus\",remote_receipt as \"remoteReceipt\",crm_product_id as \"crmProductId\",jsonb_exists(snapshot,'publication') as \"publishing\",attempts,error_code as \"errorCode\",error_message as \"errorMessage\",updated_at as \"updatedAt\" from plm_crm_listing_task where listing_id=? order by task_id desc limit 1",id);
        if(tasks.isEmpty())return Map.of("listingId",id,"status","not_submitted","skus",List.of());
        var out=tasks.get(0);out.put("listingId",id);
        for(var sku:jdbc.queryForList("select internal_sku_id from plm_crm_listing_sku where task_id=? and internal_sku_id is not null",number(out.get("taskId"))))access.requireProduct(number(sku.get("internal_sku_id")));
        out.put("skus",jdbc.queryForList("select spec_id as \"specId\",internal_sku_id as \"internalSkuId\",status,listing_status as \"listingStatus\",crm_sku_id as \"crmSkuId\",error_code as \"errorCode\",error_message as \"errorMessage\" from plm_crm_listing_sku where task_id=? order by coalesce(spec_id,internal_sku_id)",number(out.get("taskId"))));return out;
    }

    @Transactional
    public Map<String,Object> retry(long id,long taskId,String requestId) {
        requirePush();String hash=CrmListingDigest.of(json,Map.of("operation","retry","listingId",id,"taskId",taskId));
        var repeated=replay(requestId,hash);if(repeated!=null)return repeated;
        // Load the listing separately so receipt repair remains authorized even when
        // the frozen task's source data has since been edited.
        store.load(id,"listing",false);
        var rows=jdbc.queryForList("select task_id,status,remote_status,snapshot_version,jsonb_exists(snapshot,'publication') as publishing from plm_crm_listing_task where listing_id=? order by task_id desc limit 1 for update",id);
        require(rows.size()==1&&number(rows.get(0).get("task_id"))==taskId,"任务已变化，请刷新同步结果");var task=rows.get(0);
        require(Set.of("failed","partial").contains(text(task.get("status"))) || "RECEIPT_PENDING".equals(text(task.get("remote_status"))),"只能重试失败或部分失败任务");
        if ("RECEIPT_PENDING".equals(text(task.get("remote_status")))) {
            require(Boolean.TRUE.equals(jdbc.queryForObject("select remote_receipt is not null and remote_receipt<>'{}'::jsonb from plm_crm_listing_task where task_id=?",Boolean.class,taskId)),
                    "CRM 已接受但缺少可修复的回执，请先核对 CRM 结果");
            require(!Boolean.TRUE.equals(jdbc.queryForObject("select exists(select 1 from plm_crm_listing_task where product_id=(select product_id from plm_crm_listing_task where task_id=?) and task_id<>? and status in ('pending','processing'))",Boolean.class,taskId,taskId)),
                    "该合作商品已有其他待处理的 CRM 任务");
            // Keep the original snapshot and remote receipt. The worker will only
            // repair PLM rows using those identities and will never call CRM again.
            jdbc.update("update plm_crm_listing_sku set status='pending',error_code='',error_message='' where task_id=?",taskId);
            jdbc.update("update plm_crm_listing_task set status='pending',attempts=0,next_attempt_at=now(),error_code='',error_message='',lease_token=null,lease_until=null,updated_at=now() where task_id=?",taskId);
            store.event(id,"crm_listing_receipt_repair",Map.of("taskId",taskId),requestId);remember(requestId,hash,List.of(taskId));
            return Map.of("taskIds",List.of(taskId),"status","pending","mode","RECEIPT_REPAIR");
        }
        var current=snapshots.options(id,true);
        require(text(task.get("snapshot_version")).equals(text(current.get("snapshotVersion")))&&((List<?>)current.get("reasons")).isEmpty(),"资料或资格已变化，请重新核对后创建新推送");
        require(!Boolean.TRUE.equals(jdbc.queryForObject("select exists(select 1 from plm_crm_listing_task where product_id=? and status in ('pending','processing'))",Boolean.class,number(map(current.get("product")).get("productId")))),"该合作商品已有待处理的 CRM 任务");
        var selected=jdbc.queryForList("select spec_id,internal_sku_id from plm_crm_listing_sku where task_id=?",taskId);
        for(var sku:selected)require(maps(current.get("skus")).stream().anyMatch(s->
                (number(sku.get("spec_id"))>0?number(s.get("specId"))==number(sku.get("spec_id")):number(s.get("internalSkuId"))==number(sku.get("internal_sku_id")))
                        &&Boolean.TRUE.equals(s.get("eligible"))),"原任务合作规格已不可推送");
        jdbc.update("update plm_crm_listing_sku set status='pending',error_code='',error_message='' where task_id=? and status<>'synced'",taskId);
        if(Boolean.TRUE.equals(task.get("publishing"))) jdbc.update("update plm_crm_listing_sku set listing_status='listing' where task_id=? and listing_status<>'listed'",taskId);
        jdbc.update("update plm_crm_listing_task set status='pending',attempts=0,next_attempt_at=now(),error_code='',error_message='',lease_token=null,lease_until=null,updated_at=now() where task_id=?",taskId);
        store.event(id,"crm_listing_retry",Map.of("taskId",taskId),requestId);remember(requestId,hash,List.of(taskId));return Map.of("taskIds",List.of(taskId),"status","pending");
    }
}
