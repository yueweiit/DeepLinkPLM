ALTER TABLE plm_partner_catalog_style
    ADD COLUMN supplier_style_number integer;

ALTER TABLE plm_partner_catalog_style
    ADD CONSTRAINT ck_partner_catalog_style_supplier_number
        CHECK (supplier_style_number IS NULL OR supplier_style_number BETWEEN 1 AND 999);

WITH ranked_styles AS (
    SELECT style_id,
           row_number() OVER (PARTITION BY supplier_code ORDER BY style_id) AS style_number
    FROM plm_partner_catalog_style
)
UPDATE plm_partner_catalog_style style
SET supplier_style_number = ranked_styles.style_number
FROM ranked_styles
WHERE ranked_styles.style_id = style.style_id
  AND ranked_styles.style_number <= 999;

CREATE UNIQUE INDEX uk_partner_catalog_style_supplier_number
    ON plm_partner_catalog_style(supplier_code, supplier_style_number)
    WHERE supplier_style_number IS NOT NULL;

CREATE TABLE plm_supplier_style_sequence (
    supplier_code varchar(64) PRIMARY KEY REFERENCES plm_supplier_profile(supplier_code),
    next_number integer NOT NULL CHECK (next_number BETWEEN 1 AND 1000),
    updated_at timestamptz NOT NULL DEFAULT now()
);

INSERT INTO plm_supplier_style_sequence(supplier_code, next_number)
SELECT supplier.supplier_code,
       least(coalesce(max(style.supplier_style_number), 0) + 1, 1000)
FROM plm_supplier_profile supplier
LEFT JOIN plm_partner_catalog_style style ON style.supplier_code = supplier.supplier_code
GROUP BY supplier.supplier_code;
