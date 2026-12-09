package com.yuewei.plm.module.masterdata;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuewei.plm.common.exception.BusinessException;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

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

    MasterDataImportService.MesBomRefreshResult refresh(long productId, HttpServletRequest request) {
        var target = imports.mesBomTarget(productId);
        if (!enabled()) throw unavailable("尚未配置 MES BOM 拉取");
        return imports.refreshMesBoms(target, read(target.seriesCode()), request);
    }

    private JsonNode read(String seriesCode) {
        try {
            Path output = Files.createTempFile("plm-mes-bom-", ".json");
            try {
                var process = new ProcessBuilder("python3", exporter, "--mes-product=" + seriesCode)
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
