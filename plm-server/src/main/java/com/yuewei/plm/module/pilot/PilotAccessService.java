package com.yuewei.plm.module.pilot;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuewei.plm.common.exception.BusinessException;
import com.yuewei.plm.common.security.CurrentUser;
import com.yuewei.plm.common.security.CurrentUserContext;
import com.yuewei.plm.common.security.CurrentUserResolver;
import java.util.*;
import java.util.function.Function;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import static com.yuewei.plm.module.pilot.RolePermission.Grant;

/** Resolves role actions and their object scopes for the current request. */
@Service @RequiredArgsConstructor
public class PilotAccessService {
 private final JdbcTemplate jdbc; private final ObjectMapper json;
 @Autowired(required=false) private RolePermissionStore roleStore;
 private static final String REQUEST_POLICY = PilotAccessService.class.getName() + ".authorization";
 private static final String ENGINEERING = "responsibility:engineering";
 public record Access(CurrentUser actor,String role,List<String> permissions,boolean allObjects,boolean pilot) {}
 private record Target(String type,long id) {}
 private record Authorization(Access effective, List<Grant> grants,
                              Set<String> required, Set<Target> checked) {
  boolean scoped(){return !effective.actor().allPermissions();}
 }
 public Access access() {
  return authorization().effective();
 }
 private Authorization authorization() {
  var claimed=CurrentUserContext.get().orElseThrow(()->new BusinessException(40101,"请先登录"));
  var attributes=RequestContextHolder.getRequestAttributes();
  if(attributes instanceof ServletRequestAttributes servlet){
   var request=servlet.getRequest();
   if(request.getAttribute(REQUEST_POLICY) instanceof Authorization state
    && state.effective().actor().userId()==claimed.userId())return state;
   var state=authorization(CurrentUserResolver.resolve(jdbc,claimed));
   request.setAttribute(REQUEST_POLICY,state);
   return state;
  }
  return authorization(CurrentUserResolver.resolve(jdbc,claimed));
 }
 private Authorization authorization(CurrentUser real) {
  if(real.allPermissions()){
   return new Authorization(new Access(real,"administrator",List.of("*"),true,false),List.of(),
     new LinkedHashSet<>(),new LinkedHashSet<>());
  }
  var identities=jdbc.queryForList("select role_code from plm_pilot_account where user_id=?",String.class,real.userId());
  boolean pilot=!identities.isEmpty();
  String identity=identities.stream().findFirst().orElse("domestic");
  String type=RolePermissionCatalog.accountType(identity);
  var grants=(roleStore==null?new RolePermissionStore(jdbc,json):roleStore).grants(real.userId(),type);
  var actions=grants.stream().flatMap(grant->grant.role().permissions().stream()).filter(action->!action.equals("*")).distinct().toList();
  boolean allObjects=!grants.isEmpty() && grants.stream().allMatch(grant -> grant.role().dataScope().mode().equals("all")
    && (grant.memberScope()==null || grant.memberScope().mode().equals("all"))
    && grant.role().moduleScopes().values().stream().allMatch(scope -> scope.mode().equals("all")));
  String role=!pilot?"legacy":type.equals("internal")?"domestic":type;
  var result=new Access(real,role,actions,allObjects,pilot);
  return new Authorization(result,grants,new LinkedHashSet<>(),new LinkedHashSet<>());
 }
 public com.yuewei.plm.module.auth.vo.CurrentUserVO userView(CurrentUser claimed) {
  var a=authorization(CurrentUserResolver.resolve(jdbc,claimed)).effective();
  var result=com.yuewei.plm.module.auth.vo.CurrentUserVO.from(a.actor());
  result.setPermissions(a.permissions());result.setRoleCode(a.role());
  result.setCanMaintainEngineeringData(canMaintainEngineeringData(a));
  var preferences = preferences(a.actor().userId());
  result.setDepartmentName((String)preferences.get("department_name"));
  result.setPreferredLanguage((String)preferences.get("preferred_language"));
  result.setPreferredTimeZone(Objects.toString(preferences.get("preferred_time_zone"), defaultTimeZone(a.role())));
  return result;
 }
 private Map<String,Object> preferences(long userId) {
  try {
   return jdbc.queryForMap("select department_name,preferred_language,preferred_time_zone from sys_user where user_id=?", userId);
  } catch (org.springframework.dao.DataAccessException ignored) {
   // Older isolated databases may not have run the time zone migration yet.
   return jdbc.queryForMap("select department_name,preferred_language from sys_user where user_id=?", userId);
  }
 }
 private static String defaultTimeZone(String role) {
  return "mexico".equals(role) ? "America/Mexico_City" : "Asia/Shanghai";
 }
 public CurrentUser actor(){return access().actor();}
 public long actorId(){return actor().userId();}
 public boolean isPilot(){return access().pilot();}
 public boolean isRestricted(){var a=access();return a.pilot()&&!a.actor().allPermissions();}
 public boolean isExternal(){return Set.of("supplier","mexico").contains(access().role());}
 public boolean hasPermission(String permission){var a=access();return a.actor().allPermissions()||a.permissions().contains(permission);}
 public void requirePermission(String permission){
  var state=authorization();
  if(state.effective().actor().allPermissions())return;
  if(!state.effective().permissions().contains(permission))throw forbidden("没有权限："+permission);
  remember(state,permission);
 }
 private void remember(Authorization state,String action){
  if(!state.scoped()||!state.required().add(action))return;
  if(action.endsWith(":view")||action.endsWith(":read")||action.equals("pilot:tasks"))return;
  for(var target:state.checked())if(RolePermissionCatalog.applies(action,target.type())){
   checkObject(target.type(),target.id(),objectClause(state,target.type(),"o."+OBJECT_KEYS.get(target.type())));
  }
 }
 public boolean usesRoleScopes(){return authorization().scoped();}
 public boolean canUseUnscoped(String action){
  var state=authorization();
  if(state.effective().actor().allPermissions())return true;
  return state.grants().stream().anyMatch(g->g.permits(action)&&g.scope(action).mode().equals("all")
      &&(g.memberScope()==null||g.memberScope().mode().equals("all")));
 }
 public void requireUnscoped(String action){
  requirePermission(action);
  if(!canUseUnscoped(action))throw forbidden("此操作需要全部数据范围："+action);
 }
 public void requireAdministrator(){if(!actor().allPermissions()) throw forbidden("仅管理员可以维护真实账号与授权");}
 public void requirePhoneSelectionRead(){requireDomesticView();if(!hasPermission("partner:view")&&!hasPermission("project:view"))requirePermission("collaboration:view");}
 public void requireDomesticView(){if(isExternal()) throw forbidden("此账号仅可查看已分配的手机任务");}
 public boolean canMaintainEngineeringData(){return canMaintainEngineeringData(access());}
 private boolean canMaintainEngineeringData(Access current){
  var actor=current.actor();
  if(actor.allPermissions())return true;
  if(Set.of("supplier","mexico").contains(current.role())||!current.permissions().contains("collaboration:view"))return false;
  var state=CurrentUserContext.get().filter(user->user.userId()==actor.userId()).isPresent()
    ? authorization() : authorization(actor);
  return fieldGroups(state).contains("engineering");
 }
 public Set<String> fieldGroups(){
  var state=authorization();
  return state.effective().actor().allPermissions()?RolePermissionCatalog.RESPONSIBILITIES:fieldGroups(state);
 }
 private Set<String> fieldGroups(Authorization state){
  var groups=new LinkedHashSet<String>();
  state.grants().forEach(grant->groups.addAll(grant.role().responsibilities()));
  return groups;
 }
 public CurrentUser requireEngineeringMaintenance(){
  requireDomesticView();requirePermission("collaboration:view");
  if(!canMaintainEngineeringData())throw forbidden("仅工程职责或管理员可维护生产状态与基础资料");
  var state=authorization();remember(state,ENGINEERING);return state.effective().actor();
 }
 public void requireGlobalEngineeringMaintenance(){
  requireEngineeringMaintenance();
  if(usesRoleScopes()&&!canFillUnscoped("engineering")){
   throw forbidden("全局工程资料需要全部数据范围");
  }
 }
 public boolean canFillUnscoped(String group){
  var state=authorization();
  if(state.effective().actor().allPermissions())return true;
  return state.grants().stream().anyMatch(g->g.permits("collaboration:view")
    &&g.role().responsibilities().contains(group)&&g.scope("collaboration:view").mode().equals("all")
    &&(g.memberScope()==null||g.memberScope().mode().equals("all")));
 }
 public boolean canFill(String group,String entityType,long id){
  var state=authorization();
  if(!state.scoped())return true;
  return matches(entityType,id,groupClause(state,group,entityType,"o."+OBJECT_KEYS.get(entityType),null));
 }
 public boolean canFillFor(String action,String group,String entityType,long id){
  var state=authorization();
  if(!state.scoped())return true;
  return matches(entityType,id,groupClause(state,group,entityType,"o."+OBJECT_KEYS.get(entityType),action));
 }
 public void requireFinanceRead(){requirePermission("finance:read");}
 public void requireFinanceWrite(){requirePermission("finance:write");}
 public void requireFinanceConfirm(){requirePermission("finance:confirm");}
 public void requireFinanceExport(){requirePermission("finance:export");}
 public void requireItem(long id){requireObject("item",id);}
 public void requireMold(long id){requireObject("mold",id);}
 public void requireProduct(long id){requireObject("product",id);}
 public void grantCreatedProduct(long productId){
  jdbc.update("insert into plm_permission_project_member(project_id,user_id) values(?,?) on conflict do nothing",productId,actorId());
 }
 public void requireProcess(long id){requireDomesticView();var rows=jdbc.queryForList("select product_id from plm_process where process_id=? and process_type='routing' and deleted_flag=0",id);if(rows.size()!=1||rows.get(0).get("product_id")==null)throw forbidden("路线不存在或未获授权");requireProduct(((Number)rows.get(0).get("product_id")).longValue());}
 public void requirePartner(long id){requireObject("partner",id);}
 public void requireCustomer(long id){requireObject("customer",id);}
 public void requireSupplierProfile(long id){requireObject("supplier_profile",id);}
 public void requireBom(long id){
  requireProduct(bomProduct(id));
 }
 public void requireReadableBom(long id){
  requireActionOn("bom:view","product",bomProduct(id));
 }
 private long bomProduct(long id){
  requireDomesticView();if(id<1)throw forbidden("对象授权无效");
  Long product;
  try{product=jdbc.queryForObject("select product_id from plm_product_bom where product_bom_id=? and deleted_flag=0",Long.class,id);}
  catch(org.springframework.dao.EmptyResultDataAccessException missing){throw forbidden("对象不存在或未获授权");}
  if(product==null||product<1)throw forbidden("对象不存在或未获授权");return product;
 }
 public void requireFile(long id){
  requirePermission("file:read");requireObject("file",id);
 }
 private static final Map<String,String> OBJECT_TABLES=Map.of(
  "item","plm_collaboration_item","mold","plm_collaboration_mold_set","product","plm_product","file","plm_attachment",
  "partner","plm_partner_record","customer","plm_customer","supplier_profile","plm_supplier_profile","inventory","plm_inventory",
  "material_group","plm_material_group","order","plm_order");
 private static final Map<String,String> OBJECT_KEYS=Map.of(
  "item","item_id","mold","mold_set_id","product","product_id","file","attachment_id","partner","record_id","customer","customer_id",
  "supplier_profile","supplier_id","inventory","inventory_id","material_group","material_group_id","order","order_id");
 public void requireObject(String type,long id){
  var state=authorization();
  checkObject(type,id,visibleSqlClause(type,"o."+OBJECT_KEYS.get(type)));
  if(state.scoped())state.checked().add(new Target(type,id));
 }
 public boolean canAccessObject(String action,String type,long id){
  var state=authorization();
  if(!state.effective().actor().allPermissions()&&!state.effective().permissions().contains(action))return false;
  return matches(type,id,visibleSqlClauseFor(action,type,"o."+OBJECT_KEYS.get(type)));
 }
 public void requireActionOn(String action,String type,long id){
  if(!canAccessObject(action,type,id))throw forbidden("当前对象没有对应的操作权限："+action);
 }
 private void checkObject(String type,long id,String scope){
  if(!matches(type,id,scope))throw forbidden("对象不存在或未获授权");
 }
 private boolean matches(String type,long id,String scope){
  if(id<1||"false".equals(scope))return false;
  String table=Objects.requireNonNull(OBJECT_TABLES.get(type));
  String pk=OBJECT_KEYS.get(type);
  Long count=jdbc.queryForObject("select count(*) from "+table+" o where o."+pk+"=? and o.deleted_flag=0 and ("+scope+")",Long.class,id);
  return count!=null&&count>0;
 }
 /** idExpression must be a trusted code-owned SQL identifier, never request input. */
 public String visibleSqlClause(String entityType,String idExpression){
  if(!idExpression.matches("[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)?")) throw new IllegalArgumentException("unsafe SQL identifier");
  var state=authorization();
  return state.scoped()?objectClause(state,entityType,idExpression):"true";
 }
 public String visibleSqlClauseFor(String action,String type,String id){
  if(!id.matches("[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)?"))throw new IllegalArgumentException("unsafe SQL identifier");
  var state=authorization();
  if(!state.scoped())return "true";
  if(type.equals("file")){
   String readable=readableFile(state,id);
   return action.equals("file:read")?readable:and(actionClause(state,action,type,id),readable);
  }
  return actionClause(state,action,type,id);
 }
 private String objectClause(Authorization state,String type,String id){
  boolean file=type.equals("file");
  var required=state.required().stream().filter(action->RolePermissionCatalog.applies(action,type)
    && !(file&&action.equals("file:read"))).toList();
  String visible=required.isEmpty()?(file?"true":defaultRead(state,type,id))
      :and(required.stream().map(action->action.equals(ENGINEERING)?groupClause(state,"engineering",type,id,null)
        :actionClause(state,action,type,id)).toArray(String[]::new));
  return file?and(visible,readableFile(state,id)):visible;
 }
 private String readableFile(Authorization state,String id){
  String visible=fileReadScope(state,id);
  if(visible.equals("false"))return visible;
  return and(visible,RoleScopeSql.adoptedResearchSource(id,
    project->actionClause(state,"project:view","product",project),original->fileReadScope(state,original)));
 }
 private String fileReadScope(Authorization state,String id){
  String visible=actionClause(state,"file:read","file",id);
  if(visible.equals("false"))return visible;
  String finance=actionClause(state,"finance:read","file",id);
  return and(visible,
   RoleScopeSql.or("not exists(select 1 from plm_partner_file pf where pf.attachment_id="+id
     +" and pf.purpose='financial')",finance),
   RoleScopeSql.or("not exists(select 1 from plm_partner_file pc where pc.attachment_id="+id
     +" and pc.purpose='cooperation_cost')",finance,groupClause(state,"engineering","file",id,null)));
 }
 private String defaultRead(Authorization state,String type,String id){
  return RoleScopeSql.or(RolePermissionCatalog.readActions(type).stream()
    .map(action->actionClause(state,action,type,id)).toArray(String[]::new));
 }
 private String actionClause(Authorization state,String action,String type,String id){
  List<String> allowed=new ArrayList<>();
  long userId=state.effective().actor().userId();
  for(var grant:state.grants())if(grant.permits(action)){
   Function<String,String> project=source->defaultRead(state,"product",source);
   allowed.add(and(RoleScopeSql.clause(grant.scope(action),userId,type,id,project),
    grant.memberScope()==null?"true":RoleScopeSql.clause(grant.memberScope(),userId,type,id,project)));
  }
  return RoleScopeSql.or(allowed.toArray(String[]::new));
 }
 private String groupClause(Authorization state,String group,String type,String id,String permission){
  List<String> allowed=new ArrayList<>();
  for(var grant:state.grants())if(grant.role().responsibilities().contains(group)){
   var actions=permission!=null ? List.of(permission) : RolePermissionCatalog.EXTERNAL_TYPES.contains(grant.role().accountType())
       ?state.required().stream().filter(action->action.startsWith("task:")).toList()
       :List.of(state.required().contains("schedule:write")?"schedule:write":"collaboration:view");
   for(String action:actions)if(grant.permits(action)){
    long userId=state.effective().actor().userId();
    allowed.add(and(RoleScopeSql.clause(grant.scope(action),userId,type,id),
     grant.memberScope()==null?"true":RoleScopeSql.clause(grant.memberScope(),userId,type,id)));
   }
  }
  return RoleScopeSql.or(allowed.toArray(String[]::new));
 }
 private static String and(String... values){
  var clauses=Arrays.stream(values).filter(value->!value.equals("true")).distinct().toList();
  if(clauses.isEmpty())return "true";
  if(clauses.contains("false"))return "false";
  return clauses.size()==1?clauses.get(0):"("+String.join(" and ",clauses)+")";
 }
 private static BusinessException forbidden(String message){return new BusinessException(40103,message);}
}
