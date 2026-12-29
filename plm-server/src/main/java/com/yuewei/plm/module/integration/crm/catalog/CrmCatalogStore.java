package com.yuewei.plm.module.integration.crm.catalog;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import static com.yuewei.plm.module.integration.crm.catalog.CrmCatalogData.invalid;

@Component
@RequiredArgsConstructor
class CrmCatalogStore {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    record Job(long id, long productId, String action, ObjectNode payload, String step, int attempts, UUID token) {}
    record ProductLink(String crmProductId, String seriesId, JsonNode catalog) {}
    record PairingScope(String primaryCrmProductId, List<String> relatedCrmProductIds) {}
    record PendingModel(long productId, long phoneId, long revision) {}
    record Style(long id, String externalId, String segment) {}

    ProductLink product(long id) {
        return jdbc.query("""
                select crm_product_id,crm_series_id,catalog::text from plm_crm_catalog_product where product_id=?
                """, (rs, n) -> new ProductLink(rs.getString(1), rs.getString(2), read(rs.getString(3))), id)
                .stream().findFirst().orElse(null);
    }

    void rememberProduct(long id, String crmProduct, String series, JsonNode catalog) {
        int saved = jdbc.update("""
                insert into plm_crm_catalog_product(product_id,crm_product_id,crm_series_id,catalog)
                values(?,?,?,?::jsonb)
                on conflict(product_id) do update set catalog=plm_crm_catalog_product.catalog || excluded.catalog,updated_at=now()
                where plm_crm_catalog_product.crm_product_id=excluded.crm_product_id
                  and plm_crm_catalog_product.crm_series_id=excluded.crm_series_id
                """, id, crmProduct, series, write(catalog));
        if (saved != 1) throw invalid("CRM 商品身份已变化，请核对已有商品绑定");
    }

    PairingScope pairingScope(long product) {
        var rows = jdbc.queryForList("""
                select crm_product_id,scope_kind,mapping_status
                from plm_crm_catalog_product_scope where product_id=? and mapping_status='ACTIVE'
                order by case when scope_kind='PRIMARY' then 0 else 1 end,crm_product_id
                """, product);
        String primary = "";
        var related = new java.util.ArrayList<String>();
        for (var row : rows) {
            String id = Objects.toString(row.get("crm_product_id"), "");
            String kind = Objects.toString(row.get("scope_kind"), "");
            if ("PRIMARY".equals(kind) && "ACTIVE".equals(Objects.toString(row.get("mapping_status"), ""))) primary = id;
            else if ("RELATED".equals(kind) && "ACTIVE".equals(Objects.toString(row.get("mapping_status"), ""))) related.add(id);
        }
        return new PairingScope(primary, List.copyOf(related));
    }

    void lockProduct(long productId) {
        jdbc.queryForList("select pg_advisory_xact_lock(hashtextextended(?,0))", "crm-catalog:" + productId);
    }

    @Transactional
    long enqueue(long product, String request, String action, ObjectNode payload, Long actor) {
        lockProduct(product);
        var prior = jdbc.queryForList("""
                select job_id, action, payload= ?::jsonb as \"samePayload\" from plm_crm_catalog_job where product_id=? and request_id=?
                """, write(payload), product, request);
        if (!prior.isEmpty()) {
            var row = prior.get(0);
            if (!action.equals(row.get("action")) || !Boolean.TRUE.equals(row.get("samePayload"))) {
                throw invalid("当前提交编号已用于其他同步内容");
            }
            return ((Number) row.get("job_id")).longValue();
        }
        if (hasActive(product)) throw invalid("此商品已有同步任务，完成后可继续提交");
        return jdbc.queryForObject("""
                insert into plm_crm_catalog_job(product_id,request_id,action,payload,created_by)
                values (?,?,?,?::jsonb,?) returning job_id
                """, Long.class, product, request, action, write(payload), actor);
    }

    boolean hasActive(long product) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                select exists(select 1 from plm_crm_catalog_job where product_id=? and state in ('pending','running'))
                """, Boolean.class, product));
    }

    @Transactional
    void retry(long product, long job, long actor) {
        lockProduct(product);
        if (hasActive(product)) throw invalid("此商品已有同步任务");
        var count = jdbc.update("""
                update plm_crm_catalog_job j set state='pending',created_by=?,available_at=now(),attempts=0,
                  lease_token=null,lease_until=null,error_message=null,updated_at=now()
                where product_id=? and job_id=? and state='failed' and not exists(
                  select 1 from plm_crm_catalog_job later where later.product_id=j.product_id and later.job_id>j.job_id
                    and (case when j.action in ('MOLD_STATUS','SKU_PAIRING') then j.action=later.action
                              else later.action not in ('MOLD_STATUS','SKU_PAIRING') end))
                """, actor, product, job);
        if (count != 1) throw invalid("请重试此商品的最新失败任务");
    }

    ObjectNode retryPayload(long product, long job) {
        return jdbc.query("""
                select payload::text,action from plm_crm_catalog_job where product_id=? and job_id=?
                """, (rs,n) -> ((ObjectNode) read(rs.getString(1))).put("taskAction",rs.getString(2)), product, job)
                .stream().findFirst().orElseThrow(() -> invalid("同步任务不存在"));
    }

    Job claim() {
        UUID token = UUID.randomUUID();
        return jdbc.query("""
                update plm_crm_catalog_job j set state='running',attempts=attempts+1,lease_token=?,
                    lease_until=now()+interval '3 minutes',updated_at=now()
                where j.job_id=(select job_id from plm_crm_catalog_job
                    where (state='pending' and available_at<=now()) or (state='running' and lease_until<now())
                    order by available_at,job_id limit 1 for update skip locked)
                returning job_id,product_id,action,payload::text,step,attempts
                """, (rs,n) -> new Job(rs.getLong(1),rs.getLong(2),rs.getString(3),
                (ObjectNode) read(rs.getString(4)),rs.getString(5),rs.getInt(6),token), token)
                .stream().findFirst().orElse(null);
    }

    Map<String,Object> approvalJobStatus(long product,long jobId) {
        return jdbc.queryForList("""
                select job_id as "jobId",action,state,step,error_message as "errorMessage",updated_at as "updatedAt"
                  from plm_crm_catalog_job
                 where product_id=? and job_id=? and action='APPROVAL_MOLD_STATUS'
                """,product,jobId).stream().findFirst().orElse(null);
    }

    @Transactional
    void retryApprovalJobFromConnector(long product,long jobId) {
        lockProduct(product);
        if(hasActive(product))throw invalid("商品的其他 CRM 同步任务仍在执行");
        int updated=jdbc.update("""
                update plm_crm_catalog_job set state='pending',available_at=now(),attempts=0,lease_token=null,
                    lease_until=null,error_message=null,updated_at=now()
                 where product_id=? and job_id=? and action='APPROVAL_MOLD_STATUS' and state='failed'
                """,product,jobId);
        if(updated!=1)throw invalid("CRM 开模状态任务不能重试，请查看当前任务状态");
    }

    void progress(Job job, String step) {
        int updated = jdbc.update("""
                update plm_crm_catalog_job set step=?,lease_until=now()+interval '3 minutes',updated_at=now()
                where job_id=? and state='running' and lease_token=?
                """, step, job.id(), job.token());
        if (updated != 1) throw invalid("同步任务已由其他执行器接管");
    }

    void complete(Job job, JsonNode result, boolean synced) {
        var summary = json.createObjectNode();
        for (String key : List.of("acceptance","syncStatus","publication","errors","sellabilityErrors","traceIds")) {
            if (result.has(key)) summary.set(key,result.get(key));
        }
        jdbc.update("""
                update plm_crm_catalog_job set state=?,step=?,result=?::jsonb,
                    error_message=?,lease_token=null,lease_until=null,updated_at=now()
                where job_id=? and lease_token=?
                """, synced ? "done" : "failed", synced ? "complete" : "shop",
                write(summary), synced ? null : "CRM 已保存，Shop 同步尚未确认", job.id(), job.token());
    }

    @Transactional
    void withPairingSkuLock(Runnable lockSnapshot, Runnable operation) {
        lockSnapshot.run();
        operation.run();
    }

    @Transactional
    void completePairing(Job job, JsonNode result, List<CrmSkuPairing.Receipt> receipts,
                         boolean snapshotMatches) {
        int updated = jdbc.update("""
                update plm_crm_catalog_job set state='done',step='complete',result=?::jsonb,error_message=null,
                    lease_token=null,lease_until=null,updated_at=now() where job_id=? and state='running' and lease_token=?
                """, write(result), job.id(), job.token());
        if (updated != 1) throw invalid("配对任务已由其他执行器接管");
        String primaryProductId = CrmCatalogReceipt.required(result, "crmProductId");
        rememberProduct(job.productId(), primaryProductId,
                CrmCatalogReceipt.required(result, "productSeriesId"), json.createObjectNode());
        confirmPairingScope(job.productId(), primaryProductId, "PRIMARY");
        result.path("relatedCrmProductIds").forEach(related -> confirmPairingScope(job.productId(), related.asText(), "RELATED"));
        for (var row : receipts) {
            long skuId = Long.parseLong(row.externalSkuId());
            ordinary(job.productId(), skuId);
            int saved = jdbc.update("""
                    update plm_crm_catalog_sku set crm_sku_id=?,crm_item_code=?,paired_item_code=?
                    where product_id=? and external_sku_id=? and local_sku_id=?
                    """, row.primarySkuId(), row.itemCode(), row.itemCode(), job.productId(), row.externalSkuId(), skuId);
            if (saved != 1) throw invalid("PLM 的成品绑定已变化，请核对 " + row.itemCode());
            var retainedRelated = new HashSet<>(row.relatedSkuIds());
            var existingRelated = jdbc.queryForList("""
                    select crm_sku_id from plm_crm_catalog_sku_pairing
                    where product_id=? and external_sku_id=? and role='RELATED' and mapping_status='ACTIVE'
                    """, String.class, job.productId(), row.externalSkuId());
            for (String previous : existingRelated) {
                if (!retainedRelated.contains(previous)) {
                    jdbc.update("""
                            update plm_crm_catalog_sku_pairing
                            set mapping_status='REVIEW_REQUIRED',mapping_reason='本次确认未保留该附加 CRM SKU',updated_at=now()
                            where product_id=? and external_sku_id=? and crm_sku_id=? and role='RELATED' and mapping_status='ACTIVE'
                            """, job.productId(), row.externalSkuId(), previous);
                }
            }
            reviewOtherPrimaryPairings(job.productId(), row.externalSkuId(), row.primarySkuId());
            reviewRelatedPairingBeforePromotion(job.productId(), row.externalSkuId(), row.primarySkuId());
            promoteRelatedPairing(job.productId(), row.externalSkuId(), row.primarySkuId());
            confirmSkuPairing(job.productId(), row.externalSkuId(), row.primarySkuId(), "PRIMARY");
            for (String related : row.relatedSkuIds()) {
                demoteReviewedPrimaryPairing(job.productId(), row.externalSkuId(), related);
                confirmSkuPairing(job.productId(), row.externalSkuId(), related, "RELATED");
            }
            if (!snapshotMatches) {
                markPairingForReview(job.productId(), row.externalSkuId(), row.primarySkuId());
                for (String related : row.relatedSkuIds()) {
                    markPairingForReview(job.productId(), row.externalSkuId(), related);
                }
            }
        }
    }

    private void markPairingForReview(long product, String externalSkuId, String crmSkuId) {
        jdbc.update("""
                update plm_crm_catalog_sku_pairing
                set mapping_status='REVIEW_REQUIRED',
                    mapping_reason='PLM SKU 在 CRM 确认配对后已变化，需重新核对',
                    updated_at=now()
                where product_id=? and external_sku_id=? and crm_sku_id=? and mapping_status='ACTIVE'
                """, product, externalSkuId, crmSkuId);
    }

    private void reviewOtherPrimaryPairings(long product, String externalSkuId, String primarySkuId) {
        jdbc.update("""
                update plm_crm_catalog_sku_pairing
                set mapping_status='REVIEW_REQUIRED',
                    mapping_reason='主 CRM SKU 已更正，旧主绑定待核对',
                    updated_at=now()
                where product_id=? and external_sku_id=? and role='PRIMARY'
                  and crm_sku_id<>? and mapping_status='ACTIVE'
                """, product, externalSkuId, primarySkuId);
    }

    private void reviewRelatedPairingBeforePromotion(long product, String externalSkuId, String primarySkuId) {
        jdbc.update("""
                update plm_crm_catalog_sku_pairing
                set mapping_status='REVIEW_REQUIRED',
                    mapping_reason='附加 CRM SKU 已调整为主绑定，旧附加关系待核对',
                    updated_at=now()
                where product_id=? and external_sku_id=? and crm_sku_id=?
                  and role='RELATED' and mapping_status='ACTIVE'
                """, product, externalSkuId, primarySkuId);
    }

    private void promoteRelatedPairing(long product, String externalSkuId, String primarySkuId) {
        jdbc.update("""
                update plm_crm_catalog_sku_pairing
                set role='PRIMARY',mapping_status='ACTIVE',mapping_reason=null,updated_at=now()
                where product_id=? and external_sku_id=? and crm_sku_id=?
                  and role='RELATED' and mapping_status='REVIEW_REQUIRED'
                """, product, externalSkuId, primarySkuId);
    }

    private void demoteReviewedPrimaryPairing(long product, String externalSkuId, String relatedSkuId) {
        jdbc.update("""
                update plm_crm_catalog_sku_pairing
                set role='RELATED',mapping_status='ACTIVE',mapping_reason=null,updated_at=now()
                where product_id=? and external_sku_id=? and crm_sku_id=?
                  and role='PRIMARY' and mapping_status='REVIEW_REQUIRED'
                """, product, externalSkuId, relatedSkuId);
    }

    void rememberScope(long product, String crmProduct, String role) {
        if (crmProduct == null || crmProduct.isBlank()) throw invalid("CRM 商品配对范围不完整");
        jdbc.update("""
                insert into plm_crm_catalog_product_scope(product_id,crm_product_id,scope_kind)
                values(?,?,?) on conflict(product_id,crm_product_id) do nothing
                """, product, crmProduct, role);
        var current = jdbc.queryForList("""
                select scope_kind,mapping_status from plm_crm_catalog_product_scope
                where product_id=? and crm_product_id=? for update
                """, product, crmProduct);
        if (current.size() != 1 || !role.equals(current.get(0).get("scope_kind"))
                || !"ACTIVE".equals(current.get(0).get("mapping_status"))) {
            throw invalid("CRM 商品配对范围已暂停、排除或发生变化");
        }
    }

    private void confirmPairingScope(long product, String crmProduct, String role) {
        if (crmProduct == null || crmProduct.isBlank()) throw invalid("CRM 商品配对范围不完整");
        jdbc.update("""
                insert into plm_crm_catalog_product_scope(product_id,crm_product_id,scope_kind)
                values(?,?,?) on conflict(product_id,crm_product_id) do nothing
                """, product, crmProduct, role);
        var current = jdbc.queryForList("""
                select scope_kind,mapping_status from plm_crm_catalog_product_scope
                where product_id=? and crm_product_id=? for update
                """, product, crmProduct);
        if (current.size() != 1) throw invalid("CRM 商品配对范围已变化，请重新核对");
        String currentRole = Objects.toString(current.get(0).get("scope_kind"), "");
        String status = Objects.toString(current.get(0).get("mapping_status"), "");
        if (role.equals(currentRole) && "ACTIVE".equals(status)) return;
        boolean explicitlyReviewedRelatedScope = "RELATED".equals(role) && "REVIEW_REQUIRED".equals(status)
                && Set.of("PRIMARY", "RELATED").contains(currentRole);
        if (!explicitlyReviewedRelatedScope) throw invalid("CRM 商品配对范围已暂停、排除或发生变化");
        int updated = jdbc.update("""
                update plm_crm_catalog_product_scope
                set scope_kind='RELATED',mapping_status='ACTIVE',mapping_reason=null,updated_at=now()
                where product_id=? and crm_product_id=? and scope_kind=? and mapping_status='REVIEW_REQUIRED'
                """, product, crmProduct, currentRole);
        if (updated != 1) throw invalid("CRM 商品配对范围已变化，请重新核对");
    }

    void rememberSkuPairing(long product, String externalSkuId, String crmSkuId, String role) {
        jdbc.update("""
                insert into plm_crm_catalog_sku_pairing(product_id,external_sku_id,crm_sku_id,role)
                values(?,?,?,?) on conflict(product_id,external_sku_id,crm_sku_id) do nothing
                """, product, externalSkuId, crmSkuId, role);
        var current = jdbc.queryForList("""
                select role,mapping_status from plm_crm_catalog_sku_pairing
                where product_id=? and external_sku_id=? and crm_sku_id=? for update
                """, product, externalSkuId, crmSkuId);
        if (current.size() != 1 || !role.equals(current.get(0).get("role"))
                || !"ACTIVE".equals(current.get(0).get("mapping_status"))) {
            throw invalid("CRM SKU 配对已暂停、排除或发生变化");
        }
    }

    void confirmSkuPairing(long product, String externalSkuId, String crmSkuId, String role) {
        jdbc.update("""
                insert into plm_crm_catalog_sku_pairing(product_id,external_sku_id,crm_sku_id,role)
                values(?,?,?,?)
                on conflict(product_id,external_sku_id,crm_sku_id) do update
                set mapping_status='ACTIVE',mapping_reason=null,updated_at=now()
                where plm_crm_catalog_sku_pairing.role=excluded.role
                  and plm_crm_catalog_sku_pairing.mapping_status in ('SUSPENDED','REVIEW_REQUIRED','EXCLUDED')
                """, product, externalSkuId, crmSkuId, role);
        var current = jdbc.queryForList("""
                select role,mapping_status from plm_crm_catalog_sku_pairing
                where product_id=? and external_sku_id=? and crm_sku_id=? for update
                """, product, externalSkuId, crmSkuId);
        if (current.size() != 1 || !role.equals(current.get(0).get("role"))
                || !"ACTIVE".equals(current.get(0).get("mapping_status"))) {
            throw invalid("CRM SKU 配对已暂停、排除或发生变化");
        }
    }

    void fail(Job job, String message, boolean retryable) {
        boolean retry = retryable && job.attempts() < 4;
        jdbc.update("""
                update plm_crm_catalog_job set state=?,error_message=?, lease_token=null,lease_until=null,
                    available_at=now()+make_interval(secs=>?),updated_at=now()
                where job_id=? and lease_token=?
                """, retry ? "pending" : "failed", message, retry ? job.attempts()*15 : 0, job.id(), job.token());
        if (!retry && "MODEL".equals(job.action())) finishModel(job, message);
    }

    void waitForSkuWriter(Job job, String message) {
        jdbc.update("""
                update plm_crm_catalog_job set state='pending',error_message=?,lease_token=null,
                    lease_until=null,attempts=greatest(attempts-1,0),available_at=now()+interval '15 seconds',updated_at=now()
                where job_id=? and lease_token=?
                """, message, job.id(), job.token());
    }

    void finishModel(Job job, String error) {
        long phone = job.payload().path("phoneId").asLong();
        long revision = job.payload().path("revision").asLong();
        jdbc.update("""
                update plm_crm_catalog_model set processed_revision=case when ? then greatest(processed_revision,?) else processed_revision end,
                    blocked_revision=case when ? then greatest(blocked_revision,?) else blocked_revision end,
                    error_message=case when revision=? then ? else error_message end,updated_at=now()
                where product_id=? and phone_model_id=?
                """, error == null, revision, error != null, revision, revision, error, job.productId(), phone);
    }

    List<PendingModel> modelsToSync() {
        return jdbc.query("""
                select m.product_id,m.phone_model_id,m.revision
                from plm_crm_catalog_model m join plm_crm_catalog_product c on c.product_id=m.product_id
                join plm_product p on p.product_id=m.product_id and p.deleted_flag=0 and p.master_data_status='active'
                where m.revision>greatest(m.processed_revision,m.blocked_revision)
                  and exists(select 1 from plm_product s join plm_product v on v.product_id=s.parent_product_id
                    where (case when v.product_type='product_line' then v.product_id else v.parent_product_id end)=m.product_id
                      and coalesce(s.phone_model_member_id,v.phone_model_member_id)=m.phone_model_id
                      and nullif(btrim(s.finished_product_code),'') is not null
                      and ((s.product_type='sku' and s.status='released') or (s.status='archived' and %s))
                      and s.master_data_status='active' and s.deleted_flag=0)
                  and not exists(select 1 from plm_crm_catalog_job j where j.product_id=m.product_id and j.state in ('pending','running'))
                order by m.updated_at limit 10
                """.formatted(com.yuewei.plm.module.moldreference.PhoneProductEvidence.historicalSkuSql("s")),
                (rs,n) -> new PendingModel(rs.getLong(1),rs.getLong(2),rs.getLong(3)));
    }

    void reconcileModelStatus(long product) {
        jdbc.update("""
                update plm_crm_catalog_model m set processed_revision=revision,error_message=null,updated_at=now()
                where m.product_id=? and m.blocked_revision=m.revision and exists(
                    select 1 from plm_crm_catalog_sku remote join plm_product sku on sku.product_id=remote.local_sku_id
                    where remote.product_id=m.product_id and sku.phone_model_member_id=m.phone_model_id
                      and remote.crm_item_code=sku.finished_product_code)
                  and not exists (select 1 from plm_product sku join plm_product v on v.product_id=sku.parent_product_id
                    where v.parent_product_id=m.product_id and sku.phone_model_member_id=m.phone_model_id and sku.product_type='sku'
                      and sku.status='released' and sku.master_data_status='active' and sku.deleted_flag=0 and not exists(
                         select 1 from plm_crm_catalog_sku remote where remote.local_sku_id=sku.product_id
                           and remote.crm_sku_id is not null and remote.crm_item_code=sku.finished_product_code))
                """,product);
    }

    List<Long> productsWithArrivals() {
        return jdbc.queryForList("""
                select distinct sku.product_id from plm_crm_catalog_sku sku
                join plm_crm_catalog_sku_mold l on l.external_sku_id=sku.external_sku_id
                join plm_collaboration_mold_set s on s.mold_set_id=l.mold_set_id
                    and s.deleted_flag=0 and s.master_data_status='active'
                    and s.actual_mexico_arrival_date <= (now() at time zone 'Asia/Shanghai')::date
                join plm_product p on p.product_id=sku.product_id and p.deleted_flag=0 and p.master_data_status='active'
                where sku.crm_sku_id is not null and sku.mold_status is distinct from '1'
                  and not exists (select 1 from plm_crm_catalog_job j where j.product_id=sku.product_id and j.state in ('pending','running'))
                  and not exists (select 1 from plm_crm_catalog_job j where j.product_id=sku.product_id
                      and j.action='MOLD_STATUS' and j.state='failed' and j.job_id=(select max(last.job_id)
                          from plm_crm_catalog_job last where last.product_id=sku.product_id and last.action='MOLD_STATUS'))
                order by sku.product_id limit 10
                """, Long.class);
    }

    List<Map<String,Object>> dueSkuLinks(long product) {
        return jdbc.queryForList("""
                select distinct sku.external_sku_id,sku.local_sku_id,sku.finished_mapping_id
                from plm_crm_catalog_sku sku join plm_crm_catalog_sku_mold l on l.external_sku_id=sku.external_sku_id
                join plm_collaboration_mold_set s on s.mold_set_id=l.mold_set_id
                  and s.deleted_flag=0 and s.master_data_status='active'
                  and s.actual_mexico_arrival_date <= (now() at time zone 'Asia/Shanghai')::date
                where sku.product_id=? and sku.crm_sku_id is not null and sku.mold_status is distinct from '1'
                order by sku.external_sku_id
                """, product);
    }

    @Transactional
    Style style(long product, String hole, long reference, String structure, String baseSegment) {
        lockProduct(product);
        var known = jdbc.query("""
                select style_id,model_segment from plm_crm_catalog_style
                where product_id=? and hole_type=? and reference_phone_id=? and structure_description=?
                """, (rs,n) -> new Style(rs.getLong(1),"style-"+rs.getLong(1),rs.getString(2)),
                product,hole,reference,structure);
        if (!known.isEmpty()) return known.get(0);
        long id = jdbc.queryForObject("select nextval(pg_get_serial_sequence('plm_crm_catalog_style','style_id'))",Long.class);
        boolean occupied = Boolean.TRUE.equals(jdbc.queryForObject("""
                select exists(select 1 from plm_crm_catalog_style where product_id=? and model_segment=?)
                """,Boolean.class,product,baseSegment));
        String segment = occupied ? baseSegment + "-" + id : baseSegment;
        jdbc.update("""
                insert into plm_crm_catalog_style(style_id,product_id,hole_type,reference_phone_id,structure_description,model_segment)
                values(?,?,?,?,?,?)
                """,id,product,hole,reference,structure,segment);
        return new Style(id,"style-"+id,segment);
    }

    void rememberStyle(Style style, String crmId) {
        if (jdbc.update("""
                update plm_crm_catalog_style set crm_style_id=?
                where style_id=? and (crm_style_id is null or crm_style_id=?)
                """, crmId, style.id(), crmId) != 1) throw invalid("CRM 共用款式身份已变化，请核对");
    }

    void ordinary(long product, long localId) {
        jdbc.update("""
                insert into plm_crm_catalog_sku(external_sku_id,product_id,local_sku_id) values(?,?,?)
                on conflict(external_sku_id) do nothing
                """, Long.toString(localId), product, localId);
    }

    @Transactional
    void rememberExternalReceipt(long product, long localSkuId, String itemCode, String crmSkuId) {
        if (itemCode == null || itemCode.isBlank() || crmSkuId == null || crmSkuId.isBlank()) {
            throw invalid("CRM SKU 回执缺少 CRM ID 或完整成品码");
        }
        String externalSkuId = Long.toString(localSkuId);
        ordinary(product, localSkuId);
        var rows = jdbc.queryForList("""
                select local_sku_id as "localSkuId",crm_sku_id as "crmSkuId",crm_item_code as "itemCode"
                  from plm_crm_catalog_sku
                 where product_id=? and external_sku_id=?
                 for update
                """, product, externalSkuId);
        if (rows.size() != 1 || !(rows.get(0).get("localSkuId") instanceof Number localId)
                || localId.longValue() != localSkuId) {
            throw invalid("CRM SKU 回执没有绑定到唯一的 PLM 普通 SKU：" + itemCode);
        }
        String currentCrmId = Objects.toString(rows.get(0).get("crmSkuId"), "").trim();
        String currentItemCode = Objects.toString(rows.get(0).get("itemCode"), "").trim();
        if ((!currentCrmId.isBlank() && !currentCrmId.equals(crmSkuId))
                || (!currentItemCode.isBlank() && !currentItemCode.equals(itemCode))) {
            throw invalid("CRM SKU 已存在不同的 PLM 绑定回执：" + itemCode);
        }
        boolean usedElsewhere = Boolean.TRUE.equals(jdbc.queryForObject("""
                select exists(select 1 from plm_crm_catalog_sku
                 where crm_sku_id=? and (product_id<>? or external_sku_id<>?))
                """, Boolean.class, crmSkuId, product, externalSkuId));
        if (usedElsewhere) {
            throw invalid("CRM SKU ID 已绑定到其他 PLM 成品，不能重复绑定：" + crmSkuId);
        }
        var primaryPairings = jdbc.queryForList("""
                select crm_sku_id from plm_crm_catalog_sku_pairing
                 where product_id=? and external_sku_id=? and role='PRIMARY' and mapping_status='ACTIVE'
                 for update
                """, String.class, product, externalSkuId);
        if (primaryPairings.stream().anyMatch(existing -> !existing.equals(crmSkuId))) {
            throw invalid("CRM SKU 已有不同的主绑定，请通过 CRM 配对流程核对：" + itemCode);
        }
        int updated = jdbc.update("""
                update plm_crm_catalog_sku
                   set crm_sku_id=?,crm_item_code=?
                 where product_id=? and external_sku_id=? and local_sku_id=?
                   and (crm_sku_id is null or crm_sku_id=?)
                   and (crm_item_code is null or crm_item_code=?)
                """, crmSkuId, itemCode, product, externalSkuId, localSkuId, crmSkuId, itemCode);
        if (updated != 1) {
            throw invalid("CRM SKU 绑定在保存期间发生变化，请重新核对：" + itemCode);
        }
        rememberSkuPairing(product, externalSkuId, crmSkuId, "PRIMARY");
    }

    String legacySkuId(String sku) {
        return jdbc.queryForObject("select legacy_crm_sku_id from plm_crm_catalog_sku where external_sku_id=?", String.class, sku);
    }

    void rememberLegacySku(String sku, String crmSkuId) {
        if (jdbc.update("""
                update plm_crm_catalog_sku set legacy_crm_sku_id=? where external_sku_id=?
                  and (legacy_crm_sku_id is null or legacy_crm_sku_id=?)
                """,crmSkuId,sku,crmSkuId)!=1) throw invalid("旧接口返回的 CRM SKU 身份已变化，请核对");
    }

    List<Long> linkedMolds(String sku) {
        return jdbc.queryForList("select mold_set_id from plm_crm_catalog_sku_mold where external_sku_id=? order by mold_set_id",Long.class,sku);
    }

    String shared(long product, Style style, long mapping, String specification) {
        String candidate="shared-"+UUID.randomUUID();
        return jdbc.queryForObject("""
                insert into plm_crm_catalog_sku(external_sku_id,product_id,style_id,finished_mapping_id,specification_key)
                values(?,?,?,?,?) on conflict(style_id,specification_key) do update
                  set specification_key=excluded.specification_key
                returning external_sku_id
                """, String.class,candidate,product,style.id(),mapping,specification);
    }

    List<Long> styleMappings(long styleId) {
        return jdbc.queryForList("""
                select distinct finished_mapping_id from plm_crm_catalog_sku
                where style_id=? and crm_sku_id is not null order by finished_mapping_id
                """, Long.class,styleId);
    }

    void receipt(long product, CrmCatalogReceipt receipt) {
        jdbc.update("""
                update plm_crm_catalog_sku set crm_sku_id=?,crm_item_code=?,
                    mold_status=case when ? then ? else mold_status end
                where product_id=? and external_sku_id=?
                    and ((crm_sku_id,crm_item_code) is distinct from (?,?) or (? and mold_status is distinct from ?))
                """, receipt.crmSkuId(),receipt.itemCode(),receipt.moldStatusReported(),receipt.moldStatus(),
                product,receipt.externalSkuId(),receipt.crmSkuId(),receipt.itemCode(),receipt.moldStatusReported(),receipt.moldStatus());
    }

    @Transactional
    void molds(String externalSkuId, List<Long> ids) {
        jdbc.update("delete from plm_crm_catalog_sku_mold where external_sku_id=?", externalSkuId);
        for (long id : ids) {
            jdbc.update("insert into plm_crm_catalog_sku_mold(external_sku_id,mold_set_id) values(?,?)",externalSkuId,id);
        }
    }

    List<Map<String,Object>> receipts(long product) {
        return jdbc.queryForList("""
                select external_sku_id as "externalSkuId",local_sku_id as "localSkuId",finished_mapping_id as "mappingId",
                    crm_sku_id as "crmSkuId",crm_item_code as "itemCode",mold_status as "moldStatus",
                    coalesce((select jsonb_agg(pair.crm_sku_id order by pair.crm_sku_id)
                              from plm_crm_catalog_sku_pairing pair
                              where pair.product_id=sku.product_id and pair.external_sku_id=sku.external_sku_id
                                and pair.role='RELATED' and pair.mapping_status='ACTIVE'),'[]'::jsonb)::text as "relatedCrmSkuIds"
                from plm_crm_catalog_sku sku where product_id=? and crm_sku_id is not null
                order by style_id nulls first,local_sku_id,external_sku_id
                """, product).stream().map(row -> {
            Object raw = row.get("relatedCrmSkuIds");
            if (raw instanceof String text) row.put("relatedCrmSkuIds", json.convertValue(read(text), List.class));
            return row;
        }).toList();
    }

    List<Map<String,Object>> latest(long product) {
        return jdbc.queryForList("""
                select distinct on (j.action='MOLD_STATUS') job_id as "jobId",
                    case when payload->>'bindProductOnly'='true' then 'BIND_PRODUCT' else j.action end as action,
                    state,step,result::text,error_message as "error",updated_at as "updatedAt"
                from plm_crm_catalog_job j where product_id=? and j.action<>'SKU_PAIRING'
                order by (j.action='MOLD_STATUS'),job_id desc
                """, product).stream().map(row -> {
            if (row.get("result") instanceof String raw) row.put("result", read(raw));
            return row;
        }).toList();
    }

    Map<String,Object> pairingJob(long product, long jobId) {
        return jdbc.queryForList("""
                select job_id as "jobId",request_id as "batchId",state,result::text,error_message as error,payload::text
                from plm_crm_catalog_job where product_id=? and action='SKU_PAIRING' and (?=0 or job_id=?)
                order by job_id desc limit 1
                """, product, jobId, jobId).stream().findFirst().orElse(null);
    }

    List<Map<String,Object>> modelStatus(long product) {
        return jdbc.queryForList("""
                select m.phone_model_id as "phoneId",p.model_name as "name",m.error_message as "error",
                    case when m.revision<=m.processed_revision then 'done'
                         when m.revision<=m.blocked_revision then 'failed'
                         else 'pending' end as state
                from plm_crm_catalog_model m join plm_phone_model_member p on p.id=m.phone_model_id
                where m.product_id=? order by m.updated_at desc
                """,product);
    }

    JsonNode read(String raw) {
        try { return json.readTree(raw); }
        catch (JsonProcessingException e) { throw new IllegalStateException("CRM 同步记录格式无效",e); }
    }

    private String write(JsonNode node) {
        try { return json.writeValueAsString(node); }
        catch (JsonProcessingException e) { throw new IllegalStateException("CRM 同步记录无法保存",e); }
    }
}
