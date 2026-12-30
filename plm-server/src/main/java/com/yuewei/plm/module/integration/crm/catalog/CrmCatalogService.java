package com.yuewei.plm.module.integration.crm.catalog;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yuewei.plm.common.exception.BusinessException;
import com.yuewei.plm.module.pilot.PilotAccessService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import static com.yuewei.plm.module.integration.crm.catalog.CrmCatalogData.invalid;
import static com.yuewei.plm.module.integration.crm.catalog.CrmCatalogWorkflow.ORDER_MODE_REQUIRED;
import static com.yuewei.plm.module.integration.crm.catalog.CrmCatalogWorkflow.orderModeAvailable;

@Service
@RequiredArgsConstructor
public class CrmCatalogService {
    private static final List<String> DESCRIPTION_FIELDS = List.of("descriptionZh","descriptionEn","descriptionEs");
    private static final int MAX_DESCRIPTION_BYTES = 65_535;
    private final CrmCatalogClient crm;
    private final CrmCatalogData data;
    private final CrmCatalogStore store;
    private final CrmCatalogWorkflow workflow;
    private final PilotAccessService access;
    private final ObjectMapper json;
    private final CrmSkuBindingTasks bindingTasks;

    public long enqueueApprovalMoldStatus(long productId,String requestId,Long priorJobId,boolean retryRequested) {
        var line=resolve(productId);
        if(line.id()!=productId)throw invalid("开模审批的 CRM 状态动作必须对应产品线");
        if(priorJobId!=null&&priorJobId>0){
            var prior=store.approvalJobStatus(productId,priorJobId);
            if(prior==null)throw invalid("CRM 开模状态同步记录不存在");
            if(retryRequested&&"failed".equals(prior.get("state")))store.retry(productId,priorJobId,access.actorId());
            return priorJobId;
        }
        var payload=json.createObjectNode();
        var skuCodes=new LinkedHashSet<String>();
        for(var receipt:store.receipts(productId)){
            String code=Objects.toString(receipt.get("itemCode"),"").trim();
            if(!code.isBlank())skuCodes.add(code);
        }
        payload.set("skuCodes",json.valueToTree(skuCodes));
        return store.enqueue(productId,requestId,"APPROVAL_MOLD_STATUS",payload,access.actorId());
    }

    public Map<String,Object> approvalMoldStatusJob(long productId,long jobId) {
        var row=store.approvalJobStatus(productId,jobId);
        if(row==null)throw invalid("CRM 开模状态同步记录不存在");
        return row;
    }

    public long enqueueApprovalMoldStatusFromConnector(long productId,String requestId,List<String> skuCodes,boolean retryRequested) {
        return enqueueApprovalMoldStatus(productId,requestId,skuCodes,null,retryRequested);
    }

    /** Queue the same PLM CRM status task directly from a PLM approval action. */
    public long enqueueApprovalMoldStatusFromPlm(long productId,String requestId,List<String> skuCodes,Long phoneModelId,boolean retryRequested) {
        return enqueueApprovalMoldStatus(productId,requestId,skuCodes,phoneModelId,retryRequested);
    }

    private long enqueueApprovalMoldStatus(long productId,String requestId,List<String> skuCodes,Long phoneModelId,boolean retryRequested) {
        if(requestId==null||requestId.isBlank()||requestId.length()>128)throw invalid("开模状态请求编号无效");
        if(!crm.ready())throw invalid("CRM 同步接口尚未配置");
        var targets=new LinkedHashSet<String>();
        if(skuCodes!=null)for(String value:skuCodes){String code=Objects.toString(value,"").trim();if(!code.isBlank())targets.add(code);}
        if(targets.isEmpty()&&phoneModelId!=null&&phoneModelId>0){
            var line=data.product(productId);
            if(line.id()!=productId)throw invalid("开模状态动作必须对应 PLM 产品线");
            data.skus(line,null,phoneModelId,"").stream().map(CrmCatalogData.Sku::itemCode)
                    .filter(code->code!=null&&!code.isBlank()).forEach(targets::add);
        }
        if(targets.isEmpty()||targets.size()>500||targets.stream().anyMatch(code->code.length()>128))throw invalid("CRM 已开模状态缺少有效的 PLM 成品编码");
        var line=data.product(productId);
        if(line.id()!=productId)throw invalid("开模状态事件必须对应 PLM 产品线");
        var payload=json.createObjectNode();payload.set("skuCodes",json.valueToTree(targets));
        long job=store.enqueue(productId,requestId,"APPROVAL_MOLD_STATUS",payload,null);
        var status=store.approvalJobStatus(productId,job);
        if(retryRequested&&status!=null&&"failed".equals(status.get("state"))){store.retryApprovalJobFromConnector(productId,job);}
        return job;
    }

    public Map<String,Object> approvalMoldStatusJobFromConnector(long productId,long jobId) {
        var row=store.approvalJobStatus(productId,jobId);
        if(row==null)throw invalid("CRM 开模状态同步记录不存在");
        return row;
    }

    public Map<String,Object> approvalMoldStatusJobFromPlm(long productId,long jobId) {
        return approvalMoldStatusJobFromConnector(productId,jobId);
    }

    Map<String,Object> options(long context) {
        var line = resolve(context);
        var all = data.skus(line,context == line.id() ? null : context,null,visibility());
        var ids = all.stream().map(CrmCatalogData.Sku::id).toList();
        var mappings = data.mappings(line.id()).stream().filter(m -> ids.containsAll(m.skuIds())).toList();
        var result = new LinkedHashMap<String,Object>();
        boolean write = access.hasPermission("product:write");
        boolean managePublication = write && line.id()==context && line.launched() && access.hasPermission("documents:publish");
        result.put("enabled",crm.ready());
        result.put("canWrite",write);
        result.put("canPublish",managePublication && line.onSale());
        result.put("canUnpublish",managePublication);
        result.put("product",line);
        result.put("contextId",context);
        result.put("skus",all.stream().map(sku -> Map.of("sku",sku,"molds",data.ordinaryMolds(line.id(),sku),
                "linkedMoldSetIds",store.linkedMolds(Long.toString(sku.id())),
                "inContext",line.id()==context || sku.parentId()==context || sku.id()==context)).toList());
        result.put("mappings",mappings);
        result.putAll(status(line,context,all,mappings.stream().map(CrmCatalogData.Mapping::id).toList()));
        return result;
    }

    Map<String,Object> status(long context) {
        var line = resolve(context);
        var skus = data.skus(line,context == line.id() ? null : context,null,visibility());
        var ids = skus.stream().map(CrmCatalogData.Sku::id).toList();
        var mappings = data.mappings(line.id()).stream().filter(m -> ids.containsAll(m.skuIds()))
                .map(CrmCatalogData.Mapping::id).toList();
        return status(line,context,skus,mappings);
    }

    private Map<String,Object> status(CrmCatalogData.Product line, long context,
                                      List<CrmCatalogData.Sku> skus, List<Long> mappings) {
        long product = line.id();
        var visible = skus.stream().map(CrmCatalogData.Sku::id).collect(java.util.stream.Collectors.toSet());
        var receiptRows = store.receipts(product).stream().filter(row ->
                row.get("localSkuId") instanceof Number sku && visible.contains(sku.longValue()) ||
                row.get("mappingId") instanceof Number mapping && mappings.contains(mapping.longValue())).toList();
        var status = new LinkedHashMap<String,Object>();
        status.put("jobs",store.latest(product));
        status.put("receipts",receiptRows);
        status.put("skuBindingTasks",visibleBindingTasks(line, context, skus));
        status.put("modelSync",store.modelStatus(product));
        status.put("link",store.product(product));
        return status;
    }

    private List<CrmSkuBindingTasks.Receipt> visibleBindingTasks(CrmCatalogData.Product line, long context,
                                                                List<CrmCatalogData.Sku> skus) {
        var rows = bindingTasks.receipts(line.id());
        if (rows.isEmpty()) return rows;
        var visibleIds = skus.stream().map(CrmCatalogData.Sku::id).collect(java.util.stream.Collectors.toSet());
        var visibleCodes = skus.stream().map(CrmCatalogData.Sku::itemCode).collect(java.util.stream.Collectors.toSet());
        boolean lineWide = line.id() == context && (!access.usesRoleScopes()
                || access.canUseUnscoped("project:view") || access.canUseUnscoped("collaboration:view"));
        var phoneCodes = lineWide ? Set.<String>of() : data.visibleProjectPhoneCodes(line.id(), context, visibility());
        return rows.stream().filter(row -> lineWide
                || (row.localSkuId() != null && visibleIds.contains(row.localSkuId()))
                || (row.localSkuId() == null || "pending_review".equals(row.status()))
                    && (visibleCodes.contains(row.itemCode()) || phoneCodes.contains(row.phoneModelCode()))).toList();
    }

    Map<String, Object> retrySkuBinding(long context, long taskId) {
        var line = resolve(context);
        access.requireActionOn("product:write", "product", context);
        var skus = data.skus(line, line.id() == context ? null : context, null, visibility());
        var task = visibleBindingTasks(line, context, skus).stream().filter(row -> row.bindingTaskId() == taskId)
                .findFirst().orElseThrow(() -> invalid("当前项目没有对应的 CRM SKU 绑定任务"));
        if (!Set.of("pending_review", "failed").contains(task.status())) {
            throw invalid("此 CRM SKU 绑定任务当前无需重新核验");
        }
        for (var sku : skus) {
            if (sku.itemCode().equals(task.itemCode())) access.requireActionOn("product:write", "product", sku.id());
        }
        if (!bindingTasks.retry(line.id(), taskId)) throw invalid("CRM SKU 绑定任务已变化，请刷新");
        return Map.of("bindingTaskId", taskId);
    }

    Map<String,Object> dictionaries(long context) {
        resolve(context);
        return remote(() -> Map.of("catalog",crm.catalog(),"brands",crm.brands()));
    }

    JsonNode candidates(long context, String keyword, int page) {
        resolve(context);
        access.requirePermission("product:write");
        if (keyword.length()>120 || page<1) throw invalid("CRM 查询条件无效");
        return remote(() -> crm.candidates(keyword,page));
    }

    Map<String,Object> pairingOptions(long context) {
        pairingProduct(context);
        var result = new LinkedHashMap<String,Object>();
        result.put("enabled", crm.ready());
        var saved = store.product(context);
        var scope = store.pairingScope(context);
        if (scope == null) scope = new CrmCatalogStore.PairingScope("", List.of());
        String productId = scope.primaryCrmProductId().isBlank()
                ? saved == null ? "" : saved.crmProductId() : scope.primaryCrmProductId();
        if (productId.isEmpty() && crm.ready()) {
            productId = remote(() -> crm.result(context)).path("productId").asText("");
        }
        result.put("crmProductId", productId);
        result.put("primaryCrmProductId", productId);
        result.put("relatedCrmProductIds", scope.relatedCrmProductIds());
        result.putAll(pairingStatusFor(context, 0));
        return result;
    }

    Map<String,Object> pairingStatus(long context, long jobId) {
        pairingProduct(context);
        return pairingStatusFor(context, jobId);
    }

    private Map<String,Object> pairingStatusFor(long product, long jobId) {
        var job = store.pairingJob(product, jobId);
        if (job != null) {
            var payload = store.read((String) job.remove("payload"));
            if (!pairingScopeContains(CrmSkuPairing.skuIds(payload))) job = null;
            else if (job.get("result") instanceof String raw) job.put("result", store.read(raw));
        }
        var status = new LinkedHashMap<String,Object>();
        status.put("job", job);
        status.put("busy", store.hasActive(product));
        return status;
    }

    Map<String,Object> previewPairing(long context, CrmSkuPairing.Preview input) {
        var line = pairingProduct(context);
        var ids = checkedPairingIds(input.skuIds());
        var crmProduct = pairingTarget(context, input.primaryId());
        var relatedProducts = checkedRelatedCrmIds(crmProduct, input.relatedCrmProductIds());
        var available = data.pairingSkus(line);
        var writable = writablePairingIds(ids);
        var sources = ids.stream().filter(writable::contains).map(available::get).filter(Objects::nonNull)
                .map(CrmSkuPairing.Source::of).toList();
        var unavailable = ids.stream().filter(id -> !available.containsKey(id) || !writable.contains(id)).toList();
        JsonNode groups = json.createArrayNode();
        if (!sources.isEmpty()) {
            var response = remote(() -> crm.previewPairing(Map.of("externalProductId", Long.toString(context),
                    "crmProductId", crmProduct, "primaryCrmProductId", crmProduct,
                    "relatedCrmProductIds", relatedProducts, "sources", sources)));
            groups = response.path("groups");
            if (!groups.isArray() || groups.size() != sources.size()) throw invalid("CRM 配对预览不完整，请重新预览");
        }
        return Map.of("groups", groups, "unavailableSkuIds", unavailable);
    }

    Map<String,Object> confirmPairing(long context, CrmSkuPairing.Submission input) {
        var line = pairingProduct(context);
        if (!crm.ready()) throw invalid("CRM 商品同步尚未启用");
        if (input.batchId() == null || !input.batchId().matches("[A-Za-z0-9_-]{8,64}")) throw invalid("请选择有效的配对批次");
        if (input.selections() == null || input.selections().size() > CrmSkuPairing.MAX_SKUS
                || input.selections().stream().anyMatch(Objects::isNull)) throw invalid("请选择要提交的配对");
        var ids = checkedPairingIds(input.selections().stream().map(CrmSkuPairing.Selection::skuId).toList());
        if (!pairingScopeContains(ids)) throw new BusinessException(40103, "部分 SKU 不在可维护范围内");
        var available = data.pairingSkus(line);
        String primaryProductId = pairingTarget(context, input.primaryId());
        var relatedProductIds = checkedRelatedCrmIds(primaryProductId, input.relatedCrmProductIds());
        var payload = json.createObjectNode().put("externalProductId", Long.toString(context))
                .put("crmProductId", primaryProductId).put("batchId", input.batchId());
        if (input.primaryCrmProductId() != null || input.relatedCrmProductIds() != null) {
            payload.put("primaryCrmProductId", primaryProductId);
            payload.set("relatedCrmProductIds", json.valueToTree(relatedProductIds));
        }
        var rows = payload.putArray("selections");
        var used = new HashSet<String>();
        for (var selection : input.selections()) {
            var sku = available.get(selection.skuId());
            if (sku == null) throw invalid("PLM 成品资料已变化，请重新预览");
            var aliases = selection.relatedIds();
            if (aliases.size() > 100 || selection.fingerprint() == null || !selection.fingerprint().matches("[0-9a-f]{64}")) {
                throw invalid("请重新预览并选择有效的 SKU 配对");
            }
            String primary = checkedCrmId(selection.primarySkuId());
            var sampleIds = aliases.stream().map(this::checkedCrmId).sorted().toList();
            if (!used.add(primary) || !sampleIds.stream().allMatch(used::add)) throw invalid("同一 CRM SKU 只能配对一条 PLM SKU");
            var row = rows.addObject().put("primarySkuId", primary).put("fingerprint", selection.fingerprint());
            row.set("source", json.valueToTree(CrmSkuPairing.Source.of(sku)));
            row.set("sampleSkuIds", json.valueToTree(sampleIds));
            row.set("relatedSkuIds", json.valueToTree(sampleIds));
        }
        return Map.of("jobId", store.enqueue(context, input.batchId(), CrmSkuPairing.ACTION, payload, access.actorId()));
    }

    private CrmCatalogData.Product pairingProduct(long context) {
        var line = resolve(context);
        if (line.id() != context) throw invalid("请从归档 SKU 列表选择产品");
        access.requireActionOn("product:write", "product", context);
        return line;
    }

    private boolean pairingScopeContains(List<Long> ids) {
        return !ids.isEmpty() && writablePairingIds(ids).size() == ids.size();
    }

    private Set<Long> writablePairingIds(List<Long> ids) {
        return data.writablePairingIds(ids, access.visibleSqlClauseFor("product:write", "product", "s.product_id"));
    }

    private List<Long> checkedPairingIds(List<Long> ids) {
        if (ids == null || ids.isEmpty() || ids.size() > CrmSkuPairing.MAX_SKUS
                || ids.stream().anyMatch(id -> id == null || id <= 0) || new HashSet<>(ids).size() != ids.size()) {
            throw invalid("每批请选择 1 到 1000 条不同的 PLM SKU");
        }
        return ids;
    }

    private String pairingTarget(long product, String crmProductId) {
        String target = checkedCrmId(crmProductId);
        var saved = store.product(product);
        if (saved != null && !saved.crmProductId().equals(target)) throw invalid("此 PLM 产品已绑定另一 CRM 商品，请核对");
        return target;
    }

    private String checkedCrmId(String input) {
        if (input == null || input.isBlank() || input.strip().length() > 32) throw invalid("请选择有效的 CRM 商品或 SKU");
        return input.strip();
    }

    private List<String> checkedRelatedCrmIds(String primary, List<String> input) {
        if (input == null) return List.of();
        if (input.size() > 49) throw invalid("请选择不超过 49 个附加 CRM 商品");
        var related = input.stream().map(this::checkedCrmId).sorted().toList();
        if (related.contains(primary) || new HashSet<>(related).size() != related.size()) {
            throw invalid("CRM 商品范围存在重复，请重新选择");
        }
        return related;
    }

    Map<String,Object> skuCandidates(long context, String seriesId) {
        resolve(context);
        access.requirePermission("product:write");
        if (seriesId.isBlank() || seriesId.length()>128) throw invalid("请选择 CRM 产品系列");
        return remote(() -> {
            var product = crm.series(seriesId);
            JsonNode effective = product.path("catalogConfig");
            if (effective.isTextual() && !effective.asText().isBlank()) effective=store.read(effective.asText());
            return Map.of("records",workflow.seriesSkus(seriesId),"config",effective);
        });
    }

    Map<String,Object> submit(long context, ObjectNode input) {
        var line = resolve(context);
        access.requirePermission("product:write");
        if (!crm.ready()) throw invalid("CRM 商品同步尚未启用");
        String action = input.path("action").asText("");
        String request = input.path("requestId").asText("");
        if (!request.matches("[A-Za-z0-9_-]{8,80}") || !Set.of("UPDATE","PUBLISH","UNPUBLISH").contains(action)) {
            throw invalid("CRM 同步操作无效");
        }
        boolean create = input.path("createProduct").asBoolean(false);
        if (!"UPDATE".equals(action) || create) {
            access.requirePermission("documents:publish");
            if (line.id()!=context || !line.launched() || (!"UNPUBLISH".equals(action) && !line.onSale())) {
                throw invalid("请先确认当前正式资料包的上市");
            }
        }
        ObjectNode payload = json.createObjectNode().put("createProduct",create);
        copyStrings(input,payload,List.of("existingCrmProductId","seriesCode","mainImage","images"),4000);
        String existingProductId = payload.path("existingCrmProductId").asText("");
        if (input.path("bindProductOnly").asBoolean()) {
            if (!"UPDATE".equals(action) || create || existingProductId.isBlank()
                    || !input.path("skus").isEmpty() || !input.path("mappingIds").isEmpty()) {
                throw invalid("请单独选择要绑定的已有 CRM 商品");
            }
            var binding = json.createObjectNode().put("existingCrmProductId",existingProductId).put("bindProductOnly",true);
            return Map.of("jobId",store.enqueue(line.id(),request,action,binding,access.actorId()));
        }
        if (create && !existingProductId.isBlank()) throw invalid("请选择新建或绑定已有商品");
        if (create) copyNewProductSettings(input,payload);
        if (input.has("catalog")) {
            var catalog = json.createObjectNode();
            for (String field : List.of("templateId","templateRevision","source","supplierIds","tagIds","sales","newProduct")) {
                if (input.path("catalog").has(field)) catalog.set(field,input.path("catalog").get(field));
            }
            if (!catalog.isEmpty()) payload.set("catalog",catalog);
        }
        if (create && payload.path("catalog").path("templateId").asText("").isBlank()) throw invalid("请选择 CRM 规格模板");
        if (create) validateOrderModes(payload,action);
        if ("UNPUBLISH".equals(action)) {
            return Map.of("jobId",store.enqueue(line.id(),request,action,payload,access.actorId()));
        }

        var visible = data.skus(line,context == line.id() ? null : context,null,visibility());
        var rows = json.createArrayNode();
        var chosen = new HashSet<Long>();
        for (JsonNode selection : input.path("skus")) {
            long id = selection.path("skuId").asLong();
            if (!chosen.add(id)) throw invalid("所选 SKU 重复");
            var sku = visible.stream().filter(s -> s.id()==id).findFirst()
                    .orElseThrow(() -> invalid("请选择当前产品的正式成品 SKU"));
            var row = rows.addObject().put("skuId",id).put("itemCode",sku.itemCode());
            copyStrings(selection,row,List.of("crmSkuId","crmBrandId","version","comboName"),128);
            String status = selection.path("status").asText("");
            if (!status.isBlank() && !Set.of("ACTIVE","INACTIVE").contains(status)) throw invalid("SKU 启用状态无效");
            if (!status.isBlank()) row.put("status",status);
            if (selection.has("specValues")) {
                if (!selection.path("specValues").isObject()) throw invalid("请选择有效的 CRM 规格值");
                row.set("specValues",selection.get("specValues"));
            }
            if (selection.path("moldSetIds").isArray()) {
                var local = data.ordinaryMolds(line.id(),sku).stream().map(CrmCatalogData.Mold::id).toList();
                var moldIds = new java.util.LinkedHashSet<Long>();
                for (JsonNode set : selection.path("moldSetIds")) {
                    long mold = set.asLong();
                    if (!local.contains(mold)) throw invalid("所选实物套与 SKU 的适配关系不一致");
                    access.requireMold(mold);
                    moldIds.add(mold);
                }
                row.set("moldSetIds",json.valueToTree(moldIds));
            }
        }
        payload.set("skus",rows);
        var mappings = data.mappings(line.id());
        var mappingIds = new ArrayList<Long>();
        for (JsonNode member : input.path("mappingIds")) {
            long id = member.asLong();
            if (mappingIds.contains(id)) throw invalid("所选共用成品映射重复");
            var mapping = mappings.stream().filter(m -> m.id()==id).findFirst()
                    .orElseThrow(() -> invalid("请选择当前产品有效的共用成品映射"));
            if (mapping.moldSetIds().isEmpty()) throw invalid("共用成品映射缺少有效的实物套");
            mapping.skuIds().forEach(access::requireProduct);
            mapping.moldSetIds().forEach(access::requireMold);
            mappingIds.add(id);
        }
        payload.set("mappingIds",json.valueToTree(mappingIds));
        if (rows.isEmpty() && mappingIds.isEmpty() && (create || !"PUBLISH".equals(action))) {
            throw invalid("请选择要同步的正式普通 SKU 或共用成品映射");
        }
        return Map.of("jobId",store.enqueue(line.id(),request,action,payload,access.actorId()));
    }

    Map<String,Object> retry(long context, long jobId) {
        var line = resolve(context);
        access.requirePermission("product:write");
        if (!crm.ready()) throw invalid("CRM 商品同步尚未启用");
        var payload = store.retryPayload(line.id(),jobId);
        if (CrmSkuPairing.ACTION.equals(payload.path("taskAction").asText())) {
            pairingProduct(context);
            var pairingIds = checkedPairingIds(CrmSkuPairing.skuIds(payload));
            if (!pairingScopeContains(pairingIds)) throw new BusinessException(40103, "部分 SKU 不在可维护范围内");
        }
        if (payload.path("createProduct").asBoolean() ||
                Set.of("PUBLISH","UNPUBLISH").contains(payload.path("taskAction").asText())) {
            access.requirePermission("documents:publish");
            if (line.id()!=context) throw invalid("请在新品研发的正式上市入口重试");
        }
        for (JsonNode row : payload.path("skus")) access.requireProduct(row.path("skuId").asLong());
        for (JsonNode id : payload.path("mappingIds")) {
            var mapping = data.mappings(line.id()).stream().filter(m -> m.id()==id.asLong()).findFirst()
                    .orElseThrow(() -> invalid("共用成品映射已变更，请重新提交"));
            mapping.skuIds().forEach(access::requireProduct);
        }
        store.retry(line.id(),jobId,access.actorId());
        return Map.of("jobId",jobId);
    }

    Map<String,Object> confirmSkuAbsent(long context, long skuId, boolean previousWriteEnded) {
        var line = resolve(context);
        access.requirePermission("product:write");
        access.requireProduct(skuId);
        if (!previousWriteEnded) throw invalid("请先确认上次 CRM 写入已经结束");
        var sku = data.skus(line, null, null, visibility()).stream().filter(row -> row.id() == skuId)
                .findFirst().orElseThrow(() -> invalid("请选择可见的普通成品 SKU"));
        return withCrmErrors(() -> {
            workflow.confirmAbsent(sku, line.id());
            return Map.of("confirmed", true, "itemCode", sku.itemCode());
        });
    }

    private CrmCatalogData.Product resolve(long context) {
        access.requireDomesticView();
        if (!access.hasPermission("project:view")) access.requirePermission("collaboration:view");
        access.requireProduct(context);
        long product = data.productId(context);
        access.requireProduct(product);
        return data.product(product);
    }

    private String visibility() {
        return " and " + access.visibleSqlClause("product","s.product_id");
    }

    private void copyNewProductSettings(JsonNode input, ObjectNode payload) {
        copyStrings(input,payload,List.of("name","seriesNameEn","seriesNameEs"),128);
        if (payload.has("name") && payload.path("name").asText().isBlank()) throw invalid("请填写商品中文名称");
        copyStrings(input,payload,DESCRIPTION_FIELDS,MAX_DESCRIPTION_BYTES);
        for (String field : DESCRIPTION_FIELDS) {
            if (payload.path(field).asText("").getBytes(StandardCharsets.UTF_8).length > MAX_DESCRIPTION_BYTES) {
                throw invalid("CRM 商品描述超出字段长度 " + field);
            }
        }
        if (input.has("hasVersion")) {
            if (!input.get("hasVersion").isBoolean()) throw invalid("是否有版本必须为布尔值");
            payload.set("hasVersion",input.get("hasVersion"));
        }
    }

    private void validateOrderModes(ObjectNode payload, String action) {
        var modes = payload.path("catalog").path("sales").path("orderModes");
        if (modes.isMissingNode()) return;
        if (!modes.isArray()) throw invalid("CRM 下单方式必须为列表");
        if (modes.isEmpty() && "PUBLISH".equals(action)) throw invalid(ORDER_MODE_REQUIRED);
        boolean printing = payload.path("hasVersion").asBoolean();
        for (JsonNode mode : modes) {
            String value = mode.asText();
            if (!orderModeAvailable(value,true)) throw invalid("CRM 下单方式无效");
            if (!orderModeAvailable(value,printing)) throw invalid("请先启用商品打印款再选择打印类下单方式");
        }
    }

    private void copyStrings(JsonNode from, ObjectNode to, List<String> names, int limit) {
        for (String name : names) {
            if (!from.has(name)) continue;
            JsonNode value = from.get(name);
            if (!value.isTextual() || value.asText().length()>limit) throw invalid("CRM 字段格式无效 "+name);
            to.put(name,value.asText().strip());
        }
    }

    private <T> T remote(java.util.function.Supplier<T> operation) {
        if (!crm.ready()) throw invalid("CRM 商品同步尚未启用");
        return withCrmErrors(operation);
    }

    private <T> T withCrmErrors(java.util.function.Supplier<T> operation) {
        try { return operation.get(); }
        catch (CrmCatalogClient.Failure failure) { throw invalid(failure.getMessage()); }
    }
}
