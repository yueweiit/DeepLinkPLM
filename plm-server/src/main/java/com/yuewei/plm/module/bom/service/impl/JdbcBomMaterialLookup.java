package com.yuewei.plm.module.bom.service.impl;

import com.yuewei.plm.module.bom.service.BomMaterialLookup;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class JdbcBomMaterialLookup implements BomMaterialLookup {
    public static final String EFFECTIVE_UNIT="coalesce(nullif(btrim(stock_uom),''),nullif(btrim(purchase_uom),''),nullif(btrim(sales_uom),''))";
    private final JdbcTemplate jdbcTemplate;

    @Override
    public Optional<Material> findByCode(String inventoryCode) {
        try {
            Material material = jdbcTemplate.queryForObject(
                "select inventory_id, inventory_code, inventory_name, specification, "
                    + EFFECTIVE_UNIT + " as unit, supplier_name, unit_cost, currency_code "
                    + "from plm_inventory where inventory_code = ? and deleted_flag = 0 and lifecycle_status='active'",
                (result, rowNum) -> new Material(
                    result.getLong("inventory_id"),
                    result.getString("inventory_code"),
                    result.getString("inventory_name"),
                    result.getString("specification"),
                    result.getString("unit"),
                    result.getString("supplier_name"),
                    result.getBigDecimal("unit_cost"),
                    result.getString("currency_code")
                ),
                inventoryCode
            );
            return Optional.ofNullable(material);
        } catch (EmptyResultDataAccessException exception) {
            return Optional.empty();
        }
    }
}
