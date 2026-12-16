package com.yuewei.plm.module.integration.crm.catalog;

import com.yuewei.plm.common.util.ProductBusinessCodeGenerator;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

@Component
@RequiredArgsConstructor
class CrmSkuWriteCoordinator {
    private final JdbcTemplate jdbc;

    record Lease(UUID token, Set<String> needsReadBack) {}

    static final class Busy extends CrmCatalogClient.Failure {
        Busy(String message) { super(message, true, false); }
    }

    @Transactional
    Lease claim(String organization, Collection<String> codes, boolean connector) {
        var token = UUID.randomUUID();
        var unresolved = new HashSet<String>();
        for (String code : codes.stream().distinct().sorted().toList()) {
            if (!code.matches(ProductBusinessCodeGenerator.PRODUCT_STATE_CODE_REGEX)) {
                throw CrmCatalogData.invalid("建档协调仅支持普通成品编码");
            }
            var rows = jdbc.queryForList("""
                    insert into plm_crm_ordinary_sku_write
                        (target_organization,item_code,lease_token,connector,state,lease_until)
                    values(?,?,?,?,'reserved',clock_timestamp()+interval '3 minutes')
                    on conflict(target_organization,item_code) do update
                      set state=case when plm_crm_ordinary_sku_write.state='reserved' then 'reserved' else 'uncertain' end,
                          lease_token=excluded.lease_token,connector=excluded.connector,lease_until=excluded.lease_until
                    where plm_crm_ordinary_sku_write.lease_until<=clock_timestamp()
                    returning state
                    """, String.class, organization, code, token, connector);
            if (rows.isEmpty()) {
                throw new Busy("CRM 成品码 " + code + " 正在同步，请稍后核对");
            }
            if ("uncertain".equals(rows.get(0))) unresolved.add(code);
        }
        return new Lease(token, Set.copyOf(unresolved));
    }

    @Transactional
    void begin(Lease lease, Collection<String> codes) {
        for (String code : codes) {
            int updated = jdbc.update("""
                    update plm_crm_ordinary_sku_write
                       set state='writing',lease_until=clock_timestamp()+interval '3 minutes'
                     where lease_token=? and item_code=? and state='reserved' and lease_until>clock_timestamp()
                    """, lease.token(), code);
            if (updated != 1) throw unavailable();
        }
    }

    void beginConnector(UUID token) {
        int updated = jdbc.update("""
                update plm_crm_ordinary_sku_write
                   set state='writing',lease_until=clock_timestamp()+interval '3 minutes'
                 where lease_token=? and connector and state='reserved' and lease_until>clock_timestamp()
                """, token);
        if (updated != 1) throw unavailable();
    }

    void verified(Lease lease, String code) {
        jdbc.update("""
                update plm_crm_ordinary_sku_write set state='reserved'
                 where lease_token=? and item_code=?
                """, lease.token(), code);
    }

    @Transactional
    void finishConnector(UUID token, boolean outcomeKnown) {
        if (outcomeKnown) {
            jdbc.update("delete from plm_crm_ordinary_sku_write where lease_token=? and connector", token);
        } else {
            release(token);
        }
    }

    @Transactional
    void release(UUID token) {
        // An abandoned write remains fenced even after its lease expires. A later holder can read it back.
        jdbc.update("""
                update plm_crm_ordinary_sku_write set lease_until=clock_timestamp()
                 where lease_token=? and state='uncertain'
                """, token);
        jdbc.update("""
                update plm_crm_ordinary_sku_write set state='uncertain'
                 where lease_token=? and state='writing'
                """, token);
        jdbc.update("delete from plm_crm_ordinary_sku_write where lease_token=? and state='reserved'", token);
    }

    boolean confirmAbsent(String organization, String code) {
        return jdbc.update("""
                delete from plm_crm_ordinary_sku_write
                 where target_organization=? and item_code=? and state in ('writing','uncertain')
                   and lease_until<=clock_timestamp()
                """, organization, code) == 1;
    }

    static CrmCatalogClient.Failure unresolved(String code) {
        return new CrmCatalogClient.Failure("CRM 成品码 " + code + " 上次写入结果待核对，请确认原请求已结束后再补建",
                true, false);
    }

    private static Busy unavailable() {
        return new Busy("CRM 成品建档许可已失效，请重新核对");
    }
}
