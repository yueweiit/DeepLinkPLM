package com.yuewei.plm.module.pilot;

import com.yuewei.plm.common.util.RequestIdUtil;
import com.yuewei.plm.common.vo.ResponseVO;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.time.OffsetDateTime;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;
import static com.yuewei.plm.module.pilot.RolePermission.*;

@RestController
@RequiredArgsConstructor
@Validated
@RequestMapping("/api/v1/pilot/role-permissions")
public class RolePermissionController {
    private final RolePermissionService service;

    @GetMapping("/accounts") public ResponseVO<?> accounts(HttpServletRequest request) {
        return ok(service.accounts(), request);
    }
    @PostMapping("/accounts") public ResponseVO<?> createAccount(@Valid @RequestBody AccountInput input, HttpServletRequest request) {
        return ok(Map.of("userId", service.saveAccount(null, input, request)), request);
    }
    @PutMapping("/accounts/{id}") public ResponseVO<?> saveAccount(@PathVariable @Positive long id,
                @Valid @RequestBody AccountInput input, HttpServletRequest request) {
        return ok(Map.of("userId", service.saveAccount(id, input, request)), request);
    }
    @GetMapping("/accounts/{id}/roles") public ResponseVO<?> accountRoles(@PathVariable @Positive long id, HttpServletRequest request) {
        return ok(service.accountRoles(id), request);
    }
    @PutMapping("/accounts/{id}/roles") public ResponseVO<?> saveAccountRoles(@PathVariable @Positive long id,
                @Valid @RequestBody AccountRolesInput input, HttpServletRequest request) {
        return ok(service.saveAccountRoles(id, input, request), request);
    }
    @PostMapping("/accounts/configuration") public ResponseVO<?> createConfiguredAccount(
                @Valid @RequestBody AccountConfigurationInput input, HttpServletRequest request) {
        return ok(Map.of("userId", service.saveAccountConfiguration(null, input, request)), request);
    }
    @PutMapping("/accounts/{id}/configuration") public ResponseVO<?> saveAccountConfiguration(@PathVariable @Positive long id,
                @Valid @RequestBody AccountConfigurationInput input, HttpServletRequest request) {
        return ok(Map.of("userId", service.saveAccountConfiguration(id, input, request)), request);
    }
    @GetMapping("/catalog") public ResponseVO<?> catalog(HttpServletRequest request) {
        return ok(service.catalog(), request);
    }
    @GetMapping("/roles") public ResponseVO<?> roles(HttpServletRequest request) {
        return ok(service.roles(), request);
    }
    @PostMapping("/roles") public ResponseVO<?> createRole(@Valid @RequestBody RoleInput input, HttpServletRequest request) {
        return ok(service.saveRole(null, input, request), request);
    }
    @PutMapping("/roles/{id}") public ResponseVO<?> saveRole(@PathVariable @Positive long id,
                @Valid @RequestBody RoleInput input, HttpServletRequest request) {
        return ok(service.saveRole(id, input, request), request);
    }
    @DeleteMapping("/roles/{id}") public ResponseVO<?> deleteRole(@PathVariable @Positive long id,
                @RequestParam @Positive long beforeVersion, HttpServletRequest request) {
        service.deleteRole(id, beforeVersion, request);
        return ok(Map.of("roleId", id), request);
    }
    @GetMapping("/roles/{id}/members") public ResponseVO<?> members(@PathVariable @Positive long id, HttpServletRequest request) {
        return ok(service.members(id), request);
    }
    @PutMapping("/roles/{id}/members") public ResponseVO<?> saveMembers(@PathVariable @Positive long id,
                @Valid @RequestBody MembersInput input, HttpServletRequest request) {
        return ok(service.saveMembers(id, input, request), request);
    }
    @GetMapping("/scope-options") public ResponseVO<?> scopeOptions(@RequestParam String type,
                @RequestParam(defaultValue = "") @Size(max = 128) String keyword, HttpServletRequest request) {
        return ok(service.options(type, keyword), request);
    }

    private <T> ResponseVO<T> ok(T data, HttpServletRequest request) {
        return ResponseVO.success(data, RequestIdUtil.getRequestId(request), OffsetDateTime.now());
    }
}
