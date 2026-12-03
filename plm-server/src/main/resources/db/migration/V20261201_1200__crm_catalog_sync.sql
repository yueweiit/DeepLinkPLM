create table plm_crm_catalog_product (
    product_id bigint primary key references plm_product(product_id),
    crm_product_id varchar(128) not null,
    crm_series_id varchar(128) not null,
    catalog jsonb not null default '{}'::jsonb,
    updated_at timestamptz not null default now(),
    unique (crm_product_id)
);

create table plm_crm_catalog_style (
    style_id bigserial primary key,
    product_id bigint not null references plm_product(product_id),
    hole_type varchar(16) not null,
    reference_phone_id bigint not null references plm_phone_model_member(id),
    structure_description varchar(1000) not null,
    model_segment varchar(64) not null,
    crm_style_id varchar(128),
    unique (product_id, model_segment)
);

create unique index uq_crm_catalog_style_scope on plm_crm_catalog_style
    (product_id,hole_type,reference_phone_id,md5(structure_description));

create table plm_crm_catalog_sku (
    external_sku_id varchar(128) primary key,
    product_id bigint not null references plm_product(product_id),
    local_sku_id bigint unique references plm_product(product_id),
    style_id bigint references plm_crm_catalog_style(style_id),
    specification_key text,
    finished_mapping_id bigint references plm_finished_product_mapping(mapping_id),
    crm_sku_id varchar(128),
    crm_item_code text,
    legacy_requested boolean not null default false,
    mold_status varchar(1) check (mold_status in ('1','2')),
    unique (style_id, specification_key),
    unique (crm_sku_id),
    check ((local_sku_id is not null and style_id is null and finished_mapping_id is null) or
           (local_sku_id is null and style_id is not null and finished_mapping_id is not null and specification_key is not null))
);

create index ix_crm_catalog_sku_product on plm_crm_catalog_sku(product_id);

create table plm_crm_catalog_sku_mold (
    external_sku_id varchar(128) not null references plm_crm_catalog_sku(external_sku_id),
    mold_set_id bigint not null references plm_collaboration_mold_set(mold_set_id),
    primary key (external_sku_id, mold_set_id)
);

create table plm_crm_catalog_job (
    job_id bigserial primary key,
    product_id bigint not null references plm_product(product_id),
    request_id varchar(80) not null,
    action varchar(16) not null check (action in ('UPDATE','PUBLISH','UNPUBLISH','MODEL','MOLD_STATUS')),
    payload jsonb not null,
    state varchar(16) not null default 'pending' check (state in ('pending','running','failed','done')),
    step varchar(32) not null default 'pending',
    result jsonb,
    error_message text,
    attempts int not null default 0,
    available_at timestamptz not null default now(),
    lease_token uuid,
    lease_until timestamptz,
    created_by bigint,
    created_at timestamptz not null default now(),
    updated_at timestamptz not null default now(),
    unique (product_id, request_id)
);

create unique index uq_crm_catalog_product_job on plm_crm_catalog_job(product_id)
    where state in ('pending','running');
create index ix_crm_catalog_job_product on plm_crm_catalog_job(product_id, job_id desc);

create table plm_crm_catalog_model (
    product_id bigint not null references plm_product(product_id),
    phone_model_id bigint not null references plm_phone_model_member(id),
    revision bigint not null default 1,
    processed_revision bigint not null default 0,
    blocked_revision bigint not null default 0,
    error_message text,
    updated_at timestamptz not null default now(),
    primary key (product_id, phone_model_id)
);

create function plm_crm_catalog_touch_model(line_id bigint, phone_id bigint) returns void language sql as $$
    insert into plm_crm_catalog_model(product_id, phone_model_id)
    select line_id, phone_id where exists(select 1 from plm_product p where p.product_id=line_id
        and p.product_type='product_line' and p.deleted_flag=0)
        and exists(select 1 from plm_phone_model_member m where m.id=phone_id and m.deleted_flag=0)
    on conflict (product_id, phone_model_id) do update
        set revision=plm_crm_catalog_model.revision+1, updated_at=now(), error_message=null;
$$;

create function plm_crm_catalog_capture_sku() returns trigger language plpgsql as $$
declare line_id bigint;
begin
    if new.product_type is distinct from 'sku' or new.status is distinct from 'released' or new.deleted_flag <> 0
       or new.master_data_status is distinct from 'active' or nullif(new.finished_product_code,'') is null
       or new.phone_model_member_id is null then return new; end if;
    if tg_op = 'UPDATE' and (old.status,old.deleted_flag,old.master_data_status,old.finished_product_code,old.parent_product_id,old.phone_model_member_id)
        is not distinct from (new.status,new.deleted_flag,new.master_data_status,new.finished_product_code,new.parent_product_id,new.phone_model_member_id)
        then return new; end if;
    select parent_product_id into line_id from plm_product where product_id=new.parent_product_id
        and product_type='model_variant' and deleted_flag=0;
    perform plm_crm_catalog_touch_model(line_id, new.phone_model_member_id);
    return new;
end;
$$;

create trigger crm_catalog_capture_released_sku after insert or update of status,deleted_flag,master_data_status,
    finished_product_code,parent_product_id,phone_model_member_id on plm_product
    for each row execute function plm_crm_catalog_capture_sku();

create function plm_crm_catalog_capture_adoption() returns trigger language plpgsql as $$
begin
    perform plm_crm_catalog_touch_model(new.product_line_id, new.phone_model_id);
    return new;
end;
$$;

create trigger crm_catalog_capture_mold_adoption after insert on plm_mold_share_confirmation
    for each row execute function plm_crm_catalog_capture_adoption();

create function plm_crm_catalog_capture_application_link() returns trigger language plpgsql as $$
begin
    if new.deleted_flag=0 and new.project_id is not null and new.mold_set_id is not null then
        if tg_op='INSERT' or (old.project_id,old.mold_set_id,old.product_line_id,old.phone_model_id)
             is distinct from (new.project_id,new.mold_set_id,new.product_line_id,new.phone_model_id) then
            perform plm_crm_catalog_touch_model(new.product_line_id, new.phone_model_id);
        end if;
    end if;
    return new;
end;
$$;

create trigger crm_catalog_capture_application_mold_link after insert or update of project_id,mold_set_id,product_line_id,phone_model_id
    on plm_mold_application for each row execute function plm_crm_catalog_capture_application_link();
