package com.yuewei.plm.module.pilot;

import java.util.*;

/** The editor and the scope evaluator share these existing PLM action keys. */
final class RolePermissionCatalog {
    record Module(String key, String navigation, String name, List<String> actions, List<String> objects) {}

    private static final List<String> PROJECT = List.of("product", "product_line");
    private static final List<String> MOLD = List.of("product", "product_line", "item", "mold");
    private static final List<String> PARTNER = List.of("partner", "supplier_profile", "customer", "product", "product_line");
    private static final List<String> DOCUMENT = List.of("product", "product_line", "item", "mold", "partner", "customer", "supplier_profile", "file");
    static final List<Module> MODULES = List.of(
        module("workbench", "工作台", "首页总览", List.of(), "dashboard:view"),
        module("workbench_tasks", "工作台", "我的待办", MOLD, "pilot:tasks"),
        module("project", "新品研发", "项目中心与新品项目", PROJECT, "project:view", "project:write", "project:publish"),
        module("application", "型号研发", "开模申请", MOLD, "mold-application:create", "mold-application:convert"),
        module("market_watch", "型号研发", "市场机型与开发机会", List.of(), "market-watch:view", "market-watch:write", "market-watch:export"),
        module("schedule", "型号研发", "开模时间管控", MOLD, "schedule:read", "schedule:write", "schedule:remind",
            "task:processing", "task:testing", "task:ship", "task:arrival", "task:acceptance"),
        module("partner", "合作产品", "产品目录、选品和交付", PARTNER, "partner:view", "partner:write", "partner:listing", "partner:listing:crm-push", "partner:delivery"),
        module("sample", "合作产品", "样品管理", PARTNER, "samples:write", "samples:view-all"),
        module("documents", "工程资料", "图纸与 3D 文件", DOCUMENT, "file:read", "documents:write", "documents:publish"),
        module("bom", "工程资料", "BOM 与工艺", PROJECT, "bom:view", "bom:write", "bom:publish", "process:view", "process:write"),
        module("finance", "费用管理", "项目成本、预算与开发费用", DOCUMENT, "finance:read", "finance:write", "finance:confirm", "finance:export"),
        module("product", "基础资料", "产品平台、型号与编码", PROJECT, "product:view", "product:write"),
        module("mold", "基础资料", "模具、共模与累计产量", MOLD, "collaboration:view", "mold:write"),
        module("inventory", "基础资料", "物料库存与分组", List.of("inventory", "material_group", "product", "product_line"), "inventory:view", "inventory:write"),
        module("supplier", "基础资料", "供应商管理", List.of("supplier_profile"), "supplier:view", "supplier:write"),
        module("customer", "基础资料", "客户管理", List.of("customer", "partner"), "customer:view", "customer:create", "customer:edit"),
        module("order", "型号研发", "需求订单与测试管理", List.of("customer", "product", "product_line"), "order:view", "production-order:view"),
        module("report", "报表中心", "报表中心", MOLD, "report:view"),
        module("system", "系统管理", "组织账号、角色与日志", List.of(), "pilot:admin", "admin:log"),
        module("approval", "系统管理", "流程配置", List.of(), "approval:view", "approval:write"),
        module("integrations", "系统管理", "系统对接", List.of(), "integration:view", "integration:write"),
        module("trial", "系统管理", "试点范围配置", List.of(), "trial:manage"),
        module("engraving_correction", "系统管理", "已确认刻码的资料纠错", MOLD, "mold:correct-engraving"),
        module("imports", "系统管理", "数据导入导出", List.of(), "admin:import", "sales-archive:manage")
    );
    static final Set<String> ADMIN_ACTIONS = MODULES.stream()
        .filter(module -> module.navigation().equals("系统管理"))
        .flatMap(module -> module.actions().stream())
        .collect(java.util.stream.Collectors.toUnmodifiableSet());
    static final Set<String> RESPONSIBILITIES = Set.of("market", "engineering", "logistics", "mexico", "production");
    static final Set<String> TYPES = Set.of("internal", "supplier", "mexico", "overseas_sales", "administrator");
    static final Set<String> EXTERNAL_TYPES = Set.of("supplier", "mexico", "overseas_sales");
    private static final Map<String, Set<String>> EXTERNAL_ACTIONS = Map.of(
        "supplier", Set.of("pilot:tasks", "task:processing", "task:testing", "task:ship", "file:read"),
        "mexico", Set.of("pilot:tasks", "task:arrival", "task:acceptance", "file:read"),
        "overseas_sales", Set.of("partner:view", "partner:listing", "partner:delivery", "dashboard:view",
            "pilot:tasks", "file:read", "documents:write"));
    static final Set<String> OBJECT_TYPES = Set.of("product", "product_line", "item", "mold", "file", "partner",
        "customer", "supplier_profile", "inventory", "material_group");
    private static final Map<String, Module> BY_ACTION = new HashMap<>();
    static {
        for (Module module : MODULES) for (String action : module.actions()) BY_ACTION.put(action, module);
    }

    private RolePermissionCatalog() {}

    private static Module module(String key, String navigation, String name, List<String> objects, String... actions) {
        return new Module(key, navigation, name, List.of(actions), objects);
    }

    static Module forAction(String action) {
        return BY_ACTION.get(action);
    }

    static boolean applies(String action, String type) {
        if (action.equals("file:read")) return type.equals("file");
        if (action.equals("pilot:tasks")) return type.equals("item") || type.equals("mold");
        if (action.equals("responsibility:engineering")) {
            return Set.of("product","item","mold","inventory","material_group","file","partner","supplier_profile").contains(type);
        }
        if (type.equals("order")) return Set.of("order:view","production-order:view").contains(action);
        if (type.equals("file") && action.equals("finance:read")) return true;
        Module module = forAction(action);
        return module != null && module.objects().contains(type);
    }

    static List<String> readActions(String type) {
        return switch (type) {
            case "product" -> List.of("project:view","product:view");
            case "mold","item" -> List.of("collaboration:view","schedule:read");
            case "partner" -> List.of("partner:view");
            case "customer" -> List.of("customer:view");
            case "supplier_profile" -> List.of("supplier:view");
            case "inventory","material_group" -> List.of("inventory:view");
            case "order" -> List.of("order:view","production-order:view");
            case "file" -> List.of("file:read");
            default -> List.of();
        };
    }

    static String accountType(String oldRole) {
        return oldRole != null && EXTERNAL_TYPES.contains(oldRole) ? oldRole : "internal";
    }

    static boolean assignable(String type, String action) {
        return BY_ACTION.containsKey(action) && (!EXTERNAL_TYPES.contains(type) || EXTERNAL_ACTIONS.get(type).contains(action));
    }

    static boolean protectedRole(RolePermission.Definition role) {
        return "administrator".equals(role.accountType()) || "crm_openapi".equals(role.builtInCode())
            || "mes_openapi".equals(role.builtInCode()) || role.permissions().stream().anyMatch(ADMIN_ACTIONS::contains);
    }

    static Set<String> responsibilities(String accountType) {
        return switch (accountType) {
            case "supplier" -> Set.of("engineering", "logistics");
            case "mexico" -> Set.of("mexico");
            case "overseas_sales" -> Set.of();
            default -> RESPONSIBILITIES;
        };
    }
}
