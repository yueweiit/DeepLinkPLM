create table plm_crm_catalog_product_scope (
    product_id bigint not null references plm_crm_catalog_product(product_id) on delete cascade,
    crm_product_id varchar(32) not null,
    scope_kind varchar(16) not null,
    mapping_status varchar(16) not null default 'ACTIVE',
    mapping_reason text,
    created_at timestamptz not null default now(),
    updated_at timestamptz not null default now(),
    primary key (product_id, crm_product_id),
    check (scope_kind in ('PRIMARY','RELATED')),
    check (mapping_status in ('ACTIVE','SUSPENDED','REVIEW_REQUIRED','EXCLUDED'))
);

insert into plm_crm_catalog_product_scope(product_id, crm_product_id, scope_kind)
select product_id, crm_product_id, 'PRIMARY'
from plm_crm_catalog_product
where nullif(crm_product_id,'') is not null
on conflict do nothing;

insert into plm_crm_catalog_product_scope(product_id, crm_product_id, scope_kind)
select distinct pairing.product_id, related.crm_product_id, 'RELATED'
from plm_crm_catalog_job pairing
cross join lateral jsonb_array_elements_text(
    case when jsonb_typeof(pairing.result->'relatedCrmProductIds')='array'
         then pairing.result->'relatedCrmProductIds' else '[]'::jsonb end
) related(crm_product_id)
where pairing.action='SKU_PAIRING' and pairing.state='done'
  and nullif(btrim(related.crm_product_id),'') is not null
  and related.crm_product_id<>coalesce(pairing.result->>'primaryCrmProductId',pairing.result->>'crmProductId','')
on conflict do nothing;

update plm_crm_catalog_product_scope scope
set mapping_status='REVIEW_REQUIRED',
    mapping_reason='同一 CRM 商品关联到多个 PLM 产品，请人工核对',
    updated_at=now()
from (
    select crm_product_id
    from plm_crm_catalog_product_scope
    where mapping_status='ACTIVE'
    group by crm_product_id
    having count(*)>1
) duplicate_product
where scope.mapping_status='ACTIVE'
  and scope.crm_product_id=duplicate_product.crm_product_id;

create unique index uq_plm_crm_catalog_scope_crm_product
    on plm_crm_catalog_product_scope(crm_product_id)
    where mapping_status='ACTIVE';

create table plm_crm_catalog_sku_pairing (
    product_id bigint not null references plm_crm_catalog_product(product_id) on delete cascade,
    external_sku_id varchar(128) not null,
    crm_sku_id varchar(32) not null,
    role varchar(16) not null,
    mapping_status varchar(16) not null default 'ACTIVE',
    mapping_reason text,
    created_at timestamptz not null default now(),
    updated_at timestamptz not null default now(),
    primary key (product_id, external_sku_id, crm_sku_id),
    check (role in ('PRIMARY','RELATED')),
    check (mapping_status in ('ACTIVE','SUSPENDED','REVIEW_REQUIRED','EXCLUDED'))
);

insert into plm_crm_catalog_sku_pairing(product_id, external_sku_id, crm_sku_id, role)
select product_id, external_sku_id, crm_sku_id, 'PRIMARY'
from plm_crm_catalog_sku
where nullif(btrim(crm_sku_id), '') is not null
on conflict do nothing;

with latest_pairing_sku as (
    select distinct on (j.product_id, mapping->>'externalSkuId')
           j.product_id, mapping->>'externalSkuId' as external_sku_id,
           mapping->>'primarySkuId' as primary_sku_id
    from plm_crm_catalog_job j
    cross join lateral jsonb_array_elements(
        case when jsonb_typeof(j.result->'mappings')='array' then j.result->'mappings' else '[]'::jsonb end
    ) mapping
    where j.action='SKU_PAIRING' and j.state='done'
      and jsonb_typeof(mapping->'externalSkuId')='string'
      and jsonb_typeof(mapping->'primarySkuId')='string'
    order by j.product_id, mapping->>'externalSkuId', j.job_id desc
)
insert into plm_crm_catalog_sku_pairing(product_id, external_sku_id, crm_sku_id, role)
select latest.product_id, latest.external_sku_id, latest.primary_sku_id, 'PRIMARY'
from latest_pairing_sku latest
where not exists (
      select 1 from plm_crm_catalog_sku_pairing existing
      where existing.product_id=latest.product_id and existing.external_sku_id=latest.external_sku_id
        and existing.role='PRIMARY' and existing.mapping_status='ACTIVE'
  )
on conflict do nothing;

with latest_pairing_sku as (
    select distinct on (j.product_id, mapping->>'externalSkuId')
           j.product_id, mapping->>'externalSkuId' as external_sku_id, mapping
    from plm_crm_catalog_job j
    cross join lateral jsonb_array_elements(
        case when jsonb_typeof(j.result->'mappings')='array' then j.result->'mappings' else '[]'::jsonb end
    ) mapping
    where j.action='SKU_PAIRING' and j.state='done'
      and jsonb_typeof(mapping->'externalSkuId')='string'
    order by j.product_id, mapping->>'externalSkuId', j.job_id desc
)
insert into plm_crm_catalog_sku_pairing(product_id, external_sku_id, crm_sku_id, role)
select latest.product_id, latest.external_sku_id, related.crm_sku_id, 'RELATED'
from latest_pairing_sku latest
cross join lateral jsonb_array_elements_text(
    case when jsonb_typeof(latest.mapping->'relatedSkuIds')='array' then latest.mapping->'relatedSkuIds'
         when jsonb_typeof(latest.mapping->'sampleSkuIds')='array' then latest.mapping->'sampleSkuIds'
         else '[]'::jsonb end
) related(crm_sku_id)
where related.crm_sku_id <> coalesce(latest.mapping->>'primarySkuId','')
  and not exists (
      select 1 from plm_crm_catalog_sku_pairing primary_pair
      where primary_pair.product_id=latest.product_id
        and primary_pair.external_sku_id=latest.external_sku_id
        and primary_pair.crm_sku_id=related.crm_sku_id
        and primary_pair.role='PRIMARY'
  )
on conflict do nothing;

update plm_crm_catalog_sku_pairing pairing
set mapping_status='REVIEW_REQUIRED',mapping_reason='同一 CRM SKU 曾配对到多个 PLM 实物 SKU，请人工核对',updated_at=now()
from (
    select crm_sku_id from plm_crm_catalog_sku_pairing
    where mapping_status='ACTIVE' group by crm_sku_id having count(*)>1
) duplicate_sku
where pairing.mapping_status='ACTIVE' and pairing.crm_sku_id=duplicate_sku.crm_sku_id;

update plm_crm_catalog_sku_pairing pairing
set mapping_status='REVIEW_REQUIRED',mapping_reason='同一 PLM SKU 存在多个主 CRM SKU，请人工核对',updated_at=now()
from (
    select external_sku_id
    from plm_crm_catalog_sku_pairing
    where role='PRIMARY' and mapping_status='ACTIVE'
    group by external_sku_id
    having count(*)>1
) duplicate_primary
where pairing.mapping_status='ACTIVE'
  and pairing.role='PRIMARY'
  and pairing.external_sku_id=duplicate_primary.external_sku_id;

create unique index uq_plm_crm_catalog_pairing_primary
    on plm_crm_catalog_sku_pairing(external_sku_id)
    where role='PRIMARY' and mapping_status='ACTIVE';
create unique index uq_plm_crm_catalog_pairing_crm_sku
    on plm_crm_catalog_sku_pairing(crm_sku_id)
    where mapping_status='ACTIVE';
create index ix_plm_crm_catalog_pairing_sku
    on plm_crm_catalog_sku_pairing(product_id, external_sku_id, mapping_status);
