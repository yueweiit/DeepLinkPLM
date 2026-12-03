package com.yuewei.plm.module.integration.mes;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuewei.plm.common.util.ProductBusinessCodeGenerator;
import com.yuewei.plm.module.moldapplication.MoldApplicationBusinessStatus;
import com.yuewei.plm.module.moldreference.MoldCompatibilityPolicy;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class MesMoldCodeCatalog {
    private static final String WHOLE_CODE = "^(" + ProductBusinessCodeGenerator.COMPLETE_MOLD_CODE_REGEX + ")$";
    private static final String SQL = """
        with evidence(code_text, source, precedence, bound_product_id, part_type, code_list) as (
            select mp.original_mold_code, 'PHYSICAL_PART', 1, i.product_line_id, mp.part_type, false
              from plm_collaboration_mold_part mp
              join plm_collaboration_mold_set s on s.mold_set_id=mp.mold_set_id and s.deleted_flag=0
              join plm_collaboration_item i on i.item_id=s.item_id and i.deleted_flag=0
            union all
            select mc.mold_code, 'PRODUCT_REGISTRY', 2, mc.product_id, null, false
              from plm_product_mold_code mc where mc.deleted_flag=0
            union all
            select i.engraved_code, 'MOLD_ARCHIVE', 3, i.product_line_id, null, true
              from plm_collaboration_item i where i.deleted_flag=0
            union all
            select a.generated_codes, 'APPROVED_APPLICATION', 4, a.product_line_id, null, true
              from plm_mold_application a where a.deleted_flag=0 and (%s)='approved'
            union all
            select src.mold_code, case src.source_system when 'erp' then 'ERP_CATALOG' else 'DINGTALK_CATALOG' end,
                   5, null, src.part_type, false
              from plm_mold_code_source src
        ), code_evidence as (
            select matches.parts[1] raw_code, upper(matches.parts[1]) collate "C" code_key,
                   upper(matches.parts[2]) product_specific_code, matches.parts[3] material_code,
                   upper(matches.parts[4]) hole_marker, matches.parts[5] reference_phone_code,
                   e.source, e.precedence, e.part_type,
                   upper(btrim(coalesce(line.product_specific_code, parent.product_specific_code, bound.product_specific_code))) bound_specific_code
              from evidence e
              cross join lateral regexp_matches(
                  case when e.code_list then regexp_replace(e.code_text,:escapedWhitespace,' ','g') else btrim(e.code_text) end,
                  case when e.code_list then :codeToken else :wholeCode end, 'gi'
              ) matches(parts)
              left join plm_product bound on bound.product_id=e.bound_product_id
              left join plm_product parent on parent.product_id=bound.parent_product_id
              left join plm_product line on line.product_id=parent.parent_product_id and line.product_type='product_line'
             where upper(matches.parts[1]) collate "C">:after
               and (:productCode='' or upper(matches.parts[2])=:productCode)
        ), codes as (
            select code_key, product_specific_code, material_code, hole_marker, reference_phone_code,
                   (array_agg(raw_code order by precedence, raw_code collate "C"))[1] mold_code,
                   array_agg(distinct raw_code collate "C" order by raw_code collate "C") original_codes,
                   array_agg(distinct source order by source) sources,
                   bool_and(source in ('ERP_CATALOG','DINGTALK_CATALOG')) source_only,
                   bool_or(nullif(bound_specific_code,'') is not null and bound_specific_code<>product_specific_code) product_conflict,
                   bool_or((part_type='PC' and material_code<>'20') or (part_type='TPU' and material_code<>'10')) material_conflict
              from code_evidence
             group by code_key, product_specific_code, material_code, hole_marker, reference_phone_code
        ), product_lines as (
            select p.product_id, p.product_name, p.product_code, p.master_data_status,
                   upper(btrim(p.product_specific_code)) specific_code,
                   count(*) over (partition by upper(btrim(p.product_specific_code))) matches
              from plm_product p where p.product_type='product_line' and p.deleted_flag=0
        ), phones as (
            select pm.id, pm.model_name, c.code_value
              from plm_phone_model_member pm
              join plm_phone_brand b on b.id=pm.brand_id and b.status='enabled'
              join plm_code_item c on c.code_item_id=pm.code_item_id and c.code_type='phone_model'
                and c.status='enabled' and c.deleted_flag=0 and c.code_value ~ '^[0-9]{4}$'
             where pm.status='enabled'
        ), verified_parts as (
            select i.item_id, s.mold_set_id, i.product_line_id, mp.part_type,
                   case mp.part_type when 'PC' then '20' when 'TPU' then '10' end material_code,
                   case when btrim(mp.original_mold_code)~*:wholeCode then upper(btrim(mp.original_mold_code)) end original_key,
                   case when btrim(mc.mold_code)~*:wholeCode then upper(btrim(mc.mold_code)) end registry_key
              from plm_collaboration_mold_part mp
              join plm_collaboration_mold_set s on s.mold_set_id=mp.mold_set_id
                and s.deleted_flag=0 and s.master_data_status='active'
              join plm_collaboration_item i on i.item_id=s.item_id
                and i.deleted_flag=0 and i.master_data_status='active'
              left join plm_product_mold_code mc on mc.product_mold_code_id=mp.product_mold_code_id
                and mc.deleted_flag=0 and mc.status='active'
             where %s and mp.acceptance_status is distinct from 'failed'
               and (mp.product_mold_code_id is null or mc.product_mold_code_id is not null)
        ), part_fits as (
            select p.*, ph.id phone_id, ph.code_value phone_code, ph.model_name
              from verified_parts p
              join plm_collaboration_phone_set_compatibility compat using (item_id,mold_set_id)
              join phones ph on ph.id=compat.phone_model_id
             where (p.part_type='PC' and compat.pc_confirmed and nullif(btrim(compat.pc_evidence),'') is not null)
                or (p.part_type='TPU' and compat.tpu_confirmed and nullif(btrim(compat.tpu_evidence),'') is not null)
        ), mapping_fits as (
            select c.code_key, m.product_line_id, f.phone_id, f.phone_code, f.model_name, f.mold_set_id,
                   m.hole_type, m.structure_description, m.mapping_code
              from plm_mold_entity_code_mapping m
              join plm_mold_entity_identity e on e.entity_id=m.entity_id and e.status='active'
                and (e.product_line_id,e.material_code,e.hole_type,e.structure_description)=
                    (m.product_line_id,m.material_code,m.hole_type,m.structure_description)
              join plm_product_mold_code mc on mc.product_mold_code_id=e.primary_product_mold_code_id
                and mc.product_id=e.product_line_id and mc.deleted_flag=0 and mc.status='active'
                and upper(btrim(mc.mold_code))=upper(btrim(e.primary_code))
              join codes c on c.code_key=upper(btrim(e.primary_code)) and c.material_code=e.material_code
              join part_fits f on (f.item_id,f.mold_set_id,f.phone_id,f.material_code)=
                                  (e.item_id,e.mold_set_id,m.phone_model_id,e.material_code)
                and (f.original_key is null or f.original_key=c.code_key)
                and (f.registry_key is null or f.registry_key=c.code_key or f.product_line_id<>e.product_line_id)
              cross join lateral regexp_match(btrim(m.mapping_code), :wholeCode, 'i') alias_code(parts)
             where m.status='active'
               and upper(alias_code.parts[2])=c.product_specific_code and alias_code.parts[3]=c.material_code
               and alias_code.parts[5]=f.phone_code
               and upper(alias_code.parts[4])=case m.hole_type when 'large' then 'D' when 'precision' then 'J' when 'mixed' then 'H' end
               and (coalesce(c.hole_marker,'')='' or c.hole_marker=upper(alias_code.parts[4]))
               and exists (select 1 from phones ref where ref.code_value=c.reference_phone_code)
               and exists (
                   select 1 from plm_manufacturing_relation r
                    where r.status='active' and (r.item_id,r.mold_set_id,r.product_line_id,r.phone_model_id,r.hole_type,r.structure_description)=
                        (e.item_id,e.mold_set_id,m.product_line_id,m.phone_model_id,m.hole_type,m.structure_description)
               )
               and (m.source_manufacturing_relation_id is null or exists (
                   select 1 from plm_manufacturing_relation r where r.relation_id=m.source_manufacturing_relation_id
                     and r.status='active' and (r.item_id,r.mold_set_id,r.product_line_id)=(e.item_id,e.mold_set_id,m.product_line_id)
               ))
            union all
            select c.code_key, m.product_line_id, f.phone_id, f.phone_code, f.model_name, f.mold_set_id,
                   m.hole_type, m.structure_description, null
              from plm_mold_share_mapping m
              join plm_product_mold_code mc on mc.product_mold_code_id=m.product_mold_code_id
                and mc.product_id=m.product_line_id and mc.deleted_flag=0 and mc.status='active'
              join codes c on c.code_key=upper(btrim(mc.mold_code)) and c.material_code=m.material_code
              join phones ref on ref.id=m.reference_phone_model_id and ref.code_value=c.reference_phone_code
              join plm_manufacturing_relation r on r.relation_id=m.manufacturing_relation_id
                and r.version=m.manufacturing_relation_version and r.status='active'
                and (r.product_line_id,r.phone_model_id,r.hole_type,r.structure_description)=
                    (m.product_line_id,m.source_phone_model_id,m.hole_type,m.structure_description)
              join part_fits f on (f.item_id,f.mold_set_id,f.phone_id,f.material_code)=
                                  (r.item_id,r.mold_set_id,r.phone_model_id,m.material_code)
                and coalesce(f.original_key,f.registry_key)=c.code_key
                and (f.registry_key is null or f.registry_key=c.code_key)
             where m.status='active'
               and (coalesce(c.hole_marker,'')='' or
                   c.hole_marker=case m.hole_type when 'large' then 'D' when 'precision' then 'J' when 'mixed' then 'H' end)
        ), applicable as (
            select distinct on (code_key, product_line_id, mold_set_id, phone_id, hole_type, structure_description)
                   code_key, product_line_id, phone_id, phone_code, model_name, mold_set_id,
                   hole_type, structure_description, mapping_code, 'ENGINEERING_MAPPING' relationship_type
              from mapping_fits
             order by code_key, product_line_id, mold_set_id, phone_id, hole_type, structure_description, mapping_code nulls last
        ), fits as (
            select * from applicable
            union all
            select c.code_key, f.product_line_id, f.phone_id, f.phone_code, f.model_name, f.mold_set_id,
                   null, null, null, 'CONFIRMED_PART_FIT'
              from part_fits f
              join codes c on c.code_key=coalesce(f.original_key,f.registry_key) and c.material_code=f.material_code
             where (f.registry_key is null or f.registry_key=c.code_key)
               and not exists (
                   select 1 from applicable a
                    where (a.code_key,a.product_line_id,a.mold_set_id,a.phone_id)=
                          (c.code_key,f.product_line_id,f.mold_set_id,f.phone_id)
               )
        ), page as (
            select c.*, p.product_id, p.product_code, p.product_name, p.master_data_status
              from codes c
              left join product_lines p on p.specific_code=c.product_specific_code and p.matches=1
             where :phoneCode='' or c.reference_phone_code=:phoneCode or (
                 p.master_data_status='active' and exists (
                     select 1 from fits f where f.code_key=c.code_key and f.product_line_id=p.product_id and f.phone_code=:phoneCode
                 )
             )
             order by c.code_key limit :fetchSize
        )
        select page.*,
               coalesce((select jsonb_agg(jsonb_build_object(
                   'phoneModelId',ph.id::text,'phoneModelCode',ph.code_value,'phoneModelName',ph.model_name
               ) order by ph.id) from phones ph where ph.code_value=page.reference_phone_code), '[]'::jsonb) reference_phones,
               coalesce((select jsonb_agg(jsonb_build_object(
                   'phoneModelId',f.phone_id::text,'phoneModelCode',f.phone_code,'phoneModelName',f.model_name,
                   'moldSetId',f.mold_set_id::text,'relationshipType',f.relationship_type,'mappingCode',f.mapping_code,
                   'holeType',f.hole_type,'structureDescription',f.structure_description
               ) order by f.phone_code, f.phone_id, f.mold_set_id, f.hole_type, f.structure_description)
                 from fits f where f.code_key=page.code_key and f.product_line_id=page.product_id
                   and page.master_data_status='active'), '[]'::jsonb) applicable_phones
          from page order by code_key
        """.formatted(MoldApplicationBusinessStatus.SQL, MoldCompatibilityPolicy.confirmedSql("mp"));

    private final NamedParameterJdbcTemplate jdbc;
    private final ObjectMapper mapper;

    public MesMoldCodeCatalog(JdbcTemplate jdbc, ObjectMapper mapper) {
        this.jdbc = new NamedParameterJdbcTemplate(jdbc);
        this.mapper = mapper;
    }

    Page page(String productCode, String phoneCode, String after, int limit) {
        var parameters = new MapSqlParameterSource()
            .addValue("wholeCode", WHOLE_CODE)
            .addValue("codeToken", ProductBusinessCodeGenerator.COMPLETE_MOLD_CODE_TOKEN_REGEX)
            .addValue("escapedWhitespace", "\\\\[nrt]")
            .addValue("productCode", productCode)
            .addValue("phoneCode", phoneCode)
            .addValue("after", after)
            .addValue("fetchSize", limit + 1);
        List<MoldCode> rows = jdbc.query(SQL, parameters, this::mapCode);
        boolean hasMore = rows.size() > limit;
        List<MoldCode> items = hasMore ? List.copyOf(rows.subList(0, limit)) : List.copyOf(rows);
        return new Page(items, hasMore, hasMore ? items.get(items.size() - 1).codeKey() : null);
    }

    private MoldCode mapCode(ResultSet row, int index) throws SQLException {
        String materialCode = row.getString("material_code");
        String material = ProductBusinessCodeGenerator.moldPartType(materialCode);
        String productId = row.getString("product_id");
        String marker = ProductBusinessCodeGenerator.moldHoleMarker(row.getString("code_key"));
        List<Phone> referencePhones = readList(row.getString("reference_phones"), new TypeReference<>() {});
        List<Fit> applicablePhones = readList(row.getString("applicable_phones"), new TypeReference<>() {});
        var reviews = new ArrayList<String>();
        if (productId == null) reviews.add("PRODUCT_LINK_UNRESOLVED");
        if (row.getBoolean("product_conflict")) reviews.add("PRODUCT_CODE_CONFLICT");
        if (productId != null && !"active".equals(row.getString("master_data_status"))) reviews.add("PRODUCT_INACTIVE");
        if (referencePhones.isEmpty()) reviews.add("REFERENCE_PHONE_LINK_UNRESOLVED");
        if (material == null || row.getBoolean("material_conflict")) reviews.add("MATERIAL_CODE_CONFLICT");
        if (row.getBoolean("source_only")) reviews.add("SOURCE_CATALOG_ONLY");
        return new MoldCode(row.getString("code_key"), row.getString("mold_code"), row.getString("product_specific_code"),
            productId, row.getString("product_code"), row.getString("product_name"), materialCode, material,
            marker.isEmpty() ? null : marker, row.getString("reference_phone_code"), referencePhones, applicablePhones,
            strings(row, "original_codes"), strings(row, "sources"), reviews.isEmpty() ? "LINKED" : "NEEDS_REVIEW",
            List.copyOf(reviews));
    }

    private static List<String> strings(ResultSet row, String column) throws SQLException {
        return List.of((String[]) row.getArray(column).getArray());
    }

    private <T> T readList(String json, TypeReference<T> type) throws SQLException {
        try {
            return mapper.readValue(json, type);
        } catch (JsonProcessingException error) {
            throw new SQLException("Could not read mold code relation projection", error);
        }
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record Page(List<MoldCode> items, boolean hasMore, String nextCursor) {}

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record MoldCode(String codeKey, String moldCode, String productSpecificCode, String productId,
                           String productCode, String productName, String materialCode, String material, String holeMarker,
                           String referencePhoneModelCode, List<Phone> referencePhoneModels, List<Fit> applicablePhones,
                           List<String> originalCodes, List<String> sources, String associationStatus, List<String> reviewReasons) {}

    public record Phone(String phoneModelId, String phoneModelCode, String phoneModelName) {}

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record Fit(String phoneModelId, String phoneModelCode, String phoneModelName, String moldSetId,
                      String relationshipType, String mappingCode, String holeType, String structureDescription) {}
}
