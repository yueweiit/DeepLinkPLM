package com.yuewei.plm.module.masterdata;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuewei.plm.common.exception.BusinessException;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.concurrent.TimeUnit;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionException;

@Slf4j
@Service
@RequiredArgsConstructor
class MesBomRefreshService {
    private final MasterDataImportService imports;
    private final ObjectMapper json;
    @Value("${APP_MES_BOM_EXPORTER:}")
    private String exporter;

    boolean enabled() {
        return !exporter.isBlank() && Files.isRegularFile(Path.of(exporter));
    }

    record ProductResult(long productId, String productName, String seriesCode,
                         MasterDataImportService.MesBomRefreshResult result, String error) {}

    MasterDataImportService.MesBomRefreshResult refresh(long productId, HttpServletRequest request) {
        var actor = imports.requireMesBomMaintenance();
        var sources = imports.mesBomSources(productId);
        MasterDataSnapshot.require(sources.size()==1, "该产品尚未对齐 MES 主档");
        var target = imports.mesBomTarget(sources.get(0), actor, new HashMap<>());
        return imports.refreshMesBoms(target, read("--mes-product=" + target.seriesCode()), false, request);
    }

    List<ProductResult> refreshAll(HttpServletRequest request) {
        var actor = imports.requireMesBomMaintenance();
        var sources = imports.mesBomSources(null);
        if (sources.isEmpty()) return List.of();
        var codes = sources.stream().filter(MasterDataImportService.MesBomSource::aligned)
            .map(MasterDataImportService.MesBomSource::seriesCode).distinct().toList();
        var capture = codes.isEmpty() ? json.createObjectNode() : read("--mes-batch=" + json.valueToTree(codes));
        if (!codes.isEmpty() && (!capture.path("products").isObject() || !capture.path("capturedAt").isTextual()))
            throw unavailable("MES 返回的批量结果不完整，请重试");

        var baselines = new HashMap<String, MasterDataSnapshotStore.Loaded>();
        var results = new ArrayList<ProductResult>();
        for (var source : sources) {
            MasterDataImportService.MesBomRefreshResult result = null;
            String error = null;
            try {
                var target = imports.mesBomTarget(source, actor, baselines);
                var mes = capture.path("products").path(source.seriesCode());
                MasterDataSnapshot.require(mes.isObject(), "MES 未返回该产品的完整数据，请重试");
                var partition = json.createObjectNode().put("capturedAt", capture.get("capturedAt").textValue());
                partition.set("mes", mes);
                // Each proxy call commits independently. A rejected recipe cannot roll back a different product.
                result = imports.refreshMesBoms(target, partition, true, request);
            } catch (BusinessException rejected) {
                error = rejected.getMessage();
            } catch (DataAccessException | TransactionException failed) {
                log.error("MES BOM refresh failed for product {}", source.productId(), failed);
                error = "保存 MES BOM 失败，请重试";
            }
            results.add(new ProductResult(source.productId(),source.name(),source.seriesCode(),result,error));
        }
        return results;
    }

    private JsonNode read(String option) {
        if (!enabled()) throw unavailable("尚未配置 MES BOM 拉取");
        try {
            Path output = Files.createTempFile("plm-mes-bom-", ".json");
            try {
                var process = new ProcessBuilder("python3", exporter, option)
                    .redirectOutput(output.toFile()).redirectError(ProcessBuilder.Redirect.DISCARD).start();
                try {
                    if (!process.waitFor(50, TimeUnit.SECONDS)) throw unavailable("MES 取数超时，请重试");
                    if (process.exitValue()!=0 || Files.size(output)>32*1024*1024) throw unavailable("MES 取数失败，请重试");
                    return json.readerFor(JsonNode.class).with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).readValue(output.toFile());
                } finally {
                    if (process.isAlive()) process.destroyForcibly();
                }
            } finally {
                Files.deleteIfExists(output);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw unavailable("MES 取数中断，请重试");
        } catch (IOException e) {
            throw unavailable("MES BOM 读取失败，请重试");
        }
    }

    private BusinessException unavailable(String message) {
        return new BusinessException(50301,message);
    }
}
