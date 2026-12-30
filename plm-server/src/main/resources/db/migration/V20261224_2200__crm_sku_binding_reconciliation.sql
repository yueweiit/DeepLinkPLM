ALTER TABLE plm_mold_approval_action_outbox
    DROP CONSTRAINT IF EXISTS plm_mold_approval_action_outbox_status_check;

ALTER TABLE plm_mold_approval_action_outbox
    ADD CONSTRAINT plm_mold_approval_action_outbox_status_check
        CHECK (status IN ('pending','running','completed','retry','pending_review','waiting_dependency','waiting_binding'));

ALTER TABLE plm_mold_approval_action_outbox ADD COLUMN crm_binding_receipt jsonb;

CREATE INDEX ix_plm_mold_approval_action_crm_binding_due
    ON plm_mold_approval_action_outbox(next_attempt_at, action_event_id)
    WHERE status = 'waiting_binding' OR (status = 'pending_review' AND crm_binding_receipt IS NOT NULL);

INSERT INTO plm_mold_approval_action_dependency (dependent_action_event_id, prerequisite_action_event_id)
SELECT marker.action_event_id, sync.action_event_id
  FROM plm_mold_approval_action_outbox marker
  JOIN plm_mold_approval_action_outbox sync
    ON sync.instance_id = marker.instance_id AND sync.step_no = marker.step_no
 WHERE marker.action_code = 'CRM_MARK_MOLDED' AND sync.action_code = 'CRM_SKU_SYNC'
ON CONFLICT DO NOTHING;

CREATE TABLE plm_crm_catalog_external_sku_binding (
    binding_task_id bigserial PRIMARY KEY,
    sync_identity_key varchar(1024) NOT NULL UNIQUE
        REFERENCES plm_external_sync_identity(identity_key) ON DELETE CASCADE,
    product_id bigint NOT NULL,
    item_code varchar(128) NOT NULL,
    crm_sku_id varchar(255),
    crm_base_url text NOT NULL,
    phone_model_code text NOT NULL DEFAULT '',
    local_sku_id bigint REFERENCES plm_product(product_id) ON DELETE SET NULL,
    status varchar(24) NOT NULL DEFAULT 'waiting'
        CHECK (status IN ('waiting','running','bound','pending_review','failed')),
    reason text NOT NULL DEFAULT '',
    attempt_count integer NOT NULL DEFAULT 0,
    next_attempt_at timestamptz NOT NULL DEFAULT now(),
    lease_token uuid,
    lease_until timestamptz,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX ix_plm_crm_external_sku_binding_due
    ON plm_crm_catalog_external_sku_binding(status, next_attempt_at, binding_task_id)
    WHERE status IN ('waiting','failed','running');

CREATE INDEX ix_plm_crm_external_sku_binding_product_code
    ON plm_crm_catalog_external_sku_binding(product_id, item_code);

CREATE VIEW plm_crm_catalog_external_sku_receipt AS
SELECT sync.identity_key AS sync_identity_key,
       CASE WHEN sync.identity_payload->>'productLineId' ~ '^[1-9][0-9]{0,18}$'
                  AND (length(sync.identity_payload->>'productLineId') < 19
                       OR sync.identity_payload->>'productLineId' <= '9223372036854775807')
            THEN (sync.identity_payload->>'productLineId')::bigint END AS product_id,
       sync.entity_code AS item_code,
       sync.external_id AS crm_sku_id,
       sync.target AS crm_base_url,
       coalesce(sync.identity_payload->>'phoneModelCode', '') AS phone_model_code
  FROM plm_external_sync_identity sync
 WHERE sync.system = 'crm'
   AND sync.entity_type = 'sku'
   AND sync.state = 'completed'
   AND sync.source IN ('dingtalk_all','dingtalk','connector')
   AND sync.identity_payload->>'kind' = 'finished';

INSERT INTO plm_crm_catalog_external_sku_binding
    (sync_identity_key, product_id, item_code, crm_sku_id, crm_base_url, phone_model_code)
SELECT sync_identity_key, product_id, item_code, crm_sku_id, crm_base_url, phone_model_code
  FROM plm_crm_catalog_external_sku_receipt
 WHERE product_id IS NOT NULL
ON CONFLICT (sync_identity_key) DO NOTHING;
