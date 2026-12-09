-- The family link is shared across MES captures. A PLM draft also keeps the exact MES
-- baseline it copied, so approving a draft from an older capture cannot hide a newer one.
set local lock_timeout = '5s';
alter table plm_product_bom add column source_baseline_bom_id bigint;
