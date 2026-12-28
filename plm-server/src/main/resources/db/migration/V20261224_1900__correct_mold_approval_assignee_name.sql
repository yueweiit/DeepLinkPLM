create or replace function plm_mold_approval_correct_initial_assignee(nodes jsonb)
returns jsonb language plpgsql as $$
declare
    original_node jsonb;
    mapped_node jsonb;
    mapped_nodes jsonb := '[]'::jsonb;
    mapped_user_ids jsonb;
    mapped_unresolved_names jsonb;
    match_count integer;
    matched_user_id bigint;
begin
    if jsonb_typeof(nodes) <> 'array' then return coalesce(nodes,'[]'::jsonb); end if;
    for original_node in select value from jsonb_array_elements(nodes)
    loop
        mapped_node := original_node;
        if original_node->>'nodeCode' in ('MODEL_START_APPROVAL','RESEARCH_V6_START_APPROVAL') then
            select count(*),min(u.user_id)
              into match_count,matched_user_id
              from sys_user u
             where u.status='active' and u.deleted_flag=0
               and lower(btrim(coalesce(nullif(btrim(u.display_name),''),u.username)))=lower('翟泽洋');

            select coalesce(jsonb_agg(assigned.user_id order by assigned.user_id),'[]'::jsonb)
              into mapped_user_ids
              from (
                  select distinct listed_ids.value as user_id
                    from jsonb_array_elements(
                           case when jsonb_typeof(original_node->'userIds')='array'
                                then original_node->'userIds' else '[]'::jsonb end
                         ) as listed_ids(value)
                   where jsonb_typeof(listed_ids.value)='number'
                     and not exists (
                         select 1 from sys_user old_user
                          where old_user.user_id::text=listed_ids.value #>> '{}'
                            and lower(btrim(coalesce(nullif(btrim(old_user.display_name),''),old_user.username)))=lower('裴泽洋')
                     )
                  union
                  select to_jsonb(matched_user_id) where match_count=1
              ) assigned;

            select coalesce(jsonb_agg(to_jsonb(names.person_name) order by names.person_name),'[]'::jsonb)
              into mapped_unresolved_names
              from (
                  select distinct case when btrim(value) in ('裴泽洋','翟泽洋') then null else btrim(value) end as person_name
                    from jsonb_array_elements_text(
                           case when jsonb_typeof(original_node->'unresolvedNames')='array'
                                then original_node->'unresolvedNames' else '[]'::jsonb end
                         ) as existing(value)
                  union
                  select '翟泽洋' where match_count<>1
              ) names
             where names.person_name is not null;

            mapped_node := jsonb_set(original_node,'{userIds}',mapped_user_ids,true);
            mapped_node := jsonb_set(mapped_node,'{unresolvedNames}',mapped_unresolved_names,true);
        end if;
        mapped_nodes := mapped_nodes || jsonb_build_array(mapped_node);
    end loop;
    return mapped_nodes;
end;
$$;

update plm_mold_approval_workflow workflow
   set nodes=plm_mold_approval_correct_initial_assignee(workflow.nodes),
       updated_at=now(),
       updated_by='system'
 where workflow.deleted_flag=0
   and workflow.status='draft'
   and (
       (workflow.source_type='model' and workflow.workflow_name='型号研发开模审批流程图')
       or (workflow.source_type='research' and workflow.workflow_name='新品研发开模审批流程图 V6')
   )
   and (
       workflow.nodes @> '[{"nodeCode":"MODEL_START_APPROVAL"}]'::jsonb
       or workflow.nodes @> '[{"nodeCode":"RESEARCH_V6_START_APPROVAL"}]'::jsonb
   );

drop function plm_mold_approval_correct_initial_assignee(jsonb);
