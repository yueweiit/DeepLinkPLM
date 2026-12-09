set local lock_timeout = '5s';
create table plm_engineering_bom_template (
    bom_id bigint primary key references plm_product_bom(product_bom_id),
    product_id bigint not null references plm_product(product_id),
    process_id bigint not null references plm_process(process_id),
    color_id bigint not null references plm_code_item(code_item_id),
    source_bom_id bigint references plm_product_bom(product_bom_id),
    replaces_bom_id bigint references plm_product_bom(product_bom_id),
    request_id uuid unique not null,
    state text not null default 'draft' check (state in ('draft','confirmed','superseded')),
    revision integer not null default 1,
    confirmed_by varchar(128),
    confirmed_at timestamptz
);
create unique index uk_engineering_recipe_scope on plm_engineering_bom_template(product_id,process_id,color_id,state)
    where state in ('draft','confirmed');
create table plm_engineering_route_template (
    template_id bigserial primary key,
    source_process_id bigint not null references plm_process(process_id),
    source_revision text not null,
    template_name varchar(120) not null,
    snapshot jsonb not null,
    created_by varchar(128) not null,
    created_at timestamptz not null default now(),
    unique(source_process_id,source_revision)
);
