package com.yuewei.plm.module.moldapplication;

import com.yuewei.plm.common.exception.BusinessException;
import com.yuewei.plm.common.util.RequestIdUtil;
import com.yuewei.plm.common.vo.ResponseVO;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.OffsetDateTime;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

@RestController @RequiredArgsConstructor @RequestMapping("/api/v1/integrations/dingtalk")
public class MoldApplicationConnectorController {
    private final MoldApplicationProperties props;private final MoldApplicationCodes codes;private final MoldApplicationService service;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private ObjectMapper objectMapper;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.yuewei.plm.module.integration.dingtalk.service.UnifiedDingTalkCodingService unified;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.yuewei.plm.module.integration.erp.catalog.DingTalkProductCodeCatalog productCatalog;
    void authenticate(String authorization){if(props.getConnectorToken().isBlank()||authorization==null||!MessageDigest.isEqual(("Bearer "+props.getConnectorToken()).getBytes(StandardCharsets.UTF_8),authorization.getBytes(StandardCharsets.UTF_8)))throw new BusinessException(40101,"连接器凭证无效");}
    public record Event(String processCode,String processInstanceId,String instanceId,boolean approved) {}
    public record ConnectorReservation(String requestId,String tipo,String model,Long phoneCodeItemId,String intent,Long productLineId,Long phoneModelId,String holeType,String structureDescription,Long relationId,Long relationVersion) {}
    public record PhoneModelResolution(String requestId,String modelName,String expectedCode,Boolean isNewModel,String brandName,String networkType) {}
    public record PhoneGroupResolution(Long productLineId,String tipo,String modelName) {}
    public record MoldCodeResolution(String requestId,String tipo,String model,String modelName,Long productLineId,Long phoneModelId,
                                     String phoneModelCode,Boolean isNewModel,String networkType,String intent,String holeType,String structureDescription,
                                     Long relationId,Long relationVersion,java.util.List<String> materialCodes,
                                     java.util.List<String> moldPrefixes,java.util.List<String> phoneCodes,
                                     java.util.List<String> submittedMoldCodes,Integer codeRuleVersion) {}
    public record CatalogResolution(Long productLineId,Long phoneModelId,String keyword,Integer page,Integer size) {}
    public record ProductCodesResolution(String modelName,String phoneModelCode,Long productLineId,String tipo) {}
    public record SyncRecord(String requestId,String approvalInstanceId,String system,String entityType,String entityCode,
                             String action,String status,Object requestPayload,Object responsePayload,String failureReason) {}
    @PostMapping("/mold-code-reservations") public ResponseVO<?> reserve(@RequestHeader(value="Authorization",required=false) String token,@RequestBody ConnectorReservation body,HttpServletRequest r){
        authenticate(token);if(!props.isCentralCodeEnabled())throw new BusinessException(50301,"中央编码服务尚未启用");
        if(body==null||body.requestId()==null||body.requestId().isBlank())throw MoldApplicationForms.invalid("请提供稳定的编码请求ID");
        if(!java.util.Set.of("new","reuse").contains(java.util.Objects.toString(body.intent(),"")))return pending(r,"请明确新开或沿用及工程依据，不按手机名称自动生成新编码");
        if(body.productLineId()==null||body.phoneModelId()==null)throw MoldApplicationForms.invalid("请明确实际款式和业务手机");
        if(unified==null)throw new BusinessException(50301,"PLM 统一编码服务暂不可用");
        if("reuse".equals(body.intent())&&(body.relationId()==null||body.relationVersion()==null))throw MoldApplicationForms.invalid("沿用必须明确工程确认关系及版本");
        if("new".equals(body.intent())&&body.relationId()!=null)throw MoldApplicationForms.invalid("新开与沿用依据不能混用");
        var result=unified.reserveMold(new com.yuewei.plm.module.integration.dingtalk.service.UnifiedDingTalkCodingService.MoldResolutionRequest(
            body.requestId(),body.tipo(),body.model(),null,body.productLineId(),body.phoneModelId(),null,false,null,body.intent(),body.holeType(),
            body.structureDescription(),body.relationId(),body.relationVersion(),null,null,null,null,2));
        var response=new java.util.LinkedHashMap<>(result);response.put("materialResolutionStatus",result.getOrDefault("materialCodes",java.util.List.of()).toString().isBlank()?"pending":"ready");response.put("externalWriteEnabled",false);
        return ResponseVO.success(response,RequestIdUtil.getRequestId(r),OffsetDateTime.now());
    }
    @PostMapping("/phone-models/resolve") public ResponseVO<?> resolvePhone(@RequestHeader(value="Authorization",required=false) String token,@RequestBody PhoneModelResolution body,HttpServletRequest r){
        authenticate(token);if(!props.isCentralCodeEnabled())throw new BusinessException(50301,"中央编码服务尚未启用");if(unified==null)throw new BusinessException(50301,"PLM 统一编码服务暂不可用");
        var result=unified.resolvePhone(new com.yuewei.plm.module.integration.dingtalk.service.UnifiedDingTalkCodingService.PhoneRequest(body.requestId(),body.modelName(),body.expectedCode(),body.isNewModel(),body.brandName(),body.networkType()));
        return ResponseVO.success(result,RequestIdUtil.getRequestId(r),OffsetDateTime.now());
    }
    @PostMapping("/phone-model-groups/resolve") public ResponseVO<?> resolvePhoneGroup(@RequestHeader(value="Authorization",required=false) String token,@RequestBody PhoneGroupResolution body,HttpServletRequest r){
        authenticate(token);if(!props.isCentralCodeEnabled())throw new BusinessException(50301,"中央编码服务尚未启用");if(unified==null)throw new BusinessException(50301,"PLM 统一编码服务暂不可用");
        var result=unified.resolvePhoneGroup(new com.yuewei.plm.module.integration.dingtalk.service.UnifiedDingTalkCodingService.PhoneGroupRequest(body.productLineId(),body.tipo(),body.modelName()));
        return ResponseVO.success(result,RequestIdUtil.getRequestId(r),OffsetDateTime.now());
    }
    @PostMapping("/mold-code-resolution") public ResponseVO<?> resolveMold(@RequestHeader(value="Authorization",required=false) String token,@RequestBody MoldCodeResolution body,HttpServletRequest r){
        authenticate(token);if(!props.isCentralCodeEnabled())throw new BusinessException(50301,"中央编码服务尚未启用");if(unified==null)throw new BusinessException(50301,"PLM 统一编码服务暂不可用");
        var result=unified.resolveLegacyMold(new com.yuewei.plm.module.integration.dingtalk.service.UnifiedDingTalkCodingService.MoldResolutionRequest(body.requestId(),body.tipo(),body.model(),body.modelName(),body.productLineId(),body.phoneModelId(),body.phoneModelCode(),body.isNewModel(),body.networkType(),body.intent(),body.holeType(),body.structureDescription(),body.relationId(),body.relationVersion(),body.materialCodes(),body.moldPrefixes(),body.phoneCodes(),body.submittedMoldCodes(),body.codeRuleVersion()));
        return ResponseVO.success(result,RequestIdUtil.getRequestId(r),OffsetDateTime.now());
    }
    @PostMapping("/catalog") public ResponseVO<?> catalog(@RequestHeader(value="Authorization",required=false) String token,@RequestBody(required=false) CatalogResolution body,HttpServletRequest r){
        authenticate(token);if(!props.isCentralCodeEnabled())throw new BusinessException(50301,"中央编码服务尚未启用");if(unified==null)throw new BusinessException(50301,"PLM 统一编码服务暂不可用");
        var result=unified.catalog(body==null?null:new com.yuewei.plm.module.integration.dingtalk.service.UnifiedDingTalkCodingService.CatalogRequest(body.productLineId(),body.phoneModelId(),body.keyword(),body.page(),body.size()));
        return ResponseVO.success(result,RequestIdUtil.getRequestId(r),OffsetDateTime.now());
    }
    @PostMapping("/product-codes/resolve") public ResponseVO<?> productCodes(@RequestHeader(value="Authorization",required=false) String token,@RequestBody ProductCodesResolution body,HttpServletRequest r){
        authenticate(token);if(!props.isCentralCodeEnabled())throw new BusinessException(50301,"中央编码服务尚未启用");if(productCatalog==null)throw new BusinessException(50301,"PLM 产品编码目录服务暂不可用");
        if(body==null||body.modelName()==null||body.modelName().isBlank()||body.phoneModelCode()==null||!body.phoneModelCode().matches("[0-9]{4}"))throw MoldApplicationForms.invalid("请提供型号名称及四位 PLM 手机码");
        return ResponseVO.success(productCatalog.resolve(body.modelName(),body.phoneModelCode(),body.productLineId(),body.tipo()),RequestIdUtil.getRequestId(r),OffsetDateTime.now());
    }
    @PostMapping("/sync-records") public ResponseVO<?> syncRecord(@RequestHeader(value="Authorization",required=false) String token,@RequestBody SyncRecord body,HttpServletRequest r){
        authenticate(token);if(!props.isCentralCodeEnabled())throw new BusinessException(50301,"中央编码服务尚未启用");if(unified==null)throw new BusinessException(50301,"PLM 同步台账暂不可用");
        if(body==null||body.requestId()==null||body.requestId().isBlank()||body.system()==null||!java.util.Set.of("erp","crm").contains(body.system().toLowerCase(java.util.Locale.ROOT))||body.entityCode()==null||body.entityCode().isBlank())throw MoldApplicationForms.invalid("同步台账信息不完整");
        ObjectMapper mapper=objectMapper==null?new ObjectMapper():objectMapper;
        var result=unified.recordSync(new com.yuewei.plm.module.integration.dingtalk.service.UnifiedDingTalkCodingService.SyncRecordRequest(
            body.requestId(),body.approvalInstanceId(),body.system(),body.entityType(),body.entityCode(),body.action(),body.status(),
            mapper.valueToTree(body.requestPayload()),mapper.valueToTree(body.responsePayload()),body.failureReason()));
        return ResponseVO.success(result,RequestIdUtil.getRequestId(r),OffsetDateTime.now());
    }
    @PostMapping("/sync-records/claim") public ResponseVO<?> claimSync(@RequestHeader(value="Authorization",required=false) String token,@RequestBody SyncRecord body,HttpServletRequest r){
        authenticate(token);if(!props.isCentralCodeEnabled())throw new BusinessException(50301,"中央编码服务尚未启用");if(unified==null)throw new BusinessException(50301,"PLM 同步台账暂不可用");
        if(body==null||body.requestId()==null||body.requestId().isBlank()||body.system()==null||!java.util.Set.of("erp","crm").contains(body.system().toLowerCase(java.util.Locale.ROOT))||body.entityCode()==null||body.entityCode().isBlank())throw MoldApplicationForms.invalid("同步台账信息不完整");
        ObjectMapper mapper=objectMapper==null?new ObjectMapper():objectMapper;
        var result=unified.claimSync(new com.yuewei.plm.module.integration.dingtalk.service.UnifiedDingTalkCodingService.SyncRecordRequest(
            body.requestId(),body.approvalInstanceId(),body.system(),body.entityType(),body.entityCode(),body.action(),body.status(),
            mapper.valueToTree(body.requestPayload()),mapper.valueToTree(body.responsePayload()),body.failureReason()));
        return ResponseVO.success(result,RequestIdUtil.getRequestId(r),OffsetDateTime.now());
    }
    private ResponseVO<?> pending(HttpServletRequest r,String reason){return ResponseVO.success(Map.of("resolutionStatus","pending","materialResolutionStatus","pending","reason",reason,"externalWriteEnabled",false),RequestIdUtil.getRequestId(r),OffsetDateTime.now());}
    @PostMapping("/mold-events") public ResponseVO<?> event(@RequestHeader(value="Authorization",required=false) String token,@RequestBody Event body,HttpServletRequest r){authenticate(token);return ResponseVO.success(service.callback(body.processInstanceId()!=null?body.processInstanceId():body.instanceId(),body.processCode(),body.approved()),RequestIdUtil.getRequestId(r),OffsetDateTime.now());}
}
