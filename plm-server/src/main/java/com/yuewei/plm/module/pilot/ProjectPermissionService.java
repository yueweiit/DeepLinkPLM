package com.yuewei.plm.module.pilot;

import com.yuewei.plm.common.exception.BusinessException;
import com.yuewei.plm.common.security.CurrentUser;
import com.yuewei.plm.common.security.CurrentUserResolver;
import com.yuewei.plm.module.operationlog.service.OperationLogCreateCommand;
import com.yuewei.plm.module.operationlog.service.OperationLogService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Membership of each development project. */
@Service
@RequiredArgsConstructor
public class ProjectPermissionService {
    private static final String ACTIVE_INTERNAL = """
        u.status='active' and u.deleted_flag=0 and not u.all_permissions
        and (a.role_code is null or a.role_code in ('administrator','domestic','finance'))
        """;
    private final RolePermissionStore store;
    private final JdbcTemplate jdbc;
    private final OperationLogService logs;

    record ProjectMember(long userId, String displayName, String departmentName, boolean active) {}
    record Members(long version, List<ProjectMember> members) {}
    record MemberChange(@Positive long beforeVersion, @NotNull @Size(max=1000) List<@Positive Long> userIds) {}
    record Project(long projectId, Long ownerId) {}

    Members members(long projectId) {
        CurrentUser actor = CurrentUserResolver.resolve(jdbc);
        requireOwner(project(projectId,false), actor);
        return readMembers(projectId);
    }

    List<ProjectMember> candidateMembers(long projectId, String keyword) {
        CurrentUser actor = CurrentUserResolver.resolve(jdbc);
        requireOwner(project(projectId,false), actor);
        return jdbc.query("""
            select u.user_id,u.display_name,u.department_name,true from sys_user u left join plm_pilot_account a using(user_id)
            where
            """ + ACTIVE_INTERNAL + """
            and concat_ws(' ',u.username,u.display_name,u.department_name) ilike ?
            and not exists(select 1 from plm_permission_project_member m where m.user_id=u.user_id and m.project_id=?)
            order by u.display_name,u.user_id limit 100
            """, (row,n)->member(row), "%"+keyword.trim()+"%",projectId);
    }

    @Transactional
    Members saveMembers(long projectId, MemberChange change, HttpServletRequest request) {
        store.lockEdits();
        CurrentUser actor = CurrentUserResolver.resolve(jdbc);
        requireOwner(project(projectId,true), actor);
        Members before = readMembers(projectId);
        if (before.version()!=change.beforeVersion()) throw conflict();
        Set<Long> current = new LinkedHashSet<>();
        before.members().forEach(member->current.add(member.userId()));
        Set<Long> proposed = new LinkedHashSet<>(change.userIds());
        for (long userId : proposed) {
            if (current.contains(userId)) continue;
            boolean eligible = Boolean.TRUE.equals(jdbc.queryForObject("""
                select exists(select 1 from sys_user u left join plm_pilot_account a using(user_id) where u.user_id=? and
                """ + ACTIVE_INTERNAL + ")", Boolean.class,userId));
            if (!eligible) throw invalid("只能添加已启用的内部账号");
            jdbc.update("insert into plm_permission_project_member(project_id,user_id) values(?,?)",projectId,userId);
        }
        for (long userId : current) {
            if (!proposed.contains(userId)) jdbc.update(
                "delete from plm_permission_project_member where project_id=? and user_id=?",projectId,userId);
        }
        if (current.equals(proposed)) return before;
        jdbc.update("""
            insert into plm_permission_project_revision(project_id,version_no) values(?,2)
            on conflict(project_id) do update set version_no=plm_permission_project_revision.version_no+1
            """, projectId);
        Members after = readMembers(projectId);
        audit("PERMISSION_PROJECT_MEMBERS_SAVE",projectId,Map.of("before",current,"after",proposed),request,actor);
        return after;
    }

    private Members readMembers(long projectId) {
        Long version = jdbc.queryForObject("""
            select coalesce((select version_no from plm_permission_project_revision where project_id=?),1)
            """, Long.class,projectId);
        List<ProjectMember> rows = jdbc.query("""
            select u.user_id,u.display_name,u.department_name,u.status='active' from plm_permission_project_member m
            join sys_user u using(user_id) where m.project_id=? order by u.display_name,u.user_id
            """,(r,n)->member(r),projectId);
        return new Members(Objects.requireNonNull(version),rows);
    }

    private static ProjectMember member(java.sql.ResultSet row) throws java.sql.SQLException {
        return new ProjectMember(row.getLong(1),row.getString(2),row.getString(3),row.getBoolean(4));
    }

    private Project project(long id, boolean lock) {
        if (!store.available()) throw invalid("项目授权暂未启用");
        return jdbc.query("select product_id,owner_user_id from plm_product where deleted_flag=0 and product_id=?"
                + " and (development_mode='launch_v1' or product_type='model_variant')" + (lock?" for update":""),
            (row,n)->new Project(row.getLong(1),row.getObject(2,Long.class)),id).stream().findFirst()
            .orElseThrow(()->invalid("项目不存在"));
    }

    private void requireOwner(Project project, CurrentUser actor) {
        if (actor.allPermissions()) return;
        boolean external = Boolean.TRUE.equals(jdbc.queryForObject("""
            select exists(select 1 from plm_pilot_account where user_id=? and role_code in ('supplier','mexico','overseas_sales'))
            """,Boolean.class,actor.userId()));
        if (external || !Objects.equals(project.ownerId(),actor.userId())) {
            throw new BusinessException(40103,"仅项目负责人或管理员可以维护项目成员");
        }
    }

    private void audit(String action,long projectId,Object detail,HttpServletRequest request,CurrentUser actor) {
        logs.logRequired(OperationLogCreateCommand.builder().action(action).businessType("PRODUCT")
            .businessId(Long.toString(projectId)).detailJson(store.encode(detail)).request(request).build(),actor);
    }

    private static BusinessException conflict() { return new BusinessException(40901,"项目成员已变化，请刷新后重试"); }
    private static BusinessException invalid(String message) { return new BusinessException(40001,message); }
}
