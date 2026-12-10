insert into plm_permission_account(user_id)
select user_id from sys_user where deleted_flag=0
on conflict(user_id) do nothing;

-- Transfer only the configured API identities that satisfied the former API checks.
with crm as (
    select u.user_id,
        a.permissions @> '["schedule:write"]'::jsonb
        and exists(select 1 from plm_collaboration_assignment g where g.user_id=u.user_id and g.field_group='logistics')
        and exists(select 1 from plm_collaboration_assignment g where g.user_id=u.user_id and g.field_group='mexico') as can_write
    from sys_user u join plm_pilot_account a using(user_id)
    where u.user_id=coalesce(nullif('${role_crm_service_user_id}', ''), '0')::bigint
      and u.deleted_flag=0 and not u.all_permissions and a.role_code='domestic' and a.all_objects
      and a.permissions @> '["schedule:read"]'::jsonb
      and a.permissions <@ '["schedule:read","schedule:write","collaboration:view","project:view","product:view"]'::jsonb
), crm_role as (
    insert into plm_permission_role(name,account_type,built_in_code,permissions,responsibilities,data_scope)
    select 'CRM 接口服务 #' || user_id,'internal','crm_openapi',
           case when can_write then '["schedule:read","schedule:write"]'::jsonb else '["schedule:read"]'::jsonb end,
           case when can_write then '["logistics","mexico"]'::jsonb else '[]'::jsonb end,
           '{"mode":"all","objects":[]}'::jsonb
    from crm
    returning role_id
)
insert into plm_permission_role_member(role_id,user_id)
select role_id,user_id from crm_role cross join crm;

with mes as (
    select u.user_id
    from sys_user u join plm_pilot_account a using(user_id)
    where u.user_id=coalesce(nullif('${role_mes_service_user_id}', ''), '0')::bigint
      and u.deleted_flag=0 and not u.all_permissions and a.role_code='domestic' and a.all_objects
      and a.dingtalk_user_id is null
      and a.permissions @> '["product:view","collaboration:view"]'::jsonb
      and a.permissions <@ '["product:view","collaboration:view"]'::jsonb
      and not exists(select 1 from plm_collaboration_assignment g where g.user_id=u.user_id)
), mes_role as (
    insert into plm_permission_role(name,account_type,built_in_code,permissions,data_scope)
    select 'MES 接口服务 #' || user_id,'internal','mes_openapi','["product:view","collaboration:view"]'::jsonb,
           '{"mode":"all","objects":[]}'::jsonb
    from mes
    returning role_id
)
insert into plm_permission_role_member(role_id,user_id)
select role_id,user_id from mes_role cross join mes;

-- Preserve every legacy account's exact permissions, responsibilities and object scope
-- before removing the legacy authorization columns and tables below.
insert into plm_permission_role
    (name,account_type,permissions,responsibilities,data_scope,module_scopes)
select '旧权限迁移 #' || u.user_id,
       case when a.role_code in ('supplier','mexico','overseas_sales') then a.role_code else 'internal' end,
       coalesce(a.permissions,'["collaboration:view"]'::jsonb),
       coalesce((
           select jsonb_agg(g.field_group order by g.field_group)
           from plm_collaboration_assignment g where g.user_id=u.user_id
       ),'[]'::jsonb),
       case
           when a.user_id is null or a.all_objects then '{"mode":"all","objects":[]}'::jsonb
           else jsonb_build_object('mode','selected','objects',coalesce((
               select jsonb_agg(jsonb_build_object('entityType',s.entity_type,'entityId',s.entity_id)
                                order by s.entity_type,s.entity_id)
               from plm_pilot_scope s where s.user_id=u.user_id
           ),'[]'::jsonb))
       end,
       '{}'::jsonb
from sys_user u
left join plm_pilot_account a on a.user_id=u.user_id
where u.deleted_flag=0 and not u.all_permissions
  and not exists (
      select 1 from plm_permission_role_member m join plm_permission_role r using(role_id)
      where m.user_id=u.user_id and r.built_in_code in ('crm_openapi','mes_openapi')
  )
  and not exists (select 1 from plm_permission_role r where r.name='旧权限迁移 #' || u.user_id);

insert into plm_permission_role_member(role_id,user_id)
select r.role_id,u.user_id
from sys_user u
join plm_permission_role r on r.name='旧权限迁移 #' || u.user_id
where u.deleted_flag=0 and not u.all_permissions
  and not exists (
      select 1 from plm_permission_role_member m join plm_permission_role api_role using(role_id)
      where m.user_id=u.user_id and api_role.built_in_code in ('crm_openapi','mes_openapi')
  )
on conflict (role_id,user_id) do nothing;

update sys_user u set all_permissions=exists (
    select 1 from plm_permission_role_member m join plm_permission_role r using(role_id)
    where m.user_id=u.user_id and r.built_in_code='administrator'
);

update plm_permission_account set version_no=version_no+1;
alter table plm_permission_account drop column retain_existing, drop column existing_eligible, drop column legacy_unconfigured;
alter table plm_pilot_account drop column permissions, drop column all_objects, drop column version_no;
drop table plm_pilot_scope;
drop table plm_collaboration_assignment;
drop table plm_permission_attachment_inheritance;
