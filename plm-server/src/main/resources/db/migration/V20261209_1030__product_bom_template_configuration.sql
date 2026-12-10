-- Published BOM revisions remain read-only. These records name the revisions used by a product's new models.
set local lock_timeout = '5s';
create table plm_product_bom_template (
    template_id bigserial primary key,
    product_id bigint not null references plm_product(product_id),
    source_bom_id bigint not null references plm_product_bom(product_bom_id),
    template_name varchar(120) not null,
    enabled boolean not null default true,
    revision integer not null default 1,
    updated_at timestamptz not null default now(),
    updated_by varchar(128) not null,
    unique (product_id, source_bom_id)
);
