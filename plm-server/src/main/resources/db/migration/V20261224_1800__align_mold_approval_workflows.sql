create table if not exists plm_mold_approval_cc_recipient (
    cc_id bigserial primary key,
    instance_id bigint not null references plm_mold_approval_instance(instance_id),
    application_id bigint not null references plm_mold_application(application_id),
    step_no integer not null,
    node_code varchar(96) not null,
    node_name varchar(128) not null,
    recipient_user_id bigint not null references sys_user(user_id),
    created_at timestamptz not null default now(),
    unique(instance_id,step_no,recipient_user_id)
);

create index if not exists ix_plm_mold_approval_cc_user
    on plm_mold_approval_cc_recipient(recipient_user_id,cc_id desc);

insert into plm_system_notification_event(module_key,source_type,event_code,event_name,settings_json)
select 'mold_approval',source_type,'cc','审批抄送',
       '{"system":{"enabled":false,"recipients":[]},"private":{"enabled":false,"recipients":[]},"group":{"enabled":false,"groupIds":[],"atRecipients":[]}}'::jsonb
  from (values('model'),('research')) as sources(source_type)
on conflict(module_key,source_type,event_code) do nothing;

update plm_mold_approval_workflow
   set default_flag=false,updated_at=now(),updated_by='system'
 where source_type in ('model','research')
   and status='published' and default_flag and deleted_flag=0
   and jsonb_array_length(nodes)=2
   and nodes @> '[{"nodeCode":"MOLD_REVIEW"},{"nodeCode":"MOLD_CONFIRM"}]'::jsonb;

create or replace function plm_mold_approval_map_people(names jsonb)
returns jsonb language plpgsql as $$
declare
    person_name text;
    match_count integer;
    matched_user_id bigint;
    user_ids jsonb := '[]'::jsonb;
    unresolved_names jsonb := '[]'::jsonb;
begin
    if jsonb_typeof(names) <> 'array' then
        return jsonb_build_object('userIds',user_ids,'unresolvedNames',unresolved_names);
    end if;
    for person_name in select distinct btrim(value) from jsonb_array_elements_text(names) as listed(value)
                       where btrim(value) <> ''
    loop
        select count(*),min(u.user_id)
          into match_count,matched_user_id
          from sys_user u
         where u.status='active' and u.deleted_flag=0
           and lower(btrim(coalesce(nullif(btrim(u.display_name),''),u.username)))=lower(person_name);
        if match_count=1 then
            user_ids := user_ids || jsonb_build_array(matched_user_id);
        else
            unresolved_names := unresolved_names || jsonb_build_array(person_name);
        end if;
    end loop;
    return jsonb_build_object('userIds',user_ids,'unresolvedNames',unresolved_names);
end;
$$;

create or replace function plm_mold_approval_map_nodes(nodes jsonb)
returns jsonb language plpgsql as $$
declare
    original_node jsonb;
    mapped_node jsonb;
    mapped_branch jsonb;
    mapped_branches jsonb;
    mapped_nodes jsonb := '[]'::jsonb;
begin
    if jsonb_typeof(nodes) <> 'array' then return mapped_nodes; end if;
    for original_node in select value from jsonb_array_elements(nodes)
    loop
        mapped_node := original_node;
        if mapped_node->>'type' in ('approval','cc') then
            mapped_node := (mapped_node - 'assigneeNames') ||
                           plm_mold_approval_map_people(coalesce(mapped_node->'assigneeNames','[]'::jsonb));
        elsif mapped_node->>'type'='condition' then
            mapped_branches := '[]'::jsonb;
            for mapped_branch in select value from jsonb_array_elements(coalesce(mapped_node->'branches','[]'::jsonb))
            loop
                mapped_branch := jsonb_set(mapped_branch,'{nodes}',plm_mold_approval_map_nodes(mapped_branch->'nodes'),true);
                mapped_branches := mapped_branches || jsonb_build_array(mapped_branch);
            end loop;
            mapped_node := jsonb_set(mapped_node,'{branches}',mapped_branches,true);
        end if;
        mapped_nodes := mapped_nodes || jsonb_build_array(mapped_node);
    end loop;
    return mapped_nodes;
end;
$$;

create or replace function plm_mold_approval_node(node_type text,node_code text,node_name text,people text[],properties jsonb default '{}'::jsonb)
returns jsonb language sql immutable as $$
    select jsonb_build_object('type',node_type,'nodeCode',node_code,'nodeName',node_name) ||
           case when node_type in ('approval','cc') then jsonb_build_object('assigneeNames',to_jsonb(coalesce(people,array[]::text[]))) else '{}'::jsonb end ||
           coalesce(properties,'{}'::jsonb)
$$;

with model_workflow as (
    select jsonb_build_array(
        plm_mold_approval_node('approval','MODEL_START_APPROVAL','开模申请初审',array['李俊锋','裴泽洋'],jsonb_build_object('assigneeType','USER','approvalMode','ANY','actions','[]'::jsonb)),
        plm_mold_approval_node('cc','MODEL_START_CC','申请提交后抄送',array['李仲华','周汉军','李俊锋','施鸣坤']),
        plm_mold_approval_node('condition','MODEL_LOCATION_BRANCH','按制造地选择审批分支',null,jsonb_build_object(
            'field','manufacturingLocation','branches',jsonb_build_array(
                jsonb_build_object('value','China','label','China','nodes',jsonb_build_array(
                    plm_mold_approval_node('cc','MODEL_CN_CC','中国制造地抄送',array['负责人','李俊锋','OROZCO.RIVERA.CARLOS.ISAAC','AGUILAR.ORTIZ.BIBIANA.ELIZABETH','MARIO.EDUARDO.GOMEZ.GONZALEZ']),
                    plm_mold_approval_node('approval','MODEL_CN_MARKET','市场审批开模与否',array['周汉琴'],jsonb_build_object('assigneeType','USER','approvalMode','ANY','actions','[]'::jsonb)),
                    plm_mold_approval_node('action','MODEL_CN_CODE_SYNC','开模产品信息编码入库',null,jsonb_build_object('actions',jsonb_build_array('PLM_CODE_FORMALIZE','ERP_MATERIAL_SYNC','CRM_SKU_SYNC'))),
                    plm_mold_approval_node('cc','MODEL_CN_CODE_CC','编码入库后抄送',array['施鸣坤']),
                    plm_mold_approval_node('approval','MODEL_CN_SEND_DRAWING','发送工程图',array['李俊锋'],jsonb_build_object('assigneeType','USER','approvalMode','ANY','actions','[]'::jsonb)),
                    plm_mold_approval_node('approval','MODEL_CN_QUALITY_LOGISTICS','确定模具质量及物流',array['李俊锋'],jsonb_build_object('assigneeType','USER','approvalMode','ANY','actions','[]'::jsonb)),
                    plm_mold_approval_node('approval','MODEL_CN_MX_RECEIPT','墨西哥物流清关及仓库接收确认',array['MENDEZ.TORRES.NELLY'],jsonb_build_object('assigneeType','USER','approvalMode','ANY','actions','[]'::jsonb)),
                    plm_mold_approval_node('approval','MODEL_CN_QR_ENGRAVING','模具刻印二维码',array['Sergio Raul Vargas Gomez','MARCO.CANTILLO'],jsonb_build_object('assigneeType','USER','approvalMode','ANY','actions','[]'::jsonb)),
                    plm_mold_approval_node('approval','MODEL_CN_MOLD_PLAN','注塑做计划装模试模',array['AGUILAR.ORTIZ.BIBIANA.ELIZABETH','OROZCO.RIVERA.CARLOS.ISAAC'],jsonb_build_object('assigneeType','USER','approvalMode','ALL','actions','[]'::jsonb)),
                    plm_mold_approval_node('approval','MODEL_CN_QUALITY_TEST','测试真机及产品品质',array['DAVID VALDEZ VILLAGRAN'],jsonb_build_object('assigneeType','USER','approvalMode','ANY','actions','[]'::jsonb)),
                    plm_mold_approval_node('approval','MODEL_CN_PRODUCTION','生产负责人安排上机生产',array['周汉军'],jsonb_build_object('assigneeType','USER','approvalMode','ANY','actions','[]'::jsonb)),
                    plm_mold_approval_node('approval','MODEL_CN_MARKET_INFO','更新型号表给市场人员',array['李俊锋'],jsonb_build_object('assigneeType','USER','approvalMode','ANY','actions','[]'::jsonb)),
                    plm_mold_approval_node('action','MODEL_CN_MARK_MOLDED','状态更改-ERP',null,jsonb_build_object('actions',jsonb_build_array('CRM_MARK_MOLDED')))
                )),
                jsonb_build_object('value','Mexico','label','Mexico','nodes',jsonb_build_array(
                    plm_mold_approval_node('cc','MODEL_MX_CC','墨西哥制造地抄送',array['国内厂务主管','墨方厂务主管','李俊锋','OROZCO.RIVERA.CARLOS.ISAAC','MARIO.EDUARDO.GOMEZ.GONZALEZ']),
                    plm_mold_approval_node('approval','MODEL_MX_MARKET','市场审批开模与否',array['周汉琴'],jsonb_build_object('assigneeType','USER','approvalMode','ANY','actions','[]'::jsonb)),
                    plm_mold_approval_node('action','MODEL_MX_CODE_SYNC','开模产品信息编码入库',null,jsonb_build_object('actions',jsonb_build_array('PLM_CODE_FORMALIZE','ERP_MATERIAL_SYNC','CRM_SKU_SYNC'))),
                    plm_mold_approval_node('cc','MODEL_MX_CODE_CC','编码入库后抄送',array['施鸣坤']),
                    plm_mold_approval_node('approval','MODEL_MX_SEND_DRAWING','发送工程图',array['李俊锋'],jsonb_build_object('assigneeType','USER','approvalMode','ANY','actions','[]'::jsonb)),
                    plm_mold_approval_node('approval','MODEL_MX_ARRANGE_MOLD','安排生产模具',array['Sergio Raul Vargas Gomez'],jsonb_build_object('assigneeType','USER','approvalMode','ANY','actions','[]'::jsonb)),
                    plm_mold_approval_node('approval','MODEL_MX_QR_ENGRAVING','模具刻印二维码',array['Sergio Raul Vargas Gomez'],jsonb_build_object('assigneeType','USER','approvalMode','ANY','actions','[]'::jsonb)),
                    plm_mold_approval_node('approval','MODEL_MX_TRY_MOLD','试模并装机',array['AGUILAR.ORTIZ.BIBIANA.ELIZABETH'],jsonb_build_object('assigneeType','USER','approvalMode','ANY','actions','[]'::jsonb)),
                    plm_mold_approval_node('approval','MODEL_MX_MOLD_PLAN','注塑做计划装模试模',array['AGUILAR.ORTIZ.BIBIANA.ELIZABETH','OROZCO.RIVERA.CARLOS.ISAAC'],jsonb_build_object('assigneeType','USER','approvalMode','ALL','actions','[]'::jsonb)),
                    plm_mold_approval_node('approval','MODEL_MX_QUALITY_TEST','测试真机及产品品质',array['DAVID VALDEZ VILLAGRAN'],jsonb_build_object('assigneeType','USER','approvalMode','ANY','actions','[]'::jsonb)),
                    plm_mold_approval_node('approval','MODEL_MX_PRODUCTION','生产负责人安排上机生产',array['周汉军'],jsonb_build_object('assigneeType','USER','approvalMode','ANY','actions','[]'::jsonb)),
                    plm_mold_approval_node('approval','MODEL_MX_MARKET_INFO','更新型号表给市场人员',array['李俊锋'],jsonb_build_object('assigneeType','USER','approvalMode','ANY','actions','[]'::jsonb)),
                    plm_mold_approval_node('action','MODEL_MX_MARK_MOLDED','状态更改-ERP',null,jsonb_build_object('actions',jsonb_build_array('CRM_MARK_MOLDED')))
                ))
            ))),
        plm_mold_approval_node('cc','MODEL_FINAL_CC','流程结束抄送',array['彭坤'])
    ) as nodes
)
insert into plm_mold_approval_workflow(source_type,workflow_name,version_no,status,default_flag,nodes,notification_settings,description,created_by,updated_by)
select 'model','型号研发开模审批流程图',
       (select coalesce(max(version_no),0)+1 from plm_mold_approval_workflow where source_type='model' and workflow_name='型号研发开模审批流程图' and deleted_flag=0),
       'draft',false,plm_mold_approval_map_nodes(model_workflow.nodes),'{}'::jsonb,
       '按用户提供的型号研发开模流程图创建。审批人与抄送人依据 PLM 在职账号姓名精确匹配，待配置审批人补齐前保持草稿。','system','system'
  from model_workflow
 where not exists(select 1 from plm_mold_approval_workflow where source_type='model' and workflow_name='型号研发开模审批流程图' and deleted_flag=0);

with research_workflow as (
    select jsonb_build_array(
        plm_mold_approval_node('approval','RESEARCH_V6_START_APPROVAL','开模申请初审',array['李俊锋','裴泽洋'],jsonb_build_object('assigneeType','USER','approvalMode','ANY','actions','[]'::jsonb)),
        plm_mold_approval_node('cc','RESEARCH_V6_START_CC','申请提交后抄送',array['李仲华','周汉军','李俊锋','施鸣坤']),
        plm_mold_approval_node('condition','RESEARCH_V6_LOCATION_BRANCH','按制造地选择审批分支',null,jsonb_build_object(
            'field','manufacturingLocation','branches',jsonb_build_array(
                jsonb_build_object('value','China','label','China','nodes',jsonb_build_array(
                    plm_mold_approval_node('cc','RESEARCH_V6_CN_CC','中国制造地抄送',array['负责人','李俊锋','OROZCO.RIVERA.CARLOS.ISAAC','AGUILAR.ORTIZ.BIBIANA.ELIZABETH','MARIO.EDUARDO.GOMEZ.GONZALEZ']),
                    plm_mold_approval_node('approval','RESEARCH_V6_CN_MARKET','市场审批开模与否',array['周汉琴'],jsonb_build_object('assigneeType','USER','approvalMode','ANY','actions','[]'::jsonb)),
                    plm_mold_approval_node('cc','RESEARCH_V6_CN_MARKET_CC','市场审批后抄送',array['施鸣坤']),
                    plm_mold_approval_node('approval','RESEARCH_V6_CN_SEND_DRAWING','发送工程图',array['李俊锋'],jsonb_build_object('assigneeType','USER','approvalMode','ANY','actions','[]'::jsonb)),
                    plm_mold_approval_node('approval','RESEARCH_V6_CN_QUALITY_LOGISTICS','确定模具质量及物流',array['李俊锋'],jsonb_build_object('assigneeType','USER','approvalMode','ANY','actions','[]'::jsonb)),
                    plm_mold_approval_node('approval','RESEARCH_V6_CN_MX_RECEIPT','墨西哥物流清关及仓库接收确认',array['MENDEZ.TORRES.NELLY'],jsonb_build_object('assigneeType','USER','approvalMode','ANY','actions','[]'::jsonb)),
                    plm_mold_approval_node('approval','RESEARCH_V6_CN_QR_ENGRAVING','模具刻印二维码',array['Sergio Raul Vargas Gomez','MARCO.CANTILLO'],jsonb_build_object('assigneeType','USER','approvalMode','ANY','actions','[]'::jsonb)),
                    plm_mold_approval_node('approval','RESEARCH_V6_CN_MOLD_PLAN','注塑做计划装模试模',array['AGUILAR.ORTIZ.BIBIANA.ELIZABETH','OROZCO.RIVERA.CARLOS.ISAAC'],jsonb_build_object('assigneeType','USER','approvalMode','ALL','actions','[]'::jsonb)),
                    plm_mold_approval_node('approval','RESEARCH_V6_CN_QUALITY_TEST','测试真机及产品品质',array['DAVID VALDEZ VILLAGRAN'],jsonb_build_object('assigneeType','USER','approvalMode','ANY','actions','[]'::jsonb)),
                    plm_mold_approval_node('approval','RESEARCH_V6_CN_PRODUCTION','生产负责人安排上机生产',array['周汉军'],jsonb_build_object('assigneeType','USER','approvalMode','ANY','actions','[]'::jsonb)),
                    plm_mold_approval_node('approval','RESEARCH_V6_CN_MARKET_INFO','更新型号表给市场人员',array['李俊锋'],jsonb_build_object('assigneeType','USER','approvalMode','ANY','actions','[]'::jsonb)),
                    plm_mold_approval_node('action','RESEARCH_V6_CN_MARK_MOLDED','状态更改-ERP',null,jsonb_build_object('actions',jsonb_build_array('CRM_MARK_MOLDED')))
                )),
                jsonb_build_object('value','Mexico','label','Mexico','nodes',jsonb_build_array(
                    plm_mold_approval_node('cc','RESEARCH_V6_MX_CC','墨西哥制造地抄送',array['国内厂务主管','墨方厂务主管','李俊锋','OROZCO.RIVERA.CARLOS.ISAAC','MARIO.EDUARDO.GOMEZ.GONZALEZ']),
                    plm_mold_approval_node('approval','RESEARCH_V6_MX_MARKET','市场审批开模与否',array['周汉琴'],jsonb_build_object('assigneeType','USER','approvalMode','ANY','actions','[]'::jsonb)),
                    plm_mold_approval_node('cc','RESEARCH_V6_MX_MARKET_CC','市场审批后抄送',array['施鸣坤']),
                    plm_mold_approval_node('approval','RESEARCH_V6_MX_SEND_DRAWING','发送工程图',array['李俊锋'],jsonb_build_object('assigneeType','USER','approvalMode','ANY','actions','[]'::jsonb)),
                    plm_mold_approval_node('approval','RESEARCH_V6_MX_ARRANGE_MOLD','安排生产模具',array['Sergio Raul Vargas Gomez'],jsonb_build_object('assigneeType','USER','approvalMode','ANY','actions','[]'::jsonb)),
                    plm_mold_approval_node('approval','RESEARCH_V6_MX_QR_ENGRAVING','模具刻印二维码',array['Sergio Raul Vargas Gomez'],jsonb_build_object('assigneeType','USER','approvalMode','ANY','actions','[]'::jsonb)),
                    plm_mold_approval_node('approval','RESEARCH_V6_MX_TRY_MOLD','试模并装机',array['AGUILAR.ORTIZ.BIBIANA.ELIZABETH'],jsonb_build_object('assigneeType','USER','approvalMode','ANY','actions','[]'::jsonb)),
                    plm_mold_approval_node('approval','RESEARCH_V6_MX_MOLD_PLAN','注塑做计划装模试模',array['AGUILAR.ORTIZ.BIBIANA.ELIZABETH','OROZCO.RIVERA.CARLOS.ISAAC'],jsonb_build_object('assigneeType','USER','approvalMode','ALL','actions','[]'::jsonb)),
                    plm_mold_approval_node('approval','RESEARCH_V6_MX_QUALITY_TEST','测试真机及产品品质',array['DAVID VALDEZ VILLAGRAN'],jsonb_build_object('assigneeType','USER','approvalMode','ANY','actions','[]'::jsonb)),
                    plm_mold_approval_node('approval','RESEARCH_V6_MX_PRODUCTION','生产负责人安排上机生产',array['周汉军'],jsonb_build_object('assigneeType','USER','approvalMode','ANY','actions','[]'::jsonb)),
                    plm_mold_approval_node('approval','RESEARCH_V6_MX_MARKET_INFO','更新型号表给市场人员',array['李俊锋'],jsonb_build_object('assigneeType','USER','approvalMode','ANY','actions','[]'::jsonb)),
                    plm_mold_approval_node('action','RESEARCH_V6_MX_MARK_MOLDED','状态更改-ERP',null,jsonb_build_object('actions',jsonb_build_array('CRM_MARK_MOLDED')))
                ))
            ))),
        plm_mold_approval_node('cc','RESEARCH_V6_FINAL_CC','流程结束抄送',array['彭坤'])
    ) as nodes
)
insert into plm_mold_approval_workflow(source_type,workflow_name,version_no,status,default_flag,nodes,notification_settings,description,created_by,updated_by)
select 'research','新品研发开模审批流程图 V6',
       (select coalesce(max(version_no),0)+1 from plm_mold_approval_workflow where source_type='research' and workflow_name='新品研发开模审批流程图 V6' and deleted_flag=0),
       'draft',false,plm_mold_approval_map_nodes(research_workflow.nodes),'{}'::jsonb,
       '按用户提供的新品研发开模审批 V6 流程图创建，已省略编码入库节点。审批人与抄送人依据 PLM 在职账号姓名精确匹配，待配置审批人补齐前保持草稿。','system','system'
  from research_workflow
 where not exists(select 1 from plm_mold_approval_workflow where source_type='research' and workflow_name='新品研发开模审批流程图 V6' and deleted_flag=0);

drop function plm_mold_approval_map_nodes(jsonb);
drop function plm_mold_approval_node(text,text,text,text[],jsonb);
drop function plm_mold_approval_map_people(jsonb);
