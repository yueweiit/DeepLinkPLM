create table plm_ai_assistant_config (
    config_id smallint primary key check (config_id = 1),
    enabled boolean not null default false,
    provider varchar(32) not null default 'openai-compatible',
    base_url varchar(512) not null default '',
    model varchar(128) not null default '',
    api_key_ciphertext text,
    temperature numeric(3,2) not null default 0.2,
    max_tokens integer not null default 2048,
    timeout_seconds integer not null default 60,
    retry_count smallint not null default 0,
    system_prompt text not null default '',
    enable_knowledge boolean not null default true,
    enable_sales_analytics boolean not null default true,
    created_at timestamptz not null default now(),
    created_by varchar(128) not null,
    updated_at timestamptz not null default now(),
    updated_by varchar(128) not null
);

create table plm_ai_assistant_conversation (
    conversation_id uuid primary key,
    user_id bigint not null references sys_user(user_id),
    title varchar(120) not null default '新对话',
    created_at timestamptz not null default now(),
    updated_at timestamptz not null default now(),
    deleted_at timestamptz
);
create index ix_plm_ai_conversation_user on plm_ai_assistant_conversation(user_id, updated_at desc)
    where deleted_at is null;

create table plm_ai_assistant_message (
    message_id bigserial primary key,
    conversation_id uuid not null references plm_ai_assistant_conversation(conversation_id),
    user_id bigint not null references sys_user(user_id),
    role varchar(16) not null check (role in ('user','assistant')),
    content text not null,
    capability varchar(32),
    evidence jsonb not null default '[]'::jsonb check (jsonb_typeof(evidence) = 'array'),
    created_at timestamptz not null default now()
);
create index ix_plm_ai_message_conversation on plm_ai_assistant_message(conversation_id, message_id);

create table plm_ai_assistant_call_log (
    call_id bigserial primary key,
    user_id bigint not null references sys_user(user_id),
    conversation_id uuid references plm_ai_assistant_conversation(conversation_id),
    capability varchar(32) not null,
    provider varchar(32) not null,
    model varchar(128) not null,
    input_tokens integer not null default 0,
    output_tokens integer not null default 0,
    duration_ms bigint not null default 0,
    outcome varchar(16) not null check (outcome in ('success','failed')),
    error_code varchar(64),
    detail jsonb not null default '{}'::jsonb check (jsonb_typeof(detail) = 'object'),
    created_at timestamptz not null default now()
);
create index ix_plm_ai_call_log_created on plm_ai_assistant_call_log(created_at desc, call_id desc);

create table plm_ai_knowledge_document (
    document_id uuid primary key,
    file_name varchar(255) not null,
    file_type varchar(12) not null check (file_type in ('txt','md','pdf','docx')),
    source_hash char(64) not null,
    extracted_text text not null,
    status varchar(16) not null default 'draft' check (status in ('draft','published')),
    uploaded_by bigint not null references sys_user(user_id),
    uploaded_at timestamptz not null default now(),
    updated_by bigint not null references sys_user(user_id),
    updated_at timestamptz not null default now(),
    deleted_at timestamptz
);
create index ix_plm_ai_knowledge_available on plm_ai_knowledge_document(status, updated_at desc)
    where deleted_at is null;

-- Non-manufactured CRM order lines keep their exact external CRM SKU and PLM partner mapping here.
-- They never enter plm_mold_sales_fact or change a mold cost basis.
create table plm_partner_sales_fact (
    source_id varchar(64) primary key,
    snapshot_id uuid not null references plm_mold_sales_snapshot(snapshot_id),
    partner_id bigint not null references plm_partner_record(record_id),
    partner_spec_id bigint not null references plm_partner_spec(spec_id),
    sku_source_id varchar(128) not null,
    order_id varchar(64) not null,
    order_no varchar(100) not null default '',
    order_status varchar(200) not null default '',
    company varchar(64),
    business_date date not null,
    item_code varchar(160),
    product_name varchar(500) not null default '',
    model_code varchar(4),
    color_code varchar(2),
    color_name varchar(200),
    supplier_color_key varchar(128),
    quantity numeric(20,4) not null,
    source_data jsonb not null default '{}'::jsonb,
    created_at timestamptz not null default now()
);
create index ix_plm_partner_sales_date on plm_partner_sales_fact(business_date, partner_id, model_code, color_code);
