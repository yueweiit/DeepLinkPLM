-- Supplier-specific PLM color codes are independent from the PLM standard color master.
ALTER TABLE plm_supplier_color
    ADD COLUMN private_color_code varchar(2);
ALTER TABLE plm_supplier_color
    ADD CONSTRAINT ck_supplier_color_private_code_format
    CHECK (private_color_code IS NULL OR private_color_code ~ '^(0[1-9]|[1-9][0-9])$');

CREATE UNIQUE INDEX uk_supplier_color_private_code
    ON plm_supplier_color(supplier_code, private_color_code)
    WHERE private_color_code IS NOT NULL;

CREATE TABLE plm_supplier_color_encoding_config (
    supplier_code varchar(64) PRIMARY KEY REFERENCES plm_supplier_profile(supplier_code),
    source_mode varchar(24) NOT NULL DEFAULT 'PLM_STANDARD',
    next_private_code smallint NOT NULL DEFAULT 1,
    version bigint NOT NULL DEFAULT 1,
    updated_at timestamp NOT NULL DEFAULT now(),
    updated_by varchar(128) NOT NULL DEFAULT '',
    CONSTRAINT ck_supplier_color_encoding_source
        CHECK (source_mode IN ('PLM_STANDARD', 'SUPPLIER_PRIVATE')),
    CONSTRAINT ck_supplier_color_encoding_next_code
        CHECK (next_private_code BETWEEN 1 AND 100)
);

INSERT INTO plm_supplier_color_encoding_config(supplier_code, source_mode, next_private_code, version)
SELECT supplier_code, 'PLM_STANDARD', 1, 1
FROM plm_supplier_profile
WHERE deleted_flag = 0
ON CONFLICT (supplier_code) DO NOTHING;
