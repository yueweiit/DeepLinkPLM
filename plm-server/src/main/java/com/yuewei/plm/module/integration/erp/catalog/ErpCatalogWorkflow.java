package com.yuewei.plm.module.integration.erp.catalog;

import static com.yuewei.plm.module.integration.erp.catalog.ErpCatalogService.conflict;

import com.yuewei.plm.common.exception.BusinessException;
import com.yuewei.plm.module.integration.erp.catalog.ErpCatalogClient.ErpFailure;
import com.yuewei.plm.module.integration.erp.catalog.ErpCatalogClient.Group;
import com.yuewei.plm.module.integration.erp.catalog.ErpCatalogClient.Item;
import com.yuewei.plm.module.integration.erp.catalog.ErpCatalogClient.ItemData;
import com.yuewei.plm.module.integration.erp.catalog.ErpCatalogPlan.Action;
import com.yuewei.plm.module.integration.erp.catalog.ErpCatalogPlan.Result;
import com.yuewei.plm.module.integration.erp.catalog.ErpCatalogStore.Job;
import java.util.LinkedHashMap;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
class ErpCatalogWorkflow {
    private static final String ITEM_RESULT_UNKNOWN = "ERP 尚未按原编码返回可核对的物料，请核对实际建档结果";
    private final ErpCatalogSources sources;
    private final ErpCatalogStore store;
    private final ErpCatalogClient client;

    @Transactional(timeout = 90)
    public Result deliver(Job job) {
        if (!client.enabled() || !job.target().equals(client.target())) throw conflict("ERP 站点配置已变化");
        store.lockTarget(job.target());
        if (!store.claimed(job)) return Result.failed("任务租约已到期，请核对后重试");
        var plan = store.plan(job);
        if (plan.action().item()) return item(job, plan);
        requireCurrentSource(plan);
        return plan.action() == Action.UPDATE_GROUP ? updateGroup(job.target(), plan) : group(job.target(), plan);
    }

    private void requireCurrentSource(ErpCatalogPlan plan) {
        var current = sources.get(plan.source().kind(), plan.source().id());
        boolean currentSource = plan.action().item() ? plan.source().equals(current)
                : Objects.equals(plan.source().group(), current.group());
        if (!currentSource) throw conflict("PLM 来源资料已变化，请重新预览");
    }

    private Result group(String target, ErpCatalogPlan plan) {
        String source = plan.source().group().key();
        String bound = store.groupBinding(target, source).orElse("");
        if (!bound.isEmpty() && !bound.equals(plan.group())) throw conflict("PLM 分组已有其他 ERP 关联");
        var existing = client.group(plan.group()).orElse(null);
        if (existing != null) {
            requireGroupMatch(existing, plan);
            store.bindGroup(target, source, existing.name());
            return Result.success(existing.name(), "", "已有物料组核对一致，已关联");
        }
        if (!bound.isEmpty() || plan.action() != Action.CREATE_GROUP) throw conflict("原 ERP 物料组已变化，请重新核对");
        requireParent(plan.parent());
        boolean reused;
        try {
            var receipt = client.createGroup(plan.group(), plan.parent(), plan.branch());
            if (!plan.group().equals(receipt.key())) {
                return Result.review(receipt.key(), "", "ERP 返回的物料组主键与预览不同，请核对");
            }
            reused = receipt.exists();
            existing = client.group(receipt.key()).orElseThrow(() -> unreconciled("C7"));
        } catch (ErpFailure error) {
            if (!error.retryable()) throw error;
            existing = client.group(plan.group()).orElseThrow(() -> error);
            reused = true;
        }
        requireGroupMatch(existing, plan);
        store.bindGroup(target, source, existing.name());
        return Result.success(existing.name(), "", reused ? "已核对并关联现有物料组" : "已创建物料组并核对回执");
    }

    private Result item(Job job, ErpCatalogPlan plan) {
        String target = job.target();
        var source = plan.source();
        var bound = store.itemBinding(target, source.code()).orElse(null);
        if (bound != null && bound.awaitingResult()) return reconcilePendingItem(job, plan);
        if (bound != null && !bound.verified()) {
            return Result.review(bound.code(), "", "ERP 曾返回不同物料编码，请核对站点编号规则");
        }
        requireCurrentSource(plan);
        requireItemGroup(target, plan);
        Item existing = client.item(source.code()).orElse(null);
        if (existing != null) {
            if (bound != null && !bound.name().equals(existing.name())) {
                throw conflict("ERP 同码物料的原身份已变化，请重新核对");
            }
            return recordItem(target, plan, existing, "已有物料核对一致，已关联");
        }
        if (bound != null || plan.action() != Action.CREATE_ITEM) throw conflict("原 ERP 物料已变化，请重新核对");
        return createItem(target, plan);
    }

    private Result reconcilePendingItem(Job job, ErpCatalogPlan plan) {
        String target = job.target();
        Item existing;
        try {
            existing = client.item(plan.source().code()).orElse(null);
        } catch (ErpFailure unavailable) {
            return Result.checkItem(ITEM_RESULT_UNKNOWN);
        }
        if (existing != null) return recordItem(target, plan, existing, "已读回原建档结果并核对字段");
        if (plan.action() != Action.CREATE_ITEM) throw conflict("ERP 同码物料暂未找到，请在原建档任务核对结果");
        if (!job.absenceConfirmed()) return Result.checkItem(ITEM_RESULT_UNKNOWN);
        try {
            requireCurrentSource(plan);
            requireItemGroup(target, plan);
        } catch (BusinessException invalidated) {
            store.clearItemWrite(target, plan.source().code());
            return Result.review("", "", invalidated.getMessage());
        }
        return createItem(target, plan);
    }

    private void requireItemGroup(String target, ErpCatalogPlan plan) {
        String boundGroup = store.groupBinding(target, plan.source().group().key()).orElse("");
        if (!plan.group().equals(boundGroup)) throw conflict("ERP 物料组关联已变化，请重新预览");
        var group = client.group(boundGroup).orElseThrow(() -> conflict("ERP 物料组已变化，请重新核对"));
        requireGroupMatch(group, plan);
    }

    private Result createItem(String target, ErpCatalogPlan plan) {
        var source = plan.source();
        store.startItemWrite(target, source.code());
        ErpCatalogClient.Receipt receipt;
        try {
            receipt = client.createItem(new ItemData(source.code(), source.label(), plan.group(), plan.unit(), plan.specification()));
        } catch (ErpFailure error) {
            if (!error.retryable()) {
                store.clearItemWrite(target, source.code());
                return Result.review("", "", error.getMessage());
            }
            return readBackItem(target, plan, "已读回原建档结果并核对字段");
        }
        if (!source.code().equals(receipt.key())) {
            store.bindItem(target, source.code(), receipt.key(), "", false);
            return Result.review(receipt.key(), "", "ERP 返回了不同物料编码。请核对站点编号规则及该条建档结果");
        }
        return readBackItem(target, plan, receipt.exists() ? "已核对并关联现有物料" : "已创建物料并核对回执");
    }

    private Result readBackItem(String target, ErpCatalogPlan plan, String note) {
        try {
            return client.item(plan.source().code()).map(item -> recordItem(target, plan, item, note))
                    .orElseGet(() -> Result.checkItem(ITEM_RESULT_UNKNOWN));
        } catch (ErpFailure unavailable) {
            return Result.checkItem(ITEM_RESULT_UNKNOWN);
        }
    }

    private Result recordItem(String target, ErpCatalogPlan plan, Item actual, String note) {
        if (!plan.priorItemName().isEmpty() && !plan.priorItemName().equals(actual.name())) {
            throw conflict("ERP 同码物料的原身份已变化，请重新核对");
        }
        ErpCatalogService.requireItemMatch(actual, plan);
        store.bindItem(target, plan.source().code(), actual.code(), actual.name(), true);
        return Result.success(actual.name(), "", note);
    }

    private Result updateGroup(String target, ErpCatalogPlan plan) {
        var before = plan.priorGroup();
        String binding = store.groupBinding(target, plan.source().group().key()).orElse("");
        if (!binding.equals(before.name()) && !binding.equals(plan.group())) throw conflict("ERP 分组映射已变化，请重新预览");
        Group actual = client.group(before.name()).orElse(null);
        if (actual == null || groupMatches(actual, plan)) {
            return reconcileGroupUpdate(target, plan);
        }
        if (!actual.equals(before)) throw conflict("ERP 物料组已被修改，请重新预览");
        var changes = new LinkedHashMap<String, String>();
        if (!before.name().equals(plan.group())) {
            if (client.group(plan.group()).isPresent()) throw conflict("ERP 新组名已被占用");
            changes.put("item_group_name", plan.group());
        }
        if (!before.parent().equals(plan.parent())) {
            requireParent(plan.parent());
            changes.put("parent_item_group", plan.parent());
        }
        try {
            var receipt = client.updateGroup(before.name(), changes);
            if (!plan.group().equals(receipt.key())) {
                return Result.review(receipt.key(), before.name(), "C8 返回的分组主键与预览不同，请核对");
            }
        } catch (ErpFailure error) {
            if (!error.retryable()) throw error;
            var old = client.group(before.name()).orElse(null);
            if (before.equals(old)) throw error;
        }
        return reconcileGroupUpdate(target, plan);
    }

    private Result reconcileGroupUpdate(String target, ErpCatalogPlan plan) {
        var before = plan.priorGroup();
        var after = client.group(plan.group()).orElseThrow(() -> conflict("ERP 新物料组未找到，请核对旧、新主键"));
        if (!before.name().equals(after.name()) && client.group(before.name()).isPresent()) {
            throw conflict("ERP 中旧、新物料组同时存在，请核对改名结果");
        }
        requireGroupMatch(after, plan);
        if (!before.name().equals(after.name()) && before.created().isEmpty()) {
            throw conflict("ERP 改名回执缺少原记录的创建时间，请核对身份");
        }
        store.updateGroupBindings(target, before.name(), after.name());
        return Result.success(after.name(), before.name(), "已核对 ERP 分组变更并更新 PLM 映射");
    }

    private void requireParent(String name) {
        if (client.group(name).filter(Group::branch).isEmpty()) throw conflict("ERP 父组已变化，请重新选择");
    }

    private static void requireGroupMatch(Group group, ErpCatalogPlan plan) {
        if (!groupMatches(group, plan)) throw conflict("ERP 物料组的主键、父级、层级或记录身份与预览不同");
    }

    private static boolean groupMatches(Group group, ErpCatalogPlan plan) {
        var before = plan.priorGroup();
        return group.name().equals(plan.group()) && group.parent().equals(plan.parent()) && group.branch() == plan.branch()
                && (before == null || before.created().isEmpty() || before.created().equals(group.created()));
    }

    private static ErpFailure unreconciled(String api) {
        return new ErpFailure(api, 0, "");
    }
}
