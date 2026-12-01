package com.yuewei.plm.module.attachment.service;

import com.yuewei.plm.module.partner.PartnerCatalogStyles;
import com.yuewei.plm.module.partner.PartnerSelectionWorkbook;
import com.yuewei.plm.module.pilot.PilotAccessService;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** The library describes authorized families and uses only explicitly linked business metadata. */
final class DocumentLibrary {
    static final Set<String> SECTIONS = Set.of("all", "photos", "engineering", "documents", "pending");
    static final Set<String> ORIGINS = Set.of("supplier", "project");
    private static final String RASTER = "('jpg','jpeg','png','webp')";
    private static final String MODEL = "('step','stp','igs','iges','stl','obj','3dm','prt','sldprt','sldasm','x_t','x_b')";
    private static final String OFFICE = "('doc','docx','xls','xlsx','ppt','pptx','csv','txt')";

    private DocumentLibrary() {}

    static String projection(PilotAccessService access) {
        String scope = access.visibleSqlClause("partner", "r.record_id");
        String supplierScope = access.visibleSqlClause("supplier_profile", "sup.supplier_id");
        String projectScope = access.visibleSqlClause("product", "p.product_id");
        String sources = PartnerCatalogStyles.sourceSql(true, scope + " " + """
            and r.record_id in (
              select p.record_id from partner_files p join families f on f.doc_family=p.doc_family
              where lower(f.file_ext) in %s
            )
            """.formatted(RASTER));
        return """
          , partner_links as (
              select f.doc_family,r.object_id as record_id from families f
              join refs r on r.family_id=f.doc_family and r.object_type='partner'
              union
              select v.doc_family,p.record_id from visible v
              join plm_partner_file p on p.attachment_id=v.attachment_id
          ), partner_files as (
              select l.doc_family,l.record_id
              from partner_links l join plm_partner_record r using(record_id)
              where r.deleted_flag=0 and (%10$s)
          ), partner_owners as (
              select f.doc_family,
                case when count(distinct r.supplier_code)=1 then min(r.supplier_code) end supplier_code,
                count(distinct r.supplier_code)>1 ambiguous,
                bool_or(r.kind='selection') from_selection,
                bool_or(r.kind='supplier_quote') from_quote
              from partner_files f join plm_partner_record r using(record_id)
              group by f.doc_family
          ), catalog_sources as (%1$s
          ), raster_context as (
              select p.doc_family,p.record_id,v.attachment_id
              from partner_files p join families f using(doc_family) join visible v using(doc_family)
              where lower(f.file_ext) in %2$s and lower(v.file_ext) in %2$s
          ), style_file_links as materialized (
              -- Expand each catalog row once, before joining its image IDs to the visible families.
              select s.record_id,s.row_id,item->>'id' attachment_key,v.usage
              from catalog_sources s
              cross join (values ('refs',null::text),('modelSheetRefs','source_photo')) v(field,usage)
              cross join lateral jsonb_array_elements(
                 case when jsonb_typeof(s.data->v.field)='array' then s.data->v.field else '[]'::jsonb end
              ) item
          ), image_evidence as (
              select p.doc_family,p.record_id,i.row_id::text row_id,
                case when starts_with(i.image_name,'%3$s') then 'physical_photo'
                     when starts_with(i.image_name,'%4$s') or starts_with(i.image_name,'%5$s') then 'source_photo'
                end usage
              from raster_context p join plm_partner_file_job_image i on i.attachment_id=p.attachment_id
              join plm_partner_file_job j on j.job_id=i.job_id and j.record_id=p.record_id
                and j.kind='import' and j.status='committed'
              union all
              select p.doc_family,l.record_id,l.row_id,l.usage
              from style_file_links l join raster_context p on p.record_id=l.record_id and l.attachment_key=p.attachment_id::text
              union all
              select p.doc_family,p.record_id,e.data->>'rowId','physical_photo'
              from raster_context p join plm_partner_event e on e.record_id=p.record_id
                and e.action='catalog_photo' and e.data->>'fileId'=p.attachment_id::text
          ), source_images as (
              select distinct e.doc_family,
                btrim(s.supplier_code) supplier_code,
                coalesce('style:'||style.style_id::text,s.source_kind||':'||s.row_id) style_key,
                coalesce(nullif(btrim(s.data->>'name'),''),style.code) style_name,
                style.code style_code,e.usage evidence
              from image_evidence e join catalog_sources s using(record_id,row_id)
              left join plm_partner_catalog_style_source sl on sl.record_id=s.record_id and sl.source_kind=s.source_kind and sl.row_id=s.row_id::uuid
              left join plm_partner_catalog_style style on style.style_id=sl.style_id and style.supplier_code=s.supplier_code
              where nullif(btrim(s.supplier_code),'') is not null
          ), supplier_context as (
              select doc_family,
                case when count(distinct supplier_code)=1 then min(supplier_code) end supplier_code,
                count(distinct supplier_code)>1 ambiguous,
                case when count(distinct style_key)=1 then min(style_key) end style_key,
                case when count(distinct style_key)=1 then min(style_name) end style_name,
                case when count(distinct style_key)=1 then min(style_code) end style_code,
                count(distinct style_key)>1 shared_style,
                string_agg(distinct concat_ws(' ',style_name,style_code),' ') style_search,
                case when count(distinct evidence)=1 then min(evidence) end evidence
              from source_images group by doc_family
          ), project_links as (
              select doc_family,owner_object_id product_id from families
              where lower(file_ext) in %2$s and lower(owner_object_type) in ('product','project')
              union all
              select f.doc_family,r.object_id from families f
              join refs r on r.family_id=f.doc_family and r.object_type='product'
              where lower(f.file_ext) in %2$s and lower(f.owner_object_type)='document'
          ), project_context as (
              select l.doc_family,min(p.product_id) id,min(p.product_name) name,min(p.product_code) code
              from project_links l join plm_product p using(product_id)
              where p.deleted_flag=0 and p.product_type is distinct from 'sku' and (%11$s)
              group by l.doc_family having count(distinct p.product_id)=1
          ), file_context as (
              select f.*,lower(coalesce(f.file_ext,'')) ext, s.evidence, s.style_key,s.style_name,s.style_code,
                coalesce(s.shared_style,false) shared_style,s.style_search,
                coalesce(cf.classification_id,0) classification_revision, cf.usage assigned_usage,
                cf.previous_usage,cf.actor_id classification_actor_id,coalesce(not cf.reversal,false) classification_reversible,
                p.from_selection,p.from_quote,
                case when owner.code is not null then 'supplier' when pr.id is not null then 'project' end album_origin,
                coalesce(owner.code,pr.id::text) album_key,
                coalesce(nullif(btrim(sup.data->>'shortName'),''),sup.supplier_name,pr.name,owner.code) album_name,
                coalesce(sup.supplier_name,pr.name,owner.code) album_full_name,coalesce(owner.code,pr.code) album_code
              from families f
              left join partner_owners p using(doc_family)
              left join supplier_context s using(doc_family)
              cross join lateral (select case when not coalesce(s.ambiguous,false)
                then coalesce(s.supplier_code,case when not coalesce(p.ambiguous,false) then p.supplier_code end)
                end code) owner
              left join plm_supplier_profile sup on sup.supplier_code=owner.code and sup.deleted_flag=0 and (%9$s)
              left join project_context pr on pr.doc_family=f.doc_family and s.doc_family is null and p.doc_family is null
              left join lateral (
                select h.classification_id,h.usage,h.previous_usage,h.actor_id,h.reversal from plm_document_classification h
                where h.family_id=f.doc_family order by h.classification_id desc limit 1
              ) cf on true
          ), detected_use as (
              select c.*,case
                when file_category='render_3d' then 'render'
                when file_category in ('sop','sip','testing','customer_confirm') then file_category
                when ext in %6$s then 'model_3d'
                when file_category='drawing' or ext in ('dwg','dxf') then 'drawing_2d'
                when file_category='engineering' then 'engineering_file'
                when ext in %2$s and album_origin='supplier' then evidence
                when ext in %2$s and album_origin='project' and file_category='sample_image' then 'project_photo'
                when ext in ('xls','xlsx','csv') and from_selection then 'selection_sheet'
                when (ext in %7$s or ext='pdf') and from_quote then 'supplier_material'
                when ext in %7$s then 'document'
              end detected_usage from file_context c
          ), file_use as (
              select d.*,case when assigned_usage=any(%8$s) then assigned_usage else detected_usage end library_usage
              from detected_use d
          ), library as (
              select u.*,case
                when library_usage in ('physical_photo','source_photo','project_photo') then 'photos'
                when library_usage in ('drawing_2d','model_3d','render','engineering_file') then 'engineering'
                when library_usage is not null then 'documents'
                else 'pending'
              end library_section from file_use u
          )
          """.formatted(sources, RASTER, PartnerSelectionWorkbook.PHYSICAL_IMAGE_PREFIX,
            PartnerSelectionWorkbook.SOURCE_IMAGE_PREFIX, PartnerSelectionWorkbook.MODEL_REFERENCE_PREFIX,
            MODEL, OFFICE, allowedSql(), supplierScope, scope, projectScope);
    }

    static String allowedSql() {
        return """
          array['document','testing','customer_confirm','engineering_file']::text[]
            || case when ext in %s and album_origin='supplier' then array['physical_photo','source_photo'] else array[]::text[] end
            || case when ext in %s and album_origin='project' then array['project_photo'] else array[]::text[] end
            || case when ext in %s then array['model_3d'] else array[]::text[] end
            || case when ext in ('pdf','dwg','dxf') or ext in %s then array['drawing_2d'] else array[]::text[] end
            || case when ext='pdf' or ext in %s then array['render'] else array[]::text[] end
          """.formatted(RASTER, RASTER, MODEL, RASTER, RASTER);
    }

    static String placement(DocumentService.Query query, List<Object> args) {
        List<String> terms = new ArrayList<>();
        if (!"all".equals(query.getSection())) {
            terms.add("f.library_section=?");
            args.add(query.getSection());
        }
        if (query.getUsage() != null && !query.getUsage().isBlank()) {
            terms.add("f.library_usage=?");
            args.add(query.getUsage());
        }
        if (query.getAlbumKey() != null) {
            terms.add("f.album_origin=? and f.album_key=?");
            args.add(query.getOrigin());
            args.add(query.getAlbumKey());
        }
        return terms.isEmpty() ? "true" : String.join(" and ", terms);
    }

    static void addFields(Map<String, Object> value, Map<String, Object> row, long actorId) {
        value.put("section", row.get("library_section"));
        value.put("usage", row.get("library_usage"));
        value.put("assignedUsage", row.get("assigned_usage"));
        value.put("classificationRevision", row.get("classification_revision"));
        value.put("canUndoClassification", canUndo(row, actorId));
        value.put("classificationChoices", List.of(row.get("classification_choices").toString().split(",")));
        value.put("origin", row.get("album_origin"));
        value.put("albumKey", row.get("album_key"));
        value.put("albumName", row.get("album_name"));
        value.put("styleKey", row.get("style_key"));
        value.put("styleName", row.get("style_name"));
        value.put("styleCode", row.get("style_code"));
        value.put("sharedStyle", row.get("shared_style"));
    }

    static boolean canUndo(Map<String,Object> row,long actorId) {
        return Boolean.TRUE.equals(row.get("classification_reversible"))
            && row.get("classification_actor_id") instanceof Number actor && actor.longValue()==actorId;
    }
}
