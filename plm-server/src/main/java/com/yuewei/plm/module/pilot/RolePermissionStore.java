package com.yuewei.plm.module.pilot;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuewei.plm.common.exception.BusinessException;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import static com.yuewei.plm.module.pilot.RolePermission.*;

@Repository
@RequiredArgsConstructor
class RolePermissionStore {
    static final String ROLE_COLUMNS = """
        r.role_id,r.name,r.account_type,r.built_in_code,r.permissions::text,r.responsibilities::text,
        r.data_scope::text,r.module_scopes::text,r.version_no
        """;
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private volatile boolean schemaPresent;

    boolean available() {
        if (!schemaPresent) {
            schemaPresent = Boolean.TRUE.equals(jdbc.queryForObject(
                "select to_regclass('plm_permission_account') is not null", Boolean.class));
        }
        return schemaPresent;
    }

    long version(long userId) {
        return jdbc.queryForObject("select coalesce((select version_no from plm_permission_account where user_id=?),1)",
            Long.class, userId);
    }

    List<Grant> grants(long userId, String accountType) {
        if (!available()) return List.of();
        return jdbc.query("""
            select
            """ + ROLE_COLUMNS + """
            ,m.data_scope::text as member_scope
            from plm_permission_role_member m join plm_permission_role r using(role_id)
            where m.user_id=? and r.account_type=? order by r.role_id
            """, (row, index) -> new Grant(definition(row), scope(row.getString("member_scope"))), userId, accountType);
    }

    List<Definition> roles() {
        return jdbc.query("select " + ROLE_COLUMNS + " from plm_permission_role r order by r.role_id",
            (r, n) -> definition(r));
    }

    Definition role(long roleId) {
        return jdbc.query("select " + ROLE_COLUMNS + " from plm_permission_role r where r.role_id=?",
            (r, n) -> definition(r), roleId).stream().findFirst()
            .orElseThrow(() -> new BusinessException(40001, "角色不存在"));
    }

    List<Assignment> assignments(long userId) {
        return jdbc.query("select role_id,data_scope::text from plm_permission_role_member where user_id=? order by role_id",
            (r, n) -> new Assignment(r.getLong(1), scope(r.getString(2))), userId);
    }

    List<Member> members(long roleId) {
        return jdbc.query("""
            select u.user_id,u.username,u.display_name,u.department_name,u.status,m.data_scope::text
            from plm_permission_role_member m join sys_user u using(user_id)
            where m.role_id=? and u.deleted_flag=0 order by u.username,u.user_id
            """, (r, n) -> new Member(r.getLong(1), r.getString(2), r.getString(3), r.getString(4),
                r.getString(5), scope(r.getString(6))), roleId);
    }

    void ensureAccount(long userId) {
        jdbc.update("""
            insert into plm_permission_account(user_id) values(?) on conflict(user_id) do nothing
            """, userId);
    }

    void lockEdits() {
        jdbc.queryForObject("select pg_advisory_xact_lock(610091001)", (r, n) -> true);
    }

    String encode(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (Exception e) {
            throw new IllegalStateException("无法保存权限设置", e);
        }
    }

    private Definition definition(java.sql.ResultSet r) throws java.sql.SQLException {
        return new Definition(r.getLong("role_id"), r.getString("name"), r.getString("account_type"),
            r.getString("built_in_code"), decode(r.getString("permissions"), new TypeReference<List<String>>() {}),
            decode(r.getString("responsibilities"), new TypeReference<List<String>>() {}),
            scope(r.getString("data_scope")), decode(r.getString("module_scopes"), new TypeReference<Map<String, Scope>>() {}),
            r.getLong("version_no"));
    }

    private Scope scope(String data) {
        return data == null ? null : decode(data, new TypeReference<Scope>() {});
    }

    private <T> T decode(String value, TypeReference<T> type) {
        try {
            return json.readValue(value, type);
        } catch (Exception e) {
            throw new BusinessException(40103, "角色权限配置无法读取");
        }
    }
}
