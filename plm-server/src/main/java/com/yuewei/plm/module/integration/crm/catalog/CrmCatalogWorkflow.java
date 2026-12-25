package com.yuewei.plm.module.integration.crm.catalog;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yuewei.plm.common.util.ProductBusinessCodeGenerator;
import com.yuewei.plm.common.util.ManufacturingHole;
import com.yuewei.plm.module.moldapplication.DingTalkExternalSyncCoordinator;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import static com.yuewei.plm.module.integration.crm.catalog.CrmCatalogData.invalid;
import static com.yuewei.plm.module.integration.crm.catalog.CrmCatalogReceipt.required;

@Component
@RequiredArgsConstructor
class CrmCatalogWorkflow {
    static final String ORDER_MODE_REQUIRED = "上架前请启用至少一种可用下单方式";
    private final CrmCatalogClient crm;
    private final CrmCatalogStore store;
    private final CrmCatalogData data;
    private final ObjectMapper json;
    private final CrmSkuWriteCoordinator writes;
    private final DingTalkExternalSyncCoordinator externalSync;

    private record Ordinary(CrmCatalogData.Sku sku, JsonNode options, List<Long> molds) {}
    private record OrdinaryBatch(List<ObjectNode> rows, List<String> newCodes) {}
    private record StyleGroup(String segment, List<CrmCatalogData.Mapping> mappings) {}
    private record StyleScope(String segment, String structure) {}

    void run(CrmCatalogStore.Job job) {
        if (CrmSkuPairing.ACTION.equals(job.action())) {
            pairSkus(job);
            return;
        }
        if ("shop".equals(job.step())) {
            if ("PUBLISH".equals(job.action())) {
                var series = linkedSeries(crm.result(job.productId()));
                var config = seriesCatalog(series);
                requireOrderMode(config.at("/sales/orderModes"), printingEnabled(series,config));
            }
            finish(job, crm.retry(job.productId()));
            return;
        }
        var line = data.product(job.productId());
        if ("MOLD_STATUS".equals(job.action())) {
            syncArrivals(job, line);
            return;
        }
        if ("APPROVAL_MOLD_STATUS".equals(job.action())) {
            syncApprovalMoldStatus(job,line);
            return;
        }
        if ("PUBLISH".equals(job.action()) && (!line.launched() || !line.onSale())) {
            throw invalid("请先完成当前正式资料包的上市确认");
        }
        store.progress(job, "product");
        var remote = loadProduct(job);
        if (job.payload().path("bindProductOnly").asBoolean()) {
            rememberProduct(job, remote);
            store.complete(job, json.createObjectNode(), true);
            return;
        }
        if (!remote.isNull()) record(job, remote);
        if ("UNPUBLISH".equals(job.action())) {
            if (remote.isNull()) throw invalid("请先关联 CRM 商品");
            finish(job, crm.sync(command(job.productId(), "UNPUBLISH")));
            return;
        }

        Long phone = "MODEL".equals(job.action()) ? job.payload().path("phoneId").asLong() : null;
        var sourceSkus = data.skus(line, null, phone, "");
        var skus = chooseSkus(job, line, sourceSkus);
        var groups = styleGroups(job, line);
        var catalog = job.payload().path("catalog");
        var series = linkedSeries(remote);
        var currentCatalog = seriesCatalog(series);
        var template = remote.isNull() ? selectedTemplate(catalog) : json.missingNode();
        if ("PUBLISH".equals(job.action())) {
            var modes = catalog.at("/sales/orderModes");
            if (modes.isMissingNode()) {
                if (!remote.isNull()) modes = currentCatalog.at("/sales/orderModes");
                else if (!catalog.hasNonNull("templateRevision") || catalog.path("templateRevision").equals(template.path("revision"))) {
                    modes = template.at("/sales/orderModes");
                }
            }
            requireOrderMode(modes,job.payload().path("hasVersion").asBoolean(printingEnabled(series,currentCatalog)));
        }
        var body = command(line.id(), "UPDATE");
        if (job.payload().path("createProduct").asBoolean() || catalog.isObject()) {
            addProduct(body, job, line, skus);
        }

        JsonNode phoneModels = skus.stream().anyMatch(sku -> sku.sku().phoneId() != null) || !groups.isEmpty()
                ? crm.models() : json.createArrayNode();
        var models = CrmOrdinarySkuIdentity.modelsByCode(phoneModels);
        var phoneSkus = skus.stream().map(Ordinary::sku).filter(s -> s.phoneId() != null).toList();
        var ordinaryCodes = phoneSkus.stream().map(CrmCatalogData.Sku::itemCode).toList();
        if (new LinkedHashSet<>(ordinaryCodes).size() != ordinaryCodes.size()) {
            throw invalid("PLM 同一批次含重复普通成品码，请核对 SKU 后重新提交");
        }
        if (remote.isNull() && !phoneSkus.isEmpty()) {
            if (!job.payload().path("createProduct").asBoolean()) throw invalid("请先显式绑定已有 CRM 商品");
            record(job, crm.sync(body.deepCopy()));
            remote = requireProduct(job);
            series = linkedSeries(remote);
            currentCatalog = seriesCatalog(series);
            if ("PUBLISH".equals(job.action())) {
                requireOrderMode(currentCatalog.at("/sales/orderModes"),printingEnabled(series,currentCatalog));
            }
        }
        boolean moldRequired = requiresMold(job, currentCatalog, template);
        if (remote.isNull() && !job.payload().path("createProduct").asBoolean()) {
            throw invalid("请先显式绑定已有 CRM 商品");
        }
        var sharedLeases = phoneSkus.isEmpty() ? null : writes.claim(
                CrmOrdinarySkuIdentity.organizationKey(crm, series), ordinaryCodes, false);
        var externalLeases = new LinkedHashMap<String, String>();
        var completedExternally = new LinkedHashSet<String>();
        try {
            for (var sku : phoneSkus) {
                var parts = new ProductBusinessCodeGenerator().parseProductStateCode(sku.itemCode());
                String identityKey = "finished|" + parts.productSpecificCode() + "|"
                        + parts.phoneModelCode() + "|" + parts.colorCode();
                var identity = json.createObjectNode().put("kind", "finished").put("itemCode", sku.itemCode())
                        .put("productSpecificCode", parts.productSpecificCode())
                        .put("phoneModelCode", parts.phoneModelCode()).put("colorCode", parts.colorCode());
                var claim = externalSync.claim(new DingTalkExternalSyncCoordinator.ClaimRequest(
                        "crm", crm.target(), "sku", sku.itemCode(), "plm-crm-sku-" + sku.itemCode() + "-" + sku.id(),
                        null, identityKey, "plm", identity, json.createObjectNode().put("itemCode", sku.itemCode())));
                if (Boolean.TRUE.equals(claim.get("claimed"))) {
                    String token = Objects.toString(claim.get("leaseToken"), "");
                    if (token.isBlank()) throw new CrmCatalogClient.Failure("CRM 成品同步认领缺少有效租约：" + sku.itemCode(), true, false);
                    externalLeases.put(sku.itemCode(), token);
                } else if ("completed".equals(claim.get("status"))) {
                    completedExternally.add(sku.itemCode());
                } else if ("review".equals(claim.get("status"))) {
                    throw invalid(Objects.toString(claim.get("reason"), "CRM 成品身份需核对：" + sku.itemCode()));
                } else if ("in_progress".equals(claim.get("status"))) {
                    throw new CrmSkuWriteCoordinator.Busy("CRM 成品正在通过另一流程同步：" + sku.itemCode());
                } else {
                    throw new CrmCatalogClient.Failure("CRM 成品同步认领暂不可用：" + sku.itemCode(), true, false);
                }
            }
            var normal = syncOrdinary(job, line, skus, remote, series, phoneModels, models, moldRequired, sharedLeases);
            var writeRows = normal.rows().stream()
                    .filter(row -> !completedExternally.contains(row.path("itemCode").asText())).toList();
            var completedButMissing = completedExternally.stream().filter(normal.newCodes()::contains).toList();
            if (!completedButMissing.isEmpty()) throw new CrmCatalogClient.Failure(
                    "CRM 同步台账已完成但 CRM SKU 未能唯一核验：" + String.join(",", completedButMissing), true, false);
            if (!writeRows.isEmpty()) body.set("skus", json.valueToTree(writeRows));
            else body.remove("skus");
            if (groups.isEmpty()) body.put("action", "MODEL".equals(job.action()) ? "UPDATE" : job.action());
            var selectedForWrite = skus.stream()
                    .filter(item -> !completedExternally.contains(item.sku().itemCode())).toList();
            var newCodesForWrite = normal.newCodes().stream().filter(code -> !completedExternally.contains(code)).toList();
            var prepared = writeOrdinary(body, selectedForWrite, newCodesForWrite, sharedLeases, externalLeases);
            externalLeases.clear();
            if (groups.isEmpty()) {
                finish(job, prepared);
            } else {
                record(job, prepared);
                for (StyleGroup group : groups) syncStyle(job, line, group, sourceSkus, models);
                ObjectNode publish = command(line.id(), "PUBLISH".equals(job.action()) ? "PUBLISH" : "UPDATE");
                finish(job, crm.sync(publish));
            }
        } catch (RuntimeException failure) {
            completeCrmClaims(skus, externalLeases, "failed", Map.of(), "CRM 成品同步失败，请核对后重试");
            externalLeases.clear();
            throw failure;
        } finally {
            if (sharedLeases != null) writes.release(sharedLeases.token());
        }
    }

    private void pairSkus(CrmCatalogStore.Job job) {
        var request = job.payload();
        store.progress(job, "pairing");
        var result = crm.pairingResult(job.productId(), required(request, "batchId"));
        var saved = store.product(job.productId());
        if (saved != null && !saved.crmProductId().equals(request.path("crmProductId").asText())) {
            throw invalid("此 PLM 产品已绑定另一 CRM 商品，请核对");
        }
        boolean alreadyConfirmed = "CONFIRMED".equals(result.path("state").asText());
        if (!alreadyConfirmed) {
            var current = data.pairingSkus(data.product(job.productId()));
            for (JsonNode selection : request.path("selections")) {
                var source = selection.path("source");
                var sku = current.get(source.path("externalSkuId").asLong());
                if (sku == null || !samePhysicalSnapshot(CrmSkuPairing.Source.of(sku), source)) {
                    throw invalid("PLM 成品资料已变化，请重新预览：" + source.path("itemCode").asText());
                }
            }
        }
        var existingResult = result;
        store.withPairingSkuLock(() -> lockPairingSnapshot(job, request), () -> {
            boolean snapshotMatches = pairingSnapshotMatchesLocked(job, request);
            var confirmedResult = existingResult;
            if ("NOT_FOUND".equals(confirmedResult.path("state").asText())) {
                if (!snapshotMatches) throw invalid("PLM 成品资料已变化，请重新预览并确认当前资料");
                confirmedResult = crm.confirmPairing(request);
            }
            var receipts = CrmSkuPairing.verifiedReceipts(request, confirmedResult);
            if (!snapshotMatches) {
                ((ObjectNode) confirmedResult).put("reconciliationStatus", "REVIEW_REQUIRED")
                        .put("reconciliationReason", "PLM SKU 在 CRM 确认配对后已变化，回执已保存为待核对，请重新预览并确认当前资料。");
            }
            store.completePairing(job, confirmedResult, receipts, snapshotMatches);
        });
    }

    private void lockPairingSnapshot(CrmCatalogStore.Job job, JsonNode request) {
        var skuIds = CrmSkuPairing.skuIds(request);
        data.lockPairingSkus(data.product(job.productId()), skuIds);
    }

    private boolean pairingSnapshotMatchesLocked(CrmCatalogStore.Job job, JsonNode request) {
        var locked = data.lockPairingSkus(data.product(job.productId()), CrmSkuPairing.skuIds(request));
        for (JsonNode selection : request.path("selections")) {
            var source = selection.path("source");
            long skuId = source.path("externalSkuId").asLong();
            var sku = locked.get(skuId);
            if (sku == null || !samePhysicalSnapshot(CrmSkuPairing.Source.of(sku), source)) {
                return false;
            }
        }
        return true;
    }

    private boolean samePhysicalSnapshot(CrmSkuPairing.Source current, JsonNode requested) {
        return Objects.equals(current.externalSkuId(), requested.path("externalSkuId").asText())
                && Objects.equals(current.itemCode(), requested.path("itemCode").asText())
                && Objects.equals(current.phoneCode(), requested.path("phoneCode").asText())
                && Objects.equals(current.colorCode(), requested.path("colorCode").asText());
    }

    private JsonNode writeOrdinary(ObjectNode body, List<Ordinary> selected, List<String> newCodes,
                                  CrmSkuWriteCoordinator.Lease lease, Map<String, String> externalLeases) {
        try {
            if (!newCodes.isEmpty()) writes.begin(lease, newCodes);
            JsonNode result = crm.sync(body);
            assertOrdinaryReceipts(selected, result);
            newCodes.forEach(code -> writes.verified(lease, code));
            var crmIds = new HashMap<String, String>();
            CrmCatalogReceipt.sync(result).forEach(receipt -> crmIds.put(receipt.itemCode(), receipt.crmSkuId()));
            completeCrmClaims(selected, externalLeases, "completed", crmIds, "");
            return result;
        } catch (CrmCatalogClient.Failure failure) {
            if (failure.rejected() && lease != null) newCodes.forEach(code -> writes.verified(lease, code));
            throw failure;
        } catch (RuntimeException failure) {
            throw failure;
        }
    }

    private void completeCrmClaims(List<Ordinary> selected, Map<String, String> leases, String state,
                                   Map<String, String> crmIds, String failureReason) {
        Map<String, CrmCatalogData.Sku> byCode = new HashMap<>();
        selected.forEach(item -> byCode.put(item.sku().itemCode(), item.sku()));
        for (var entry : leases.entrySet()) {
            String code = entry.getKey();
            var sku = byCode.get(code);
            externalSync.complete(new DingTalkExternalSyncCoordinator.CompleteRequest(
                    "crm", crm.target(), "sku", code, "plm-crm-sku-" + code + "-" + sku.id(), entry.getValue(),
                    state, crmIds.get(code), json.valueToTree(Map.of("itemCode", code)), failureReason));
        }
    }

    private JsonNode loadProduct(CrmCatalogStore.Job job) {
        String chosen = job.payload().path("existingCrmProductId").asText("");
        JsonNode product = crm.result(job.productId());
        var saved = store.product(job.productId());
        if (!chosen.isBlank()) {
            if (product.isNull()) {
                if (saved != null && !chosen.equals(saved.crmProductId())) {
                    throw invalid("此 PLM 产品已绑定另一 CRM 商品，请核对");
                }
                var binding = command(job.productId(), null).put("crmProductId", chosen);
                crm.bindProduct(binding);
                product = requireProduct(job);
            }
            if (!chosen.equals(product.path("productId").asText())) {
                throw invalid("此 PLM 产品已绑定另一 CRM 商品，请核对");
            }
        }
        if (saved != null && (product.isNull() || !saved.crmProductId().equals(product.path("productId").asText()))) {
            throw invalid("CRM 商品的既有绑定已变化，请核对");
        }
        return product;
    }

    private JsonNode requireProduct(CrmCatalogStore.Job job) {
        JsonNode product = crm.result(job.productId());
        if (product.isNull()) throw invalid("CRM 商品尚未建档，请先新建或绑定");
        return product;
    }

    private List<Ordinary> chooseSkus(CrmCatalogStore.Job job, CrmCatalogData.Product line,
                                      List<CrmCatalogData.Sku> sourceSkus) {
        var selected = new ArrayList<Ordinary>();
        if ("MODEL".equals(job.action())) {
            long phone = job.payload().path("phoneId").asLong();
            sourceSkus.stream().filter(sku -> Objects.equals(sku.phoneId(), phone))
                    .forEach(sku -> selected.add(ordinary(line, sku, json.createObjectNode())));
            if (selected.isEmpty()) throw invalid("待投产确认首条完整普通成品 SKU");
        } else {
            for (JsonNode row : job.payload().path("skus")) {
                long id = row.path("skuId").asLong();
                var sku = sourceSkus.stream().filter(s -> s.id()==id).findFirst()
                        .orElseThrow(() -> invalid("正式 SKU 资料已变化，请重新选择"));
                if (!sku.itemCode().equals(row.path("itemCode").asText())) {
                    throw invalid("正式成品码已变化，请重新核对同步资料");
                }
                selected.add(ordinary(line, sku, row));
            }
        }
        return selected;
    }

    private Ordinary ordinary(CrmCatalogData.Product line, CrmCatalogData.Sku sku, JsonNode input) {
        var available = data.ordinaryMolds(line.id(), sku);
        var availableIds = available.stream().map(CrmCatalogData.Mold::id).toList();
        var chosen = new ArrayList<Long>();
        input.path("moldSetIds").forEach(node -> chosen.add(node.asLong()));
        if (!chosen.isEmpty() && !availableIds.containsAll(chosen)) {
            throw invalid(sku.itemCode()+" 的实物套关联已变化，请重新核对");
        }
        if (!input.has("moldSetIds")) store.linkedMolds(Long.toString(sku.id())).stream().filter(availableIds::contains).forEach(chosen::add);
        if (chosen.isEmpty() && available.size()==1) chosen.add(available.get(0).id());
        return new Ordinary(sku, input, List.copyOf(chosen));
    }

    private List<StyleGroup> styleGroups(CrmCatalogStore.Job job, CrmCatalogData.Product product) {
        if (job.payload().path("mappingIds").isEmpty()) return List.of();
        var candidates = data.mappings(product.id());
        var groups = new LinkedHashMap<StyleScope,List<CrmCatalogData.Mapping>>();
        for (JsonNode id : job.payload().path("mappingIds")) {
            var mapping = candidates.stream().filter(m -> m.id()==id.asLong()).findFirst()
                    .orElseThrow(() -> invalid("共用成品映射已变化，请重新核对"));
            var marker = ManufacturingHole.moldMarker(mapping.holeType());
            if (marker.isBlank() || mapping.moldSetIds().isEmpty()) {
                throw invalid("共用款缺少有效的实物套依据："+mapping.code());
            }
            groups.computeIfAbsent(new StyleScope(marker+mapping.referencePhoneCode(),mapping.structure()),
                    key -> new ArrayList<>()).add(mapping);
        }
        return groups.entrySet().stream().map(entry -> {
            var mappings = List.copyOf(entry.getValue());
            stylePhones(mappings);
            return new StyleGroup(entry.getKey().segment(),mappings);
        }).toList();
    }

    private void addProduct(ObjectNode body, CrmCatalogStore.Job job, CrmCatalogData.Product line, List<Ordinary> skus) {
        boolean create = job.payload().path("createProduct").asBoolean();
        if (create) {
            body.put("name", job.payload().path("name").asText(line.name()));
            for (String field : List.of("seriesNameEn","seriesNameEs","descriptionZh","descriptionEn","descriptionEs","hasVersion")) {
                if (job.payload().has(field)) body.set(field,job.payload().get(field));
            }
            var segments = skus.stream().map(o -> o.sku().seriesCode()).filter(Objects::nonNull).distinct().toList();
            String specified = job.payload().path("seriesCode").asText("");
            if (!specified.isBlank()) body.put("seriesCode", specified);
            else if (segments.size()==1) body.put("seriesCode", segments.get(0));
        }
        for (String field : List.of("mainImage", "images")) {
            if (job.payload().has(field)) body.set(field, job.payload().get(field));
        }
        if (job.payload().path("catalog").isObject()) body.set("catalog", job.payload().get("catalog"));
    }

    private JsonNode linkedSeries(JsonNode remote) {
        return remote.isNull() ? json.missingNode() : crm.series(required(remote,"productSeriesId"));
    }

    private JsonNode seriesCatalog(JsonNode series) {
        var config = series.path("catalogConfig");
        return config.isTextual() && !config.asText().isBlank() ? store.read(config.asText()) : config;
    }

    private JsonNode selectedTemplate(JsonNode catalog) {
        if (!catalog.hasNonNull("templateId")) return json.missingNode();
        for (JsonNode template : crm.catalog()) {
            if (catalog.path("templateId").asText().equals(template.path("id").asText())) return template;
        }
        return json.missingNode();
    }

    private boolean printingEnabled(JsonNode series, JsonNode catalog) {
        return series.path("hasVersion").asBoolean(catalog.at("/sales/printing").asBoolean());
    }

    static boolean orderModeAvailable(String mode, boolean printing) {
        return switch (mode) {
            case "NO_PRINT", "TWO_IN_ONE", "THREE_IN_ONE" -> true;
            case "PC_PRINT", "PC_PRINT_X2" -> printing;
            default -> false;
        };
    }

    private void requireOrderMode(JsonNode modes, boolean printing) {
        if (!modes.isArray()) return;
        for (JsonNode mode : modes) {
            if (orderModeAvailable(mode.asText(),printing)) return;
        }
        throw invalid(ORDER_MODE_REQUIRED);
    }

    private boolean requiresMold(CrmCatalogStore.Job job, JsonNode currentCatalog, JsonNode template) {
        var line = store.product(job.productId());
        JsonNode chosen = job.payload().path("catalog");
        if (chosen.path("sales").has("mold")) return chosen.path("sales").path("mold").asBoolean();
        if (currentCatalog.path("sales").has("mold")) return currentCatalog.path("sales").path("mold").asBoolean();
        if (line!=null && line.catalog().path("sales").has("mold")) return line.catalog().path("sales").path("mold").asBoolean();
        var effectiveTemplate = template.isMissingNode() ? selectedTemplate(chosen) : template;
        return effectiveTemplate.at("/sales/mold").asBoolean();
    }

    private OrdinaryBatch syncOrdinary(CrmCatalogStore.Job job, CrmCatalogData.Product product, List<Ordinary> selected,
                                       JsonNode remote, JsonNode series, JsonNode phoneModels, Map<String,JsonNode> models, boolean moldRequired,
                                       CrmSkuWriteCoordinator.Lease lease) {
        store.progress(job, "ordinary_skus");
        var rows = new ArrayList<ObjectNode>();
        var newCodes = new ArrayList<String>();
        Map<String, CrmCatalogClient.ColorTranslations> colors = null;
        var bound = new HashMap<String,CrmCatalogReceipt>();
        if (!remote.isNull()) CrmCatalogReceipt.sync(remote).forEach(r -> bound.put(r.externalSkuId(),r));
        var existing = new ArrayList<JsonNode>();
        var bindings = new ArrayList<Map<String,String>>();
        String seriesId = remote.path("productSeriesId").asText("");
        if (!seriesId.isBlank() && selected.stream().anyMatch(o -> !bound.containsKey(Long.toString(o.sku().id())))) {
            existing.addAll(seriesSkus(seriesId));
        }
        for (Ordinary item : selected) {
            store.progress(job, "ordinary_skus");
            var sku = item.sku();
            String external = Long.toString(sku.id());
            store.ordinary(product.id(),sku.id());
            var old = bound.get(external);
            String chosen = item.options().path("crmSkuId").asText("");
            if (old==null && chosen.isBlank()) chosen = Objects.toString(store.legacySkuId(external),"");
            if (old != null && !chosen.isBlank() && !chosen.equals(old.crmSkuId())) throw invalid("此 SKU 已绑定其他 CRM 记录");
            if (old != null && !old.itemCode().isBlank() && !old.itemCode().equals(sku.itemCode())) {
                throw invalid("CRM 与 PLM 的 SKU 编码不一致，请核对 "+sku.itemCode());
            }
            JsonNode model = null;
            if (old == null && !chosen.isBlank()) {
                String targetId = chosen;
                var target = existing.stream().filter(record -> targetId.equals(record.path("id").asText()))
                        .findFirst().orElseThrow(() -> invalid("选择的 CRM SKU 已不在绑定的商品下"));
                if (!sku.itemCode().equals(target.path("itemCode").asText())) throw invalid("CRM SKU 与 PLM 成品编码不一致");
                bindings.add(Map.of("externalSkuId",external,"crmSkuId",chosen));
                old = new CrmCatalogReceipt(external,chosen,sku.itemCode(),target.path("phoneModelId").asText(""),null,false);
            }
            if (old != null && sku.phoneId() != null) {
                String modelId = old.modelId();
                if (modelId == null || modelId.isBlank()) modelId = required(crm.sku(old.crmSkuId()), "phoneModelId");
                model = CrmOrdinarySkuIdentity.boundModel(phoneModels, sku.phoneCode(), modelId);
            } else if (old == null) {
                if (sku.phoneId() != null) {
                    model = CrmOrdinarySkuIdentity.model(models, sku.phoneCode());
                    var match = CrmOrdinarySkuIdentity.uniqueMatch(existing, sku, series, model);
                    if (match != null) {
                        String targetId = required(match, "id");
                        bindings.add(Map.of("externalSkuId", external, "crmSkuId", targetId));
                        old = new CrmCatalogReceipt(external, targetId, sku.itemCode(), required(match, "phoneModelId"), null, false);
                    }
                } else if (!CrmOrdinarySkuIdentity.sameCode(existing, sku.itemCode()).isEmpty()) {
                    throw invalid("CRM 已有 "+sku.itemCode()+"，请在同步页面显式绑定该 SKU");
                }
            }
            if (sku.phoneId() != null && lease.needsReadBack().contains(sku.itemCode())) {
                if (old == null || CrmOrdinarySkuIdentity.uniqueMatch(List.of(crm.sku(old.crmSkuId())), sku, series, model) == null) {
                    throw CrmSkuWriteCoordinator.unresolved(sku.itemCode());
                }
                writes.verified(lease, sku.itemCode());
            }
            if (sku.phoneId()!=null && model==null) {
                if (seriesId.isBlank()) throw invalid("请先创建或绑定 CRM 商品后补建手机型号");
                var receipt = legacySku(seriesId, item, lease);
                bindings.add(Map.of("externalSkuId",external,"crmSkuId",receipt.crmSkuId()));
                model = CrmOrdinarySkuIdentity.modelsByCode(crm.models()).get(sku.phoneCode());
                if (model==null || !"ACTIVE".equals(model.path("status").asText())
                        || !receipt.modelId().equals(model.path("id").asText())) {
                    throw invalid("CRM 新建型号的编码或状态需核对："+sku.phoneCode());
                }
                models.put(sku.phoneCode(),model);
                old = receipt;
            }
            ObjectNode row = json.createObjectNode().put("externalSkuId",external).put("itemCode",sku.itemCode());
            if (old == null) row.put("basePrice", 0);
            if (job.payload().path("createProduct").asBoolean() || job.payload().path("skus").isArray()) {
                if (!item.options().path("status").asText().isBlank()) row.put("status",item.options().path("status").asText());
            }
            if (model!=null) row.put("phoneModelId",required(model,"id")).put("phoneBrandId",required(model,"phoneBrandId"));
            if (!sku.colorCode().isBlank()) row.put("colorCode",sku.colorCode()).put("colorNameZh",sku.colorName());
            if (old == null && sku.phoneId() != null) {
                if (colors == null) colors = crm.colorTranslationsByCode();
                var names = colors.get(sku.colorCode());
                if (names == null) throw invalid("CRM 未找到颜色编码 " + sku.colorCode() + "，请维护颜色资料后重试");
                if (names.english().isBlank() || names.spanish().isBlank()) {
                    throw invalid("请补齐 CRM 颜色编码 " + sku.colorCode() + " 的英文和西语名称后重试");
                }
                row.put("colorNameEn", names.english()).put("colorNameEs", names.spanish());
                newCodes.add(sku.itemCode());
            }
            for (String field : List.of("specValues", "comboName", "version")) {
                if (item.options().has(field)) row.set(field,item.options().get(field));
            }
            if (moldRequired || !item.molds().isEmpty()) {
                if (data.arrived(item.molds())) row.put("moldStatus","1");
                else if (old==null) row.put("moldStatus","2");
            }
            store.molds(external,item.molds());
            rows.add(row);
        }
        if (!bindings.isEmpty()) {
            ObjectNode request = command(product.id(),null);
            request.set("mappings",json.valueToTree(bindings));
            crm.bindSkus(request);
        }
        return new OrdinaryBatch(rows, newCodes);
    }

    private CrmCatalogReceipt legacySku(String seriesId, Ordinary item, CrmSkuWriteCoordinator.Lease lease) {
        var sku = item.sku();
        var series = crm.series(seriesId);
        if (!Objects.equals(sku.seriesCode(),series.path("seriesCode").asText())) {
            throw invalid("CRM 系列前缀与普通成品码不一致："+sku.itemCode());
        }
        String brandId = item.options().path("crmBrandId").asText("");
        var brands = new ArrayList<JsonNode>();
        for (JsonNode brand : crm.brands()) {
            if (!brandId.isBlank() ? brandId.equals(brand.path("id").asText()) :
                    sku.brandName().equalsIgnoreCase(brand.path("brandName").asText())) brands.add(brand);
        }
        if (brands.size()!=1) throw invalid("请为 "+sku.phoneName()+" 选择 CRM 品牌后同步");
        var request = Map.of("itemCode",sku.itemCode(),
                "productName",required(series,"seriesNameZh"),"brandName",required(brands.get(0),"brandName"),
                "modelName",sku.phoneName(),"colorName",sku.colorName());
        writes.begin(lease, List.of(sku.itemCode()));
        JsonNode result;
        try {
            result = crm.legacySku(request);
        } catch (CrmCatalogClient.Failure failure) {
            if (failure.rejected()) writes.verified(lease, sku.itemCode());
            throw failure;
        }
        if (!Set.of("CREATED", "UNCHANGED").contains(required(result, "action"))) {
            throw new CrmCatalogClient.Failure("CRM 旧接口建档结果待核对：" + sku.itemCode(), true, false);
        }
        var response = CrmCatalogReceipt.legacy(Long.toString(sku.id()),result);
        if (!sku.itemCode().equals(response.itemCode())) throw invalid("CRM 旧接口返回了不同的成品码");
        var storedSku = crm.sku(response.crmSkuId());
        if (!seriesId.equals(storedSku.path("productSeriesId").asText())) {
            throw invalid("CRM 旧接口返回的 SKU 属于其他商品，请核对既有系列");
        }
        if ("UNCHANGED".equals(result.path("action").asText())
                && (!sku.phoneCode().equals(result.path("modelCode").asText())
                    || !sku.colorCode().equals(result.path("colorShortCode").asText())
                    || !required(series,"organizationId").equals(storedSku.path("organizationId").asText()))) {
            throw invalid("CRM 旧接口返回的既有 SKU 型号或颜色与 PLM 不一致：" + sku.itemCode());
        }
        writes.verified(lease, sku.itemCode());
        store.rememberLegacySku(response.externalSkuId(),response.crmSkuId());
        return response;
    }

    List<JsonNode> seriesSkus(String series) {
        return CrmOrdinarySkuIdentity.seriesSkus(crm, series);
    }

    void confirmAbsent(CrmCatalogData.Sku sku, long productId) {
        if (sku.phoneId() == null) throw invalid("请选择普通手机成品 SKU");
        var series = linkedSeries(crm.result(productId));
        String seriesId = required(series, "id");
        if (!CrmOrdinarySkuIdentity.sameCode(seriesSkus(seriesId), sku.itemCode()).isEmpty()) {
            throw invalid("CRM 已有同码记录，请直接重试核验与绑定");
        }
        if (!writes.confirmAbsent(CrmOrdinarySkuIdentity.organizationKey(crm, series), sku.itemCode())) {
            throw invalid("建档请求仍在处理中，或该成品码已完成核对");
        }
    }

    private void syncStyle(CrmCatalogStore.Job job, CrmCatalogData.Product product, StyleGroup group,
                           List<CrmCatalogData.Sku> sourceSkus, Map<String,JsonNode> models) {
        store.progress(job,"style");
        var first = group.mappings().get(0);
        var style = store.style(product.id(),first.holeType(),first.referencePhoneId(),first.structure(),group.segment());
        var allMappings = new ArrayList<>(group.mappings());
        var publishedMappingIds = store.styleMappings(style.id());
        var previous = data.mappings(product.id()).stream().filter(m -> publishedMappingIds.contains(m.id())).toList();
        if (previous.size()!=publishedMappingIds.size() || previous.stream().anyMatch(m -> m.moldSetIds().isEmpty()
                || !first.structure().equals(m.structure()))) {
            throw invalid("CRM 共用款有既有颜色的成品映射已经变更，请先核对这些颜色的共模依据");
        }
        previous.stream().filter(m -> allMappings.stream().noneMatch(known -> known.id()==m.id())).forEach(allMappings::add);
        var phones = stylePhones(allMappings);
        var crmPhones = new LinkedHashSet<String>();
        var phoneNames = new ArrayList<String>();
        for (Long phone : phones) {
            var sku = sourceSkus.stream().filter(s -> phone.equals(s.phoneId()) &&
                    allMappings.stream().anyMatch(m -> m.skuIds().contains(s.id()))).findFirst()
                    .orElseThrow(() -> invalid("共用款的普通 SKU 未齐，请先核对成品映射"));
            if (sku.phoneName() == null || sku.phoneName().isBlank()) {
                throw invalid("共用款手机编码 " + sku.phoneCode() + " 缺少标准型号名称");
            }
            phoneNames.add(phone == first.referencePhoneId() ? 0 : phoneNames.size(), sku.phoneName().strip());
            var remoteModel = models.get(sku.phoneCode());
            if (remoteModel==null || !"ACTIVE".equals(remoteModel.path("status").asText())) {
                throw invalid("先同步 "+sku.phoneCode()+" 的首条普通 SKU，再配置共用款");
            }
            crmPhones.add(required(remoteModel,"id"));
        }
        String displayName = String.join("/", phoneNames) + " · " + group.segment();
        if (displayName.length() > 255) throw invalid("共用款型号名称合计超过 CRM 的 255 字限制");

        JsonNode existingProduct = requireProduct(job);
        JsonNode current = crmStyle(existingProduct,style.externalId());
        if ("ACTIVE".equals(current.path("status").asText())) {
            for (JsonNode phone : current.path("phoneModelIds")) {
                if (!crmPhones.contains(phone.asText())) {
                    throw invalid("CRM 共用款已启用，现有适用型号与 PLM 共用成品映射不一致，请先核对");
                }
            }
        }
        var config = command(product.id(),null).put("externalStyleId",style.externalId()).put("kind","SHARED")
                .put("modelSegment",style.segment()).put("displayName",displayName)
                .put("status",current.isMissingNode() ? "INACTIVE" : current.path("status").asText("INACTIVE"));
        config.set("phoneModelIds",json.valueToTree(crmPhones));
        if (!current.isMissingNode()) config.set("revision",current.path("revision"));
        var saved = saveStyle(config);
        String crmStyleId = required(saved,"styleId");
        store.rememberStyle(style,crmStyleId);

        var items = new ArrayList<ObjectNode>();
        var links = new LinkedHashMap<String,CrmCatalogData.Mapping>();
        Set<Long> satisfied = new LinkedHashSet<>();
        for (JsonNode spec : crm.sources(product.id(),style.externalId())) {
            for (var mapping : group.mappings()) {
                var source = firstSource(spec.path("sources"),mapping.skuIds());
                if (source==null) continue;
                String key = required(spec,"specificationKey");
                String external = store.shared(product.id(),style,mapping.id(),key);
                if (links.putIfAbsent(external,mapping)!=null) throw invalid("同一 CRM 规格被多条 PLM 成品映射选中");
                store.molds(external,mapping.moldSetIds());
                items.add(json.createObjectNode().put("externalSkuId",external).put("sourceExternalSkuId",source)
                        .put("basePrice",0).put("moldStatus","2"));
                satisfied.add(mapping.id());
            }
        }
        if (satisfied.size()!=group.mappings().size()) throw invalid("共用款缺少已绑定的普通来源 SKU，请先同步对应颜色");
        store.progress(job,"shared_skus");
        var batch = command(product.id(),null).put("externalStyleId",style.externalId());
        batch.set("styleRevision",saved.path("revision"));
        batch.set("items",json.valueToTree(items));
        batch.put("previewFingerprint",fingerprint(crm.previewBatch(batch)));
        var batchResult = crm.createBatch(batch);
        var receipts = CrmCatalogReceipt.batch(batchResult);
        assertReceipts(links.keySet(),receipts);
        if (receipts.stream().anyMatch(receipt -> !receipt.moldStatusReported())) {
            receipts = CrmCatalogReceipt.sync(requireProduct(job));
            assertReceipts(links.keySet(),receipts);
        }
        receipts = receipts.stream().filter(receipt -> links.containsKey(receipt.externalSkuId())).toList();
        receipts.forEach(receipt -> store.receipt(product.id(),receipt));

        var changes = new LinkedHashMap<String,ObjectNode>();
        for (var receipt : receipts) {
            if (!"1".equals(receipt.moldStatus()) && data.arrived(links.get(receipt.externalSkuId()).moldSetIds())) {
                changes.put(receipt.externalSkuId(),json.createObjectNode().put("externalSkuId",receipt.externalSkuId()).put("moldStatus","1"));
            }
        }
        addSharedSkuNameChanges(existingProduct,style.externalId(),crmStyleId,batchResult,displayName,changes);
        var statusChanges = changes.values().stream().filter(row -> row.has("moldStatus")).toList();
        if (!statusChanges.isEmpty()) {
            var phoneCodesByExternal = new LinkedHashMap<String,Set<String>>();
            for (var row : statusChanges) {
                String external = row.path("externalSkuId").asText();
                var mapping = links.get(external);
                if (mapping == null) throw invalid("CRM 共用成品状态缺少 PLM 映射：" + external);
                var phoneCodes = new LinkedHashSet<String>();
                for (Long phoneId : mapping.phoneIds()) {
                    sourceSkus.stream().filter(sku -> sku.phoneId() != null && sku.phoneId().equals(phoneId))
                            .map(CrmCatalogData.Sku::phoneCode).filter(code -> code != null && !code.isBlank())
                            .findFirst().ifPresent(phoneCodes::add);
                }
                if (phoneCodes.isEmpty() && !mapping.referencePhoneCode().isBlank()) {
                    phoneCodes.add(mapping.referencePhoneCode());
                }
                if (phoneCodes.isEmpty()) throw invalid("CRM 共用成品状态缺少 PLM 手机身份：" + external);
                phoneCodesByExternal.put(external, phoneCodes);
            }
            record(job, updateMoldStatuses(job, product, statusChanges, phoneCodesByExternal));
        }
        var otherChanges = changes.values().stream().filter(row -> !row.has("moldStatus")).toList();
        if (!otherChanges.isEmpty()) record(job,updateSkus(job,otherChanges));
        if (!"ACTIVE".equals(config.path("status").asText())) {
            store.progress(job,"activate_style");
            current = crmStyle(requireProduct(job),style.externalId());
            config.put("status","ACTIVE").set("revision",current.path("revision"));
            saveStyle(config);
        }
    }

    private void addSharedSkuNameChanges(JsonNode product, String externalStyleId, String crmStyleId,
                                         JsonNode batchResult, String displayName, Map<String,ObjectNode> changes) {
        var existing = new LinkedHashMap<String,String>();
        for (JsonNode row : product.path("skus")) {
            if (externalStyleId.equals(row.path("externalStyleId").asText())) {
                existing.put(required(row,"externalSkuId"),required(row,"skuId"));
            }
        }
        // A batch can also attach a CRM SKU that had no PLM binding at the initial read.
        for (JsonNode row : batchResult.path("skus")) {
            if ("REUSED".equals(row.path("result").asText())) {
                String id = required(row,"crmSkuId");
                String previousId = existing.putIfAbsent(required(row,"externalSkuId"),id);
                if (previousId != null && !previousId.equals(id)) throw invalid("CRM 共用 SKU 的身份已变化，请核对");
            }
        }
        if (existing.isEmpty()) return;

        var targetIds = Set.copyOf(existing.values());
        var current = new HashMap<String,JsonNode>();
        for (var row : CrmOrdinarySkuIdentity.seriesSkus(crm,required(product,"productSeriesId"))) {
            String id = row.path("id").asText();
            if (targetIds.contains(id)) current.put(id,row);
        }
        for (var entry : existing.entrySet()) {
            var row = current.get(entry.getValue());
            if (row == null) throw new CrmCatalogClient.Failure("CRM 共用 SKU 待读回核对",true,false);
            if (!crmStyleId.equals(row.path("productStyleId").asText())) throw invalid("CRM 共用 SKU 的款式关联已变化，请核对");
            if (!displayName.equals(row.path("productName").asText())) {
                changes.computeIfAbsent(entry.getKey(),external -> json.createObjectNode().put("externalSkuId",external))
                        .put("productName",displayName);
            }
        }
    }

    private Set<Long> stylePhones(List<CrmCatalogData.Mapping> mappings) {
        var phones = new LinkedHashSet<>(mappings.get(0).phoneIds());
        if (phones.size()<2 || mappings.stream().anyMatch(m -> !phones.equals(Set.copyOf(m.phoneIds())))) {
            throw invalid("同一 CRM 共用款的各颜色需确认相同的适用型号，请核对共用成品映射");
        }
        return phones;
    }

    private String firstSource(JsonNode rows, List<Long> localIds) {
        for (Long id : localIds) {
            for (JsonNode row : rows) if (Long.toString(id).equals(row.path("externalSkuId").asText())) return Long.toString(id);
        }
        return null;
    }

    private JsonNode saveStyle(ObjectNode config) {
        var request = config.deepCopy();
        request.put("previewFingerprint",fingerprint(crm.previewStyle(config)));
        return crm.saveStyle(request);
    }

    private String fingerprint(JsonNode result) {
        String token = result.path("previewFingerprint").asText("");
        if (token.isBlank()) throw invalid("CRM 共用款预览需核对 "+result.path("conflicts").toString());
        return token;
    }

    private JsonNode crmStyle(JsonNode result, String external) {
        for (JsonNode style : result.path("styles")) {
            if (external.equals(style.path("externalStyleId").asText())) return style;
        }
        return json.missingNode();
    }

    private void syncArrivals(CrmCatalogStore.Job job, CrmCatalogData.Product product) {
        store.progress(job,"mold_status");
        var rows = new ArrayList<ObjectNode>();
        var ordinary = data.skus(product,null,null,"");
        var ordinaryById = new HashMap<Long, CrmCatalogData.Sku>();
        ordinary.forEach(sku -> ordinaryById.put(sku.id(), sku));
        var mappingsById = new HashMap<Long, CrmCatalogData.Mapping>();
        data.mappings(product.id()).forEach(mapping -> mappingsById.put(mapping.id(), mapping));
        var statusPhonesByExternal = new HashMap<String, Set<String>>();
        for (var row : store.dueSkuLinks(product.id())) {
            String external = row.get("external_sku_id").toString();
            var linked = store.linkedMolds(external);
            List<Long> current;
            Set<String> phoneCodes = new LinkedHashSet<>();
            if (row.get("finished_mapping_id") instanceof Number id) {
                current = data.mappingMolds(id.longValue()).stream().filter(linked::contains).toList();
                var mapping = mappingsById.get(id.longValue());
                if (mapping != null) {
                    for (Long phoneId : mapping.phoneIds()) {
                        var member = ordinary.stream().filter(sku -> Objects.equals(sku.phoneId(), phoneId)).findFirst().orElse(null);
                        if (member != null && !member.phoneCode().isBlank()) phoneCodes.add(member.phoneCode());
                    }
                    if (phoneCodes.isEmpty() && !mapping.referencePhoneCode().isBlank()) {
                        phoneCodes.add(mapping.referencePhoneCode());
                    }
                }
            } else if (row.get("local_sku_id") instanceof Number id) {
                current = ordinary.stream().filter(sku -> sku.id()==id.longValue()).flatMap(sku ->
                        data.ordinaryMolds(product.id(),sku).stream()).map(CrmCatalogData.Mold::id)
                        .filter(linked::contains).toList();
                var sku = ordinaryById.get(id.longValue());
                if (sku != null && !sku.phoneCode().isBlank()) phoneCodes.add(sku.phoneCode());
            } else continue;
            if (!new java.util.HashSet<>(linked).equals(new java.util.HashSet<>(current))) store.molds(external,current);
            if (!data.arrived(current)) continue;
            rows.add(json.createObjectNode().put("externalSkuId",external).put("moldStatus","1"));
            if (!phoneCodes.isEmpty()) statusPhonesByExternal.put(external, phoneCodes);
        }
        if (rows.isEmpty()) store.complete(job,json.createObjectNode(),true);
        else finish(job,updateMoldStatuses(job,product,rows,statusPhonesByExternal));
    }

    private void syncApprovalMoldStatus(CrmCatalogStore.Job job,CrmCatalogData.Product product) {
        var targetCodes=new LinkedHashSet<String>();
        for(JsonNode value:job.payload().path("skuCodes")){String code=value.asText("").trim();if(!code.isBlank())targetCodes.add(code);}
        if(targetCodes.isEmpty())throw invalid("CRM 开模状态事件缺少本次申请的 PLM 成品编码");
        var targetReceipts=store.receipts(product.id()).stream()
                .filter(receipt->targetCodes.contains(Objects.toString(receipt.get("itemCode"),""))).toList();
        var foundCodes=new LinkedHashSet<String>();
        targetReceipts.forEach(receipt->foundCodes.add(Objects.toString(receipt.get("itemCode"),"")));
        var missingCodes=targetCodes.stream().filter(code->!foundCodes.contains(code)).toList();
        if(!missingCodes.isEmpty())throw invalid("CRM 缺少本次开模申请成品编码的有效 SKU 绑定或同步回执："+String.join("、",missingCodes));
        var ordinary=data.skus(product,null,null,"");
        var ordinaryById=new HashMap<Long,CrmCatalogData.Sku>();
        ordinary.forEach(sku->ordinaryById.put(sku.id(),sku));
        var mappingsById=new HashMap<Long,CrmCatalogData.Mapping>();
        data.mappings(product.id()).forEach(mapping->mappingsById.put(mapping.id(),mapping));
        var rows=new ArrayList<ObjectNode>();
        var phonesByExternal=new HashMap<String,Set<String>>();
        for(var receipt:targetReceipts) {
            String external=Objects.toString(receipt.get("externalSkuId"),"");
            String crmSku=Objects.toString(receipt.get("crmSkuId"),"");
            String itemCode=Objects.toString(receipt.get("itemCode"),"");
            if(external.isBlank()||crmSku.isBlank()||itemCode.isBlank())
                throw invalid("CRM 开模状态目标缺少有效 SKU 回执，请核对主绑定或附加绑定");
            if("1".equals(Objects.toString(receipt.get("moldStatus"),"")))continue;
            var phoneCodes=new LinkedHashSet<String>();
            if(receipt.get("localSkuId") instanceof Number localId) {
                var sku=ordinaryById.get(localId.longValue());
                if(sku==null||!itemCode.equals(sku.itemCode()))
                    throw invalid("CRM SKU 回执与 PLM 普通 SKU 实物编码不一致，请核对");
                if(!sku.phoneCode().isBlank())phoneCodes.add(sku.phoneCode());
            } else if(receipt.get("mappingId") instanceof Number mappingId) {
                var mapping=mappingsById.get(mappingId.longValue());
                if(mapping==null)throw invalid("CRM 共用 SKU 缺少有效的 PLM 共用成品映射");
                for(Long phoneId:mapping.phoneIds())ordinary.stream()
                        .filter(sku->Objects.equals(sku.phoneId(),phoneId))
                        .map(CrmCatalogData.Sku::phoneCode).filter(code->code!=null&&!code.isBlank())
                        .findFirst().ifPresent(phoneCodes::add);
                if(phoneCodes.isEmpty()&&!mapping.referencePhoneCode().isBlank())phoneCodes.add(mapping.referencePhoneCode());
            } else throw invalid("CRM SKU 回执未绑定 PLM 普通 SKU 或有效共用成品映射");
            if(phoneCodes.isEmpty())throw invalid("CRM SKU 缺少可核验的手机型号编码");
            rows.add(json.createObjectNode().put("externalSkuId",external).put("moldStatus","1"));
            phonesByExternal.put(external,phoneCodes);
        }
        if(rows.isEmpty()) {
            finish(job,json.createObjectNode().put("syncStatus","SYNCED").put("moldStatus","1"));
            return;
        }
        finish(job,updateMoldStatuses(job,product,rows,phonesByExternal));
    }

    private JsonNode updateMoldStatuses(CrmCatalogStore.Job job, CrmCatalogData.Product product,
                                       List<ObjectNode> rows, Map<String, Set<String>> statusPhonesByExternal) {
        String target = crm.target();
        var externalByStatus = new LinkedHashMap<String, Set<String>>();
        for (var row : rows) {
            String external = row.path("externalSkuId").asText();
            Set<String> codes = statusPhonesByExternal.getOrDefault(external, Set.of());
            if (codes.isEmpty()) throw invalid("CRM 模具状态缺少 PLM 手机型号身份：" + external);
            for (String code : codes) {
                String identity = product.id() + "|" + code;
                externalByStatus.computeIfAbsent(identity, ignored -> new LinkedHashSet<>()).add(external);
            }
        }

        var leases = new LinkedHashMap<String, String>();
        var alreadyUpdated = new LinkedHashSet<String>();
        try {
            for (String identity : externalByStatus.keySet()) {
                var claim = externalSync.claim(new DingTalkExternalSyncCoordinator.ClaimRequest(
                        "crm", target, "sku_mold_status", identity,
                        "plm-crm-mold-status-" + job.id() + "-" + identity, null, identity, "plm",
                        json.createObjectNode().put("productLineId", product.id())
                                .put("phoneModelCode", identity.split("\\|")[1]),
                        json.createObjectNode().put("productLineId", product.id())
                                .put("phoneModelCode", identity.split("\\|")[1]).put("moldStatus", "1")));
                if (Boolean.TRUE.equals(claim.get("claimed"))) {
                    String token = Objects.toString(claim.get("leaseToken"), "");
                    if (token.isBlank()) throw new CrmCatalogClient.Failure("CRM 状态认领缺少有效租约", true, false);
                    leases.put(identity, token);
                } else if ("completed".equals(claim.get("status"))) {
                    alreadyUpdated.add(identity);
                } else if ("review".equals(claim.get("status"))) {
                    throw invalid(Objects.toString(claim.get("reason"), "CRM 模具状态身份需核对"));
                } else {
                    throw new CrmSkuWriteCoordinator.Busy("CRM 模具状态正由另一流程更新");
                }
            }

            var skippedExternal = new LinkedHashSet<String>();
            var writableRows = new ArrayList<ObjectNode>();
            for (var row : rows) {
                String external = row.path("externalSkuId").asText();
                Set<String> codes = statusPhonesByExternal.getOrDefault(external, Set.of());
                boolean completedElsewhere = codes.stream()
                        .map(code -> product.id() + "|" + code).anyMatch(alreadyUpdated::contains);
                if (completedElsewhere) skippedExternal.add(external);
                else writableRows.add(row);
            }

            JsonNode result;
            if (!writableRows.isEmpty()) result = updateSkus(job,writableRows);
            else {
                var remote = crm.result(product.id());
                result = json.createObjectNode().put("syncStatus", "SYNCED")
                        .put("productId", required(remote,"productId"))
                        .put("productSeriesId", required(remote,"productSeriesId"));
            }
            var combined = result.deepCopy();
            var receiptRows = (com.fasterxml.jackson.databind.node.ArrayNode) combined.withArray("skus");
            var receiptByExternal = new HashMap<String, CrmCatalogReceipt>();
            CrmCatalogReceipt.sync(result).forEach(receipt -> receiptByExternal.put(receipt.externalSkuId(), receipt));
            var storedByExternal = new HashMap<String, Map<String,Object>>();
            store.receipts(product.id()).forEach(receipt -> storedByExternal.put(
                    Objects.toString(receipt.get("externalSkuId"), ""), receipt));
            for (String external : skippedExternal) {
                var stored = storedByExternal.get(external);
                if (stored == null) throw new CrmCatalogClient.Failure("CRM 已完成状态回调，但 PLM 缺少对应成品绑定", true, false);
                String crmSkuId = Objects.toString(stored.get("crmSkuId"), "");
                String itemCode = Objects.toString(stored.get("itemCode"), "");
                if (crmSkuId.isBlank() || itemCode.isBlank()) {
                    throw new CrmCatalogClient.Failure("CRM 成品绑定资料不完整，无法确认状态回执", true, false);
                }
                if (!receiptByExternal.containsKey(external)) {
                    receiptRows.add(json.createObjectNode().put("externalSkuId",external).put("skuId",crmSkuId)
                            .put("itemCode",itemCode).put("moldStatus","1"));
                }
            }
            var crmIdsByExternal = new HashMap<String,String>();
            CrmCatalogReceipt.sync(combined).forEach(receipt -> crmIdsByExternal.put(receipt.externalSkuId(),receipt.crmSkuId()));
            for (var entry : leases.entrySet()) {
                String crmId = externalByStatus.getOrDefault(entry.getKey(),Set.of()).stream()
                        .map(crmIdsByExternal::get).filter(Objects::nonNull).findFirst().orElse(null);
                externalSync.complete(new DingTalkExternalSyncCoordinator.CompleteRequest(
                        "crm", target, "sku_mold_status", entry.getKey(),
                        "plm-crm-mold-status-" + job.id() + "-" + entry.getKey(), entry.getValue(),
                        "completed", crmId, json.createObjectNode().put("moldStatus","1"), ""));
            }
            return combined;
        } catch (RuntimeException failure) {
            for (var entry : leases.entrySet()) {
                try {
                    externalSync.complete(new DingTalkExternalSyncCoordinator.CompleteRequest(
                            "crm", target, "sku_mold_status", entry.getKey(),
                            "plm-crm-mold-status-" + job.id() + "-" + entry.getKey(), entry.getValue(),
                            failure instanceof CrmSkuWriteCoordinator.Busy ? "failed" : "failed", null,
                            json.createObjectNode(), failure.getMessage()));
                } catch (RuntimeException ignored) {
                    // The lease expires and can be safely reconciled on retry.
                }
            }
            throw failure;
        }
    }

    private JsonNode updateSkus(CrmCatalogStore.Job job, List<ObjectNode> rows) {
        var body = command(job.productId(),"UPDATE");
        body.set("skus",json.valueToTree(rows));
        var result = crm.sync(body);
        assertReceipts(rows.stream().map(r -> r.path("externalSkuId").asText()).collect(java.util.stream.Collectors.toSet()),
                CrmCatalogReceipt.sync(result));
        return result;
    }

    private void assertOrdinaryReceipts(List<Ordinary> selected, JsonNode result) {
        var receipts = CrmCatalogReceipt.sync(result);
        assertReceipts(selected.stream().map(s -> Long.toString(s.sku().id())).collect(java.util.stream.Collectors.toSet()),receipts);
        var expected = new HashMap<String,String>();
        selected.forEach(item -> expected.put(Long.toString(item.sku().id()),item.sku().itemCode()));
        for (var receipt : receipts) {
            String code = expected.get(receipt.externalSkuId());
            if (code!=null && !code.equals(receipt.itemCode())) throw invalid("CRM 成品码与 PLM 不一致，请核对 "+code);
        }
    }

    private void assertReceipts(Set<String> expected, List<CrmCatalogReceipt> receipts) {
        if (!receipts.stream().map(CrmCatalogReceipt::externalSkuId).collect(java.util.stream.Collectors.toSet()).containsAll(expected)) {
            throw new CrmCatalogClient.Failure("CRM SKU 回执不完整，请重试核对",true,false);
        }
    }

    private void rememberProduct(CrmCatalogStore.Job job, JsonNode result) {
        var catalog = job.payload().path("catalog");
        String crmProductId = required(result,"productId");
        store.rememberProduct(job.productId(),crmProductId,required(result,"productSeriesId"),
                catalog.isObject() ? catalog : json.createObjectNode());
        store.rememberScope(job.productId(), crmProductId, "PRIMARY");
    }

    private void record(CrmCatalogStore.Job job, JsonNode result) {
        rememberProduct(job,result);
        CrmCatalogReceipt.sync(result).forEach(receipt -> {
            store.receipt(job.productId(),receipt);
            store.rememberSkuPairing(job.productId(),receipt.externalSkuId(),receipt.crmSkuId(),"PRIMARY");
        });
    }

    private void finish(CrmCatalogStore.Job job, JsonNode result) {
        record(job,result);
        String expected = switch (job.action()) {
            case "PUBLISH" -> "PUBLISHED";
            case "UNPUBLISH" -> "UNPUBLISHED";
            default -> "";
        };
        boolean done = "SYNCED".equals(result.path("syncStatus").asText())
                && (expected.isEmpty() || expected.equals(result.path("publication").asText()));
        store.complete(job,result,done);
        if ("MODEL".equals(job.action())) store.finishModel(job,done ? null : "请查看 CRM 同步回执");
        else if (done && ("UPDATE".equals(job.action()) || "PUBLISH".equals(job.action()))) store.reconcileModelStatus(job.productId());
    }

    private ObjectNode command(long product, String action) {
        var result = json.createObjectNode().put("externalSystem",CrmCatalogClient.SYSTEM)
                .put("externalProductId",Long.toString(product));
        if (action!=null) result.put("action",action);
        return result;
    }
}
