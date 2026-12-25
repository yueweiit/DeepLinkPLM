create table if not exists plm_mold_approval_workflow (
    workflow_id bigserial primary key,
    source_type varchar(24) not null check (source_type in ('model','research')),
    workflow_name varchar(128) not null,
    version_no integer not null default 1,
    status varchar(24) not null default 'draft' check (status in ('draft','published','archived')),
    default_flag boolean not null default false,
    nodes jsonb not null default '[]'::jsonb,
    notification_settings jsonb not null default '{}'::jsonb,
    description varchar(1000),
    created_at timestamptz not null default now(),
    created_by varchar(64),
    updated_at timestamptz not null default now(),
    updated_by varchar(64),
    deleted_flag integer not null default 0,
    unique(source_type, workflow_name, version_no)
);
create unique index if not exists uk_plm_mold_approval_default
    on plm_mold_approval_workflow(source_type) where default_flag and deleted_flag=0 and status='published';
create index if not exists ix_plm_mold_approval_workflow_source
    on plm_mold_approval_workflow(source_type,status,updated_at desc) where deleted_flag=0;

create table if not exists plm_mold_approval_instance (
    instance_id bigserial primary key,
    application_id bigint not null references plm_mold_application(application_id),
    workflow_id bigint not null references plm_mold_approval_workflow(workflow_id),
    workflow_version integer not null,
    source_type varchar(24) not null check (source_type in ('model','research')),
    status varchar(24) not null check (status in ('in_progress','approved','rejected')),
    current_step integer not null default 1,
    workflow_snapshot jsonb not null,
    submitted_by bigint not null references sys_user(user_id),
    submitted_at timestamptz not null default now(),
    finished_at timestamptz,
    created_at timestamptz not null default now(),
    deleted_flag integer not null default 0
);
create unique index if not exists uk_plm_mold_approval_active_instance
    on plm_mold_approval_instance(application_id)
    where status='in_progress' and deleted_flag=0;
create index if not exists ix_plm_mold_approval_instance_status
    on plm_mold_approval_instance(status,submitted_at desc) where deleted_flag=0;

create table if not exists plm_mold_approval_task (
    task_id bigserial primary key,
    instance_id bigint not null references plm_mold_approval_instance(instance_id),
    step_no integer not null,
    node_code varchar(96) not null,
    node_name varchar(128) not null,
    approver_user_id bigint not null references sys_user(user_id),
    status varchar(24) not null default 'pending' check (status in ('pending','approved','rejected','skipped')),
    decision_comment varchar(2000),
    decided_at timestamptz,
    created_at timestamptz not null default now(),
    unique(instance_id,step_no,approver_user_id)
);
create index if not exists ix_plm_mold_approval_task_user
    on plm_mold_approval_task(approver_user_id,status,created_at desc);

create table if not exists plm_mold_approval_event (
    event_id bigserial primary key,
    instance_id bigint not null references plm_mold_approval_instance(instance_id),
    task_id bigint,
    event_type varchar(40) not null,
    event_data jsonb not null default '{}'::jsonb,
    actor_user_id bigint references sys_user(user_id),
    created_at timestamptz not null default now()
);
create index if not exists ix_plm_mold_approval_event_instance
    on plm_mold_approval_event(instance_id,event_id);

create table if not exists plm_mold_approval_action_outbox (
    action_event_id bigserial primary key,
    action_key varchar(256) not null unique,
    instance_id bigint not null references plm_mold_approval_instance(instance_id),
    application_id bigint not null references plm_mold_application(application_id),
    step_no integer not null,
    action_code varchar(64) not null,
    status varchar(24) not null default 'pending' check (status in ('pending','running','completed','retry','pending_review')),
    payload jsonb not null default '{}'::jsonb,
    attempt_count integer not null default 0,
    last_error varchar(1000),
    created_at timestamptz not null default now(),
    updated_at timestamptz not null default now()
);
create index if not exists ix_plm_mold_approval_action_pending
    on plm_mold_approval_action_outbox(status,created_at) where status in ('pending','retry');

create table if not exists plm_mold_approval_notification (
    notification_id bigserial primary key,
    instance_id bigint not null references plm_mold_approval_instance(instance_id),
    event_type varchar(40) not null,
    channel varchar(32) not null check (channel in ('plm','dingtalk_personal','dingtalk_group')),
    recipient_user_id bigint references sys_user(user_id),
    target varchar(512),
    title varchar(256) not null,
    message varchar(2000) not null,
    status varchar(24) not null default 'queued' check (status in ('queued','sent','failed','disabled')),
    attempt_count integer not null default 0,
    last_error varchar(1000),
    created_at timestamptz not null default now(),
    updated_at timestamptz not null default now()
);
create index if not exists ix_plm_mold_approval_notification_instance
    on plm_mold_approval_notification(instance_id,created_at desc);

create table if not exists plm_research_flow_template (
    template_id bigserial primary key,
    template_name varchar(128) not null,
    version_no integer not null default 1,
    status varchar(24) not null default 'draft' check (status in ('draft','published','archived')),
    default_flag boolean not null default false,
    nodes jsonb not null default '[]'::jsonb,
    description varchar(1000),
    created_at timestamptz not null default now(),
    created_by varchar(64),
    updated_at timestamptz not null default now(),
    updated_by varchar(64),
    deleted_flag integer not null default 0,
    unique(template_name,version_no)
);
create unique index if not exists uk_plm_research_flow_default
    on plm_research_flow_template(default_flag) where default_flag and deleted_flag=0 and status='published';

alter table plm_product
    add column if not exists research_flow_template_id bigint,
    add column if not exists research_flow_template_version integer;

insert into plm_research_flow_template(template_name,version_no,status,default_flag,nodes,description,created_by,updated_by)
select '新品研发五阶段标准流程',1,'published',true,
       '[{"stepNo":1,"nodeCode":"INIT_3D","name":"立项与画3D产品图","description":"完成产品立项和3D产品图确认","ownerUserId":null,"requiredMaterials":["立项资料","3D产品图"]},{"stepNo":2,"nodeCode":"PRINT_SAMPLE","name":"3D打印与样品确认","description":"完成3D打印和样品确认","ownerUserId":null,"requiredMaterials":["3D打印件","样品确认记录"]},{"stepNo":3,"nodeCode":"MOLD_DESIGN","name":"模具设计与开模","description":"完成模具设计和开模","ownerUserId":null,"requiredMaterials":["模具设计资料","开模申请"]},{"stepNo":4,"nodeCode":"PILOT","name":"试产","description":"完成试产和验证","ownerUserId":null,"requiredMaterials":["试产记录"]},{"stepNo":5,"nodeCode":"MOLD_TRANSFER","name":"发模","description":"完成模具发运和交接","ownerUserId":null,"requiredMaterials":["发运资料"]}]'::jsonb,
       '按新品研发需求设置的五阶段初始模板，项目保存模板版本快照。','system','system'
where not exists(select 1 from plm_research_flow_template where template_name='新品研发五阶段标准流程' and version_no=1 and deleted_flag=0);
