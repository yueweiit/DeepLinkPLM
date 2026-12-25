-- Versioned PLM-owned catalog templates for partner products.
-- Existing CRM-owned catalog configuration is intentionally untouched.
ALTER TABLE plm_code_item ADD COLUMN IF NOT EXISTS code_name_en varchar(128);
ALTER TABLE plm_code_item ADD COLUMN IF NOT EXISTS code_name_es varchar(128);

CREATE TABLE plm_partner_catalog_template (
    template_id varchar(64) NOT NULL,
    supplier_code varchar(64) NOT NULL,
    revision integer NOT NULL CHECK (revision > 0),
    name_zh varchar(255) NOT NULL,
    name_en varchar(255) NOT NULL DEFAULT '',
    name_es varchar(255) NOT NULL DEFAULT '',
    definition jsonb NOT NULL DEFAULT '{}'::jsonb,
    coding_rule jsonb NOT NULL DEFAULT '{}'::jsonb,
    sales jsonb NOT NULL DEFAULT '{}'::jsonb,
    active boolean NOT NULL DEFAULT true,
    created_by bigint,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_by bigint,
    updated_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (template_id, revision),
    CONSTRAINT fk_partner_catalog_template_supplier
        FOREIGN KEY (supplier_code) REFERENCES plm_supplier_profile(supplier_code)
);
CREATE UNIQUE INDEX uk_partner_catalog_template_active
    ON plm_partner_catalog_template(supplier_code)
    WHERE active;
CREATE INDEX ix_partner_catalog_template_supplier
    ON plm_partner_catalog_template(supplier_code, revision DESC);

ALTER TABLE plm_partner_spec ADD COLUMN IF NOT EXISTS crm_item_code varchar(255);
ALTER TABLE plm_partner_spec ADD COLUMN IF NOT EXISTS crm_item_code_revision integer;
ALTER TABLE plm_partner_spec ADD COLUMN IF NOT EXISTS crm_item_code_hash varchar(64);

ALTER TABLE plm_crm_listing_task ADD COLUMN IF NOT EXISTS remote_status varchar(24) NOT NULL DEFAULT 'PENDING';
ALTER TABLE plm_crm_listing_task ADD COLUMN IF NOT EXISTS remote_receipt jsonb;
ALTER TABLE plm_crm_listing_task DROP CONSTRAINT IF EXISTS ck_crm_listing_remote_status;
ALTER TABLE plm_crm_listing_task ADD CONSTRAINT ck_crm_listing_remote_status
    CHECK (remote_status IN ('PENDING','REMOTE_ACCEPTED','RECEIPT_PENDING','SYNCED','CRM_REJECTED'));

-- One inspection can explicitly cover several real catalog samples. Each scope keeps its own evidence.
CREATE TABLE plm_partner_inspection_scope (
    scope_id bigserial PRIMARY KEY,
    inspection_id bigint NOT NULL REFERENCES plm_partner_record(record_id),
    sample_record_id bigint NOT NULL REFERENCES plm_partner_record(record_id),
    sample_version bigint NOT NULL,
    catalog_style_id bigint NOT NULL,
    phone_model_id bigint NOT NULL,
    color_id bigint NOT NULL,
    catalog_spec_key varchar(255) NOT NULL,
    quality_basis varchar(64) NOT NULL,
    received_qty numeric(18,4) NOT NULL CHECK (received_qty > 0),
    created_by bigint,
    created_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (inspection_id, sample_record_id)
);
CREATE INDEX ix_partner_inspection_scope_sample ON plm_partner_inspection_scope(sample_record_id);
