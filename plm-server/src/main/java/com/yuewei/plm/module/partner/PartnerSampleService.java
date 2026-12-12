package com.yuewei.plm.module.partner;
import com.yuewei.plm.module.moldreference.PhoneSelectionMetadata;


import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static com.yuewei.plm.module.partner.PartnerValues.*;

@Service @RequiredArgsConstructor
public class PartnerSampleService {
 private final PartnerStore store;private final PartnerProductService products;private final PartnerMaterialService materials;
 @org.springframework.beans.factory.annotation.Autowired private PartnerCatalogStyles catalogStyles;
 @org.springframework.beans.factory.annotation.Autowired private SupplierProfileService suppliers;
 @org.springframework.beans.factory.annotation.Autowired private ResearchSampleSources researchSources;
 @org.springframework.beans.factory.annotation.Autowired private PartnerSelectionService selections;
 @org.springframework.beans.factory.annotation.Autowired private SampleIdentityRegistry identities;
 @org.springframework.beans.factory.annotation.Autowired private SampleLocationService locations;
 private SampleLocationService locations(){return locations==null?new SampleLocationService(store):locations;}
 public Map<String,Object> custodianOptions(){
  store.access.requireDomesticView();store.access.requirePermission("samples:write");
  return Map.of("content",store.jdbc.queryForList("select user_id as \"userId\",coalesce(nullif(display_name,''),nullif(user_name,''),username) as name,coalesce(department_name,'') as \"departmentName\" from sys_user where deleted_flag=0 and status='active' order by display_name,user_id"));
 }
 private record Custodian(Long userId,String name) {}
 private Custodian custodian(Map<String,Object> input){
  if(input.get("ownerUserId")!=null&&!text(input.get("ownerUserId")).isEmpty()){
   long id=number(input.get("ownerUserId"));require(id>0,"请选择有效系统用户作为保管人");
   var users=store.jdbc.queryForList("select coalesce(nullif(display_name,''),nullif(user_name,''),username) as name from sys_user where user_id=? and deleted_flag=0 and status='active'",id);
   require(users.size()==1,"保管人账号不存在或已停用，请重新选择系统用户");return new Custodian(id,text(users.get(0).get("name")));
  }
  String name=text(input.get("ownerName"));
  // Name-only clients retain their recorded snapshot until all receipt callers supply the stable user ID.
  return name.isEmpty()?new Custodian(store.access.actorId(),store.access.actor().displayName()):new Custodian(null,name);
 }
 private static Map<String,Object> withCustodian(Map<String,Object> input,Custodian keeper){
  var prepared=new LinkedHashMap<>(input);prepared.put("ownerName",keeper.name());
  if(keeper.userId()!=null)prepared.put("ownerUserId",keeper.userId());else prepared.remove("ownerUserId");
  if("catalog".equals(text(input.get("sourceType")))&&(keeper.userId()!=null||text(input.get("person")).isEmpty()))prepared.put("person",keeper.name());
  return prepared;
 }
 /** The same source/ledger validation serves single and bulk receipts; preview allocates no identity. */
 @Transactional(readOnly=true) public Map<String,Object> receiptPreview(long selection,Map<String,Object> input){return prepareSelectionReceipt(selection,input,false,null);}
 @Transactional public Map<String,Object> receiveSelection(long selection,Map<String,Object> input){
  receiptAccess();if(number(input.get("supplierShipmentId"))>0)SampleShipmentReceipts.lockInbound(store,number(input.get("supplierShipmentId")));String request=required(input.get("requestId"),"提交标识");require(request.length()<=80,"提交标识过长");
  var head=store.load(selection,"selection",true);PartnerSelectionService.requireSelectionPurpose(head);
  String eventKey="receipts-"+java.util.UUID.nameUUIDFromBytes((store.access.actorId()+":"+request).getBytes(java.nio.charset.StandardCharsets.UTF_8));String hash=PartnerQualityRules.digest(store.json,input);
  var previous=store.jdbc.queryForList("select action,data::text from plm_partner_event where record_id=? and request_id=?",selection,eventKey);
  if(!previous.isEmpty()){var saved=decode(store.json,previous.get(0).get("data"));require("sample_receipts".equals(text(previous.get(0).get("action")))&&hash.equals(text(saved.get("requestHash"))),"提交标识已有收样结果，内容不同；请核对原批次，勿重复登记");for(var batch:maps(map(saved.get("result")).get("batches")))store.access.requirePartner(number(batch.get("id")));return map(saved.get("result"));}
  var keeper=custodian(input);new PartnerReceiptColors(store).lockNames(selection,input);var sources=new HashMap<String,Map<String,Object>>();var preview=prepareSelectionReceipt(selection,input,true,keeper,sources);require(Boolean.TRUE.equals(preview.get("canSave")),receiptError(preview));if(maps(preview.get("rows")).stream().anyMatch(r->Boolean.TRUE.equals(r.get("requiresFreeze")))){selections.freezeForReceipt(selection,input,"receipt-freeze-"+java.util.UUID.nameUUIDFromBytes((store.access.actorId()+":"+request).getBytes(java.nio.charset.StandardCharsets.UTF_8)));head=store.load(selection,"selection",false);}var batches=new ArrayList<Map<String,Object>>();
  for(var row:maps(input.get("rows"))){var snapshot=sources.get(text(row.get("rowId")));var color=new PartnerReceiptColors(store).persist(selection,snapshot,number(row.get("phoneModelId")),row,request);adoptReceiptColor(snapshot,color);var command=receiptCommand(selection,input,row,keeper);command.put("colorId",color.id());command.put("colorName",color.name());command.put("requestId","receipt-"+java.util.UUID.nameUUIDFromBytes((selection+":"+request+":"+text(row.get("clientRowId"))).getBytes(java.nio.charset.StandardCharsets.UTF_8)));var sample=create(command,keeper,snapshot);var result=new LinkedHashMap<String,Object>();for(String key:List.of("id","code","displayLabel","name","phoneModelId","colorId","colorName","sampleIdentityId","sampleCode","supplierCode","supplierName"))result.put(key,sample.get(key));result.put("phoneName",phoneName(map(sample.get("sourceSnapshot")),number(sample.get("phoneModelId"))));result.put("qty",sample.get("receivedQty"));result.put("rowId",row.get("rowId"));result.put("clientRowId",row.get("clientRowId"));batches.add(result);}
  var result=Map.<String,Object>of("id",selection,"version",head.get("version"),"batches",batches,"batchCount",batches.size());if(number(input.get("supplierShipmentId"))>0)SampleShipmentReceipts.recordInbound(store,number(input.get("supplierShipmentId")),batches.stream().map(b->detail(number(b.get("id")))).toList(),eventKey);store.event(selection,"sample_receipts",Map.of("requestHash",hash,"result",result,"createsProduct",false),eventKey);return result;
 }
 private void receiptAccess(){store.access.requireDomesticView();store.access.requirePermission("samples:write");store.access.requireEngineeringMaintenance();}
 private Map<String,Object> prepareSelectionReceipt(long selection,Map<String,Object> input,boolean lock,Custodian keeper){
  return prepareSelectionReceipt(selection,input,lock,keeper,new HashMap<>());
 }
 private Map<String,Object> prepareSelectionReceipt(long selection,Map<String,Object> input,boolean lock,Custodian keeper,Map<String,Map<String,Object>> sourceRows){
  receiptAccess();var head=store.load(selection,"selection",lock);PartnerSelectionService.requireSelectionPurpose(head);store.check(head,number(input.get("version")));
  require(input.get("rows") instanceof List<?>,"请列出本次实际收到的样品");var requested=maps(input.get("rows"));require(!requested.isEmpty(),"请列出本次实际收到的样品");var common=new ArrayList<String>();
  try{var address=new LinkedHashMap<>(input);locations().resolve(address,"location","CN",true,lock);}catch(com.yuewei.plm.common.exception.BusinessException e){common.add(e.getMessage());}
  try{date(input.get("date"));}catch(com.yuewei.plm.common.exception.BusinessException e){common.add(e.getMessage());}if(keeper==null)try{keeper=custodian(input);}catch(com.yuewei.plm.common.exception.BusinessException e){common.add(e.getMessage());}
  var selectedRows=new HashMap<String,Map<String,Object>>();var checkedDrafts=new HashSet<String>();var reports=new ArrayList<Map<String,Object>>();var seen=new HashSet<String>();var pairs=new HashSet<String>();boolean valid=common.isEmpty();var scope=selections.phoneScope();
  for(var row:requested){var out=new LinkedHashMap<String,Object>();for(String key:List.of("clientRowId","rowId","rowVersion","phoneModelId","colorId","qty"))out.put(key,row.getOrDefault(key,""));var messages=new ArrayList<String>();
   try{String client=required(row.get("clientRowId"),"收样行标识");require(client.length()<=80&&seen.add(client),"收样行标识无效或重复");String rowId=required(row.get("rowId"),"来源选样行");require(PartnerSelectionService.validRowId(rowId),"来源选样行标识无效");var selected=selectedRows.computeIfAbsent(rowId,key->new PartnerSelectionRows(store).find(selection,key,lock));require(!selected.isEmpty(),"来源选样行不属于本次资料");require(number(row.get("rowVersion"))==number(selected.get("rowVersion")),"选样资料已更新，请刷新后重新核对");
    boolean draft=!PartnerSelectionService.confirmed(selected);out.put("requiresFreeze",draft);if(draft&&checkedDrafts.add(rowId))selections.validateReceiptDraft(selected);var snapshot=sourceRows.computeIfAbsent(rowId,key->catalogStyles.receiptSnapshot(selection,key,lock,scope));for(String key:List.of("name","catalogStyleId","catalogStyleCode","catalogStyleLabel","supplierCode","phones","refs","sourceScopeToken"))out.put(key,snapshot.getOrDefault(key,key.equals("phones")||key.equals("refs")?List.of():""));if(lock)PartnerCatalogScopes.requireToken(snapshot,row);
    out.put("receiptPhoneScopeMode",snapshot.getOrDefault("receiptPhoneScopeMode","supplier"));if("unspecified".equals(text(snapshot.get("receiptPhoneScopeMode"))))out.put("phones",List.of());
    out.put("sampleColors",snapshot.getOrDefault("sampleColors",List.of()));
     if(Boolean.TRUE.equals(snapshot.get("splitColorList")))out.put("splitColorList",true);
    long phone=number(row.get("phoneModelId"));adoptReceiptPhone(snapshot,phone,scope);var choices=PartnerReceiptColors.choices(snapshot,phone);boolean atReceipt=PartnerReceiptColors.atReceipt(snapshot);
    out.put("phoneName",phoneName(snapshot,phone));out.put("colors",choices);out.put("colorName",text(row.get("colorName")));
    out.put("receiptColorMode",atReceipt?"at_receipt":"selected_pairs");
    out.put("sourceColors",atReceipt?snapshot.getOrDefault("sourceColors",List.of()):phone>0?choices.stream().map(color->text(color.get("name"))).distinct().toList():List.of());
    if(phone<=0)messages.add("请选择本次实际收到的手机型号");try{qty(row.get("qty"),false);}catch(com.yuewei.plm.common.exception.BusinessException e){messages.add(e.getMessage());}
    var color=new PartnerReceiptColors(store).resolve(snapshot,phone,row);out.put("colorName",color.name());out.put("colorResolution",color.state());if(color.id()>0)out.put("resolvedColorId",color.id());
    if(phone>0){requireReceiptPhone(snapshot,phone);if(color.id()>0)PartnerCatalogSampleRules.pair(snapshot,phone,color.id());else require(number(row.get("sampleIdentityId"))==0,"新填写的颜色请在保存实际收样后生成主码，不能关联颜色尚未核对的已有主码");require(pairs.add(rowId+":"+phone+":"+color.duplicateKey()),"同款同型号同颜色请合并填写实收数量，不能重复登记");}
    if(messages.isEmpty()&&common.isEmpty()){var command=receiptCommand(selection,input,row,keeper);command.put("colorId",color.id());command.put("colorName",color.name());if(color.proposed())requireCatalogSupplier(snapshot);else{var source=buildSource(command,snapshot);if(identities!=null)out.putAll(identities.preview(source,command));}SampleLedger.prepare(new SampleLedger.State(),"", "receive",command);}
   }catch(com.yuewei.plm.common.exception.BusinessException e){messages.add(e.getMessage());}
   out.put("messages",messages);out.put("canSave",messages.isEmpty()&&common.isEmpty());valid&=messages.isEmpty();reports.add(out);
  }return Map.of("id",selection,"version",head.get("version"),"canSave",valid,"messages",common,"rows",reports);
 }
 private static Map<String,Object> receiptCommand(long selection,Map<String,Object> input,Map<String,Object> row,Custodian keeper){var command=new LinkedHashMap<String,Object>();for(String key:List.of("date","location","locationId","locationCode","locationParts"))if(input.containsKey(key))command.put(key,input.get(key));command.put("site","CN");command.put("ownerName",keeper.name());if(keeper.userId()!=null)command.put("ownerUserId",keeper.userId());for(String key:List.of("phoneModelId","colorId","colorName","qty","sampleIdentityId","identityReason","sourceScopeToken"))command.put(key,row.get(key));command.put("person",keeper.name());command.put("sourceType","catalog");command.put("selectionId",selection);command.put("selectionRowId",row.get("rowId"));return command;}
 private static void adoptReceiptPhone(Map<String,Object> snapshot,long phone,PartnerCatalogPhoneResolver.ResolutionScope scope){
  if(phone<=0||!"unspecified".equals(text(snapshot.get("receiptPhoneScopeMode"))))return;
  require(scope!=null,"手机型号资料尚未就绪，请重新读取");var member=scope.receiptPhone(phone);
  var ids=new ArrayList<>(PartnerSelectionService.scopeIds(snapshot.get("phoneModelIds")));if(ids.contains(phone))return;ids.add(phone);var phones=new ArrayList<>(maps(snapshot.get("phones")));phones.add(member);snapshot.put("phoneModelIds",ids);snapshot.put("phones",phones);
 }
 private void adoptReceiptColor(Map<String,Object> snapshot,PartnerReceiptColors.Resolution color){
  if(!PartnerReceiptColors.atReceipt(snapshot)||maps(snapshot.get("receiptColors")).stream().anyMatch(c->number(c.get("id"))==color.id()))return;
  var saved=store.jdbc.queryForList("select color_id as id,name,code,supplier_color_code as \"supplierColorCode\",style_key as \"styleKey\",config_key as \"configKey\",version from plm_supplier_color where color_id=? and supplier_code=? and status='active'",color.id(),snapshot.get("supplierCode"));require(saved.size()==1,"本次实收颜色尚未保存，请重新核对");
  var colors=new ArrayList<>(maps(snapshot.get("receiptColors")));colors.add(saved.get(0));snapshot.put("receiptColors",colors);
 }
 private static String phoneName(Map<String,Object> snapshot,long phone){return maps(snapshot.get("phones")).stream().filter(p->number(p.getOrDefault("phoneModelId",p.get("id")))==phone).map(p->text(p.getOrDefault("displayName",p.get("modelName")))).findFirst().orElse("");}
 private static void requireReceiptPhone(Map<String,Object> snapshot,long phone){require(PartnerSelectionService.scopeIds(snapshot.get("phoneModelIds")).contains(phone)||maps(snapshot.get("selectedPairs")).stream().anyMatch(p->number(p.get("phoneModelId"))==phone),"实际型号不属于已确认选样");require(!phoneName(snapshot,phone).isEmpty(),"所选手机型号快照缺失，请核对选择来源");}
 private Map<String,Object> requireCatalogSupplier(Map<String,Object> snapshot){var supplier=suppliers.requireSupplier(required(snapshot.get("supplierCode"),"真实供方"));require(!text(supplier.get("status")).equals("inactive"),"供方已停用");require(!Boolean.TRUE.equals(supplier.get("needsReview")),"供应商历史身份存在冲突，请核对来源");return supplier;}
 private static String receiptError(Map<String,Object> preview){var messages=new ArrayList<String>();for(Object message:(List<?>)preview.get("messages"))messages.add(text(message));for(var row:maps(preview.get("rows")))for(Object message:(List<?>)row.get("messages"))messages.add(text(row.getOrDefault("name",row.get("rowId")))+"："+text(message));return String.join("；",messages);}
 public Map<String,Object> detail(long id){var d=store.load(id,"sample",false);if(identities!=null)identities.enrichBatch(d);var events=store.events(id);d.put("balances",SampleLedger.replay(events).view());new SampleReceiptCorrections(store).enrich(d,events);d.put("events",events);d.put("files",store.files(id));d.put("revisions",store.revisions(id));SampleDomains.enrich(store,List.of(d),"id");if(!text(d.get("sampleDomain")).equals("partner"))d.put("legacyInspectionCount",store.jdbc.queryForObject("select count(*) from plm_partner_record r where r.kind='inspection' and r.parent_record_id=? and r.deleted_flag=0 and "+store.access.visibleSqlClause("partner","r.record_id"),Long.class,id));if(text(d.get("sourceType")).equals("catalog"))d.put("qualityScope",List.of(PartnerCatalogSampleRules.qualityScope(d)));new PartnerCatalogStyles(store).projectCurrent(List.of(d));return d;}
 private Map<String,Object> buildSource(Map<String,Object> input){return buildSource(input,null);}
 private Map<String,Object> buildSource(Map<String,Object> input,Map<String,Object> receiptSnapshot){return buildSource(input,receiptSnapshot,false);}
 private Map<String,Object> buildSource(Map<String,Object> input,Map<String,Object> receiptSnapshot,boolean typeOnly){
  String type=required(input.get("sourceType"),"来源类别");if(Set.of("model","device","trial").contains(type))return researchSources.build(input);require(Set.of("self","partner","catalog").contains(type),"来源类别无效");boolean pending=Boolean.TRUE.equals(input.get("pending"));require(!type.equals("catalog")||!pending,"目录选样必须追溯真实选择，不能使用期初待核对绕过");Map<String,Object> snapshot=new LinkedHashMap<>();
  var d=new LinkedHashMap<String,Object>();d.put("sourceType",type);d.put("pending",pending);d.put("ownerName",text(input.getOrDefault("ownerName",store.access.actor().displayName())));d.put("provenance",text(input.get("provenance")));
  if(pending){required(input.get("provenance"),"来源待核对说明");d.put("name",required(input.get("name"),"样品名称"));d.put("specName",text(input.get("specName")));snapshot.put("pending",true);snapshot.put("provenance",input.get("provenance"));}
  else if(type.equals("catalog")){
   store.access.requireEngineeringMaintenance();snapshot=new LinkedHashMap<>(receiptSnapshot==null?catalogStyles.selectedSnapshot(number(input.get("selectionId")),required(input.get("selectionRowId"),"来源选样行"),false,selections.phoneScope()):receiptSnapshot);
   if("unspecified".equals(text(snapshot.get("receiptPhoneScopeMode")))&&!PartnerSelectionService.scopeIds(snapshot.get("phoneModelIds")).contains(number(input.get("phoneModelId"))))adoptReceiptPhone(snapshot,number(input.get("phoneModelId")),selections.phoneScope());
   var supplier=requireCatalogSupplier(snapshot);
   d.put("supplierName",text(supplier.get("supplierName")));snapshot.put("supplierName",text(supplier.get("supplierName")));var pair=PartnerCatalogSampleRules.pair(snapshot,number(input.get("phoneModelId")),number(input.get("colorId")));snapshot.put("receivedPair",pair);if("unspecified".equals(text(snapshot.get("receiptPhoneScopeMode")))){snapshot.put("phoneModelIds",pair.get("phoneModelIds"));snapshot.put("phones",pair.get("phones"));}
   for(String field:List.of("catalogStyleId","catalogStyleCode","catalogStyleLabel","selectionId","selectionRowId","supplierCode","name"))d.put(field,snapshot.get(field));
   for(String field:List.of("phoneModelId","colorId","colorName","catalogSpecKey","catalogConfigurationKey","specName","phoneModelIds","phones"))d.put(field,pair.get(field));
   d.put("qualityBasis",PartnerCatalogSampleRules.qualityBasis(store.json,snapshot,pair));if(!typeOnly)d.put("custodian",required(input.get("person"),"实际保管人"));
  }
  else if(type.equals("partner")){snapshot=products.snapshot(number(input.get("specId")),required(input.get("supplierCode"),"供方"),true);d.put("productId",snapshot.get("productId"));d.put("specId",snapshot.get("specId"));d.put("supplierCode",snapshot.get("supplierCode"));d.put("supplierName",text(snapshot.get("supplierName")));d.put("name",snapshot.get("productName"));d.put("specName",snapshot.get("specName"));d.put("phoneModelIds",snapshot.getOrDefault("phoneModelIds",List.of()));d.put("phones",snapshot.getOrDefault("phones",List.of()));d.put("sampleVersion",text(input.get("sampleVersion")));}
  else{
   long project=number(input.get("projectId"));store.access.requireProduct(project);d.put("projectId",project);long round=number(input.get("roundId")),audit=number(input.get("nodeAuditId"));
   var projectRows=store.jdbc.queryForList("select product_id as id,product_code as code,product_name as name,model,development_mode,product_type as type,project_kind as \"projectKind\",development_mode as \"developmentMode\" from plm_product where product_id=? and deleted_flag=0",project);require(!projectRows.isEmpty(),"来源项目不存在");snapshot.put("project",projectRows.get(0));d.put("sourceDomain",SampleDomains.project(projectRows.get(0)));d.put("name",text(input.get("name")).isBlank()?text(projectRows.get(0).get("name")):text(input.get("name")));d.put("specName",text(input.get("specName")));
   if(round>0){Map<String,Object> r;if(text(d.get("sourceDomain")).equals("research"))r=researchSources.actualRound(project,round);else{var rounds=store.jdbc.queryForList("select round_id as id,round_no as no,title,result,record_date,references_json::text as refs,details_json::text as details,confirmed_at from plm_product_development_round where round_id=? and product_id=? and kind='sample' and status='confirmed' and record_date is not null and not exists(select 1 from plm_product_development_state st where st.product_id=plm_product_development_round.product_id and jsonb_exists(coalesce(st.data->'voidedRounds','{}'::jsonb),plm_product_development_round.round_id::text)) and deleted_flag=0",round,project);require(!rounds.isEmpty(),"来源必须是本项目实际收样且已确认的样品轮次");r=rounds.get(0);}Object refs;try{refs=store.json.readValue(text(r.remove("refs")),List.class);}catch(Exception e){throw invalid("原轮次资料无法读取");}r.put("details",decode(store.json,r.get("details")));snapshot.put("round",r);snapshot.put("refs",maps(refs).stream().filter(f->text(f.get("type")).equals("file")).toList());d.put("roundId",round);}
   else{require(audit>0,"请选择实际样品轮次或验模确认记录，来源缺失请使用期初待核对登记");var logs=store.jdbc.queryForList("select log_id as id,created_at as time,operator_user_name as operator,detail_json from plm_operation_log where log_id=? and business_id=? and action='TIMELINE_CONFIRM' and deleted_flag=0",audit,Long.toString(project));require(!logs.isEmpty(),"节点确认记录不属于当前项目");var log=logs.get(0);var facts=decode(store.json,log.remove("detail_json"));String node=text(facts.get("fromNodeKey"));require(node.contains("MOLD_TEST")||node.contains("SAMPLE"),"请关联实际样品或验模节点");snapshot.put("node",log);snapshot.put("nodeFacts",facts);snapshot.put("refs",store.jdbc.queryForList("select attachment_id as id,'file' as type,file_name as name,version_no as version from plm_attachment where owner_object_id=? and timeline_node_key=? and created_at<=?::timestamp and deleted_flag=0 order by attachment_id",project,node,log.get("time").toString()));d.put("nodeAuditId",audit);}
  }
  if(type.equals("partner")&&number(input.get("selectionId"))>0){
   long selection=number(input.get("selectionId"));store.load(selection,"selection",false);String rowId=required(input.get("selectionRowId"),"来源选品行");require(PartnerSelectionService.validRowId(rowId),"来源选品行标识无效");
   var selected=store.jdbc.queryForList("select data::text from plm_partner_selection_row where record_id=? and row_id=?::uuid and confirmed",selection,rowId);
   require(selected.size()==1,"选品行尚未确认或不属于来源表");var original=decode(store.json,selected.get(0).get("data"));
   boolean matchesSpec=number(original.get("specId"))==number(d.get("specId"))||PartnerSelectionService.scopeIds(original.get("specIds")).contains(number(d.get("specId")));
   require(matchesSpec&&text(original.get("supplierCode")).equals(text(d.get("supplierCode"))),"实际收样规格／供应商与来源选品不一致");
   d.put("selectionId",selection);d.put("selectionRowId",rowId);snapshot.put("selection",Map.of("id",selection,"rowId",rowId));
  }
  if(type.equals("self")){String sampleKind=text(input.get("sampleKind"));if(!sampleKind.isEmpty()){require(Set.of("prototype","pc","tpu","case").contains(sampleKind),"研发样品类别无效");d.put("sampleKind",sampleKind);}d.put("sampleVersion",text(input.get("sampleVersion")));d.put("purpose",text(input.get("purpose")));}
  d.put("sourceSnapshot",snapshot);d.put("status","active");d.put("refs",List.of());
  return d;
 }
 @Transactional public Map<String,Object> create(Map<String,Object> input){return create(input,null);}
 private Map<String,Object> create(Map<String,Object> input,Custodian keeper){
  return create(input,keeper,null);
 }
 private Map<String,Object> create(Map<String,Object> input,Custodian keeper,Map<String,Object> receiptSnapshot){
  store.access.requireDomesticView();store.access.requirePermission("samples:write");if(number(input.get("supplierShipmentId"))>0)SampleShipmentReceipts.lockInbound(store,number(input.get("supplierShipmentId")));String request=required(input.get("requestId"),"提交标识");String requestHash=PartnerQualityRules.digest(store.json,input);Long repeated=store.created("sample",request);
  if(repeated!=null){var saved=detail(repeated);require(requestHash.equals(text(saved.get("receiptRequestHash"))),"提交标识已有收样结果，内容不同或历史摘要缺失；请核对原批次，勿重复登记");return saved;}
  if("catalog".equals(text(input.get("sourceType")))){long selection=number(input.get("selectionId"));store.load(selection,"selection",true);String row=required(input.get("selectionRowId"),"来源选样行");require(PartnerSelectionService.validRowId(row)&&!new PartnerSelectionRows(store).find(selection,row,true).isEmpty(),"来源选样行不存在");if(receiptSnapshot==null)receiptSnapshot=catalogStyles.selectedSnapshot(selection,row,true,selections.phoneScope());}
  var prepared=withCustodian(input,keeper==null?custodian(input):keeper);prepared.put("site","CN");locations().resolve(prepared,"location","CN",true);var d=buildSource(prepared,receiptSnapshot);var snapshot=map(d.get("sourceSnapshot"));PartnerCatalogScopes.requireToken(snapshot,input);d.put("ownerName",prepared.get("ownerName"));if(prepared.containsKey("ownerUserId"))d.put("ownerUserId",prepared.get("ownerUserId"));var identity=identities==null?Map.<String,Object>of():identities.ensure(d,prepared);boolean pending=Boolean.TRUE.equals(d.get("pending"));
  long id=store.create("sample",required(d.get("name"),"样品名称"));store.remember("sample",request,id);materials.inherit(id,snapshot.get("refs"));Map<String,Object> actual=new LinkedHashMap<>(prepared);actual.put("reason",pending?"期初盘点／来源待核对":"实际收样");actual.put("sourceSnapshot",snapshot);
  String code=store.jdbc.queryForObject("select code from plm_partner_record where record_id=?",String.class,id);
  var event=SampleLedger.prepare(new SampleLedger.State(),code,pending?"opening":"receive",actual);event.put("requestHash",requestHash);store.event(id,pending?"opening":"receive",event,request);d.put("receiptRequestHash",requestHash);d.put("receivedDate",event.get("date"));d.put("receivedQty",event.get("qty"));
  if(text(d.get("sourceType")).equals("catalog")){var custody=new LinkedHashMap<String,Object>(Map.of("custodian",d.get("custodian"),"qty",event.get("qty")));SampleLocations.copy(event,"location",custody,"location");d.put("custody",List.of(custody));}
  String shortCode="";if(!text(d.get("supplierCode")).isEmpty()){var values=store.jdbc.queryForList("select coalesce(short_code,'') from plm_supplier_profile where supplier_code=? and deleted_flag=0",String.class,text(d.get("supplierCode")));if(!values.isEmpty())shortCode=values.get(0);}
  d.put("supplierShortCode",shortCode);d.put("displayLabel",shortCode.isEmpty()?code:shortCode+"-"+code);d.put("balances",SampleLedger.replay(store.events(id)).view());store.revision(id,d);store.save(id,d);if(identities!=null){var binding=new LinkedHashMap<>(prepared);if(text(binding.get("identityReason")).isEmpty())binding.put("identityReason","本次实际收样按真实来源关联主码");identities.attach(id,number(identity.get("id")),binding);}var saved=detail(id);if(number(input.get("supplierShipmentId"))>0){SampleShipmentReceipts.recordInbound(store,number(input.get("supplierShipmentId")),List.of(saved),request);saved=detail(id);}return saved;
 }
 /** Source validation without a receipt, identity allocation or stock mutation. */
 public Map<String,Object> identitySource(Map<String,Object> input){store.access.requireDomesticView();store.access.requirePermission("samples:write");if("catalog".equals(text(input.get("sourceType")))){var snapshot=catalogStyles.receiptSnapshot(number(input.get("selectionId")),required(input.get("selectionRowId"),"来源选样行"),false,selections.phoneScope());var color=new PartnerReceiptColors(store).resolve(snapshot,number(input.get("phoneModelId")),input);require(!color.proposed(),"新颜色将在保存实际收样时建立样品码，无需提前维护颜色");var command=new LinkedHashMap<>(input);command.put("colorId",color.id());command.put("colorName",color.name());return buildSource(command,snapshot,true);}return buildSource(input);}
 @Transactional public Map<String,Object> action(long id,String action,Map<String,Object> input){return applyAction(id,action,input,false);}
 Map<String,Object> warehouseMove(long id,Map<String,Object> input){return applyAction(id,"move",input,true);}
 private Map<String,Object> applyAction(long id,String action,Map<String,Object> input,boolean warehouse){
  boolean mx=warehouse&&SampleSiteAccess.mexico(store);if(mx)SampleSiteAccess.write(store,"MX");else store.access.requirePermission("samples:write");boolean receiptChange=SampleReceiptCorrections.action(action);
  if(action.equals("undo")){var target=store.jdbc.queryForList("select action from plm_partner_event where record_id=? and event_id=?",id,number(input.get("targetEventId")));receiptChange=!target.isEmpty()&&Set.of("receive","opening").contains(text(target.get(0).get("action")));}
  if(receiptChange)SampleReceiptCorrections.lockInbound(store,List.of(id));
  Map<String,Object> resolutionSource=null;long sourceIdentity=0;if(action.equals("source_resolve")&&identities!=null){var unlocked=store.load(id,"sample",false);identities.enrichBatch(unlocked);if(Boolean.TRUE.equals(unlocked.get("pending"))&&!store.repeated(id,text(input.get("requestId"))))resolutionSource=buildSource(input);sourceIdentity=identities.lockSourceResolution(id,input,resolutionSource);}var d=mx?store.loadSampleWarehouse(id,true):store.load(id,"sample",true);String request=required(input.get("requestId"),"提交标识"),requestHash=PartnerQualityRules.digest(store.json,Map.of("action",action,"input",input));var repeated=store.jdbc.queryForList("select action,data::text from plm_partner_event where record_id=? and request_id=?",id,request);if(!repeated.isEmpty()){var recorded=decode(store.json,repeated.get(0).get("data"));boolean sameAction=action.equals(text(repeated.get(0).get("action")))||receiptChange&&"receipt_correction".equals(text(repeated.get(0).get("action")))&&action.equals(recorded.get("requestedAction"));require(sameAction&&requestHash.equals(text(recorded.get("requestHash"))),"同一提交标识已用于不同样品动作，请核对原结果");return mx?Map.of("id",id,"version",d.get("version")):detail(id);}store.check(d,number(input.get("version")));
  if(action.equals("count"))require(!"voided".equals(text(d.get("receiptStatus"))),"这次收样登记已删除，不能通过盘点恢复库存；实际收到请重新登记收样");
  if(receiptChange){new SampleReceiptCorrections(store).correct(id,d,action,input,requestHash);return detail(id);}
  require(!Set.of("dispatch","dispatch_receive","dispatch_loss").contains(action),"寄样库存动作只能由对应寄样单办理");
  if(action.equals("undo")){var target=store.jdbc.queryForList("select action from plm_partner_event where record_id=? and event_id=?",id,number(input.get("targetEventId")));require(target.isEmpty()||!Set.of("dispatch","dispatch_receive","dispatch_loss").contains(text(target.get(0).get("action"))),"寄样库存更正须回对应寄样单办理");}
  require(!Set.of("receive","opening","receipt_correction").contains(action),"实际收样请从登记入口办理，数量更正请使用改数量或删除登记");
  if(action.equals("source_resolve")){require(Boolean.TRUE.equals(d.get("pending")),"此批次来源已确认；历史不能直接改写");require(!Boolean.TRUE.equals(input.get("pending")),"请明确实际来源");var before=copy(store.json,d.get("sourceSnapshot"));var source=resolutionSource==null?buildSource(input):resolutionSource;if(identities!=null)identities.sourceResolved(id,sourceIdentity,source,input);source.remove("refs");materials.inherit(id,map(source.get("sourceSnapshot")).get("refs"));replaceSource(d,source);store.revision(id,d);store.event(id,action,Map.of("before",before,"after",d.get("sourceSnapshot"),"reason",required(input.get("reason"),"补充来源说明"),"requestHash",requestHash),request);store.save(id,d);return detail(id);}
  if(action.equals("custody")){
   store.access.requireEngineeringMaintenance();var positions=maps(SampleLedger.replay(store.events(id)).view().get("positions"));var rows=new ArrayList<Map<String,Object>>();Map<SampleLocations.Position,Long> assigned=new LinkedHashMap<>();
   for(var raw:maps(input.get("custody"))){var row=new LinkedHashMap<String,Object>();SampleLocations.copy(raw,"location",row,"location");String site=SampleSiteAccess.write(store,raw.get("site"));locations().resolve(row,"location",site,false);String person=required(raw.get("custodian"),"实际保管人");long qty=qty(raw.get("qty"),false);assigned.merge(SampleLocations.at(row,"location"),qty,PartnerValues::add);row.put("custodian",person);row.put("qty",qty);rows.add(row);}
   require(!rows.isEmpty()&&rows.size()<=100,"请按实际列出1至100条去向和保管记录，不固定份数或人员");
   for(var allocation:assigned.entrySet())require(allocation.getValue()<=positions.stream().filter(p->allocation.getKey().equals(SampleLocations.position(p))).mapToLong(p->number(p.get("onhand"))).sum(),"保管分配超过该实际位置的在库数量；请先登记实物移交，不重复收样");
   var actual=Map.<String,Object>of("custody",rows,"date",date(input.get("date")),"reason",required(input.get("reason"),"本次实际分配说明"),"requestHash",requestHash);d.put("custody",rows);d.put("custodyAt",actual.get("date"));store.event(id,action,actual,request);store.revision(id,d);store.save(id,d);return detail(id);
  }
  if(!mx)store.requireFiles(id,input.get("refs"));
  Map<String,Object> facts=new LinkedHashMap<>(input);facts.put("refs",mx?List.of():store.canonicalFiles(id,input.get("refs")));if(mx){require("MX".equals(SampleLocations.at(facts,"location").site())&&"MX".equals(SampleLocations.at(facts,"to").site()),"墨西哥移库的来源和目标只能属于墨西哥");}if(number(facts.get("customerId"))>0){long customer=number(facts.get("customerId"));store.access.requireCustomer(customer);var customerRows=store.jdbc.queryForList("select customer_name,status from plm_customer where customer_id=? and deleted_flag=0"+(action.equals("loan")?" for share":""),customer);require(customerRows.size()==1,"客户不存在");if(action.equals("loan"))require("active".equals(customerRows.get(0).get("status")),"客户未启用或已停用，不能新增借出；历史归还仍可办理");String name=text(customerRows.get(0).get("customer_name"));facts.put("customerName",name);if(text(facts.get("person")).isEmpty())facts.put("person",name);}
  var current=SampleLedger.replay(store.events(id));
  facts.remove("projectName");
  if(action.equals("loan")&&number(facts.get("projectId"))>0)researchSources.usage(facts);
  else {facts.remove("projectId");if(Set.of("return","loss").contains(action)){var loan=maps(current.view().get("loans")).stream().filter(l->number(l.get("id"))==number(facts.get("loanId"))).findFirst().orElse(Map.of());for(String key:List.of("projectId","projectName"))if(loan.containsKey(key))facts.put(key,loan.get(key));}}
  if(facts.containsKey("site")){String site=SampleSiteAccess.write(store,facts.get("site"));locations().resolve(facts,"location",site,false);if(action.equals("move"))locations().resolve(facts,"to",site,true);}
  var actual=SampleLedger.prepare(current,text(d.get("code")),action,facts);actual.put("requestHash",requestHash);store.event(id,action,actual,request);d.put("balances",SampleLedger.replay(store.events(id)).view());store.save(id,d);return mx?Map.of("id",id,"version",number(d.get("version"))+1):detail(id);
 }
 public Map<String,Object> sources(Long project){
  store.access.requireDomesticView();store.access.requirePermission("partner:view");
  if(project==null){var rows=store.jdbc.queryForList("select product_id as id,product_code as code,product_name as name,product_type as type,project_kind as \"projectKind\",development_mode as \"developmentMode\" from plm_product p where p.deleted_flag=0 and p.product_type in ('product_line','model_variant') and coalesce(p.development_mode,'')<>'lightweight' and ((p.project_kind is not null and p.project_registered_at is not null) or p.development_mode='launch_v1') and "+store.access.visibleSqlClause("product","p.product_id")+" order by updated_at desc");PhoneSelectionMetadata.enrich(store.jdbc,rows,"id","product");return Map.of("projects",rows);}
  store.access.requireProduct(project);
  return Map.of("rounds",store.jdbc.queryForList("select round_id as id,round_no as no,title,result,record_date as date from plm_product_development_round where product_id=? and kind='sample' and status='confirmed' and record_date is not null and not exists(select 1 from plm_product_development_state st where st.product_id=plm_product_development_round.product_id and jsonb_exists(coalesce(st.data->'voidedRounds','{}'::jsonb),plm_product_development_round.round_id::text)) and deleted_flag=0 order by round_no desc",project),
   "nodes",store.jdbc.queryForList("select log_id as id,detail_json::jsonb->>'fromNodeKey' as name,created_at as date from plm_operation_log where business_id=? and action='TIMELINE_CONFIRM' and deleted_flag=0 and (detail_json::jsonb->>'fromNodeKey' like '%MOLD_TEST%' or detail_json::jsonb->>'fromNodeKey' like '%SAMPLE%') order by log_id desc",Long.toString(project)));
 }
 /** Pending source correction replaces identity, while the same ledger keeps receipt and movement facts. */
 private static void replaceSource(Map<String,Object> current,Map<String,Object> source){
  for(String key:List.of("sourceType","sourceDomain","sampleKind","productId","specId","supplierCode","selectionId","selectionRowId","catalogStyleId","catalogStyleCode","catalogStyleLabel","catalogSpecKey","catalogConfigurationKey","qualityBasis","projectId","roundId","nodeAuditId","modelProductId","phoneModelId","phoneModelIds","moldSetId","itemId","trialBatch"))current.remove(key);
  current.putAll(source);
 }
}
