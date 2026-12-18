-- One physical ledger in PLM. A sales lot is never a local SP allocation candidate.
CREATE TABLE plm_crm_sample_department (
 org text NOT NULL, department text NOT NULL, name text NOT NULL, parent_id text,
 active boolean NOT NULL, PRIMARY KEY (org,department)
);
CREATE TABLE plm_crm_sample_customer (
 org text NOT NULL, external_id text NOT NULL, customer_id bigint NOT NULL REFERENCES plm_customer(customer_id),
 display_name text NOT NULL, PRIMARY KEY (org,external_id)
);
CREATE TABLE plm_crm_sample_mapping (
 org text NOT NULL, sku text NOT NULL, product_id bigint NOT NULL REFERENCES plm_product(product_id),
 identity_id bigint NOT NULL REFERENCES plm_sample_identity(identity_id), PRIMARY KEY (org,sku)
);
CREATE TABLE plm_crm_sample_transfer (
 id bigserial PRIMARY KEY, org text NOT NULL, department text NOT NULL, identity_id bigint NOT NULL REFERENCES plm_sample_identity(identity_id),
 batch_id bigint NOT NULL REFERENCES plm_partner_record(record_id), site text NOT NULL CHECK(site IN ('CN','MX')),
 qty bigint NOT NULL CHECK(qty>0), remaining bigint NOT NULL CHECK(remaining BETWEEN 0 AND qty),
 details jsonb NOT NULL, FOREIGN KEY(org,department) REFERENCES plm_crm_sample_department(org,department)
);
CREATE TABLE plm_crm_sample_lot (
 id bigserial PRIMARY KEY, org text NOT NULL, department text NOT NULL, identity_id bigint NOT NULL REFERENCES plm_sample_identity(identity_id),
 site text NOT NULL CHECK(site IN ('CN','MX')), bin text NOT NULL, custodian text NOT NULL,
 line_id text, transfer_id bigint REFERENCES plm_crm_sample_transfer(id), details jsonb NOT NULL,
 received bigint NOT NULL, available bigint NOT NULL CHECK(available>=0), damaged bigint NOT NULL CHECK(damaged>=0),
 borrowed bigint NOT NULL DEFAULT 0 CHECK(borrowed>=0), lost bigint NOT NULL DEFAULT 0 CHECK(lost>=0),
 CHECK(received=available+damaged+borrowed+lost), CHECK((line_id IS NULL)<>(transfer_id IS NULL)),
 FOREIGN KEY(org,department) REFERENCES plm_crm_sample_department(org,department)
);
CREATE INDEX ix_crm_sample_lot_identity ON plm_crm_sample_lot(identity_id);
CREATE INDEX ix_crm_sample_lot_line ON plm_crm_sample_lot(org,line_id);
CREATE TABLE plm_crm_sample_loan (
 id bigserial PRIMARY KEY, lot_id bigint NOT NULL REFERENCES plm_crm_sample_lot(id),
 borrower_dept text NOT NULL, customer_id bigint REFERENCES plm_customer(customer_id), external_customer text,
 qty bigint NOT NULL CHECK(qty>0), outstanding bigint NOT NULL CHECK(outstanding BETWEEN 0 AND qty),
 damaged bigint NOT NULL DEFAULT 0, lost bigint NOT NULL DEFAULT 0, due date NOT NULL, details jsonb NOT NULL
);
CREATE INDEX ix_crm_sample_loan_lot ON plm_crm_sample_loan(lot_id);
CREATE TABLE plm_crm_sample_operation (
 seq bigserial PRIMARY KEY, org text NOT NULL, request_id text NOT NULL, action text NOT NULL,
 digest text NOT NULL, body jsonb NOT NULL, result jsonb NOT NULL, created_at timestamptz NOT NULL DEFAULT now(),
 UNIQUE(org,request_id)
);
CREATE INDEX ix_crm_sample_operation_cursor ON plm_crm_sample_operation(org,seq);
