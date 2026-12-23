-- Partner listing SKU identity is the selected partner specification.
-- Keep existing formal SKU ids so historical tasks and their CRM identities remain readable.
ALTER TABLE plm_crm_listing_sku ADD COLUMN spec_id bigint REFERENCES plm_partner_spec(spec_id);

UPDATE plm_crm_listing_sku s
SET spec_id = CASE WHEN item->>'specId' ~ '^[1-9][0-9]*$' THEN (item->>'specId')::bigint END
FROM plm_crm_listing_task t,
     LATERAL jsonb_array_elements(coalesce(t.snapshot->'skus', '[]'::jsonb)) AS items(item)
WHERE s.task_id = t.task_id
  AND s.internal_sku_id = CASE WHEN item->>'internalSkuId' ~ '^[1-9][0-9]*$' THEN (item->>'internalSkuId')::bigint END
  AND coalesce(item->>'specId', '') ~ '^[1-9][0-9]*$'
  AND coalesce(item->>'internalSkuId', '') ~ '^[1-9][0-9]*$'
  AND EXISTS (
    SELECT 1 FROM plm_partner_spec p
    WHERE p.spec_id = CASE WHEN item->>'specId' ~ '^[1-9][0-9]*$' THEN (item->>'specId')::bigint END
  )
  AND s.spec_id IS NULL;

ALTER TABLE plm_crm_listing_sku DROP CONSTRAINT plm_crm_listing_sku_pkey;
ALTER TABLE plm_crm_listing_sku ALTER COLUMN internal_sku_id DROP NOT NULL;
ALTER TABLE plm_crm_listing_sku
  ADD CONSTRAINT ck_crm_listing_sku_identity CHECK (spec_id IS NOT NULL OR internal_sku_id IS NOT NULL);

CREATE UNIQUE INDEX uq_crm_listing_sku_task_spec
  ON plm_crm_listing_sku(task_id, spec_id) WHERE spec_id IS NOT NULL;
CREATE UNIQUE INDEX uq_crm_listing_sku_task_legacy
  ON plm_crm_listing_sku(task_id, internal_sku_id) WHERE spec_id IS NULL;
