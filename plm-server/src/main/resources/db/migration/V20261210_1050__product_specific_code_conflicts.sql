create table if not exists plm_product_specific_code_conflict (
    conflict_id bigserial primary key,
    specific_code varchar(2) not null,
    product_id bigint,
    product_name varchar(255),
    source_system varchar(64),
    source_record_id varchar(128),
    conflict_type varchar(64) not null,
    original_payload jsonb not null default '{}'::jsonb,
    created_at timestamptz not null default now(),
    unique (specific_code, product_id, conflict_type)
);

with duplicate_codes as (
    select upper(btrim(product_specific_code)) as specific_code
      from plm_product
     where deleted_flag=0
       and product_type='product_line'
       and upper(btrim(product_specific_code)) ~ '^[A-Z]{2}$'
     group by upper(btrim(product_specific_code))
    having count(*) > 1
)
insert into plm_product_specific_code_conflict
    (specific_code, product_id, product_name, source_system, source_record_id,
     conflict_type, original_payload)
select upper(btrim(p.product_specific_code)), p.product_id, p.product_name,
       p.source_system, p.source_instance_id, 'duplicate_product_specific_code',
       jsonb_build_object('productCode',p.product_code,'moldCodePrefix',p.mold_code_prefix,
                          'productSpecificCode',p.product_specific_code)
  from plm_product p
  join duplicate_codes d on d.specific_code=upper(btrim(p.product_specific_code))
 where p.deleted_flag=0 and p.product_type='product_line'
on conflict (specific_code, product_id, conflict_type) do nothing;

with duplicate_names as (
    select lower(btrim(product_name)) as normalized_name
      from plm_product
     where deleted_flag=0
       and product_type='product_line'
       and nullif(btrim(product_name),'') is not null
       and upper(btrim(product_specific_code)) ~ '^[A-Z]{2}$'
     group by lower(btrim(product_name))
    having count(distinct upper(btrim(product_specific_code))) > 1
)
insert into plm_product_specific_code_conflict
    (specific_code, product_id, product_name, source_system, source_record_id,
     conflict_type, original_payload)
select upper(btrim(p.product_specific_code)), p.product_id, p.product_name,
       p.source_system, p.source_instance_id, 'same_product_name_different_code',
       jsonb_build_object('productCode',p.product_code,'productSpecificCode',p.product_specific_code)
  from plm_product p
  join duplicate_names d on d.normalized_name=lower(btrim(p.product_name))
 where p.deleted_flag=0 and p.product_type='product_line'
   and upper(btrim(p.product_specific_code)) ~ '^[A-Z]{2}$'
on conflict (specific_code, product_id, conflict_type) do nothing;

with duplicate_sources as (
    select coalesce(nullif(source_system,''),'legacy') as source_system,
           nullif(source_instance_id,'') as source_record_id
      from plm_product
     where deleted_flag=0 and product_type='product_line'
       and nullif(source_instance_id,'') is not null
     group by coalesce(nullif(source_system,''),'legacy'), nullif(source_instance_id,'')
    having count(*) > 1
)
insert into plm_product_specific_code_conflict
    (specific_code, product_id, product_name, source_system, source_record_id,
     conflict_type, original_payload)
select upper(btrim(p.product_specific_code)), p.product_id, p.product_name,
       coalesce(nullif(p.source_system,''),'legacy'), nullif(p.source_instance_id,''),
       'duplicate_product_source_identity',
       jsonb_build_object('productCode',p.product_code,'productSpecificCode',p.product_specific_code,
                          'sourceSystem',p.source_system,'sourceRecordId',p.source_instance_id)
  from plm_product p
  join duplicate_sources d
    on d.source_system=coalesce(nullif(p.source_system,''),'legacy')
   and d.source_record_id=nullif(p.source_instance_id,'')
 where p.deleted_flag=0 and p.product_type='product_line'
   and upper(btrim(p.product_specific_code)) ~ '^[A-Z]{2}$'
on conflict (specific_code, product_id, conflict_type) do nothing;
