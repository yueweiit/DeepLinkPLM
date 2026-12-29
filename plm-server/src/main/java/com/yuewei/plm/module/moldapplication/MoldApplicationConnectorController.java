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
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.yuewei.plm.module.integration.crm.catalog.DingTalkCrmSkuDelivery crmSkuDelivery;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.yuewei.plm.module.integration.crm.catalog.CrmCatalogService crmCatalogService;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private DingTalkConnectorMasterDataService connectorMasterData;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private DingTalkExternalSyncCoordinator externalSyncCoordinator;
    void authenticate(String authorization){if(props.getConnectorToken().isBlank()||authorization==null||!MessageDigest.isEqual(("Bearer "+props.getConnectorToken()).getBytes(StandardCharsets.UTF_8),authorization.getBytes(StandardCharsets.UTF_8)))throw new BusinessException(40101,"连接器凭证无效");}
    public record Event(String processCode,String processInstanceId,String instanceId,boolean approved) {}
    public record ConnectorReservation(String requestId,String tipo,String model,Long phoneCodeItemId,String intent,Long productLineId,Long phoneModelId,String holeType,String structureDescription,Long relationId,Long relationVersion) {}
    public record PhoneModelResolution(String requestId,String modelName,String expectedCode,Boolean isNewModel,
                                       String brandName,String networkType,String factoryName) {}
    public record PhoneGroupResolution(Long productLineId,String tipo,String modelName) {}
    public record MoldCodeResolution(String requestId,String tipo,String model,String modelName,Long productLineId,Long phoneModelId,
                                     String phoneModelCode,Boolean isNewModel,String networkType,String intent,String holeType,String structureDescription,
                                     Long relationId,Long relationVersion,java.util.List<String> materialCodes,
                                     java.util.List<String> moldPrefixes,java.util.List<String> phoneCodes,
                                     java.util.List<String> submittedMoldCodes,Integer codeRuleVersion,String brandName) {}
    public record CatalogResolution(Long productLineId,Long phoneModelId,String keyword,Integer page,Integer size) {}
    public record ProductCodesResolution(String modelName,String phoneModelCode,Long productLineId,String tipo) {}
    public record CrmSkuPreparation(long productLineId,long skuId,String itemCode) {}
    public record ExternalCrmSkuPreparation(long productLineId,String itemCode,String productSpecificCode,
                                            String phoneModelCode,String colorCode,String productName,
                                            String brandName,String modelName,String colorName) {}
    public record CrmSkuPermit(java.util.UUID permit,boolean outcomeKnown) {}
    public record ErpItemResolution(long productLineId,String kind,String itemCode) {}
    public record ErpItemReconciliation(long productLineId,String kind,String itemCode,String erpBaseUrl,String groupName) {}
    public record SyncRecord(String requestId,String approvalInstanceId,String system,String entityType,String entityCode,
                             String action,String status,Object requestPayload,Object responsePayload,String failureReason) {}
    public record ExternalSyncClaim(String system,String target,String entityType,String entityCode,String requestId,
                                   String approvalInstanceId,String identityKey,String source,Object identity,Object requestPayload) {}
    public record ExternalSyncComplete(String system,String target,String entityType,String entityCode,String requestId,
                                       String leaseToken,String status,String externalId,Object responsePayload,String failureReason) {}
    public record ExternalCrmSkuResolution(long productLineId,String itemCode,String productSpecificCode,
                                           String phoneModelCode,String colorCode,String productName,
                                           String brandName,String modelName,String colorName,
                                           String crmBaseUrl,boolean rememberReceipt) {}
    public record ApprovalMoldStatusRequest(long productLineId,String requestId,java.util.List<String> skuCodes,boolean retryRequested) {}
    public record ApprovalMoldStatusQuery(long productLineId,long jobId) {}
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
        var result=unified.resolvePhone(new com.yuewei.plm.module.integration.dingtalk.service.UnifiedDingTalkCodingService.PhoneRequest(
            body.requestId(),body.modelName(),body.expectedCode(),body.isNewModel(),body.brandName(),body.networkType(),body.factoryName()));
        return ResponseVO.success(result,RequestIdUtil.getRequestId(r),OffsetDateTime.now());
    }
    @PostMapping("/phone-model-groups/resolve") public ResponseVO<?> resolvePhoneGroup(@RequestHeader(value="Authorization",required=false) String token,@RequestBody PhoneGroupResolution body,HttpServletRequest r){
        authenticate(token);if(!props.isCentralCodeEnabled())throw new BusinessException(50301,"中央编码服务尚未启用");if(unified==null)throw new BusinessException(50301,"PLM 统一编码服务暂不可用");
        var result=unified.resolvePhoneGroup(new com.yuewei.plm.module.integration.dingtalk.service.UnifiedDingTalkCodingService.PhoneGroupRequest(body.productLineId(),body.tipo(),body.modelName()));
        return ResponseVO.success(result,RequestIdUtil.getRequestId(r),OffsetDateTime.now());
    }
    @PostMapping("/mold-code-resolution") public ResponseVO<?> resolveMold(@RequestHeader(value="Authorization",required=false) String token,@RequestBody MoldCodeResolution body,
            @RequestParam(defaultValue="false") boolean includeErpItems,HttpServletRequest r){
        authenticate(token);if(!props.isCentralCodeEnabled())throw new BusinessException(50301,"中央编码服务尚未启用");if(unified==null)throw new BusinessException(50301,"PLM 统一编码服务暂不可用");
        Integer version = body.codeRuleVersion();
        if (includeErpItems && version == null && body.submittedMoldCodes() != null) {
            boolean hasHole = body.holeType() != null && !body.holeType().isBlank();
            boolean v2Code = body.submittedMoldCodes().stream().anyMatch(code -> !com.yuewei.plm.common.util.ProductBusinessCodeGenerator.moldHoleMarker(code).isBlank());
            version = v2Code || !hasHole ? 2 : null;
        }
        var resolution=new com.yuewei.plm.module.integration.dingtalk.service.UnifiedDingTalkCodingService.MoldResolutionRequest(body.requestId(),body.tipo(),body.model(),body.modelName(),body.productLineId(),body.phoneModelId(),body.phoneModelCode(),body.isNewModel(),body.networkType(),body.intent(),body.holeType(),body.structureDescription(),body.relationId(),body.relationVersion(),body.materialCodes(),body.moldPrefixes(),body.phoneCodes(),body.submittedMoldCodes(),version);
        var result = includeErpItems ? unified.verifyApprovedMold(resolution,body.brandName())
                : unified.resolveLegacyMold(resolution);
        if (includeErpItems && productCatalog != null) {
            result = new java.util.LinkedHashMap<>(result);
            result.put("erpItems", productCatalog.molds(result, body.productLineId(), body.tipo()));
        }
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
    @PostMapping("/approval-events/crm-mold-status")
    public ResponseVO<?> enqueueApprovalMoldStatus(@RequestHeader(value="Authorization",required=false) String token,@RequestBody ApprovalMoldStatusRequest body,HttpServletRequest request){
        authenticate(token);if(crmCatalogService==null)throw new BusinessException(50301,"CRM 商品同步服务暂不可用");
        long job=crmCatalogService.enqueueApprovalMoldStatusFromConnector(body.productLineId(),body.requestId(),body.skuCodes(),body.retryRequested());
        return ResponseVO.success(Map.of("jobId",job),RequestIdUtil.getRequestId(request),OffsetDateTime.now());
    }
    @PostMapping("/approval-events/crm-mold-status/status")
    public ResponseVO<?> approvalMoldStatus(@RequestHeader(value="Authorization",required=false) String token,@RequestBody ApprovalMoldStatusQuery body,HttpServletRequest request){
        authenticate(token);if(crmCatalogService==null)throw new BusinessException(50301,"CRM 商品同步服务暂不可用");
        return ResponseVO.success(crmCatalogService.approvalMoldStatusJobFromConnector(body.productLineId(),body.jobId()),RequestIdUtil.getRequestId(request),OffsetDateTime.now());
    }
    @PostMapping("/crm-skus/prepare")
    public ResponseVO<?> prepareCrmSku(@RequestHeader(value="Authorization",required=false) String token,
                                       @RequestBody CrmSkuPreparation body,HttpServletRequest request) {
        authenticate(token);
        if (crmSkuDelivery==null) throw new BusinessException(50301,"PLM CRM 建档服务暂不可用");
        return ResponseVO.success(crmSkuDelivery.prepare(body.productLineId(),body.skuId(),body.itemCode()),
                RequestIdUtil.getRequestId(request),OffsetDateTime.now());
    }

    @PostMapping("/crm-skus/external/prepare")
    public ResponseVO<?> prepareExternalCrmSku(@RequestHeader(value="Authorization",required=false) String token,
                                               @RequestBody ExternalCrmSkuPreparation body,HttpServletRequest request) {
        authenticate(token);
        if (crmSkuDelivery==null) throw new BusinessException(50301,"PLM CRM 建档服务暂不可用");
        return ResponseVO.success(crmSkuDelivery.prepareExternal(body.productLineId(),body.itemCode(),
                body.productSpecificCode(),body.phoneModelCode(),body.colorCode(),body.productName(),
                body.brandName(),body.modelName(),body.colorName()),
                RequestIdUtil.getRequestId(request),OffsetDateTime.now());
    }

    @PostMapping("/crm-skus/begin")
    public ResponseVO<?> beginCrmSku(@RequestHeader(value="Authorization",required=false) String token,
                                     @RequestBody CrmSkuPermit body,HttpServletRequest request) {
        authenticate(token);
        if (crmSkuDelivery==null) throw new BusinessException(50301,"PLM CRM 建档服务暂不可用");
        return ResponseVO.success(crmSkuDelivery.begin(body.permit()),RequestIdUtil.getRequestId(request),OffsetDateTime.now());
    }

    @PostMapping("/crm-skus/finish")
    public ResponseVO<?> finishCrmSku(@RequestHeader(value="Authorization",required=false) String token,
                                      @RequestBody CrmSkuPermit body,HttpServletRequest request) {
        authenticate(token);
        if (crmSkuDelivery==null) throw new BusinessException(50301,"PLM CRM 建档服务暂不可用");
        return ResponseVO.success(crmSkuDelivery.finish(body.permit(),body.outcomeKnown()),
                RequestIdUtil.getRequestId(request),OffsetDateTime.now());
    }

    @PostMapping("/erp-items/resolve")
    public ResponseVO<?> resolveErpItem(@RequestHeader(value="Authorization",required=false) String token,
                                       @RequestBody ErpItemResolution body,HttpServletRequest request) {
        authenticate(token);
        if (!props.isCentralCodeEnabled() || productCatalog==null) throw new BusinessException(50301,"PLM ERP 目录服务暂不可用");
        return ResponseVO.success(productCatalog.resolveErpItem(body.productLineId(),body.kind(),body.itemCode()),
                RequestIdUtil.getRequestId(request),OffsetDateTime.now());
    }

    @PostMapping("/erp-items/reconcile")
    public ResponseVO<?> reconcileErpItem(@RequestHeader(value="Authorization",required=false) String token,
                                          @RequestBody ErpItemReconciliation body,HttpServletRequest request) {
        authenticate(token);
        if (productCatalog==null) throw new BusinessException(50301,"PLM ERP 目录服务暂不可用");
        return ResponseVO.success(productCatalog.reconcile(body.productLineId(),body.kind(),body.itemCode(),
                body.erpBaseUrl(),body.groupName()),RequestIdUtil.getRequestId(request),OffsetDateTime.now());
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
    @GetMapping("/master-data/snapshot") public ResponseVO<?> masterDataSnapshot(@RequestHeader(value="Authorization",required=false) String token,HttpServletRequest r){
        authenticate(token);if(!props.isCentralCodeEnabled())throw new BusinessException(50301,"中央编码服务尚未启用");
        if(connectorMasterData==null)throw new BusinessException(50301,"PLM 主数据快照暂不可用");
        return ResponseVO.success(connectorMasterData.snapshot(),RequestIdUtil.getRequestId(r),OffsetDateTime.now());
    }
    @PostMapping("/external-sync/claim") public ResponseVO<?> claimExternalSync(@RequestHeader(value="Authorization",required=false) String token,@RequestBody ExternalSyncClaim body,HttpServletRequest r){
        authenticate(token);if(!props.isCentralCodeEnabled())throw new BusinessException(50301,"中央编码服务尚未启用");
        if(externalSyncCoordinator==null)throw new BusinessException(50301,"外部同步认领暂不可用");
        ObjectMapper mapper=objectMapper==null?new ObjectMapper():objectMapper;
        var result=externalSyncCoordinator.claim(new DingTalkExternalSyncCoordinator.ClaimRequest(
            body.system(),body.target(),body.entityType(),body.entityCode(),body.requestId(),body.approvalInstanceId(),
            body.identityKey(),body.source(),mapper.valueToTree(body.identity()),mapper.valueToTree(body.requestPayload())));
        return ResponseVO.success(result,RequestIdUtil.getRequestId(r),OffsetDateTime.now());
    }
    @PostMapping("/external-sync/complete") public ResponseVO<?> completeExternalSync(@RequestHeader(value="Authorization",required=false) String token,@RequestBody ExternalSyncComplete body,HttpServletRequest r){
        authenticate(token);if(!props.isCentralCodeEnabled())throw new BusinessException(50301,"中央编码服务尚未启用");
        if(externalSyncCoordinator==null)throw new BusinessException(50301,"外部同步认领暂不可用");
        ObjectMapper mapper=objectMapper==null?new ObjectMapper():objectMapper;
        var result=externalSyncCoordinator.complete(new DingTalkExternalSyncCoordinator.CompleteRequest(
            body.system(),body.target(),body.entityType(),body.entityCode(),body.requestId(),body.leaseToken(),body.status(),
            body.externalId(),mapper.valueToTree(body.responsePayload()),body.failureReason()));
        return ResponseVO.success(result,RequestIdUtil.getRequestId(r),OffsetDateTime.now());
    }
    @PostMapping("/external-sync/crm-skus/reconcile") public ResponseVO<?> reconcileExternalCrmSku(
            @RequestHeader(value="Authorization",required=false) String token,@RequestBody ExternalCrmSkuResolution body,HttpServletRequest r){
        authenticate(token);if(!props.isCentralCodeEnabled())throw new BusinessException(50301,"中央编码服务尚未启用");
        if(crmSkuDelivery==null)throw new BusinessException(50301,"PLM CRM 核验服务暂不可用");
        var result=crmSkuDelivery.reconcileExternal(body.productLineId(),body.itemCode(),body.productSpecificCode(),
            body.phoneModelCode(),body.colorCode(),body.productName(),body.brandName(),body.modelName(),body.colorName(),
            body.crmBaseUrl(),body.rememberReceipt());
        return ResponseVO.success(result,RequestIdUtil.getRequestId(r),OffsetDateTime.now());
    }
    private ResponseVO<?> pending(HttpServletRequest r,String reason){return ResponseVO.success(Map.of("resolutionStatus","pending","materialResolutionStatus","pending","reason",reason,"externalWriteEnabled",false),RequestIdUtil.getRequestId(r),OffsetDateTime.now());}
    @PostMapping("/mold-events") public ResponseVO<?> event(@RequestHeader(value="Authorization",required=false) String token,@RequestBody Event body,HttpServletRequest r){authenticate(token);return ResponseVO.success(service.callback(body.processInstanceId()!=null?body.processInstanceId():body.instanceId(),body.processCode(),body.approved()),RequestIdUtil.getRequestId(r),OffsetDateTime.now());}
}
