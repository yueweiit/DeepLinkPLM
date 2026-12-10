-- Keep each verified source export immutable while retaining the latest-row view
-- used by existing approval-history readers.
create table if not exists plm_mold_source_snapshot_version (
    manifest_sha256 varchar(64) not null references plm_mold_import_job(manifest_sha256),
    source_database varchar(128) not null,
    source_table varchar(128) not null,
    source_key varchar(256) not null,
    payload jsonb not null,
    imported_at timestamptz not null default now(),
    primary key (manifest_sha256, source_database, source_table, source_key)
);

create index if not exists ix_mold_source_snapshot_identity
    on plm_mold_source_snapshot_version(source_database, source_table, source_key);

create table if not exists plm_mold_import_conflict (
    conflict_id bigserial primary key,
    manifest_sha256 varchar(64) not null references plm_mold_import_job(manifest_sha256),
    source_database varchar(128) not null,
    source_table varchar(128) not null,
    source_key varchar(256) not null,
    conflict_type varchar(64) not null,
    identity_key varchar(512) not null,
    details jsonb not null default '{}'::jsonb,
    created_at timestamptz not null default now(),
    unique (manifest_sha256, source_database, source_table, source_key, conflict_type, identity_key)
);

create index if not exists ix_mold_import_conflict_manifest
    on plm_mold_import_conflict(manifest_sha256, conflict_type, conflict_id);

create table if not exists plm_product_code_history (
    history_id bigserial primary key,
    manifest_sha256 varchar(64) not null references plm_mold_import_job(manifest_sha256),
    source_database varchar(128) not null,
    source_table varchar(128) not null,
    source_key varchar(256) not null,
    specific_code varchar(2) not null check (specific_code ~ '^[A-Z]{2}$'),
    source_name varchar(255),
    source_code varchar(512),
    imported_at timestamptz not null default now(),
    unique (manifest_sha256, source_database, source_table, source_key, specific_code)
);

create index if not exists ix_product_code_history_code
    on plm_product_code_history(specific_code, imported_at desc);
