package com.yuewei.plm.module.bom.service;

import com.yuewei.plm.module.bom.dto.*;
import com.yuewei.plm.module.bom.repository.ProductBomRepository;
import com.yuewei.plm.module.pilot.PilotAccessService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import static com.yuewei.plm.module.masterdata.MasterDataImportService.SOURCE_IMPORT_LOCK;
import static com.yuewei.plm.module.masterdata.MasterDataSnapshot.require;

@Service
@RequiredArgsConstructor
public class EngineeringRecipeService {
    public static final String TYPE="engineering_template";
    public static void requireRegular(String type) {
        require(!SkuBomService.TYPE.equals(type),"请在 BOM 管理中编辑此型号和颜色的配方");
        require(!TYPE.equals(type),"请在 BOM 模板中维护工程配方");
    }
    private final JdbcTemplate jdbc;
    private final ProductBomTemplateService catalog;
    private final ProductBomService bomService;
    private final ProductBomWorkflowService workflow;
    private final ProductBomRepository boms;
    private final BomStructureService structure;
    private final PilotAccessService access;

    public record Save(@NotNull UUID requestId,@NotBlank @Size(max=120) String name,@Positive long processId,
                       @Positive long colorId,Long sourceBomId,Long replacesBomId,
                       @NotNull @Positive @Digits(integer=14,fraction=4) BigDecimal outputQuantity,
                       @NotEmpty List<@NotNull @Valid ProductBomItemDTO> items,Integer revision) {}
    public record Receipt(long bomId,int revision,String state) {}
    public record Confirm(@Positive int revision) {}
    private record Scope(long bomId,long processId,long colorId,Long source,Long replaces,String state,int revision) {}
    private static final String SCOPE="select bom_id,process_id,color_id,source_bom_id,replaces_bom_id,state,revision from plm_engineering_bom_template ";

    private List<Scope> scopes(String where,Object... args) {
        return jdbc.query(SCOPE+where,(rs,i)->new Scope(rs.getLong(1),rs.getLong(2),rs.getLong(3),
            rs.getObject(4,Long.class),rs.getObject(5,Long.class),rs.getString(6),rs.getInt(7)),args);
    }

    private void lockProduct(long product) {
        catalog.authorize(product);
        jdbc.execute("select pg_advisory_xact_lock_shared("+SOURCE_IMPORT_LOCK+")");
        jdbc.queryForList("select product_id from plm_product where product_id=? for update",product);
        catalog.requireProductLine(product);
    }

    @Transactional
    public Receipt save(long product, Long bomId, Save input,HttpServletRequest request) {
        lockProduct(product);
        access.requireProcess(input.processId());
        var routes=jdbc.queryForList("""
            select process_code,process_name from plm_process where product_id=? and process_id=?
            and process_type='routing' and deleted_flag=0 and status<>'archived' for share
            """,product,input.processId());
        require(routes.size()==1,"请选择当前产品的工艺路线");
        var colors=jdbc.queryForList("""
            select code_value,code_name from plm_code_item where code_item_id=? and code_type='color'
             and status='enabled' and deleted_flag=0 for share
            """,input.colorId());
        require(colors.size()==1,"请选择启用的标准颜色");
        if(bomId==null) {
            var retried=scopes("where product_id=? and request_id=?",product,input.requestId());
            if (!retried.isEmpty()) {
                var existing=retried.get(0);
                require(existing.processId()==input.processId() && existing.colorId()==input.colorId(),"请求标识已用于其他配方");
                return new Receipt(existing.bomId(),existing.revision(),existing.state());
            }
        }
        int revision=1;
        if (bomId==null) {
            var existing=scopes("where product_id=? and process_id=? and color_id=? and state='draft'",product,input.processId(),input.colorId());
            require(existing.isEmpty(),"该工艺和颜色已有草稿，请打开已有配方");
            validateRevision(product,input);
            if(input.sourceBomId()!=null) catalog.lockTemplate(product,input.sourceBomId(),input.processId());
            var header=new ProductBomCreateDTO();
            header.setBomType(TYPE); header.setBomName(input.name().strip()); header.setVersionNo("V1");
            header.setProcessId(input.processId()); header.setOutputQty(input.outputQuantity());
            bomId=bomService.createEngineeringDraft(product,header,request).getProductBomId();
            if(input.replacesBomId()!=null) jdbc.update("update plm_product_bom set version_no=? where product_bom_id=?","R"+bomId,bomId);
            jdbc.update("""
                insert into plm_engineering_bom_template(bom_id,product_id,process_id,color_id,source_bom_id,replaces_bom_id,request_id)
                values (?,?,?,?,?,?,?)
                """,bomId,product,input.processId(),input.colorId(),input.sourceBomId(),input.replacesBomId(),input.requestId());
        } else {
            BomConfirmationState.lock(jdbc,bomId);
            var row=draft(product,bomId,input.revision());
            require(row.processId()==input.processId() && row.colorId()==input.colorId(),"已有配方的工艺和颜色不能更换");
            revision=row.revision()+1;
            jdbc.update("update plm_engineering_bom_template set revision=? where bom_id=?",revision,bomId);
        }
        jdbc.update("update plm_product_bom set bom_name=?,quantity=?,updated_at=now(),updated_by=? where product_bom_id=?",
            input.name().strip(),input.outputQuantity(),access.actor().username(),bomId);
        var route=new BomRouteSaveDTO();
        route.setProcessId(input.processId());
        route.setRouteCode((String)routes.get(0).get("process_code")); route.setRouteName((String)routes.get(0).get("process_name"));
        var color=new BomRouteColorDTO(); color.setCodeItemId(input.colorId());
        color.setCodeValue((String)colors.get(0).get("code_value")); color.setCodeName((String)colors.get(0).get("code_name"));
        route.setColors(List.of(color.getCodeName())); route.setColorItems(List.of(color));
        route.setOriginalHash(structure.fingerprint(bomId));
        int line=0;
        for (var item:input.items()) {
            require(item.getArticleCodes()==null,"产品模板只能使用通用物料");
            validateMaterial(item);
            item.setLineNo(++line);
            item.setProductBomItemId(null);item.setComponentRowId(null);item.setChildCodeNormalized(null);
        }
        route.setItems(input.items());
        workflow.saveEngineeringRoutes(boms.selectById(bomId),List.of(route));
        return new Receipt(bomId,revision,"draft");
    }

    private void validateMaterial(ProductBomItemDTO item) {
        var rows=jdbc.queryForList("""
            select inventory_id from plm_inventory where inventory_code=? and (?::bigint is null or inventory_id=?)
              and deleted_flag=0 and lifecycle_status='active' for share
            """,Long.class,item.getItemCode(),item.getInventoryId(),item.getInventoryId());
        require(rows.size()==1,"物料编码不存在或已停用："+item.getItemCode());
        item.setInventoryId(rows.get(0));
    }

    private Scope draft(long product,long bomId,Integer revision) {
        var rows=scopes("where product_id=? and bom_id=?",product,bomId);
        require(rows.size()==1,"该产品下没有这个工程配方");
        var row=rows.get(0);
        require("draft".equals(row.state()) && Objects.equals(revision,row.revision()),"草稿已变更，请重新打开");
        return row;
    }

    // Existing MES/formal versions stay selectable and their default pins keep their original meaning.
    private void validateRevision(long product,Save input) {
        var configuration=catalog.configuration(product);
        var available=configuration.sources().stream().filter(s->Objects.equals(s.processId(),input.processId()))
            .map(ProductBomTemplateService.Option::bomId).collect(java.util.stream.Collectors.toSet());
        var existing=configuration.recipeColors().stream().filter(c->c.processId()==input.processId() && c.colorId()==input.colorId())
            .map(ProductBomTemplateService.RecipeColor::bomId).filter(available::contains).toList();
        require(input.replacesBomId()==null ? existing.isEmpty() : existing.contains(input.replacesBomId())
                && Objects.equals(input.sourceBomId(),input.replacesBomId()),"该颜色已有配方，请打开已有配方或创建新版本");
        var confirmed=scopes("where product_id=? and process_id=? and color_id=? and state='confirmed'",product,input.processId(),input.colorId());
        require(confirmed.isEmpty() || Objects.equals(confirmed.get(0).bomId(),input.replacesBomId()),"请基于最新的工程配方创建新版本");
    }

    @Transactional
    public Receipt confirm(long product,long bomId,Confirm input) {
        lockProduct(product);access.requirePermission("bom:publish");
        BomConfirmationState.lock(jdbc,bomId);
        var row=draft(product,bomId,input.revision());
        access.requireProcess(row.processId());
        var valid=jdbc.queryForObject("""
            select exists(select 1 from plm_product_bom b join plm_product_bom_route r using(product_bom_id)
              join plm_process p on p.process_id=r.process_id and p.product_id=b.product_id and p.deleted_flag=0 and p.status<>'archived'
              join plm_product_bom_route_color c using(product_bom_route_id)
              join plm_code_item k on k.code_item_id=c.code_item_id and k.code_type='color' and k.status='enabled' and k.deleted_flag=0
             where b.product_bom_id=? and b.product_id=? and b.status='draft' and b.deleted_flag=0 and r.process_id=?
               and k.code_item_id=? and r.status='active' and r.deleted_flag=0 and c.status='active' and c.deleted_flag=0)
            """,Boolean.class,bomId,product,row.processId(),row.colorId());
        require(Boolean.TRUE.equals(valid),"工艺或标准颜色已失效");
        var materials=jdbc.queryForList("""
            select i.inventory_id,i.item_code from plm_product_bom_item i where i.product_bom_id=? and i.deleted_flag=0
            """,bomId);
        require(!materials.isEmpty(),"模板缺少用料");
        for(var material:materials) {
            var item=new ProductBomItemDTO(); item.setInventoryId((Long)material.get("inventory_id")); item.setItemCode((String)material.get("item_code")); validateMaterial(item);
        }
        if(row.replaces()!=null) jdbc.update("update plm_engineering_bom_template set state='superseded' where bom_id=? and state='confirmed'",row.replaces());
        var actor=access.actor().username();
        jdbc.update("update plm_engineering_bom_template set state='confirmed',confirmed_by=?,confirmed_at=now(),revision=revision+1 where bom_id=?",actor,bomId);
        jdbc.update("update plm_product_bom set status='frozen',frozen_flag=1,frozen_at=now(),frozen_by=?,updated_at=now(),updated_by=? where product_bom_id=?",actor,actor,bomId);
        require(catalog.options(product,true).stream().anyMatch(option->option.bomId()==bomId),"配方用料范围无效，不能用于新型号");
        return new Receipt(bomId,row.revision()+1,"confirmed");
    }
}
