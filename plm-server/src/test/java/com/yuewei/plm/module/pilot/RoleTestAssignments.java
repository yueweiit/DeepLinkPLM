package com.yuewei.plm.module.pilot;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;

/** Grants roles to accounts created by integration test fixtures. */
public final class RoleTestAssignments {
    private static final ObjectMapper JSON = new ObjectMapper();

    private RoleTestAssignments() {}

    public static void createTables(JdbcTemplate jdbc) {
        jdbc.execute("""
            create table plm_permission_account(user_id bigint primary key);
            create table plm_permission_role(
              role_id bigserial primary key, name text, account_type text, permissions jsonb, responsibilities jsonb,
              data_scope jsonb, module_scopes jsonb not null default '{}', built_in_code text, version_no bigint default 1);
            create unique index on plm_permission_role(lower(name));
            create table plm_permission_role_member(
              role_id bigint, user_id bigint, data_scope jsonb, primary key(role_id,user_id));
            """);
    }

    public static void grant(JdbcTemplate jdbc, long userId, String type, List<String> actions,
                             List<String> responsibilities, boolean allData) {
        String name = roleName(userId);
        jdbc.update("insert into plm_permission_account(user_id) values(?) on conflict do nothing", userId);
        long roleId = jdbc.queryForObject("""
            insert into plm_permission_role(name,account_type,permissions,responsibilities,data_scope)
            values(?,?,cast(? as jsonb),cast(? as jsonb),jsonb_build_object('mode',cast(? as text),'objects','[]'::jsonb))
            on conflict(lower(name)) do update set account_type=excluded.account_type,permissions=excluded.permissions,
              responsibilities=excluded.responsibilities,data_scope=excluded.data_scope returning role_id
            """, Long.class, name, type, JSON.valueToTree(actions).toString(),
            JSON.valueToTree(responsibilities).toString(), allData ? "all" : "assigned");
        jdbc.update("insert into plm_permission_role_member(role_id,user_id) values(?,?) on conflict do nothing", roleId, userId);
    }

    public static void include(JdbcTemplate jdbc, long userId, String objectType, long id) {
        jdbc.update("""
            update plm_permission_role set data_scope=jsonb_build_object(
              'mode','selected','objects',data_scope->'objects' ||
                jsonb_build_array(jsonb_build_object('entityType',cast(? as text),'entityId',cast(? as bigint))))
            where name=?
            """, objectType, id, roleName(userId));
    }

    public static void responsibilities(JdbcTemplate jdbc, long userId, List<String> groups) {
        jdbc.update("update plm_permission_role set responsibilities=cast(? as jsonb) where name=?",
            JSON.valueToTree(groups).toString(), roleName(userId));
    }

    public static void actions(JdbcTemplate jdbc, long userId, List<String> permissions) {
        jdbc.update("update plm_permission_role set permissions=cast(? as jsonb) where name=?",
            JSON.valueToTree(permissions).toString(), roleName(userId));
    }

    private static String roleName(long userId) {
        return "Integration test account " + userId;
    }
}
