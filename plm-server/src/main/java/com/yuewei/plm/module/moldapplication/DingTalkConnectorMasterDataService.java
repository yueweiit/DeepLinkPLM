package com.yuewei.plm.module.moldapplication;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** Read-only PLM code identity snapshot for the legacy DingTalk SKU connector. */
@Service
@RequiredArgsConstructor
public class DingTalkConnectorMasterDataService {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public Map<String, Object> snapshot() {
        List<Map<String, Object>> phones = jdbc.queryForList("""
            select m.id as "phoneModelId",m.model_name as "modelName",array_to_json(m.aliases)::text as "aliasesJson",
                   b.id as "brandId",b.name as "brandName",array_to_json(b.aliases)::text as "brandAliasesJson",
                   m.network_type as "networkType",c.code_value as "phoneModelCode",
                   m.status as "memberStatus",b.status as "brandStatus",c.status as "codeStatus",
                   greatest(m.updated_at,b.updated_at,c.updated_at) as "updatedAt"
              from plm_phone_model_member m
              join plm_phone_brand b on b.id=m.brand_id
              join plm_code_item c on c.code_item_id=m.code_item_id and c.code_type='phone_model'
             where m.deleted_flag=0 and b.deleted_flag=0 and c.deleted_flag=0
             order by m.id
            """);
        List<Map<String, Object>> products = jdbc.queryForList("""
            select p.product_id as "productLineId",p.product_name as "productName",
                   p.product_code as "productCode",p.product_specific_code as "productSpecificCode",
                   array_to_json(p.application_aliases)::text as "aliasesJson",p.status as status,
                   (p.status='archived') as archived,p.master_data_status as "masterDataStatus",p.lock_status as "lockStatus",
                   p.sales_status as "salesStatus",p.updated_at as "updatedAt"
              from plm_product p
             where p.product_type='product_line' and p.deleted_flag=0
             order by p.product_id
            """);
        phones.forEach(row -> {
            row.put("aliases", parseAliases(row.remove("aliasesJson")));
            row.put("brandAliases", parseAliases(row.remove("brandAliasesJson")));
        });
        products.forEach(row -> row.put("aliases", parseAliases(row.remove("aliasesJson"))));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("revision", jdbc.queryForObject("""
            select coalesce(to_char(greatest(
                coalesce((select max(updated_at) from plm_product where product_type='product_line'),'epoch'::timestamptz),
                coalesce((select max(m.updated_at) from plm_phone_model_member m),'epoch'::timestamptz),
                coalesce((select max(b.updated_at) from plm_phone_brand b),'epoch'::timestamptz),
                coalesce((select max(c.updated_at) from plm_code_item c where c.code_type='phone_model'),'epoch'::timestamptz)
            ),'YYYYMMDDHH24MISS.USOF'), 'empty')
            """, String.class));
        result.put("phoneModels", phones);
        result.put("productLines", products);
        return result;
    }

    private List<String> parseAliases(Object value) {
        if (value == null) return List.of();
        try { return json.readValue(value.toString(), new TypeReference<>() {}); }
        catch (Exception failure) { throw new IllegalStateException("PLM 主数据别名格式无效", failure); }
    }
}
