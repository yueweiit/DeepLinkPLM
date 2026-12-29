package com.yuewei.plm.module.pilot;
import com.yuewei.plm.common.exception.BusinessException;import com.yuewei.plm.common.security.CurrentUserContext;
import jakarta.servlet.http.*;import java.util.*;import java.util.regex.Pattern;import lombok.RequiredArgsConstructor;import org.springframework.stereotype.Component;import org.springframework.web.servlet.HandlerInterceptor;

/** Central table-driven compatibility boundary. Restricted pilot users fail closed. */
@Component @RequiredArgsConstructor
public class PilotSecurityInterceptor implements HandlerInterceptor {
 private final PilotAccessService access;
 private record ObjectRule(Pattern path,String type,String permission){}
 private static final List<ObjectRule> OBJECTS=List.of(
  new ObjectRule(Pattern.compile("/api/v1/attachments/(\\d+)(?:/.*)?"),"file","file:read"),
  new ObjectRule(Pattern.compile("/api/v1/molds/(\\d+)(?:/.*)?"),"mold","collaboration:view"),
  new ObjectRule(Pattern.compile("/api/v1/collaboration-plans/items/(\\d+)(?:/.*)?"),"item","collaboration:view"),
  new ObjectRule(Pattern.compile("/api/v1/boms/(\\d+)(?:/.*)?"),"bom","bom:view"),
  new ObjectRule(Pattern.compile("/api/v1/process-routes/(\\d+)(?:/.*)?"),"process","process:view"),
  new ObjectRule(Pattern.compile("/api/v1/(?:products|projects)/(\\d+)(?:/.*)?"),"product","project:view"));
 private static final Map<String,String> COLLECTIONS=Map.ofEntries(
  Map.entry("/api/v1/dashboard","dashboard:view"),Map.entry("/api/v1/projects","project:view"),Map.entry("/api/v1/products","product:view"),
  Map.entry("/api/v1/bom","product:view"),Map.entry("/api/v1/process","process:view"),Map.entry("/api/v1/inventories","inventory:view"),
  Map.entry("/api/v1/suppliers","supplier:view"),Map.entry("/api/v1/orders","order:view"),Map.entry("/api/v1/production-orders","production-order:view"),
  Map.entry("/api/v1/collaboration-plans","collaboration:view"),Map.entry("/api/v1/molds","collaboration:view"),Map.entry("/api/v1/code-items","product:view"),
  Map.entry("/api/v1/file-center","file:read"),Map.entry("/api/v1/reports","report:view"));
 private static final Set<String> SELF=Set.of("/api/v1/auth/profile","/api/v1/auth/logout","/api/v1/auth/language",
    "/api/v1/auth/time-zone","/api/v1/auth/password","/api/v1/pilot/me");
 @Override public boolean preHandle(HttpServletRequest r,HttpServletResponse response,Object handler){
  if(CurrentUserContext.get().isEmpty())return true;
  var a=access.access();CurrentUserContext.set(a.actor());if(a.actor().allPermissions())return true;
  String path=r.getRequestURI();boolean read=Set.of("GET","HEAD").contains(r.getMethod());
  if(SELF.contains(path))return true;
  if(path.startsWith("/api/v1/pilot/role-permissions/")){access.requirePermission("pilot:admin");return true;}
  if(read&&Set.of("/api/v1/operation-logs","/api/v1/operation-logs/operators").contains(path)){
   access.requirePermission("admin:log");return true;
  }
  if(path.startsWith("/api/v1/import-export/")){access.requirePermission("admin:import");return true;}
  if(path.startsWith("/api/v1/approval-center/")){
   boolean simulation=path.matches("/api/v1/approval-center/mold-workflows/[0-9]+/simulate");
   if(read&&path.equals("/api/v1/approval-center/mold-cc"))return true;
   if(read&&path.matches("/api/v1/approval-center/mold-instances/[0-9]+"))return true;
   return domesticPermission(read||simulation?"approval:view":"approval:write");
  }
  if(r.getMethod().equals("PATCH")&&path.matches("/api/v1/pilot/users/\\d+/language"))return domesticPermission("pilot:admin");
  if(r.getMethod().equals("PATCH")&&path.matches("/api/v1/pilot/users/\\d+/time-zone"))return domesticPermission("pilot:admin");
  if(resource(path,"/api/v1/integrations/crm/mold-schedules")||resource(path,"/api/v1/erp-catalog-sync")
      ||path.equals("/api/v1/pilot-delivery/configuration")||resource(path,"/api/v1/pilot-delivery/tasks")){
   return domesticPermission(read?"integration:view":"integration:write");
  }
  if(path.equals("/api/v1/pilot-delivery/options")||path.matches("/api/v1/pilot-delivery/trials/\\d+(?:/(?:start|review))?")
      ||!read&&path.equals("/api/v1/pilot-delivery/trials"))return domesticPermission("trial:manage");
  if(read&&path.equals("/api/v1/pilot-delivery/trials")&&access.hasPermission("trial:manage"))return true;
  if(resource(path,"/api/v1/crm-product-sync")){
   access.requireDomesticView();
   if(read){if(!access.hasPermission("project:view"))access.requirePermission("collaboration:view");}
   else access.requirePermission("product:write");
   return true;
  }
  boolean cost=path.contains("cost-summary")||path.contains("cost-items")||path.contains("/costs/")||path.endsWith("/costs")||path.startsWith("/api/v1/cost");
  if(cost)access.requirePermission(financeAction(path,read));
  boolean scoped=access.usesRoleScopes();
  if(path.matches("/api/v1/projects/[0-9]+/permissions/(?:members|member-options)")){
   access.requireDomesticView();access.requirePermission("project:view");
   access.requireProduct(Long.parseLong(path.split("/")[4]));
   return true;
  }
  // Master data is a global dictionary for authorized domestic readers. Writes always
  // require the existing engineering responsibility, including non-pilot accounts.
  if(path.equals("/api/v1/code-items")||path.startsWith("/api/v1/code-items/")){
   access.requireDomesticView();
   if(read){if(!access.hasPermission("product:view"))access.requirePermission("collaboration:view");}
   else{access.requirePermission("product:write");access.requireGlobalEngineeringMaintenance();}
   return true;
  }
  if((path.equals("/api/v1/inventories")||path.startsWith("/api/v1/inventories/"))&&!path.startsWith("/api/v1/inventories/suppliers")){
   access.requireDomesticView();access.requirePermission("inventory:view");
   if(!read){access.requirePermission("inventory:write");access.requireEngineeringMaintenance();}
   return true;
  }
  if(path.equals("/api/v1/products/master-data")||path.startsWith("/api/v1/products/master-data/")){
   access.requireDomesticView();access.requirePermission("product:view");
   if(!read){access.requirePermission("product:write");access.requireEngineeringMaintenance();}
   return true;
  }
  if(path.matches("/api/v1/products/\\d+/master-data-(?:references|actions/[^/]+)")){
   access.requireDomesticView();access.requirePermission("product:view");
   if(!read){access.requirePermission("product:write");access.requireEngineeringMaintenance();}
   return true; // Service enforces object scope and permits an identical tombstone retry.
  }
  if(path.matches("/api/v1/molds/\\d+/(?:references|actions/[^/]+)")){
   access.requireDomesticView();access.requirePermission("collaboration:view");
   if(!read){access.requirePermission("mold:write");access.requireEngineeringMaintenance();}
   return true;
  }
  if(!read&&(path.equals("/api/v1/products")||path.matches("/api/v1/products/\\d+(?:/basic-info)?"))){
   access.requireDomesticView();access.requirePermission("project:write");
   if(!path.equals("/api/v1/products"))access.requireProduct(Long.parseLong(path.split("/")[4]));
   return true;
  }
  if(read && path.matches("/api/v1/process-library(?:/products|/[0-9]+)?")
      || "POST".equals(r.getMethod()) && path.matches("/api/v1/process-routes/[0-9]+/common-template")
      || path.matches("/api/v1/products/[0-9]+/boms/engineering-recipes(?:/[0-9]+(?:/confirm)?)?")){
    access.requireEngineeringMaintenance();return true; // Reviewed services enforce product, process and action scope.
  }
  if(read&&path.equals("/api/v1/products/boms/template-directory")){
   access.requireEngineeringMaintenance();access.requirePermission("bom:write");return true;
  }
  if(path.equals("/api/v1/products/boms/refresh-mes")){
   if(!r.getMethod().equals("POST"))throw denied();
   access.requireEngineeringMaintenance();access.requirePermission("bom:write");return true;
  }
  if(path.matches("/api/v1/products/current-catalog/[^/]+/bom-edit") && ("PUT".equals(r.getMethod())||read)){
   access.requireEngineeringMaintenance();access.requirePermission("bom:write");access.requirePermission("project:view");return true;
  }
  if(path.matches("/api/v1/products/current-catalog/[^/]+/bom-confirm") && "POST".equals(r.getMethod())){
   access.requireEngineeringMaintenance();access.requirePermission("bom:publish");return true;
  }
  if(samplePath(path))return sampleBoundary(path,r.getMethod(),a.role());
  if(read&&resource(path,"/api/v1/bom-ledger"))return domesticPermission("bom:view");
  if(read&&path.matches("/api/v1/products/\\d+/bom-summary")){
   access.requireDomesticView();
   access.requireActionOn("bom:view","product",Long.parseLong(path.split("/")[4]));return true;
  }
  if(read&&path.matches("/api/v1/process-routes/\\d+/skus"))return domesticPermission("bom:view");
  if(resource(path,"/api/v1/boms/history")){
   access.requireDomesticView();access.requireUnscoped("bom:write");
   if(path.endsWith("/auto")||path.endsWith("/commit"))access.requireUnscoped("bom:publish");
   access.requireFinanceWrite();
   return true;
  }
  if(read&&path.equals("/api/v1/process-center/snapshot")){
   access.requireDomesticView();access.requireUnscoped("process:view");return true;
  }
  if(path.equals("/api/v1/process-route-templates")&&read)return domesticPermission("process:view");
  if(resource(path,"/api/v1/process-operation-masters")){
   access.requireDomesticView();
   if(read)access.requirePermission("process:view");
   else{access.requireUnscoped("process:write");access.requireGlobalEngineeringMaintenance();}
   return true;
  }
  if(path.matches("/api/v1/projects/\\d+/process-routes")){
   access.requireDomesticView();access.requirePermission(read?"process:view":"process:write");
   access.requireProduct(Long.parseLong(path.split("/")[4]));return true;
  }
  if(path.matches("/api/v1/(?:projects|products)/\\d+/(?:freeze|publish|archive|abandon)")&&!read){
   access.requireDomesticView();access.requirePermission("project:publish");
   access.requireProduct(Long.parseLong(path.split("/")[4]));return true;
  }
  if(resource(path,"/api/v1/mold-share-mappings")||resource(path,"/api/v1/manufacturing-relations")
      ||resource(path,"/api/v1/finished-product-mappings")){
   access.requireDomesticView();access.requirePermission("collaboration:view");
   if(!read&&!path.endsWith("/resolve"))access.requirePermission("mold:write");
   return true;
  }
  if(!read&&path.equals("/api/v1/molds/source-codes/erp-previews"))return domesticPermission("admin:import");
  if(!read&&path.matches("/api/v1/integrations/dingtalk/model-variant-projects/\\d+/ship-mold/trigger")){
   access.requireDomesticView();access.requirePermission("integration:write");access.requirePermission("project:view");
   access.requireProduct(Long.parseLong(path.split("/")[6]));return true;
  }
  if(!read&&path.equals("/api/v1/manufacturing-order-snapshots/preview"))return domesticPermission("project:view");
  if(path.equals("/api/v1/production-metadata/options")&&read){
   access.requireDomesticView();
   if(!access.hasPermission("bom:view")&&!access.hasPermission("project:view"))access.requirePermission("product:view");
   return true;
  }
  if(path.equals("/api/v1/products/production-status/batch")&&!read){
   access.requireDomesticView();access.requirePermission("product:write");access.requireEngineeringMaintenance();return true;
  }
  if(path.matches("/api/v1/collaboration-plans/(?:imports/[^/]+/(?:preview|commit)|templates/[^/]+|brands/initialise)")){
   return domesticPermission("admin:import");
  }
  if(scoped&&read){
   if(path.matches("/api/v1/workbench/home/(?:summary|projects|tasks|approvals|exceptions)")){
    access.requirePermission("dashboard:view");return true;
   }
   if(Set.of("/api/v1/workbench/projects","/api/v1/workbench/projects/in-progress","/api/v1/projects").contains(path)){
    access.requireDomesticView();access.requirePermission("project:view");return true;
   }
   if(path.equals("/api/v1/orders")){
    access.requireDomesticView();access.requirePermission("order:view");return true;
   }
   if(Set.of("/api/v1/file-center","/api/v1/file-center/attachments").contains(path)){
    access.requireDomesticView();access.requirePermission("file:read");return true;
   }
  }
  if(scoped&&(read&&(path.equals("/api/v1/boms/import/template")||path.matches("/api/v1/boms/import/[^/]+/errors"))
      ||r.getMethod().equals("POST")&&path.matches("/api/v1/boms/import/[^/]+/commit"))){
   access.requireDomesticView();access.requirePermission("bom:write");return true;
  }
  if(path.equals("/api/v1/master-data/status")&&read){
   access.requireDomesticView();
   if(!access.hasPermission("bom:view")&&!access.hasPermission("process:view")&&!access.hasPermission("product:view"))
    access.requirePermission("collaboration:view");
   return true;
  }
  if(path.startsWith("/api/v1/master-data/"))return domesticPermission("admin:import");
  if(read&&path.matches("/api/v1/products/current-catalog/(?:bom-products|bom-groups|[^/]+/bom-(?:scope|details))"))
   return domesticPermission("bom:view");
  if(path.equals("/api/v1/products/current-catalog")||path.startsWith("/api/v1/products/current-catalog/")){access.requireDomesticView();if(!read)throw denied();if(!access.hasPermission("product:view"))access.requirePermission("collaboration:view");return true;}
  if(read&&path.matches("/api/v1/process-routes/\\d+/graph")){access.requireDomesticView();access.requirePermission("process:view");return true;}
  if(read&&Set.of("/api/v1/process-routes/current","/api/v1/process-route-templates").contains(path)){access.requireDomesticView();access.requirePermission("process:view");return true;}
  if(path.startsWith("/api/v1/partner-products")||path.startsWith("/api/v1/partner-sales")||path.startsWith("/api/v1/samples")||path.startsWith("/api/v1/partner-options")||path.equals("/api/v1/partner-selections")||path.startsWith("/api/v1/partner-selections/")){access.requireDomesticView();access.requirePermission("partner:view");return true;}
  if(path.equals("/api/v1/partner-catalog")||path.startsWith("/api/v1/partner-catalog/")){access.requireDomesticView();access.requirePermission("partner:view");return true;}
  if(r.getMethod().equals("GET")&&path.equals("/api/v1/market-watch/config")){
   access.requireDomesticView();if(!access.hasPermission("market-watch:view"))access.requirePermission("collaboration:view");return true;
  }
  if(path.matches("/api/v1/market-watch/(?:health|summary|items(?:/(?:bulk|[^/]+(?:/[^/]+(?:/phone-model)?)?))?|refresh|prices/refresh|reconcile-preview|reconcile|phones/\\d+/mold-plan|export\\.csv)")){
   access.requireDomesticView();
   access.requirePermission(path.endsWith("/export.csv")?"market-watch:export":read?"market-watch:view":"market-watch:write");
   return true;
  }
  if(path.startsWith("/api/v1/partner-operations/")){access.requireDomesticView();access.requirePermission("partner:view");return true;}
  if(path.startsWith("/api/v1/customers")){access.requireDomesticView();access.requirePermission("customer:view");return true;}
  if(path.startsWith("/api/v1/inventories/suppliers")){access.requireDomesticView();access.requirePermission(read||path.endsWith("/resolve")?"supplier:view":"supplier:write");return true;}
  if(path.equals("/api/v1/product-research/workflow-templates")||path.startsWith("/api/v1/product-research/workflow-templates/")){
   boolean simulation=path.matches("/api/v1/product-research/workflow-templates/[0-9]+/simulate");
   if(simulation)return domesticPermission("approval:view");
   access.requireDomesticView();
   if(read){if(!access.hasPermission("approval:view"))access.requirePermission("project:view");}
   else access.requirePermission("approval:write");
   return true;
  }
  if(path.equals("/api/v1/product-research")||path.startsWith("/api/v1/product-research/")){
   access.requireDomesticView();
   boolean readiness=r.getMethod().equals("POST")&&path.matches("/api/v1/product-research/[0-9]+/(design|stage)-readiness");
   access.requirePermission(read||readiness?"project:view":"project:write");
   return true;
  }
  if(path.equals("/api/v1/mold-sales")||path.startsWith("/api/v1/mold-sales/")){access.requireDomesticView();access.requirePermission("collaboration:view");return true;}
  if(path.startsWith("/api/v1/mold-applications")){access.requirePermission("collaboration:view");return true;}
  if(read&&path.equals("/api/v1/file-center/photo-albums")){access.requireDomesticView();access.requirePermission("file:read");return true;}
  if(path.startsWith("/api/v1/file-center/documents")||Set.of("/api/v1/file-center/reference-options","/api/v1/file-center/reference-options/page","/api/v1/file-center/reference-options/phones").contains(path)||path.equals("/api/v1/file-center/project-nodes")){access.requireDomesticView();access.requirePermission(read?"file:read":"documents:write");return true;}
  if(path.startsWith("/api/v1/pilot/tasks")){access.requirePermission("pilot:tasks");return true;}
  if(path.equals("/api/v1/notifications")||path.equals("/api/v1/notifications/unread-count")||path.matches("/api/v1/notifications/[0-9]+/read"))return true;
  if(path.equals("/api/v1/system/notifications/settings")
      ||path.equals("/api/v1/system/notifications/dingtalk/test-private")
      ||path.matches("/api/v1/system/notifications/dingtalk/groups/[0-9]+/test")
      ||path.equals("/api/v1/system/notifications/deliveries")
      ||path.matches("/api/v1/system/notifications/deliveries/[0-9]+/retry")){
   access.requireAdministrator();return true;
  }
  if(path.startsWith("/api/v1/pilot/")||path.startsWith("/api/v1/system/")){access.requireAdministrator();return true;}
  if(access.isExternal()){
   for(var rule:OBJECTS){var m=rule.path().matcher(path);if(m.matches()&&rule.type().equals("file")&&read){access.requireFile(Long.parseLong(m.group(1)));return true;}}
   throw denied();
  }
  if(path.startsWith("/api/v1/pilot-delivery/")){
   if(!read)throw denied();
   access.requirePermission(path.contains("export")?"finance:export":"report:view");return true;
  }
  if(path.startsWith("/api/v1/development")){access.requirePermission(financeAction(path,read));return true;}
  if(path.startsWith("/api/v1/collaboration-plans/schedules")||scoped&&path.startsWith("/api/v1/mold-schedules")){access.requirePermission(path.endsWith("/remind")?"schedule:remind":read?"schedule:read":"schedule:write");return true;}
  if(read&&path.matches("/api/v1/molds/reference-data/phone-models/[0-9]+/project-code")){
   access.requirePhoneSelectionRead();return true;
  }
  if(read&&Set.of("/api/v1/molds/reference-data/phone-models","/api/v1/molds/reference-data/phone-models/options").contains(path)){access.requirePhoneSelectionRead();return true;}
  // Master detail and reference services enforce their own field and object boundaries.
  if(path.startsWith("/api/v1/molds/reference-data/")||path.startsWith("/api/v1/molds/masters")){
   access.requireDomesticView();access.requirePermission("collaboration:view");
   if(!read){access.requirePermission("mold:write");if(path.startsWith("/api/v1/molds/reference-data/"))access.requireGlobalEngineeringMaintenance();}
   return true;
  }
  // These collections now enforce their object scope inside the shared service/repository.
  if(read&&Set.of("/api/v1/collaboration-plans","/api/v1/collaboration-plans/options","/api/v1/collaboration-plans/project-options","/api/v1/collaboration-plans/mold-code-options","/api/v1/molds","/api/v1/molds/options").contains(path)
    ||!read&&Set.of("/api/v1/collaboration-plans/items","/api/v1/collaboration-plans/batch-save","/api/v1/molds","/api/v1/molds/batch-save").contains(path)){
   access.requireDomesticView();access.requirePermission("collaboration:view");
   if(!read&&!path.endsWith("/batch-save"))access.requirePermission("mold:write");return true;
  }
  if(path.matches(".*(?:export|templates|download-xlsx).*"))access.requireFinanceExport();
  for(var rule:OBJECTS){var m=rule.path().matcher(path);if(m.matches()){
   boolean product=rule.type().equals("product");
   boolean productBom=product&&path.matches("/api/v1/(?:projects|products)/[0-9]+/(?:boms|test-bom)(?:/.*)?");
   String readAction=productBom?"bom:view":product&&path.startsWith("/api/v1/products/")&&!path.endsWith("/attachments")
      ?"product:view":rule.permission();
   access.requirePermission(readAction);
   if(scoped&&!read&&product&&!cost)access.requirePermission(productBom?(path.endsWith("/confirm")?"bom:publish":"bom:write"):
       path.endsWith("/attachments")?"documents:write":"project:write");
   if(!read&&rule.type().equals("process"))access.requirePermission("process:write");
   if(!read&&Set.of("mold","item").contains(rule.type())&&path.matches(".*/(?:mold-sets|projects|copies|actions/[^/]+)"))
    access.requirePermission("mold:write");
   if(rule.type().equals("file")&&!read)access.requirePermission(path.endsWith("/release")?"documents:publish":"documents:write");
   if(path.contains("/boms")&&!read)access.requirePermission(path.matches(".*/(?:publish|freeze|confirm-current-version|cancel-confirmation)")?"bom:publish":"bom:write");
   long id=Long.parseLong(m.group(1));switch(rule.type()){case "file"->access.requireFile(id);case "mold"->access.requireMold(id);case "item"->access.requireItem(id);case "product"->access.requireProduct(id);case "bom"->access.requireBom(id);case "process"->access.requireProcess(id);default->throw denied();}
   if(!read&&!a.role().equals("domestic")&&!path.contains("cost-items"))throw denied();return true;}}
  if(scoped&&read&&a.role().equals("domestic"))for(var entry:COLLECTIONS.entrySet())if(path.equals(entry.getKey())||path.startsWith(entry.getKey()+"/")){
   access.requireUnscoped(entry.getValue());return true;
  }
  throw denied();
 }
 private static boolean resource(String path,String root){return path.equals(root)||path.startsWith(root+"/");}
 private boolean domesticPermission(String permission){access.requireDomesticView();access.requirePermission(permission);return true;}
 /** These new routes have scoped services; admit only their reviewed methods and paths. */
 private static boolean samplePath(String path){return path.equals("/api/v1/sample-locations")||path.startsWith("/api/v1/sample-locations/")||path.equals("/api/v1/sample-identities")||path.startsWith("/api/v1/sample-identities/")||path.equals("/api/v1/sample-shipments")||path.startsWith("/api/v1/sample-shipments/")||path.equals("/api/v1/sample-scan")||path.startsWith("/api/v1/sample-scan/");}
 private boolean sampleBoundary(String path,String method,String role){
  boolean get=method.equals("GET"),post=method.equals("POST");
  if(role.equals("mexico")){
   boolean assignedRead=post&&path.equals("/api/v1/sample-identities/query")||get&&(path.equals("/api/v1/sample-locations")||path.equals("/api/v1/sample-locations/options")||path.matches("/api/v1/sample-locations/[0-9]+(?:/references)?")||path.equals("/api/v1/sample-identities")||path.matches("/api/v1/sample-identities/(?:[0-9]+|options|resolve)")||path.matches("/api/v1/sample-identities/[0-9]+/photos/[0-9]+/preview")||path.equals("/api/v1/sample-scan")||path.equals("/api/v1/sample-shipments")||path.matches("/api/v1/sample-shipments/[0-9]+"));
   boolean assignedReceipt=post&&path.matches("/api/v1/sample-shipments/[0-9]+/actions/receive");
   boolean localWrite=post&&(path.equals("/api/v1/sample-locations")||path.equals("/api/v1/sample-identities/bulk-actions/move")||path.matches("/api/v1/sample-identities/[0-9]+/actions/move"))||Set.of("PUT","DELETE").contains(method)&&path.matches("/api/v1/sample-locations/[0-9]+");
   if(!assignedRead&&!assignedReceipt&&!localWrite)throw denied();access.requirePermission("task:arrival");return true; // Service still checks recipient, actual dispatch and row allocation.
  }
  if(Set.of("supplier","overseas_sales").contains(role))throw denied();access.requireDomesticView();
  boolean locationRead=get&&(path.equals("/api/v1/sample-locations")||path.equals("/api/v1/sample-locations/options")||path.matches("/api/v1/sample-locations/[0-9]+(?:/references)?"));
  boolean locationWrite=post&&path.equals("/api/v1/sample-locations")||Set.of("PUT","DELETE").contains(method)&&path.matches("/api/v1/sample-locations/[0-9]+");
  boolean identityRead=get&&path.equals("/api/v1/sample-identities/sales-departments")||post&&path.equals("/api/v1/sample-identities/query")||get&&(path.equals("/api/v1/sample-identities")||path.matches("/api/v1/sample-identities/(?:[0-9]+|options|resolve|candidates)")||path.matches("/api/v1/sample-identities/[0-9]+/photos/[0-9]+/preview"));
  boolean colorCorrection=path.matches("/api/v1/sample-identities/[0-9]+/(?:colors|color-correction-preview)")
      &&(get&&path.endsWith("/colors")||post&&path.endsWith("/color-correction-preview"));
  boolean identityWrite=post&&path.equals("/api/v1/sample-identities/sales-transfers")||colorCorrection||post&&(path.equals("/api/v1/sample-identities")||path.matches("/api/v1/sample-identities/bulk-actions/(?:loan|return|move|void_receipt|correct_custodian)")||path.matches("/api/v1/sample-identities/[0-9]+/actions/(?:loan|return|move|retain|gift|consume|scrap|loss|count|undo|custody|correct_receipt|void_receipt|correct_color)")||path.matches("/api/v1/sample-identities/batches/[0-9]+/identity"));
  boolean shipmentRead=get&&(path.equals("/api/v1/sample-shipments")||path.matches("/api/v1/sample-shipments/(?:[0-9]+|options)"));
  boolean shipmentWrite=post&&(path.equals("/api/v1/sample-shipments")||path.matches("/api/v1/sample-shipments/[0-9]+/(?:files|actions/(?:dispatched|tracking|receive|loss|cancel|undo))"))||Set.of("PUT","DELETE").contains(method)&&path.matches("/api/v1/sample-shipments/[0-9]+");
  if(locationRead||identityRead||shipmentRead||get&&path.equals("/api/v1/sample-scan")){access.requirePermission("partner:view");return true;}
  if(locationWrite||identityWrite||shipmentWrite){access.requirePermission("samples:write");return true;}
  throw denied();
 }
 private static String financeAction(String path,boolean read){return path.contains("export")?"finance:export":path.endsWith("/confirm")?"finance:confirm":read?"finance:read":"finance:write";}
 private static BusinessException denied(){return new BusinessException(40103,"试点账号无权使用该入口，请使用已分配的任务或授权视图");}
}
