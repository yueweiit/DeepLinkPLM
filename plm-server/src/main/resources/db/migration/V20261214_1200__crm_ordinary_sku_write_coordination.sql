CREATE TABLE plm_crm_ordinary_sku_write (
    target_organization text NOT NULL,
    item_code varchar(13) NOT NULL,
    lease_token uuid NOT NULL,
    connector boolean NOT NULL,
    state varchar(12) NOT NULL CHECK (state IN ('reserved', 'writing', 'uncertain')),
    lease_until timestamptz NOT NULL,
    PRIMARY KEY (target_organization, item_code)
);

CREATE INDEX plm_crm_ordinary_sku_write_token_idx ON plm_crm_ordinary_sku_write (lease_token);
