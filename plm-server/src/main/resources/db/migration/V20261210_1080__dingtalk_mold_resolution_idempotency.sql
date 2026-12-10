create table if not exists plm_dingtalk_mold_resolution (
    request_id varchar(128) primary key,
    request_hash varchar(64) not null,
    response jsonb not null,
    created_at timestamptz not null default now()
);
