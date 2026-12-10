package com.yuewei.plm.module.integration.erp.catalog;

import com.yuewei.plm.common.exception.BusinessException;
import com.yuewei.plm.module.integration.erp.catalog.ErpCatalogClient.ErpFailure;
import com.yuewei.plm.module.integration.erp.catalog.ErpCatalogPlan.Result;
import com.yuewei.plm.module.integration.erp.catalog.ErpCatalogStore.Job;
import jakarta.annotation.PreDestroy;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
@Slf4j
class ErpCatalogWorker {
    private final ErpCatalogClient client;
    private final ErpCatalogStore store;
    private final ErpCatalogWorkflow workflow;
    private final AtomicBoolean running = new AtomicBoolean();
    private final ExecutorService executor = Executors.newSingleThreadExecutor(task -> {
        var thread = new Thread(task, "plm-erp-catalog");
        thread.setDaemon(true);
        return thread;
    });

    @Scheduled(fixedDelayString = "${plm.integrations.erp.catalog-sync.poll-ms:5000}")
    void tick() {
        if (!client.enabled() || !client.configured() || !running.compareAndSet(false, true)) return;
        executor.execute(() -> {
            try {
                dispatch();
            } catch (RuntimeException failure) {
                log.warn("ERP 主数据任务未能继续 ({})", failure.getClass().getSimpleName());
            } finally {
                running.set(false);
            }
        });
    }

    @PreDestroy
    void stop() {
        executor.shutdownNow();
    }

    void dispatch() {
        if (!client.enabled() || !client.configured()) return;
        String target = client.target();
        store.expireClaims(target);
        for (int index = 0; index < 5; index++) {
            var claimed = store.claim(target);
            if (claimed.isEmpty()) return;
            var job = claimed.get();
            store.finish(job, execute(job));
        }
    }

    private Result execute(Job job) {
        try {
            return workflow.deliver(job);
        } catch (ErpFailure failure) {
            return failure.retryable() ? Result.failed(failure.getMessage()) : Result.review("", "", failure.getMessage());
        } catch (BusinessException invalid) {
            return Result.review("", "", invalid.getMessage());
        } catch (RuntimeException failure) {
            log.warn("ERP 主数据任务 {} 执行失败 ({})", job.id(), failure.getClass().getSimpleName());
            return Result.failed("PLM 同步任务执行失败，请核对后重试");
        }
    }
}
