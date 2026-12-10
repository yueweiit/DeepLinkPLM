package com.yuewei.plm.module.masterdata;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import static com.yuewei.plm.module.masterdata.MasterDataSnapshot.*;

/** Immutable engineering versions. The current MES source identities belong to the normal alignment writer. */
final class MesBomCandidates {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final MasterDataSnapshot source;
    private final String actor, batch;
    private final long product;
    final Map<String,String> routeHashes = new TreeMap<>();
    int newRoutes, newBoms;

    MesBomCandidates(JdbcTemplate jdbc,ObjectMapper json,MasterDataSnapshot source,long product,String actor,String batch) {
        this.jdbc=jdbc; this.json=json; this.source=source; this.product=product; this.actor=actor; this.batch=batch;
    }

    private String encode(Object value) {
        try { return json.writeValueAsString(value); }
        catch (java.io.IOException e) { throw new IllegalStateException("MES 候选版本内容无法保存",e); }
    }
    String hash(Object value) {
        return MasterDataSnapshotStore.sha256(encode(List.of(source.organization(),product,value)).getBytes(StandardCharsets.UTF_8));
    }
    private long insert(String sql,Object... args) {
        return Objects.requireNonNull(jdbc.queryForObject(sql,Long.class,args));
    }
    Long existing(String kind,String hash) {
        var ids=jdbc.queryForList("""
            select object_id from plm_master_data_source where source_system='mes' and organization_id=?
             and source_kind=? and source_id=? and source_hash=? and (source_data->>'_productId')::bigint=?
            """,Long.class,source.organization(),kind,hash,hash,product);
        if (ids.isEmpty()) return null;
        long id=ids.get(0);
        String target="bom_candidate_revision".equals(kind)
            ?"select count(*) from plm_product_bom where product_bom_id=? and product_id=? and deleted_flag=0"
            :"select count(*) from plm_process where process_id=? and product_id=? and deleted_flag=0";
        require(jdbc.queryForObject(target,Long.class,id,product)==1,"原 MES 候选已失效或归属有误，请工程核对");
        return id;
    }
    void register(String kind,String hash,String type,long id,String code,JsonNode original) {
        ObjectNode data=original.deepCopy();
        data.put("_productId",product);
        jdbc.update("""
            insert into plm_master_data_source(source_system,organization_id,source_kind,source_id,object_type,object_id,
              source_code,source_status,source_hash,source_data,observed_at,batch_hash)
            values('mes',?,?,?,?,?,?,'candidate',?,?::jsonb,?,?)
            """,source.organization(),kind,hash,type,id,code,hash,encode(data),
            OffsetDateTime.parse(required(source.data(),"capturedAt")),batch);
    }
    static Long family(JdbcTemplate jdbc,String organization,long product,JsonNode bom) {
        var families=jdbc.queryForList("""
            select distinct coalesce(b.source_product_bom_id,b.product_bom_id) from plm_master_data_source c
              join plm_product_bom b on b.product_bom_id=c.object_id and b.product_id=? and b.deleted_flag=0
             where c.source_system='mes' and c.organization_id=? and c.source_kind='bom_candidate_revision'
               and c.source_data->>'id'=? and (c.source_data->>'_productId')::bigint=?
            """,Long.class,product,organization,required(bom,"id"),product);
        require(families.size()<=1,"MES 候选配方归属不唯一");
        return families.isEmpty()?null:families.get(0);
    }
    void route(JsonNode route,String digest,List<JsonNode> nodes,List<JsonNode> edges,List<JsonNode> operations,
               Map<String,Long> routeIds,Map<String,Long> nodeIds) {
        String code=required(route,"route_code");
        routeHashes.put(code,digest);
        Long id=existing("route_candidate_revision",digest);
        if (id!=null) {
            var installed=jdbc.queryForList("""
                select c.source_code,n.process_id from plm_process r join plm_process n on n.parent_process_id=r.process_id
                  join plm_master_data_source c on c.object_id=n.process_id and c.source_system='mes'
                    and c.source_kind='step_candidate_revision' and c.organization_id=?
                 where r.process_id=? and r.product_id=? and r.deleted_flag=0 and n.deleted_flag=0
                """,source.organization(),id,product);
            require(!nodes.isEmpty() && installed.size()==nodes.size(),"配套工艺候选的节点不完整");
            for (var step:installed) nodeIds.put(step.get("source_code").toString(),((Number)step.get("process_id")).longValue());
            routeIds.put(code,id);
            return;
        }
        require(!nodes.isEmpty(),"MES 工艺候选缺少工序节点");
        id=insert("""
            insert into plm_process(process_code,process_name,process_type,product_id,version_no,status,lock_status,
              frozen_at,frozen_by,process_param_json,created_by,updated_by)
            values(?,?,'routing',?,?,'locked','frozen',now(),?,?::jsonb,?,?) returning process_id
            ""","MES-R-"+digest.substring(0,40),required(route,"route_name"),product,required(route,"version"),actor,
            encode(Map.of("sourceSystem","mes","sourceRouteCode",code,"candidate",true)),actor,actor);
        routeIds.put(code,id);
        var masters=new HashMap<String,Long>();
        for (var op:operations) masters.put(required(op,"operation_code"),operation(op));
        for (var node:nodes) {
            String nodeCode=required(node,"node_code"), nodeHash=hash(List.of(digest,required(node,"id")));
            String internal="MES-N-"+nodeHash.substring(0,40);
            long step=insert("""
                insert into plm_process(process_code,process_name,process_type,product_id,parent_process_id,operation_master_process_id,
                  sequence_no,node_code,local_node_code,position_x,position_y,version_no,status,process_param_json,created_by,updated_by)
                values(?,?,'operation',?,?,?,?,?,?,?,?,'V1','locked',?::jsonb,?,?) returning process_id
                """,internal,required(node,"step_name"),product,id,masters.get(required(node,"operation_code")),node.path("step_no").asInt(),
                internal,text(node,"local_node_code"),text(node,"position_x")==null?null:decimal(node,"position_x"),
                text(node,"position_y")==null?null:decimal(node,"position_y"),encode(node.path("config_json")),actor,actor);
            nodeIds.put(nodeCode,step);
            register("step_candidate_revision",nodeHash,"process",step,nodeCode,node);
        }
        for (var edge:edges) jdbc.update("""
            insert into plm_process_edge(route_id,from_process_id,to_process_id,edge_no,relation_type,label,condition_json)
            values(?,?,?,?,?,?,?::jsonb)
            """,id,nodeIds.get(required(edge,"from_node_code")),nodeIds.get(required(edge,"to_node_code")),edge.path("edge_no").asInt(),
            required(edge,"relation_type"),text(edge,"label"),encode(edge.path("condition_json")));
        register("route_candidate_revision",digest,"process",id,code,route);
        newRoutes++;
    }
    private long operation(JsonNode op) {
        String code=required(op,"operation_code");
        ObjectNode fields=op.deepCopy(); fields.remove("updated_at");
        String digest=hash(fields);
        Long existing=existing("operation_candidate_revision",digest);
        if (existing!=null) return existing;
        long id=insert("""
            insert into plm_process(process_code,process_name,process_type,product_id,version_no,status,process_param_json,created_by,updated_by)
            values(?,?,'operation_master',?,?,'locked',?::jsonb,?,?) returning process_id
            ""","MES-O-"+digest.substring(0,40),required(op,"operation_name"),product,required(op,"version"),encode(((ObjectNode)op.deepCopy()).put("_mesCandidateOperation",true)),actor,actor);
        register("operation_candidate_revision",digest,"process",id,code,op);
        return id;
    }
}
