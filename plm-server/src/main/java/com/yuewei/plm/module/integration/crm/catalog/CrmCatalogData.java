package com.yuewei.plm.module.integration.crm.catalog;

import com.yuewei.plm.common.exception.BusinessException;
import com.yuewei.plm.common.util.ProductBusinessCodeGenerator;
import com.yuewei.plm.module.moldreference.PhoneProductEvidence;
import com.yuewei.plm.module.product.service.ResearchProductCodingService;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

@Component
@RequiredArgsConstructor
class CrmCatalogData {
    private final JdbcTemplate jdbc;
    private final ProductBusinessCodeGenerator codes;
    private final ResearchProductCodingService productCoding;

    record Product(long id, String name, String code, String specificCode, boolean launched, boolean onSale) {}
    record Sku(long id, long parentId, String name, String itemCode, String seriesCode, Long phoneId,
               String phoneCode, String phoneName, String brandName, String colorCode, String colorName) {}
    record Mapping(long id, String code, String holeType, long referencePhoneId,
                   String referencePhoneCode, String colorCode, List<Long> skuIds,
                   List<Long> phoneIds, List<Long> moldSetIds, String structure) {}
    record Mold(long id, String name, boolean arrived) {}
    private record PairingReferences(Long modelId, Long codeItemId, Long brandId) {}

    long productId(long contextId) {
        return jdbc.query("""
                select case when product_type='product_line' then product_id else parent_product_id end
                from plm_product where product_id=? and deleted_flag=0 and product_type in ('product_line','model_variant')
                """, (rs, n) -> rs.getObject(1, Long.class), contextId).stream()
                .filter(Objects::nonNull).findFirst().orElseThrow(() -> invalid("请选择产品线或型号研发项目"));
    }

    Product product(long id) {
        return jdbc.query("""
                select p.product_id,p.product_name,p.product_code,p.product_specific_code,p.sales_status,
                       (p.development_mode='launch_v1' and p.status in ('released','archived')
                        and jsonb_typeof(d.data->'launched')='object'
                        and nullif(d.data->'launched'->>'releaseId','')=d.data->>'currentReleaseId'
                        and coalesce(d.data->'revision','{}'::jsonb) in ('{}'::jsonb,'null'::jsonb)) as launched
                from plm_product p left join plm_product_development_state d on d.product_id=p.product_id
                where p.product_id=? and p.product_type='product_line' and p.deleted_flag=0
                  and p.master_data_status='active' and coalesce(p.lock_status,'') not in ('frozen','abandoned')
                """, (rs, n) -> new Product(rs.getLong(1), rs.getString(2), rs.getString(3),
                rs.getString(4), rs.getBoolean(6), "on_sale".equals(rs.getString(5))), id)
                .stream().findFirst().orElseThrow(() -> invalid("产品资料不存在或已停用"));
    }

    List<Sku> skus(Product line, Long projectId, Long phoneId, String visibility) {
        return skus(line, projectId, phoneId, visibility, null, null);
    }

    List<Long> formalSkuIds(long line, String itemCode) {
        String history = PhoneProductEvidence.historicalSkuSql("s");
        return jdbc.queryForList("""
                select s.product_id
                  from plm_product s join plm_product p on p.product_id=s.parent_product_id
                 where (case when p.product_type='product_line' then p.product_id else p.parent_product_id end)=?
                   and s.finished_product_code=? and s.deleted_flag=0 and p.deleted_flag=0
                   and (s.product_type='sku' or %s)
                   and (s.status='released' or (s.status='archived' and %s))
                 order by s.product_id
                """.formatted(history, history), Long.class, line, itemCode);
    }

    Sku formalSku(Product line, long skuId, String itemCode) {
        return skus(line, null, null, " and s.status in ('released','archived')", skuId, itemCode).stream()
                .filter(sku -> sku.phoneId() != null).findFirst()
                .orElseThrow(() -> invalid("PLM 正式 SKU 的产品、成品工序、手机码或颜色码需核对：" + itemCode));
    }

    Set<String> visibleProjectPhoneCodes(long line, long context, String visibility) {
        return Set.copyOf(jdbc.queryForList("""
                select distinct c.code_value
                  from plm_product s
                  join plm_phone_model_member m on m.id=s.phone_model_member_id
                       and m.status='enabled' and m.deleted_flag=0
                  join plm_code_item c on c.code_item_id=m.code_item_id and c.code_type='phone_model'
                       and c.status='enabled' and c.deleted_flag=0
                 where s.product_type='model_variant' and s.deleted_flag=0 and s.parent_product_id=?
                   and (? or s.product_id=?)
                   and coalesce(nullif(s.phone_model_code,''),c.code_value)=c.code_value
                """ + visibility, String.class, line, context == line, context));
    }

    Map<Long, Sku> pairingSkus(Product line) {
        var ordinary = skus(line, null, null, " and s.status in ('released','archived')").stream()
                .filter(sku -> sku.phoneId() != null).toList();
        var counts = ordinary.stream().collect(Collectors.groupingBy(Sku::itemCode, Collectors.counting()));
        return ordinary.stream().filter(sku -> counts.get(sku.itemCode()) == 1)
                .collect(Collectors.toMap(Sku::id, Function.identity()));
    }

    Map<Long, Sku> lockPairingSkus(Product line, List<Long> skuIds) {
        var ids = skuIds.stream().distinct().sorted().toList();
        if (ids.isEmpty()) return Map.of();
        String slots = String.join(",", java.util.Collections.nCopies(ids.size(), "?"));
        var args = new ArrayList<Object>();
        args.add(line.id());
        args.addAll(ids);

        jdbc.queryForList("select product_id from plm_product where product_id=? for update", Long.class, line.id());
        jdbc.queryForList("""
                select s.product_id
                from plm_product s join plm_product p on p.product_id=s.parent_product_id
                where (case when p.product_type='product_line' then p.product_id else p.parent_product_id end)=?
                  and s.product_id in (
                """ + slots + ") order by s.product_id for update of s,p", Long.class, args.toArray());

        var references = jdbc.query("""
                select m.id,m.code_item_id,m.brand_id
                from plm_product s join plm_product p on p.product_id=s.parent_product_id
                join plm_phone_model_member m on m.id=coalesce(s.phone_model_member_id,p.phone_model_member_id)
                where (case when p.product_type='product_line' then p.product_id else p.parent_product_id end)=?
                  and s.product_id in (
                """ + slots + ") order by m.id for update of m",
                (rs, row) -> new PairingReferences(rs.getObject(1, Long.class),
                        rs.getObject(2, Long.class), rs.getObject(3, Long.class)), args.toArray());
        references.stream().map(PairingReferences::brandId).filter(Objects::nonNull).distinct().sorted()
                .forEach(id -> jdbc.queryForList("select id from plm_phone_brand where id=? for update", Long.class, id));
        references.stream().map(PairingReferences::codeItemId).filter(Objects::nonNull).distinct().sorted()
                .forEach(id -> jdbc.queryForList("select code_item_id from plm_code_item where code_item_id=? for update", Long.class, id));

        var available = pairingSkus(product(line.id()));
        return ids.stream().filter(available::containsKey)
                .collect(Collectors.toMap(Function.identity(), available::get));
    }

    Set<Long> writablePairingIds(List<Long> skuIds, String scope) {
        if (skuIds.isEmpty()) return Set.of();
        String slots = String.join(",", java.util.Collections.nCopies(skuIds.size(), "?"));
        return Set.copyOf(jdbc.queryForList("select s.product_id from plm_product s where s.deleted_flag=0 and (" + scope
                + ") and s.product_id in (" + slots + ")", Long.class, skuIds.toArray()));
    }

    Sku connectorSku(Product line, long skuId, String expectedCode) {
        return skus(line, null, null, " and s.status='released'", skuId, null).stream()
                .filter(sku -> sku.phoneId() != null && sku.itemCode().equals(expectedCode)).findFirst()
                .orElseThrow(() -> invalid("PLM 正式普通 SKU 或成品码已变化，请核对后重放审批"));
    }

    private List<Sku> skus(Product line, Long projectId, Long phoneId, String visibility, Long skuId,
                           String itemCode) {
        String history = PhoneProductEvidence.historicalSkuSql("s");
        var args = new ArrayList<Object>();
        args.add(line.id());
        args.add(line.launched() && projectId==null && phoneId==null);
        String selection = "";
        if (projectId != null) {
            selection += " and (s.parent_product_id=? or s.product_id=?)";
            args.add(projectId);
            args.add(projectId);
        }
        if (phoneId != null) {
            selection += " and m.id=?";
            args.add(phoneId);
        }
        if (skuId != null) {
            selection += " and s.product_id=?";
            args.add(skuId);
        }
        if (itemCode != null) {
            selection += " and s.finished_product_code=?";
            args.add(itemCode);
        }
        var rows = jdbc.query("""
                select s.product_id,s.parent_product_id,s.product_name,s.finished_product_code,s.product_code,
                       m.id as phone_id, c.code_value as phone_code, m.model_name, b.name as brand_name,
                       coalesce(s.color_code,'') as color_code,coalesce(s.color,'') as color,
                       coalesce(s.phone_model_code,'') as saved_phone_code
                from plm_product s join plm_product p on p.product_id=s.parent_product_id
                left join plm_phone_model_member m on m.id=coalesce(s.phone_model_member_id,p.phone_model_member_id)
                left join plm_phone_brand b on b.id=m.brand_id
                left join plm_code_item c on c.code_item_id=m.code_item_id and c.code_type='phone_model'
                    and c.status='enabled' and c.deleted_flag=0
                where (case when p.product_type='product_line' then p.product_id else p.parent_product_id end)=?
                  and p.deleted_flag=0 and p.master_data_status='active' and s.deleted_flag=0
                  and coalesce(p.lock_status,'') not in ('frozen','abandoned') and p.status<>'abandoned'
                  and s.master_data_status='active' and coalesce(s.lock_status,'') not in ('frozen','abandoned')
                  and (s.product_type='sku' or %s)
                  and (s.status='released' or (? and s.status='draft' and s.product_type='sku') or (s.status='archived' and %s))
                  and (coalesce(s.phone_model_member_id,p.phone_model_member_id) is null or
                       (m.deleted_flag=0 and m.status='enabled' and b.deleted_flag=0 and b.status='enabled'))
                  %s
                order by s.product_id
                """.formatted(history, history, selection + visibility), (rs, n) -> {
            Long model = rs.getObject("phone_id", Long.class);
            String skuCode = rs.getString("finished_product_code");
            if (model == null && (skuCode == null || skuCode.isBlank())) skuCode = rs.getString("product_code");
            String phoneCode = rs.getString("phone_code");
            String savedPhone = rs.getString("saved_phone_code");
            if (!savedPhone.isBlank() && !savedPhone.equals(phoneCode)) return null;
            return new Sku(rs.getLong(1), rs.getLong(2), rs.getString(3), skuCode, null, model, phoneCode,
                    rs.getString("model_name"), rs.getString("brand_name"), rs.getString("color_code"), rs.getString("color"));
        }, args.toArray());
        Set<String> finalOperations = productCoding.finishedOperationCodes(line.id());
        var valid = new ArrayList<Sku>();
        for (Sku sku : rows) {
            if (sku == null || sku.itemCode() == null || sku.itemCode().isBlank()) continue;
            if (sku.phoneId() == null) {
                if (!sku.itemCode().startsWith("N") || validNonPhoneCode(sku, line, finalOperations)) valid.add(sku);
                continue;
            }
            try {
                var parts = codes.parseProductStateCode(sku.itemCode());
                if (!Objects.equals(parts.productSpecificCode(), line.specificCode())
                        || !Objects.equals(parts.phoneModelCode(), sku.phoneCode())
                        || !Objects.equals(parts.colorCode(), sku.colorCode())
                        || !finalOperations.contains(parts.operationCode())) continue;
                valid.add(new Sku(sku.id(), sku.parentId(), sku.name(), sku.itemCode(),
                        codes.generateProductLineCode(parts.productSpecificCode(), parts.operationCode()), sku.phoneId(),
                        sku.phoneCode(), sku.phoneName(), sku.brandName(), sku.colorCode(), sku.colorName()));
            } catch (BusinessException invalidCode) {
                // A historical catalogue value may still be displayed elsewhere in PLM.
            }
        }
        return valid;
    }

    private boolean validNonPhoneCode(Sku sku, Product line, Set<String> operations) {
        try {
            var parts = codes.parseProductStateCode(sku.itemCode());
            return Objects.equals(parts.productSpecificCode(), line.specificCode())
                    && operations.contains(parts.operationCode()) && Objects.equals(parts.colorCode(), sku.colorCode());
        } catch (BusinessException invalidCode) {
            return false;
        }
    }

    List<Mapping> mappings(long productId) {
        return jdbc.query("""
                select mapping_id,mapping_code,hole_type,reference_phone_model_id,reference_phone_model_code,color_code
                from plm_finished_product_mapping where product_line_id=? and status='active'
                order by hole_type,reference_phone_model_id,color_code,mapping_id
                """, (rs, n) -> {
            long id = rs.getLong(1);
            var molds = mappingMolds(id);
            String structure = mappingStructure(id,molds);
            return new Mapping(id,rs.getString(2),rs.getString(3),rs.getLong(4),rs.getString(5),rs.getString(6),
                    members(id,"product_id"),members(id,"phone_model_id"),structure==null ? List.of() : molds,structure);
        }, productId);
    }

    private String mappingStructure(long mapping, List<Long> molds) {
        if (molds.isEmpty()) return null;
        var args = new ArrayList<Object>();
        args.add(mapping);
        args.addAll(molds);
        String marks = String.join(",",java.util.Collections.nCopies(molds.size(),"?"));
        var structures = jdbc.queryForList("""
                select distinct e.structure_description from plm_finished_product_mapping_mold_basis b
                join plm_mold_entity_identity e on e.entity_id=b.entity_id and e.status='active'
                where b.mapping_id=? and b.mold_set_id in (%s)
                """.formatted(marks),String.class,args.toArray());
        return structures.size()==1 ? structures.get(0) : null;
    }

    private List<Long> members(long mapping, String field) {
        return jdbc.queryForList("select distinct " + field + " from plm_finished_product_mapping_sku where mapping_id=? order by " + field,
                Long.class, mapping);
    }

    List<Long> mappingMolds(long mappingId) {
        return jdbc.queryForList("""
                select distinct s.mold_set_id
                from plm_finished_product_mapping_mold_basis b
                join plm_finished_product_mapping m on m.mapping_id=b.mapping_id and m.status='active'
                join plm_mold_entity_identity e on e.entity_id=b.entity_id and e.mold_set_id=b.mold_set_id and e.status='active'
                join plm_collaboration_mold_set s on s.mold_set_id=b.mold_set_id and s.deleted_flag=0
                    and s.master_data_status='active'
                left join plm_mold_entity_code_mapping a on a.mapping_code_id=b.mapping_code_id and a.entity_id=b.entity_id
                where b.mapping_id=? and (b.mapping_code_id is null or
                      (a.status='active' and a.phone_model_id=b.phone_model_id and a.mapping_code=b.mapping_code))
                group by s.mold_set_id
                having count(*) = (select count(distinct phone_model_id)*2 from plm_finished_product_mapping_sku where mapping_id=?)
                order by s.mold_set_id
                """, Long.class, mappingId, mappingId);
    }

    List<Mold> ordinaryMolds(long lineId, Sku sku) {
        if (sku.phoneId() == null) return List.of();
        return jdbc.query("""
                select s.mold_set_id,s.set_name,s.actual_mexico_arrival_date <= (now() at time zone 'Asia/Shanghai')::date as arrived
                from plm_collaboration_mold_set s join plm_collaboration_item i on i.item_id=s.item_id
                where s.deleted_flag=0 and s.master_data_status='active'
                  and i.deleted_flag=0 and i.master_data_status='active' and i.product_line_id=?
                  and (
                    exists(select 1 from plm_mold_application a where a.deleted_flag=0 and a.mold_set_id=s.mold_set_id
                        and a.project_id=? and a.phone_model_id=? and a.product_line_id=i.product_line_id)
                    or exists(select 1 from plm_collaboration_item_project ip
                        join plm_collaboration_phone_set_compatibility c on c.item_id=ip.item_id
                        where ip.item_id=s.item_id and ip.project_id in (?, ?, i.product_line_id) and c.mold_set_id=s.mold_set_id
                          and c.phone_model_id=? and c.pc_confirmed and c.tpu_confirmed)
                    or exists(select 1 from plm_finished_product_mapping_sku link
                        join plm_finished_product_mapping f on f.mapping_id=link.mapping_id and f.status='active'
                        join plm_finished_product_mapping_mold_basis b on b.mapping_id=f.mapping_id
                        join plm_mold_entity_identity e on e.entity_id=b.entity_id and e.status='active'
                        left join plm_mold_entity_code_mapping a on a.mapping_code_id=b.mapping_code_id
                        where link.product_id=? and b.phone_model_id=? and b.mold_set_id=s.mold_set_id
                          and (b.mapping_code_id is null or a.status='active')
                        group by link.mapping_id having count(distinct b.material_code)=2)
                    or (exists(select 1 from plm_mold_share_confirmation c where c.product_line_id=i.product_line_id
                                and c.phone_model_id=? and c.mold_set_id=s.mold_set_id)
                        and (select count(*) from plm_product v where v.parent_product_id=i.product_line_id
                                and v.product_type='model_variant' and v.phone_model_member_id=? and v.deleted_flag=0
                                and v.master_data_status='active' and v.status not in ('archived','abandoned'))=1)
                  ) order by s.mold_set_id
                """, (rs, n) -> new Mold(rs.getLong(1), rs.getString(2), rs.getBoolean(3)),
                lineId, sku.parentId(), sku.phoneId(), sku.id(), sku.parentId(), sku.phoneId(),
                sku.id(), sku.phoneId(), sku.phoneId(), sku.phoneId());
    }

    boolean arrived(List<Long> moldIds) {
        if (moldIds.isEmpty()) return false;
        String marks = String.join(",", java.util.Collections.nCopies(moldIds.size(), "?"));
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                select exists (select 1 from plm_collaboration_mold_set where mold_set_id in (%s)
                    and actual_mexico_arrival_date <= (now() at time zone 'Asia/Shanghai')::date
                    and deleted_flag=0 and master_data_status='active')
                """.formatted(marks), Boolean.class, moldIds.toArray()));
    }

    static BusinessException invalid(String message) { return new BusinessException(40001, message); }
}
