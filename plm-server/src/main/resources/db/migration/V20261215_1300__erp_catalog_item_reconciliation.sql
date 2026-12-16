alter table plm_erp_catalog_job
    drop constraint if exists plm_erp_catalog_job_action_check;

alter table plm_erp_catalog_job
    add constraint plm_erp_catalog_job_action_check
    check (action in ('LINK_GROUP','CREATE_GROUP','UPDATE_GROUP','LINK_ITEM','CREATE_ITEM','UPDATE_ITEM'));
