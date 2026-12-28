package com.yuewei.plm.module.partner;

import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.Pattern;
import static com.yuewei.plm.module.partner.PartnerValues.*;

/** Actual receipt text resolves to the existing supplier-colour identity, never a company colour code. */
final class PartnerReceiptColors {
 private static final Pattern NAME_SEPARATOR=Pattern.compile("[、，,;；\\r\\n]+"),SPACE_SEPARATOR=Pattern.compile("\\h+"),CHINESE_COLOUR=Pattern.compile("\\p{IsHan}+(?:[+＋]\\p{IsHan}+)*"),COLOUR_COUNT_NOTE=Pattern.compile(".*[0-9０-９一二三四五六七八九十两]+\\h*色(?:库存|可选|任选).*");
 private static final Pattern SLASH_LIST=Pattern.compile("[\\p{L}\\p{Zs}+＋-]+(?:[/／][\\p{L}\\p{Zs}+＋-]+)+");
 private static final Pattern SLASH_SEPARATOR=Pattern.compile("\\h*[/／]\\h*");
 private static final Pattern COMBINATION_NAME=Pattern.compile("双色|拼色|撞色|渐变");
 private final PartnerStore store;
 PartnerReceiptColors(PartnerStore store){this.store=store;}
 record Resolution(long id,String name,boolean proposed){
  String state(){return proposed?"new":"matched";}
  String duplicateKey(){return id>0?"id:"+id:"name:"+fold(name);}
 }
 static String fold(String value){return text(value).strip().toLowerCase(Locale.ROOT);}
 static String name(Object value){
  String result=text(value).strip();require(result.length()<=255,"实收颜色名称不能超过255字");
  require(result.codePoints().noneMatch(Character::isISOControl),"一条实收规格只填写一个颜色，不要粘贴多行");
  require(result.isEmpty()||singleName(result),"请填写实际收到的单个颜色，颜色清单请按颜色分行，不能使用图片色、库存色数或待定");return result;
 }
 record ReceiptPlan(List<?> colors,boolean splitColorList){}
 static ReceiptPlan receiptPlan(Map<String,Object> frozen,boolean atReceipt,List<Map<String,Object>> supplierColors){
  var configured=frozen.get("sampleColors") instanceof List<?> names?names:null;
  if(!atReceipt)return new ReceiptPlan(configured==null?List.of():configured,false);
  String raw=text(frozen.get("color"));
  var split=slashNames(raw,frozen,supplierColors);
  if(configured==null)return new ReceiptPlan(split.isEmpty()?explicitNames(raw):split,!split.isEmpty());
  if(configured.isEmpty())return new ReceiptPlan(configured,!split.isEmpty());
  String key=slashKey(raw);
  if(split.isEmpty()||configured.stream().noneMatch(name->slashKey(text(name)).equals(key)))return new ReceiptPlan(configured,false);

  var colors=new LinkedHashMap<String,String>();
  for(Object choice:configured){
   String name=text(choice);
   for(String color:slashKey(name).equals(key)?split:List.of(name))colors.putIfAbsent(fold(color),color);
  }
  return new ReceiptPlan(new ArrayList<>(colors.values()),true);
 }
 /** Only the per-row frozen catalogue text is an all-colours basis; supplier suggestions are broader. */
 static List<String> sourceNames(Map<String,Object> frozen,List<Map<String,Object>> supplierColors){
  var baseline=map(map(frozen.get("catalogSourceSnapshot")).get("selectionBaseline"));
  String raw=text(baseline.get("color"));
  var split=slashNames(raw,frozen,supplierColors);
  return split.isEmpty()?explicitNames(raw):split;
 }
 private static List<String> slashNames(String raw,Map<String,Object> frozen,List<Map<String,Object>> supplierColors){
  String value=raw.strip(),key=slashKey(value);
  if(!SLASH_LIST.matcher(value).matches()||COMBINATION_NAME.matcher(value).find()||explicitNames(value.replace('／','/')).isEmpty())return List.of();
  if(maps(frozen.get("supplierColors")).stream().anyMatch(color->slashKey(text(color.get("name"))).equals(key))
     ||maps(frozen.get("pairings")).stream().anyMatch(pair->!"unavailable".equals(text(pair.get("state")))&&slashKey(text(map(pair.get("colorSnapshot")).get("name"))).equals(key))
     ||supplierColors.stream().anyMatch(color->!text(color.get("supplierColorCode")).isBlank()&&slashKey(text(color.get("name"))).equals(key)))return List.of();
  return explicitNames(value.replace('/','、').replace('／','、'));
 }
 private static String slashKey(String value){return fold(SLASH_SEPARATOR.matcher(value).replaceAll("/"));}
 static List<String> explicitNames(Object input){
  var result=new LinkedHashMap<String,String>();
  for(String part:NAME_SEPARATOR.split(text(input))){
   String value=part.strip();if(value.isEmpty())continue;
   if(value.length()>255||value.codePoints().anyMatch(Character::isISOControl)
       ||value.matches("(?i).*(待定|待确认|待核实|未提供|未记录|未注明|未知|多色|多种颜色|随机|图片色|如图|见图|看图|见色卡|见目录|详见|以实物).*")
       ||COLOUR_COUNT_NOTE.matcher(value).matches()||Set.of("-","—","/","null","n/a","tbd","unknown","various","assorted").contains(fold(value)))return List.of();
   var words=SPACE_SEPARATOR.split(value);
   // Supplier sheets separate Chinese colour options with spaces; English and two-tone names keep their word boundaries.
   var names=words.length>1&&Arrays.stream(words).allMatch(word->CHINESE_COLOUR.matcher(word).matches())?List.of(words):List.of(value);
   for(String name:names)result.putIfAbsent(fold(name),name);
  }
  return new ArrayList<>(result.values());
 }
 private static boolean singleName(Object input){String value=text(input).strip();var names=explicitNames(value);return names.size()==1&&names.get(0).equals(value);}
 /** Acquired before snapshot colour locks; generic colour maintenance takes the supplier UPDATE lock. */
 void lockNames(long selection,Map<String,Object> input){
  var keys=new TreeSet<String>();var sources=new HashMap<String,Map<String,Object>>();
  for(var row:maps(input.get("rows"))){String value=name(row.get("colorName"));if(value.isEmpty())continue;
   String rowId=text(row.get("rowId"));require(PartnerSelectionService.validRowId(rowId),"来源选样行标识无效");var source=sources.computeIfAbsent(rowId,key->new PartnerSelectionRows(store).find(selection,key,false));
   String supplier=text(source.get("supplierCode"));if(!supplier.isEmpty())keys.add("sample-receipt-color:"+supplier+":"+fold(value));
  }
  for(String key:keys)store.jdbc.queryForList("select pg_advisory_xact_lock(hashtextextended(?,0))",key);
 }
 static boolean atReceipt(Map<String,Object> snapshot){return "at_receipt".equals(text(snapshot.get("receiptColorMode")))&&maps(snapshot.get("selectedPairs")).isEmpty();}
 static List<Map<String,Object>> choices(Map<String,Object> snapshot,long phone){
  if(atReceipt(snapshot))return maps(snapshot.get("receiptColors")).stream().filter(color->singleName(color.get("name"))).toList();
  var result=new LinkedHashMap<Long,Map<String,Object>>();
  for(var pair:maps(snapshot.get("selectedPairs")))if(phone<=0||number(pair.get("phoneModelId"))==phone){
   var color=new LinkedHashMap<>(map(pair.get("colorSnapshot")));color.put("id",number(pair.get("colorId")));
   color.put("name",text(pair.getOrDefault("colorName",color.get("name"))));result.put(number(pair.get("colorId")),color);
  }
  return result.values().stream().filter(color->singleName(color.get("name"))).toList();
 }
 Resolution resolve(Map<String,Object> snapshot,long phone,Map<String,Object> row){
  String value=name(row.get("colorName"));long id=number(row.get("colorId"));var allowed=choices(snapshot,phone);
  if(id>0){var existing=allowed.stream().filter(c->number(c.get("id"))==id).findFirst().orElseThrow(()->invalid("所选颜色不属于本供应商、本款配置或已选范围，请在本行重新填写"));
   String actual=required(existing.get("name"),"实际颜色");require(value.isEmpty()||fold(value).equals(fold(actual)),"填写的颜色与所选颜色不一致，请重新输入或选择本行颜色");return new Resolution(id,actual,false);
  }
  required(value,"实收颜色");
  require(!Boolean.TRUE.equals(snapshot.get("splitColorList"))||!slashKey(value).equals(slashKey(text(snapshot.get("color")))),"请按实收颜色分别登记。实际为一件双色款时，可选择已有供方颜色或用加号填写组合色");
  var matched=allowed.stream().filter(c->List.of(text(c.get("name")),text(c.get("nameEn")),text(c.get("nameEs")))
      .stream().anyMatch(name->!name.isBlank()&&fold(name).equals(fold(value)))).toList();
  if(atReceipt(snapshot)&&matched.size()>1){
   int specificity=matched.stream().mapToInt(PartnerReceiptColors::specificity).max().orElse(0);
   matched=matched.stream().filter(c->specificity(c)==specificity).toList();
   // Unnumbered duplicate names in the same scope are ordinary receipt colours, not distinct supplier shades.
   if(matched.size()>1&&matched.stream().allMatch(c->text(c.get("supplierColorCode")).isBlank()))matched=matched.stream().min(Comparator.comparingLong(c->number(c.get("id")))).stream().toList();
  }
  require(matched.size()<=1,"这个颜色名称对应多条供方记录，请在本行选择对应颜色");
  if(matched.size()==1)return new Resolution(number(matched.get(0).get("id")),text(matched.get(0).get("name")),false);
  require(atReceipt(snapshot),"这个颜色不在原选样确认范围内，请选择本行已有颜色");
  require(!Boolean.TRUE.equals(store.jdbc.queryForObject("select exists(select 1 from plm_supplier_color_encoding_config where supplier_code=? and source_mode='SUPPLIER_PRIVATE')",Boolean.class,snapshot.get("supplierCode"))),"该供应商使用私有颜色码，请先在供应商颜色资料中新增该颜色并填写中文、英文和西语名称，再回到收样行选择");
  var inactive=store.jdbc.queryForList("select color_id from plm_supplier_color where supplier_code=? and lower(name)=lower(?) and status='inactive' and (style_key='' or style_key=?) and (config_key='' or config_key=?)",snapshot.get("supplierCode"),value,text(snapshot.get("styleKey")),text(snapshot.get("configKey")));
  require(inactive.isEmpty(),"这个供方颜色已停用，不能通过重新输入名称启用，请核对原颜色记录");
  return new Resolution(0,value,true);
 }
 private static int specificity(Map<String,Object> color){return (text(color.get("styleKey")).isBlank()?0:2)+(text(color.get("configKey")).isBlank()?0:1);}
 /** Called only after every receipt row has passed read-only validation, inside its receipt transaction. */
 Resolution persist(long selection,Map<String,Object> snapshot,long phone,Map<String,Object> row,String request){
  return persist(selection,snapshot,phone,row,request,"实际收样时记录颜色");
 }
 Resolution persistCorrection(long identity,Map<String,Object> snapshot,long phone,Map<String,Object> row,String request){return persist(identity,snapshot,phone,row,request,"更正样品颜色时记录实际颜色");}
 private Resolution persist(long selection,Map<String,Object> snapshot,long phone,Map<String,Object> row,String request,String purpose){
  var resolved=resolve(snapshot,phone,row);if(!resolved.proposed())return resolved;
  String supplier=required(snapshot.get("supplierCode"),"实际供应商"),style=text(snapshot.get("styleKey")),config=text(snapshot.get("configKey"));
  // Earlier styles in this transaction may already have recorded this supplier's unnumbered colour.
  var current=new LinkedHashMap<>(snapshot);
  current.put("receiptColors",store.jdbc.queryForList("select color_id as id,name,data->>'nameEn' as \"nameEn\",data->>'nameEs' as \"nameEs\",code,supplier_color_code as \"supplierColorCode\",style_key as \"styleKey\",config_key as \"configKey\" from plm_supplier_color where supplier_code=? and (lower(name)=lower(?) or lower(coalesce(data->>'nameEn',''))=lower(?) or lower(coalesce(data->>'nameEs',''))=lower(?)) and status='active' and (style_key='' or style_key=?) and (config_key='' or config_key=?) order by color_id",supplier,resolved.name(),resolved.name(),resolved.name(),style,config));
  resolved=resolve(current,phone,row);if(!resolved.proposed())return resolved;
  // The pre-acquired name lock serialises other receipt sheets. The existing supplier SHARE lock
  // also excludes the supplier editor's UPDATE lock, without a SHARE-to-UPDATE lock upgrade.
  var data=new LinkedHashMap<String,Object>();data.put("standardColorId",0);data.put("refs",List.of());
  data.put("notes","");data.put("recordedAtSampleReceipt",true);
  long id=store.jdbc.queryForObject("insert into plm_supplier_color(supplier_code,code,name,supplier_color_code,style_key,config_key,status,data,created_by,updated_by) values(?,?,?,'',?,?,'active',?::jsonb,?,?) returning color_id",Long.class,supplier,UUID.randomUUID().toString(),resolved.name(),style,config,encode(store.json,data),store.access.actor().username(),store.access.actor().username());
  String code="SC-"+String.format(Locale.ROOT,"%06d",id);store.jdbc.update("update plm_supplier_color set code=? where color_id=?",code,id);
  var saved=new LinkedHashMap<>(data);saved.putAll(Map.of("id",id,"code",code,"name",resolved.name(),"supplierCode",supplier,"supplierColorCode","","styleKey",style,"configKey",config,"status","active","version",1L));
  store.jdbc.update("insert into plm_supplier_color_version(color_id,version,snapshot,created_by) values(?,1,?::jsonb,?)",id,encode(store.json,saved),store.access.actor().username());
  String event="receipt-color-"+UUID.nameUUIDFromBytes((store.access.actorId()+":"+request+":"+supplier+":"+id).getBytes(StandardCharsets.UTF_8));
  store.event(selection,"sample_receipt_color",Map.of("supplierCode",supplier,"color",saved,"selectionRowId",text(row.get("rowId")),"reason",purpose,"createsStandardColor",false),event);
  return new Resolution(id,resolved.name(),false);
 }
}
