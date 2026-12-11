-- Attribute inventory identity by its explicit code when no product owner exists.
-- The inventory rows and their product links are not modified.
create or replace view plm_product_identity_evidence as
with recursive roots(product_id,root_id) as (
    select product_id,product_id
      from plm_product
     where parent_product_id is null
    union all
    select p.product_id,r.root_id
      from plm_product p
      join roots r on p.parent_product_id=r.product_id
), unique_product_lines as (
    select upper(btrim(product_specific_code)) as code,min(product_id) as product_id
      from plm_product
     where product_type='product_line'
       and deleted_flag=0
       and coalesce(master_data_status,'active')='active'
       and coalesce(status,'')<>'abandoned'
       and coalesce(lock_status,'') not in ('frozen','abandoned')
       and upper(btrim(product_specific_code)) ~ '^[A-Z]{2}$'
     group by upper(btrim(product_specific_code))
    having count(*)=1
), source_rows as (
    select s.source_code_id,
           nullif(upper(btrim(s.product_specific_code)),'') as declared_code,
           substring(upper(s.mold_code) from '^[MN]([A-Z]{2})') as encoded_code,
           a.application_id,
           a.product_line_id as linked_product_line_id,
           a.project_id as linked_project_id,
           declared_line.product_id as declared_owner_id,
           encoded_line.product_id as encoded_owner_id
      from plm_mold_code_source s
      left join plm_mold_application a
        on a.external_instance_id::text=s.approval_instance_id::text
      left join unique_product_lines declared_line
        on declared_line.code=nullif(upper(btrim(s.product_specific_code)),'')
      left join unique_product_lines encoded_line
        on encoded_line.code=substring(upper(s.mold_code) from '^[MN]([A-Z]{2})')
), attributed_source_rows as (
    select source_rows.*,
           case
             when application_id is not null then
               case when linked_product_line_id is not null
                          and linked_product_line_id=linked_project_id
                    then linked_product_line_id end
             when declared_code is not null and encoded_code is not null
                  and declared_code<>encoded_code then null
             when declared_code is not null then declared_owner_id
             else encoded_owner_id
           end as owner_id
      from source_rows
), application_codes as (
    select a.product_line_id,
           (regexp_matches(upper(a.generated_codes),'M([A-Z]{2})[0-9]{2}[DJH]?[0-9]{4}','g'))[1] as code
      from plm_mold_application a
), inventory_rows as (
    select r.root_id,
           root.product_type as root_type,
           root.deleted_flag as root_deleted,
           substring(upper(i.inventory_code) from '^[MN]([A-Z]{2})[0-9]') as code,
           code_line.product_id as code_owner_id,
           root.product_id as root_product_id
      from plm_inventory i
      left join roots r
        on r.product_id=nullif(to_jsonb(i)->>'product_id','')::bigint
      left join plm_product root on root.product_id=r.root_id
      left join unique_product_lines code_line
        on code_line.code=substring(upper(i.inventory_code) from '^[MN]([A-Z]{2})[0-9]')
), evidence as (
    select r.root_id as owner_id,v.code
      from plm_product p
      left join roots r using(product_id)
      cross join lateral (values
          (upper(btrim(p.product_specific_code))),
          (regexp_replace(upper(btrim(p.product_code_prefix)),'^[MN](?=[A-Z]{2}$)','')),
          (substring(upper(p.mold_code_prefix) from '^M([A-Z]{2})')),
          (substring(upper(p.product_code) from '^[MN]([A-Z]{2})[0-9]')),
          (substring(upper(p.finished_product_code) from '^N([A-Z]{2})[0-9]'))
      ) v(code)
    union all
    select r.root_id,upper(btrim(m.product_specific_code))
      from plm_product_mold_code m
      left join roots r using(product_id)
    union all
    select r.root_id,substring(upper(m.mold_code) from '^M([A-Z]{2})')
      from plm_product_mold_code m
      left join roots r using(product_id)
    union all
    select owner_id,declared_code
      from attributed_source_rows
    union all
    select owner_id,encoded_code
      from attributed_source_rows
    union all
    select case when a.product_line_id is not null then a.product_line_id
                else line.product_id end,
           a.code
      from application_codes a
      left join unique_product_lines line on line.code=a.code
    union all
    select case
             when code_owner_id is not null
                  and (root_id is null or (root_type='product_line' and root_deleted<>0))
                  and not exists (
                      select 1
                        from plm_product root
                        cross join lateral (values
                            (upper(btrim(root.product_specific_code))),
                            (regexp_replace(upper(btrim(root.product_code_prefix)),'^[MN](?=[A-Z]{2}$)','')),
                            (substring(upper(root.mold_code_prefix) from '^M([A-Z]{2})')),
                            (substring(upper(root.product_code) from '^[MN]([A-Z]{2})[0-9]')),
                            (substring(upper(root.finished_product_code) from '^N([A-Z]{2})[0-9]'))
                        ) root_codes(code)
                       where root.product_id=inventory_rows.root_product_id
                         and root_codes.code ~ '^[A-Z]{2}$'
                  )
             then code_owner_id
             else root_id
           end,
           code
      from inventory_rows
)
select distinct owner_id,code
  from evidence
 where code ~ '^[A-Z]{2}$';
