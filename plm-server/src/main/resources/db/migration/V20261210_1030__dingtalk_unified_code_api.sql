create table if not exists plm_dingtalk_phone_request (
    request_id varchar(128) primary key,
    request_hash varchar(64) not null,
    response jsonb not null,
    created_at timestamptz not null default now()
);

create table if not exists plm_dingtalk_sync_log (
    sync_log_id bigserial primary key,
    request_id varchar(128) not null unique,
    approval_instance_id varchar(128),
    system varchar(16) not null check(system in ('erp','crm')),
    entity_type varchar(64) not null,
    entity_code varchar(128) not null,
    action varchar(64) not null,
    status varchar(32) not null,
    request_payload jsonb not null default '{}'::jsonb,
    response_payload jsonb not null default '{}'::jsonb,
    failure_reason text,
    created_at timestamptz not null default now(),
    updated_at timestamptz not null default now()
);

create index if not exists ix_plm_dingtalk_sync_log_entity
    on plm_dingtalk_sync_log(system,entity_code,created_at desc);

create index if not exists ix_plm_phone_member_model_lower
    on plm_phone_model_member(lower(btrim(model_name))) where deleted_flag=0;

create index if not exists ix_plm_phone_code_name_lower
    on plm_code_item(lower(btrim(code_name))) where code_type='phone_model' and deleted_flag=0;

create index if not exists ix_plm_product_specific_code
    on plm_product(product_specific_code) where product_type='product_line' and deleted_flag=0;

create index if not exists ix_plm_product_mold_code_line
    on plm_product_mold_code(product_id, mold_code) where deleted_flag=0;
