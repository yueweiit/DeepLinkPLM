-- A shared CRM catalogue entry may refer to several distinct ordinary SKUs.
-- Keep all existing associations and their sample identities.
ALTER TABLE plm_crm_sample_mapping
    DROP CONSTRAINT plm_crm_sample_mapping_pkey,
    ADD PRIMARY KEY (org, sku, product_id);
CREATE INDEX ix_crm_sample_mapping_identity ON plm_crm_sample_mapping (org, identity_id);
