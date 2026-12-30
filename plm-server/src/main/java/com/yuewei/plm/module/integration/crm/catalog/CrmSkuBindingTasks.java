package com.yuewei.plm.module.integration.crm.catalog;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.UUID;

@Component
@RequiredArgsConstructor
public class CrmSkuBindingTasks {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final CrmCatalogClient crm;

    record Task(long id, long productId, String itemCode, String crmSkuId, String crmTarget,
                String identity, int attempts, UUID lease) {}

    record Receipt(long bindingTaskId, String itemCode, String crmSkuId, String phoneModelCode,
                   Long localSkuId, String status, String reason) {}

    public record ApprovalProgress(String status, String reason) {}

    void discover() {
        jdbc.update("""
                insert into plm_crm_catalog_external_sku_binding
                    (sync_identity_key,product_id,item_code,crm_sku_id,crm_base_url,phone_model_code)
                select sync.sync_identity_key,sync.product_id,sync.item_code,sync.crm_sku_id,sync.crm_base_url,sync.phone_model_code
                  from plm_crm_catalog_external_sku_receipt sync
                 where sync.product_id is not null
                   and not exists (select 1 from plm_crm_catalog_external_sku_binding task
                                    where task.sync_identity_key=sync.sync_identity_key)
                 order by sync.sync_identity_key limit 200
                on conflict (sync_identity_key) do nothing
                """);
    }

    Task claim() {
        var lease = UUID.randomUUID();
        return jdbc.query("""
                with due as (
                    select binding_task_id from plm_crm_catalog_external_sku_binding
                     where (status in ('waiting','failed') and next_attempt_at<=now())
                        or (status='running' and lease_until<=now())
                     order by next_attempt_at,binding_task_id limit 1 for update skip locked
                )
                update plm_crm_catalog_external_sku_binding task
                   set status='running',attempt_count=attempt_count+1,lease_token=?,
                       lease_until=now()+interval '5 minutes',updated_at=now()
                  from due,plm_external_sync_identity sync
                 where task.binding_task_id=due.binding_task_id and task.sync_identity_key=sync.identity_key
                returning task.binding_task_id,task.product_id,task.item_code,task.crm_sku_id,
                          task.crm_base_url,sync.identity_payload::text,task.attempt_count
                """, (rs, n) -> new Task(rs.getLong(1),rs.getLong(2),rs.getString(3),rs.getString(4),
                rs.getString(5),rs.getString(6),rs.getInt(7),lease), lease).stream().findFirst().orElse(null);
    }

    void finish(Task task, String status, String reason, Long localSkuId) {
        int delay = Math.min(300, 15 << Math.min(task.attempts(), 5));
        jdbc.update("""
                update plm_crm_catalog_external_sku_binding
                   set status=?,reason=left(?,1000),local_sku_id=?,lease_token=null,lease_until=null,
                       next_attempt_at=now()+(? * interval '1 second'),updated_at=now()
                 where binding_task_id=? and lease_token=? and status='running'
                """, status, reason, localSkuId, delay, task.id(), task.lease());
    }

    List<Receipt> receipts(long productId) {
        return jdbc.query("""
                select task.binding_task_id,task.item_code,task.crm_sku_id,task.phone_model_code,task.local_sku_id,
                       case when task.status='bound' and pair.crm_sku_id is null then 'pending_review' else task.status end,
                       case when task.status='bound' and pair.crm_sku_id is null then 'PLM 主绑定已变化，请重新核验'
                            else task.reason end
                  from plm_crm_catalog_external_sku_binding task
                  left join plm_product local on local.product_id=task.local_sku_id
                       and local.finished_product_code=task.item_code and local.deleted_flag=0
                       and local.master_data_status='active' and local.status in ('released','archived')
                       and coalesce(local.lock_status,'') not in ('frozen','abandoned')
                  left join plm_crm_catalog_sku sku on sku.product_id=task.product_id
                       and sku.local_sku_id=local.product_id and sku.crm_item_code=task.item_code
                       and sku.crm_sku_id=task.crm_sku_id
                  left join plm_crm_catalog_sku_pairing pair on pair.product_id=sku.product_id
                       and pair.external_sku_id=sku.external_sku_id and pair.crm_sku_id=sku.crm_sku_id
                       and pair.role='PRIMARY' and pair.mapping_status='ACTIVE'
                 where task.product_id=?
                 order by task.item_code,task.binding_task_id
                """, (rs, n) -> new Receipt(rs.getLong(1),rs.getString(2),rs.getString(3),rs.getString(4),
                rs.getObject(5, Long.class),rs.getString(6),rs.getString(7)), productId);
    }

    boolean retry(long productId, long taskId) {
        return jdbc.update("""
                update plm_crm_catalog_external_sku_binding
                   set status='waiting',reason='',attempt_count=0,next_attempt_at=now(),updated_at=now()
                 where binding_task_id=? and product_id=? and status in ('pending_review','failed','bound')
                """, taskId, productId) == 1;
    }

    public void retryApprovalBindings(long productId, String target, List<String> codes) {
        jdbc.update("""
                update plm_crm_catalog_external_sku_binding
                   set status='waiting',reason='',attempt_count=0,next_attempt_at=now(),updated_at=now()
                 where product_id=? and crm_base_url=? and status in ('pending_review','failed','bound')
                   and item_code in (select jsonb_array_elements_text(?::jsonb))
                """, productId, target, json.valueToTree(codes).toString());
    }

    public ApprovalProgress approvalProgress(long productId, String target, List<String> codes) {
        if (productId <= 0 || codes.isEmpty()) {
            return new ApprovalProgress("pending_review", "成品同步清单缺少有效的产品线或成品编码");
        }
        if (!crm.configured()) return new ApprovalProgress("waiting_binding", "等待 PLM 配置 CRM 目录连接");
        if (!crm.target().equals(target)) {
            return new ApprovalProgress("pending_review", "连接器与 PLM 当前配置的 CRM 站点不一致");
        }
        boolean ready = crm.ready();
        var progress = jdbc.query("""
                select code.item_code,sync.source,sync.state,sync.failure_reason,
                       task.status,task.reason,task.product_id,
                       exists (
                           select 1 from plm_crm_catalog_sku sku
                           join plm_product local on local.product_id=sku.local_sku_id
                                and local.finished_product_code=code.item_code and local.deleted_flag=0
                                and local.master_data_status='active' and local.status in ('released','archived')
                                and coalesce(local.lock_status,'') not in ('frozen','abandoned')
                           join plm_crm_catalog_sku_pairing pair on pair.product_id=sku.product_id
                                and pair.external_sku_id=sku.external_sku_id and pair.crm_sku_id=sku.crm_sku_id
                                and pair.role='PRIMARY' and pair.mapping_status='ACTIVE'
                           where sku.product_id=? and sku.crm_item_code=code.item_code
                             and sku.crm_sku_id=sync.external_id
                             and (task.local_sku_id is null or task.local_sku_id=local.product_id)
                       ) as bound
                  from jsonb_array_elements_text(?::jsonb) code(item_code)
                  left join plm_external_sync_identity sync
                    on sync.identity_key='crm|' || ? || '|sku|' || code.item_code
                  left join plm_crm_catalog_external_sku_binding task on task.sync_identity_key=sync.identity_key
                """, (rs, n) -> {
            String itemCode = rs.getString(1);
            String source = rs.getString(2);
            String syncState = rs.getString(3);
            String taskState = rs.getString(5);
            if ("review".equals(syncState)) {
                return issue("pending_review", itemCode, rs.getString(4), "CRM 同步记录需核对");
            }
            if (taskState != null && rs.getLong(7) != productId) {
                return issue("pending_review", itemCode, null, "同步回执的 PLM 产品线不一致");
            }
            if ("pending_review".equals(taskState)) {
                return issue("pending_review", itemCode, rs.getString(6), "CRM SKU 绑定需核对");
            }
            if ("completed".equals(syncState) && rs.getBoolean(8)
                    && ("bound".equals(taskState) || taskState == null && "plm".equals(source))) {
                return new ApprovalProgress("completed", "");
            }
            if ("bound".equals(taskState)) {
                return issue("pending_review", itemCode, null, "PLM 主绑定已变化，请重新核验");
            }
            if (!ready) return issue("waiting_binding", itemCode, null, "等待启用 PLM CRM 目录同步");
            return issue("waiting_binding", itemCode, rs.getString(6),
                    "completed".equals(syncState) ? "等待保存 PLM SKU 绑定" : "等待 CRM 成品 SKU 同步台账确认");
        }, productId, json.valueToTree(codes).toString(), target);
        return progress.stream().filter(row -> "pending_review".equals(row.status())).findFirst()
                .or(() -> progress.stream().filter(row -> "waiting_binding".equals(row.status())).findFirst())
                .orElse(new ApprovalProgress("completed", ""));
    }

    private static ApprovalProgress issue(String status, String code, String reason, String fallback) {
        return new ApprovalProgress(status, code + " · " + (reason == null || reason.isBlank() ? fallback : reason));
    }
}
