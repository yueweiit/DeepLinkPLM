package com.yuewei.plm.module.pilot;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuewei.plm.common.exception.BusinessException;
import com.yuewei.plm.common.security.CurrentUser;
import com.yuewei.plm.common.security.CurrentUserContext;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** Server identity, explicit actions and object scopes; opt-in preserves legacy users. */
@Service @RequiredArgsConstructor
public class PilotAccessService {
 private final JdbcTemplate jdbc; private final ObjectMapper json;
 public static final Map<String,List<String>> ROLE_PERMISSIONS=Map.of(
  "administrator",List.of("*"),
  "domestic",List.of("partner:view","partner:write","samples:write","customer:view","customer:create","customer:edit","dashboard:view","project:view","product:view","process:view","inventory:view","supplier:view","order:view","production-order:view","collaboration:view","mold-application:create","mold-application:convert","pilot:tasks","schedule:read","schedule:write","schedule:remind","task:processing","task:testing","task:ship","task:arrival","task:acceptance","file:read","documents:write","documents:publish","bom:write","bom:publish","report:view"),
  "finance",List.of("partner:view","customer:view","supplier:view","dashboard:view","project:view","collaboration:view","pilot:tasks","schedule:read","finance:read","finance:write","finance:confirm","finance:export","file:read","report:view"),
  "overseas_sales",List.of("partner:view","partner:listing","partner:delivery","dashboard:view","pilot:tasks","file:read","documents:write"),
  "supplier",List.of("pilot:tasks","task:processing","task:testing","task:ship","file:read"),
  "mexico",List.of("pilot:tasks","task:arrival","task:acceptance","file:read"));
 public record Access(CurrentUser actor,String role,List<String> permissions,boolean allObjects,boolean pilot) {}
 public Access access() {
  return access(com.yuewei.plm.common.security.CurrentUserResolver.resolve(jdbc));
 }
 private Access access(CurrentUser real) {
  List<Map<String,Object>> rows=jdbc.queryForList("select role_code,permissions::text permissions,all_objects from plm_pilot_account where user_id=?",real.userId());
  var r=rows.isEmpty()?Map.<String,Object>of():rows.get(0);boolean admin=real.allPermissions();
  boolean pilot=r.get("role_code")!=null;String role=admin?"administrator":Objects.toString(r.get("role_code"),"legacy");
  List<String> permissions;
  try {permissions=admin?List.of("*"):pilot?json.readValue(Objects.toString(r.get("permissions"),"[]"),new TypeReference<List<String>>(){}):List.of("collaboration:view");}
  catch(Exception e){throw new BusinessException(40103,"账号权限配置无效");}
  return new Access(real,role,List.copyOf(permissions),admin||!pilot||Boolean.TRUE.equals(r.get("all_objects")),pilot);
 }
 public com.yuewei.plm.module.auth.vo.CurrentUserVO userView(CurrentUser claimed) {
  var a=access(com.yuewei.plm.common.security.CurrentUserResolver.resolve(jdbc,claimed));
  var result=com.yuewei.plm.module.auth.vo.CurrentUserVO.from(a.actor());
  result.setPermissions(a.permissions());result.setRoleCode(a.role());
  result.setCanMaintainEngineeringData(canMaintainEngineeringData(a));
  var preferences=jdbc.queryForMap("select department_name,preferred_language from sys_user where user_id=?",a.actor().userId());
  result.setDepartmentName((String)preferences.get("department_name"));
  result.setPreferredLanguage((String)preferences.get("preferred_language"));
  return result;
 }
 public CurrentUser actor(){return access().actor();}
 public long actorId(){return actor().userId();}
 public boolean isPilot(){return access().pilot();}
 public boolean isRestricted(){var a=access();return a.pilot()&&!a.actor().allPermissions();}
 public boolean isExternal(){return Set.of("supplier","mexico").contains(access().role());}
 public boolean hasPermission(String permission){var a=access();return a.actor().allPermissions()||a.permissions().contains(permission);}
 public void requirePermission(String permission){if(!hasPermission(permission)) throw forbidden("没有权限："+permission);}
 public void requireAdministrator(){if(!actor().allPermissions()) throw forbidden("仅管理员可以维护真实账号与授权");}
 public void requirePhoneSelectionRead(){requireDomesticView();if(!hasPermission("partner:view")&&!hasPermission("project:view"))requirePermission("collaboration:view");}
 public void requireDomesticView(){if(isExternal()) throw forbidden("此账号仅可查看已分配的手机任务");}
 public boolean canMaintainEngineeringData(){return canMaintainEngineeringData(access());}
 private boolean canMaintainEngineeringData(Access current){
  var actor=current.actor();
  if(actor.allPermissions())return true;
  if(Set.of("supplier","mexico").contains(current.role())||!current.permissions().contains("collaboration:view"))return false;
  return jdbc.queryForObject("select count(*) from plm_collaboration_assignment where field_group='engineering' and user_id=?",Long.class,actor.userId())>0;
 }
 public CurrentUser requireEngineeringMaintenance(){
  requireDomesticView();requirePermission("collaboration:view");
  if(!canMaintainEngineeringData())throw forbidden("仅工程职责或管理员可维护生产状态与基础资料");return actor();
 }
 public void requireFinanceRead(){requirePermission("finance:read");}
 public void requireFinanceWrite(){requirePermission("finance:write");}
 public void requireFinanceConfirm(){requirePermission("finance:confirm");}
 public void requireFinanceExport(){requirePermission("finance:export");}
 public void requireItem(long id){requireObject("item",id);}
 public void requireMold(long id){requireObject("mold",id);}
 public void requireProduct(long id){requireObject("product",id);}
 public void grantCreatedProduct(long productId){
  jdbc.update("insert into plm_pilot_scope(user_id,entity_type,entity_id) select user_id,'product',? from plm_pilot_account where user_id=? on conflict do nothing",productId,actorId());
 }
 public void requireProcess(long id){requireDomesticView();var rows=jdbc.queryForList("select product_id from plm_process where process_id=? and process_type='routing' and deleted_flag=0",id);if(rows.size()!=1||rows.get(0).get("product_id")==null)throw forbidden("路线不存在或未获授权");requireProduct(((Number)rows.get(0).get("product_id")).longValue());}
 public void requirePartner(long id){requireObject("partner",id);}
 public void requireCustomer(long id){requireObject("customer",id);}
 public void requireSupplierProfile(long id){requireObject("supplier_profile",id);}
 public void requireBom(long id){
  requireDomesticView();if(id<1)throw forbidden("对象授权无效");
  Long product;
  try{product=jdbc.queryForObject("select product_id from plm_product_bom where product_bom_id=? and deleted_flag=0",Long.class,id);}
  catch(org.springframework.dao.EmptyResultDataAccessException missing){throw forbidden("对象不存在或未获授权");}
  if(product==null||product<1)throw forbidden("对象不存在或未获授权");requireProduct(product);
 }
 public void requireFile(long id){
  requirePermission("file:read");requireObject("file",id);
  // An application adopts an exact document revision; its wrapper must never bypass source-object authorization.
  var inherited=jdbc.queryForList("select f.source_file_id,(a.source_snapshot_json->'research'->>'projectId')::bigint as project_id from plm_attachment f left join plm_mold_application a on a.application_id=f.owner_object_id and a.deleted_flag=0 where f.attachment_id=? and f.owner_object_type='MoldApplication' and f.source_file_id like 'research-file:%' and f.deleted_flag=0",id);
  if(!inherited.isEmpty()){
   var row=inherited.get(0);if(!(row.get("project_id") instanceof Number project))throw forbidden("来源项目不存在或未获授权");
   requirePermission("project:view");requireProduct(project.longValue());
   long source=Long.parseLong(row.get("source_file_id").toString().substring("research-file:".length()));
   var original=jdbc.queryForList("select owner_object_type from plm_attachment where attachment_id=? and deleted_flag=0",source);
   if(source==id||original.size()!=1||"MoldApplication".equals(original.get(0).get("owner_object_type")))throw forbidden("来源附件不存在或关联无效");
   requireFile(source);
  }
 }
 private void requireObject(String type,long id){
  if(id<1) throw forbidden("对象授权无效");
  String table=switch(type){case "item"->"plm_collaboration_item";case "mold"->"plm_collaboration_mold_set";case "product"->"plm_product";case "file"->"plm_attachment";case "partner"->"plm_partner_record";case "customer"->"plm_customer";case "supplier_profile"->"plm_supplier_profile";default->throw new IllegalArgumentException("entityType");};
  String pk=switch(type){case "item"->"item_id";case "mold"->"mold_set_id";case "product"->"product_id";case "partner"->"record_id";case "customer"->"customer_id";case "supplier_profile"->"supplier_id";default->"attachment_id";};
  Long count=jdbc.queryForObject("select count(*) from "+table+" o where o."+pk+"=? and o.deleted_flag=0 and ("+visibleSqlClause(type,"o."+pk)+")",Long.class,id);
  if(count==null||count==0) throw forbidden("对象不存在或未获授权");
 }
 /** idExpression must be a trusted code-owned SQL identifier, never request input. */
 public String visibleSqlClause(String entityType,String idExpression){
  if(!idExpression.matches("[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)?")) throw new IllegalArgumentException("unsafe SQL identifier");
  var a=access();String money=entityType.equals("file")&&!hasPermission("finance:read")?"not exists(select 1 from plm_partner_file pf where pf.attachment_id="+idExpression+" and pf.purpose='financial')":"true";
  if(entityType.equals("file")&&!hasPermission("finance:read")&&!canMaintainEngineeringData())money+=" and not exists(select 1 from plm_partner_file pc where pc.attachment_id="+idExpression+" and pc.purpose='cooperation_cost')";
  if(a.allObjects()) return money;
  return "("+scopeClause(entityType,idExpression,a.actor().userId())+") and ("+money+")";
 }
 private String scopeClause(String entityType,String idExpression,long uid){
  String direct="exists(select 1 from plm_pilot_scope ps where ps.user_id="+uid+" and ps.entity_type='"+entityType+"' and ps.entity_id="+idExpression+")";
  return switch(entityType){
   case "file" -> "("+direct+" or exists(select 1 from plm_partner_file pf where pf.attachment_id="+idExpression+" and ("+scopeClause("partner","pf.record_id",uid)+")))";
   case "partner" -> "("+direct+" or exists(select 1 from plm_partner_record _psource where _psource.record_id="+idExpression+" and _psource.source_project_id is not null and ("+scopeClause("product","_psource.source_project_id",uid)+")))";
   case "customer" -> "("+direct+" or exists(select 1 from plm_partner_record pr where pr.customer_id="+idExpression+" and ("+scopeClause("partner","pr.record_id",uid)+")))";
   case "supplier_profile" -> direct;
   case "item" -> "("+direct+" or exists(select 1 from plm_collaboration_mold_set ss join plm_pilot_scope ps on ps.entity_type='mold' and ps.entity_id=ss.mold_set_id and ps.user_id="+uid+" where ss.item_id="+idExpression+" and ss.deleted_flag=0) or exists(select 1 from plm_collaboration_item si join plm_pilot_scope ps on ps.entity_type='product' and ps.user_id="+uid+" and (ps.entity_id=si.product_line_id or exists(select 1 from plm_collaboration_item_project ip where ip.item_id=si.item_id and ip.project_id=ps.entity_id)) where si.item_id="+idExpression+"))";
   case "mold" -> "("+direct+" or exists(select 1 from plm_collaboration_mold_set si where si.mold_set_id="+idExpression+" and si.deleted_flag=0 and (exists(select 1 from plm_pilot_scope ps where ps.entity_type='item' and ps.entity_id=si.item_id and ps.user_id="+uid+") or exists(select 1 from plm_collaboration_item ci join plm_pilot_scope ps on ps.entity_type='product' and ps.user_id="+uid+" and (ps.entity_id=ci.product_line_id or exists(select 1 from plm_collaboration_item_project ip where ip.item_id=ci.item_id and ip.project_id=ps.entity_id)) where ci.item_id=si.item_id))))";
   case "product" -> "("+direct+" or exists(select 1 from plm_collaboration_item_project ip join plm_pilot_scope ps on ps.entity_type='item' and ps.entity_id=ip.item_id and ps.user_id="+uid+" where ip.project_id="+idExpression+"))";
   default -> throw new IllegalArgumentException("entityType");};
 }
 private static BusinessException forbidden(String message){return new BusinessException(40103,message);}
}
