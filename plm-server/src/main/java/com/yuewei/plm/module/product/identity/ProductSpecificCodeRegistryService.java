package com.yuewei.plm.module.product.identity;

import com.yuewei.plm.common.exception.BusinessException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

/** The shared reservation ledger for every product specific code issued by PLM. */
@Service
@RequiredArgsConstructor
public class ProductSpecificCodeRegistryService {
    private final JdbcTemplate jdbc;

    @Transactional
    public String reserve(String requestedCode, String sourceSystem, String sourceRecordId,
                          String reservedBy, String productName) {
        return reserve(requestedCode, sourceSystem, sourceRecordId, reservedBy, productName, null);
    }

    @Transactional
    public String reserve(String requestedCode, String sourceSystem, String sourceRecordId,
                          String reservedBy, String productName, Long ownerProductId) {
        if (!StringUtils.hasText(sourceSystem) || !StringUtils.hasText(sourceRecordId)) {
            throw invalid("产品编码预留缺少来源记录");
        }
        lock("product-specific:auto");
        String requested = normalize(requestedCode);
        Map<String, Object> existing = existingReservation(sourceSystem, sourceRecordId);
        if (existing != null) {
            if ("released".equals(Objects.toString(existing.get("state"), ""))) {
                throw conflict("此来源记录的产品特定编码已释放，不能用原来源ID重新分配");
            }
            String existingCode = Objects.toString(existing.get("specific_code"), "");
            if (requested != null && !requested.equals(existingCode)) {
                throw conflict("同一来源记录已预留其他产品特定编码");
            }
            Object existingProductId = existing.get("product_id");
            if (ownerProductId != null && existingProductId instanceof Number number
                && number.longValue() != ownerProductId) {
                throw conflict("此来源记录的产品编码已绑定到其他产品");
            }
            return existingCode;
        }
        requireIssuable(requested);

        Collection<String> occupied = occupiedCodes();
        if (requested != null) {
            requireAvailable(requested, occupied, ownerProductId);
            return insertReservation(requested, sourceSystem, sourceRecordId, reservedBy, productName, ownerProductId);
        }

        for (char first = 'A'; first <= 'Z'; first++) {
            for (char second = 'A'; second <= 'Z'; second++) {
                String candidate = "" + first + second;
                if (candidate.indexOf('O') >= 0 || occupied.contains(candidate)) continue;
                lock("product-specific:" + candidate);
                if (isOccupied(candidate, ownerProductId)) continue;
                return insertReservation(candidate, sourceSystem, sourceRecordId, reservedBy, productName, ownerProductId);
            }
        }
        throw conflict("两位产品特定编码已用尽，请核对 PLM 编码台账");
    }

    @Transactional
    public void bind(String sourceSystem, String sourceRecordId, long productId, String productName) {
        int updated = jdbc.update("""
            update plm_product_specific_code_registry
               set product_id=?,metadata=metadata||jsonb_build_object('productName',?),updated_at=now()
             where source_system=? and source_record_id=? and state='reserved'
            """, productId, Objects.toString(productName, ""), sourceSystem, sourceRecordId);
        if (updated == 0 && !Boolean.TRUE.equals(jdbc.queryForObject("""
            select exists(select 1 from plm_product_specific_code_registry
                           where source_system=? and source_record_id=? and product_id=?
                             and state='referenced')
            """, Boolean.class, sourceSystem, sourceRecordId, productId))) {
            throw conflict("产品特定编码预留记录不存在或已绑定到其他产品");
        }
    }

    @Transactional
    public void markReferenced(long productId, String specificCode) {
        String code = normalize(specificCode);
        if (code == null) return;
        jdbc.update("""
            update plm_product_specific_code_registry
               set state='referenced',referenced_at=coalesce(referenced_at,now()),updated_at=now()
             where product_id=? and specific_code=? and state='reserved'
            """, productId, code);
    }

    @Transactional
    public void changeReservedCode(long productId, String previousCode, String nextCode,
                                   String sourceSystem, String sourceRecordId,
                                   String reservedBy, String productName) {
        String previous = normalize(previousCode);
        String next = normalize(nextCode);
        requireIssuable(next);
        if (previous != null && next == null) throw invalid("产品特定编码不能清空，请保留原码或改为其他可用编码");
        if (Objects.equals(previous, next)) return;
        if (previous == null) {
            reserve(next, sourceSystem, sourceRecordId, reservedBy, productName, productId);
            bind(sourceSystem, sourceRecordId, productId, productName);
            return;
        }

        lock("product-specific:" + previous);
        lock("product-specific:" + next);
        jdbc.queryForList("select product_id from plm_product where product_id=? for update", productId);
        if (Boolean.TRUE.equals(jdbc.queryForObject(
            "select product_identity_mode='reserved_v1' from plm_product where product_id=?",
            Boolean.class, productId))) {
            throw conflict("该新品使用独立的产品编码流程，不能通过基础资料修改编码");
        }
        if (hasBusinessReference(productId)) {
            throw conflict("产品特定编码已被业务引用，不能修改");
        }
        List<Map<String, Object>> reservations = jdbc.queryForList("""
            select registry_id,specific_code,state from plm_product_specific_code_registry
             where product_id=? and specific_code=? and state='reserved' for update
            """, productId, previous);
        if (reservations.size() != 1) throw conflict("原产品特定编码不是可调整的预留码");
        Map<String, Object> reservation = reservations.get(0);
        requireAvailable(next, occupiedCodes(), productId);
        jdbc.update("""
            update plm_product_specific_code_registry
               set specific_code=?,updated_at=now(),
                   metadata=metadata||jsonb_build_object(
                       'productName',?,
                       'codeChanges',coalesce(metadata->'codeChanges','[]'::jsonb)||
                           jsonb_build_array(jsonb_build_object('from',?,'to',?,'changedBy',?,'changedAt',now()))
                   )
             where registry_id=? and state='reserved'
            """, next, Objects.toString(productName, ""), previous, next,
            Objects.toString(reservedBy, "system"), reservation.get("registry_id"));
    }

    @Transactional
    public void release(long productId, String specificCode, String reason) {
        String code = normalize(specificCode);
        if (code == null) return;
        jdbc.update("""
            update plm_product_specific_code_registry
               set state='released',released_at=now(),metadata=metadata||jsonb_build_object('releaseReason',?),updated_at=now()
             where product_id=? and specific_code=? and state='reserved'
            """, Objects.toString(reason, ""), productId, code);
    }

    public boolean canChangeBeforeReference(long productId, String specificCode) {
        String code = normalize(specificCode);
        if (code == null) return false;
        boolean researchReservation = Boolean.TRUE.equals(jdbc.queryForObject("""
            select product_identity_mode='reserved_v1' from plm_product where product_id=?
            """, Boolean.class, productId));
        if (researchReservation) return false;
        boolean reserved = Boolean.TRUE.equals(jdbc.queryForObject("""
            select exists(select 1 from plm_product_specific_code_registry
                           where product_id=? and specific_code=? and state='reserved')
            """, Boolean.class, productId, code));
        return reserved && !hasBusinessReference(productId);
    }

    @Transactional(readOnly = true)
    public Map<String, Object> productCodeStatus(long productId) {
        List<Map<String, Object>> rows = jdbc.queryForList("""
            select product_id as "productId",product_type as "productType",
                   product_specific_code as "specificCode",product_identity_mode as "identityMode",
                   status,lock_status as "lockStatus",deleted_flag as "deletedFlag"
              from plm_product where product_id=?
            """, productId);
        if (rows.size() != 1) throw invalid("产品不存在");
        Map<String, Object> product = rows.get(0);
        String code = Objects.toString(product.get("specificCode"), "").trim().toUpperCase(Locale.ROOT);
        String status = Objects.toString(product.get("status"), "");
        String lockStatus = Objects.toString(product.get("lockStatus"), "");
        boolean editable = false;
        String reason;
        String state = "legacy";
        if (!"product_line".equals(product.get("productType"))) {
            reason = "产品特定编码由所属产品线统一维护";
        } else if (product.get("deletedFlag") instanceof Number deleted && deleted.intValue() != 0
            || Set.of("archived", "abandoned").contains(status)
            || Set.of("frozen", "abandoned").contains(lockStatus)) {
            reason = "归档、停止或冻结的产品线不能修改编码";
        } else if ("reserved_v1".equals(product.get("identityMode"))) {
            reason = "新品研发项目的编码请在研发项目中维护";
        } else if (code.isBlank()) {
            boolean hasReservation = Boolean.TRUE.equals(jdbc.queryForObject("""
                select exists(select 1 from plm_product_specific_code_registry
                               where product_id=? and state in ('reserved','referenced'))
                    or exists(select 1 from plm_product_code_reservation
                               where product_id=? and state in ('proposed','confirmed','invalid_held'))
                """, Boolean.class, productId, productId));
            editable = !hasReservation;
            state = editable ? "missing" : "conflict";
            reason = editable ? "产品线尚无产品特定编码，可以补填" : "编码台账已有记录，请先核对产品身份";
        } else if (!code.matches("[A-Z]{2}")) {
            state = "conflict";
            reason = "现有产品特定编码格式异常，请先核对台账";
        } else if (canChangeBeforeReference(productId, code)) {
            editable = true;
            state = "reserved";
            reason = "编码尚未被业务引用，可以修改";
        } else {
            boolean referenced = hasBusinessReference(productId)
                || Boolean.TRUE.equals(jdbc.queryForObject("""
                    select exists(select 1 from plm_product_specific_code_registry
                                   where product_id=? and specific_code=? and state='referenced')
                    """, Boolean.class, productId, code));
            state = referenced ? "referenced" : "locked";
            reason = referenced ? "编码已被业务引用，不能修改" : "现有编码不属于可调整的预留状态";
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("productId", productId);
        result.put("specificCode", code);
        result.put("state", state);
        result.put("editable", editable);
        result.put("referenced", "referenced".equals(state));
        result.put("reason", reason);
        return result;
    }

    @Transactional
    public Map<String, Object> ledger(String keyword, int page, int size) {
        if (page < 1 || size < 1 || size > 200) throw invalid("分页参数无效");
        refreshReferenceStates();
        String search = StringUtils.hasText(keyword) ? "%" + escapeLike(keyword.trim()) + "%" : null;
        String where = search == null ? "" : " where concat_ws(' ',r.specific_code,r.product_name,r.product_code,r.source_system,r.source_record_id,r.reserved_by,r.conflicts,r.metadata::text) ilike ?";
        String source = """
            with conflict_rows as (
                select specific_code,conflict_type,original_payload as details
                  from plm_product_specific_code_conflict
                union all
                select identity_key,conflict_type,details
                  from plm_mold_import_conflict
                 where conflict_type='product_specific_code_multiple_products'
                   and identity_key~'^[A-Z]{2}$'
                union all
                select code.value,conflict.conflict_type,conflict.details
                  from plm_mold_import_conflict conflict
                  cross join lateral jsonb_array_elements_text(conflict.details->'specificCodes') code(value)
                 where conflict.conflict_type='product_name_multiple_specific_codes'
            ), conflicts as (
                select specific_code,string_agg(distinct conflict_type,',') as conflicts,
                       jsonb_agg(distinct jsonb_build_object('type',conflict_type,'details',details)) as conflict_details
                  from conflict_rows group by specific_code
            ), historical_entries as (
                select distinct on (source_database,source_table,source_key,specific_code)
                       history_id,manifest_sha256,source_database,source_table,source_key,
                       specific_code,source_name,source_code,imported_at
                  from plm_product_code_history
                 order by source_database,source_table,source_key,specific_code,imported_at desc,history_id desc
            ), history_sources as (
                select specific_code,
                       jsonb_agg(jsonb_build_object(
                           'manifestSha256',manifest_sha256,'sourceDatabase',source_database,
                           'sourceTable',source_table,'sourceKey',source_key,
                           'sourceName',source_name,'sourceCode',source_code
                       ) order by source_database,source_table,source_key) as sources
                  from historical_entries group by specific_code
            ), ledger_rows as (
                select r.registry_id,'registry:'||r.registry_id::text as ledger_key,
                       r.specific_code,p.product_id,p.product_name,p.product_code,
                       r.state,r.reserved_by,r.reserved_at,r.referenced_at,
                       (r.state='referenced') as referenced,r.source_system,r.source_record_id,
                       r.metadata||jsonb_build_object('historySources',coalesce(h.sources,'[]'::jsonb)) as metadata,
                       coalesce(c.conflicts,'') as conflicts,coalesce(c.conflict_details,'[]'::jsonb) as conflict_details
                  from plm_product_specific_code_registry r
                  left join plm_product p on p.product_id=r.product_id
                  left join conflicts c on c.specific_code=r.specific_code
                  left join history_sources h on h.specific_code=r.specific_code
                 where not exists (
                       select 1 from plm_product_code_reservation q
                        where q.product_id=r.product_id and q.specific_code=r.specific_code
                 )
                union all
                select -q.reservation_id,'reservation:'||q.reservation_id::text as ledger_key,
                       q.specific_code,p.product_id,p.product_name,p.product_code,
                       case when q.state='confirmed' then 'referenced'
                            when q.state='released' then 'released' else 'reserved' end,
                       coalesce(q.updated_by,q.created_by),q.created_at,coalesce(q.confirmed_at,q.pinned_at),
                       (q.state='confirmed' or q.pinned_at is not null),'plm_research',q.product_id::text,
                       jsonb_build_object('reservationId',q.reservation_id,'sourceState',q.state,
                            'reason',q.reason,'pinnedAt',q.pinned_at,'confirmedAt',q.confirmed_at,
                            'historySources',coalesce(h.sources,'[]'::jsonb)),
                       coalesce(c.conflicts,''),coalesce(c.conflict_details,'[]'::jsonb)
                  from plm_product_code_reservation q
                  join plm_product p on p.product_id=q.product_id
                  left join conflicts c on c.specific_code=q.specific_code
                   left join history_sources h on h.specific_code=q.specific_code
                union all
                select -(9000000000000000000::bigint+h.history_id),'history:'||h.history_id::text,
                       h.specific_code,null::bigint,
                       h.source_name,h.source_code,
                       case when coalesce(c.conflicts,'')='' then 'historical' else 'conflict' end,
                       'legacy import',h.imported_at,null::timestamptz,false,h.source_database,
                       h.source_table||':'||h.source_key,
                       jsonb_build_object('sourceTable',h.source_table,'sourceKey',h.source_key,
                            'manifestSha256',h.manifest_sha256,'sourceCode',h.source_code,
                            'historySources',jsonb_build_array(jsonb_build_object(
                                'manifestSha256',h.manifest_sha256,'sourceDatabase',h.source_database,
                                'sourceTable',h.source_table,'sourceKey',h.source_key,
                                'sourceName',h.source_name,'sourceCode',h.source_code))),
                       coalesce(c.conflicts,''),coalesce(c.conflict_details,'[]'::jsonb)
                   from historical_entries h
                  left join conflicts c on c.specific_code=h.specific_code
                 where not exists(select 1 from plm_product_specific_code_registry r
                                   where r.specific_code=h.specific_code and r.state in ('reserved','referenced'))
                   and not exists(select 1 from plm_product_code_reservation q
                                   where q.specific_code=h.specific_code and q.state in ('proposed','confirmed','invalid_held'))
            )
            """;
        List<Object> args = new ArrayList<>();
        if (search != null) args.add(search);
        Long total = jdbc.queryForObject(source + "select count(*) from ledger_rows r" + where,
            Long.class, args.toArray());
        args.add(size); args.add((long) (page - 1) * size);
        List<Map<String, Object>> rows = jdbc.queryForList(source + """
            select r.ledger_key as "rowKey",r.specific_code as "specificCode",
                   r.product_id as "productId",r.product_name as "productName",r.product_code as "productCode",
                   'N'||r.specific_code as "nPrefix",
                   'M'||r.specific_code as "mPrefix",
                   r.state,r.reserved_by as "reservedBy",r.reserved_at as "reservedAt",
                   r.referenced_at as "referencedAt",r.referenced,r.source_system as "sourceSystem",
                    r.source_record_id as "sourceRecordId",r.metadata::text as metadata,r.conflicts,
                    r.conflict_details::text as "conflictDetails"
              from ledger_rows r
            """ + where + " order by r.reserved_at desc,r.registry_id desc limit ? offset ?", args.toArray());
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("content", rows);
        result.put("page", page);
        result.put("size", size);
        result.put("totalElements", total == null ? 0 : total);
        result.put("totalPages", total == null || total == 0 ? 0 : (total + size - 1) / size);
        return result;
    }

    private void refreshReferenceStates() {
        List<Long> reserved = jdbc.queryForList("""
            select product_id from plm_product_specific_code_registry
             where state='reserved' and product_id is not null order by product_id
            """, Long.class);
        for (Long productId : reserved) {
            if (hasBusinessReference(productId)) {
                jdbc.update("""
                    update plm_product_specific_code_registry
                       set state='referenced',referenced_at=coalesce(referenced_at,now()),updated_at=now()
                     where product_id=? and state='reserved'
                    """, productId);
            }
        }
    }

    private Map<String, Object> existingReservation(String sourceSystem, String sourceRecordId) {
        List<Map<String, Object>> rows = jdbc.queryForList("""
            select specific_code,state,product_id from plm_product_specific_code_registry
             where source_system=? and source_record_id=?
            """, sourceSystem, sourceRecordId);
        if (rows.isEmpty()) return null;
        return rows.get(0);
    }

    private String insertReservation(String code, String sourceSystem, String sourceRecordId,
                                     String reservedBy, String productName, Long ownerProductId) {
        try {
            jdbc.update("""
                insert into plm_product_specific_code_registry
                    (specific_code,product_id,state,source_system,source_record_id,reserved_by,metadata)
                values(?,?,'reserved',?,?,?,jsonb_build_object('productName',?))
                """, code, ownerProductId, sourceSystem, sourceRecordId,
                StringUtils.hasText(reservedBy) ? reservedBy : "system", Objects.toString(productName, ""));
        } catch (org.springframework.dao.DuplicateKeyException duplicate) {
            throw conflict("产品特定编码已被现有、预留或历史资料占用");
        }
        return code;
    }

    private void requireAvailable(String code, Collection<String> occupied, Long ownerProductId) {
        lock("product-specific:" + code);
        if (occupied.contains(code) || isOccupied(code, ownerProductId)) {
            throw conflict("产品特定编码已被现有、预留或历史资料占用");
        }
    }

    private void requireIssuable(String code) {
        if (code != null && code.indexOf('O') >= 0) {
            throw invalid("新产品特定编码不能包含字母 O");
        }
    }

    private boolean isOccupied(String code, Long ownerProductId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
            select exists(select 1 from plm_product where upper(btrim(product_specific_code))=?
                           and (?::bigint is null or product_id is distinct from ?::bigint))
                or exists(select 1 from plm_product_specific_code_registry where specific_code=?
                           and state in ('reserved','referenced') and (?::bigint is null or product_id is distinct from ?::bigint))
                or exists(select 1 from plm_product_code_reservation where specific_code=?
                           and state in ('proposed','confirmed','invalid_held') and (?::bigint is null or product_id is distinct from ?::bigint))
                or exists(select 1 from plm_product_identity_evidence where code=?
                           and (?::bigint is null or owner_id is distinct from ?::bigint))
                or exists(select 1 from plm_product_code_history where specific_code=?)
            """, Boolean.class,
            code, ownerProductId, ownerProductId,
            code, ownerProductId, ownerProductId,
            code, ownerProductId, ownerProductId,
            code, ownerProductId, ownerProductId,
            code));
    }

    private Collection<String> occupiedCodes() {
        return jdbc.queryForList("""
            select distinct upper(btrim(value)) from (
                select product_specific_code value from plm_product
                union all select regexp_replace(upper(btrim(product_code_prefix)),'^[MN](?=[A-Z]{2}$)','') from plm_product
                union all select substring(upper(mold_code_prefix) from '^M([A-Z]{2})') from plm_product
                union all select substring(upper(product_code) from '^[MN]([A-Z]{2})[0-9]') from plm_product
                union all select substring(upper(finished_product_code) from '^N([A-Z]{2})[0-9]') from plm_product
                union all select product_specific_code from plm_product_mold_code
                union all select substring(upper(mold_code) from '^M([A-Z]{2})') from plm_product_mold_code
                union all select product_specific_code from plm_mold_code_source
                union all select substring(upper(mold_code) from '^[MN]([A-Z]{2})') from plm_mold_code_source
                union all select substring(upper(inventory_code) from '^[MN]([A-Z]{2})[0-9]') from plm_inventory
                union all select (regexp_matches(upper(generated_codes),'M([A-Z]{2})(10|20)([0-9]{4}|[DJH][0-9]{4})','g'))[1] from plm_mold_application
                union all select specific_code from plm_product_specific_code_registry where state in ('reserved','referenced')
                union all select specific_code from plm_product_code_reservation where state in ('proposed','confirmed','invalid_held')
                union all select code from plm_product_identity_evidence
                union all select specific_code from plm_product_code_history
            ) codes where value is not null and upper(btrim(value)) ~ '^[A-Z]{2}$'
            """, String.class);
    }

    private boolean hasBusinessReference(long productId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
            select exists(select 1 from plm_product_mold_code where product_id=? and deleted_flag=0)
                or exists(select 1 from plm_mold_application where product_line_id=? and deleted_flag=0)
                or exists(select 1 from plm_product where parent_product_id=? and deleted_flag=0)
                or exists(select 1 from plm_mold_application_config where product_line_id=? and active=true)
                or exists(select 1 from plm_product_bom where product_id=? and deleted_flag=0)
                or exists(select 1 from plm_process where product_id=? and deleted_flag=0)
                or exists(select 1 from plm_product_identity_evidence where owner_id=? and code is not null)
                or exists(select 1 from plm_mold_code_source s join plm_mold_application a
                           on a.external_instance_id=s.approval_instance_id
                          where a.product_line_id=? and not s.source_disabled)
            """, Boolean.class, productId, productId, productId, productId,
            productId, productId, productId, productId));
    }

    private String normalize(String value) {
        if (!StringUtils.hasText(value)) return null;
        String code = value.trim().toUpperCase(Locale.ROOT);
        if (!code.matches("[A-Z]{2}")) throw invalid("产品特定编码须为两位大写英文字母");
        return code;
    }

    private void lock(String key) {
        jdbc.queryForObject("select pg_advisory_xact_lock(hashtextextended(?,0))", Object.class, key);
    }

    private static String escapeLike(String value) {
        return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    private BusinessException invalid(String message) { return new BusinessException(40001, message); }
    private BusinessException conflict(String message) { return new BusinessException(40901, message); }
}
