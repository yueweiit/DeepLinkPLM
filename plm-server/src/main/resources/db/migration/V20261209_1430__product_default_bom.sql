-- Pin a source within a product's process template. Material lines stay in their original BOM version.
set local lock_timeout = '5s';
create table plm_product_bom_template_default (
    product_id bigint not null references plm_product(product_id),
    process_id bigint not null references plm_process(process_id),
    source_bom_id bigint not null references plm_product_bom(product_bom_id),
    updated_by varchar(128) not null,
    updated_at timestamptz not null default now(),
    primary key(product_id,process_id)
);
