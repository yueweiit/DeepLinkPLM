package com.yuewei.plm.module.pilot;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.*;

public final class RolePermission {
    private RolePermission() {}

    public record ObjectScope(@NotBlank String entityType, @Positive long entityId) {}

    public record Scope(@NotBlank String mode, @Size(max = 1000) List<@Valid ObjectScope> objects) {
        public Scope {
            objects = objects == null ? List.of() : List.copyOf(objects);
        }
        static Scope assigned() { return new Scope("assigned", List.of()); }
        static Scope all() { return new Scope("all", List.of()); }
    }

    public record Definition(long roleId, String name, String accountType, String builtInCode,
                             List<String> permissions, List<String> responsibilities,
                             Scope dataScope, Map<String, Scope> moduleScopes, long version) {}

    public record RoleInput(@NotBlank @Size(max = 80) String name, @NotBlank String accountType,
                            @NotNull @Size(max = 100) List<@NotBlank String> permissions,
                            @NotNull @Size(max = 5) List<@NotBlank String> responsibilities,
                            @NotNull @Valid Scope dataScope, @Size(max = 24) Map<String, @Valid Scope> moduleScopes,
                            @Positive Long beforeVersion) {}

    public record Member(long userId, String username, String displayName, String departmentName,
                         String status, Scope scope) {}
    public record Members(Definition role, List<Member> members) {}
    public record MemberInput(@Positive long userId, @Valid Scope scope) {}
    public record MembersInput(@Positive long beforeVersion, @NotNull @Size(max = 1000) List<@Valid MemberInput> upsert,
                               @NotNull @Size(max = 1000) List<@Positive Long> remove) {}

    public record Assignment(@Positive long roleId, @Valid Scope scope) {}
    public record AccountRoles(long userId, long version, List<Assignment> assignments) {}
    public record AccountRolesInput(@Positive long beforeVersion,
                                    @NotNull @Size(max = 100) List<@Valid Assignment> assignments) {}

    public record AccountInput(@NotBlank @Pattern(regexp = "[A-Za-z0-9_.@-]{3,64}") String username,
                               @NotBlank @Size(max = 64) String displayName, @NotBlank @Size(max = 64) String departmentName,
                               @NotBlank @Pattern(regexp = "active|inactive") String status,
                               @Size(max = 128) String dingtalkUserId, @Size(max = 128) String password,
                               @Positive Long beforeVersion, String accountType) {}

    public record AccountRoleChanges(@NotNull @Size(max = 100) List<@NotNull @Valid Assignment> assignments) {}

    public record AccountConfigurationInput(@Positive Long beforeVersion, @Valid AccountInput account,
                                            @Valid AccountRoleChanges roles, String preferredTimeZone) {}

    record Grant(Definition role, Scope memberScope) {
        boolean permits(String action) { return role.permissions().contains(action); }
        Scope scope(String action) {
            var module = RolePermissionCatalog.forAction(action);
            return module == null ? role.dataScope() : role.moduleScopes().getOrDefault(module.key(), role.dataScope());
        }
    }
}
