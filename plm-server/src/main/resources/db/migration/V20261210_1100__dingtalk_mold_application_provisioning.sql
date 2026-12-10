-- Only approvals tied to an exact PLM code reservation may enter automatic
-- provisioning. Older DingTalk approvals remain manual history.
alter table plm_mold_application
    add column if not exists dingtalk_code_request_id varchar(128),
    add column if not exists dingtalk_auto_provision boolean not null default false;

create index if not exists ix_mold_application_dingtalk_provision
    on plm_mold_application(dingtalk_auto_provision, approval_granted, provisioning_status)
    where source_system='dingtalk' and deleted_flag=0;

create index if not exists ix_mold_code_reservation_request_application
    on plm_mold_code_reservation(request_id, application_id);
