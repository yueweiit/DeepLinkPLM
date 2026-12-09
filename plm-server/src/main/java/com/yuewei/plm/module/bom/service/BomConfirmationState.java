package com.yuewei.plm.module.bom.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import static com.yuewei.plm.module.masterdata.MasterDataSnapshot.matchesColor;
import static com.yuewei.plm.module.masterdata.MasterDataImportService.SOURCE_IMPORT_LOCK;

/** Shared by the confirmation preview and the transactional writer. */
public final class BomConfirmationState {
    private BomConfirmationState() {}
    private static final ObjectMapper JSON = new ObjectMapper();

    public static void lock(JdbcTemplate jdbc, long bomId) {
        jdbc.execute("select pg_advisory_xact_lock_shared("+SOURCE_IMPORT_LOCK+")");
        jdbc.queryForList("select p.product_id from plm_product p join plm_product_bom b on b.product_id=p.product_id where b.product_bom_id=? for update of p",bomId);
        // Derived versions share the source lock even when the original template belongs to their parent product.
        jdbc.queryForList("""
            select b.product_bom_id from plm_product_bom selected
              join plm_product_bom b on b.product_bom_id in (selected.product_bom_id,selected.source_product_bom_id)
             where selected.product_bom_id=?
             order by case when b.product_bom_id=selected.source_product_bom_id then 0 else 1 end
             for update of b
            """,bomId);
    }

    // Each completed product capture records its complete list, including an empty list and A/B/A source reversions.
    public static final String CANDIDATE_OBSERVATIONS = """
        select distinct on (l.business_id) l.business_id,l.detail_json::jsonb->'candidateBomIds' as ids
          from plm_operation_log l where l.action='MES_BOM_REFRESH' and l.business_type='PRODUCT_BOM'
           and l.result='success' and l.deleted_flag=0 and jsonb_exists(l.detail_json::jsonb,'candidateBomIds')
         order by l.business_id,(l.detail_json::jsonb->>'capturedAt')::timestamptz desc,l.log_id desc
        """;

    public static void requireCurrentCandidate(JdbcTemplate jdbc,long bomId) {
        var candidate=jdbc.queryForList("""
            select c.object_id,b.product_id from plm_product_bom b join plm_master_data_source c
              on c.source_system='mes' and c.source_kind='bom_candidate_revision'
             and c.object_id in (b.product_bom_id,b.source_baseline_bom_id)
             where b.product_bom_id=? order by (c.object_id=b.product_bom_id) desc limit 1
            """,bomId);
        if(candidate.isEmpty())return;
        var row=candidate.get(0);
        var current=jdbc.queryForObject("select exists(select 1 from ("+CANDIDATE_OBSERVATIONS+") obs where obs.business_id=? and obs.ids @> jsonb_build_array(?::bigint))",
            Boolean.class,row.get("product_id").toString(),row.get("object_id"));
        com.yuewei.plm.module.masterdata.MasterDataSnapshot.require(Boolean.TRUE.equals(current),"此 MES 候选已由更新的来源替代，请刷新");
        var conflicts=jdbc.queryForList("""
            select distinct r.product_bom_route_id as incoming,o.product_bom_route_id as installed from plm_product_bom b join plm_product_bom_route r on r.product_bom_id=b.product_bom_id and r.status='active' and r.deleted_flag=0
              join plm_product_bom other on other.product_id=b.product_id and other.deleted_flag=0
                and coalesce(other.source_product_bom_id,other.product_bom_id)<>coalesce(b.source_product_bom_id,b.product_bom_id)
              join plm_product_bom_route o on o.product_bom_id=other.product_bom_id and o.deleted_flag=0 and o.status='active'
                and o.route_code=r.route_code and o.article_codes && r.article_codes and o.binding_priority=r.binding_priority
              where b.product_bom_id=? and (exists(select 1 from plm_product_bom_route_formal_selection f where f.product_bom_route_id=o.product_bom_route_id
                and f.product_bom_id=other.product_bom_id and f.status='active' and f.deleted_flag=0) or
                (other.source_type='mes_baseline' and exists(select 1 from plm_master_data_source s where s.source_system='mes'
                 and s.source_kind='bom_main' and s.object_id=other.product_bom_id and s.source_status is distinct from 'inactive')
                 and not exists(select 1 from plm_product_bom v join plm_product_bom_route_formal_selection f on f.product_bom_id=v.product_bom_id
                   and f.status='active' and f.deleted_flag=0 where v.product_id=b.product_id and v.deleted_flag=0
                   and coalesce(v.source_product_bom_id,v.product_bom_id)=coalesce(other.source_product_bom_id,other.product_bom_id))))
            """,bomId);
        var cache=new HashMap<Long,Set<String>>();
        for (var pair:conflicts) {
            var incoming=cache.computeIfAbsent(((Number)pair.get("incoming")).longValue(),id->effectiveArticles(jdbc,id));
            var installed=cache.computeIfAbsent(((Number)pair.get("installed")).longValue(),id->effectiveArticles(jdbc,id));
            com.yuewei.plm.module.masterdata.MasterDataSnapshot.require(Collections.disjoint(incoming,installed),
                "此候选与另一份现行配方的路线和品目重叠，请先核对");
        }
    }

    /** Versioned candidates have an exact article set. Older MES baselines still have a separate color binding. */
    public static Set<String> effectiveArticles(JdbcTemplate jdbc,long routeId) {
        var route=jdbc.queryForMap("""
            select r.article_codes,r.binding_condition->'_mesRouteConditions' as pinned,b.product_id,b.output_inventory_code as series,r.route_code
              from plm_product_bom_route r join plm_product_bom b on b.product_bom_id=r.product_bom_id where r.product_bom_route_id=?
            """,routeId);
        var articles=new LinkedHashSet<>(BomStructureService.stringsArray(route.get("article_codes")));
        if(articles.isEmpty() || route.get("pinned")!=null) return articles;
        var meta=jdbc.queryForList("""
            select s.organization_id,s.source_data->'condition_json' as condition from plm_master_data_source s
             where s.source_system='mes' and s.source_kind='product_route_binding' and s.source_status='enabled'
               and s.source_data->>'product_code'=? and s.source_data->>'route_code'=?
               and exists(select 1 from plm_master_data_source p where p.source_system='mes' and p.source_kind='mes_product'
                 and p.organization_id=s.organization_id and p.object_id=?)
            """,route.get("series"),route.get("route_code"),route.get("product_id"));
        if(meta.isEmpty())return articles;
        try {
            List<JsonNode> conditions=new ArrayList<>();
            for(var row:meta) {
                JsonNode c=JSON.readTree(Objects.toString(row.get("condition"),"null"));
                if(c.isNull()||c.isEmpty())return articles;
                conditions.add(c);
            }
            var skus=jdbc.queryForList("""
                select source_code,source_data::text as sku from plm_master_data_source where source_system='crm'
                 and source_kind='product_sku' and organization_id=? and source_data->>'seriesCode'=?
                 and source_code in (select jsonb_array_elements_text(?::jsonb))
                """,meta.get(0).get("organization_id"),route.get("series"),JSON.writeValueAsString(articles));
            var visible=new LinkedHashSet<String>();
            for(var sku:skus) {
                JsonNode data=JSON.readTree(sku.get("sku").toString());
                if(conditions.stream().anyMatch(c->matchesColor(c,data))) visible.add(sku.get("source_code").toString());
            }
            return visible;
        } catch(java.io.IOException e){throw new IllegalStateException("MES 路线颜色范围无法读取",e);}
    }

    public static final String ACTIVE_MES_BASELINES = """
        select object_id from plm_master_data_source where source_system='mes' and source_kind='bom_main'
         and object_type='bom' and source_status is distinct from 'inactive'
        """;

    // A derivative also replaces the imported baseline when no PLM revision has been selected yet.
    public static final String PREVIOUS_ROUTES = """
        select r.product_bom_route_id,r.article_codes,r.binding_condition
          from plm_product_bom c join plm_product_bom m on m.product_id=c.product_id
           and coalesce(m.source_product_bom_id,m.product_bom_id)=coalesce(c.source_product_bom_id,c.product_bom_id)
          join plm_product_bom_route r on r.product_bom_id=m.product_bom_id and r.status='active' and r.deleted_flag=0
         where c.product_bom_id=? and m.product_bom_id<>c.product_bom_id and m.deleted_flag=0 and (
           exists(select 1 from plm_product_bom_route_formal_selection f where f.product_bom_route_id=r.product_bom_route_id
                    and f.product_bom_id=m.product_bom_id and f.status='active' and f.deleted_flag=0)
           or (m.source_type='mes_baseline' and m.status in ('reviewing','frozen','released')
             and exists(select 1 from plm_master_data_source s where s.source_system='mes' and s.source_kind='bom_main'
                         and s.object_id=m.product_bom_id and s.source_status is distinct from 'inactive')
             and not exists(select 1 from plm_product_bom d join plm_product_bom_route_formal_selection f on f.product_bom_id=d.product_bom_id
                           where d.product_id=m.product_id and d.status='released'
                             and coalesce(d.source_product_bom_id,d.product_bom_id)=coalesce(m.source_product_bom_id,m.product_bom_id)
                             and d.deleted_flag=0 and f.status='active' and f.deleted_flag=0)))
        """;

    public static String revision(JdbcTemplate jdbc, long bomId) {
        return jdbc.queryForObject("with previous_routes as ("+PREVIOUS_ROUTES+") "+"""
            select md5(jsonb_build_array(b.product_bom_id,b.version_no,b.status,
              (select jsonb_agg(jsonb_build_array(pr.product_bom_route_id,pr.article_codes,pr.binding_condition) order by pr.product_bom_route_id) from previous_routes pr),
              (select jsonb_agg(jsonb_build_array(r.product_bom_route_id,r.process_id,r.article_codes,r.binding_condition) order by r.product_bom_route_id)
                 from plm_product_bom_route r where r.product_bom_id=b.product_bom_id and r.deleted_flag=0 and r.status='active'),
              (select jsonb_agg(jsonb_build_array(s.object_id,s.source_status) order by s.source_id)
                 from plm_master_data_source s join plm_product_bom v on v.product_bom_id=s.object_id
                where s.source_system='mes' and s.source_kind='bom_main' and v.product_id=b.product_id
                  and coalesce(v.source_product_bom_id,v.product_bom_id)=coalesce(b.source_product_bom_id,b.product_bom_id)),
              (select jsonb_agg(jsonb_build_array(f.product_bom_id,f.product_bom_route_id) order by f.product_bom_id,f.product_bom_route_id)
                 from plm_product_bom member join plm_product_bom_route_formal_selection f on f.product_bom_id=member.product_bom_id
                where f.deleted_flag=0 and f.status='active' and member.deleted_flag=0 and member.product_id=b.product_id
                  and coalesce(member.source_product_bom_id,member.product_bom_id)=coalesce(b.source_product_bom_id,b.product_bom_id))
            )::text) from plm_product_bom b where b.product_bom_id=?
            """,String.class,bomId,bomId);
    }
}
