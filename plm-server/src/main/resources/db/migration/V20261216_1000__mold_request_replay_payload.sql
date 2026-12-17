alter table plm_mold_code_reservation
    add column if not exists request_payload jsonb;

alter table plm_dingtalk_mold_resolution
    add column if not exists request_payload jsonb;
