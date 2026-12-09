package com.yuewei.plm.module.process.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuewei.plm.module.pilot.PilotAccessService;
import com.yuewei.plm.module.process.dto.ProcessRouteSaveDTO;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import lombok.RequiredArgsConstructor;
import java.util.List;
import static com.yuewei.plm.module.masterdata.MasterDataSnapshot.require;

@Service @RequiredArgsConstructor
public class EngineeringRouteLibrary {
    private final JdbcTemplate jdbc;
    private final ProcessRouteService routes;
    private final PilotAccessService access;
    private final ProcessGraphSupport graph;
    private final ObjectMapper json;
    public record ProductRoute(long productId,String productName,String productCode,Long processId,String processName,String versionNo,int nodes) {}
    @Transactional(readOnly=true)
    public List<ProductRoute> products() {
        authorize();
        String scope=access.visibleSqlClause("product","p.product_id");
        return jdbc.query("""
            select p.product_id,p.product_name,p.product_code,r.process_id,r.process_name,r.version_no,
                (select count(*) from plm_process n where n.parent_process_id=r.process_id and n.deleted_flag=0) as nodes
              from plm_product p left join plm_process r on r.product_id=p.product_id and r.process_type='routing'
                and r.deleted_flag=0 and r.status<>'archived'
             where p.product_type='product_line' and p.deleted_flag=0 and (""" +scope+") order by p.product_name,r.process_name,r.process_id",
            (rs,i)->new ProductRoute(rs.getLong(1),rs.getString(2),rs.getString(3),rs.getObject(4,Long.class),rs.getString(5),rs.getString(6),rs.getInt(7)));
    }

    public record Entry(long templateId,String name) {}
    private void authorize() {
        access.requireEngineeringMaintenance();access.requirePermission("process:view");
    }
    @Transactional(readOnly=true)
    public List<Entry> list() {
        authorize();
        return jdbc.query("select template_id,template_name from plm_engineering_route_template order by template_name,template_id",
            (rs,i)->new Entry(rs.getLong(1),rs.getString(2)));
    }
    @Transactional(readOnly=true)
    public ProcessRouteSaveDTO read(long template) throws JsonProcessingException {
        authorize();
        var rows=jdbc.queryForList("select snapshot::text from plm_engineering_route_template where template_id=?",String.class,template);
        require(rows.size()==1,"通用工艺模板不存在");
        return json.readValue(rows.get(0),ProcessRouteSaveDTO.class);
    }
    @Transactional
    public Entry publish(long process,String name,String expected) throws JsonProcessingException {
        authorize();access.requirePermission("bom:publish");access.requireProcess(process);
        jdbc.queryForList("select process_id from plm_process where process_id=? for update",process);
        var source=routes.getById(process);
        access.requireProduct(source.getProductId());
        require(Boolean.TRUE.equals(jdbc.queryForObject("select exists(select 1 from plm_product where product_id=? and product_type='product_line' and deleted_flag=0)",
            Boolean.class,source.getProductId())),"请选择产品级工艺路线");
        require(List.of("confirmed","locked").contains(source.getStatus()),"请先工程确认这条产品工艺路线");
        var revision=graph.fingerprint(process);
        require(revision.equals(expected),"工艺路线已变化，请刷新后确认");
        var snapshot=RouteTemplateSnapshot.copy(source,json,true);
        snapshot.setProcessName(name.strip());snapshot.setVersionNo("V1");
        ProcessGraphSupport.validate(snapshot.getOperations(),snapshot.getEdges());
        jdbc.update("""
            insert into plm_engineering_route_template(source_process_id,source_revision,template_name,snapshot,created_by)
            values(?,?,?,?::jsonb,?) on conflict(source_process_id,source_revision) do nothing
            """,process,revision,name.strip(),json.writeValueAsString(snapshot),access.actor().username());
        return jdbc.queryForObject("select template_id,template_name from plm_engineering_route_template where source_process_id=? and source_revision=?",
            (rs,i)->new Entry(rs.getLong(1),rs.getString(2)),process,revision);
    }
}
