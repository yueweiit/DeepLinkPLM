create table plm_material_group (
    material_group_id bigint primary key, group_code text, display_name text, group_name text,
    group_level int, status text, deleted_flag int default 0
);
create table plm_inventory (
    inventory_id bigint primary key, inventory_code text, inventory_name text, specification text,
    stock_uom text, inventory_type text, material_group_id bigint, lifecycle_status text, deleted_flag int default 0
);
create table plm_finished_product_mapping (mapping_code text);
create table plm_product (
    product_id bigint primary key, parent_product_id bigint, product_type text, product_code text, product_name text,
    product_specific_code text, phone_model_code text, phone_model_member_id bigint,
    finished_product_code text, color_code text, color text, master_data_status text default 'active',
    status text, lock_status text, deleted_flag int default 0
);
create table plm_code_item (
    code_item_id bigint primary key, code_type text, code_value text, code_name text not null,
    status text, deleted_flag int default 0
);
create table plm_phone_brand (id bigint primary key, status text, deleted_flag int default 0);
create table plm_phone_model_member (
    id bigint primary key, brand_id bigint, code_item_id bigint, model_name text, status text, deleted_flag int default 0
);
create table plm_product_mold_code (
    product_mold_code_id bigint primary key, product_id bigint, mold_code text, mold_name text, status text, deleted_flag int default 0
);
create table plm_mold_code_source (mold_code text);
create table plm_process (
    process_id bigint primary key, parent_process_id bigint, process_type text, process_name text, version_no text,
    operation_craft_code text, business_operation_code text, process_param_json jsonb, finished_product_flag boolean,
    status text, deleted_flag int default 0
);
create table plm_product_bom (
    product_bom_id bigint primary key, product_id bigint, version_no text, status text, deleted_flag int default 0
);
create table plm_product_bom_route (
    product_bom_route_id bigint primary key, product_bom_id bigint, product_id bigint, process_id bigint,
    status text, deleted_flag int default 0
);
alter table plm_product_production_color_decision add column code_item_id bigint, add column color_code text;

insert into plm_material_group(material_group_id,group_code,display_name,group_name,group_level,status)
values(10,'A10','聚合物','聚合物',1,'active'),(11,'A11','旧分组','旧分组',1,'inactive');
insert into plm_inventory(inventory_id,inventory_code,inventory_name,specification,stock_uom,inventory_type,material_group_id,lifecycle_status)
values(20,'000058','TPU原料','黑色','kg','material',10,'active'),
      (21,'000059','旧料','旧规格','kg','material',10,'inactive'),
      (22,'NBA4030J018501','共模成品映射','','个','finished',10,'active'),
      (23,'MBA10','模具目录前缀','','个','material',10,'active'),
      (24,'LLT10','历史来源目录前缀','','个','material',10,'active');
insert into plm_finished_product_mapping values('NBA4030J018501');
insert into plm_product(product_id,parent_product_id,product_type,product_code,product_name,product_specific_code,
    phone_model_code,phone_model_member_id,finished_product_code,color_code,color,status)
values(1,null,'product_line','NBA4030','亮甲2.0','BA',null,null,null,null,null,'released'),
      (2,1,'model_variant','VARIANT-1','亮甲2.0 手机A','BA','0185',100,null,null,null,'released'),
      (3,2,'sku','VARIANT-1-01','亮甲成品黑色','BA','0185',100,'NBA4030018501','01','黑色','released'),
      (4,2,'sku','VARIANT-1-02','草稿','BA','0185',100,'NBA4030018502','02','红色','draft'),
      (5,2,'sku','VARIANT-1-03','错误基准机','BA','0185',100,'NBA4030112103','03','蓝色','released');
insert into plm_phone_brand(id,status) values(7,'enabled');
insert into plm_code_item(code_item_id,code_type,code_value,code_name,status)
values(50,'phone_model','0185','SM A17 5G','enabled'),(51,'color','01','黑色','enabled');
insert into plm_phone_model_member(id,brand_id,code_item_id,model_name,status) values(100,7,50,'手机A','enabled');
insert into plm_product_mold_code(product_mold_code_id,product_id,mold_code,mold_name,status)
values(70,1,'MBA100185','历史模具','active'),(71,1,'MBA10J0185','精孔模具','active'),(72,1,'MBA10','目录','active');
insert into plm_mold_code_source values('LLT10');
insert into plm_process(process_id,parent_process_id,process_type,process_name,version_no,operation_craft_code,finished_product_flag,status)
values(30,null,'routing','路线','V1',null,false,'confirmed'),
      (31,30,'operation','注塑','V1','1020',false,'confirmed'),
      (32,30,'operation','组装','V1','4030',true,'confirmed');
update plm_process set business_operation_code='NBA10200185' where process_id=31;
insert into plm_product_bom(product_bom_id,product_id,version_no,status) values(60,2,'V1','released');
insert into plm_product_bom_route(product_bom_route_id,product_bom_id,product_id,process_id,status)
values(61,60,2,30,'active');
insert into plm_product_bom_route_formal_selection(product_id,product_bom_id,product_bom_route_id,process_id,
    bom_version_no,selection_batch_no,confirmed_at,confirmed_by)
values(2,60,61,30,'V1','formal',now(),'fixture');
insert into plm_process_production_operation_selection(process_production_operation_selection_id,product_id,product_bom_route_id,
    process_id,operation_process_id,route_version_no,selection_batch_no,confirmed_at,confirmed_by)
values(40,2,61,30,31,'V1','formal',now(),'fixture'),(41,2,61,30,32,'V1','formal',now(),'fixture');
insert into plm_product_production_color_decision(product_production_color_decision_id,product_id,color_name,product_bom_id,
    product_bom_route_id,decision_batch_no,confirmed_at,confirmed_by,code_item_id,color_code)
values(90,2,'黑色',60,61,'formal',now(),'fixture',51,'01');
