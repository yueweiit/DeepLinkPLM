create table plm_mold_sales_sync_control (
    control_key varchar(32) primary key check (control_key = 'crm_orders'),
    last_successful_sync_at timestamptz,
    next_auto_attempt_at timestamptz,
    job_id uuid,
    job_kind varchar(20),
    job_status varchar(16) not null default 'idle'
        check (job_status in ('idle', 'running', 'completed', 'failed')),
    job_started_at timestamptz,
    job_message text not null default '',
    job_result jsonb,
    updated_at timestamptz not null default now()
);

insert into plm_mold_sales_sync_control(control_key, last_successful_sync_at)
select 'crm_orders', max(created_at)
  from plm_mold_sales_snapshot;
