package com.yuewei.plm.module.integration.crm.catalog;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuewei.plm.common.exception.BusinessException;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

@Component
@RequiredArgsConstructor
@Slf4j
class CrmSkuBindingWorker {
    private final CrmSkuBindingTasks tasks;
    private final DingTalkCrmSkuDelivery delivery;
    private final CrmCatalogClient crm;
    private final ObjectMapper json;
    private final AtomicBoolean running = new AtomicBoolean();
    private final java.util.concurrent.ExecutorService executor = Executors.newSingleThreadExecutor(task -> {
        var thread = new Thread(task, "plm-crm-sku-binding");
        thread.setDaemon(true);
        return thread;
    });

    @Scheduled(fixedDelayString = "${plm.integrations.crm.catalog-sync.poll-ms:10000}")
    void tick() {
        if (!running.compareAndSet(false, true)) return;
        executor.execute(() -> {
            try {
                runPending();
            } catch (RuntimeException failure) {
                log.warn("CRM SKU 绑定任务轮询失败，type={}", failure.getClass().getSimpleName());
            } finally {
                running.set(false);
            }
        });
    }

    @PreDestroy
    void stop() {
        executor.shutdownNow();
    }

    void runPending() {
        tasks.discover();
        if (!crm.ready()) return;
        for (int count = 0; count < 10; count++) {
            var task = tasks.claim();
            if (task == null) return;
            reconcile(task);
        }
    }

    private void reconcile(CrmSkuBindingTasks.Task task) {
        try {
            var result = delivery.bindCompletedReceipt(task.productId(), task.itemCode(), json.readTree(task.identity()),
                    task.crmTarget(), task.crmSkuId());
            if ("waiting".equals(result.get("status"))) {
                tasks.finish(task, "waiting", Objects.toString(result.get("reason"), "等待核验 CRM SKU"), null);
            } else if ("existing".equals(result.get("status")) && result.get("localSkuId") instanceof Number sku) {
                tasks.finish(task, "bound", "", sku.longValue());
            } else {
                tasks.finish(task, "pending_review", "同步回执缺少已核验的 PLM SKU", null);
            }
        } catch (BusinessException failure) {
            tasks.finish(task, "pending_review", failure.getMessage(), null);
        } catch (DuplicateKeyException failure) {
            tasks.finish(task, "pending_review", "CRM SKU 或主绑定已经关联其他 PLM 成品，请核对", null);
        } catch (JsonProcessingException failure) {
            tasks.finish(task, "pending_review", "CRM 同步台账的 SKU 身份资料无效", null);
        } catch (RuntimeException failure) {
            log.warn("CRM SKU 绑定失败，taskId={}，type={}", task.id(), failure.getClass().getSimpleName());
            tasks.finish(task, "failed", "绑定任务执行失败，PLM 将自动重试", null);
        }
    }
}
