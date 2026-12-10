create table plm_permission_role (
    role_id bigserial primary key,
    name varchar(80) not null,
    account_type varchar(24) not null check (account_type in ('internal','supplier','mexico','overseas_sales','administrator')),
    built_in_code varchar(24) unique,
    permissions jsonb not null default '[]'::jsonb,
    responsibilities jsonb not null default '[]'::jsonb,
    data_scope jsonb not null default '{"mode":"assigned","objects":[]}'::jsonb,
    module_scopes jsonb not null default '{}'::jsonb,
    version_no bigint not null default 1
);
create unique index uk_permission_role_name on plm_permission_role(lower(name));

create table plm_permission_account (
    user_id bigint primary key references sys_user(user_id),
    retain_existing boolean not null default false,
    existing_eligible boolean not null default false,
    legacy_unconfigured boolean not null default false,
    version_no bigint not null default 1
);

create table plm_permission_role_member (
    role_id bigint not null references plm_permission_role(role_id),
    user_id bigint not null references plm_permission_account(user_id),
    data_scope jsonb,
    primary key (role_id,user_id)
);
create index ix_permission_role_member_user on plm_permission_role_member(user_id,role_id);

create table plm_permission_project_member (
    project_id bigint not null references plm_product(product_id),
    user_id bigint not null references sys_user(user_id),
    primary key (project_id,user_id)
);
create index ix_permission_project_member_user on plm_permission_project_member(user_id,project_id);

create table plm_permission_project_revision (
    project_id bigint primary key references plm_product(product_id),
    version_no bigint not null default 1
);

create table plm_permission_attachment_inheritance (
    attachment_id bigint primary key references plm_attachment(attachment_id),
    owner_object_type varchar(24) not null,
    owner_object_id bigint not null
);

alter table plm_attachment add column uploader_user_id bigint references sys_user(user_id);

insert into plm_permission_account(user_id,retain_existing,existing_eligible)
select user_id,true,true from sys_user where deleted_flag=0;

insert into plm_permission_role(name,account_type,built_in_code,permissions,responsibilities,data_scope)
values
    ('管理员','administrator','administrator','["*"]','["market","engineering","logistics","production","mexico"]','{"mode":"all","objects":[]}'),
    ('内部只读','internal','reader','["dashboard:view","project:view","product:view","collaboration:view","file:read"]','[]','{"mode":"assigned","objects":[]}'),
    ('工程','internal','engineering','["project:view","product:view","process:view","collaboration:view","mold-application:create","mold-application:convert","schedule:read","schedule:write","file:read","documents:write","documents:publish","bom:write","bom:publish"]','["engineering"]','{"mode":"assigned","objects":[]}'),
    ('市场','internal','market','["dashboard:view","project:view","product:view","collaboration:view","partner:view","partner:write","customer:view","file:read"]','["market"]','{"mode":"assigned","objects":[]}'),
    ('物流','internal','logistics','["project:view","collaboration:view","pilot:tasks","schedule:read","schedule:remind","task:ship","task:arrival","task:acceptance","partner:view","samples:write","file:read"]','["logistics"]','{"mode":"assigned","objects":[]}'),
    ('财务','internal','finance','["project:view","collaboration:view","file:read","finance:read","finance:write","finance:confirm","finance:export","report:view"]','[]','{"mode":"assigned","objects":[]}'),
    ('供应商','supplier','supplier','["pilot:tasks","task:processing","task:testing","task:ship","file:read"]','["engineering","logistics"]','{"mode":"assigned","objects":[]}'),
    ('墨西哥','mexico','mexico','["pilot:tasks","task:arrival","task:acceptance","file:read"]','["mexico"]','{"mode":"assigned","objects":[]}'),
    ('海外销售','overseas_sales','overseas_sales','["partner:view","partner:listing","partner:delivery","dashboard:view","pilot:tasks","file:read","documents:write"]','[]','{"mode":"assigned","objects":[]}');

insert into plm_permission_role_member(role_id,user_id)
select r.role_id,u.user_id from sys_user u
join plm_permission_account p on p.user_id=u.user_id
cross join plm_permission_role r
where u.all_permissions and u.deleted_flag=0 and r.built_in_code='administrator';
