-- Explicit approval marking to phone-identity mappings. This is not a mold-fit claim.
create table if not exists plm_phone_model_combination (
  combination_id bigserial primary key,
  product_line_id bigint not null references plm_product(product_id),
  combination_name varchar(256) not null,
  normalized_name varchar(256) not null,
  mold_code_base_phone_model_id bigint not null references plm_phone_model_member(id),
  status varchar(16) not null default 'enabled' check (status in ('enabled','disabled')),
  version_no integer not null default 1 check (version_no > 0),
  registration_basis varchar(2000) not null,
  created_by varchar(128) not null,
  updated_by varchar(128) not null,
  created_at timestamptz not null default now(),
  updated_at timestamptz not null default now(),
  unique (product_line_id, normalized_name),
  check (nullif(btrim(combination_name),'') is not null),
  check (nullif(btrim(normalized_name),'') is not null),
  check (nullif(btrim(registration_basis),'') is not null)
);

create table if not exists plm_phone_model_combination_member (
  combination_id bigint not null references plm_phone_model_combination(combination_id) on delete cascade,
  phone_model_id bigint not null references plm_phone_model_member(id),
  member_order smallint not null check (member_order > 0),
  primary key (combination_id, phone_model_id),
  unique (combination_id, member_order)
);

