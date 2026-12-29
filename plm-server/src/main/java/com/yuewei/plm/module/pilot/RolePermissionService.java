package com.yuewei.plm.module.pilot;

import com.yuewei.plm.common.exception.BusinessException;
import com.yuewei.plm.common.security.CurrentUser;
import com.yuewei.plm.common.security.CurrentUserResolver;
import com.yuewei.plm.module.operationlog.service.*;
import jakarta.servlet.http.HttpServletRequest;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static com.yuewei.plm.module.pilot.RolePermission.*;

@Service
@RequiredArgsConstructor
public class RolePermissionService {
    private final RolePermissionStore store;
    private final JdbcTemplate jdbc;
    private final PilotAccessService access;
    private final PilotUserService users;
    private final PasswordEncoder passwords;
    private final OperationLogService logs;

    Map<String,Object> catalog() {
        requireRoleManagement();
        boolean administrator = access.actor().allPermissions();
        var actions = new LinkedHashMap<String,List<String>>();
        var responsibilities = new LinkedHashMap<String,Set<String>>();
        for (String type : RolePermissionCatalog.TYPES) {
            if ("administrator".equals(type)) continue;
            actions.put(type,RolePermissionCatalog.MODULES.stream().flatMap(m->m.actions().stream())
                .filter(action->RolePermissionCatalog.assignable(type,action)
                    && (administrator || !RolePermissionCatalog.ADMIN_ACTIONS.contains(action))).toList());
            responsibilities.put(type,RolePermissionCatalog.responsibilities(type));
        }
        return Map.of("modules",RolePermissionCatalog.MODULES,"actions",actions,"responsibilities",responsibilities);
    }

    List<Definition> roles() {
        requireRoleManagement();
        return store.roles();
    }

    List<Map<String, Object>> accounts() {
        requireRoleManagement();
        var roleNames = new HashMap<Long, List<Map<String, Object>>>();
        for (var row : jdbc.queryForList("""
            select m.user_id,r.role_id as "roleId",r.name from plm_permission_role_member m
            join plm_permission_role r using(role_id) order by r.role_id
            """)) {
            long userId = ((Number) row.remove("user_id")).longValue();
            roleNames.computeIfAbsent(userId, id -> new ArrayList<>()).add(row);
        }
        List<Map<String,Object>> rows;
        try {
            rows = jdbc.queryForList("""
                select u.user_id as "userId",u.username,u.display_name as "displayName",u.department_name as "departmentName",
                       u.status,u.preferred_language as "preferredLanguage",u.preferred_time_zone as "preferredTimeZone",
                       u.all_permissions as "allPermissions",p.role_code as "roleCode",p.dingtalk_user_id as "dingtalkUserId",
                       coalesce(v.version_no,1) version
                from sys_user u left join plm_pilot_account p using(user_id)
                left join plm_permission_account v using(user_id)
                where u.deleted_flag=0 order by u.username,u.user_id
                """);
        } catch (org.springframework.dao.DataAccessException ignored) {
            rows = jdbc.queryForList("""
                select u.user_id as "userId",u.username,u.display_name as "displayName",u.department_name as "departmentName",
                       u.status,u.preferred_language as "preferredLanguage",u.all_permissions as "allPermissions",
                       p.role_code as "roleCode",p.dingtalk_user_id as "dingtalkUserId",coalesce(v.version_no,1) version
                from sys_user u left join plm_pilot_account p using(user_id)
                left join plm_permission_account v using(user_id)
                where u.deleted_flag=0 order by u.username,u.user_id
                """);
        }
        for (var row : rows) {
            row.put("accountType", RolePermissionCatalog.accountType((String) row.get("roleCode")));
            row.put("roles", roleNames.getOrDefault(((Number) row.get("userId")).longValue(), List.of()));
        }
        return rows;
    }

    @Transactional
    long saveAccountConfiguration(Long id, AccountConfigurationInput input, HttpServletRequest request) {
        CurrentUser actor = editor();
        var identity = input.account();
        var roles = input.roles();
        boolean created = id == null && identity != null;
        if (identity == null && (id == null || roles == null)) {
            throw invalid("请填写要保存的账号信息或角色");
        }
        if (identity != null) {
            id = writeAccount(id, identity, input.beforeVersion(), request, actor);
        }
        if (roles != null) {
            Long version = input.beforeVersion();
            if (identity != null) version = store.version(id);
            writeAccountRoles(id, roles, version, request, actor);
        }
        String requestedTimeZone = input.preferredTimeZone();
        if (requestedTimeZone == null && created && identity != null && "mexico".equals(identity.accountType())) {
            requestedTimeZone = "America/Mexico_City";
        }
        if (requestedTimeZone != null) {
            if (id == null) throw invalid("账号不存在");
            Long version = identity != null || roles != null ? store.version(id) : input.beforeVersion();
            writePreferredTimeZone(id, requestedTimeZone, version, request, actor);
        }
        return id;
    }

    private void writePreferredTimeZone(long userId, String timeZone, Long beforeVersion,
                                       HttpServletRequest request, CurrentUser actor) {
        if (!SUPPORTED_TIME_ZONES.contains(timeZone)) throw invalid("时区设置无效");
        var before = account(userId);
        requireManagedAccount(actor, before);
        checkVersion(store.version(userId), beforeVersion);
        String current;
        try {
            current = jdbc.queryForObject("select preferred_time_zone from sys_user where user_id=?", String.class, userId);
        } catch (org.springframework.dao.DataAccessException ignored) {
            throw invalid("当前数据库尚未完成时区迁移");
        }
        if (Objects.equals(current, timeZone)) return;
        jdbc.update("update sys_user set preferred_time_zone=?,updated_at=now(),updated_by=? where user_id=?",
            timeZone, actor.username(), userId);
        bumpAccount(userId);
        audit("USER_TIME_ZONE_UPDATE", "PILOT_USER", userId,
            Map.of("preferredTimeZone", current), Map.of("preferredTimeZone", timeZone), request, actor);
    }

    private static final Set<String> SUPPORTED_TIME_ZONES = Set.of(
        "Asia/Shanghai", "America/Mexico_City", "America/Tijuana", "America/Cancun");

    @Transactional
    long saveAccount(Long id, AccountInput input, HttpServletRequest request) {
        return writeAccount(id, input, input.beforeVersion(), request, editor());
    }

    private long writeAccount(Long id, AccountInput input, Long beforeVersion, HttpServletRequest request, CurrentUser actor) {
        String ding = nullable(input.dingtalkUserId());
        if (id == null) {
            String accountType = Objects.requireNonNullElse(input.accountType(), "internal");
            if (!RolePermissionCatalog.TYPES.contains(accountType) || "administrator".equals(accountType)) {
                throw invalid("请选择有效的账号类型");
            }
            long userId = users.createManagedAccount(input, accountType, request, actor);
            store.ensureAccount(userId);
            return userId;
        }
        var before = account(id);
        requireManagedAccount(actor, before);
        store.ensureAccount(id);
        checkVersion(store.version(id), beforeVersion);
        if (!input.username().equals(before.get("username"))) throw invalid("登录账号创建后不能修改");
        if (ding != null && number("select count(*) from plm_pilot_account where dingtalk_user_id=? and user_id<>?", ding, id) > 0) {
            throw invalid("钉钉身份已关联其他账号");
        }
        String password = nullable(input.password());
        if (password != null && input.password().length() < 12) throw invalid("新密码须至少12位");
        jdbc.update("""
            update sys_user set user_name=?,display_name=?,department_name=?,status=?,updated_at=now(),updated_by=?
            where user_id=?
            """, input.displayName().trim(), input.displayName().trim(), input.departmentName().trim(),
            input.status(), actor.username(), id);
        if (password != null) {
            jdbc.update("update sys_user set password_hash=? where user_id=?", passwords.encode(input.password()), id);
        }
        int updated = jdbc.update("update plm_pilot_account set dingtalk_user_id=?,updated_at=now(),updated_by=? where user_id=?",
            ding, actor.username(), id);
        if (updated == 0 && ding != null) {
            jdbc.update("""
                insert into plm_pilot_account(user_id,role_code,dingtalk_user_id,created_by,updated_by)
                values(?,'domestic',?,?,?)
                """, id, ding, actor.username(), actor.username());
        }
        checkActiveAdministrator();
        bumpAccount(id);
        audit("PERMISSION_ACCOUNT_SAVE", "PILOT_USER", id, before, account(id), request, actor);
        return id;
    }

    @Transactional
    Definition saveRole(Long id, RoleInput input, HttpServletRequest request) {
        CurrentUser actor = editor();
        Definition before = id == null ? null : store.role(id);
        if (before != null) {
            checkVersion(before.version(), input.beforeVersion());
            if ("administrator".equals(before.accountType())) throw invalid("系统管理员角色的权限固定");
            requireManagedRole(actor, before);
            if (!before.accountType().equals(input.accountType())) throw invalid("复制为新角色后可以选择其他账号类型");
        }
        if (!RolePermissionCatalog.TYPES.contains(input.accountType()) || "administrator".equals(input.accountType())) {
            throw invalid("请选择有效的角色适用账号");
        }
        String name = input.name().trim();
        if (number("select count(*) from plm_permission_role where lower(name)=lower(?) and role_id<>?",
            name, id == null ? -1L : id) > 0) throw invalid("角色名称已存在");
        var actions = new LinkedHashSet<>(input.permissions());
        if (!actor.allPermissions() && actions.stream().anyMatch(RolePermissionCatalog.ADMIN_ACTIONS::contains)) {
            throw forbidden("系统管理权限由管理员授权");
        }
        if (!actions.stream().allMatch(a -> RolePermissionCatalog.assignable(input.accountType(), a))) {
            throw invalid("部分操作超出该账号类型的可授权范围");
        }
        var groups = new LinkedHashSet<>(input.responsibilities());
        if (!RolePermissionCatalog.responsibilities(input.accountType()).containsAll(groups)) {
            throw invalid("字段职责超出该账号类型的可授权范围");
        }
        Scope base = validateScope(input.dataScope(), before == null ? null : before.dataScope(), input.accountType(), RolePermissionCatalog.OBJECT_TYPES);
        var modules = new LinkedHashMap<String, Scope>();
        for (var entry : Objects.requireNonNullElse(input.moduleScopes(), Map.<String, Scope>of()).entrySet()) {
            var module = RolePermissionCatalog.MODULES.stream().filter(m -> m.key().equals(entry.getKey()) && !m.objects().isEmpty())
                .findFirst().orElseThrow(() -> invalid("业务模块不支持单独的数据范围"));
            modules.put(module.key(), validateScope(entry.getValue(), before == null ? null : before.moduleScopes().get(module.key()),
                input.accountType(), Set.copyOf(module.objects())));
        }
        if (id == null) {
            id = jdbc.queryForObject("""
                insert into plm_permission_role(name,account_type,permissions,responsibilities,data_scope,module_scopes)
                values(?,?,?::jsonb,?::jsonb,?::jsonb,?::jsonb) returning role_id
                """, Long.class, name, input.accountType(), store.encode(actions), store.encode(groups), store.encode(base), store.encode(modules));
        } else {
            jdbc.update("""
                update plm_permission_role set name=?,permissions=?::jsonb,responsibilities=?::jsonb,
                  data_scope=?::jsonb,module_scopes=?::jsonb,version_no=version_no+1 where role_id=?
                """, name, store.encode(actions), store.encode(groups), store.encode(base), store.encode(modules), id);
        }
        Definition saved = store.role(id);
        audit("PERMISSION_ROLE_SAVE", "PERMISSION_ROLE", id, before, saved, request, actor);
        return saved;
    }

    @Transactional
    void deleteRole(long roleId, long beforeVersion, HttpServletRequest request) {
        CurrentUser actor = editor();
        var role = store.role(roleId);
        checkVersion(role.version(), beforeVersion);
        if ("administrator".equals(role.accountType())) throw invalid("管理员角色必须保留");
        requireManagedRole(actor, role);
        if (!store.members(roleId).isEmpty()) throw invalid("请先移除该角色的成员");
        jdbc.update("delete from plm_permission_role_member where role_id=?", roleId);
        jdbc.update("delete from plm_permission_role where role_id=?", roleId);
        audit("PERMISSION_ROLE_DELETE", "PERMISSION_ROLE", roleId, role, null, request, actor);
    }

    Members members(long roleId) {
        requireRoleManagement();
        return new Members(store.role(roleId), store.members(roleId));
    }

    AccountRoles accountRoles(long userId) {
        requireRoleManagement();
        return readAccountRoles(userId);
    }

    private AccountRoles readAccountRoles(long userId) {
        account(userId);
        return new AccountRoles(userId, store.version(userId), store.assignments(userId));
    }

    @Transactional
    AccountRoles saveAccountRoles(long userId, AccountRolesInput input, HttpServletRequest request) {
        var roles = new AccountRoleChanges(input.assignments());
        return writeAccountRoles(userId, roles, input.beforeVersion(), request, editor());
    }

    private AccountRoles writeAccountRoles(long userId, AccountRoleChanges input, Long beforeVersion,
                                           HttpServletRequest request, CurrentUser actor) {
        var account = account(userId);
        requireManagedAccount(actor, account);
        store.ensureAccount(userId);
        checkVersion(store.version(userId), beforeVersion);
        var before = readAccountRoles(userId);
        var current = new LinkedHashMap<Long, Scope>();
        before.assignments().forEach(entry -> current.put(entry.roleId(), entry.scope()));
        var proposed = new LinkedHashMap<Long, Scope>();
        for (Assignment assignment : input.assignments()) {
            if (proposed.containsKey(assignment.roleId())) throw invalid("同一角色只能配置一次");
            var role = store.role(assignment.roleId());
            requireManagedRole(actor, role);
            requireAssignable(role, account);
            proposed.put(role.roleId(), validateMemberScope(role, assignment.scope(), current.get(role.roleId())));
        }
        var touched = new LinkedHashSet<Long>();
        for (long roleId : current.keySet()) {
            if (!proposed.containsKey(roleId)) {
                removeMember(roleId, userId);
                touched.add(roleId);
            }
        }
        proposed.forEach((roleId, scope) -> {
            if (!current.containsKey(roleId) || !Objects.equals(current.get(roleId), scope)) {
                putMember(roleId, userId, scope);
                touched.add(roleId);
            }
        });
        syncAdministrator(userId);
        checkActiveAdministrator();
        bumpAccount(userId);
        touched.forEach(this::bumpRole);
        var saved = readAccountRoles(userId);
        audit("PERMISSION_ACCOUNT_ROLES_SAVE", "PILOT_USER", userId, before, saved, request, actor);
        return saved;
    }

    @Transactional
    Members saveMembers(long roleId, MembersInput input, HttpServletRequest request) {
        CurrentUser actor = editor();
        var before = new Members(store.role(roleId), store.members(roleId));
        checkVersion(before.role().version(), input.beforeVersion());
        requireManagedRole(actor, before.role());
        var current = new LinkedHashMap<Long, Scope>();
        before.members().forEach(entry -> current.put(entry.userId(), entry.scope()));
        var changed = new LinkedHashSet<Long>();
        for (long userId : input.remove()) {
            if (current.containsKey(userId)) {
                var member = account(userId);
                requireManagedAccount(actor, member);
                removeMember(roleId, userId);
                changed.add(userId);
            }
        }
        var submitted = new HashSet<>(input.remove());
        for (MemberInput entry : input.upsert()) {
            if (!submitted.add(entry.userId())) throw invalid("成员变更包含重复账号");
            var member = account(entry.userId());
            requireManagedAccount(actor, member);
            requireAssignable(before.role(), member);
            Scope scope = validateMemberScope(before.role(), entry.scope(), current.get(entry.userId()));
            store.ensureAccount(entry.userId());
            putMember(roleId, entry.userId(), scope);
            changed.add(entry.userId());
        }
        changed.forEach(userId -> {
            syncAdministrator(userId);
            bumpAccount(userId);
        });
        checkActiveAdministrator();
        bumpRole(roleId);
        var after = new Members(store.role(roleId), store.members(roleId));
        audit("PERMISSION_ROLE_MEMBERS_SAVE", "PERMISSION_ROLE", roleId, before, after, request, actor);
        return after;
    }

    List<Map<String, Object>> options(String type, String keyword) {
        requireRoleManagement();
        if (!RolePermissionCatalog.OBJECT_TYPES.contains(type)) throw invalid("业务对象类型无效");
        if (!Set.of("product_line", "inventory", "material_group").contains(type)) {
            return users.managedScopeOptions(type, keyword);
        }
        String sql = switch (type) {
            case "product_line" -> "select product_id id,concat_ws(' / ',product_code,product_name) label from plm_product where deleted_flag=0 and product_type='product_line' and development_mode is distinct from 'launch_v1'";
            case "inventory" -> "select inventory_id id,concat_ws(' / ',inventory_code,inventory_name) label from plm_inventory where deleted_flag=0";
            default -> "select material_group_id id,display_name label from plm_material_group where deleted_flag=0";
        };
        return jdbc.queryForList("select * from (" + sql + ") s where label ilike ? order by label,id limit 100",
            "%" + Objects.toString(keyword, "").strip() + "%");
    }

    private Scope validateMemberScope(Definition role, Scope scope, Scope before) {
        if (scope == null) return null;
        if ("administrator".equals(role.accountType())) throw invalid("管理员角色的数据范围固定");
        if ("all".equals(scope.mode())) throw invalid("请选择较小的数据范围，沿用角色时可以不单独设置");
        return validateScope(scope, before, role.accountType(), RolePermissionCatalog.OBJECT_TYPES);
    }

    private Scope validateScope(Scope scope, Scope before, String type, Set<String> objects) {
        if (scope == null || !Set.of("all", "assigned", "own", "selected").contains(scope.mode())) {
            throw invalid("请选择有效的数据范围");
        }
        if (RolePermissionCatalog.EXTERNAL_TYPES.contains(type) && "all".equals(scope.mode())) {
            throw invalid("外部协作角色需限定数据范围");
        }
        if (!"selected".equals(scope.mode())) {
            if (!scope.objects().isEmpty()) throw invalid("指定对象只适用于自选范围");
            return scope;
        }
        if (scope.objects().isEmpty()) throw invalid("请至少选择一个业务对象");
        var selected = new LinkedHashSet<>(scope.objects());
        for (ObjectScope object : selected) {
            if (!objects.contains(object.entityType()) || object.entityId() < 1) throw invalid("此范围不支持所选对象类型");
            if (before != null && before.objects().contains(object)) continue;
            String criteria = switch (object.entityType()) {
                case "product" -> "plm_product where product_id=?";
                case "product_line" -> "plm_product where product_id=? and product_type='product_line' and development_mode is distinct from 'launch_v1'";
                case "item" -> "plm_collaboration_item where item_id=?";
                case "mold" -> "plm_collaboration_mold_set where mold_set_id=?";
                case "file" -> "plm_attachment where attachment_id=?";
                case "partner" -> "plm_partner_record where record_id=?";
                case "customer" -> "plm_customer where customer_id=?";
                case "supplier_profile" -> "plm_supplier_profile where supplier_id=?";
                case "inventory" -> "plm_inventory where inventory_id=?";
                case "material_group" -> "plm_material_group where material_group_id=?";
                default -> throw invalid("业务对象类型无效");
            };
            if (number("select count(*) from " + criteria + " and deleted_flag=0", object.entityId()) == 0) {
                throw invalid("所选业务对象已失效，请刷新后重新选择");
            }
        }
        return new Scope(scope.mode(), List.copyOf(selected));
    }

    private void requireAssignable(Definition role, Map<String, Object> account) {
        String accountType = RolePermissionCatalog.accountType((String) account.get("role_code"));
        if (!role.accountType().equals(accountType)
            && !("administrator".equals(role.accountType()) && "internal".equals(accountType))) {
            throw invalid("此角色与账号类型不匹配");
        }
    }

    private void putMember(long roleId, long userId, Scope scope) {
        jdbc.update("""
            insert into plm_permission_role_member(role_id,user_id,data_scope) values(?,?,?::jsonb)
            on conflict(role_id,user_id) do update set data_scope=excluded.data_scope
            """, roleId, userId, scope == null ? null : store.encode(scope));
    }

    private void removeMember(long roleId, long userId) {
        jdbc.update("delete from plm_permission_role_member where role_id=? and user_id=?", roleId, userId);
    }

    private void syncAdministrator(long userId) {
        jdbc.update("""
            update sys_user u set all_permissions=exists(
                select 1 from plm_permission_role_member m join plm_permission_role r using(role_id)
                where m.user_id=u.user_id and r.built_in_code='administrator'
            ) where u.user_id=?
            """, userId);
    }

    private void checkActiveAdministrator() {
        if (number("select count(*) from sys_user where deleted_flag=0 and status='active' and all_permissions") == 0) {
            throw invalid("至少需要保留一位已启用的系统管理员");
        }
    }

    private Map<String, Object> account(long userId) {
        return jdbc.queryForList("""
            select u.user_id,u.username,u.display_name,u.department_name,u.status,u.all_permissions,
                   p.role_code,p.dingtalk_user_id
            from sys_user u left join plm_pilot_account p using(user_id)
            where u.user_id=? and u.deleted_flag=0
            """, userId).stream().findFirst().orElseThrow(() -> invalid("账号不存在"));
    }

    private long number(String sql, Object... args) {
        return Objects.requireNonNull(jdbc.queryForObject(sql, Long.class, args));
    }

    private void bumpAccount(long userId) {
        jdbc.update("update plm_permission_account set version_no=version_no+1 where user_id=?", userId);
    }

    private void bumpRole(long roleId) {
        jdbc.update("update plm_permission_role set version_no=version_no+1 where role_id=?", roleId);
    }

    private void requireRoleManagement() {
        access.requirePermission("pilot:admin");
        if (!store.available()) throw invalid("角色权限管理暂未启用");
    }

    public void requireManagedAccount(long userId) {
        requireManagedAccount(editor(), account(userId));
    }

    private CurrentUser editor() {
        requireRoleManagement();
        store.lockEdits();
        CurrentUser actor = CurrentUserResolver.resolve(jdbc);
        if (!actor.allPermissions() && accountGrants(account(actor.userId())).stream().noneMatch(grant -> grant.permits("pilot:admin"))) {
            throw forbidden("没有权限：pilot:admin");
        }
        return actor;
    }

    private List<Grant> accountGrants(Map<String, Object> account) {
        long userId = ((Number) account.get("user_id")).longValue();
        return store.grants(userId, RolePermissionCatalog.accountType((String) account.get("role_code")));
    }

    private void requireManagedAccount(CurrentUser actor, Map<String, Object> account) {
        if (!actor.allPermissions() && (Boolean.TRUE.equals(account.get("all_permissions"))
            || accountGrants(account).stream().anyMatch(grant -> RolePermissionCatalog.protectedRole(grant.role())))) {
            throw forbidden("具有系统管理权限的账号由管理员维护");
        }
    }

    private void requireManagedRole(CurrentUser actor, Definition role) {
        if (!actor.allPermissions() && RolePermissionCatalog.protectedRole(role)) {
            throw forbidden("具有系统管理权限的角色由管理员维护");
        }
    }

    private void checkVersion(long current, Long expected) {
        if (expected == null || current != expected) throw new BusinessException(40901, "配置已被修改，请刷新后重试");
    }

    private void audit(String action, String type, long id, Object before, Object after, HttpServletRequest request, CurrentUser actor) {
        var changes = new LinkedHashMap<String, Object>();
        changes.put("before", before);
        changes.put("after", after);
        logs.logRequired(OperationLogCreateCommand.builder().action(action).businessType(type).businessId(Long.toString(id))
            .detailJson(store.encode(changes)).request(request).build(), actor);
    }

    private static String nullable(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static BusinessException invalid(String message) {
        return new BusinessException(40001, message);
    }

    private static BusinessException forbidden(String message) {
        return new BusinessException(40103, message);
    }
}
