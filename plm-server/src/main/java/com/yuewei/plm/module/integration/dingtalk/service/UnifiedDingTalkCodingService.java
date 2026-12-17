package com.yuewei.plm.module.integration.dingtalk.service;

import com.yuewei.plm.module.moldapplication.DingTalkPhoneModelCombinationService;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuewei.plm.common.exception.BusinessException;
import com.yuewei.plm.common.util.ProductBusinessCodeGenerator;
import com.yuewei.plm.module.moldapplication.MoldApplicationProperties;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

/** PLM owns phone, product, mold and manufacturing identities used by DingTalk. */
@Service
@RequiredArgsConstructor
public class UnifiedDingTalkCodingService {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final ProductBusinessCodeGenerator codes;
    private final MoldApplicationProperties properties;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.yuewei.plm.module.product.identity.ProductSpecificCodeRegistryService productCodes;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.yuewei.plm.module.moldapplication.DingTalkPhoneModelCombinationService phoneCombinations;

    public record PhoneRequest(String requestId, String modelName, String expectedCode,
                               Boolean isNewModel, String brandName, String networkType,
                               @JsonInclude(JsonInclude.Include.NON_NULL) String factoryName) {
        public PhoneRequest(String requestId, String modelName, String expectedCode, Boolean isNewModel,
                            String brandName, String networkType) {
            this(requestId, modelName, expectedCode, isNewModel, brandName, networkType, null);
        }
    }

    public record MoldResolutionRequest(String requestId, String tipo, String model,
                                        String modelName, Long productLineId, Long phoneModelId,
                                        String phoneModelCode, Boolean isNewModel, String networkType, String intent,
                                        String holeType, String structureDescription,
                                        Long relationId, Long relationVersion,
                                        List<String> materialCodes, List<String> moldPrefixes,
                                        List<String> phoneCodes, List<String> submittedMoldCodes,
                                        Integer codeRuleVersion) {}

    public record CatalogRequest(Long productLineId, Long phoneModelId, String keyword,
                                 Integer page, Integer size) {}

    public record PhoneGroupRequest(Long productLineId, String tipo, String modelName) {}

    public record SyncRecordRequest(String requestId, String approvalInstanceId, String system,
                                    String entityType, String entityCode, String action, String status,
                                    JsonNode requestPayload, JsonNode responsePayload, String failureReason) {}

    @Transactional
    public Map<String, Object> resolvePhone(PhoneRequest request) {
        if (request == null) throw invalid("手机型号解析请求不能为空");
        String requestId = requireText(request.requestId(), "requestId");
        lock("dingtalk-phone-request:" + requestId);
        String model = normalizeName(request.modelName());
        if (model.isBlank()) throw invalid("手机型号不能为空");
        String factoryName = request.factoryName() == null ? model : normalizeName(request.factoryName());
        if (StringUtils.hasText(request.networkType())) normalizeNetworkType(request.networkType());
        String expected = normalizeExpectedPhoneCode(request.expectedCode());
        String requestHash = hash(request);
        Map<String, Object> previous = phoneRequest(requestId);
        if (previous != null) {
            String savedHash = text(previous.get("request_hash"));
            boolean legacy = !requestHash.equals(savedHash) && matchesLegacyPhoneRequest(request, factoryName, savedHash);
            Map<String, Object> previousResponse = prior(previous, legacy ? savedHash : requestHash);
            if ("ready".equals(text(previousResponse.get("status")))) return previousResponse;
            if (legacy) jdbc.update("update plm_dingtalk_phone_request set request_hash=? where request_id=?",
                requestHash, requestId);
        }

        List<Map<String, Object>> matches = findPhone(model, request.brandName());
        Map<String, Object> known = knownPhoneResolution(matches, expected, request.networkType());
        if (known != null) return rememberPhone(requestId, requestHash, known);

        if (model.indexOf('/') >= 0 || model.indexOf('／') >= 0) {
            return rememberPhone(requestId, requestHash, Map.of("status", "missing", "phoneModelId", 0,
                "phoneModelCode", "", "canonicalName", model, "created", false,
                "reason", "组合型号须先在 PLM 登记明确的手机成员关系，不能按组合名称分配单机型编码"));
        }

        if (!properties.isPhoneCodeAutoIssue() || !Boolean.TRUE.equals(request.isNewModel())) {
            return rememberPhone(requestId, requestHash, Map.of("status", "missing", "phoneModelId", 0, "phoneModelCode", "",
                "canonicalName", model, "created", false, "reason", "未找到手机型号编码，请先在 PLM 登记手机型号"));
        }
        if (factoryName.isBlank()) {
            return Map.of("status", "missing", "phoneModelId", 0, "phoneModelCode", "", "canonicalName", model,
                "created", false, "reason", "钉钉新建手机编码需填写 Modelos 型号和模具印字");
        }
        if (!StringUtils.hasText(request.brandName())) {
            return rememberPhone(requestId, requestHash, Map.of("status", "missing", "phoneModelId", 0, "phoneModelCode", "",
                "canonicalName", model, "created", false, "reason", "新手机型号缺少品牌资料，请先在 PLM 登记手机型号"));
        }
        List<Map<String, Object>> historical = jdbc.queryForList("""
            with historical_rows as (
                select phone_code,
                       lower(regexp_replace(btrim(normalized_name),'[[:space:]]+',' ','g')) as normalized_name
                  from plm_mold_model_alias
                union all
                select coalesce(nullif(btrim(payload->>'code'),''),nullif(btrim(payload->>'phone_code'),''),
                                nullif(btrim(payload->>'model_code'),''),nullif(btrim(payload->>'phoneModelCode'),'')) as phone_code,
                       lower(regexp_replace(btrim(coalesce(nullif(payload->>'name',''),nullif(payload->>'model_name',''),
                                nullif(payload->>'phone_model',''),nullif(payload->>'phoneModel',''),nullif(payload->>'modelName',''))),
                                '[[:space:]]+',' ','g')) as normalized_name
                  from plm_mold_source_snapshot_version
                 where lower(source_table) in ('model','models','phone','phones','phone_model','phone_models')
            )
            select distinct phone_code as "phoneModelCode"
              from historical_rows
             where normalized_name in (?, ?)
               and phone_code~'^[0-9]{4}$'
            """, normalizeSearchName(model), normalizeSearchName(factoryName));
        Set<String> historicalCodes = historical.stream().map(row -> text(row.get("phoneModelCode")))
            .filter(value -> value.matches("[0-9]{4}")).collect(Collectors.toSet());
        if (!historicalCodes.isEmpty()) {
            return rememberPhone(requestId, requestHash, Map.of("status", "conflict", "phoneModelId", 0,
                "phoneModelCode", "", "canonicalName", model, "created", false,
                "reason", "历史来源已登记此名称，请先在 PLM 核对并关联原手机编码"));
        }
        return rememberPhone(requestId, requestHash, issuePhone(request, model, factoryName, expected));
    }

    private boolean matchesLegacyPhoneRequest(PhoneRequest request, String factoryName, String savedHash) {
        if (request.factoryName() == null) return false;
        // The previous generator used the mold marking as the phone name and uppercased it in /generate.
        return List.of(request.modelName(), factoryName, factoryName.toUpperCase(Locale.ROOT)).stream()
            .map(name -> new PhoneRequest(request.requestId(), name, request.expectedCode(), request.isNewModel(),
                request.brandName(), request.networkType()))
            .anyMatch(legacy -> savedHash.equals(hash(legacy)));
    }

    @Transactional
    public Map<String, Object> reserveMold(MoldResolutionRequest request) {
        if (request == null) throw invalid("编码请求不能为空");
        String requestId = requireText(request.requestId(), "requestId");
        lock("dingtalk-mold-request:" + requestId);
        String requestHash = hash(request);
        Map<String, Object> previous = moldRequest(requestId);
        if (previous != null) rejectTerminalOrSupersededRequest(previous);
        boolean expiredReservation=previous!=null&&expiredReservation(previous);
        if (previous != null&&!expiredReservation) return prior(previous, requestHash,request);
        Map<String, Object> legacyPrevious = expiredReservation?null:legacyMoldResolution(requestId);
        if (legacyPrevious != null) return prior(legacyPrevious, requestHash,request);

        Map<String, Object> line = resolveProductLine(request);
        lockMoldCodeAllocation();
        String specific = text(line.get("productSpecificCode")).toUpperCase(Locale.ROOT);
        if (!specific.matches("[A-Z]{2}")) throw invalid("产品线产品特定编码待补齐");
        Map<String, Object> phone = resolvePhoneForMold(request, line);
        if (!text(phone.get("phoneModelCode")).matches("[0-9]{4}")) throw invalid("手机型号编码待补齐");

        String intent = StringUtils.hasText(request.intent()) ? normalizeIntent(request.intent()) : "new";
        if ("new".equals(intent) && request.relationId() != null) {
            throw invalid("新开模具编码不能携带沿用共模关系");
        }
        Map<String, Object> response = "reuse".equals(intent)
            ? reuseMold(request, line, phone)
            : generateMold(request, line, phone);
        requireSubmittedMoldCodesMatch(request, response);
        response.put("requestId", requestId);
        response.put("productLineId", line.get("productLineId"));
        response.put("productSpecificCode", specific);
        response.put("phoneModelId", phone.get("phoneModelId"));
        response.put("phoneModelCode", phone.get("phoneModelCode"));
        response.put("businessPhone", phone);
        response.put("relationId", response.getOrDefault("relationId", null));
        response.put("relationVersion", response.getOrDefault("relationVersion", null));
        if (Set.of("new", "reuse").contains(text(response.get("resolutionStatus")))) {
            if ("new".equals(text(response.get("resolutionStatus")))) requireMoldCodesAvailable(requestId,response);
            saveMoldRequest(requestId, requestHash, request, phone, response);
            markProductCodeReferenced(response);
        }
        return response;
    }

    @Transactional
    public Map<String, Object> resolveLegacyMold(MoldResolutionRequest request) {
        if (request == null) throw invalid("模具解析请求不能为空");
        String requestId = requireText(request.requestId(), "requestId");
        lock("dingtalk-mold-request:" + requestId);
        String requestHash = hash(request);
        Map<String, Object> reservation = moldRequest(requestId);
        if (reservation != null) rejectTerminalOrSupersededRequest(reservation);
        boolean expiredReservation=reservation!=null&&expiredReservation(reservation);
        if (reservation != null&&!expiredReservation) return prior(reservation, requestHash,request);
        Map<String,Object> previous = expiredReservation?null:legacyMoldResolution(requestId);
        if (previous != null) return prior(previous, requestHash,request);
        return resolveAndRememberMold(request, requestId, requestHash, false, null);
    }

    /** An approval confirms the original reservation. It is a different operation from generating the code. */
    @Transactional
    public Map<String, Object> verifyApprovedMold(MoldResolutionRequest request, String brandName) {
        if (request == null) throw invalid("审批模具核验请求不能为空");
        String requestId = requireText(request.requestId(), "requestId");
        var submitted = normalizeMoldCodes(request.submittedMoldCodes());
        if (submitted.isEmpty() || submitted.stream().anyMatch(code -> !ProductBusinessCodeGenerator.isCompleteMoldCode(code))) {
            throw invalid("审批模具核验须提供完整的模具原码");
        }
        lock("dingtalk-mold-request:" + requestId);
        var candidates = jdbc.queryForList("""
            select r.response::text as response, a.application_id is not null as linked
              from plm_mold_code_reservation r
              left join plm_mold_application a
                on a.source_system='dingtalk' and a.external_instance_id=? and a.deleted_flag=0
               and a.dingtalk_code_request_id=r.request_id and a.application_id=r.application_id
             where r.request_id in (?,?)
                or a.application_id is not null
            """, requestId, requestId, requestId + ":mold");
        var linked = candidates.stream().filter(row -> Boolean.TRUE.equals(row.get("linked"))).toList();
        var reservations = linked.isEmpty() ? candidates : linked;
        if (reservations.size() > 1) throw conflict("此审批有多份 PLM 模具编码预留，请先核对原申请");
        var previous = reservations.isEmpty() ? legacyMoldResolution(requestId) : reservations.get(0);
        if (previous != null) return verifyReservedMold(request, submitted, readJson(previous.get("response")));
        return resolveAndRememberMold(request, requestId, hash(request), true, brandName);
    }

    private Map<String, Object> verifyReservedMold(MoldResolutionRequest request, List<String> submitted,
                                                  Map<String, Object> reserved) {
        if (!Set.of("new", "reuse").contains(text(reserved.get("resolutionStatus")))
            || !new TreeSet<>(submitted).equals(moldCodes(text(reserved.get("generatedCodes"))))) {
            throw conflict("钉钉审批模具原码与已登记的 PLM 编码预留不一致");
        }
        requireSubmittedMoldCodesMatch(request, reserved);
        Long reservedLine = number(reserved.get("productLineId"));
        if (reservedLine != null && request.productLineId() != null && !reservedLine.equals(request.productLineId())) {
            throw conflict("钉钉审批产品线与 PLM 模具编码预留不一致");
        }
        var line = resolveProductLine(null, reservedLine == null ? request.productLineId() : reservedLine, submitted.get(0));
        String specific = text(line.get("productSpecificCode"));
        var parts = submitted.stream().map(code -> codes.parseMoldCode(code, specific, List.of("10", "20"), null)).toList();
        var materialCodes = parts.stream().map(ProductBusinessCodeGenerator.MoldCodeParts::materialCode).collect(Collectors.toSet());
        if (request.materialCodes() != null && !request.materialCodes().isEmpty()
            && !materialCodes.equals(new TreeSet<>(normalizeMaterials(request.materialCodes())))) {
            throw conflict("钉钉审批材质与 PLM 模具编码预留不一致");
        }
        var hole = normalizeHole(request.holeType());
        if (StringUtils.hasText(request.holeType()) && submitted.stream()
            .map(ProductBusinessCodeGenerator::moldHoleMarker).filter(StringUtils::hasText)
            .anyMatch(marker -> !hole.equals(normalizeHole(marker)))) {
            throw conflict("钉钉审批孔型与 PLM 模具编码预留不一致");
        }
        Map<String, Object> phone = reserved.get("businessPhone") instanceof Map<?, ?> savedPhone
            ? json.convertValue(savedPhone, new com.fasterxml.jackson.core.type.TypeReference<>() {}) : reserved;
        var phoneIds = phoneModelIds(phone);
        var phoneCodes = new TreeSet<>(registeredPhoneCodes(phone));
        if (request.phoneModelId() != null && !phoneIds.contains(request.phoneModelId())
            || StringUtils.hasText(request.phoneModelCode()) && !phoneCodes.contains(request.phoneModelCode())
            || request.phoneCodes() != null && !request.phoneCodes().isEmpty()
                && !phoneCodes.equals(new TreeSet<>(normalizePhoneCodes(request.phoneCodes())))) {
            throw conflict("钉钉审批手机型号与 PLM 模具编码预留不一致");
        }
        if (request.relationId() != null && !request.relationId().equals(number(reserved.get("relationId")))
            || request.relationVersion() != null && !request.relationVersion().equals(number(reserved.get("relationVersion")))) {
            throw conflict("钉钉审批共模关系或版本与 PLM 模具编码预留不一致");
        }
        var result = new LinkedHashMap<>(reserved);
        result.put("productLineId", line.get("productLineId"));
        result.put("productSpecificCode", specific);
        result.putIfAbsent("requestId", request.requestId());
        return result;
    }

    private Map<String, Object> resolveAndRememberMold(MoldResolutionRequest request, String requestId,
                                                      String requestHash, boolean verifyOnly, String brandName) {
        // Serialize connector reservations with the PLM draft reservation path.
        // This prevents two request IDs from racing for the same generated code.
        lockMoldCodeAllocation();
        Map<String,Object> result = resolveLegacyMoldInternal(request, verifyOnly, brandName);
        requireSubmittedMoldCodesMatch(request, result);
        result.putIfAbsent("requestId", requestId);
        if (Set.of("new", "reuse").contains(text(result.get("resolutionStatus")))) {
            Object businessPhone = result.get("businessPhone");
            if (!(businessPhone instanceof Map<?, ?>)) {
                throw invalid("PLM 手机型号缺少有效的手机编码记录");
            }
            Map<String, Object> phone = json.convertValue(businessPhone,
                new com.fasterxml.jackson.core.type.TypeReference<>() {});
            if ("new".equals(text(result.get("resolutionStatus")))) {
                requireMoldCodesAvailable(requestId, result);
            }
            saveMoldRequest(requestId, requestHash, request, phone, result);
            rememberLegacyMoldResolution(requestId, requestHash, request, result);
            markProductCodeReferenced(result);
        }
        return result;
    }

    private Map<String, Object> resolveLegacyMoldInternal(MoldResolutionRequest request, boolean verifyOnly, String brandName) {
        if (request == null) throw invalid("模具解析请求不能为空");
        Map<String, Object> line = resolveProductLine(request);
        Map<String, Object> phone = resolvePhoneForMold(request, line, verifyOnly, brandName);
        List<String> submitted = normalizeMoldCodes(request.submittedMoldCodes());
        String hole = normalizeHole(request.holeType());
        List<String> requestedPhones = phoneCodes(request, phone);
        if (!submitted.isEmpty() && hole.isBlank()) {
            if (requestedPhones.size() != 1) {
                Map<String, Object> reused = reuseHistoricalMultipleMold(request, line, phone, submitted, requestedPhones);
                if ("reuse".equals(reused.get("resolutionStatus"))
                    && !submitted.equals(normalizeMoldCodes(asCodes(reused.get("moldCodes"))))) {
                    return pending("提交的历史原刻码与 PLM 已确认的共模实体不一致", phone, requestedPhones);
                }
                return reused;
            }
            validateSubmittedCodes(submitted, normalizePrefixes(request.moldPrefixes()), requestedPhones.get(0),
                text(line.get("productSpecificCode")));
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("resolutionStatus", "reuse"); result.put("status", "reuse");
            result.put("businessPhoneCodes", requestedPhones); result.put("moldCodes", submitted);
            result.put("generatedCodes", String.join(" / ", submitted)); result.put("reason", "已核验历史原刻码");
            result.put("relationId", request.relationId()); result.put("relationVersion", request.relationVersion());
            result.put("businessPhone", phone); return result;
        }
        String intent = normalizeIntent(request.intent());
        if ("new".equals(intent) && requestedPhones.size() > 1 && !submitted.isEmpty()) {
            // A pair of existing engraved codes is an existing physical set. It
            // must go through the confirmed reuse mapping even when an older
            // connector omitted the intent field.
            intent = "reuse";
        }
        Map<String, Object> result = "reuse".equals(intent)
            ? reuseMold(request, line, phone)
            : generateMold(request, line, phone);
        result.put("requestId", request.requestId());
        result.put("productLineId", line.get("productLineId"));
        result.put("productSpecificCode", line.get("productSpecificCode"));
        result.put("phoneModelId", phone.get("phoneModelId"));
        result.put("phoneModelCode", phone.get("phoneModelCode"));
        result.put("businessPhone", phone);
        return result;
    }

    private Map<String, Object> reuseHistoricalMultipleMold(MoldResolutionRequest request,
                                                              Map<String, Object> line,
                                                              Map<String, Object> phone,
                                                              List<String> submitted,
                                                              List<String> phoneCodes) {
        List<Long> phoneIds = phoneModelIds(phone);
        if (phoneIds.size() != phoneCodes.size()) {
            return pending("PLM 未能解析组合手机的成员身份", phone, phoneCodes);
        }
        if (submitted.stream().anyMatch(code -> !ProductBusinessCodeGenerator.isCompleteMoldCode(code))) {
            return pending("历史原刻码不是完整模具编码，无法核验共模实体", phone, phoneCodes);
        }
        String placeholders = String.join(",", Collections.nCopies(submitted.size(), "?"));
        List<Object> args = new ArrayList<>();
        args.add(line.get("productLineId"));
        args.addAll(submitted);
        List<Map<String, Object>> holes = jdbc.queryForList("""
            select distinct m.hole_type as "holeType"
              from plm_mold_entity_code_mapping m
              join plm_mold_entity_identity e on e.entity_id=m.entity_id and e.status='active'
             where m.product_line_id=? and m.status='active'
               and (m.mapping_code in (%s) or e.primary_code in (%s))
            """.formatted(placeholders, placeholders),
            concatArgs(args, submitted).toArray());
        if (holes.size() != 1) {
            return pending("历史多手机模具码缺少唯一的 PLM 共模孔型映射，请在 PLM 核对", phone, phoneCodes);
        }
        String hole = text(holes.get(0).get("holeType"));
        MoldResolutionRequest withHole = new MoldResolutionRequest(
            request.requestId(), request.tipo(), request.model(), request.modelName(), request.productLineId(),
            request.phoneModelId(), request.phoneModelCode(), request.isNewModel(), request.networkType(), "reuse", hole,
            request.structureDescription(), request.relationId(), request.relationVersion(), request.materialCodes(),
            request.moldPrefixes(), phoneCodes, submitted, request.codeRuleVersion());
        return reuseMultipleMold(withHole, line, phone, phoneIds, phoneCodes);
    }

    private List<Object> concatArgs(List<Object> first, List<?> second) {
        List<Object> result = new ArrayList<>(first);
        result.addAll(second);
        return result;
    }

    @Transactional(readOnly = true)
    public Map<String, Object> catalog(CatalogRequest request) {
        int page = request == null || request.page() == null ? 1 : Math.max(1, request.page());
        int size = request == null || request.size() == null ? 100 : Math.min(500, Math.max(1, request.size()));
        String keyword = request == null ? "" : normalizeName(request.keyword());
        StringBuilder where = new StringBuilder(" where p.deleted_flag=0");
        List<Object> args = new ArrayList<>();
        if (request != null && request.productLineId() != null) {
            where.append(" and (p.product_id=? or p.parent_product_id=?)");
            args.add(request.productLineId()); args.add(request.productLineId());
        }
        if (request != null && request.phoneModelId() != null) {
            where.append(" and coalesce(p.phone_model_member_id,0)=?"); args.add(request.phoneModelId());
        }
        if (!keyword.isBlank()) {
            where.append(" and concat_ws(' ',p.product_name,p.model,p.product_code,p.finished_product_code) ilike ?");
            args.add("%" + escapeLike(keyword) + "%");
        }
        args.add(size); args.add((page - 1) * size);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("products", jdbc.queryForList("""
              select p.product_id as "id",p.product_type as "type",p.product_name as "name",p.model,
                   p.product_code as "productCode",p.product_specific_code as "productSpecificCode",
                   p.phone_model_code as "phoneModelCode",p.phone_model_member_id as "phoneModelId",
                   p.parent_product_id as "parentProductId",p.color as "colorName",
                   p.color_code as "colorCode",p.finished_product_code as "finishedProductCode",
                   (p.product_type='sku' and p.status='released'
                       and nullif(btrim(p.finished_product_code),'') is not null) as "finishedProduct"
              from plm_product p
            """ + where + " order by p.product_id desc limit ? offset ?", args.toArray()));
        result.put("phoneModels", jdbc.queryForList("""
            select m.id as "phoneModelId",b.name as "brandName",m.model_name as "modelName",
                   m.aliases as aliases,c.code_value as "phoneModelCode",m.source_snapshot as "sourceSnapshot"
              from plm_phone_model_member m join plm_phone_brand b on b.id=m.brand_id
              left join plm_code_item c on c.code_item_id=m.code_item_id and c.code_type='phone_model'
             where m.deleted_flag=0 and m.status='enabled' and b.deleted_flag=0 and b.status='enabled'
             order by c.code_value desc,m.id desc limit ? offset ?
            """, size, (page - 1) * size));
        result.put("operations", jdbc.queryForList("""
            select process_id as "processId",process_name as "processName",
                   operation_craft_code as "operationCode",business_operation_code as "businessOperationCode",
                   finished_product_flag as "finishedProduct",process_type as "processType"
              from plm_process
             where deleted_flag=0 and process_type='operation' and status not in ('archived','abandoned')
             order by operation_craft_code,process_name limit ? offset ?
            """, size, (page - 1) * size));
        result.put("colors", jdbc.queryForList("""
            select code_item_id as "id",code_value as "colorCode",code_name as "colorName"
              from plm_code_item where code_type='color' and deleted_flag=0 and status='enabled'
             order by code_value limit ? offset ?
            """, size, (page - 1) * size));
        List<Map<String, Object>> molds = jdbc.queryForList("""
            select m.product_mold_code_id as "id",m.mold_code as "moldCode",m.mold_name as "moldName",
                   m.key_code as "keyCode",m.product_specific_code as "productSpecificCode",
                   m.product_code_prefix as "productCodePrefix",line.product_id as "productLineId",
                   line.product_name as "productLineName",m.status
              from plm_product_mold_code m join plm_product line on line.product_id=m.product_id
             where m.deleted_flag=0 and m.status='active' and line.deleted_flag=0
             order by m.product_mold_code_id desc limit ? offset ?
            """, size, (page - 1) * size);
        for (Map<String, Object> mold : molds) {
            String moldCode = text(mold.get("moldCode"));
            String expectedPrefix = "M" + text(mold.get("productSpecificCode"));
            boolean historicalPrefix = moldCode.equals(expectedPrefix + "10")
                || moldCode.equals(expectedPrefix + "20");
            mold.put("completeMoldCode", false);
            mold.put("identityStatus", historicalPrefix ? "historical_prefix" : "invalid");
            mold.put("materialCode", "");
            mold.put("phoneModelCode", "");
            mold.put("holeType", "");
            if (historicalPrefix) continue;
            try {
                ProductBusinessCodeGenerator.MoldCodeParts parts = codes.parseMoldCode(
                    moldCode, text(mold.get("productSpecificCode")), List.of("10", "20"), null);
                mold.put("materialCode", parts.materialCode());
                mold.put("phoneModelCode", parts.phoneModelCode());
                mold.put("holeType", ProductBusinessCodeGenerator.moldHoleMarker(moldCode));
                mold.put("completeMoldCode", true);
                mold.put("identityStatus", "verified");
            } catch (BusinessException ignored) {
                // Keep malformed directory values visible for reconciliation without
                // presenting them as complete mold identities to connector callers.
            }
        }
        result.put("molds", molds);

        StringBuilder relationWhere = new StringBuilder(" where r.status='active' and i.deleted_flag=0 and s.deleted_flag=0 and line.deleted_flag=0 and phone.deleted_flag=0 and phone.status='enabled' and brand.deleted_flag=0 and brand.status='enabled'");
        List<Object> relationArgs = new ArrayList<>();
        if (request != null && request.productLineId() != null) {
            relationWhere.append(" and r.product_line_id=?");
            relationArgs.add(request.productLineId());
        }
        if (request != null && request.phoneModelId() != null) {
            relationWhere.append(" and r.phone_model_id=?");
            relationArgs.add(request.phoneModelId());
        }
        if (!keyword.isBlank()) {
            String pattern = "%" + escapeLike(keyword) + "%";
            relationWhere.append(" and (concat_ws(' ',line.product_name,i.style_name,i.mold_name,i.compatible_models,brand.name,phone.model_name,code.code_value,r.hole_type,r.structure_description,mp.product_name,mp.product_code) ilike ? or exists (select 1 from plm_collaboration_mold_part part left join plm_product_mold_code part_code on part_code.product_mold_code_id=part.product_mold_code_id and part_code.deleted_flag=0 where part.mold_set_id=r.mold_set_id and coalesce(part.original_mold_code,part_code.mold_code) ilike ?))");
            relationArgs.add(pattern);
            relationArgs.add(pattern);
        }
        relationArgs.add(size);
        relationArgs.add((page - 1) * size);
        List<Map<String, Object>> manufacturingRelations = jdbc.queryForList("""
            select r.relation_id as "relationId",r.version as "relationVersion",
                   r.product_line_id as "productLineId",line.product_name as "productLineName",
                   r.item_id as "itemId",i.style_name as "styleName",i.mold_name as "moldName",
                   i.compatible_models as "compatibleModels",
                   r.mold_set_id as "moldSetId",s.set_no as "moldSetNo",s.set_name as "moldSetName",
                   r.phone_model_id as "phoneModelId",brand.name as "brandName",phone.model_name as "modelName",
                   code.code_value as "phoneModelCode",r.hole_type as "holeType",
                   r.structure_description as "structureDescription",r.shared_material as "sharedMaterial",
                   r.manufacturing_product_id as "manufacturingProductId",mp.product_name as "manufacturingProductName",
                   mp.product_code as "manufacturingProductCode",r.mold_evidence as "moldEvidence",
                   r.material_evidence as "materialEvidence",r.compatibility_digest as "compatibilityDigest",
                   r.sku_ids::text as "skuIdsJson",
                   (select coalesce(jsonb_agg(jsonb_build_object('id',sku.product_id,'code',sku.finished_product_code,
                       'name',sku.product_name,'phoneModelCode',sku.phone_model_code,'colorCode',sku.color_code)
                       order by sku.product_id),'[]'::jsonb)::text
                      from plm_product sku
                     where sku.product_id in (select value::bigint from jsonb_array_elements_text(r.sku_ids))) as "skusJson",
                   (select coalesce(jsonb_agg(jsonb_build_object('partType',part.part_type,
                       'moldCode',coalesce(part.original_mold_code,part_code.mold_code),
                       'productMoldCodeId',part.product_mold_code_id,'status',part.status)
                       order by part.part_type),'[]'::jsonb)::text
                      from plm_collaboration_mold_part part
                      left join plm_product_mold_code part_code on part_code.product_mold_code_id=part.product_mold_code_id and part_code.deleted_flag=0
                     where part.mold_set_id=r.mold_set_id) as "moldPartsJson"
              from plm_manufacturing_relation r
              join plm_collaboration_item i on i.item_id=r.item_id
              join plm_collaboration_mold_set s on s.mold_set_id=r.mold_set_id and s.item_id=r.item_id
              join plm_product line on line.product_id=r.product_line_id
              join plm_phone_model_member phone on phone.id=r.phone_model_id
              join plm_phone_brand brand on brand.id=phone.brand_id
              left join plm_code_item code on code.code_item_id=phone.code_item_id and code.code_type='phone_model'
              left join plm_product mp on mp.product_id=r.manufacturing_product_id
            """ + relationWhere + " order by r.relation_id desc limit ? offset ?", relationArgs.toArray());
        for (Map<String, Object> relation : manufacturingRelations) {
            relation.put("skuIds", jsonValue(relation.remove("skuIdsJson")));
            relation.put("skus", jsonValue(relation.remove("skusJson")));
            relation.put("moldParts", jsonValue(relation.remove("moldPartsJson")));
        }
        result.put("manufacturingRelations", manufacturingRelations);
        result.put("page", page); result.put("size", size);
        return result;
    }

    @Transactional
    public Map<String, Object> resolvePhoneGroup(PhoneGroupRequest request) {
        if (request == null || !StringUtils.hasText(request.modelName())) {
            throw invalid("请提供已登记的组合型号名称");
        }
        Map<String, Object> line = request.productLineId() != null
            ? productLine(request.productLineId())
            : resolveProductLine(new MoldResolutionRequest(null, request.tipo(), null, request.modelName(),
                null, null, null, false, null, null, null, null, null, null, null, null, null, null, null));
        Map<String, Object> group = registeredPhoneGroup(
            ((Number) line.get("productLineId")).longValue(), request.modelName());
        if (group == null) {
            return Map.of("status", "missing", "productLineId", line.get("productLineId"),
                "modelName", normalizeName(request.modelName()), "members", List.of(),
                "reason", "PLM 未登记该组合型号的手机成员关系");
        }
        return group;
    }

    @Transactional
    public Map<String, Object> recordSync(SyncRecordRequest request) {
        SyncIdentity identity = syncIdentity(request);
        String requestId = identity.requestId();
        String system = identity.system();
        String entityCode = identity.entityCode();
        String entityType = identity.entityType();
        String action = identity.action();
        String status = identity.status();
        if (!Set.of("in_progress", "completed", "failed").contains(status)) {
            throw invalid("同步状态须为 in_progress、completed 或 failed");
        }
        jdbc.update("""
            insert into plm_dingtalk_sync_log(request_id,approval_instance_id,system,entity_type,entity_code,
                action,status,request_payload,response_payload,failure_reason)
            values(?,?,?,?,?,?,?,?::jsonb,?::jsonb,?)
            on conflict(request_id) do update set status=excluded.status,
                response_payload=excluded.response_payload,failure_reason=excluded.failure_reason,updated_at=now()
            where plm_dingtalk_sync_log.entity_code=excluded.entity_code
              and plm_dingtalk_sync_log.system=excluded.system
              and plm_dingtalk_sync_log.entity_type=excluded.entity_type
              and plm_dingtalk_sync_log.action=excluded.action
              and plm_dingtalk_sync_log.approval_instance_id is not distinct from excluded.approval_instance_id
              and (plm_dingtalk_sync_log.status<>'completed' or excluded.status='completed')
            """, requestId, request.approvalInstanceId(), system, entityType, entityCode,
            action, status, jsonText(request.requestPayload()), jsonText(request.responsePayload()),
            request.failureReason());
        List<Map<String, Object>> rows = jdbc.queryForList("""
            select request_id from plm_dingtalk_sync_log where request_id=? and system=? and entity_type=?
              and entity_code=? and action=? and approval_instance_id is not distinct from ?
            """, requestId, system, entityType, entityCode, action, request.approvalInstanceId());
        if (rows.size() != 1) throw conflict("同步请求ID已用于其他同步任务");
        return Map.of("recorded", true, "requestId", requestId);
    }

    @Transactional
    public Map<String, Object> claimSync(SyncRecordRequest request) {
        SyncIdentity identity = syncIdentity(request);
        int claimed = jdbc.update("""
            insert into plm_dingtalk_sync_log(request_id,approval_instance_id,system,entity_type,entity_code,
                action,status,request_payload,response_payload,failure_reason)
            values(?,?,?,?,?,?,'in_progress',?::jsonb,'{}'::jsonb,'')
            on conflict(request_id) do update set status='in_progress',
                request_payload=excluded.request_payload,response_payload='{}'::jsonb,
                failure_reason='',updated_at=now()
            where plm_dingtalk_sync_log.entity_code=excluded.entity_code
              and plm_dingtalk_sync_log.system=excluded.system
              and plm_dingtalk_sync_log.entity_type=excluded.entity_type
              and plm_dingtalk_sync_log.action=excluded.action
              and plm_dingtalk_sync_log.approval_instance_id is not distinct from excluded.approval_instance_id
              and (plm_dingtalk_sync_log.status='failed'
                   or (plm_dingtalk_sync_log.status='in_progress'
                       and plm_dingtalk_sync_log.updated_at < now()-interval '10 minutes'))
            """, identity.requestId(), request.approvalInstanceId(), identity.system(), identity.entityType(),
            identity.entityCode(), identity.action(), jsonText(request.requestPayload()));
        List<Map<String, Object>> rows = jdbc.queryForList("""
            select system,entity_type as "entityType",entity_code as "entityCode",action,
                   approval_instance_id as "approvalInstanceId",status
              from plm_dingtalk_sync_log where request_id=?
            """, identity.requestId());
        if (rows.size() != 1) throw conflict("PLM 同步台账未能领取请求");
        Map<String, Object> existing = rows.get(0);
        if (!identity.system().equals(existing.get("system"))
            || !identity.entityType().equals(existing.get("entityType"))
            || !identity.entityCode().equals(existing.get("entityCode"))
            || !identity.action().equals(existing.get("action"))
            || !Objects.equals(request.approvalInstanceId(), existing.get("approvalInstanceId"))) {
            throw conflict("同步请求ID已用于其他同步任务");
        }
        return Map.of("claimed", claimed == 1, "status", text(existing.get("status")),
            "requestId", identity.requestId());
    }

    private SyncIdentity syncIdentity(SyncRecordRequest request) {
        if (request == null) throw invalid("同步台账请求不能为空");
        String system = text(request.system()).toLowerCase(Locale.ROOT);
        if (!Set.of("erp", "crm").contains(system)) throw invalid("外部同步系统须为 ERP 或 CRM");
        return new SyncIdentity(requireText(request.requestId(), "requestId"), system,
            requireText(request.entityType(), "entityType"), requireText(request.entityCode(), "entityCode"),
            requireText(request.action(), "action"), StringUtils.hasText(request.status())
                ? request.status().trim().toLowerCase(Locale.ROOT) : "in_progress");
    }

    private record SyncIdentity(String requestId, String system, String entityType, String entityCode,
                                String action, String status) {}

    private Map<String, Object> generateMold(MoldResolutionRequest request,
                                              Map<String, Object> line,
                                              Map<String, Object> phone) {
        List<String> phoneCodes = phoneCodes(request, phone);
        String combinationBase=text(phone.get("moldCodeBasePhoneModelCode"));
        if(StringUtils.hasText(combinationBase))phoneCodes=List.of(combinationBase);
        if (phoneCodes.size() > 1) {
            return pending("多个手机型号必须有 PLM 已确认的共模关系", phone, phoneCodes);
        }
        List<String> materials = materials(request, line);
        if (materials.isEmpty()) throw invalid("未配置 TPU 或 PC 材质");
        String hole = normalizeHole(request.holeType());
        boolean v2 = request.codeRuleVersion() != null && request.codeRuleVersion() >= 2;
        if (v2 && hole.isBlank()) throw invalid("新版模具编码必须明确大孔、精孔或混合孔");
        List<Map<String, Object>> generated = new ArrayList<>();
        for (String material : materials) {
            String code = v2
                ? codes.generateMoldCode(text(line.get("productSpecificCode")), material, phoneCodes.get(0), hole)
                : codes.generateMoldCode(text(line.get("productSpecificCode")), material, phoneCodes.get(0));
            Map<String, Object> mold = new LinkedHashMap<>();
            mold.put("code", code); mold.put("materialCode", material);
            mold.put("partType", ProductBusinessCodeGenerator.moldPartType(material));
            mold.put("productLineId", line.get("productLineId"));
            mold.put("phoneModelId", phone.get("phoneModelId"));
            mold.put("phoneModelCode", phoneCodes.get(0));
            mold.put("holeType", hole);
            generated.add(mold);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("resolutionStatus", "new"); result.put("status", "new");
        result.put("moldPhoneCode", phoneCodes.get(0)); result.put("materialCodes", materials);
        result.put("moldCodes", generated);
        result.put("generatedCodes", generated.stream().map(row -> row.get("code").toString()).collect(Collectors.joining(" / ")));
        result.put("relationId", null); result.put("relationVersion", null);
        result.put("reason", "按 PLM 产品、手机和材质主数据生成");
        return result;
    }

    private Map<String, Object> reuseMold(MoldResolutionRequest request,
                                           Map<String, Object> line,
                                           Map<String, Object> phone) {
        List<Long> phoneIds = phoneModelIds(phone);
        List<String> requestedPhones = phoneCodes(request, phone);
        if (phoneIds.size() > 1) {
            return reuseMultipleMold(request, line, phone, phoneIds, requestedPhones);
        }
        if (request.relationId() == null || request.relationId() < 1
            || request.relationVersion() == null || request.relationVersion() < 1) {
            return pending("沿用共模必须提供已确认的制造关系及版本", phone, phoneCodes(request, phone));
        }
        List<Map<String, Object>> relations = jdbc.queryForList("""
            select relation_id as "relationId",version,product_line_id as "productLineId",
                   phone_model_id as "phoneModelId",mold_set_id as "moldSetId",item_id as "itemId",
                   hole_type as "holeType",structure_description as "structureDescription",status
              from plm_manufacturing_relation
             where relation_id=? and version=? and product_line_id=? and phone_model_id=? and status='active'
            """, request.relationId(), request.relationVersion(), line.get("productLineId"), phone.get("phoneModelId"));
        if (relations.size() != 1) return pending("PLM 中未找到对应版本的有效共模关系", phone, phoneCodes(request, phone));
        Map<String, Object> relation = relations.get(0);
        String requestedHole = normalizeHole(request.holeType());
        if (!requestedHole.isBlank() && !requestedHole.equals(text(relation.get("holeType")))) {
            return pending("审批孔型与 PLM 已确认的共模关系不一致", phone, phoneCodes(request, phone));
        }
        List<Map<String, Object>> parts = jdbc.queryForList("""
            select part.part_type as "partType",case when part.part_type='TPU' then '10' else '20' end as "materialCode",
                   coalesce(nullif(btrim(part.original_mold_code),''),catalog.mold_code) as code,
                   part.physical_status as "physicalStatus",part.status as "partStatus",
                   part.factory_arrival_date as "factoryArrivalDate",
                   part.acceptance_status as "acceptanceStatus",part.acceptance_date as "acceptanceDate",
                   catalog.product_mold_code_id as "productMoldCodeId"
              from plm_collaboration_mold_part part
              left join plm_product_mold_code catalog on catalog.product_mold_code_id=part.product_mold_code_id
                   and catalog.deleted_flag=0
             where part.mold_set_id=? and part.deleted_flag=0
             order by part.part_type
            """, relation.get("moldSetId"));
        Set<String> materials = new TreeSet<>(materials(request, line));
        List<Map<String, Object>> selected = parts.stream()
            .filter(part -> materials.contains(text(part.get("materialCode"))))
            .filter(this::confirmedPhysicalPart)
            .filter(part -> "ready".equals(text(part.get("partStatus"))))
            .filter(part -> ProductBusinessCodeGenerator.isCompleteMoldCode(text(part.get("code"))))
            .toList();
        if (selected.size() != materials.size()) {
            return pending("共模实物套的材质部件尚未全部确认、验收或登记完整模具码", phone, phoneCodes(request, phone));
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("resolutionStatus", "reuse"); result.put("status", "reuse");
        result.put("moldPhoneCode", phone.get("phoneModelCode")); result.put("materialCodes", materials);
        result.put("moldCodes", selected); result.put("generatedCodes", selected.stream()
            .map(row -> text(row.get("code"))).collect(Collectors.joining(" / ")));
        result.put("relationId", relation.get("relationId")); result.put("relationVersion", relation.get("version"));
        result.put("reason", "已按 PLM 共模关系版本和实物状态核验");
        return result;
    }

    /** Resolve an existing physical set for a pair of explicitly registered phones. */
    private Map<String, Object> reuseMultipleMold(MoldResolutionRequest request,
                                                    Map<String, Object> line,
                                                    Map<String, Object> phone,
                                                    List<Long> phoneIds,
                                                    List<String> phoneCodes) {
        String hole = normalizeHole(request.holeType());
        if (hole.isBlank()) return pending("多手机共模必须明确大孔、精孔或混合孔型", phone, phoneCodes);
        if ((request.relationId() == null) != (request.relationVersion() == null)
            || request.relationId() != null && (request.relationId() < 1 || request.relationVersion() < 1)) {
            return pending("共模关系ID和版本必须同时提供", phone, phoneCodes);
        }
        List<String> materials = new ArrayList<>(new TreeSet<>(materials(request, line)));
        if (materials.isEmpty()) return pending("共模尚未明确 TPU 或 PC 材质", phone, phoneCodes);
        String placeholders = String.join(",", Collections.nCopies(phoneIds.size(), "?"));
        List<Object> args = new ArrayList<>();
        args.add(line.get("productLineId"));
        args.addAll(phoneIds);
        args.add(hole);
        args.add(StringUtils.hasText(request.structureDescription()) ? request.structureDescription().trim() : "");
        args.addAll(materials);
        String mappingSql = """
            select m.phone_model_id as "phoneModelId",m.material_code as "materialCode",
                   m.mapping_code as "mappingCode",m.entity_id as "entityId",
                   e.mold_set_id as "moldSetId",e.primary_code as "primaryCode",
                   m.source_manufacturing_relation_id as "relationId"
              from plm_mold_entity_code_mapping m
              join plm_mold_entity_identity e on e.entity_id=m.entity_id and e.status='active'
             where m.product_line_id=? and m.phone_model_id in (%s)
               and m.hole_type=? and m.structure_description=? and m.material_code in (%s) and m.status='active'
             order by m.entity_id,m.material_code,m.phone_model_id
            """.formatted(placeholders, String.join(",", Collections.nCopies(materials.size(), "?")));
        List<Map<String, Object>> mappings = jdbc.queryForList(mappingSql, args.toArray());
        if (mappings.size() != phoneIds.size() * materials.size()
            || mappings.stream().map(row -> text(row.get("phoneModelId")) + ":" + text(row.get("materialCode"))).distinct().count()
                != mappings.size()) {
            return pending("PLM 尚未为这组手机建立完整的共模实体映射", phone, phoneCodes);
        }
        for (Map<String, Object> mapping : mappings) {
            try {
                codes.parseMoldCode(text(mapping.get("mappingCode")), text(line.get("productSpecificCode")),
                    List.of(text(mapping.get("materialCode"))), null);
                codes.parseMoldCode(text(mapping.get("primaryCode")), text(line.get("productSpecificCode")),
                    List.of(text(mapping.get("materialCode"))), null);
            } catch (BusinessException invalidCode) {
                return pending("PLM 共模映射中的主码或映射码与产品、材质不一致", phone, phoneCodes);
            }
        }
        Set<String> entities = mappings.stream().map(row -> text(row.get("entityId"))).collect(Collectors.toSet());
        Set<String> sets = mappings.stream().map(row -> text(row.get("moldSetId"))).collect(Collectors.toSet());
        if (entities.size() != materials.size() || sets.size() != 1) {
            return pending("PLM 共模映射没有指向同一副已确认实物套", phone, phoneCodes);
        }
        List<Object> relationArgs = new ArrayList<>();
        relationArgs.add(line.get("productLineId"));
        relationArgs.addAll(phoneIds);
        relationArgs.add(hole);
        relationArgs.add(StringUtils.hasText(request.structureDescription()) ? request.structureDescription().trim() : "");
        String relationSql = """
            select relation_id as "relationId",version,phone_model_id as "phoneModelId",
                   mold_set_id as "moldSetId",item_id as "itemId"
              from plm_manufacturing_relation
             where product_line_id=? and phone_model_id in (%s)
               and hole_type=? and structure_description=? and status='active'
             order by phone_model_id,relation_id
            """.formatted(placeholders);
        List<Map<String, Object>> relations = jdbc.queryForList(relationSql, relationArgs.toArray());
        if (relations.size() != phoneIds.size()
            || relations.stream().map(row -> text(row.get("phoneModelId"))).distinct().count() != phoneIds.size()
            || relations.stream().map(row -> text(row.get("moldSetId"))).distinct().count() != 1
            || !sets.contains(text(relations.get(0).get("moldSetId")))
            || relations.stream().map(row -> text(row.get("itemId"))).distinct().count() != 1) {
            return pending("PLM 尚未为这组手机确认同一副实物套的制造关系", phone, phoneCodes);
        }
        Map<String, Object> responseRelation = relations.get(0);
        if (request.relationId() != null) {
            List<Map<String, Object>> requestedRelations = relations.stream()
                .filter(row -> row.get("relationId") instanceof Number id
                    && id.longValue() == request.relationId())
                .filter(row -> row.get("version") instanceof Number version
                    && version.longValue() == request.relationVersion())
                .toList();
            if (requestedRelations.size() != 1) {
                return pending("指定的共模关系版本不属于本次手机规格或实物套", phone, phoneCodes);
            }
            responseRelation = requestedRelations.get(0);
        }
        Object moldSetId = relations.get(0).get("moldSetId");
        List<Map<String, Object>> parts = jdbc.queryForList("""
            select part.part_type as "partType",case when part.part_type='TPU' then '10' else '20' end as "materialCode",
                   coalesce(nullif(btrim(part.original_mold_code),''),catalog.mold_code) as code,
                   part.physical_status as "physicalStatus",part.status as "partStatus",
                   part.factory_arrival_date as "factoryArrivalDate",part.acceptance_status as "acceptanceStatus",
                   part.acceptance_date as "acceptanceDate",catalog.product_mold_code_id as "productMoldCodeId"
              from plm_collaboration_mold_part part
              left join plm_product_mold_code catalog on catalog.product_mold_code_id=part.product_mold_code_id
                   and catalog.deleted_flag=0 and catalog.status='active'
             where part.mold_set_id=? and part.deleted_flag=0
             order by part.part_type
            """, moldSetId);
        List<Map<String, Object>> selected = parts.stream()
            .filter(part -> materials.contains(text(part.get("materialCode"))))
            .filter(this::confirmedPhysicalPart)
            .filter(part -> "ready".equals(text(part.get("partStatus"))))
            .filter(part -> ProductBusinessCodeGenerator.isCompleteMoldCode(text(part.get("code"))))
            .toList();
        if (selected.size() != materials.size()) {
            return pending("共模实物套的材质部件尚未全部确认、验收或登记完整模具码", phone, phoneCodes);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("resolutionStatus", "reuse"); result.put("status", "reuse");
        result.put("moldPhoneCode", ProductBusinessCodeGenerator.moldPhoneCode(text(selected.get(0).get("code"))));
        result.put("businessPhoneCodes", phoneCodes); result.put("phoneModelIds", phoneIds);
        result.put("materialCodes", materials); result.put("moldCodes", selected);
        result.put("generatedCodes", selected.stream().map(row -> text(row.get("code"))).collect(Collectors.joining(" / ")));
        result.put("relationId", responseRelation.get("relationId"));
        result.put("relationVersion", responseRelation.get("version"));
        result.put("relationIds", relations.stream().map(row -> row.get("relationId")).toList());
        result.put("relationVersions", relations.stream().map(row -> row.get("version")).toList());
        result.put("reason", "已按 PLM 多手机共模映射、制造关系版本和实物状态核验");
        return result;
    }

    private boolean confirmedPhysicalPart(Map<String, Object> part) {
        return "confirmed".equals(text(part.get("physicalStatus")))
            || (text(part.get("physicalStatus")).isBlank()
                && (part.get("factoryArrivalDate") != null
                    || ("passed".equals(text(part.get("acceptanceStatus"))) && part.get("acceptanceDate") != null)));
    }

    private List<Long> phoneModelIds(Map<String, Object> phone) {
        Object value = phone.get("phoneModelIds");
        if (value instanceof Collection<?> items) {
            return items.stream().map(item -> item instanceof Number n ? n.longValue() : Long.parseLong(item.toString())).toList();
        }
        Object single = phone.get("phoneModelId");
        return single instanceof Number n && n.longValue() > 0 ? List.of(n.longValue()) : List.of();
    }

    private List<String> asCodes(Object value) {
        if (!(value instanceof Collection<?> rows)) return List.of();
        return rows.stream().filter(Map.class::isInstance).map(Map.class::cast)
            .map(row -> text(row.get("code"))).filter(StringUtils::hasText).toList();
    }

    private void requireSubmittedMoldCodesMatch(MoldResolutionRequest request, Map<String, Object> result) {
        List<String> submitted = normalizeMoldCodes(request.submittedMoldCodes());
        if (submitted.isEmpty() || !Set.of("new", "reuse").contains(text(result.get("resolutionStatus")))) return;
        Object value = result.get("moldCodes");
        List<String> resolved = value instanceof Collection<?> rows
            ? rows.stream().map(row -> row instanceof Map<?, ?> mold ? text(mold.get("code")) : text(row))
                .filter(StringUtils::hasText).map(code -> code.toUpperCase(Locale.ROOT)).distinct().sorted().toList()
            : List.of();
        if (!new TreeSet<>(submitted).equals(new TreeSet<>(resolved))) {
            throw conflict("表单提交的模具编码与 PLM 主数据或共模关系核验结果不一致");
        }
    }

    private Map<String, Object> resolveProductLine(MoldResolutionRequest request) {
        if (request.productLineId() != null) return productLine(request.productLineId());
        if (!StringUtils.hasText(request.tipo())) throw invalid("请提供 PLM 产品线或已登记的 Tipo");
        String tipo = normalizeName(request.tipo());
        List<Long> rows = jdbc.queryForList("""
            select distinct p.product_id
              from plm_product p
              left join plm_mold_application_config c on c.product_line_id=p.product_id and c.active=true
             where p.deleted_flag=0 and p.product_type='product_line'
               and coalesce(p.master_data_status,'active')='active'
               and coalesce(p.status,'')<>'abandoned'
               and coalesce(p.lock_status,'') not in ('frozen','abandoned')
               and (lower(btrim(c.tipo))=lower(?) or lower(btrim(p.product_name))=lower(?)
                    or lower(?)=any(select lower(btrim(alias)) from unnest(p.application_aliases) alias))
             order by p.product_id
            """, Long.class, tipo, tipo, tipo);
        if (rows.size() != 1) throw invalid("此产品名称或 Tipo 未在 PLM 唯一登记产品线");
        return productLine(rows.get(0));
    }

    @Transactional(readOnly = true)
    public Map<String, Object> resolveProductLine(String tipo, Long productLineId, String productCode) {
        if (productLineId != null) return productLine(productLineId);
        String specificCode = productSpecificCode(productCode);
        if (StringUtils.hasText(specificCode)) {
            List<Long> matches = jdbc.queryForList("""
                select product_id from plm_product
                 where product_type='product_line' and deleted_flag=0
                   and coalesce(master_data_status,'active')='active'
                   and coalesce(status,'')<>'abandoned'
                   and coalesce(lock_status,'') not in ('frozen','abandoned')
                   and upper(btrim(product_specific_code))=?
                 order by product_id
                """, Long.class, specificCode);
            if (matches.size() != 1) throw conflict("产品特定编码未能唯一匹配 PLM 产品线");
            return productLine(matches.get(0));
        }
        return resolveProductLine(new MoldResolutionRequest(null, tipo, null, null, null, null,
            null, false, null, null, null, null, null, null, null, null, null, null, null));
    }

    private Map<String, Object> productLine(long id) {
        List<Map<String, Object>> rows = jdbc.queryForList("""
            select p.product_id as "productLineId",p.product_name as "productName",
                   p.product_specific_code as "productSpecificCode",p.material as "declaredMaterials"
              from plm_product p
             where p.product_id=? and p.product_type='product_line' and p.deleted_flag=0
               and coalesce(p.master_data_status,'active')='active'
               and coalesce(p.status,'')<>'abandoned'
               and coalesce(p.lock_status,'') not in ('frozen','abandoned')
            """, id);
        if (rows.size() != 1) throw invalid("PLM 产品线不存在");
        Map<String, Object> line = rows.get(0);
        String specificCode = text(line.get("productSpecificCode"));
        if (specificCode.matches("[A-Z]{2}")) {
            Long count = jdbc.queryForObject("""
                select count(*) from plm_product
                 where product_type='product_line' and deleted_flag=0
                   and coalesce(master_data_status,'active')='active'
                   and coalesce(status,'')<>'abandoned'
                   and coalesce(lock_status,'') not in ('frozen','abandoned')
                   and upper(btrim(product_specific_code))=?
                """, Long.class, specificCode);
            if (count != null && count > 1) throw conflict("PLM 产品线的产品特定编码存在重复，请先核对编码冲突台账");
            boolean foreignReservation = Boolean.TRUE.equals(jdbc.queryForObject("""
                select exists(select 1 from plm_product_specific_code_registry
                               where specific_code=? and state in ('reserved','referenced')
                                 and product_id is distinct from ?::bigint)
                    or exists(select 1 from plm_product_code_reservation
                               where specific_code=? and state in ('proposed','confirmed','invalid_held')
                                 and product_id is distinct from ?::bigint)
                    or exists(select 1 from plm_product_identity_evidence
                               where code=? and owner_id is distinct from ?::bigint)
                """, Boolean.class, specificCode, id, specificCode, id, specificCode, id));
            if (foreignReservation) throw conflict("PLM 产品特定编码与其他产品的预留或历史身份冲突");
        }
        line.put("materials", materialCatalog(id, text(line.get("declaredMaterials"))));
        line.remove("declaredMaterials");
        return line;
    }

    private JsonNode materialCatalog(long productLineId, String declaredMaterials) {
        List<String> configured = jdbc.queryForList("""
            select material_codes::text from plm_mold_application_config
             where product_line_id=? and active=true order by tipo
            """, String.class, productLineId);
        Set<String> common = null;
        for (String value : configured) {
            Set<String> codes = configuredMaterials(Map.of("materials", value));
            if (common == null) common = new TreeSet<>(codes);
            else if (!common.equals(codes)) throw conflict("同一 PLM 产品线的开模材质配置不一致，请先核对");
        }
        if (common == null || common.isEmpty()) {
            common = new TreeSet<>();
            if (StringUtils.hasText(declaredMaterials)) {
                String[] values = declaredMaterials.toUpperCase(Locale.ROOT).split("[\\s+＋/、,，;；|&-]+");
                if (java.util.Arrays.stream(values).allMatch(value -> Set.of("PC", "TPU").contains(value))) {
                    for (String value : values) common.add("PC".equals(value) ? "20" : "10");
                }
            }
        }
        List<Map<String, String>> rows = common.stream().map(code -> Map.of(
            "code", code, "partType", ProductBusinessCodeGenerator.moldPartType(code))).toList();
        return json.valueToTree(rows);
    }

    private String productSpecificCode(String value) {
        if (!StringUtils.hasText(value)) return null;
        String normalized = value.trim().toUpperCase(Locale.ROOT).replace("-", "");
        if (normalized.matches("[A-Z]{2}")) return normalized;
        if (normalized.matches("N[A-Z]{2}[0-9]{4}(?:[0-9]{4}[A-Z0-9]{2})?")) return normalized.substring(1, 3);
        if (ProductBusinessCodeGenerator.isCompleteMoldCode(normalized)) return normalized.substring(1, 3);
        return null;
    }

    private Map<String, Object> resolvePhoneForMold(MoldResolutionRequest request, Map<String, Object> line) {
        return resolvePhoneForMold(request, line, false, null);
    }

    private Map<String, Object> resolvePhoneForMold(MoldResolutionRequest request, Map<String, Object> line,
                                                   boolean verifyOnly, String brandName) {
        List<String> submittedCodes = normalizePhoneCodes(request.phoneCodes());
        String model = StringUtils.hasText(request.modelName()) ? request.modelName() : request.model();
        if (StringUtils.hasText(model)) {
            Map<String, Object> direct = knownPhoneResolution(findPhone(normalizeName(model), brandName),
                normalizeExpectedPhoneCode(request.phoneModelCode()), request.networkType());
            boolean directAmbiguous = direct != null && "conflict".equals(direct.get("status"))
                && Set.of("手机型号名称关联了多个 PLM 标准身份，请在 PLM 核对", "手机型号名称关联了多个四位编码，请在 PLM 核对")
                    .contains(text(direct.get("reason")));
            if (direct != null && "ready".equals(direct.get("status"))) {
                if (request.phoneModelId() != null
                    && !phoneModelIds(direct).contains(request.phoneModelId())) {
                    throw invalid("钉钉审批手机身份与 PLM 标准型号不一致");
                }
                requireSubmittedPhoneCodes(submittedCodes, List.of(text(direct.get("phoneModelCode"))));
                return direct;
            }
            if (direct != null && !directAmbiguous) throw invalid(text(direct.get("reason")));

            Map<String, Object> group = registeredPhoneGroup(((Number) line.get("productLineId")).longValue(), model);
            if (group != null) {
                if (directAmbiguous && !new TreeSet<>(phoneModelIds(direct)).equals(new TreeSet<>(phoneModelIds(group)))) {
                    throw invalid(text(direct.get("reason")));
                }
                Object values = group.get("phoneModelCodes");
                List<String> registeredCodes = values instanceof Collection<?> codes
                    ? normalizePhoneCodes(codes.stream().map(Objects::toString).toList()) : List.of();
                if (request.phoneModelId() != null && !phoneModelIds(group).contains(request.phoneModelId())
                    || StringUtils.hasText(request.phoneModelCode())
                    && !registeredCodes.contains(request.phoneModelCode())) {
                    throw invalid("钉钉审批手机型号与 PLM 已登记的组合成员关系不一致");
                }
                requireSubmittedPhoneCodes(submittedCodes, registeredCodes);
                return group;
            }
            if (direct != null) throw invalid(text(direct.get("reason")));
            if (submittedCodes.size() > 1) throw invalid("多手机型号未在 PLM 登记为同一组合成员关系");
            if (model.indexOf('/') >= 0 || model.indexOf('／') >= 0) {
                throw invalid("PLM 未登记该组合型号的手机成员关系");
            }
        }

        if (request.phoneModelId() != null) {
            List<Map<String, Object>> rows = jdbc.queryForList("""
                select m.id as "phoneModelId",m.model_name as "modelName",c.code_item_id as "codeItemId",
                       c.code_value as "phoneModelCode",b.name as "brandName",m.network_type as "networkType"
                  from plm_phone_model_member m join plm_phone_brand b on b.id=m.brand_id
                  left join plm_code_item c on c.code_item_id=m.code_item_id and c.code_type='phone_model'
                 where m.id=? and m.deleted_flag=0 and m.status='enabled' and b.deleted_flag=0 and b.status='enabled'
                """, request.phoneModelId());
            if (rows.size() != 1) throw invalid("PLM 手机型号不存在或已停用");
            Map<String, Object> phone = rows.get(0);
            if (StringUtils.hasText(request.phoneModelCode())
                && !request.phoneModelCode().equals(text(phone.get("phoneModelCode")))) {
                throw invalid("手机型号编码与 PLM 主数据不一致");
            }
            requireSubmittedPhoneCodes(submittedCodes, List.of(text(phone.get("phoneModelCode"))));
            return phone;
        }
        if (!StringUtils.hasText(model)) throw invalid("审批手机型号不能为空");
        Map<String, Object> resolved = verifyOnly
            ? knownPhoneResolution(findPhone(normalizeName(model), brandName),
                normalizeExpectedPhoneCode(request.phoneModelCode()), request.networkType())
            : resolvePhone(new PhoneRequest(request.requestId(), model,
                request.phoneModelCode(), request.isNewModel(), null, request.networkType()));
        if (resolved == null) throw invalid("未找到审批手机型号编码，请先在 PLM 核对原型号");
        if (!"ready".equals(resolved.get("status"))) throw invalid(text(resolved.get("reason")));
        if (submittedCodes.size() == 1 && !submittedCodes.get(0).equals(text(resolved.get("phoneModelCode")))) {
            throw invalid("提交手机型号编码与 PLM 主数据不一致");
        }
        return resolved;
    }

    private void requireSubmittedPhoneCodes(List<String> submittedCodes, List<String> expectedCodes) {
        if (!submittedCodes.isEmpty() && !new TreeSet<>(submittedCodes).equals(new TreeSet<>(expectedCodes))) {
            throw invalid("提交的手机编码与 PLM 已核实的手机身份不一致");
        }
    }

    private Map<String, Object> registeredPhoneGroup(long productLineId, String modelName) {
        if (!StringUtils.hasText(modelName)) return null;
        if(phoneCombinations==null)return null;
        var combination=phoneCombinations.resolve(productLineId,modelName);
        if(combination==null)return null;
        var members=combination.members().stream().map(DingTalkPhoneModelCombinationService.Member::snapshot).toList();
        var base=combination.moldCodeBase();var phoneCodes=combination.members().stream().map(DingTalkPhoneModelCombinationService.Member::phoneModelCode).toList();
        var codeItems=combination.members().stream().map(DingTalkPhoneModelCombinationService.Member::codeItemId).toList();
        var ids=combination.members().stream().map(DingTalkPhoneModelCombinationService.Member::phoneModelId).toList();
        var group=new LinkedHashMap<String,Object>();group.put("status","ready");group.put("productLineId",productLineId);
        group.put("combinationId",combination.combinationId());group.put("combinationVersion",combination.versionNo());
        group.put("combinationName",combination.combinationName());group.put("modelName",combination.combinationName());
        group.put("phoneModelId",base.phoneModelId());group.put("phoneModelCode",base.phoneModelCode());group.put("codeItemId",base.codeItemId());
        group.put("moldCodeBasePhoneModelId",base.phoneModelId());group.put("moldCodeBasePhoneModelCode",base.phoneModelCode());
        group.put("phoneModelIds",ids);group.put("phoneModelCodes",phoneCodes);group.put("codeItemIds",codeItems);
        group.put("members",members);group.put("phoneModels",members);
        group.put("registrationBasis",combination.registrationBasis());
        group.put("reason","已按 PLM 登记的组合型号成员和编码基准解析");return group;
    }

    private List<String> phoneCodes(MoldResolutionRequest request, Map<String, Object> phone) {
        List<String> values = normalizePhoneCodes(request.phoneCodes());
        if (!values.isEmpty()) return values;
        return registeredPhoneCodes(phone);
    }

    private List<String> registeredPhoneCodes(Map<String, Object> phone) {
        Object group = phone.get("phoneModelCodes");
        if (group instanceof Collection<?> items) return normalizePhoneCodes(items.stream().map(Objects::toString).toList());
        return List.of(text(phone.get("phoneModelCode")));
    }

    private Map<String, Object> issuePhone(PhoneRequest request, String model, String factoryName, String expected) {
        lock("dingtalk-phone-code-allocation");
        Map<String, Object> concurrentMatch = knownPhoneResolution(
            findPhone(model, request.brandName()), expected, request.networkType());
        if (concurrentMatch != null) return concurrentMatch;
        if (!factoryName.equalsIgnoreCase(model)) {
            var factoryMatches = findPhone(factoryName, request.brandName());
            if (!factoryMatches.isEmpty()) return phoneResponse("conflict", factoryMatches, false,
                "模具印字已关联 PLM 手机，请先核对完整型号和原编码");
        }
        if (model.length() > 256 || factoryName.length() > 128) throw invalid("完整型号最多 256 字，工厂简称最多 128 字");
        Integer current = jdbc.queryForObject("""
            select greatest(
              coalesce((select last_value from plm_mold_code_sequence where sequence_key='phone_model'),0),
              coalesce((select max(code_value::integer) from plm_code_item
                         where code_type='phone_model' and code_value~'^[0-9]{4}$'),0),
              coalesce((select max(phone_code::integer) from plm_mold_model_alias
                         where phone_code~'^[0-9]{4}$'),0),
              coalesce((select max(source_code.phone_code::integer)
                          from plm_mold_source_snapshot_version s
                          cross join lateral (select coalesce(nullif(btrim(s.payload->>'code'),''),
                              nullif(btrim(s.payload->>'phone_code'),''),nullif(btrim(s.payload->>'model_code'),''),
                              nullif(btrim(s.payload->>'phoneModelCode'),'')) as phone_code) source_code
                         where lower(s.source_table) in ('model','models','phone','phones','phone_model','phone_models')
                           and source_code.phone_code~'^[0-9]{4}$'),0))
            """, Integer.class);
        int next = current == null ? 1 : current + 1;
        if (next > 9999) throw conflict("四位手机型号编码已用尽");
        String code = String.format(Locale.ROOT, "%04d", next);
        if (expected != null && !expected.equals(code)) throw conflict("传入的新手机型号编码不是当前可分配号码");
        String brand = normalizeName(request.brandName());
        String actor = "dingtalk-central";
        jdbc.update("update plm_mold_code_sequence set last_value=? where sequence_key='phone_model'", next);
        Long brandId = jdbc.queryForObject("""
            insert into plm_phone_brand(name,status,source_system,source_record_id,source_snapshot,created_by,updated_by)
            values(?,'enabled','dingtalk',?,?::jsonb,?,?)
            on conflict(lower(btrim(name))) do update set updated_at=now() returning id
            """, Long.class, brand, request.requestId() + ":brand", jsonText(request), actor, actor);
        Long codeId = jdbc.queryForObject("""
            insert into plm_code_item(code_type,code_value,code_name,status,sort_order,created_by,updated_by)
            values('phone_model',?,?,'enabled',0,?,?) returning code_item_id
            """, Long.class, code, factoryName, actor, actor);
        Long phoneId;
        try {
            phoneId = jdbc.queryForObject("""
                insert into plm_phone_model_member(brand_id,model_name,aliases,code_item_id,status,network_type,
                  source_system,source_record_id,source_snapshot,created_by,updated_by)
                values(?,?,array_remove(array[?::text],null),?,'enabled',?,'dingtalk',?,?::jsonb,?,?) returning id
                """, Long.class, brandId, model, model.equalsIgnoreCase(factoryName) ? null : factoryName, codeId,
                normalizeNetworkType(request.networkType()), request.requestId(), jsonText(request), actor, actor);
        } catch (DuplicateKeyException duplicate) {
            throw conflict("同品牌的手机型号已存在，请刷新 PLM 手机资料后重试");
        }
        jdbc.update("""
            insert into plm_mold_model_alias(source_database,source_id,phone_code,normalized_name,source_name,payload)
            values('dingtalk',?,?,lower(regexp_replace(btrim(?),'\\s+',' ','g')),?,?::jsonb)
            on conflict(source_database,source_id) do update set phone_code=excluded.phone_code,
              normalized_name=excluded.normalized_name,source_name=excluded.source_name,payload=excluded.payload
            """, request.requestId(), code, model, model, jsonText(request));
        return Map.of("status", "ready", "phoneModelId", phoneId, "codeItemId", codeId,
            "codeItemIds", List.of(codeId), "phoneModelCode", code,
            "canonicalName", model, "networkType", normalizeNetworkType(request.networkType()),
            "created", true, "reason", "PLM 已自动分配手机型号编码");
    }

    private List<Map<String, Object>> findPhone(String model, String brandName) {
        String normalized = normalizeSearchName(model);
        String normalizedBrand = StringUtils.hasText(brandName) ? normalizeSearchName(brandName) : null;
        return jdbc.queryForList("""
            select distinct m.id as "phoneModelId",m.model_name as "modelName",c.code_item_id as "codeItemId",
                   c.code_value as "phoneModelCode",b.name as "brandName",m.network_type as "networkType"
              from plm_phone_model_member m join plm_phone_brand b on b.id=m.brand_id
              left join plm_code_item c on c.code_item_id=m.code_item_id and c.code_type='phone_model'
              left join plm_mold_model_alias a on lower(a.normalized_name)=?
             where m.deleted_flag=0 and m.status='enabled' and b.deleted_flag=0 and b.status='enabled'
               and (lower(btrim(m.model_name))=? or lower(btrim(c.code_name))=? or exists(
                      select 1 from unnest(m.aliases) alias(value) where lower(btrim(alias.value))=?)
                    or (a.phone_code=c.code_value and lower(a.normalized_name)=?))
               and (cast(? as text) is null or lower(regexp_replace(btrim(b.name),'[[:space:]]+',' ','g'))=?)
            """, normalized, normalized, normalized, normalized, normalized, normalizedBrand, normalizedBrand);
    }

    private Map<String, Object> phoneRequest(String requestId) {
        List<Map<String, Object>> rows = jdbc.queryForList("select request_hash,response::text as response from plm_dingtalk_phone_request where request_id=?", requestId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private Map<String, Object> moldRequest(String requestId) {
        List<Map<String, Object>> rows = jdbc.queryForList("""
            select request_id as request_id,request_hash,request_payload::text as request_payload,response::text as response,
                   reservation_state as state,released_by as released_by
              from plm_mold_code_reservation where request_id=?
            """, requestId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private Map<String,Object> legacyMoldResolution(String requestId) {
        List<Map<String,Object>> rows=jdbc.queryForList(
            "select request_id,request_hash,request_payload::text as request_payload,response::text as response from plm_dingtalk_mold_resolution where request_id=?",
            requestId);
        return rows.isEmpty()?null:rows.get(0);
    }

    private void rememberLegacyMoldResolution(String requestId,String requestHash,MoldResolutionRequest request,
                                               Map<String,Object> response) {
        jdbc.update("""
            insert into plm_dingtalk_mold_resolution(request_id,request_hash,request_payload,response)
            values(?,?,?::jsonb,?::jsonb)
            on conflict(request_id) do update set request_hash=excluded.request_hash,
                request_payload=excluded.request_payload,response=excluded.response
            """,requestId,requestHash,jsonText(request),jsonText(response));
    }

    private void markProductCodeReferenced(Map<String,Object> response) {
        String status=text(response.get("resolutionStatus"));
        Object productLineId=response.get("productLineId");
        Object specificCode=response.get("productSpecificCode");
        if(productCodes!=null&&Set.of("new","reuse").contains(status)
            &&productLineId instanceof Number id&&specificCode instanceof String code) {
            productCodes.markReferenced(id.longValue(),code);
        }
    }

    private Map<String, Object> rememberPhone(String requestId, String requestHash, Map<String, Object> response) {
        int updated = jdbc.update("""
            insert into plm_dingtalk_phone_request(request_id,request_hash,response) values(?,?,?::jsonb)
            on conflict(request_id) do update set response=excluded.response
            where plm_dingtalk_phone_request.request_hash=excluded.request_hash
            """, requestId, requestHash, jsonText(response));
        if (updated != 1) throw conflict("同一请求ID已用于不同的手机型号资料");
        return response;
    }

    private void saveMoldRequest(String requestId, String requestHash,MoldResolutionRequest request,
                                 Map<String, Object> phone,
                                 Map<String, Object> response) {
        Object codeId = phone.get("codeItemId");
        if (!(codeId instanceof Number)) throw invalid("PLM 手机型号缺少有效的手机编码记录");
        Long applicationId = linkExistingDingTalkApplication(requestId, response);
        int saved=jdbc.update("""
            insert into plm_mold_code_reservation(request_id,request_hash,request_payload,phone_code_item_id,response,created_by)
            values(?,?,?::jsonb,?,?::jsonb,'dingtalk-central')
            on conflict(request_id) do update set request_hash=excluded.request_hash,
                request_payload=excluded.request_payload,phone_code_item_id=excluded.phone_code_item_id,
                response=excluded.response,reservation_state='active',released_at=null,released_by=null,
                release_reason=null
            where plm_mold_code_reservation.reservation_state in ('released','superseded')
            """, requestId, requestHash,jsonText(request),((Number) codeId).longValue(), jsonText(response));
        if(saved!=1)throw conflict("同一请求ID的原编码预留状态已变化，请刷新后重试");
        String kind="reuse".equals(text(response.get("resolutionStatus")))?"reuse":"new";
        Object values=response.get("moldCodes");
        if(values instanceof Collection<?> molds)for(Object value:molds)if(value instanceof Map<?,?> mold&&mold.get("code")!=null) {
            String code = text(mold.get("code"));
            String conflictMessage = "模具编码 " + code + " 已被其他请求预留或重复登记，请核对原申请";
            try {
                int inserted = jdbc.update("""
                    insert into plm_mold_code_reservation_code(request_id,code_value,reservation_kind,state)
                    values(?,?,?,'active') on conflict(request_id,code_value) do update
                        set reservation_kind=excluded.reservation_kind,state='active'
                      where plm_mold_code_reservation_code.state in ('released','superseded')
                    """, requestId, code, kind);
                if (inserted != 1) throw conflict(conflictMessage);
            } catch (DuplicateKeyException duplicate) {
                throw conflict(conflictMessage);
            }
        }
        jdbc.update("insert into plm_mold_code_reservation_event(request_id,action,actor) values(?,?,?)",
            requestId,"reuse".equals(kind)?"reused":"reserved","dingtalk-central");
        if (applicationId != null) {
            jdbc.update("update plm_mold_code_reservation set application_id=? where request_id=?",
                applicationId, requestId);
        }
    }

    private void requireMoldCodesAvailable(String requestId,Map<String,Object> response) {
        Object values=response.get("moldCodes");if(!(values instanceof Collection<?> molds))return;
        String instance=text(response.get("requestId"));
        Set<String> occupiedCodes=new LinkedHashSet<>();
        for(Object value:molds) {
            if(!(value instanceof Map<?,?> mold)||mold.get("code")==null)continue;
            String code=text(mold.get("code"));if(!StringUtils.hasText(code))continue;
            code=code.toUpperCase(Locale.ROOT);
            boolean catalog=Boolean.TRUE.equals(jdbc.queryForObject("select exists(select 1 from plm_product_mold_code where upper(btrim(mold_code))=? and deleted_flag=0)",Boolean.class,code));
            boolean inventory=Boolean.TRUE.equals(jdbc.queryForObject("select exists(select 1 from plm_inventory where upper(btrim(inventory_code))=?)",Boolean.class,code));
            List<String> applications=jdbc.queryForList("""
                select a.generated_codes from plm_mold_application a where a.deleted_flag=0
                  and a.external_instance_id is distinct from ?
                  and coalesce(a.remote_status,'')<>'TERMINATED'
                  and coalesce(a.execution_exception_json->>'state','') not in ('terminated','rejected')
                  and lower(coalesce(a.remote_result,'')) not in ('refuse','reject','rejected')
                  and coalesce(a.status,'') not in ('terminated','rejected','withdrawn')
                  and exists(select 1 from regexp_split_to_table(coalesce(a.generated_codes,''),'[[:space:]/，,、;；]+') part where upper(btrim(part))=?)
                """,String.class,instance,code);
            List<String> reservations=jdbc.queryForList("""
                select reservation.response->>'generatedCodes'
                  from plm_mold_code_reservation_code code
                  join plm_mold_code_reservation reservation on reservation.request_id=code.request_id
                 where upper(btrim(code.code_value))=? and code.state in ('active','conflict')
                   and reservation.reservation_state='active'
                """,String.class,code);
            if(catalog||inventory)occupiedCodes.add(code);
            for(String applicationCodes:applications) {
                occupiedCodes.add(code);
                occupiedCodes.addAll(moldCodes(applicationCodes));
            }
            for(String reservationCodes:reservations) {
                occupiedCodes.add(code);
                Set<String> siblings=moldCodes(reservationCodes);
                if(siblings.isEmpty())occupiedCodes.add(code);else occupiedCodes.addAll(siblings);
            }
        }
        if(!occupiedCodes.isEmpty())throw conflict("模具编码 "+String.join(" / ",occupiedCodes)+" 已在 PLM 目录、库存、申请或有效预留中占用");
    }

    /**
     * A connector can reserve a code after PLM has already imported the same
     * DingTalk instance. Link that exact instance immediately so the next
     * approval retry can run the normal automatic provisioning path. The
     * generated code set is compared before linking to avoid attaching a
     * reservation from another request that happens to reuse a phone code.
     */
    private Long linkExistingDingTalkApplication(String requestId, Map<String, Object> response) {
        String generated = text(response.get("generatedCodes"));
        if (!StringUtils.hasText(generated)) return null;
        Set<String> responseCodes = moldCodes(generated);
        if (responseCodes.isEmpty()) return null;
        List<Map<String, Object>> applications = jdbc.queryForList("""
            select application_id,generated_codes,dingtalk_code_request_id
              from plm_mold_application
             where source_system='dingtalk' and external_instance_id=? and deleted_flag=0
             order by application_id desc
            """, requestId);
        for (Map<String, Object> application : applications) {
            if (!responseCodes.equals(moldCodes(text(application.get("generated_codes"))))) continue;
            String linkedRequestId = text(application.get("dingtalk_code_request_id"));
            if (linkedRequestId != null && !linkedRequestId.equals(requestId)) continue;
            Long applicationId = ((Number) application.get("application_id")).longValue();
            String resolution = text(response.get("resolutionStatus"));
            Long productLineId = number(response.get("productLineId"));
            Long phoneModelId = number(response.get("phoneModelId"));
            String phoneCode = text(response.get("phoneModelCode"));
            Long phoneCodeItemId = null;
            if (StringUtils.hasText(phoneCode)) {
                List<Map<String, Object>> codeItems = jdbc.queryForList("""
                    select code_item_id
                      from plm_code_item
                     where code_type='phone_model' and code_value=? and deleted_flag=0
                    """, phoneCode);
                if (codeItems.size() == 1) {
                    phoneCodeItemId = ((Number) codeItems.get(0).get("code_item_id")).longValue();
                }
            }
            boolean v2 = responseCodes.stream().allMatch(code ->
                code.length() == 10 && Set.of('D', 'J', 'H').contains(code.charAt(5)));
            boolean automatic = "new".equals(resolution) && v2
                && productLineId != null && phoneModelId != null && phoneCodeItemId != null;
            jdbc.update("""
                update plm_mold_application
                   set dingtalk_code_request_id=coalesce(dingtalk_code_request_id,?),
                       dingtalk_auto_provision=dingtalk_auto_provision or ?,
                       product_line_id=coalesce(product_line_id,?),
                       phone_model_id=coalesce(phone_model_id,?),
                       phone_code_item_id=coalesce(phone_code_item_id,?),
                       execution_intent=case when ? then 'new' else execution_intent end,
                       provisioning_status=case when ? and approval_granted then 'pending' else provisioning_status end,
                       version_no=version_no+1,updated_at=now()
                 where application_id=? and (dingtalk_code_request_id is null or dingtalk_code_request_id=?)
                """, requestId, automatic, productLineId, phoneModelId, phoneCodeItemId,
                automatic, automatic, applicationId, requestId);
            return applicationId;
        }
        return null;
    }

    private Set<String> moldCodes(String value) {
        if (!StringUtils.hasText(value)) return Set.of();
        try {
            return new TreeSet<>(ProductBusinessCodeGenerator.splitCompleteMoldCodes(value));
        } catch (BusinessException ignored) {
            return Set.of();
        }
    }

    private Long number(Object value) {
        return value instanceof Number number ? number.longValue() : null;
    }

    private void rejectTerminalOrSupersededRequest(Map<String,Object> row) {
        String state=text(row.get("state"));
        if("superseded".equals(state))
            throw conflict("该请求ID的模具编码预留已被新方案替代，请使用新的请求ID");
        if("released".equals(state)&&"dingtalk-sync".equals(text(row.get("released_by"))))
            throw conflict("该钉钉审批已撤回或拒绝，不能复用原请求ID，请在新审批中重新生成编码");
    }

    private boolean expiredReservation(Map<String,Object> row) {
        return "released".equals(text(row.get("state")));
    }

    private Map<String,Object> prior(Map<String,Object> row,String requestedHash) {
        if (!requestedHash.equals(text(row.get("request_hash")))) {
            throw conflict("同一请求ID已用于不同的编码资料");
        }
        return readJson(row.get("response"));
    }

    private Map<String,Object> prior(Map<String,Object> row,String requestedHash,MoldResolutionRequest request) {
        Map<String,Object> previous=readJson(row.get("response"));
        if(requestedHash.equals(text(row.get("request_hash")))
            ||equivalentMoldRequest(row,request,previous))return previous;
        throw conflict("同一请求ID已用于不同的编码资料");
    }

    /**
     * Connector releases have changed some display-name fields over time. A
     * changed JSON fingerprint is safe to replay only when resolving both
     * requests still produces the same complete coding identity and their
     * engineering controls agree.
     */
    private boolean equivalentMoldRequest(Map<String,Object> row,MoldResolutionRequest request,
                                          Map<String,Object> previous) {
        if(request==null||!trustedContentFingerprint(text(row.get("request_id")))
            ||!Set.of("new","reuse").contains(text(previous.get("resolutionStatus"))))return false;
        try {
            MoldResolutionRequest savedRequest=null;
            String payload=text(row.get("request_payload"));
            if(StringUtils.hasText(payload))savedRequest=json.readValue(payload,MoldResolutionRequest.class);
            else if(StringUtils.hasText(request.structureDescription()))return false;
            if(savedRequest!=null&&!sameRequestControls(savedRequest,request))return false;
            MoldResolutionRequest currentRequest=withDefaultMoldIntent(request);
            Map<String,Object> current=resolveLegacyMoldInternal(currentRequest,true,null);
            if(!Objects.equals(text(previous.get("resolutionStatus")),text(current.get("resolutionStatus"))))return false;
            if(!moldCodes(text(previous.get("generatedCodes"))).equals(moldCodes(text(current.get("generatedCodes")))))return false;
            if(!sameOptionalIdentity(previous.get("productLineId"),current.get("productLineId")))return false;
            if(!Objects.equals(text(previous.get("productSpecificCode")),text(current.get("productSpecificCode"))))return false;
            if(!Objects.equals(registeredPhoneCodes(asMap(previous.get("businessPhone"))),
                               registeredPhoneCodes(asMap(current.get("businessPhone")))))return false;
            if(!new TreeSet<>(phoneModelIds(asMap(previous.get("businessPhone"))))
                .equals(new TreeSet<>(phoneModelIds(asMap(current.get("businessPhone"))))))return false;
            if(!normalizedMaterials(previous).equals(normalizedMaterials(current)))return false;
            if(!sameOptionalIdentity(previous.get("relationId"),current.get("relationId"))
                ||!sameOptionalIdentity(previous.get("relationVersion"),current.get("relationVersion")))return false;
            return true;
        } catch(Exception ignored) {
            return false;
        }
    }

    private boolean trustedContentFingerprint(String requestId) {
        if(requestId==null)return false;
        return requestId.matches("dingtalk-generate:[0-9a-fA-F]{64}")
            ||requestId.matches("[0-9a-fA-F]{32}");
    }

    private boolean sameRequestControls(MoldResolutionRequest saved,MoldResolutionRequest current) {
        if(!Objects.equals(normalizeName(saved.structureDescription()),normalizeName(current.structureDescription())))return false;
        String savedHole=normalizeHole(saved.holeType()),currentHole=normalizeHole(current.holeType());
        if(!Objects.equals(savedHole,currentHole))return false;
        String savedIntent=StringUtils.hasText(saved.intent())?normalizeIntent(saved.intent()):"new";
        String currentIntent=StringUtils.hasText(current.intent())?normalizeIntent(current.intent()):"new";
        if(!savedIntent.equals(currentIntent)||!Objects.equals(saved.relationId(),current.relationId())
            ||!Objects.equals(saved.relationVersion(),current.relationVersion()))return false;
        if(saved.codeRuleVersion()!=null&&current.codeRuleVersion()!=null
            &&!saved.codeRuleVersion().equals(current.codeRuleVersion()))return false;
        if(saved.productLineId()!=null&&current.productLineId()!=null
            &&!saved.productLineId().equals(current.productLineId()))return false;
        if(saved.phoneModelId()!=null&&current.phoneModelId()!=null
            &&!saved.phoneModelId().equals(current.phoneModelId()))return false;
        if(StringUtils.hasText(saved.phoneModelCode())&&StringUtils.hasText(current.phoneModelCode())
            &&!saved.phoneModelCode().equals(current.phoneModelCode()))return false;
        if(saved.materialCodes()!=null&&!saved.materialCodes().isEmpty()
            &&current.materialCodes()!=null&&!current.materialCodes().isEmpty()
            &&!new TreeSet<>(normalizeMaterials(saved.materialCodes()))
                .equals(new TreeSet<>(normalizeMaterials(current.materialCodes()))))return false;
        return saved.phoneCodes()==null||saved.phoneCodes().isEmpty()
            ||current.phoneCodes()==null||current.phoneCodes().isEmpty()
            ||new TreeSet<>(normalizePhoneCodes(saved.phoneCodes()))
                .equals(new TreeSet<>(normalizePhoneCodes(current.phoneCodes())));
    }

    private MoldResolutionRequest withDefaultMoldIntent(MoldResolutionRequest request) {
        if(StringUtils.hasText(request.intent()))return request;
        return new MoldResolutionRequest(request.requestId(),request.tipo(),request.model(),request.modelName(),
            request.productLineId(),request.phoneModelId(),request.phoneModelCode(),request.isNewModel(),
            request.networkType(),"new",request.holeType(),request.structureDescription(),request.relationId(),
            request.relationVersion(),request.materialCodes(),request.moldPrefixes(),request.phoneCodes(),
            request.submittedMoldCodes(),request.codeRuleVersion());
    }

    @SuppressWarnings("unchecked")
    private Map<String,Object> asMap(Object value) {
        return value instanceof Map<?,?> map?(Map<String,Object>)map:Map.of();
    }

    private boolean sameOptionalIdentity(Object first,Object second) {
        if(first==null||!StringUtils.hasText(text(first)))return second==null||!StringUtils.hasText(text(second));
        if(second==null||!StringUtils.hasText(text(second)))return false;
        return text(first).equals(text(second));
    }

    private Set<String> normalizedMaterials(Map<String,Object> response) {
        Object values=response.get("materialCodes");
        if(values instanceof Collection<?> materials) {
            return new TreeSet<>(normalizeMaterials(materials.stream().map(Objects::toString).toList()));
        }
        Object molds=response.get("moldCodes");
        if(molds instanceof Collection<?> rows) {
            return rows.stream().filter(Map.class::isInstance).map(Map.class::cast)
                .map(row->text(row.get("materialCode"))).filter(StringUtils::hasText)
                .map(value->normalizeMaterials(List.of(value)).get(0)).collect(Collectors.toCollection(TreeSet::new));
        }
        return Set.of();
    }

    private Map<String, Object> phoneResponse(String status, List<Map<String, Object>> matches,
                                             boolean created, String reason) {
        Map<String, Object> row = matches.isEmpty() ? Map.of() : matches.get(0);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("status", status); result.put("phoneModelId", row.getOrDefault("phoneModelId", 0));
        result.put("phoneModelIds", matches.stream().map(item -> item.get("phoneModelId"))
            .filter(Objects::nonNull).toList());
        result.put("codeItemId", row.getOrDefault("codeItemId", 0));
        result.put("codeItemIds", matches.stream().map(item -> item.get("codeItemId"))
            .filter(Objects::nonNull).toList());
        result.put("phoneModelCode", text(row.get("phoneModelCode")));
        result.put("canonicalName", text(row.get("modelName")));
        result.put("networkType", normalizeNetworkType(text(row.get("networkType"))));
        result.put("created", created); result.put("reason", reason);
        return result;
    }

    private Map<String, Object> knownPhoneResolution(List<Map<String, Object>> matches, String expected,
                                                    String networkType) {
        if (matches.isEmpty()) return null;
        String requestedNetwork = normalizeNetworkType(networkType);
        if (StringUtils.hasText(requestedNetwork)) {
            List<Map<String, Object>> matchingNetwork = matches.stream()
                .filter(row -> requestedNetwork.equals(normalizeNetworkType(text(row.get("networkType")))))
                .toList();
            Set<String> registeredNetworks = matches.stream()
                .map(row -> text(row.get("networkType")))
                .filter(StringUtils::hasText)
                .map(this::normalizeNetworkType)
                .filter(StringUtils::hasText).collect(Collectors.toSet());
            if (!matchingNetwork.isEmpty()) {
                matches = matchingNetwork;
            } else if (matches.size() == 1 && registeredNetworks.isEmpty()) {
                // Older phone records may have no network attribute. Keep the exact
                // single identity usable until an engineer fills that attribute.
            } else {
                return phoneResponse("conflict", matches, false,
                    "手机型号已登记其他网络制式，请在 PLM 核对型号属性");
            }
        }
        long identityCount = matches.stream().map(row -> text(row.get("phoneModelId"))).distinct().count();
        if (identityCount != 1) {
            return phoneResponse("conflict", matches, false,
                "手机型号名称关联了多个 PLM 标准身份，请在 PLM 核对");
        }
        Set<String> values = matches.stream().map(row -> text(row.get("phoneModelCode")))
            .filter(value -> value.matches("[0-9]{4}"))
            .collect(Collectors.toCollection(TreeSet::new));
        if (values.size() > 1) return phoneResponse("conflict", matches, false,
            "手机型号名称关联了多个四位编码，请在 PLM 核对");
        if (matches.stream().anyMatch(row -> !text(row.get("phoneModelCode")).matches("[0-9]{4}"))) {
            return phoneResponse("missing", matches, false,
                "手机型号缺少有效的四位手机编码，请先在 PLM 核对");
        }
        String code = values.iterator().next();
        if (expected != null && !expected.equals(code)
            || matches.stream().anyMatch(row -> !expectedOrAnyExpectedMatches(row, expected))) {
            return phoneResponse("conflict", matches, false,
                "传入手机型号编码与 PLM 主数据不一致");
        }
        return phoneResponse("ready", matches, false, "");
    }

    private boolean expectedOrAnyExpectedMatches(Map<String, Object> row, String expected) {
        return expected == null || expected.equals(text(row.get("phoneModelCode")));
    }

    private String normalizeNetworkType(String value) {
        if (!StringUtils.hasText(value)) return "";
        String normalized = value.trim().toUpperCase(Locale.ROOT);
        boolean has4g = normalized.contains("4G");
        boolean has5g = normalized.contains("5G");
        if (has4g && has5g) throw invalid("网络制式只能明确为 4G 或 5G 中的一种");
        if (has5g) return "5G";
        if (has4g) return "4G";
        throw invalid("网络制式仅支持 4G 或 5G");
    }

    private List<String> materials(MoldResolutionRequest request, Map<String, Object> line) {
        Set<String> configured = configuredMaterials(line);
        if (request.materialCodes() != null && !request.materialCodes().isEmpty()) {
            List<String> selected = normalizeMaterials(request.materialCodes());
            if (selected.size() != request.materialCodes().stream().filter(StringUtils::hasText).distinct().count()
                || selected.stream().anyMatch(value -> !Set.of("10", "20").contains(value))) {
                throw invalid("材质编码仅支持已登记的 TPU(10) 或 PC(20)");
            }
            if (configured.isEmpty() || !configured.containsAll(selected)) {
                throw invalid("所选材质未在 PLM 产品线材质配置中登记");
            }
            return selected;
        }
        return List.copyOf(configured);
    }

    private Set<String> configuredMaterials(Map<String, Object> line) {
        JsonNode node = readNode(line.get("materials"));
        if (!node.isArray()) return Set.of();
        Set<String> result = new TreeSet<>();
        node.forEach(item -> {
            String code = text(item.path("code").asText());
            if (Set.of("10", "20").contains(code)) result.add(code);
        });
        return result;
    }

    private List<String> normalizeMaterials(Collection<String> values) {
        return values.stream().filter(StringUtils::hasText).map(String::trim)
            .map(value -> switch (value.toUpperCase(Locale.ROOT)) {
                case "TPU" -> "10"; case "PC" -> "20"; default -> value;
            }).distinct().sorted().toList();
    }

    private List<String> normalizePhoneCodes(Collection<String> values) {
        if (values == null) return List.of();
        List<String> normalized = values.stream().filter(StringUtils::hasText).map(String::trim).distinct().toList();
        if (normalized.stream().anyMatch(value -> !value.matches("[0-9]{4}"))) throw invalid("手机型号编码须为四位数字");
        return normalized;
    }

    private List<String> normalizePrefixes(Collection<String> values) {
        if (values == null) return List.of();
        return values.stream().filter(StringUtils::hasText).map(value -> value.trim().toUpperCase(Locale.ROOT))
            .filter(value -> value.matches("M[A-Z]{2}(10|20)")).distinct().sorted().toList();
    }

    private List<String> normalizeMoldCodes(Collection<String> values) {
        if (values == null) return List.of();
        return values.stream().filter(StringUtils::hasText).map(value -> value.trim().toUpperCase(Locale.ROOT)).distinct().toList();
    }

    private void validateSubmittedCodes(List<String> submitted, List<String> prefixes, String phone,
                                        String productSpecificCode) {
        if (submitted.isEmpty()) throw invalid("历史模具编码不能为空");
        Set<String> actual = new TreeSet<>();
        for (String value : submitted) {
            if (!ProductBusinessCodeGenerator.isCompleteMoldCode(value)) {
                throw invalid("历史模具编码必须是完整模具编码，不能使用五位目录前缀");
            }
            ProductBusinessCodeGenerator.MoldCodeParts parsed;
            try {
                parsed = codes.parseMoldCode(value, productSpecificCode, List.of("10", "20"), phone);
            } catch (BusinessException malformed) {
                throw invalid("历史模具编码与产品、手机或材质编码不一致");
            }
            actual.add("M" + parsed.productSpecificCode() + parsed.materialCode());
        }
        if (!prefixes.isEmpty()
            && (submitted.size() != prefixes.size() || !actual.equals(new TreeSet<>(prefixes)))) {
            throw invalid("历史模具编码材质范围不一致");
        }
    }

    private Map<String, Object> pending(String reason, Map<String, Object> phone, List<String> phoneCodes) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("resolutionStatus", "pending"); result.put("status", "pending");
        result.put("businessPhone", phone); result.put("businessPhoneCodes", phoneCodes);
        result.put("moldCodes", List.of()); result.put("generatedCodes", ""); result.put("reason", reason);
        return result;
    }

    private String normalizeIntent(String value) {
        String normalized = text(value).toLowerCase(Locale.ROOT);
        if (Set.of("new", "new_set", "新开", "新模").contains(normalized)) return "new";
        if (Set.of("reuse", "shared_existing", "沿用", "复用", "共模").contains(normalized)) return "reuse";
        throw invalid("开模方式必须是 new 或 reuse");
    }

    private String normalizeHole(String value) {
        return switch (text(value).toLowerCase(Locale.ROOT)) {
            case "d", "large", "大孔", "agujero grande" -> "large";
            case "j", "precision", "精孔", "agujero fino" -> "precision";
            case "h", "mixed", "mixto", "混合", "混合孔" -> "mixed";
            default -> "";
        };
    }

    private String normalizeExpectedPhoneCode(String value) {
        if (!StringUtils.hasText(value)) return null;
        if (!value.trim().matches("[0-9]{4}")) throw invalid("手机型号编码须为四位数字");
        return value.trim();
    }

    private String normalizeSearchName(String value) {
        return normalizeName(value).toLowerCase(Locale.ROOT);
    }

    private String normalizeName(String value) {
        return value == null ? "" : value.trim().replaceAll("\\s+", " ");
    }

    private String escapeLike(String value) {
        return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    private String requireText(String value, String field) {
        if (!StringUtils.hasText(value)) throw invalid(field + "不能为空");
        return value.trim();
    }

    private String text(Object value) {
        return value == null ? "" : value.toString().trim();
    }

    private String jsonText(Object value) {
        try { return json.writeValueAsString(value); }
        catch (JsonProcessingException exception) { throw new IllegalStateException("统一编码响应序列化失败", exception); }
    }

    private Map<String, Object> readJson(Object value) {
        try { return json.readValue(text(value), new com.fasterxml.jackson.core.type.TypeReference<>() {}); }
        catch (Exception exception) { throw new IllegalStateException("统一编码响应读取失败", exception); }
    }

    private JsonNode readNode(Object value) {
        try { return value instanceof JsonNode node ? node : json.readTree(text(value)); }
        catch (Exception exception) { return json.createArrayNode(); }
    }

    private Object jsonValue(Object value) {
        return json.convertValue(readNode(value), Object.class);
    }

    private String hash(Object value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(jsonText(value).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (Exception exception) { throw new IllegalStateException(exception); }
    }

    private void lock(String key) {
        jdbc.queryForObject("select pg_advisory_xact_lock(hashtextextended(?,0))", Object.class, key);
    }

    private void lockMoldCodeAllocation() {
        jdbc.execute("select pg_advisory_xact_lock(610131102)");
    }

    private static BusinessException invalid(String message) { return new BusinessException(40001, message); }
    private static BusinessException conflict(String message) { return new BusinessException(40901, message); }
}
