alter table sys_user
    add column preferred_time_zone varchar(64) not null default 'Asia/Shanghai',
    add constraint ck_sys_user_preferred_time_zone check (
        preferred_time_zone in ('Asia/Shanghai', 'America/Mexico_City', 'America/Tijuana', 'America/Cancun')
    );

update sys_user u
set preferred_time_zone = 'America/Mexico_City'
from plm_pilot_account p
where p.user_id = u.user_id
  and p.role_code = 'mexico';
