package com.yuewei.plm.module.pilot;
import com.fasterxml.jackson.databind.*;import com.fasterxml.jackson.databind.node.ObjectNode;import com.yuewei.plm.common.security.CurrentUserContext;
import com.yuewei.plm.module.project.development.ProductDevelopmentController;
import java.util.*;import lombok.RequiredArgsConstructor;import org.springframework.core.MethodParameter;import org.springframework.http.*;import org.springframework.http.converter.*;import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;import org.springframework.http.server.*;import org.springframework.web.bind.annotation.RestControllerAdvice;import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice;

/** Defense in depth for legacy nested DTOs; authoritative new financial routes still reject access. */
@RestControllerAdvice @RequiredArgsConstructor
public class PilotMoneyResponseAdvice implements ResponseBodyAdvice<Object> {
 private final PilotAccessService access;private final ObjectMapper json;
 private static final Set<Class<?>> SCOPED_FINANCE=Set.of(
    com.yuewei.plm.module.development.DevelopmentFinanceController.class,
    com.yuewei.plm.module.project.controller.ProjectCostController.class);
 @Override public boolean supports(MethodParameter p,Class<? extends HttpMessageConverter<?>> type){return MappingJackson2HttpMessageConverter.class.isAssignableFrom(type);}
 @Override public Object beforeBodyWrite(Object body,MethodParameter p,MediaType type,Class<? extends HttpMessageConverter<?>> converter,ServerHttpRequest request,ServerHttpResponse response){
  if(body==null||CurrentUserContext.get().isEmpty())return body;
  try{
   if(access.hasPermission("finance:read")&&(!access.usesRoleScopes()||access.canUseUnscoped("finance:read")
      ||SCOPED_FINANCE.contains(p.getContainingClass())))return body;
   // Supplier-operation services enforce engineering + object scope and filter their own cost events/files.
   // This does not expose historical customer money or grant any financial write capability.
   if(PilotSupplierCostPolicy.engineeringController(p.getContainingClass(),access))return body;
  }catch(com.yuewei.plm.common.exception.BusinessException ignored){/* Preserve the handler's expired-account error without a second authorization failure. */}
  JsonNode result=json.valueToTree(body);
  redact(result,readableProjectProfile(p,result.path("data")));
  return result;
 }
 private Map<JsonNode,Set<String>> readableProjectProfile(MethodParameter handler,JsonNode data){
  if(handler.getContainingClass()!=ProductDevelopmentController.class||!data.path("canFinanceRead").asBoolean())return Map.of();
  long projectId=data.path("productId").asLong();
  try{
   if(projectId<1||!access.canAccessObject("finance:read","product",projectId))return Map.of();
  }catch(com.yuewei.plm.common.exception.BusinessException denied){return Map.of();}
  // These fields are stored on the current project. Supplier, BOM and referenced records still use the normal filter.
  Map<JsonNode,Set<String>> fields=new IdentityHashMap<>();
  fields.put(data,Set.of("targetCost"));
  for(String key:List.of("profileDraft","requirement")){
   JsonNode profile=data.path("workflow").path(key);
   if(profile.isObject())fields.put(profile,Set.of("targetCost","currency","costUnit"));
  }
  return fields;
 }
 static void redact(JsonNode node){redact(node,Map.of());}
 private static void redact(JsonNode node,Map<JsonNode,Set<String>> readable){if(node.isObject()){ObjectNode object=(ObjectNode)node;
  JsonNode field=object.has("fieldName")?object.get("fieldName"):object.get("field");
  if(field!=null&&field.isTextual()&&PilotMoneyFields.isProtected(field.asText())){
   for(String key:List.of("before","after","value","current","attempted","reason"))object.remove(key);
   object.put("redacted",true);
  }
  Set<String> visible=readable.getOrDefault(node,Set.of());
  List<String> remove=new ArrayList<>();object.fields().forEachRemaining(f->{if(PilotMoneyFields.isProtected(f.getKey())&&!visible.contains(f.getKey()))remove.add(f.getKey());else redact(f.getValue(),readable);});remove.forEach(object::remove);
 }else if(node.isArray())node.forEach(child->redact(child,readable));}
}
