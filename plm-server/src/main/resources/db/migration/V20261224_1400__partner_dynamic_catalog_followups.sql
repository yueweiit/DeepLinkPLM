-- Follow-up constraints and audit history for PLM-owned partner catalog data.
-- Keep the original migration immutable so already deployed environments can upgrade safely.
ALTER TABLE plm_partner_spec ALTER COLUMN code TYPE varchar(255);

CREATE TABLE IF NOT EXISTS plm_supplier_color_mapping_history (
    history_id bigserial PRIMARY KEY,
    color_id bigint NOT NULL REFERENCES plm_supplier_color(color_id),
    supplier_code varchar(64) NOT NULL REFERENCES plm_supplier_profile(supplier_code),
    previous_standard_color_id bigint REFERENCES plm_code_item(code_item_id),
    standard_color_id bigint REFERENCES plm_code_item(code_item_id),
    mapping_state varchar(24) NOT NULL,
    candidates jsonb NOT NULL DEFAULT '[]'::jsonb,
    reason text NOT NULL DEFAULT '',
    created_by varchar(128) NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT ck_supplier_color_mapping_history_state
        CHECK (mapping_state IN ('auto','confirmed','ambiguous','unmapped'))
);
CREATE INDEX IF NOT EXISTS ix_supplier_color_mapping_history_color
    ON plm_supplier_color_mapping_history(color_id, history_id DESC);
