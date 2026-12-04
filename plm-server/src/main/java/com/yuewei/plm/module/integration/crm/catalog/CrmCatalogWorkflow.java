package com.yuewei.plm.module.integration.crm.catalog;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yuewei.plm.common.util.ManufacturingHole;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashMap;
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

    private record Ordinary(CrmCatalogData.Sku sku, JsonNode options, List<Long> molds) {}
    private record StyleGroup(String segment, List<CrmCatalogData.Mapping> mappings) {}
    private record StyleScope(String segment, String structure) {}

    void run(CrmCatalogStore.Job job) {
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
        var models = findModels(phoneModels);
        boolean missingPhone = skus.stream().anyMatch(s -> s.sku().phoneId()!=null && !models.containsKey(s.sku().phoneCode()));
        if (remote.isNull() && missingPhone) {
            if (!job.payload().path("createProduct").asBoolean()) throw invalid("请先显式绑定已有 CRM 商品");
            record(job, crm.sync(body));
            remote = requireProduct(job);
            series = linkedSeries(remote);
            currentCatalog = seriesCatalog(series);
            if ("PUBLISH".equals(job.action())) {
                requireOrderMode(currentCatalog.at("/sales/orderModes"),printingEnabled(series,currentCatalog));
            }
        }
        boolean moldRequired = requiresMold(job, currentCatalog, template);
        var normal = syncOrdinary(job, line, skus, remote, models, moldRequired);
        if (remote.isNull() && !job.payload().path("createProduct").asBoolean()) {
            throw invalid("请先显式绑定已有 CRM 商品");
        }
        if (!normal.isEmpty()) body.set("skus", json.valueToTree(normal));

        if (groups.isEmpty()) {
            body.put("action", "MODEL".equals(job.action()) ? "UPDATE" : job.action());
            var result = crm.sync(body);
            assertOrdinaryReceipts(skus, result);
            finish(job, result);
        } else {
            var prepared = crm.sync(body);
            assertOrdinaryReceipts(skus, prepared);
            record(job,prepared);
            for (StyleGroup group : groups) syncStyle(job, line, group, sourceSkus, models);
            ObjectNode publish = command(line.id(), "PUBLISH".equals(job.action()) ? "PUBLISH" : "UPDATE");
            finish(job, crm.sync(publish));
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

    private List<ObjectNode> syncOrdinary(CrmCatalogStore.Job job, CrmCatalogData.Product product, List<Ordinary> selected,
                                           JsonNode remote, Map<String,JsonNode> models, boolean moldRequired) {
        store.progress(job, "ordinary_skus");
        var rows = new ArrayList<ObjectNode>();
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
            if (old == null && !chosen.isBlank()) {
                String targetId = chosen;
                var target = existing.stream().filter(record -> targetId.equals(record.path("id").asText()))
                        .findFirst().orElseThrow(() -> invalid("选择的 CRM SKU 已不在绑定的商品下"));
                if (!sku.itemCode().equals(target.path("itemCode").asText())) throw invalid("CRM SKU 与 PLM 成品编码不一致");
                bindings.add(Map.of("externalSkuId",external,"crmSkuId",chosen));
                old = new CrmCatalogReceipt(external,chosen,sku.itemCode(),target.path("phoneModelId").asText(""),null,false);
            } else if (old == null && existing.stream().anyMatch(record -> sku.itemCode().equals(record.path("itemCode").asText()))) {
                throw invalid("CRM 已有 "+sku.itemCode()+"，请在同步页面显式绑定该 SKU");
            }
            JsonNode model = sku.phoneId()==null ? null : models.get(sku.phoneCode());
            if (model!=null && model.isNull()) throw invalid("CRM 存在多条相同的手机型号编码："+sku.phoneCode());
            if (model!=null && !"ACTIVE".equals(model.path("status").asText())) {
                throw invalid("请先启用 CRM 中的手机型号 "+sku.phoneCode());
            }
            if (old!=null && model!=null && old.modelId()!=null && !old.modelId().isBlank()
                    && !old.modelId().equals(model.path("id").asText())) {
                throw invalid("所选 CRM SKU 的型号与普通成品码不一致："+sku.itemCode());
            }
            if (sku.phoneId()!=null && model==null) {
                if (old!=null) throw invalid("CRM 已有 SKU 的手机型号编码待核对："+sku.phoneCode());
                if (seriesId.isBlank()) throw invalid("请先创建或绑定 CRM 商品后补建手机型号");
                var receipt = legacySku(seriesId,item);
                bindings.add(Map.of("externalSkuId",external,"crmSkuId",receipt.crmSkuId()));
                model = findModels(crm.models()).get(sku.phoneCode());
                if (model==null || !"ACTIVE".equals(model.path("status").asText())
                        || !receipt.modelId().equals(model.path("id").asText())) {
                    throw invalid("CRM 新建型号的编码或状态需核对："+sku.phoneCode());
                }
                models.put(sku.phoneCode(),model);
                old = receipt;
            }
            ObjectNode row = json.createObjectNode().put("externalSkuId",external).put("itemCode",sku.itemCode()).put("basePrice",0);
            if (job.payload().path("createProduct").asBoolean() || job.payload().path("skus").isArray()) {
                if (!item.options().path("status").asText().isBlank()) row.put("status",item.options().path("status").asText());
            }
            if (model!=null) row.put("phoneModelId",required(model,"id")).put("phoneBrandId",required(model,"phoneBrandId"));
            if (!sku.colorCode().isBlank()) row.put("colorCode",sku.colorCode()).put("colorNameZh",sku.colorName());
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
        return rows;
    }

    private CrmCatalogReceipt legacySku(String seriesId, Ordinary item) {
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
        var result = crm.legacySku(Map.of("itemCode",sku.itemCode(),
                "productName",required(series,"seriesNameZh"),"brandName",required(brands.get(0),"brandName"),
                "modelName",sku.phoneName(),"colorName",sku.colorName()));
        if (!"CREATED".equals(required(result,"action"))) {
            throw invalid("CRM 已有 "+sku.itemCode()+"，请在同步页面显式绑定该 SKU");
        }
        var response = CrmCatalogReceipt.legacy(Long.toString(sku.id()),result);
        if (!sku.itemCode().equals(response.itemCode())) throw invalid("CRM 旧接口返回了不同的成品码");
        if (!seriesId.equals(crm.sku(response.crmSkuId()).path("productSeriesId").asText())) {
            throw invalid("CRM 旧接口返回的 SKU 属于其他商品，请核对既有系列");
        }
        store.rememberLegacySku(response.externalSkuId(),response.crmSkuId());
        return response;
    }

    Map<String,JsonNode> findModels(JsonNode models) {
        var result = new HashMap<String,JsonNode>();
        for (JsonNode phone : models) {
            String code = phone.path("modelCode").asText("");
            if (!code.matches("[0-9]{4}")) continue;
            if (result.putIfAbsent(code,phone)!=null) result.put(code,json.nullNode());
        }
        return result;
    }

    List<JsonNode> seriesSkus(String series) {
        var rows = new ArrayList<JsonNode>();
        for (int page=1; ;page++) {
            var result = crm.skuPage(series,"",page);
            var records = result.path("records");
            records.forEach(rows::add);
            if (records.isEmpty() || rows.size()>=result.path("total").asLong()) return rows;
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
        for (Long phone : phones) {
            var sku = sourceSkus.stream().filter(s -> phone.equals(s.phoneId()) &&
                    allMappings.stream().anyMatch(m -> m.skuIds().contains(s.id()))).findFirst()
                    .orElseThrow(() -> invalid("共用款的普通 SKU 未齐，请先核对成品映射"));
            var remoteModel = models.get(sku.phoneCode());
            if (remoteModel==null || !"ACTIVE".equals(remoteModel.path("status").asText())) {
                throw invalid("先同步 "+sku.phoneCode()+" 的首条普通 SKU，再配置共用款");
            }
            crmPhones.add(required(remoteModel,"id"));
        }

        JsonNode current = crmStyle(requireProduct(job),style.externalId());
        if ("ACTIVE".equals(current.path("status").asText())) {
            for (JsonNode phone : current.path("phoneModelIds")) {
                if (!crmPhones.contains(phone.asText())) {
                    throw invalid("CRM 共用款已启用，现有适用型号与 PLM 共用成品映射不一致，请先核对");
                }
            }
        }
        var config = command(product.id(),null).put("externalStyleId",style.externalId()).put("kind","SHARED")
                .put("modelSegment",style.segment()).put("displayName",product.name()+" · "+style.segment())
                .put("status",current.isMissingNode() ? "INACTIVE" : current.path("status").asText("INACTIVE"));
        config.set("phoneModelIds",json.valueToTree(crmPhones));
        if (!current.isMissingNode()) config.set("revision",current.path("revision"));
        var saved = saveStyle(config);
        store.rememberStyle(style,required(saved,"styleId"));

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
        var receipts = CrmCatalogReceipt.batch(crm.createBatch(batch));
        assertReceipts(links.keySet(),receipts);
        if (receipts.stream().anyMatch(receipt -> !receipt.moldStatusReported())) {
            receipts = CrmCatalogReceipt.sync(requireProduct(job));
            assertReceipts(links.keySet(),receipts);
        }
        receipts = receipts.stream().filter(receipt -> links.containsKey(receipt.externalSkuId())).toList();
        receipts.forEach(receipt -> store.receipt(product.id(),receipt));

        var statuses = new ArrayList<ObjectNode>();
        for (var receipt : receipts) {
            if (!"1".equals(receipt.moldStatus()) && data.arrived(links.get(receipt.externalSkuId()).moldSetIds())) {
                statuses.add(json.createObjectNode().put("externalSkuId",receipt.externalSkuId()).put("moldStatus","1"));
            }
        }
        if (!statuses.isEmpty()) record(job,updateStatus(job,statuses));
        if (!"ACTIVE".equals(config.path("status").asText())) {
            store.progress(job,"activate_style");
            current = crmStyle(requireProduct(job),style.externalId());
            config.put("status","ACTIVE").set("revision",current.path("revision"));
            saveStyle(config);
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
        for (var row : store.dueSkuLinks(product.id())) {
            String external = row.get("external_sku_id").toString();
            var linked = store.linkedMolds(external);
            List<Long> current;
            if (row.get("finished_mapping_id") instanceof Number id) {
                current = data.mappingMolds(id.longValue()).stream().filter(linked::contains).toList();
            } else if (row.get("local_sku_id") instanceof Number id) {
                current = ordinary.stream().filter(sku -> sku.id()==id.longValue()).flatMap(sku ->
                        data.ordinaryMolds(product.id(),sku).stream()).map(CrmCatalogData.Mold::id)
                        .filter(linked::contains).toList();
            } else continue;
            if (!new java.util.HashSet<>(linked).equals(new java.util.HashSet<>(current))) store.molds(external,current);
            if (!data.arrived(current)) continue;
            rows.add(json.createObjectNode().put("externalSkuId",external).put("moldStatus","1"));
        }
        if (rows.isEmpty()) store.complete(job,json.createObjectNode(),true);
        else finish(job,updateStatus(job,rows));
    }

    private JsonNode updateStatus(CrmCatalogStore.Job job, List<ObjectNode> rows) {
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
        store.rememberProduct(job.productId(),required(result,"productId"),required(result,"productSeriesId"),
                catalog.isObject() ? catalog : json.createObjectNode());
    }

    private void record(CrmCatalogStore.Job job, JsonNode result) {
        rememberProduct(job,result);
        CrmCatalogReceipt.sync(result).forEach(receipt -> store.receipt(job.productId(),receipt));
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
