package com.yuewei.plm.module.masterdata;

import java.util.*;
import com.yuewei.plm.module.bom.service.BomConfirmationState;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import static com.yuewei.plm.module.masterdata.MasterDataSnapshot.matchesColor;
import org.springframework.jdbc.core.JdbcTemplate;

/** One resolver for color rows, scoped materials and the engineering confirmation target. */
final class BomCatalogRecipes {
    private BomCatalogRecipes() {}

    static Map<String,List<Map<String,Object>>> find(JdbcTemplate jdbc, ObjectMapper json, List<Map<String,Object>> requests, String productScope) {
        String sql = """
            with requested as materialized (
              select * from jsonb_to_recordset(?::jsonb)
                as s("sourceId" text, "seriesCode" text, "itemCode" text)
            ), installed_families as materialized (
              select coalesce(latest.source_product_bom_id,latest.product_bom_id) as family,
                     latest.product_bom_id as baseline, ms.source_code as "bomCode", ms.source_data->>'version' as "sourceVersion",
                     ms.source_status is distinct from 'inactive' as source_active,
                     (select bool_or(coalesce(d.source_baseline_bom_id,d.source_product_bom_id,d.product_bom_id)=latest.product_bom_id)
                       from plm_product_bom d join plm_product_bom_route_formal_selection f
                       on f.product_bom_id=d.product_bom_id and f.status='active' and f.deleted_flag=0
                       where d.product_id=latest.product_id and d.status='released' and d.deleted_flag=0
                         and coalesce(d.source_product_bom_id,d.product_bom_id)
                           =coalesce(latest.source_product_bom_id,latest.product_bom_id)) as baseline_adopted
              from plm_master_data_source ms join plm_product_bom latest on latest.product_bom_id=ms.object_id and latest.deleted_flag=0
              where ms.source_system='mes' and ms.source_kind='bom_main'
            ), candidate_roots as materialized (
              select distinct on (coalesce(b.source_product_bom_id,b.product_bom_id))
                     coalesce(b.source_product_bom_id,b.product_bom_id) as family, null::bigint as baseline,
                     c.source_code as "bomCode",c.source_data->>'version' as "sourceVersion",false as source_active,null::boolean as baseline_adopted
                from plm_master_data_source c join plm_product_bom b on b.product_bom_id=c.object_id and b.deleted_flag=0
               where c.source_system='mes' and c.source_kind='bom_candidate_revision'
                 and b.output_inventory_code in (select "seriesCode" from requested)
               order by coalesce(b.source_product_bom_id,b.product_bom_id),c.observed_at desc,c.object_id desc
            ), families as materialized (
              select * from installed_families union all
              select c.* from candidate_roots c where not exists(select 1 from installed_families f where f.family=c.family)
            ), observed as materialized (%s), revisions as materialized (
              select fam.family,coalesce(c.source_code,fam."bomCode") as "bomCode",
                     coalesce(c.source_data->>'version',fam."sourceVersion") as "sourceVersion",c.object_id is not null as candidate,
                     r.binding_condition->'_mesRouteConditions' as pinned_conditions, b.product_bom_id as "bomId", b.product_id as "projectId", b.bom_code as "internalBomCode",
                     b.output_inventory_code as "parentCode", b.output_inventory_name as "parentName", b.quantity::text as "outputQty",
                     b.custom_bom_specification as specification, b.version_no as "versionNo", b.status,
                     b.confirmed_by as "confirmedBy", b.confirmed_at as "confirmedAt",
                     case when c.object_id is not null then coalesce(c.source_data->>'version',b.version_no)
                       when b.product_bom_id=fam.baseline then coalesce(nullif(fam."sourceVersion",''),b.version_no) else b.version_no end as "displayVersion",
                     r.product_bom_route_id as "bomRouteId", r.process_id as "processId", r.route_code as "routeCode",
                     r.route_name as "routeName", r.binding_priority as priority, r.article_codes,
                     (b.product_bom_id=fam.baseline and fam.baseline_adopted is null and fam.source_active or sel.active) as effective,
                     case when sel.active then 'released'
                       when b.status='released' or (c.object_id is not null and not coalesce(obs.ids @> jsonb_build_array(b.product_bom_id),false))
                         or (b.source_type='mes_baseline'
                         and (not fam.source_active or b.product_bom_id<>fam.baseline or fam.baseline_adopted)) then 'history'
                       else 'pending' end as "engineeringState"
              from families fam join plm_product_bom b on (b.product_bom_id=fam.family
                or b.source_type in ('mes_baseline','mes_derivative','mes_candidate') and b.source_product_bom_id=fam.family)
              join plm_product_bom_route r on r.product_bom_id=b.product_bom_id and r.deleted_flag=0 and r.status='active'
              left join plm_master_data_source c on c.source_system='mes' and c.source_kind='bom_candidate_revision' and c.object_id=b.product_bom_id
              left join observed obs on obs.business_id=b.product_id::text and c.object_id is not null
              cross join lateral (select exists(select 1 from plm_product_bom_route_formal_selection f
                where f.product_bom_id=b.product_bom_id and f.product_bom_route_id=r.product_bom_route_id
                  and f.status='active' and f.deleted_flag=0) as active) sel
              where b.deleted_flag=0 and b.status in ('frozen','reviewing','released')
                and b.output_inventory_code in (select "seriesCode" from requested) and (%s)
            ), bindings as materialized (
              select source_data->>'product_code' as product, source_data->>'route_code' as route, jsonb_agg(source_data->'condition_json')::text as conditions
                from plm_master_data_source where source_system='mes' and source_kind='product_route_binding' and source_status='enabled'
                group by 1,2
            )
            select s."sourceId", r.family, r."bomId",r."projectId",r."bomCode",r."internalBomCode",r."outputQty",r."parentCode",r."parentName",
                   r.specification,r."sourceVersion",r."versionNo",r."displayVersion",r.status,r."engineeringState",r."confirmedBy",r."confirmedAt",
                   r."bomRouteId",r."processId",r."routeCode",r."routeName",r.priority,r.effective,r.candidate,
                   case when r.pinned_conditions is not null then '[null]' else a.conditions end as conditions
              from requested s join revisions r on r."parentCode"=s."seriesCode" and s."itemCode"=any(r.article_codes)
              left join bindings a on a.product=r."parentCode" and a.route=r."routeCode"
              where a.conditions is not null or r.pinned_conditions is not null
              order by s."sourceId",r."routeCode",r.priority desc,r."bomId" desc,r."bomRouteId"
            """.formatted(BomConfirmationState.CANDIDATE_OBSERVATIONS,productScope);
        var results = new LinkedHashMap<String,List<Map<String,Object>>>();
        var skuById = new HashMap<String,JsonNode>();
        JsonNode requested = json.valueToTree(requests);
        requested.forEach(sku -> skuById.put(sku.path("sourceId").asText(),sku));
        var bindings = new HashMap<String,JsonNode>();
        for (var row : jdbc.queryForList(sql, requested.toString())) {
            String id = (String)row.remove("sourceId");
            var conditions = bindings.computeIfAbsent((String)row.remove("conditions"), raw -> {
                try { return json.readTree(raw); } catch (java.io.IOException e) { throw new IllegalStateException("路线适用条件无效",e); }
            });
            for (var condition : conditions) {
                if (matchesColor(condition,skuById.get(id))) {
                    results.computeIfAbsent(id,key -> new ArrayList<>()).add(row);
                    break;
                }
            }
        }
        // A child recipe belongs to one catalog identity, including when an article code occurs twice.
        for (var row : jdbc.queryForList("""
            select v.source_id as "sourceId", true as "skuScoped",v.revision,v.state as "skuState",
                   v.bom_id as family,v.bom_id as "bomId",v.route_id as "bomRouteId",v.product_id as "projectId",
                   b.version_no as "displayVersion",b.version_no as "versionNo",b.bom_code as "internalBomCode",
                   b.bom_code as "bomCode",b.quantity::text as "outputQty",b.output_inventory_name as "parentName",
                   b.output_inventory_code as "parentCode",b.confirmed_at as "confirmedAt",b.confirmed_by as "confirmedBy",
                   b.status,r.process_id as "processId",r.route_name as "routeName",v.route_code as "routeCode",
                   v.state='confirmed' as effective,
                   case v.state when 'draft' then 'pending' when 'confirmed' then 'released' else 'history' end as "engineeringState"
            from jsonb_to_recordset(?::jsonb) s("sourceId" text,"organizationId" text,"objectId" bigint,"itemCode" text)
            join plm_sku_bom_revision v on (v.organization_id,v.source_id,v.product_id,v.article)=
                   (s."organizationId",s."sourceId",s."objectId",s."itemCode")
            join plm_product_bom b on b.product_bom_id=v.bom_id and b.deleted_flag=0
            join plm_product_bom_route r on r.product_bom_route_id=v.route_id and r.deleted_flag=0
            where (%s) order by v.bom_id desc
            """.formatted(productScope),requested.toString())) {
            var id=(String)row.remove("sourceId");
            results.computeIfAbsent(id,key->new ArrayList<>()).add(row);
        }
        return results;
    }

    /** Binding priority competes between source families, never between versions of the same family. */
    static List<Map<String,Object>> applicable(List<Map<String,Object>> candidates, boolean withVersions) {
        var result = new ArrayList<Map<String,Object>>();
        var byRoute = new LinkedHashMap<Object,List<Map<String,Object>>>();
        for (var row : candidates) byRoute.computeIfAbsent(row.get("routeCode"), key -> new ArrayList<>()).add(row);
        for (var all : byRoute.values()) {
            var local=all.stream().filter(r->Boolean.TRUE.equals(r.get("skuScoped"))).toList();
            var installed=local.stream().filter(r->Boolean.TRUE.equals(r.get("effective"))).findFirst();
            if(withVersions) result.addAll(local);
            else if(installed.isPresent()) { result.add(installed.get()); continue; }
            var rows=all.stream().filter(r->!Boolean.TRUE.equals(r.get("skuScoped"))).toList();
            var current = rows.stream().filter(r -> Boolean.TRUE.equals(r.get("effective"))).toList();
            var eligible = current;
            if (current.isEmpty() && withVersions) {
                var pending = rows.stream().filter(r -> "pending".equals(r.get("engineeringState"))).toList();
                eligible = pending.isEmpty() ? rows : pending;
            }
            if (eligible.isEmpty()) continue;
            var first = eligible.get(0);
            var leaders = eligible.stream().filter(r -> Objects.equals(r.get("priority"),first.get("priority"))).toList();
            if (current.isEmpty() && withVersions && eligible.stream().allMatch(r -> Boolean.TRUE.equals(r.get("candidate")))) {
                result.addAll(rows);
                continue;
            }
            if (leaders.stream().map(r -> r.get("family")).distinct().count()>1 || current.size()>1
                    && leaders.stream().filter(r -> Boolean.TRUE.equals(r.get("effective"))).count()>1) {
                if (installed.isPresent() || withVersions && local.stream().anyMatch(r -> "draft".equals(r.get("skuState")))) continue;
                var conflict = new LinkedHashMap<>(first);
                conflict.put("engineeringState","conflict");
                result.add(conflict);
                continue;
            }
            if (!withVersions) result.add(first);
            else rows.stream().filter(r -> Objects.equals(r.get("family"),first.get("family")) ||
                Boolean.TRUE.equals(r.get("candidate")) && "pending".equals(r.get("engineeringState"))).forEach(result::add);
        }
        return result;
    }
}
