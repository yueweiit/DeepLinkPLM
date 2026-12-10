-- One additive registry for product specific codes used by PLM and inbound connectors.
-- Existing product fields remain the source of truth for their historical values.
create table if not exists plm_product_specific_code_registry (
    registry_id bigserial primary key,
    specific_code varchar(2) not null check (specific_code ~ '^[A-Z]{2}$'),
    product_id bigint references plm_product(product_id),
    state varchar(16) not null default 'reserved'
        check (state in ('reserved','referenced','released')),
    source_system varchar(32) not null,
    source_record_id varchar(128),
    reserved_by varchar(128) not null,
    reserved_at timestamptz not null default now(),
    referenced_at timestamptz,
    released_at timestamptz,
    metadata jsonb not null default '{}'::jsonb,
    unique (source_system, source_record_id)
);

create unique index if not exists uk_product_specific_code_registry_active
    on plm_product_specific_code_registry(specific_code)
    where state in ('reserved','referenced');

create unique index if not exists uk_product_specific_code_registry_product
    on plm_product_specific_code_registry(product_id)
    where product_id is not null and state in ('reserved','referenced');

create index if not exists ix_product_specific_code_registry_source
    on plm_product_specific_code_registry(source_system, source_record_id);

insert into plm_product_specific_code_registry
    (specific_code, product_id, state, source_system, source_record_id, reserved_by, metadata)
select upper(btrim(p.product_specific_code)), p.product_id, 'referenced',
       coalesce(nullif(p.source_system,''),'legacy'),
       nullif(p.source_instance_id,''), 'product-code-migration',
       jsonb_build_object('productName',p.product_name,'productCode',p.product_code)
from plm_product p
where p.deleted_flag=0 and p.product_type='product_line'
  and upper(btrim(p.product_specific_code)) ~ '^[A-Z]{2}$'
on conflict do nothing;
