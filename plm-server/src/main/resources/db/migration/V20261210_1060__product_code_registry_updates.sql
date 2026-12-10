alter table plm_product_specific_code_registry
  add column if not exists created_at timestamptz,
  add column if not exists updated_at timestamptz;

update plm_product_specific_code_registry
   set created_at=coalesce(created_at,reserved_at,now()),
       updated_at=coalesce(updated_at,referenced_at,reserved_at,created_at,now())
 where created_at is null or updated_at is null;

alter table plm_product_specific_code_registry
  alter column created_at set default now(),
  alter column created_at set not null,
  alter column updated_at set default now(),
  alter column updated_at set not null;

create index if not exists ix_product_specific_code_registry_state_time
    on plm_product_specific_code_registry(state,reserved_at desc);
