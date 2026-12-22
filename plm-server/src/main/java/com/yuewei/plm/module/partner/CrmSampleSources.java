package com.yuewei.plm.module.partner;

import com.yuewei.plm.module.moldreference.PhoneProductEvidence;
import java.util.*;
import static com.yuewei.plm.module.partner.PartnerValues.*;

/** Resolve the actual ordinary SKU. A shared finished-product mapping is never itself stock. */
final class CrmSampleSources {
    private final PartnerStore store;
    CrmSampleSources(PartnerStore store){this.store=store;}

    List<Map<String,Object>> candidates(String org,Map<String,Object> in) {
        String sku=required(in.get("sku"),"订单 SKU");
        String external=text(in.get("externalSkuId"));
        var rows=store.jdbc.queryForList("""
            with remote as (
              select local_sku_id as id from plm_crm_catalog_sku where
              (case when ?='' then crm_sku_id=? else external_sku_id=? end) and local_sku_id is not null
              union select internal_sku_id from plm_crm_listing_sku where (case when ?='' then crm_sku_id=? else 'partner-'||internal_sku_id::text=? end) and status='synced'
              union select x.product_id from plm_crm_catalog_sku c
                join plm_finished_product_mapping m on m.mapping_id=c.finished_mapping_id and m.status='active'
                join plm_finished_product_mapping_sku x on x.mapping_id=m.mapping_id where (case when ?='' then c.crm_sku_id=? else c.external_sku_id=? end)
            )
            select s.product_id as "productId",s.product_name as name,coalesce(nullif(s.finished_product_code,''),s.product_code) as "skuCode",
              coalesce(s.phone_model_member_id,p.phone_model_member_id) as "phoneModelId",
              m.model_name as "phoneName",c.code_value as "phoneCode",s.color_code as "colorCode",s.color as "colorName",
              line.product_id as "modelProductId",line.project_kind as "lineKind",line.development_mode as "lineMode",
              p.product_id as "parentId",p.project_kind as "projectKind",p.product_type as type,
              p.development_mode as "developmentMode",spec.spec_id as "specId",r.record_id as "partnerId",
              coalesce(nullif(r.supplier_code,''),r.data->>'supplierCode') as "supplierCode",
              spec.data->>'catalogConfigurationKey' as "catalogConfigurationKey",binding.identity_id as "identityId"
            from remote join plm_product s on s.product_id=remote.id
            join plm_product p on p.product_id=s.parent_product_id and p.deleted_flag=0 and p.master_data_status='active'
            left join plm_product line on line.product_id=case when p.product_type='product_line' then p.product_id else p.parent_product_id end
                and line.product_type='product_line' and line.deleted_flag=0 and line.master_data_status='active'
            left join plm_phone_model_member m on m.id=coalesce(s.phone_model_member_id,p.phone_model_member_id)
            left join plm_code_item c on c.code_item_id=m.code_item_id and c.code_type='phone_model' and c.status='enabled' and c.deleted_flag=0
            left join plm_partner_spec spec on spec.data->>'internalSkuId'=s.product_id::text and spec.deleted_flag=0
            left join plm_partner_record r on r.record_id=spec.record_id and r.deleted_flag=0 and r.kind='product'
            left join plm_crm_sample_mapping binding on binding.org=? and binding.sku=? and binding.product_id=s.product_id
            where (s.product_type='sku' or (s.product_type='model_variant' and s.status in ('released','archived')
                  and %s and exists (select 1 from plm_crm_catalog_sku paired
                        where paired.local_sku_id=s.product_id and paired.product_id=line.product_id
                          and paired.paired_item_code=s.finished_product_code and paired.crm_sku_id is not null
                          and (case when ?='' then paired.crm_sku_id=? else paired.external_sku_id=? end))))
              and s.master_data_status='active' and s.deleted_flag=0
              and coalesce(s.lock_status,'') not in ('frozen','abandoned') and s.status<>'abandoned'
              and coalesce(p.lock_status,'') not in ('frozen','abandoned') and p.status<>'abandoned'
              and (line.product_id is not null or r.record_id is not null)
              and (spec.spec_id is null or r.record_id is not null)
              and (nullif(s.phone_model_code,'') is null or s.phone_model_code=c.code_value)
              and (m.id is not null and m.deleted_flag=0 and m.status='enabled' or r.record_id is not null)
            order by s.product_id,spec.spec_id
            """.formatted(PhoneProductEvidence.historicalSkuSql("s")),
                external,sku,external,external,sku,external,external,sku,external,org,mappingKey(in),external,sku,external);
        var valid=rows.stream().filter(row->matches(row,in)).peek(row->{
            String domain=SampleDomains.project(row);
            if(number(row.get("partnerId"))>0)domain="partner";
            else if("unclassified".equals(domain)){
                boolean research="product_research".equals(row.get("lineKind"))||"launch_v1".equals(row.get("lineMode"));
                domain=research?"research":"model";
            }
            row.put("domain",domain);
        }).toList();
        // A previous receipt establishes an identity for that product only.
        // It cannot disambiguate the physical model on a different receipt.
        return valid;
    }
    private String mappingKey(Map<String,Object> in){
        return PartnerQualityRules.digest(store.json,List.of(text(in.get("sku")),text(in.get("externalSkuId")),
            text(in.get("phoneCode")),text(in.get("colorCode")),text(in.get("skuVersion"))));
    }
    static boolean matches(Map<String,Object> row,Map<String,Object> in) {
        for(String key:List.of("colorCode","phoneCode"))
            if(!text(in.get(key)).isEmpty()&&!text(in.get(key)).equals(text(row.get(key))))return false;
        return true;
    }
    long identity(String org,Map<String,Object> in) {
        var choices=candidates(org,in);
        long chosen=number(in.get("selectedProductId"));
        if(chosen>0) choices=choices.stream().filter(row->number(row.get("productId"))==chosen).toList();
        require(choices.size()==1,"订单 SKU 未唯一对应有效的 PLM 普通 SKU，请核对产品、型号、颜色和版本");
        var row=choices.get(0);
        long product=number(row.get("productId"));
        require(number(in.get("resolvedProductId"))==0||number(in.get("resolvedProductId"))==product,
                "订单对应的实际 SKU 已变化，请重新核对");
        var sample=new LinkedHashMap<String,Object>(row);
        sample.remove("productId");sample.remove("identityId");
        String domain=text(row.get("domain"));
        if(domain.equals("partner")) {
            sample.put("productId",row.get("partnerId"));sample.remove("modelProductId");
            sample.put("sourceType","partner");sample.put("catalogConfigurationKey",text(row.get("catalogConfigurationKey")));
        } else {
            sample.put("sourceType",domain.equals("research")?"self":"model");
            sample.put("sampleVersion","SKU-"+product);
            if(domain.equals("research")){
                Object line=sample.remove("modelProductId");
                sample.put("projectId","research".equals(SampleDomains.project(row))?row.get("parentId"):line);
                sample.put("sampleKind","成品");
                sample.put("phoneModelIds",List.of(row.get("phoneModelId")));
            }else if("model_extension".equals(row.get("projectKind")))sample.put("projectId",row.get("parentId"));
        }
        sample.remove("parentId");
        var evidence=new SampleIdentityRegistry(store).evidence(sample);
        require(evidence.exact(),"缺少有效型号或合作产品规格，待核对后再收样");
        store.jdbc.queryForList("select pg_advisory_xact_lock(hashtextextended(?,0))","sample-identity:"+evidence.key());
        var found=store.jdbc.queryForList("select identity_id from plm_sample_identity where identity_key=?",Long.class,evidence.key());
        long id;
        if(found.isEmpty()){
            id=store.createSalesIdentity(required(row.get("name"),"样品名称"));
            sample.put("status","active");sample.put("identityBasis",evidence.basis());sample.put("identityKey",evidence.key());
            sample.put("productName",row.get("name"));sample.put("salesManaged",true);
            store.jdbc.update("insert into plm_sample_identity(identity_id,identity_key,source_type,basis) values(?,?,?,?::jsonb)",
                    id,evidence.key(),sample.get("sourceType"),encode(store.json,evidence.basis()));
            store.revision(id,sample);store.save(id,sample);
            store.event(id,"sample_identity_create",Map.of("identityBasis",evidence.basis(),"inventoryCreated",false),"identity-create-"+id);
        } else id=found.get(0);
        require(number(row.get("identityId"))==0||number(row.get("identityId"))==id,"SKU 对应的原样品身份已变化，请核对");
        store.jdbc.update("insert into plm_crm_sample_mapping(org,sku,product_id,identity_id) values(?,?,?,?) on conflict do nothing",
                org,mappingKey(in),product,id);
        return id;
    }

    long customer(String org,Map<String,Object> in) {
        String external=required(in.get("customerId"),"CRM 客户"),name=required(in.get("customerName"),"客户名称");
        var links=store.jdbc.queryForList("select customer_id from plm_crm_sample_customer where org=? and external_id=?",Long.class,org,external);
        long id;
        if(!links.isEmpty()) id=links.get(0);
        else {
            String type=required(in.get("customerType"),"客户类型");
            require(Set.of("company","person").contains(type),"请选择企业或个人客户");
            var candidates=store.jdbc.queryForList("select customer_id from plm_customer where lower(trim(customer_name))=lower(?) and deleted_flag=0 for update",Long.class,name);
            if(!candidates.isEmpty()){
                id=number(in.get("plmCustomerId"));
                if(id==0&&candidates.size()==1)id=candidates.get(0);
                require(candidates.contains(id),"PLM 存在重名客户，请核对并确认客户编号");
                require(Boolean.TRUE.equals(store.jdbc.queryForObject("select customer_type in (?,'unknown') from plm_customer where customer_id=?",Boolean.class,type,id)),"客户类型不一致，请核对");
            } else {
                String actor=store.access.actor().username();
                id=store.jdbc.queryForObject("insert into plm_customer(customer_code,customer_name,customer_type,status,version,created_by,updated_by) values(?,?,?,'active',0,?,?) returning customer_id",
                    Long.class,"C-"+UUID.randomUUID().toString().substring(0,12),name,type,actor,actor);
            }
        }
        require(Boolean.TRUE.equals(store.jdbc.queryForObject("select status='active' and deleted_flag=0 from plm_customer where customer_id=? for share",Boolean.class,id)),"关联客户已停用，不能新增借出");
        store.jdbc.update("insert into plm_crm_sample_customer(org,external_id,customer_id,display_name) values(?,?,?,?) on conflict(org,external_id) do update set display_name=excluded.display_name",org,external,id,name);
        return id;
    }
}
