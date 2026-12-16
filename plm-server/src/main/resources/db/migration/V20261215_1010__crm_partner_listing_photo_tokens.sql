ALTER TABLE plm_crm_listing_task
    ADD COLUMN photo_token uuid NOT NULL DEFAULT gen_random_uuid();
