create table if not exists plm_external_sync_identity (
    identity_key varchar(1024) primary key,
    system varchar(16) not null check (system in ('erp','crm')),
    target text not null,
    entity_type varchar(64) not null,
    entity_code varchar(128) not null,
    identity_key_hash varchar(64) not null,
    state varchar(16) not null check (state in ('in_progress','completed','failed','review')),
    lease_token uuid,
    lease_until timestamptz,
    request_id varchar(160) not null,
    approval_instance_id varchar(160),
    source varchar(32) not null default 'connector',
    external_id varchar(255),
    identity_payload jsonb not null default '{}'::jsonb,
    request_payload jsonb not null default '{}'::jsonb,
    response_payload jsonb not null default '{}'::jsonb,
    failure_reason text not null default '',
    created_at timestamptz not null default now(),
    updated_at timestamptz not null default now()
);

create index if not exists ix_plm_external_sync_identity_state
    on plm_external_sync_identity(system,state,lease_until,updated_at);
