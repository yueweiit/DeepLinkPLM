package com.yuewei.plm.module.moldapplication;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuewei.plm.common.exception.BusinessException;
import com.yuewei.plm.common.util.ProductBusinessCodeGenerator;
import java.time.*;
import java.util.*;

/** Stable OA component IDs, with original snapshots retained for older template versions. */
public final class MoldApplicationForms {
    private MoldApplicationForms() {}
    public static final ZoneId ZONE=ZoneId.of("Asia/Shanghai");
    public static final Map<String,String> COMPONENTS;
    static {
        var ids=new LinkedHashMap<String,String>();
        ids.put("productName","TextField_1A0FL9VRYX9C0");
        ids.put("model","TextField-IH4TZP18");ids.put("networkType","DDSelectField_YLFSPZ54MMO0");
        ids.put("holeType","DDSelectField_3DGZZWYSEZ20");ids.put("mobileFunction","TextareaField_1WR63M7QNFSW0");
        ids.put("tipo","DDSelectField-JFX38WE3");ids.put("priority","DDSelectField-JXM5A55C");
        ids.put("manufacturingLocation","DDSelectField-JXM6BWXW");ids.put("newModel","DDSelectField_1X7JB5IV2VTS0");
        ids.put("moldMarking","TextField-JR8J9S3P");ids.put("salesChannel","TextField_1MELQ5RM265C0");
        ids.put("phonePrice","NumberField_VO6B7HSBOE80");ids.put("website","TextField_4RM8KO328XE0");
        ids.put("remark","TextareaField-IH4TZP1I");ids.put("expectedDeliveryDate","DDDateField-IH4TZP1H");
        ids.put("samplePhotos","DDPhotoField_1MXBBIMPHTFK0");ids.put("testResults","TextareaField_1P7S0CILENOG0");
        ids.put("keyPhotos","DDPhotoField-IH4TZP1K");ids.put("informationComplete","DDSelectField_BRB3EHMILSW0");
        ids.put("generatedCodes","TextField_1U6D0QQC4P340");ids.put("attachments","DDAttachment-JKI4M3HZ");
        COMPONENTS=Collections.unmodifiableMap(ids);
    }
    public static boolean supportsFormField(String key) {
        return COMPONENTS.containsKey(key) || "productNameSpanishEnglish".equals(key);
    }
    public static String text(Object value) {
        if(value==null)return null;
        String s=value instanceof JsonNode node?node.isNull()?"":node.asText():value.toString();
        s=s.trim();return s.isEmpty()||s.equalsIgnoreCase("null")?null:s;
    }
    public static Map<String,Object> normalize(JsonNode detail) {
        return normalize(detail,COMPONENTS.get("generatedCodes"));
    }
    static Map<String,Object> normalize(JsonNode detail,JsonNode schema,ObjectMapper json) {
        var mapped=controls(schema,json);
        String componentId=generatedCodesComponentId(mapped);
        if(componentId==null&&mapped.stream().noneMatch(control->"generatedCodes".equals(control.get("key"))))
            componentId=COMPONENTS.get("generatedCodes");
        var result=normalize(detail,componentId);
        var byId=new HashMap<String,JsonNode>();detail.path("form_component_values").forEach(field->byId.put(field.path("id").asText(),field));
        for(var control:mapped){
            String key=Objects.toString(control.get("key"),"");
            if(key.isBlank()||"generatedCodes".equals(key))continue;
            JsonNode field=byId.get(Objects.toString(control.get("id"),""));
            if(field!=null)result.put(key,text(field.path("value")));
        }
        return result;
    }
    private static Map<String,Object> normalize(JsonNode detail,String generatedCodesId) {
        Map<String,Object> result=new LinkedHashMap<>();
        var byId=new HashMap<String,JsonNode>();detail.path("form_component_values").forEach(f->byId.put(f.path("id").asText(),f));
        COMPONENTS.forEach((key,id)->{
            var field=byId.get("generatedCodes".equals(key)?generatedCodesId:id);
            if(field!=null)result.put(key,text(field.path("value")));
        });
        detail.path("form_component_values").forEach(field -> {
            String label=field.path("name").asText(field.path("label").asText(""));
            if(isSpanishEnglishNameLabel(label))result.put("productNameSpanishEnglish",text(field.path("value")));
            if(isManufacturingLocationLabel(label))result.put("manufacturingLocation",text(field.path("value")));
        });
        return result;
    }
    private static boolean isSpanishEnglishNameLabel(String label) {
        String compact=Objects.toString(label,"").toLowerCase(Locale.ROOT).replaceAll("[\\s_/\\-()（）:：]+","");
        return compact.contains("nameinspanishenglish") || compact.contains("spanishenglishname")
            || compact.contains("西语英语名") || compact.contains("西语英文名") || compact.contains("西班牙语英语名");
    }
    private static boolean isManufacturingLocationLabel(String label) {
        String compact=Objects.toString(label,"").toLowerCase(Locale.ROOT).replaceAll("[\\s_/\\-()（）:：]+","");
        return compact.contains("manufacturinglocation") || compact.contains("lugardefabricacion")
            || compact.contains("lugardefabricación") || compact.contains("制造地");
    }
    public static String normalizeManufacturingLocation(String value) {
        String compact=Objects.toString(value,"").trim().toLowerCase(Locale.ROOT).replaceAll("[\\s_/\\-]+","");
        if(Set.of("china","中国","china中国").contains(compact))return "China";
        if(Set.of("mexico","méxico","墨西哥","mexico墨西哥","méxico墨西哥").contains(compact))return "Mexico";
        return null;
    }
    public static OffsetDateTime date(String value) {
        if(text(value)==null)return null;
        try{return OffsetDateTime.parse(value);}catch(Exception ignored){}
        try{return LocalDateTime.parse(value.replace(' ','T')).atZone(ZONE).toOffsetDateTime();}
        catch(Exception ignored){return null;}
    }
    public static List<String> codes(String raw) {
        return ProductBusinessCodeGenerator.splitCompleteMoldCodes(raw);
    }
    public static boolean hasValidCodes(String raw){return text(raw)!=null&&!codes(raw).isEmpty()&&raw.replaceAll("(?i)"+ProductBusinessCodeGenerator.COMPLETE_MOLD_CODE_REGEX,"").replaceAll("[\\s/，,、;；]+","").isEmpty();}
    public static final String EXECUTION_APPROVER_USER_ID="16693147192083157833";
    public record ApprovalEvidence(Map<String,Object> authorization,Map<String,Object> exception,boolean granted) {
        public boolean taskAuthorized(){return granted&&"task".equals(authorization.get("evidenceSource"));}
    }
    /** Pure parser shared by live OA ingestion and historical preflight/migration. */
    public static ApprovalEvidence approvalEvidence(JsonNode detail) {
        var proof=findAuthorization(detail);var exception=revocation(detail);
        return new ApprovalEvidence(proof,exception,proof!=null&&exception==null);
    }
    public static Map<String,Object> authorization(JsonNode detail) {
        return approvalEvidence(detail).authorization();
    }
    private static Map<String,Object> findAuthorization(JsonNode detail) {
        List<JsonNode> tasks=new ArrayList<>();detail.path("tasks").forEach(tasks::add);
        tasks.sort(Comparator.comparing((JsonNode n)->n.path("finish_time").asText()).thenComparing(n->n.path("taskid").asText()));
        for(var task:tasks) {
            if(EXECUTION_APPROVER_USER_ID.equals(task.path("userid").asText())&&"COMPLETED".equalsIgnoreCase(task.path("task_status").asText())&&Set.of("AGREE","APPROVE").contains(task.path("task_result").asText().toUpperCase(Locale.ROOT))&&text(task.path("taskid"))!=null&&date(text(task.path("finish_time")))!=null) {
                var proof=new LinkedHashMap<String,Object>();proof.put("approverUserId",EXECUTION_APPROVER_USER_ID);proof.put("approverName","周汉琴");proof.put("taskId",text(task.path("taskid")));proof.put("activityId",text(task.path("activity_id")));proof.put("approvedAt",text(task.path("finish_time")));proof.put("evidenceSource","task");return proof;
            }
        }
        List<JsonNode> operations=new ArrayList<>();detail.path("operation_records").forEach(operations::add);
        operations.sort(Comparator.comparing(n->n.path("date").asText()));
        for(var operation:operations) {
            if(EXECUTION_APPROVER_USER_ID.equals(operation.path("userid").asText())&&"EXECUTE_TASK_NORMAL".equalsIgnoreCase(operation.path("operation_type").asText())&&Set.of("AGREE","APPROVE").contains(operation.path("operation_result").asText().toUpperCase(Locale.ROOT))&&date(text(operation.path("date")))!=null) {
                var proof=new LinkedHashMap<String,Object>();proof.put("approverUserId",EXECUTION_APPROVER_USER_ID);proof.put("approverName","周汉琴");proof.put("approvedAt",text(operation.path("date")));proof.put("evidenceSource","operation");proof.put("operationKey",MoldApplicationMedia.hash(operation.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8)));return proof;
            }
        }
        return null;
    }
    public static Map<String,Object> revocation(JsonNode detail){
        var events=new TreeSet<String>();for(var task:detail.path("tasks"))if("COMPLETED".equals(task.path("task_status").asText())&&"REFUSE".equalsIgnoreCase(task.path("task_result").asText()))events.add("task:"+task.path("taskid").asText()+":"+task.path("userid").asText()+":"+task.path("finish_time").asText());
        for(var operation:detail.path("operation_records"))if("EXECUTE_TASK_NORMAL".equals(operation.path("operation_type").asText())&&"REFUSE".equalsIgnoreCase(operation.path("operation_result").asText()))events.add("operation:"+operation.path("userid").asText()+":"+operation.path("date").asText());
        boolean terminated="TERMINATED".equals(detail.path("status").asText()),refused="refuse".equalsIgnoreCase(detail.path("result").asText())||!events.isEmpty();if(!terminated&&!refused)return null;
        var result=new LinkedHashMap<String,Object>();result.put("state",terminated?"terminated":"rejected");result.put("reason",terminated?"钉钉申请已撤回或终止":"后续审批已拒绝");String seed=(terminated?"TERMINATED:"+detail.path("finish_time").asText():"REFUSE")+":"+String.join(";",events);result.put("key",MoldApplicationMedia.hash(seed.getBytes(java.nio.charset.StandardCharsets.UTF_8)));return result;
    }
    public static boolean granted(JsonNode detail) {
        return approvalEvidence(detail).granted();
    }
    public static List<Map<String,Object>> controls(JsonNode schema,ObjectMapper json) {
        List<Map<String,Object>> list=new ArrayList<>();
        for(var item:schema.path("schemaContent").path("items")) {
            var props=item.path("props");String id=props.path("id").asText(props.path("componentId").asText());
            String label=props.path("label").asText(),type=item.path("componentName").asText();
            String key=COMPONENTS.entrySet().stream().filter(e->e.getValue().equals(id)).map(Map.Entry::getKey).findFirst().orElse(null);
            if(key==null&&isSpanishEnglishNameLabel(label))key="productNameSpanishEnglish";
            if(key==null&&isManufacturingLocationLabel(label))key="manufacturingLocation";
            // Independently published new-product templates can give this field a different ID.
            if(key==null&&"生成的编码".equals(label.strip()))key="generatedCodes";
            if(key==null)continue;
            List<String> options=new ArrayList<>();for(var option:props.path("options")) {
                try{JsonNode n=option.isTextual()?json.readTree(option.asText()):option;options.add(n.path("value").asText());}
                catch(Exception ignored){}
            }
            var v=new LinkedHashMap<String,Object>();v.put("key",key);v.put("id",id);v.put("label",label);
            v.put("type",type);v.put("required",props.path("required").asBoolean());v.put("options",options);list.add(v);
        }
        return list;
    }
    static String generatedCodesComponentId(List<Map<String,Object>> controls) {
        var matches=controls.stream().filter(control->"generatedCodes".equals(control.get("key"))).toList();
        if(matches.size()!=1)return null;
        var field=matches.get(0);
        return Set.of("TextField","TextareaField").contains(field.get("type"))?text(field.get("id")):null;
    }
    /** PLM's existing delivery and key-photo requirements augment the selected official template. */
    public static List<Map<String,Object>> submissionControls(JsonNode schema,ObjectMapper json) {
        var list=controls(schema,json);
        for(var control:list)if(Set.of("expectedDeliveryDate","keyPhotos","manufacturingLocation").contains(control.get("key")))control.put("required",true);
        if(list.stream().noneMatch(control->"manufacturingLocation".equals(control.get("key"))))list.add(Map.of("key","manufacturingLocation","label","制造地","required",true,"type","DDSelectField","options",List.of("China","Mexico")));
        return list;
    }
    public static List<String> missingSubmission(Map<String,Object> form,List<Map<String,Object>> files,JsonNode schema,ObjectMapper json,boolean research) {
        var required=new LinkedHashMap<String,String>();
        for(var control:submissionControls(schema,json))if(Boolean.TRUE.equals(control.get("required")))required.put(control.get("key").toString(),control.get("label").toString());
        required.putIfAbsent("expectedDeliveryDate","期望交付时间");required.putIfAbsent("keyPhotos","关键图片");
        required.putIfAbsent("manufacturingLocation","制造地");
        if(research){required.remove("generatedCodes");required.remove("informationComplete");}
        var missing=new ArrayList<String>();
        required.forEach((key,label)->{
            String category=switch(key){case "keyPhotos"->"key_photo";case "samplePhotos"->"sample_photo";case "attachments"->"attachment";default->null;};
            boolean present=category==null?text(form.get(key))!=null:files.stream().anyMatch(file->category.equals(file.get("file_category"))&&"downloaded".equals(file.get("download_status")));
            if(!present)missing.add(label);
        });
        String location=text(form.get("manufacturingLocation"));
        if(location!=null&&normalizeManufacturingLocation(location)==null)missing.add("制造地须选择 China 或 Mexico");
        return missing;
    }
    public static BusinessException invalid(String message){return new BusinessException(40001,message);}
}
