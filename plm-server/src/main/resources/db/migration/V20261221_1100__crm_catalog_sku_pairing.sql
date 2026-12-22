alter table plm_crm_catalog_job drop constraint plm_crm_catalog_job_action_check;
alter table plm_crm_catalog_job add constraint plm_crm_catalog_job_action_check
    check (action in ('UPDATE','PUBLISH','UNPUBLISH','MODEL','MOLD_STATUS','SKU_PAIRING'));

alter table plm_crm_catalog_sku add column paired_item_code text;
