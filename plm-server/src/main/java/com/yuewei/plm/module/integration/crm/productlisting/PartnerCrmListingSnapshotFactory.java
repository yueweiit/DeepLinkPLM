package com.yuewei.plm.module.integration.crm.productlisting;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuewei.plm.common.exception.BusinessException;
import com.yuewei.plm.module.partner.PartnerListingService;
import com.yuewei.plm.module.partner.PartnerStore;
import com.yuewei.plm.module.pilot.PilotAccessService;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import static com.yuewei.plm.module.partner.PartnerValues.*;

@Component
@RequiredArgsConstructor
public class PartnerCrmListingSnapshotFactory {
    private final PartnerStore store;
    private final PartnerListingService listings;
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final PilotAccessService access;
    private final PartnerCatalogTemplateService templates;

    public Map<String,Object> options(long listingId,boolean lock) {
        var listing=store.load(listingId,"listing",lock);
        var product=store.load(number(listing.get("productId")),"product",lock);
        var basis=map(listing.get("basis"));
        var reasons=new ArrayList<String>();
        String supplierCode=text(listing.get("supplierCode"));
        var suppliers=jdbc.queryForList("select supplier_name,short_code,status,deleted_flag,needs_review from plm_supplier_profile where supplier_code=?"+(lock?" for share":""),supplierCode);
        var supplier=suppliers.size()==1?suppliers.get(0):Map.<String,Object>of();
        String supplierName=text(supplier.get("supplier_name"));
        String supplierShortCode=text(supplier.get("short_code")).strip().toUpperCase(Locale.ROOT);
        var colorEncodingRows=jdbc.queryForList("select source_mode as \"sourceMode\" from plm_supplier_color_encoding_config where supplier_code=?"+(lock?" for share":""),supplierCode);
        String colorCodeSource=colorEncodingRows.size()==1?text(colorEncodingRows.get(0).get("sourceMode")):"PLM_STANDARD";
        if(suppliers.size()!=1||number(supplier.get("deleted_flag"))!=0||!"active".equals(text(supplier.get("status")))||Boolean.TRUE.equals(supplier.get("needs_review"))) reasons.add("供应商资料未启用或待核对");
        if(!supplierShortCode.matches("[A-Z0-9_-]{1,32}")) reasons.add("请在供应商档案维护有效的供应商简码");
        else if(number(jdbc.queryForObject("select count(*) from plm_supplier_profile where upper(trim(short_code))=? and deleted_flag=0",Integer.class,supplierShortCode))!=1) reasons.add("供应商简码为空或重复，请先核对供应商档案");
        long catalogStyleId=number(listing.get("catalogStyleId"));
        var styleRows=jdbc.queryForList("select supplier_code,supplier_style_number from plm_partner_catalog_style where style_id=?"+(lock?" for share":""),catalogStyleId);
        var style=styleRows.size()==1?styleRows.get(0):Map.<String,Object>of();
        int supplierStyleNumber=styleRows.size()==1&&text(style.get("supplier_code")).equals(supplierCode)?(int)number(style.get("supplier_style_number")):0;
        if(supplierStyleNumber<1||supplierStyleNumber>999) reasons.add("合作款式缺少有效的供应商内三位顺序号");
        if(!Set.of("not_connected","listed").contains(text(listing.get("status")))) reasons.add("本记录不在待上架范围");
        if("inactive".equals(text(product.get("status")))) reasons.add("经营档案已停用");
        if(!CrmListingDigest.of(json,basis).equals(text(listing.get("basisHash")))) reasons.add("上架依据摘要不一致，请重新确认");
        if(text(basis.get("name")).isEmpty()) reasons.add("缺少中文商品名称");
        if(text(basis.get("introduction")).isEmpty()) reasons.add("缺少中文商品描述");
        if(text(basis.get("nameEn")).isEmpty()) reasons.add("缺少英文商品名称");
        if(text(basis.get("nameEs")).isEmpty()) reasons.add("缺少西语商品名称");
        if(text(basis.get("descriptionEn")).isEmpty()) reasons.add("缺少英文商品描述");
        if(text(basis.get("descriptionEs")).isEmpty()) reasons.add("缺少西语商品描述");
        String templateId=text(listing.get("plmTemplateId"));
        if(templateId.isEmpty()) templateId=text(basis.get("plmTemplateId"));
        int templateRevision=(int)number(listing.getOrDefault("plmTemplateRevision",basis.getOrDefault("plmTemplateRevision",0)));
        var dynamicTemplate=templates.findActive(supplierCode,templateId,templateRevision);
        // Every partner listing uses the active PLM-owned template. Product development has a separate client.
        boolean dynamicRequested=true;
        if(dynamicRequested && dynamicTemplate.isEmpty()) reasons.add("未找到已启用的 PLM 合作规格模板");
        var photos=new ArrayList<Map<String,Object>>();
        for(var ref:maps(basis.get("photos"))) {
            long id=number(ref.get("id")); access.requireFile(id);
            var files=jdbc.queryForList("select attachment_id as id,version_no as version,checksum from plm_attachment where attachment_id=? and deleted_flag=0 and content_type like 'image/%'"+(lock?" for share":""),id);
            if(files.size()!=1||!text(files.get(0).get("version")).equals(text(ref.get("version")))) reasons.add("商品图片已变化或不可用");
            else photos.add(files.get(0));
        }
        if(photos.isEmpty()) reasons.add("缺少有效商品图片");
        var candidates=new ArrayList<Map<String,Object>>();
        var links=maps(listing.containsKey("pairs")?listing.get("pairs"):basis.get("specs"));
        var seenSpecs=new HashSet<Long>();var seenSkus=new HashSet<Long>();
        for(var link:links) {
            long specId=number(link.get("specId"));
            var spec=maps(product.get("specs")).stream().filter(s->number(s.get("id"))==specId).findFirst().orElse(Map.of());
            var option=new LinkedHashMap<String,Object>();
            option.put("specId",specId); option.put("specName",text(spec.getOrDefault("name",link.get("specName"))));
            option.put("supplierCode",supplierCode);option.put("supplierName",supplierName);
            option.put("supplierShortCode",supplierShortCode);
            option.put("supplierStyleNumber",supplierStyleNumber>0?String.format(Locale.ROOT,"%03d",supplierStyleNumber):"");
            option.put("crmItemCode",text(spec.get("code")));
            option.put("evidence",link);
            long skuId=number(spec.get("internalSkuId")); option.put("internalSkuId",skuId);
            String reason="";
            try {
                require(specId>0&&specsExist(specId,number(product.get("id")),skuId),"经营规格已删除或关联已变化");
                require(seenSpecs.add(specId),"同一合作规格在本次上架范围重复");
                long selectedPhone=number(link.get("phoneModelId"));
                long phone=selectedPhone>0?selectedPhone:phoneIds(spec.get("phoneModelIds")).stream().findFirst().orElse(0L);
                var specPhones=phoneIds(spec.get("phoneModelIds"));
                require(phone>0&&specPhones.contains(phone),"合作规格未关联本次选择的手机型号");
                var phones=jdbc.queryForList("""
                        select m.model_name as name,
                               coalesce(nullif(c.code_name_zh,''),m.model_name) as "modelNameZh",
                               coalesce(nullif(c.code_name_en,''),m.model_name) as "modelNameEn",
                               coalesce(nullif(c.code_name_es,''),m.model_name) as "modelNameEs",
                               b.name as brandName,
                               coalesce(nullif(b.source_snapshot->>'nameZh',''),b.name) as "brandNameZh",
                               coalesce(nullif(b.source_snapshot->>'nameEn',''),b.name) as "brandNameEn",
                               coalesce(nullif(b.source_snapshot->>'nameEs',''),b.name) as "brandNameEs",
                               c.code_value as code
                          from plm_phone_model_member m
                          join plm_phone_brand b on b.id=m.brand_id
                          join plm_code_item c on c.code_item_id=m.code_item_id
                         where m.id=? and m.status='enabled' and b.status='enabled' and c.deleted_flag=0
                        """,phone);
                require(phones.size()==1&&text(phones.get(0).get("code")).matches("[0-9]{4}"),"手机型号编码缺失或型号已停用");
                option.put("phoneModelId",phone);option.put("phoneModelName",phones.get(0).get("name"));
                option.put("phoneModelNameZh",text(phones.get(0).get("modelNameZh")));
                option.put("phoneModelNameEn",text(phones.get(0).get("modelNameEn")));
                option.put("phoneModelNameEs",text(phones.get(0).get("modelNameEs")));
                option.put("phoneModelCode",phones.get(0).get("code"));
                long linkedColorId=number(link.get("colorId"));
                long colorId=linkedColorId>0?linkedColorId:number(spec.get("colorId"));
                var colors=jdbc.queryForList("select sc.name,sc.data->>'nameEn' as \"supplierNameEn\",sc.data->>'nameEs' as \"supplierNameEs\",sc.data->>'standardColorId' as \"standardColorId\",sc.private_color_code as \"privateColorCode\",ci.code_value as \"standardColorCode\",coalesce(nullif(ci.code_name_zh,''),nullif(sc.name,''),ci.code_name) as \"standardNameZh\",coalesce(nullif(ci.code_name_en,''),nullif(sc.data->>'nameEn','')) as \"standardNameEn\",coalesce(nullif(ci.code_name_es,''),nullif(sc.data->>'nameEs',''),nullif(ci.code_name,'')) as \"standardNameEs\" from plm_supplier_color sc left join plm_code_item ci on ci.code_item_id=case when sc.data->>'standardColorId' ~ '^[0-9]+$' then (sc.data->>'standardColorId')::bigint end and ci.code_type='color' and ci.status='enabled' and ci.deleted_flag=0 where sc.color_id=? and sc.supplier_code=? and sc.status='active'"+(lock?" for share of sc":""),colorId,supplierCode);
                require(colorId>0&&colors.size()==1,"合作规格未关联有效的供应商颜色");
                String standardColorCode=text(colors.get(0).get("standardColorCode"));
                String privateColorCode=text(colors.get(0).get("privateColorCode"));
                String colorCode="SUPPLIER_PRIVATE".equals(colorCodeSource)?privateColorCode:standardColorCode;
                require(colorCode.matches("[0-9]{2}"),"SUPPLIER_PRIVATE".equals(colorCodeSource)?"供应商颜色缺少有效的 PLM 私有两位颜色码":"供应商颜色尚未明确关联有效的 PLM 标准两位颜色码");
                String color=text(spec.get("colorName"));
                if(color.isEmpty())color=text(link.get("colorName"));
                if(color.isEmpty())color=text(colors.get(0).get("name"));
                String colorNameZh="SUPPLIER_PRIVATE".equals(colorCodeSource)?text(colors.get(0).get("name")):text(colors.get(0).get("standardNameZh"));
                String colorNameEn="SUPPLIER_PRIVATE".equals(colorCodeSource)?text(colors.get(0).get("supplierNameEn")):text(colors.get(0).get("standardNameEn"));
                String colorNameEs="SUPPLIER_PRIVATE".equals(colorCodeSource)?text(colors.get(0).get("supplierNameEs")):text(colors.get(0).get("standardNameEs"));
                if(colorNameZh.isEmpty())colorNameZh=text(colors.get(0).get("name"));
                if(colorNameEn.isEmpty())colorNameEn=text(colors.get(0).get("supplierNameEn"));
                if(colorNameEs.isEmpty())colorNameEs=text(colors.get(0).get("supplierNameEs"));
                option.put("supplierColorId",colorId);option.put("colorCodeSource",colorCodeSource);option.put("standardColorId",number(colors.get(0).get("standardColorId")));
                option.put("standardColorCode",standardColorCode);option.put("privateColorCode",privateColorCode);
                option.put("color",color);option.put("colorCode",colorCode);option.put("colorNameZh",colorNameZh);
                option.put("colorNameEn",colorNameEn);option.put("colorNameEs",colorNameEs);
                option.put("skuName",text(spec.getOrDefault("name",link.get("specName"))));
                if(skuId>0) {
                    access.requireProduct(skuId);
                    var rows=jdbc.queryForList("select product_id as \"internalSkuId\",product_code as \"skuCode\",product_name as \"skuName\",phone_model_member_id as \"phoneModelId\",phone_model_code as \"phoneModelCode\",color,color_code as \"colorCode\",master_data_version as \"masterDataVersion\" from plm_product where product_id=? and product_type='sku' and deleted_flag=0 and master_data_status='active'"+(lock?" for share":""),skuId);
                    require(rows.size()==1,"关联的正式 SKU 不存在、已删除或停用");
                    var formal=rows.get(0);
                    require(number(formal.get("phoneModelId"))==phone&&text(formal.get("phoneModelCode")).equals(text(phones.get(0).get("code")))&&(standardColorCode.isEmpty()||text(formal.get("colorCode")).equals(standardColorCode)),"关联的正式 SKU 与合作规格机型或颜色不一致");
                    var ancestors=jdbc.queryForList("with recursive parents as (select product_id,parent_product_id,deleted_flag,master_data_status,array[product_id] as path from plm_product where product_id=? union all select p.product_id,p.parent_product_id,p.deleted_flag,p.master_data_status,a.path||p.product_id from plm_product p join parents a on p.product_id=a.parent_product_id where not p.product_id=any(a.path)) select product_id from parents where deleted_flag<>0 or master_data_status<>'active'",skuId);
                    require(ancestors.isEmpty(),"关联的正式 SKU 所属产品已删除或停用");
                    option.putAll(formal);
                    option.put("phoneModelId",phone);option.put("phoneModelName",phones.get(0).get("name"));
                    option.put("phoneModelNameZh",text(phones.get(0).get("modelNameZh")));
                    option.put("phoneModelNameEn",text(phones.get(0).get("modelNameEn")));
                    option.put("phoneModelNameEs",text(phones.get(0).get("modelNameEs")));
                    option.put("phoneModelCode",phones.get(0).get("code"));
                    option.put("color",color);option.put("colorCode",colorCode);option.put("colorNameZh",colorNameZh);
                    option.put("colorNameEn",colorNameEn);option.put("colorNameEs",colorNameEs);
                    require(seenSkus.add(skuId),"同一正式 SKU 被多个经营规格关联，请先核实");
                }
                if(dynamicRequested && !dynamicTemplate.isEmpty()) {
                    option.put("phoneBrandName", text(phones.get(0).get("brandName")));
                    option.put("phoneBrandNameZh", text(phones.get(0).get("brandNameZh")));
                    option.put("phoneBrandNameEn", text(phones.get(0).get("brandNameEn")));
                    option.put("phoneBrandNameEs", text(phones.get(0).get("brandNameEs")));
                    var generatedInput = new LinkedHashMap<String,Object>(spec);
                    generatedInput.putAll(option);
                    generatedInput.putAll(map(spec.get("dynamicSpecValues")));
                    generatedInput.putAll(map(spec.get("dynamicSpecValueLabels")));
                    generatedInput.putAll(map(link.get("dynamicSpecValues")));
                    generatedInput.putAll(map(link.get("dynamicSpecValueLabels")));
                    var generated = PartnerDynamicSkuGenerator.generate(dynamicTemplate, generatedInput);
                    option.put("itemCode", generated.itemCode());
                    option.put("specValues", generated.values());
                    option.put("specValueLabels", generated.labels());
                }
                listings.validateCrmPushEvidence(listing,link,spec);
            } catch(BusinessException e) { reason=e.getCode()==40103?"正式 SKU 或依据未获授权":e.getMessage(); }
            option.put("eligible",reason.isEmpty()); option.put("reason",reason); candidates.add(option);
        }
        var codesByValue=new LinkedHashMap<String,List<Map<String,Object>>>();
        for(var candidate:candidates)if(Boolean.TRUE.equals(candidate.get("eligible"))&&!text(candidate.get("itemCode")).isBlank())
            codesByValue.computeIfAbsent(text(candidate.get("itemCode")).toUpperCase(Locale.ROOT),ignored->new ArrayList<>()).add(candidate);
        for(var duplicate:codesByValue.values())if(duplicate.size()>1)for(var candidate:duplicate){candidate.put("eligible",false);candidate.put("reason","多个合作规格生成了相同 CRM 货号，请先核实规格身份");}
        if(candidates.isEmpty()) reasons.add("没有本次已确认的经营规格");
        var data=new LinkedHashMap<String,Object>();
        data.put("listingId",listingId);data.put("listingVersion",listing.get("version"));data.put("productVersion",product.get("version"));
        var productSummary=new LinkedHashMap<String,Object>();productSummary.put("productId",product.get("id"));productSummary.put("productCode",text(product.get("code")));
        productSummary.put("name",text(basis.get("name")));productSummary.put("catalogStyleCode",text(listing.get("catalogStyleCode")));
        productSummary.put("supplierCode",supplierCode);productSummary.put("supplierName",supplierName);productSummary.put("supplierShortCode",supplierShortCode);
        productSummary.put("supplierStyleNumber",supplierStyleNumber>0?String.format(Locale.ROOT,"%03d",supplierStyleNumber):"");
        productSummary.put("introduction",text(basis.get("introduction")));
        productSummary.put("nameEn",text(basis.get("nameEn")));productSummary.put("nameEs",text(basis.get("nameEs")));
        productSummary.put("descriptionZh",text(basis.getOrDefault("descriptionZh",basis.get("introduction"))));
        productSummary.put("descriptionEn",text(basis.get("descriptionEn")));productSummary.put("descriptionEs",text(basis.get("descriptionEs")));
        productSummary.put("photos",photos);data.put("product",productSummary);
        if(!dynamicTemplate.isEmpty()) {
            data.put("plmTemplate",dynamicTemplate);data.put("catalogMode","PLM_DYNAMIC");
            data.put("templateHash",CrmListingDigest.of(json,dynamicTemplate));
            data.put("plmTemplates", templates.list(supplierCode));
        }
        data.put("skus",candidates);data.put("reasons",reasons);
        var digestData=new LinkedHashMap<String,Object>(data);var stableSkus=new ArrayList<Map<String,Object>>();
        for(var candidate:candidates){var stable=new LinkedHashMap<>(candidate);stable.remove("crmItemCode");stableSkus.add(stable);}
        digestData.put("skus",stableSkus);data.put("snapshotVersion",CrmListingDigest.of(json,digestData));
        var published=map(listing.get("publishedSkus"));var publishedSpecIds=new ArrayList<Long>();
        for(var candidate:candidates)if(published.containsKey(Long.toString(number(candidate.get("specId"))))||number(candidate.get("internalSkuId"))>0&&published.containsKey(Long.toString(number(candidate.get("internalSkuId")))))publishedSpecIds.add(number(candidate.get("specId")));
        data.put("publishedSpecIds",publishedSpecIds);
        return data;
    }

    private boolean specsExist(long specId,long productId,long skuId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("select exists(select 1 from plm_partner_spec where spec_id=? and record_id=? and deleted_flag=0 and coalesce(data->>'internalSkuId','0')=?)",Boolean.class,specId,productId,Long.toString(skuId)));
    }
}
