package com.yuewei.plm.module.integration.erp.catalog;

import com.yuewei.plm.common.exception.BusinessException;
import com.yuewei.plm.module.integration.erp.catalog.ErpCatalogClient.ErpFailure;
import com.yuewei.plm.module.integration.erp.catalog.ErpCatalogClient.Group;
import com.yuewei.plm.module.integration.erp.catalog.ErpCatalogClient.Item;
import com.yuewei.plm.module.integration.erp.catalog.ErpCatalogPlan.Action;
import com.yuewei.plm.module.integration.erp.catalog.ErpCatalogSources.Kind;
import com.yuewei.plm.module.integration.erp.catalog.ErpCatalogSources.Source;
import com.yuewei.plm.module.pilot.PilotAccessService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
class ErpCatalogService {
    private static final int PAGE_SIZE = 30;
    private final PilotAccessService access;
    private final ErpCatalogSources sources;
    private final ErpCatalogStore store;
    private final ErpCatalogClient client;

    Map<String, Boolean> status() {
        authorize("integration:view");
        return Map.of("enabled", client.enabled(), "configured", client.configured());
    }

    Page<SourceView> sources(Kind kind, String keyword, int page) {
        authorize("integration:view");
        String target = client.configured() ? client.target() : "";
        var result = sources.search(kind, clean(keyword), (validatePage(page) - 1) * PAGE_SIZE, PAGE_SIZE);
        Map<String, String> mapped = new HashMap<>();
        var rows = result.rows().stream().map(row -> {
            String name = target.isEmpty() || row.group() == null ? "" : mapped.computeIfAbsent(row.group().key(),
                    key -> store.groupBinding(target, key).orElse(""));
            return new SourceView(row, name);
        }).toList();
        return new Page<>(rows, result.hasMore());
    }

    ErpCatalogClient.Page<Group> groups(String keyword, String parent, Boolean branch, int page) {
        authorize("integration:view");
        return readErp(() -> client.groups(clean(keyword), parent == null ? null : clean(parent), branch, validatePage(page)));
    }

    Preview previewGroup(GroupSelection input) {
        authorize("integration:write");
        Source source = sources.get(input.source().kind(), input.source().id());
        String target = activeTarget();
        ErpCatalogPlan plan = readErp(() -> groupPlan(target, source, input));
        return save(target, List.of(plan), List.of(PreviewRow.ready(plan)));
    }

    Preview previewItems(ItemBatch input) {
        authorize("integration:write");
        String target = activeTarget();
        var checkedGroups = new HashMap<String, Group>();
        var plans = new ArrayList<ErpCatalogPlan>();
        var rows = new ArrayList<PreviewRow>();
        var seen = new HashSet<String>();
        for (ItemSelection selection : input.items()) {
            Source source = null;
            try {
                if (!selection.source().kind().item()) throw conflict("请选择待同步的物料或模具");
                source = sources.get(selection.source().kind(), selection.source().id());
                if (!seen.add(source.code())) throw conflict("这批资料包含重复原编码，请核对后只选择一条");
                Source selected = source;
                var plan = readErp(() -> itemPlan(target, selected, selection, checkedGroups));
                plans.add(plan);
                rows.add(PreviewRow.ready(plan));
            } catch (BusinessException invalid) {
                if (invalid.getCode() == 50301) throw invalid;
                rows.add(PreviewRow.blocked(source, invalid.getMessage()));
            }
        }
        return save(target, plans, rows);
    }

    int confirm(UUID previewId) {
        authorize("integration:write");
        return store.confirm(activeTarget(), access.actorId(), previewId);
    }

    Page<ErpCatalogStore.History> history(int page) {
        authorize("integration:view");
        var rows = store.history(validatePage(page), PAGE_SIZE);
        return new Page<>(rows.stream().limit(PAGE_SIZE).toList(), rows.size() > PAGE_SIZE);
    }

    void retry(long id, boolean absenceConfirmed) {
        authorize("integration:write");
        store.retry(activeTarget(), id, absenceConfirmed);
    }

    private ErpCatalogPlan groupPlan(String target, Source source, GroupSelection input) {
        if (source.group() == null) throw conflict("PLM 物料尚未关联有效物料组");
        String bound = store.groupBinding(target, source.group().key()).orElse("");
        String name = clean(input.erpName());
        String parent = clean(input.parent());
        boolean branch = source.group().branch();
        if (input.mode() == GroupMode.UPDATE) {
            return updateGroupPlan(source, bound, name, parent);
        }
        if (name.isEmpty()) throw conflict("请指定 ERP 物料组名称");
        if (!bound.isEmpty() && !bound.equals(name)) throw conflict("PLM 已关联 " + bound + "，请核对原关联");
        var existing = client.group(name).orElse(null);
        if (existing != null) {
            if (existing.branch() != branch || input.mode() == GroupMode.CREATE && !parent.equals(existing.parent())) {
                throw conflict("同名 ERP 物料组的父级或层级与本次选择不同");
            }
            return new ErpCatalogPlan(Action.LINK_GROUP, source, name, existing.parent(), branch,
                    "", "", existing, "");
        }
        if (input.mode() != GroupMode.CREATE || !bound.isEmpty()) throw conflict("ERP 物料组不存在，请核对名称");
        requireParent(name, parent);
        return new ErpCatalogPlan(Action.CREATE_GROUP, source, name, parent, branch, "", "", null, "");
    }

    private ErpCatalogPlan updateGroupPlan(Source source, String bound, String newName, String newParent) {
        if (bound.isEmpty()) throw conflict("请先关联要修改的 ERP 物料组");
        Group before = client.group(bound).orElseThrow(() -> conflict("ERP 原物料组已变化，请核对"));
        if (before.parent().isEmpty()) throw conflict("ERP 根物料组由 ERP 站点维护");
        if (before.branch() != source.group().branch()) throw conflict("ERP 物料组层级已变化，请核对");
        if (before.created().isEmpty() || before.modified().isEmpty()) {
            throw conflict("C10 缺少 ERP 物料组的创建或修改时间，无法核对分组变更");
        }
        String name = newName.isEmpty() ? before.name() : newName;
        String parent = newParent.isEmpty() ? before.parent() : newParent;
        if (name.equals(before.name()) && parent.equals(before.parent())) throw conflict("请填写新组名或选择新父组");
        if (!name.equals(before.name()) && client.group(name).isPresent()) throw conflict("ERP 新组名已被占用");
        if (!before.parent().equals(parent)) requireParent(before.name(), parent);
        return new ErpCatalogPlan(Action.UPDATE_GROUP, source, name, parent, before.branch(), "", "", before, "");
    }

    private ErpCatalogPlan itemPlan(String target, Source source, ItemSelection selection, Map<String, Group> checkedGroups) {
        if (source.group() == null) throw conflict("请先在 PLM 维护有效物料分组");
        String groupName = store.groupBinding(target, source.group().key()).orElseThrow(() ->
                conflict("请先绑定 ERP 物料组 " + source.group().code()));
        Group group = checkedGroups.computeIfAbsent(groupName, name -> client.group(name).orElseThrow(() ->
                conflict("已绑定的 ERP 物料组已变化，请核对 " + name)));
        if (group.branch()) throw conflict("ERP 物料需要归入末级物料组");
        var binding = store.itemBinding(target, source.code()).orElse(null);
        if (binding != null && !binding.verified() && !binding.awaitingResult()) {
            throw conflict("ERP 曾返回不同编码 " + binding.code() + "，请先核对站点编号规则");
        }
        Item existing = client.item(source.code()).orElse(null);
        if (binding != null && binding.awaitingResult() && existing == null) {
            throw conflict("上次建档结果待核对，请到原同步任务办理");
        }
        if (binding != null && binding.verified() && (existing == null || !binding.name().equals(existing.name()))) {
            throw conflict("ERP 原物料身份已变化，请核对");
        }
        String unit = clean(selection.stockUnit());
        if (unit.isEmpty()) unit = source.unit().strip();
        if (unit.isEmpty() && existing != null) unit = existing.unit();
        if (unit.isEmpty()) throw conflict("请填写目标 ERP 的库存单位主键");
        String specification = selection.includeSpecification() ? source.specification().strip() : "";
        Action action = existing == null ? Action.CREATE_ITEM : Action.LINK_ITEM;
        var plan = new ErpCatalogPlan(action, source, groupName, group.parent(), false, unit, specification, group,
                existing == null ? "" : existing.name());
        if (existing != null && !itemMatches(existing, plan)) {
            plan = new ErpCatalogPlan(Action.UPDATE_ITEM, source, groupName, group.parent(), false, unit,
                    specification, group, existing.name());
        }
        return plan;
    }

    static void requireItemMatch(Item item, ErpCatalogPlan plan) {
        var differences = itemDifferences(item, plan);
        if (!differences.isEmpty()) {
            throw conflict("ERP 同码物料的" + String.join("、", differences) + "与本次同步内容不一致");
        }
    }

    static boolean itemMatches(Item item, ErpCatalogPlan plan) {
        return itemDifferences(item, plan).isEmpty();
    }

    private static List<String> itemDifferences(Item item, ErpCatalogPlan plan) {
        var differences = new ArrayList<String>();
        if (!plan.source().code().equals(item.code())) differences.add("编码");
        if (!plan.source().label().equals(item.label())) differences.add("名称");
        if (!plan.group().equals(item.group())) differences.add("物料组");
        if (!plan.unit().equals(item.unit())) differences.add("库存单位");
        if (item.disabled()) differences.add("启用状态");
        if (!plan.specification().isEmpty() && !plan.specification().equals(item.specification())) differences.add("规格");
        return differences;
    }

    private void requireParent(String name, String parent) {
        if (name.equals(parent)) throw conflict("物料组不能挂到自身");
        if (parent.isEmpty() || client.group(parent).filter(Group::branch).isEmpty()) {
            throw conflict("请选择 ERP 中可挂下级的父组");
        }
    }

    private Preview save(String target, List<ErpCatalogPlan> plans, List<PreviewRow> rows) {
        UUID id = plans.isEmpty() ? null : store.savePreview(target, access.actorId(), access.actor().username(), plans);
        return new Preview(id, plans.size(), List.copyOf(rows));
    }

    private String activeTarget() {
        if (!client.enabled()) throw new BusinessException(40001, "ERP 主数据同步尚未启用");
        return client.target();
    }

    private void authorize(String permission) {
        access.requireDomesticView();
        access.requirePermission(permission);
    }

    private static <T> T readErp(java.util.function.Supplier<T> call) {
        try {
            return call.get();
        } catch (ErpFailure error) {
            throw new BusinessException(50301, error.getMessage());
        }
    }

    private static int validatePage(int page) {
        if (page < 1 || page > Integer.MAX_VALUE / PAGE_SIZE) throw new BusinessException(40001, "页码超出范围");
        return page;
    }

    private static String clean(String value) {
        String text = value == null ? "" : value.strip();
        if (text.length() > 140) throw new BusinessException(40001, "输入内容超出 140 个字符");
        return text;
    }

    static BusinessException conflict(String message) {
        return new BusinessException(40901, message);
    }

    enum GroupMode { LINK, CREATE, UPDATE }
    record SourceSelection(@NotNull Kind kind, @NotBlank @Size(max = 50) String id) {}
    record GroupSelection(@NotNull @Valid SourceSelection source, @NotNull GroupMode mode,
                          @Size(max = 140) String erpName, @Size(max = 140) String parent) {}
    record ItemSelection(@NotNull @Valid SourceSelection source, @Size(max = 140) String stockUnit,
                         boolean includeSpecification) {}
    record ItemBatch(@NotEmpty @Size(max = 10) List<@NotNull @Valid ItemSelection> items) {}
    record SourceView(Source source, String erpGroup) {}
    record Page<T>(List<T> rows, boolean hasMore) {}
    record Preview(UUID previewId, int readyCount, List<PreviewRow> rows) {}
    record PreviewRow(String code, String label, Action action, String group, String parent, String unit,
                      String specification, String previousKey, String issue) {
        static PreviewRow ready(ErpCatalogPlan plan) {
            return new PreviewRow(plan.code(), plan.label(), plan.action(), plan.group(), plan.parent(), plan.unit(),
                    plan.specification(), plan.priorGroup() == null ? "" : plan.priorGroup().name(), "");
        }

        static PreviewRow blocked(Source source, String issue) {
            return new PreviewRow(source == null ? "" : source.code(), source == null ? "" : source.label(),
                    null, "", "", "", "", "", issue);
        }
    }
}
