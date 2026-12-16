package com.yuewei.plm.module.integration.crm.catalog;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuewei.plm.common.exception.BusinessException;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

@Component
@Slf4j
@RequiredArgsConstructor
class CrmCatalogWorker {
    private final CrmCatalogClient client;
    private final CrmCatalogStore store;
    private final CrmCatalogWorkflow workflow;
    private final ObjectMapper json;
    private final AtomicBoolean running = new AtomicBoolean();
    private final java.util.concurrent.ExecutorService executor = Executors.newSingleThreadExecutor(task -> {
        var thread = new Thread(task,"plm-crm-catalog");
        thread.setDaemon(true);
        return thread;
    });

    @Scheduled(fixedDelayString="${plm.integrations.crm.catalog-sync.poll-ms:10000}")
    void tick() {
        if (!client.ready() || !running.compareAndSet(false,true)) return;
        executor.execute(() -> {
            try { runPending(); }
            catch (RuntimeException failure) {
                log.warn("CRM 商品同步任务未能继续，type={}",failure.getClass().getSimpleName());
            } finally { running.set(false); }
        });
    }

    @PreDestroy void stop() { executor.shutdownNow(); }

    private void runPending() {
        for (var model : store.modelsToSync()) {
            var payload = json.createObjectNode().put("phoneId",model.phoneId()).put("revision",model.revision());
            try {
                store.enqueue(model.productId(),"model-"+model.phoneId()+"-"+model.revision(),"MODEL",payload,null);
            } catch (BusinessException busy) {
                log.debug("CRM 型号任务已排队或有待处理任务，productId={}",model.productId());
            }
        }
        for (long product : store.productsWithArrivals()) {
            try {
                store.enqueue(product,"arrival-"+java.util.UUID.randomUUID(),"MOLD_STATUS",json.createObjectNode(),null);
            } catch (BusinessException busy) {
                log.debug("CRM 实际抵墨任务等待同商品同步，productId={}",product);
            }
        }
        var job = store.claim();
        if (job == null) return;
        try {
            workflow.run(job);
        } catch (CrmSkuWriteCoordinator.Busy waiting) {
            store.waitForSkuWriter(job, waiting.getMessage());
        } catch (CrmCatalogClient.Failure failure) {
            store.fail(job,failure.getMessage(),failure.retryable());
        } catch (BusinessException needInput) {
            store.fail(job,needInput.getMessage(),false);
        } catch (RuntimeException failure) {
            log.warn("CRM 商品同步异常，jobId={}，type={}",job.id(),failure.getClass().getSimpleName());
            store.fail(job,"同步任务异常，请重试核对",true);
        }
    }
}
