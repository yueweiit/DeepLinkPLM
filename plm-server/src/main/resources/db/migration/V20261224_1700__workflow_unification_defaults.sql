-- 初始化两条独立的开模审批默认流程。
-- 只在对应来源尚未设置默认流程时写入，管理员已有配置不会被覆盖。
with administrator_role as (
    select r.role_id
      from plm_permission_role r
     where r.name = '管理员'
       and exists (
           select 1
             from plm_permission_role_member m
             join sys_user u on u.user_id = m.user_id
            where m.role_id = r.role_id
              and u.status = 'active'
              and u.deleted_flag = 0
       )
     order by r.role_id
     limit 1
)
insert into plm_mold_approval_workflow(
    source_type, workflow_name, version_no, status, default_flag, nodes,
    notification_settings, description, created_by, updated_by
)
select 'model',
       '型号研发开模审批默认流程',
       (select coalesce(max(version_no), 0) + 1
          from plm_mold_approval_workflow
         where source_type = 'model'
           and workflow_name = '型号研发开模审批默认流程'
           and deleted_flag = 0),
       'published',
       true,
       jsonb_build_array(
           jsonb_build_object(
               'stepNo', 1,
               'nodeCode', 'MOLD_REVIEW',
               'nodeName', '开模申请初审',
               'description', '核对开模申请资料、产品和型号信息',
               'assigneeType', 'ROLE',
               'assigneeId', administrator_role.role_id::text,
               'approvalMode', 'ANY',
               'actions', jsonb_build_array()
           ),
           jsonb_build_object(
               'stepNo', 2,
               'nodeCode', 'MOLD_CONFIRM',
               'nodeName', '开模确认与同步',
               'description', '确认开模结果并执行编码、ERP 和 CRM 同步',
               'assigneeType', 'ROLE',
               'assigneeId', administrator_role.role_id::text,
               'approvalMode', 'ANY',
               'actions', jsonb_build_array(
                   'PLM_CODE_FORMALIZE',
                   'ERP_MATERIAL_SYNC',
                   'CRM_SKU_SYNC',
                   'CRM_MARK_MOLDED'
               )
           )
       ),
       '{}'::jsonb,
       '按历史钉钉开模审批的两级模式初始化，管理员可复制后调整节点和负责人。',
       'system',
       'system'
  from administrator_role
 where not exists (
       select 1
         from plm_mold_approval_workflow
        where source_type = 'model'
          and default_flag
          and status = 'published'
          and deleted_flag = 0
   );

with administrator_role as (
    select r.role_id
      from plm_permission_role r
     where r.name = '管理员'
       and exists (
           select 1
             from plm_permission_role_member m
             join sys_user u on u.user_id = m.user_id
            where m.role_id = r.role_id
              and u.status = 'active'
              and u.deleted_flag = 0
       )
     order by r.role_id
     limit 1
)
insert into plm_mold_approval_workflow(
    source_type, workflow_name, version_no, status, default_flag, nodes,
    notification_settings, description, created_by, updated_by
)
select 'research',
       '新品研发开模审批默认流程',
       (select coalesce(max(version_no), 0) + 1
          from plm_mold_approval_workflow
         where source_type = 'research'
           and workflow_name = '新品研发开模审批默认流程'
           and deleted_flag = 0),
       'published',
       true,
       jsonb_build_array(
           jsonb_build_object(
               'stepNo', 1,
               'nodeCode', 'MOLD_REVIEW',
               'nodeName', '开模申请初审',
               'description', '核对新品研发开模申请资料和项目上下文',
               'assigneeType', 'ROLE',
               'assigneeId', administrator_role.role_id::text,
               'approvalMode', 'ANY',
               'actions', jsonb_build_array()
           ),
           jsonb_build_object(
               'stepNo', 2,
               'nodeCode', 'MOLD_CONFIRM',
               'nodeName', '开模确认与同步',
               'description', '确认开模结果并执行编码、ERP 和 CRM 同步',
               'assigneeType', 'ROLE',
               'assigneeId', administrator_role.role_id::text,
               'approvalMode', 'ANY',
               'actions', jsonb_build_array(
                   'PLM_CODE_FORMALIZE',
                   'ERP_MATERIAL_SYNC',
                   'CRM_SKU_SYNC',
                   'CRM_MARK_MOLDED'
               )
           )
       ),
       '{}'::jsonb,
       '按历史钉钉开模审批的两级模式初始化，管理员可复制后调整节点和负责人。',
       'system',
       'system'
  from administrator_role
 where not exists (
       select 1
         from plm_mold_approval_workflow
        where source_type = 'research'
          and default_flag
          and status = 'published'
          and deleted_flag = 0
   );

create index if not exists ix_plm_notification_unread
    on plm_mold_approval_notification(recipient_user_id, notification_id desc)
    where channel = 'plm' and read_at is null;
