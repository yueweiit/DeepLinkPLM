package com.yuewei.plm.module.integration.erp.catalog;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuewei.plm.common.exception.BusinessException;
import com.yuewei.plm.module.integration.erp.catalog.ErpCatalogPlan.Action;
import com.yuewei.plm.module.integration.erp.catalog.ErpCatalogPlan.Result;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Component
@RequiredArgsConstructor
class ErpCatalogStore {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    @Transactional
    UUID savePreview(String target, long actor, String actorName, List<ErpCatalogPlan> plans) {
        jdbc.update("delete from plm_erp_catalog_job where state='preview' and created_at<now()-interval '1 day'");
        UUID preview = UUID.randomUUID();
        jdbc.batchUpdate("""
                insert into plm_erp_catalog_job(preview_id,target_key,actor_id,actor_name,object_key,source_code,source_label,action,payload)
                values(?,?,?,?,?,?,?,?,?::jsonb)
                """, plans, plans.size(), (stmt, plan) -> {
            stmt.setObject(1, preview);
            stmt.setString(2, target);
            stmt.setLong(3, actor);
            stmt.setString(4, actorName);
            stmt.setString(5, plan.objectKey());
            stmt.setString(6, plan.code());
            stmt.setString(7, plan.label());
            stmt.setString(8, plan.action().name());
            stmt.setString(9, encode(plan));
        });
        return preview;
    }

    @Transactional
    int confirm(String target, long actor, UUID preview) {
        jdbc.update("""
                update plm_erp_catalog_job set state='queued',updated_at=now()
                 where preview_id=? and target_key=? and actor_id=? and state='preview'
                       and created_at >= now()-interval '30 minutes'
                """, preview, target, actor);
        Integer submitted = jdbc.queryForObject("""
                select count(*)::int from plm_erp_catalog_job
                 where preview_id=? and target_key=? and actor_id=? and state<>'preview'
                """, Integer.class, preview, target, actor);
        if (submitted == null || submitted == 0) throw new BusinessException(40901, "同步预览已失效，请重新预览");
        return submitted;
    }

    Optional<Job> claim(String target) {
        return jdbc.query("""
                update plm_erp_catalog_job set state='running',attempts=attempts+1,
                       lease_until=now()+interval '2 minutes',updated_at=now()
                 where job_id=(select job_id from plm_erp_catalog_job
                     where target_key=? and state='queued' order by job_id for update skip locked limit 1)
                returning job_id,target_key,attempts,payload::text,coalesce(receipt->>'absenceConfirmed','false')='true'
                """, (rs, n) -> new Job(rs.getLong(1), rs.getString(2), rs.getInt(3), rs.getString(4), rs.getBoolean(5)), target)
                .stream().findFirst();
    }

    void expireClaims(String target) {
        jdbc.update("""
                update plm_erp_catalog_job set state='failed',updated_at=now(),lease_until=null,receipt=?::jsonb
                 where target_key=? and state='running' and lease_until<now()
                """, encode(Result.failed("执行被中断，核对 ERP 结果后可重试原任务")), target);
    }

    void finish(Job job, Result result) {
        jdbc.update("""
                update plm_erp_catalog_job set state=?, receipt=?::jsonb, updated_at=now(), lease_until=null
                 where job_id=? and state='running' and attempts=?
                """, result.state(), encode(result), job.id(), job.attempts());
    }

    void retry(String target, long id, boolean absenceConfirmed) {
        if (jdbc.update("""
                update plm_erp_catalog_job set state='queued', updated_at=now(),
                     receipt=coalesce(receipt,'{}'::jsonb)||jsonb_build_object('absenceConfirmed',?::boolean)
                 where target_key=? and job_id=? and state='failed'
                   and (not ? or (action='CREATE_ITEM' and receipt->>'needsItemCheck'='true'))
                """, absenceConfirmed, target, id, absenceConfirmed) != 1) {
            throw new BusinessException(40901, "任务状态已变化，请刷新后重试");
        }
    }

    List<History> history(int page, int size) {
        return jdbc.query("""
                select job_id,source_code,source_label,action,state,attempts,actor_name,updated_at,
                       (receipt - 'absenceConfirmed')::text as receipt
                  from plm_erp_catalog_job where state<>'preview' order by job_id desc limit ? offset ?
                """, (rs, n) -> new History(Long.toString(rs.getLong("job_id")), rs.getString("source_code"),
                rs.getString("source_label"), Action.valueOf(rs.getString("action")), rs.getString("state"),
                rs.getInt("attempts"), rs.getString("actor_name"), rs.getObject("updated_at", OffsetDateTime.class),
                decode(rs.getString("receipt"), Result.class)), size + 1, (page - 1) * size);
    }

    void lockTarget(String target) {
        jdbc.queryForList("select pg_advisory_xact_lock(hashtextextended(?,0))", "erp-catalog:" + target);
    }

    boolean claimed(Job job) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                select exists(select 1 from plm_erp_catalog_job
                     where job_id=? and state='running' and attempts=? and lease_until>clock_timestamp())
                """, Boolean.class, job.id(), job.attempts()));
    }

    Optional<String> groupBinding(String target, String key) {
        return jdbc.queryForList("""
                select erp_name from plm_erp_catalog_group_binding where target_key=? and source_key=?
                """, String.class, target, key).stream().findFirst();
    }

    void bindGroup(String target, String key, String group) {
        jdbc.update("""
                insert into plm_erp_catalog_group_binding(target_key,source_key,erp_name) values(?,?,?)
                on conflict(target_key,source_key) do nothing
                """, target, key, group);
        if (groupBinding(target, key).filter(group::equals).isEmpty()) {
            throw new BusinessException(40901, "PLM 物料组已有其他 ERP 关联，请重新核对");
        }
    }

    void updateGroupBindings(String target, String previous, String current) {
        jdbc.update("""
                update plm_erp_catalog_group_binding set erp_name=?,updated_at=now()
                 where target_key=? and erp_name=?
                """, current, target, previous);
    }

    Optional<ItemBinding> itemBinding(String target, String code) {
        return jdbc.query("""
                select erp_code,erp_name,verified from plm_erp_catalog_item_binding where target_key=? and item_code=?
                """, (rs, n) -> new ItemBinding(rs.getString(1), rs.getString(2), rs.getBoolean(3)), target, code)
                .stream().findFirst();
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    void startItemWrite(String target, String code) {
        // Commit the reservation before C5, so a process exit after ERP writes still requires reconciliation.
        jdbc.update("""
                insert into plm_erp_catalog_item_binding(target_key,item_code,erp_code,erp_name,verified)
                values(?,?,'','',false) on conflict(target_key,item_code) do nothing
                """, target, code);
    }

    void clearItemWrite(String target, String code) {
        jdbc.update("""
                delete from plm_erp_catalog_item_binding
                 where target_key=? and item_code=? and not verified and erp_code=''
                """, target, code);
    }

    void bindItem(String target, String code, String erpCode, String name, boolean verified) {
        jdbc.update("""
                insert into plm_erp_catalog_item_binding(target_key,item_code,erp_code,erp_name,verified)
                values(?,?,?,?,?) on conflict(target_key,item_code) do update
                  set erp_code=excluded.erp_code,erp_name=excluded.erp_name,verified=excluded.verified,updated_at=now()
                where not plm_erp_catalog_item_binding.verified and plm_erp_catalog_item_binding.erp_code=''
                """, target, code, erpCode, name, verified);
    }

    ErpCatalogPlan plan(Job job) {
        return decode(job.payload(), ErpCatalogPlan.class);
    }

    private String encode(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException error) {
            throw new IllegalStateException("ERP 同步任务无法编码", error);
        }
    }

    private <T> T decode(String value, Class<T> type) {
        if (value == null) return null;
        try {
            return json.readValue(value, type);
        } catch (JsonProcessingException error) {
            throw new IllegalStateException("ERP 同步任务无法读取", error);
        }
    }

    record Job(long id, String target, int attempts, String payload, boolean absenceConfirmed) {}
    record ItemBinding(String code, String name, boolean verified) {
        boolean awaitingResult() { return !verified && code.isEmpty(); }
    }
    record History(String id, String code, String label, Action action, String state, int attempts, String actor,
                   OffsetDateTime updatedAt, Result result) {}
}
