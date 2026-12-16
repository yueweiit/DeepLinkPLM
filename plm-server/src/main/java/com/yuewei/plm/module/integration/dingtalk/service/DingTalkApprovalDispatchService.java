package com.yuewei.plm.module.integration.dingtalk.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuewei.plm.common.constant.ErrorCodeConstants;
import com.yuewei.plm.common.exception.BusinessException;
import com.yuewei.plm.module.integration.dingtalk.config.DingTalkIntegrationProperties;
import com.yuewei.plm.module.integration.dingtalk.dto.DingTalkApprovalCallbackDTO;
import com.yuewei.plm.module.integration.dingtalk.dto.DingTalkModelVariantReceiveDTO;
import com.yuewei.plm.module.integration.dingtalk.dto.DingTalkProductLineReceiveDTO;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

@Service
@RequiredArgsConstructor
public class DingTalkApprovalDispatchService {
    @org.springframework.beans.factory.annotation.Autowired
    private com.yuewei.plm.module.moldapplication.MoldApplicationService moldApplications;
    private final DingTalkIntegrationProperties properties;
    private final DingTalkProductLineService productLineService;
    private final DingTalkModelVariantService modelVariantService;
    private final ObjectMapper objectMapper;

    public Object dispatch(DingTalkApprovalCallbackDTO dto) {
        if (!properties.isEnabled()) {
            throw validation("钉钉集成未启用");
        }
        if(moldApplications!=null&&moldApplications.enabled()&&moldApplications.supportsProcess(dto.getProcessCode())) {
            return moldApplications.callback(dto.getApprovalInstanceId(),dto.getProcessCode(),"approved".equals(dto.getApprovalStatus()));
        }
        if (properties.getProductLineProcessCode().equals(dto.getProcessCode())) {
            return productLineService.receive(toProductLine(dto));
        }
        if (properties.getModelVariantProcessCode().equals(dto.getProcessCode())) {
            return modelVariantService.receive(toModelVariant(dto));
        }
        throw validation("未支持的钉钉审批流程: " + dto.getProcessCode());
    }

    private DingTalkProductLineReceiveDTO toProductLine(DingTalkApprovalCallbackDTO source) {
        source.setForm(effectiveForm(source));
        source.setApplicant(effectiveApplicant(source));
        DingTalkProductLineReceiveDTO dto = new DingTalkProductLineReceiveDTO();
        dto.setApprovalInstanceId(externalInstanceId(source));
        dto.setTaskId(text(source.getForm(), "taskId", "approvalTaskId", "审批任务ID"));
        dto.setApprovalTaskId(StringUtils.hasText(source.getApprovalTaskId()) ? source.getApprovalTaskId() : dto.getTaskId());
        dto.setApprovalNo(source.getApprovalNo());
        dto.setProcessCode(source.getProcessCode());
        dto.setApprovalStatus(source.getApprovalStatus());
        dto.setProductName(requiredText(source.getForm(), "productName", "产品名称", "新产品名称"));
        dto.setProductCodePrefix(text(source.getForm(), "productCodePrefix", "产品编码前缀", "编码前缀"));
        dto.setExpectedDeliveryDate(date(source.getForm(), "expectedDeliveryDate", "预计交付时间", "预计交付日期"));
        dto.setMoldCodePrefix(text(source.getForm(), "moldCodePrefix", "模具编码前缀"));
        dto.setProductionColors(text(source.getForm(), "productionColors", "productionColor", "color", "生产颜色"));
        dto.setMoldMaterials(text(source.getForm(), "moldMaterials", "moldMaterial", "material", "模具生产材质", "模具生产材料"));
        dto.setSourceApprovedAt(toLocalDateTime(source));
        dto.setFormUrl(source.getFormUrl());
        if (source.getApplicant() != null) {
            dto.setApplicantUserId(source.getApplicant().getUserId());
            dto.setApplicantUserName(source.getApplicant().getUserName());
            dto.setApplicantDepartmentName(source.getApplicant().getDepartmentName());
        }
        dto.setRemark(text(source.getForm(), "remark", "备注"));
        dto.setAttachments(source.getAttachments());
        dto.setSourcePayloadJson(sourcePayload(source));
        return dto;
    }

    private DingTalkModelVariantReceiveDTO toModelVariant(DingTalkApprovalCallbackDTO source) {
        source.setForm(effectiveForm(source));
        source.setApplicant(effectiveApplicant(source));
        DingTalkModelVariantReceiveDTO dto = new DingTalkModelVariantReceiveDTO();
        dto.setDingTalkApprovalNo(StringUtils.hasText(source.getApprovalNo()) ? source.getApprovalNo() : externalInstanceId(source));
        dto.setApprovalInstanceId(externalInstanceId(source));
        dto.setTaskId(text(source.getForm(), "taskId", "approvalTaskId", "审批任务ID"));
        dto.setApprovalTaskId(StringUtils.hasText(source.getApprovalTaskId()) ? source.getApprovalTaskId() : dto.getTaskId());
        dto.setProcessCode(source.getProcessCode());
        dto.setApprovalStatus(source.getApprovalStatus());
        dto.setParentProductId(optionalLong(source.getForm(), "parentProductId", "parent_product_id", "来源产品ID", "父产品ID"));
        dto.setModel(requiredText(source.getForm(), "Modelos 型号", "Modelos型号", "model", "modelos", "型号"));
        dto.setNetworkType(text(source.getForm(), "networkType", "网络制式", "手机网络制式"));
        dto.setTipo(requiredText(source.getForm(), "tipo", "Tipo 类型", "产品类型", "类型"));
        dto.setMoldMarking(text(source.getForm(), "Selle en el molde 模具印字", "Selle en el molde模具印字", "模具印字", "moldMarking"));
        dto.setProductSpecificCode(text(source.getForm(), "productSpecificCode", "产品特定编码"));
        dto.setPhoneModelMemberId(optionalLong(source.getForm(), "phoneModelMemberId", "phoneModelId", "标准手机型号ID"));
        dto.setPhoneBrandName(text(source.getForm(), "phoneBrandName", "brandName", "手机品牌", "品牌"));
        dto.setPhoneModelCode(text(source.getForm(), "phoneModelCode", "手机型号编码"));
        dto.setIsNewModel(booleanValue(source.getForm(), "isNewModel", "newModel", "是否为新型号（模具印字）", "是否新型号", "是否是新型号"));
        dto.setCodeRuleVersion(optionalInteger(source.getForm(), "codeRuleVersion", "编码规则版本"));
        dto.setMoldIntent(text(source.getForm(), "moldIntent", "开模方式"));
        dto.setStructureDescription(text(source.getForm(), "structureDescription", "结构说明"));
        dto.setRelationId(optionalLong(source.getForm(), "relationId", "共模关系ID"));
        dto.setRelationVersion(optionalLong(source.getForm(), "relationVersion", "共模关系版本"));
        dto.setMaterialCodes(list(source.getForm(), "materialCodes", "材质编码"));
        dto.setMoldCodes(text(source.getForm(), "moldCodes", "generatedCode", "生成的编码", "模具编码"));
        dto.setPriority(text(source.getForm(), "priority", "优先级"));
        dto.setManufacturingLocation(text(source.getForm(), "manufacturingLocation", "生产地点"));
        dto.setExpectedDeliveryDate(date(source.getForm(), "expectedDeliveryDate", "预计交付时间", "预计交付日期"));
        dto.setSourceApprovedAt(toLocalDateTime(source));
        dto.setReferenceUrl(source.getFormUrl());
        dto.setRemark(text(source.getForm(), "remark", "备注"));
        dto.setAttachments(source.getAttachments());
        dto.setSourcePayloadJson(sourcePayload(source));
        dto.setCreatedBy(source.getApplicant() != null && StringUtils.hasText(source.getApplicant().getUserName())
            ? source.getApplicant().getUserName()
            : "dingtalk");
        return dto;
    }

    private Map<String, Object> effectiveForm(DingTalkApprovalCallbackDTO source) {
        Map<String, Object> form = new LinkedHashMap<>();
        if (source.getForm() != null) {
            form.putAll(source.getForm());
        }
        putIfMissing(form, "parentProductId", source.getParentProductId());
        putIfMissing(form, "taskId", source.getTaskId());
        putIfMissing(form, "approvalTaskId", source.getApprovalTaskId());
        putIfMissing(form, "tipo", source.getTipo());
        putIfMissing(form, "model", source.getModel());
        putIfMissing(form, "moldMarking", source.getMoldMarking());
        putIfMissing(form, "moldCodes", source.getMoldCodes());
        putIfMissing(form, "isNewModel", source.getIsNewModel());
        putIfMissing(form, "networkType", source.getNetworkType());
        putIfMissing(form, "phoneBrandName", source.getPhoneBrandName());
        putIfMissing(form, "phoneModelMemberId", source.getPhoneModelMemberId());
        putIfMissing(form, "productSpecificCode", source.getProductSpecificCode());
        putIfMissing(form, "phoneModelCode", source.getPhoneModelCode());
        putIfMissing(form, "codeRuleVersion", source.getCodeRuleVersion());
        putIfMissing(form, "moldIntent", source.getMoldIntent());
        putIfMissing(form, "structureDescription", source.getStructureDescription());
        putIfMissing(form, "relationId", source.getRelationId());
        putIfMissing(form, "relationVersion", source.getRelationVersion());
        putIfMissing(form, "generatedCode", source.getGeneratedCode());
        putIfMissing(form, "expectedDeliveryDate", source.getExpectedDeliveryDate());
        putIfMissing(form, "productName", source.getProductName());
        putIfMissing(form, "productCodePrefix", source.getProductCodePrefix());
        putIfMissing(form, "moldCodePrefix", source.getMoldCodePrefix());
        putIfMissing(form, "productionColors", source.getProductionColors());
        putIfMissing(form, "moldMaterials", source.getMoldMaterials());
        putIfMissing(form, "remark", source.getRemark());
        return form;
    }

    private DingTalkApprovalCallbackDTO.Applicant effectiveApplicant(DingTalkApprovalCallbackDTO source) {
        DingTalkApprovalCallbackDTO.Applicant applicant = source.getApplicant();
        if (applicant == null && (hasValue(source.getUserId()) || hasValue(source.getUserName()) || hasValue(source.getDepartmentName()))) {
            applicant = new DingTalkApprovalCallbackDTO.Applicant();
        }
        if (applicant != null) {
            if (!StringUtils.hasText(applicant.getUserId())) applicant.setUserId(source.getUserId());
            if (!StringUtils.hasText(applicant.getUserName())) applicant.setUserName(source.getUserName());
            if (!StringUtils.hasText(applicant.getDepartmentName())) applicant.setDepartmentName(source.getDepartmentName());
        }
        return applicant;
    }

    private void putIfMissing(Map<String, Object> form, String key, Object value) {
        if (!form.containsKey(key) && hasValue(value)) {
            form.put(key, value);
        }
    }

    private boolean hasValue(Object value) {
        return value != null && (!(value instanceof String text) || StringUtils.hasText(text));
    }

    private Boolean booleanValue(Map<String, Object> form, String... keys) {
        String value = text(form, keys);
        if (!StringUtils.hasText(value)) return null;
        String normalized = value.trim().toLowerCase(java.util.Locale.ROOT);
        if (Set.of("true", "1", "yes", "y", "是", "新型号", "si", "sí").contains(normalized)) return true;
        if (Set.of("false", "0", "no", "n", "否", "旧型号", "否，新型号").contains(normalized)) return false;
        return null;
    }

    private String text(Map<String, Object> form, String... keys) {
        if (form == null) return null;
        for (String key : keys) {
            Object value = form.get(key);
            if (value instanceof List<?> values) {
                String joined = values.stream()
                    .map(String::valueOf)
                    .map(String::trim)
                    .filter(StringUtils::hasText)
                    .collect(java.util.stream.Collectors.joining(","));
                if (StringUtils.hasText(joined)) return joined;
            }
            if (value != null && StringUtils.hasText(String.valueOf(value))) {
                return String.valueOf(value).trim();
            }
        }
        return null;
    }

    private String requiredText(Map<String, Object> form, String... keys) {
        String value = text(form, keys);
        if (!StringUtils.hasText(value)) {
            throw validation("钉钉审批表缺少字段: " + String.join("/", keys));
        }
        return value;
    }

    private Long requiredLong(Map<String, Object> form, String... keys) {
        String value = requiredText(form, keys);
        try {
            return Long.valueOf(value);
        } catch (NumberFormatException ex) {
            throw validation("钉钉审批表字段不是有效数字: " + String.join("/", keys));
        }
    }

    private Long optionalLong(Map<String, Object> form, String... keys) {
        String value = text(form, keys);
        if (!StringUtils.hasText(value)) {
            return null;
        }
        try {
            return Long.valueOf(value);
        } catch (NumberFormatException ex) {
            throw validation("钉钉审批表字段不是有效数字: " + String.join("/", keys));
        }
    }

    private Integer optionalInteger(Map<String, Object> form, String... keys) {
        String value = text(form, keys);
        if (!StringUtils.hasText(value)) return null;
        try {
            return Integer.valueOf(value);
        } catch (NumberFormatException ex) {
            throw validation("钉钉审批表字段不是有效版本号: " + String.join("/", keys));
        }
    }

    @SuppressWarnings("unchecked")
    private List<String> list(Map<String, Object> form, String... keys) {
        Object value = null;
        if (form != null) {
            for (String key : keys) {
                value = form.get(key);
                if (value != null) break;
            }
        }
        if (value instanceof List<?> values) {
            return values.stream().map(String::valueOf).filter(StringUtils::hasText).toList();
        }
        if (value != null && StringUtils.hasText(String.valueOf(value))) {
            return Arrays.stream(String.valueOf(value).split("[,;，；\\r\\n\\t ]+"))
                .filter(StringUtils::hasText)
                .toList();
        }
        return List.of();
    }

    private LocalDate date(Map<String, Object> form, String... keys) {
        String value = text(form, keys);
        if (!StringUtils.hasText(value)) {
            return null;
        }
        String normalized = value.trim().replace('/', '-').replace('.', '-');
        int timeSeparator = normalized.indexOf('T');
        if (timeSeparator > 0) {
            normalized = normalized.substring(0, timeSeparator);
        }
        int blankSeparator = normalized.indexOf(' ');
        if (blankSeparator > 0) {
            normalized = normalized.substring(0, blankSeparator);
        }
        String[] parts = normalized.split("-");
        if (parts.length != 3) {
            throw validation("钉钉审批表日期格式错误: " + String.join("/", keys));
        }
        try {
            return LocalDate.of(
                Integer.parseInt(parts[0]),
                Integer.parseInt(parts[1]),
                Integer.parseInt(parts[2])
            );
        } catch (NumberFormatException | DateTimeException ex) {
            throw validation("钉钉审批表日期格式错误: " + String.join("/", keys));
        }
    }

    private LocalDateTime toLocalDateTime(DingTalkApprovalCallbackDTO source) {
        return source.getApprovedAt() == null ? null : source.getApprovedAt().toLocalDateTime();
    }

    private String externalInstanceId(DingTalkApprovalCallbackDTO source) {
        if (StringUtils.hasText(source.getApprovalInstanceId())) return source.getApprovalInstanceId();
        if (StringUtils.hasText(source.getApprovalNo())) return source.getApprovalNo();
        throw validation("钉钉审批实例 ID 不能为空");
    }

    private String sourcePayload(DingTalkApprovalCallbackDTO source) {
        if (StringUtils.hasText(source.getSourcePayloadJson())) {
            return source.getSourcePayloadJson();
        }
        try {
            return objectMapper.writeValueAsString(source);
        } catch (Exception ignored) {
            return null;
        }
    }

    private BusinessException validation(String message) {
        return new BusinessException(ErrorCodeConstants.VALIDATION_ERROR, message);
    }
}
