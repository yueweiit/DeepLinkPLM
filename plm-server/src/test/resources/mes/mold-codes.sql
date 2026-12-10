-- Synthetic subset of the PLM tables read by the MES catalog and its service account check.
create table plm_product (
    product_id bigint primary key, parent_product_id bigint, product_type text, product_specific_code text,
    product_code text, product_name text, master_data_status text default 'active', deleted_flag int default 0
);
create table plm_product_mold_code (
    product_mold_code_id bigint primary key, product_id bigint, mold_code text, status text default 'active', deleted_flag int default 0
);
create table plm_collaboration_item (
    item_id bigint primary key, product_line_id bigint, engraved_code text, master_data_status text default 'active', deleted_flag int default 0
);
create table plm_collaboration_mold_set (
    mold_set_id bigint primary key, item_id bigint, master_data_status text default 'active', deleted_flag int default 0
);
create table plm_collaboration_mold_part (
    mold_set_id bigint, part_type text, product_mold_code_id bigint, original_mold_code text,
    physical_status text, factory_arrival_date date, acceptance_status text, acceptance_date date, primary key(mold_set_id, part_type)
);
create table plm_mold_application (
    application_id bigint primary key, product_line_id bigint, generated_codes text, status text,
    approval_granted boolean default false, remote_status text, remote_result text, execution_exception_json jsonb,
    previous_application_id bigint, deleted_flag int default 0
);
create table plm_mold_code_source (source_system text, mold_code text, part_type text, source_disabled boolean default false);
create table plm_phone_brand (id bigint primary key, status text default 'enabled');
create table plm_phone_model_member (id bigint primary key, brand_id bigint, code_item_id bigint, model_name text, status text default 'enabled');
create table plm_code_item (
    code_item_id bigint primary key, code_type text default 'phone_model', code_value text, status text default 'enabled', deleted_flag int default 0
);
create table plm_collaboration_phone_set_compatibility (
    item_id bigint, mold_set_id bigint, phone_model_id bigint, pc_confirmed boolean, tpu_confirmed boolean, pc_evidence text, tpu_evidence text
);
create table plm_manufacturing_relation (
    relation_id bigint primary key, product_line_id bigint, item_id bigint, mold_set_id bigint, phone_model_id bigint,
    hole_type text, structure_description text, status text default 'active', version bigint default 1
);
create table plm_mold_share_mapping (
    mapping_id bigint primary key, product_line_id bigint, source_phone_model_id bigint, reference_phone_model_id bigint,
    material_code text, hole_type text, structure_description text, product_mold_code_id bigint,
    manufacturing_relation_id bigint, manufacturing_relation_version bigint, status text default 'active'
);
create table plm_mold_entity_identity (
    entity_id bigint primary key, product_line_id bigint, item_id bigint, mold_set_id bigint, material_code text, hole_type text,
    structure_description text, primary_product_mold_code_id bigint, primary_code text, status text default 'active'
);
create table plm_mold_entity_code_mapping (
    mapping_code_id bigint primary key, entity_id bigint, product_line_id bigint, phone_model_id bigint, material_code text,
    hole_type text, structure_description text, mapping_code text, source_manufacturing_relation_id bigint, status text default 'active'
);
create table sys_user (user_id bigint primary key, status text default 'active', deleted_flag int default 0, all_permissions boolean default false);
create table plm_pilot_account (user_id bigint primary key, role_code text, dingtalk_user_id text);
create table plm_permission_role (
    role_id bigint primary key, account_type text, permissions jsonb, responsibilities jsonb default '[]',
    data_scope jsonb default '{"mode":"all","objects":[]}', module_scopes jsonb default '{}'
);
create table plm_permission_role_member (role_id bigint, user_id bigint, data_scope jsonb);

insert into plm_product(product_id,product_type,product_specific_code,product_code,product_name) values
    (10,'product_line','BA','NBA4030','亮甲 2.0'),(20,'product_line','FA','NFA4020','骑士 1.0');
insert into plm_product_mold_code(product_mold_code_id,product_id,mold_code) values
    (1,10,'MBA10J0185'),(2,10,'MBA20J0185'),(3,10,'MBA101199'),(4,10,'MBD10D0185');
insert into plm_collaboration_item(item_id,product_line_id,engraved_code) values
    (100,10,'MBA10J0185 / MBA20J0185'),(110,10,'MBA101199'),(120,10,'已刻 MBA20H0185，目录 MBA10，别名 X-MBA10H0999');
insert into plm_collaboration_mold_set(mold_set_id,item_id) values (1000,100),(1001,100),(1100,110);
insert into plm_collaboration_mold_part(mold_set_id,part_type,product_mold_code_id,original_mold_code,physical_status) values
    (1000,'TPU',1,'mba10j0185','confirmed'),(1000,'PC',2,'MBA20J0185','confirmed'),
    (1001,'TPU',1,'MBA10J0185','confirmed'),(1100,'TPU',3,'MBA101199','confirmed');
insert into plm_mold_application(application_id,product_line_id,generated_codes,status,approval_granted,remote_result) values
    (1,20,'MFA10D0123'||chr(92)||'nMFA20H0092','approved',true,'agree'),
    (2,10,'MBA10D2222','draft',false,null),
    (3,10,'MBA20H2222','approved',true,'refuse');
insert into plm_mold_code_source(source_system,mold_code,part_type,source_disabled) values
    ('erp','MBA10J0185','TPU',false),('erp','MBA10','TPU',false),('erp','MZZ201999','PC',true),
    ('dingtalk','MBA301199',null,false),('erp','LLT101199','TPU',false);
insert into plm_phone_brand(id) values (1);
insert into plm_code_item(code_item_id,code_value) values (1,'0185'),(2,'0186'),(3,'0187'),(4,'1199'),(5,'0188');
insert into plm_phone_model_member(id,brand_id,code_item_id,model_name) values
    (1,1,1,'示例手机 4G'),(2,1,1,'示例手机 5G'),(3,1,2,'适用机型'),(4,1,3,'历史共模机型'),(5,1,4,'历史基准机型'),(6,1,5,'待确认机型');
insert into plm_collaboration_phone_set_compatibility values
    (100,1000,1,true,true,'已核对','已核对'),(100,1000,3,false,true,null,'已核对'),(100,1000,6,false,false,null,null),
    (100,1001,1,false,true,null,'第二套已核对'),(110,1100,4,false,true,null,'历史已核对');
insert into plm_manufacturing_relation(relation_id,product_line_id,item_id,mold_set_id,phone_model_id,hole_type,structure_description) values
    (1,10,100,1000,1,'precision','结构 A'),(2,10,100,1000,3,'precision','结构 A'),
    (3,10,110,1100,4,'precision','旧版结构'),(4,10,100,1000,6,'precision','结构 A');
insert into plm_mold_share_mapping values (1,10,4,5,'10','precision','旧版结构',3,3,1,'active');
insert into plm_mold_entity_identity values
    (1,10,100,1000,'10','precision','结构 A',1,'MBA10J0185','active'),
    (2,10,100,1000,'20','precision','结构 A',2,'MBA20J0185','active');
insert into plm_mold_entity_code_mapping values
    (1,1,10,3,'10','precision','结构 A','MBA10J0186',1,'active'),
    (2,2,10,3,'20','precision','结构 A','MBA20J0186',1,'active'),
    (3,1,10,6,'10','precision','结构 A','MBA10J0188',1,'active');
insert into sys_user(user_id) values (101),(102),(103);
insert into plm_pilot_account values
    (101,'domestic',null),(102,'domestic',null),(103,'domestic',null);
insert into plm_permission_role(role_id,account_type,permissions,responsibilities) values
    (1,'internal','["product:view","collaboration:view"]','[]'),
    (2,'internal','["product:view","collaboration:view","schedule:write"]','[]'),
    (3,'internal','["product:view","collaboration:view"]','["engineering"]');
insert into plm_permission_role_member(role_id,user_id) values (1,101),(2,102),(3,103);
