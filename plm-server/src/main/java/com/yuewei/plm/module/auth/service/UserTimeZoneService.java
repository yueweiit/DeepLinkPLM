package com.yuewei.plm.module.auth.service;

import com.yuewei.plm.common.exception.BusinessException;
import com.yuewei.plm.module.operationlog.service.OperationLogCreateCommand;
import com.yuewei.plm.module.operationlog.service.OperationLogService;
import com.yuewei.plm.module.pilot.PilotAccessService;
import com.yuewei.plm.module.pilot.RolePermissionService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class UserTimeZoneService {
    private static final String DEFAULT_TIME_ZONE = "Asia/Shanghai";
    private final JdbcTemplate jdbc;
    private final PilotAccessService access;
    private final OperationLogService logs;
    @org.springframework.beans.factory.annotation.Autowired
    private RolePermissionService roles;

    public record Input(
        @NotNull @Pattern(regexp = "Asia/Shanghai|America/Mexico_City|America/Tijuana|America/Cancun") String preferredTimeZone,
        @NotNull @Pattern(regexp = "Asia/Shanghai|America/Mexico_City|America/Tijuana|America/Cancun") String originalPreferredTimeZone) {}
    public record Result(long userId, String preferredTimeZone) {}

    @Transactional
    public Result save(Long requestedUserId, Input input, HttpServletRequest request) {
        var actor = access.actor();
        long userId = requestedUserId == null ? actor.userId() : requestedUserId;
        if (requestedUserId != null) {
            if (roles == null) access.requireAdministrator();
            else roles.requireManagedAccount(userId);
        }
        var rows = jdbc.queryForList(
            "select preferred_time_zone from sys_user where user_id=? and deleted_flag=0 for update", userId);
        if (rows.isEmpty()) throw new BusinessException(40401, "账号不存在");
        String before = rows.get(0).get("preferred_time_zone") == null
            ? DEFAULT_TIME_ZONE : rows.get(0).get("preferred_time_zone").toString();
        if (!before.equals(input.originalPreferredTimeZone()))
            throw new BusinessException(40901, "时区设置已变更，请刷新后重试");
        if (before.equals(input.preferredTimeZone())) return new Result(userId, before);
        jdbc.update("update sys_user set preferred_time_zone=?,updated_at=now(),updated_by=? where user_id=?",
            input.preferredTimeZone(), actor.username(), userId);
        logs.logRequired(OperationLogCreateCommand.builder()
            .action("USER_TIME_ZONE_UPDATE").businessType("USER").businessId(String.valueOf(userId))
            .detailJson("{\"before\":\"" + before + "\",\"after\":\"" + input.preferredTimeZone() + "\"}")
            .request(request).build(), actor);
        return new Result(userId, input.preferredTimeZone());
    }
}
