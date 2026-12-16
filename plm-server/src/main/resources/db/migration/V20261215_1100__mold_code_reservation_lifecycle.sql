alter table plm_mold_code_reservation
    add column if not exists reservation_state varchar(16) not null default 'active'
        check (reservation_state in ('active','released','superseded')),
    add column if not exists released_at timestamptz,
    add column if not exists released_by varchar(128),
    add column if not exists release_reason varchar(2000);

create table if not exists plm_mold_code_reservation_code (
    request_id varchar(128) not null references plm_mold_code_reservation(request_id),
    code_value varchar(64) not null,
    reservation_kind varchar(16) not null check (reservation_kind in ('new','new_set','reuse','unknown')),
    owner_item_id bigint references plm_collaboration_item(item_id),
    state varchar(16) not null check (state in ('active','conflict','released','superseded')),
    created_at timestamptz not null default now(),
    primary key (request_id, code_value)
);

with response_codes as (
    select r.request_id, upper(btrim(part.code)) as code_value,
           case when r.response ? 'newSetMaster' then 'new_set'
                when coalesce((r.response->>'reuseExisting')::boolean,false) or r.response ? 'compatibility' then 'reuse'
                else 'new' end as reservation_kind,
           coalesce(nullif(r.response->'newSetMaster'->>'itemId','')::bigint,
                    nullif(r.response->'compatibility'->>'itemId','')::bigint) as owner_item_id,
           r.reservation_state
      from plm_mold_code_reservation r
      cross join lateral (
          select regexp_split_to_table(coalesce(r.response->>'generatedCodes',''), '[[:space:]/，,、;；]+') as code
          union
          select item->>'code'
            from jsonb_array_elements(case when jsonb_typeof(r.response->'moldCodes')='array'
                                           then r.response->'moldCodes' else '[]'::jsonb end) item
      ) part
     where btrim(part.code) <> ''
), unique_rows as (
    select distinct on (request_id,code_value) request_id,code_value,reservation_kind,owner_item_id,reservation_state
      from response_codes
     order by request_id,code_value
), conflicts as (
    select code_value from unique_rows
     where reservation_kind='new' and reservation_state='active'
     group by code_value having count(*)>1
)
insert into plm_mold_code_reservation_code(request_id,code_value,reservation_kind,owner_item_id,state)
select code.request_id,code.code_value,code.reservation_kind,code.owner_item_id,
       case when code.reservation_state<>'active' then code.reservation_state
            when code.reservation_kind='new' and exists(select 1 from conflicts c where c.code_value=code.code_value) then 'conflict'
            else 'active' end
  from unique_rows code
on conflict(request_id,code_value) do nothing;

create unique index if not exists ux_mold_code_reservation_active_new
    on plm_mold_code_reservation_code(code_value)
    where state='active' and reservation_kind='new';

create index if not exists ix_mold_code_reservation_code_active
    on plm_mold_code_reservation_code(code_value,state,reservation_kind,owner_item_id);

create table if not exists plm_mold_code_reservation_event (
    event_id bigserial primary key,
    request_id varchar(128) not null references plm_mold_code_reservation(request_id),
    action varchar(16) not null check (action in ('reserved','released','superseded','reused')),
    actor varchar(128) not null,
    reason varchar(2000),
    occurred_at timestamptz not null default now()
);

insert into plm_mold_code_reservation_event(request_id,action,actor,occurred_at)
select request_id,'reserved',created_by,created_at from plm_mold_code_reservation
on conflict do nothing;
