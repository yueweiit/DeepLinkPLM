create table plm_erp_catalog_group_binding (
    target_key varchar(64) not null,
    source_key text not null,
    erp_name text not null,
    updated_at timestamptz not null default now(),
    primary key (target_key, source_key)
);

create index ix_plm_erp_catalog_group_name
    on plm_erp_catalog_group_binding(target_key, erp_name);

create table plm_erp_catalog_item_binding (
    target_key varchar(64) not null,
    item_code text not null,
    erp_code text not null,
    erp_name text not null,
    verified boolean not null,
    updated_at timestamptz not null default now(),
    primary key (target_key, item_code)
);

create table plm_erp_catalog_job (
    job_id bigserial primary key,
    preview_id uuid not null,
    target_key varchar(64) not null,
    actor_id bigint not null,
    actor_name text not null,
    object_key text not null,
    source_code text not null,
    source_label text not null,
    action varchar(24) not null check (action in ('LINK_GROUP','CREATE_GROUP','UPDATE_GROUP','LINK_ITEM','CREATE_ITEM')),
    payload jsonb not null,
    state varchar(16) not null default 'preview' check (state in ('preview','queued','running','succeeded','review','failed')),
    receipt jsonb,
    attempts integer not null default 0,
    lease_until timestamptz,
    created_at timestamptz not null default now(),
    updated_at timestamptz not null default now(),
    unique (preview_id, object_key)
);

create index ix_plm_erp_catalog_pending
    on plm_erp_catalog_job(target_key, job_id) where state in ('queued','running');

create index ix_plm_erp_catalog_history
    on plm_erp_catalog_job(job_id desc) where state <> 'preview';

create index ix_plm_erp_catalog_preview_cleanup
    on plm_erp_catalog_job(created_at) where state='preview';
