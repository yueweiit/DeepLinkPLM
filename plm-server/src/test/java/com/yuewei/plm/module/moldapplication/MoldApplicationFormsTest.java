package com.yuewei.plm.module.moldapplication;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static com.yuewei.plm.module.moldapplication.MoldApplicationForms.*;

class MoldApplicationFormsTest {
    final ObjectMapper json=new ObjectMapper();
    @Test void olderSchemaAndLiteralNullAreSafe()throws Exception {
        var detail=json.readTree("{\"form_component_values\":[{\"id\":\"TextField-IH4TZP18\",\"value\":\"OPPO RENO 16F 5G\"},{\"id\":\"TextField_1U6D0QQC4P340\",\"value\":\"null\"}]}");
        assertThat(normalize(detail)).containsEntry("model","OPPO RENO 16F 5G").containsEntry("generatedCodes",null).doesNotContainKey("newModel");
        assertThat(text(json.nullNode())).isNull();assertThat(date("null")).isNull();
        assertThat(date("2026-01-01 00:00:00").getOffset().getTotalSeconds()).isEqualTo(8*3600);
    }
    @Test void runningIsNotApprovalAndTerminationAlwaysWins()throws Exception {
        assertThat(granted(json.readTree("{\"status\":\"RUNNING\",\"result\":\"agree\"}"))).isFalse();
        assertThat(granted(json.readTree("{\"status\":\"RUNNING\",\"operation_records\":[{\"userid\":\"16693147192083157833\",\"operation_type\":\"EXECUTE_TASK_NORMAL\",\"operation_result\":\"AGREE\",\"date\":\"2026-10-13 12:00:00\"}]}"))).isTrue();
        assertThat(granted(json.readTree("{\"status\":\"TERMINATED\",\"operation_records\":[{\"userid\":\"16693147192083157833\",\"operation_type\":\"EXECUTE_TASK_NORMAL\",\"operation_result\":\"AGREE\"}]}"))).isFalse();
        assertThat(granted(json.readTree("{\"status\":\"COMPLETED\",\"result\":\"refuse\"}"))).isFalse();
    }
    @Test void automaticAuthorityNeedsACompleteTaskAndRefusalOverridesAllPriorApprovals()throws Exception {
        var detail=json.createObjectNode().put("status","RUNNING");var task=detail.putArray("tasks").addObject().put("userid",EXECUTION_APPROVER_USER_ID).put("task_status","COMPLETED").put("task_result","AGREE").put("finish_time","2026-10-13 12:00:00");
        assertThat(approvalEvidence(detail).taskAuthorized()).isFalse();
        task.put("taskid","verified-task").put("finish_time","invalid-date");assertThat(approvalEvidence(detail).taskAuthorized()).isFalse();
        task.put("finish_time","2026-10-13 12:00:00");assertThat(approvalEvidence(detail).taskAuthorized()).isTrue();
        detail.withArray("tasks").addObject().put("userid","later-reviewer").put("task_status","COMPLETED").put("task_result","REFUSE").put("taskid","later-refusal").put("finish_time","2026-10-13 13:00:00");
        assertThat(approvalEvidence(detail).taskAuthorized()).isFalse();assertThat(approvalEvidence(detail).authorization()).containsEntry("taskId","verified-task");assertThat(approvalEvidence(detail).exception()).containsEntry("state","rejected");
        var operation=json.readTree("{\"status\":\"RUNNING\",\"operation_records\":[{\"userid\":\"16693147192083157833\",\"operation_type\":\"EXECUTE_TASK_NORMAL\",\"operation_result\":\"APPROVE\",\"date\":\"2026-10-13 12:00:00\"}]}");
        assertThat(approvalEvidence(operation).granted()).isTrue();assertThat(approvalEvidence(operation).taskAuthorized()).isFalse();assertThat(authorization(operation)).containsEntry("evidenceSource","operation").containsKey("operationKey");
    }
    @Test void onlyTheVerifiedApproverCanAuthorizeAcrossTaskNodeVersions()throws Exception {
        for(String node:java.util.List.of("c509_130b","5b6e_39cb")){
            var detail=json.readTree("{\"status\":\"RUNNING\",\"tasks\":[{\"userid\":\"16693147192083157833\",\"taskid\":\"t-1\",\"activity_id\":\""+node+"\",\"task_status\":\"COMPLETED\",\"task_result\":\"AGREE\",\"finish_time\":\"2026-10-13 12:00:00\"}]}");
            assertThat(granted(detail)).isTrue();assertThat(authorization(detail)).containsEntry("activityId",node).containsEntry("approvedAt","2026-10-13 12:00:00");
        }
        assertThat(granted(json.readTree("{\"status\":\"RUNNING\",\"tasks\":[{\"userid\":\"someone-else\",\"task_status\":\"COMPLETED\",\"task_result\":\"AGREE\"}]}"))).isFalse();
        assertThat(granted(json.readTree("{\"status\":\"COMPLETED\",\"result\":\"agree\"}"))).isFalse();
        assertThat(granted(json.readTree("{\"status\":\"RUNNING\",\"tasks\":[{\"userid\":\"16693147192083157833\",\"task_status\":\"RUNNING\",\"task_result\":\"AGREE\"}]}"))).isFalse();
    }
    @Test void publishedControlsUseStableIdsNotTranslatedLabels()throws Exception {
        var schema=json.readTree("{\"schemaContent\":{\"items\":[{\"componentName\":\"DDSelectField\",\"props\":{\"id\":\"DDSelectField-JFX38WE3\",\"label\":\"Tipo 新名称\",\"required\":true,\"options\":[\"{\\\"value\\\":\\\"幻影Fantasía Case\\\"}\"]}}]}}");
        var control=controls(schema,json).get(0);assertThat(control).containsEntry("key","tipo").containsEntry("required",true).containsEntry("label","Tipo 新名称");
        assertThat((java.util.List<?>)control.get("options")).hasSize(1);
    }
    @Test void generatedCodesUseThePublishedTextFieldForSubmissionAndReadback() {
        var schema=json.createObjectNode();
        var items=schema.putObject("schemaContent").putArray("items");
        var item=items.addObject().put("componentName","TextField");
        String knownId=COMPONENTS.get("generatedCodes");
        String researchId="TextField-research-code";
        var props=item.putObject("props").put("id",knownId).put("label","Código generado");
        var detail=json.createObjectNode();
        var values=detail.putArray("form_component_values");
        values.addObject().put("id",knownId).put("value","MBA10D1199");
        values.addObject().put("id",researchId).put("value","MBA20D1199");
        assertThat(generatedCodesComponentId(controls(schema,json))).isEqualTo(knownId);
        assertThat(normalize(detail,schema,json)).containsEntry("generatedCodes","MBA10D1199");

        props.put("id",researchId).put("label","生成的编码");
        assertThat(generatedCodesComponentId(controls(schema,json))).isEqualTo(researchId);
        assertThat(normalize(detail,schema,json)).containsEntry("generatedCodes","MBA20D1199");

        item.put("componentName","DDSelectField");
        assertThat(generatedCodesComponentId(controls(schema,json))).isNull();
        assertThat(normalize(detail,schema,json)).doesNotContainKey("generatedCodes");
        item.put("componentName","TextareaField");
        items.addObject().put("componentName","TextField").putObject("props").put("id",knownId);
        assertThat(generatedCodesComponentId(controls(schema,json))).isNull();
        assertThat(normalize(detail,schema,json)).doesNotContainKey("generatedCodes");
    }
    @Test void moldCodeExamplesAreExactAndDoNotAcceptEmbeddedOrShortIdentifiers() {
        var generator=new com.yuewei.plm.common.util.ProductBusinessCodeGenerator();
        assertThat(generator.generateMoldCode("FA","10","1294")).isEqualTo("MFA101294");
        assertThat(generator.generateMoldCode("FA","20","1294")).isEqualTo("MFA201294");
        assertThat(codes("MFA101294 / MFA201294 / MFA101294")).containsExactly("MFA101294","MFA201294");
        assertThat(codes("XMFA101294 / MFA10129 / MFA1012949")).isEmpty();
        assertThat(codes("MBA101199 / MBA201199 / MBA100185")).containsExactly("MBA101199","MBA201199","MBA100185");
        assertThat(hasValidCodes("MBA101199 / MBA201199")).isTrue();
        assertThat(hasValidCodes("MBA10 / MBA201199")).isFalse();
    }
    @Test void photoUrlsNeverEmbedTokensOrTemporarySignatures() {
        assertThat(MoldApplicationDingTalkFiles.durablePhotoUrl("https://static.dingtalk.com/media/photo.png")).isTrue();
        for(String u:java.util.List.of("http://static.dingtalk.com/media/photo.png","https://static.dingtalk.com.evil.test/photo.png","https://static.dingtalk.com/media/photo.png?access_token=secret","https://user@static.dingtalk.com/photo.png","https://bucket.oss-cn-shenzhen.aliyuncs.com/photo.png?Expires=1"))assertThat(MoldApplicationDingTalkFiles.durablePhotoUrl(u)).isFalse();
    }
    @Test void newProductNameUsesItsOfficialIdAndRequiredRulesIncludeDeliveryAndKeyPhotos()throws Exception {
        var schema=json.readTree("{\"schemaContent\":{\"items\":[{\"componentName\":\"TextField\",\"props\":{\"id\":\"TextField_1A0FL9VRYX9C0\",\"label\":\"产品名nombre del producto\",\"required\":true}},{\"componentName\":\"DDDateField\",\"props\":{\"id\":\"DDDateField-IH4TZP1H\",\"label\":\"期望交付时间\",\"required\":false}},{\"componentName\":\"DDPhotoField\",\"props\":{\"id\":\"DDPhotoField-IH4TZP1K\",\"label\":\"关键图片foto\",\"required\":false}}]}}");
        assertThat(controls(schema,json).get(0)).containsEntry("key","productName").containsEntry("required",true);
        assertThat(submissionControls(schema,json)).allSatisfy(control->assertThat(control.get("required")).isEqualTo(true));
        var form=new java.util.LinkedHashMap<String,Object>();form.put("productName","韧甲");form.put("expectedDeliveryDate","2026-12-01");form.put("manufacturingLocation","China");
        assertThat(missingSubmission(form,java.util.List.of(),schema,json,true)).containsExactly("关键图片foto");
        assertThat(missingSubmission(form,java.util.List.of(java.util.Map.of("file_category","key_photo","download_status","pending_upload")),schema,json,true)).containsExactly("关键图片foto");
        assertThat(missingSubmission(form,java.util.List.of(java.util.Map.of("file_category","key_photo","download_status","downloaded")),schema,json,true)).isEmpty();
    }
    @Test void newProductSpanishEnglishNameMapsByItsOfficialLabelAndManufacturingLocationIsRequired()throws Exception {
        String label="西语/英语名 Name in Spanish/English";
        var schema=json.createObjectNode();
        var fields=schema.putObject("schemaContent").putArray("items");
        fields.addObject().put("componentName","TextField")
            .putObject("props").put("id","TextField-research-localized-name").put("label",label);
        fields.addObject().put("componentName","DDSelectField")
            .putObject("props").put("id","DDSelectField-research-factory").put("label","Lugar de fabricación制造地");
        var detail=json.createObjectNode();
        var values=detail.putArray("form_component_values");
        values.addObject().put("id","TextField-research-localized-name")
            .put("name",label).put("value","Funda de prueba / Test case");
        values.addObject().put("id","DDSelectField-research-factory").put("name","Lugar de fabricación制造地").put("value","Mexico");
        assertThat(controls(schema,json).get(0)).containsEntry("key","productNameSpanishEnglish");
        assertThat(controls(schema,json).get(1)).containsEntry("key","manufacturingLocation");
        assertThat(normalize(detail,schema,json)).containsEntry("productNameSpanishEnglish","Funda de prueba / Test case").containsEntry("manufacturingLocation","Mexico");
        assertThat(supportsFormField("productNameSpanishEnglish")).isTrue();
        assertThat(supportsFormField("unexpectedField")).isFalse();

        var requiredSchema=json.readTree("{\"schemaContent\":{\"items\":[{\"componentName\":\"TextField\",\"props\":{\"id\":\"TextField_1A0FL9VRYX9C0\",\"label\":\"产品名\",\"required\":true}}]}}");
        var form=new java.util.LinkedHashMap<String,Object>();form.put("productName","韧甲");
        assertThat(missingSubmission(form,List.of(),requiredSchema,json,true)).contains("制造地");
        assertThat(normalizeManufacturingLocation("China / 中国")).isEqualTo("China");
        assertThat(normalizeManufacturingLocation("México")).isEqualTo("Mexico");
        assertThat(normalizeManufacturingLocation("Other")).isNull();
    }
    @Test void generatedResearchHeadingUsesTheProjectNumberWhenTheTemplateCarriesTheSameName() {
        var source = Map.<String, Object>of("productName", "韧甲", "productCode", "PRD-42");
        var template = List.of(Map.<String, Object>of("key", "productName"));
        String original = "新品项目：韧甲（PRD-42）\r\n项目负责人：工程人员\r\n请保留补充说明";
        var form = new LinkedHashMap<String, Object>(Map.of("productName", "韧甲", "remark", original));

        MoldApplicationService.mapResearchRemarkHeading(form, source, template);
        assertThat(form.get("remark")).isEqualTo("新品项目编号：PRD-42\r\n项目负责人：工程人员\r\n请保留补充说明");

        MoldApplicationService.mapResearchRemarkHeading(form, source, List.of());
        assertThat(form.get("remark")).isEqualTo(original);

        form.put("productName", "另填的产品名");
        MoldApplicationService.mapResearchRemarkHeading(form, source, template);
        assertThat(form.get("remark")).isEqualTo(original);

        form.put("productName", "韧甲");
        form.put("remark", "新品项目：韧甲（PRD-42）请优先制作样板");
        MoldApplicationService.mapResearchRemarkHeading(form, source, template);
        assertThat(form.get("remark")).isEqualTo("新品项目：韧甲（PRD-42）请优先制作样板");
    }
    @Test void configuredFlowsStayDistinctAndForeignTemplatesAreNotAccepted(){
        var props=new MoldApplicationProperties();assertThat(props.processCodes()).containsExactly("PROC-89949932-19DE-48EB-A20B-2595CB0F804D","PROC-82114D4B-5F22-4FE9-913A-9A73852DA323","PROC-3C7897B6-E01C-4C22-9DE8-7042EBAF47FD");
        assertThat(props.supports("PROC-3C7897B6-E01C-4C22-9DE8-7042EBAF47FD")).isTrue();
        assertThat(props.supports("PROC-BD65F530-F66F-46B9-8F72-0567DD68F60C")).isFalse();
        assertThat(MoldApplicationMedia.researchCategory("image/png")).isEqualTo("key_photo");assertThat(MoldApplicationMedia.researchCategory("application/pdf")).isEqualTo("attachment");
    }
}
