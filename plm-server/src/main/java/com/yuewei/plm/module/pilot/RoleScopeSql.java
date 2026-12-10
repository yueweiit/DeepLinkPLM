package com.yuewei.plm.module.pilot;

import com.yuewei.plm.module.project.ProjectBusinessLinks;
import java.util.*;
import java.util.function.BiFunction;
import java.util.function.Function;
import static com.yuewei.plm.module.pilot.RolePermission.Scope;

/** Typed business relations used for both collection queries and point authorization. */
final class RoleScopeSql {
    private RoleScopeSql() {}

    static String clause(Scope scope, long userId, String type, String id) {
        return clause(scope, userId, type, id, project -> "true");
    }

    static String clause(Scope scope, long userId, String type, String id, Function<String,String> projectAccess) {
        if (type.equals("file")) {
            BiFunction<String,String,String> permits = (kind,value) -> clause(scope,userId,kind,value,projectAccess);
            String direct = switch (scope.mode()) {
                case "all" -> "true";
                case "own" -> own(type,id,userId);
                case "assigned" -> assigned(type,id,userId);
                case "selected" -> selected(scope,type,id);
                default -> "false";
            };
            String partner = "exists(select 1 from plm_partner_file bf where bf.attachment_id=" + id
                + " and (" + permits.apply("partner","bf.record_id") + "))";
            if (Set.of("all","own").contains(scope.mode())) {
                direct = "(" + direct + " and not exists(select 1 from plm_attachment f where f.attachment_id="
                    + id + " and lower(f.owner_object_type) in ('project','product')))";
            }
            return or(direct,partner,inheritedFile(id, project -> "(" + permits.apply("product",project)
                + ") and (" + projectAccess.apply(project) + ")"));
        }
        return switch (scope.mode()) {
            case "all" -> "true";
            case "own" -> expand(type, id, (kind, value) -> own(kind, value, userId));
            case "assigned" -> expand(type, id, (kind, value) -> assigned(kind, value, userId));
            case "selected" -> expand(type, id, (kind, value) -> selected(scope, kind, value));
            default -> "false";
        };
    }

    static String inheritedFile(String id, Function<String,String> permittedProject) {
        return """
            exists(select 1 from plm_attachment af
                join plm_product ap on ap.product_id=af.owner_object_id and ap.deleted_flag=0
                where af.attachment_id=%s and af.deleted_flag=0
                  and lower(af.owner_object_type) in ('product','project')
                  and af.file_category in ('sop','sip','testing','drawing','render_3d','engineering','customer_confirm','sample_image','other')
                  and coalesce(af.source_file_id,'') not like 'research-file:%%'
                  and not exists(select 1 from plm_partner_file protected_file where protected_file.attachment_id=af.attachment_id
                      and protected_file.purpose in ('financial','cooperation_cost'))
                  and (%s))
            """.formatted(id, permittedProject.apply("ap.product_id"));
    }

    static String adoptedResearchSource(String id, Function<String,String> projectRead,
                                        Function<String,String> originalRead) {
        return """
            not exists (
                select 1 from plm_attachment adopted
                where adopted.attachment_id=%s and lower(adopted.owner_object_type)='moldapplication'
                  and adopted.source_file_id like 'research-file:%%'
                  and not exists (
                    select 1 from plm_mold_application ma
                    join plm_product research_project
                      on research_project.product_id::text=(ma.source_snapshot_json->'research'->>'projectId')
                     and research_project.deleted_flag=0
                    join plm_attachment research_original
                      on adopted.source_file_id='research-file:'||research_original.attachment_id::text
                     and research_original.deleted_flag=0 and lower(research_original.owner_object_type)<>'moldapplication'
                    where ma.application_id=adopted.owner_object_id and ma.deleted_flag=0
                      and research_original.attachment_id<>adopted.attachment_id
                      and (%s) and (%s)
                  )
            )
            """.formatted(id,projectRead.apply("research_project.product_id"),originalRead.apply("research_original.attachment_id"));
    }

    private static String selected(Scope scope, String kind, String id) {
        var values = scope.objects().stream().filter(o -> kind.equals(o.entityType()) && o.entityId() > 0)
            .map(o -> Long.toString(o.entityId())).toList();
        return values.isEmpty() ? "false" : id + " in (" + String.join(",", values) + ")";
    }

    private static String assigned(String kind, String id, long user) {
        return switch (kind) {
            case "product" -> or(own(kind, id, user),
                "exists(select 1 from plm_permission_project_member pm where pm.project_id="
                    + id + " and pm.user_id=" + user + ")");
            case "product_line" -> "(" + own("product", id, user)
                + " and exists(select 1 from plm_product line where line.product_id=" + id
                + " and line.product_type='product_line' and line.development_mode is distinct from 'launch_v1' and line.deleted_flag=0))";
            case "file" -> "false";
            default -> own(kind, id, user);
        };
    }

    private static String own(String kind, String id, long user) {
        return switch (kind) {
            case "product" -> or(responsible(kind,id,user), ownerName("plm_product", "product_id", id, user));
            case "file" -> "exists(select 1 from plm_attachment ow where ow.attachment_id=" + id
                + " and ow.uploader_user_id=" + user + " and ow.deleted_flag=0)";
            case "partner" -> ownerName("plm_partner_record", "record_id", id, user);
            case "customer" -> ownerName("plm_customer", "customer_id", id, user);
            case "item" -> ownerName("plm_collaboration_item", "item_id", id, user);
            case "mold" -> or(responsible(kind,id,user),ownerName("plm_collaboration_mold_set", "mold_set_id", id, user));
            case "inventory" -> ownerName("plm_inventory", "inventory_id", id, user);
            case "material_group" -> ownerName("plm_material_group", "material_group_id", id, user);
            case "supplier_profile" -> ownerName("plm_supplier_profile", "supplier_id", id, user);
            default -> "false";
        };
    }

    private static String responsible(String kind,String id,long user) {
        String table = kind.equals("product") ? "plm_product" : "plm_collaboration_mold_set";
        String key = kind.equals("product") ? "product_id" : "mold_set_id";
        return "exists(select 1 from " + table + " ow where ow." + key + "=" + id
            + " and ow.owner_user_id=" + user + " and ow.deleted_flag=0)";
    }

    private static String ownerName(String table, String pk, String id, long user) {
        return "exists(select 1 from " + table + " ow join sys_user by_user on by_user.username=ow.created_by"
            + " where ow." + pk + "=" + id + " and ow.deleted_flag=0 and by_user.user_id=" + user + ")";
    }

    private static String expand(String type, String id, BiFunction<String, String, String> grant) {
        String direct = grant.apply(type, id);
        return switch (type) {
            case "product" -> or(direct, grant.apply("product_line", id),
                tree("plm_product", "product_id", "parent_product_id", id, grant.apply("product_line", "tree.id")));
            case "item" -> or(direct,
                "exists(select 1 from plm_collaboration_item it where it.item_id=" + id + " and it.deleted_flag=0 and ("
                    + grant.apply("product_line", "it.product_line_id") + "))",
                "exists(select 1 from (" + ProjectBusinessLinks.ITEMS + ") pl where pl.item_id=" + id
                    + " and (" + grant.apply("product", "pl.project_id") + "))",
                "exists(select 1 from plm_collaboration_mold_set ms where ms.item_id=" + id
                    + " and ms.deleted_flag=0 and (" + grant.apply("mold", "ms.mold_set_id") + "))");
            case "mold" -> or(direct,
                "exists(select 1 from plm_collaboration_mold_set ms join plm_collaboration_item it on it.item_id=ms.item_id"
                    + " where ms.mold_set_id=" + id + " and it.deleted_flag=0 and ms.deleted_flag=0 and "
                    + or(grant.apply("item", "ms.item_id"), grant.apply("product_line", "it.product_line_id")) + ")",
                "exists(select 1 from (" + ProjectBusinessLinks.SETS + ") pl where pl.mold_set_id=" + id
                    + " and (" + grant.apply("product", "pl.project_id") + "))");
            case "partner" -> or(direct,
                "exists(select 1 from plm_partner_record br where br.record_id=" + id + " and br.deleted_flag=0 and "
                    + or(expand("product", "br.source_project_id", grant), grant.apply("customer", "br.customer_id"),
                        "exists(select 1 from plm_supplier_profile sp where sp.supplier_code=br.supplier_code and sp.deleted_flag=0 and ("
                            + grant.apply("supplier_profile", "sp.supplier_id") + "))") + ")");
            case "inventory" -> or(direct,
                "exists(select 1 from plm_inventory iv where iv.inventory_id=" + id + " and iv.deleted_flag=0 and "
                    + or(expand("material_group", "iv.material_group_id", grant), expand("product", "iv.product_id", grant)) + ")");
            case "material_group" -> or(direct,
                tree("plm_material_group", "material_group_id", "parent_material_group_id", id, grant.apply(type, "tree.id")));
            case "order" -> "exists(select 1 from plm_order od where od.order_id=" + id + " and od.deleted_flag=0 and "
                + or(expand("product", "od.project_id", grant), expand("product", "od.product_id", grant),
                    grant.apply("customer", "od.customer_id")) + ")";
            default -> direct;
        };
    }

    private static String tree(String table, String pk, String parent, String id, String match) {
        if (match.equals("false")) return match;
        return "exists(with recursive tree(id,parent) as (select a." + pk + ",a." + parent + " from " + table
            + " a where a." + pk + "=" + id + " and a.deleted_flag=0 union select p." + pk + ",p." + parent
            + " from " + table + " p join tree on p." + pk + "=tree.parent where p.deleted_flag=0)"
            + " select 1 from tree where " + match + ")";
    }

    static String or(String... clauses) {
        var active = Arrays.stream(clauses).filter(c -> !c.equals("false")).distinct().toList();
        if (active.isEmpty()) return "false";
        if (active.contains("true")) return "true";
        return active.size() == 1 ? active.get(0) : "(" + String.join(" or ", active) + ")";
    }
}
