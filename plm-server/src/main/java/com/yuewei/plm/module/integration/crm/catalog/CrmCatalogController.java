package com.yuewei.plm.module.integration.crm.catalog;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yuewei.plm.common.util.RequestIdUtil;
import com.yuewei.plm.common.vo.ResponseVO;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.OffsetDateTime;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/crm-product-sync/{context}")
public class CrmCatalogController {
    private final CrmCatalogService service;

    @GetMapping public ResponseVO<?> options(@PathVariable long context, HttpServletRequest request) {
        return ok(service.options(context),request);
    }
    @GetMapping("/status") public ResponseVO<?> status(@PathVariable long context, HttpServletRequest request) {
        return ok(service.status(context),request);
    }
    @PostMapping("/sku-binding-tasks/{taskId}/retry")
    public ResponseVO<?> retrySkuBinding(@PathVariable long context, @PathVariable long taskId,
                                          HttpServletRequest request) {
        return ok(service.retrySkuBinding(context, taskId), request);
    }
    @GetMapping("/sku-pairing")
    public ResponseVO<?> pairingOptions(@PathVariable long context, HttpServletRequest request) {
        return ok(service.pairingOptions(context), request);
    }
    @GetMapping("/sku-pairing/status")
    public ResponseVO<?> pairingStatus(@PathVariable long context, @RequestParam(defaultValue="0") long jobId,
                                       HttpServletRequest request) {
        return ok(service.pairingStatus(context, jobId), request);
    }
    @PostMapping("/sku-pairing/preview")
    public ResponseVO<?> previewPairing(@PathVariable long context, @RequestBody CrmSkuPairing.Preview input,
                                        HttpServletRequest request) {
        return ok(service.previewPairing(context, input), request);
    }
    @PostMapping("/sku-pairing")
    public ResponseVO<?> confirmPairing(@PathVariable long context, @RequestBody CrmSkuPairing.Submission input,
                                        HttpServletRequest request) {
        return ok(service.confirmPairing(context, input), request);
    }
    @GetMapping("/catalog") public ResponseVO<?> catalog(@PathVariable long context, HttpServletRequest request) {
        return ok(service.dictionaries(context),request);
    }
    @GetMapping("/product-candidates")
    public ResponseVO<?> products(@PathVariable long context, @RequestParam(defaultValue="") String keyword,
                                  @RequestParam(defaultValue="1") int page, HttpServletRequest request) {
        return ok(service.candidates(context,keyword,page),request);
    }
    @GetMapping("/sku-candidates")
    public ResponseVO<?> skus(@PathVariable long context, @RequestParam String seriesId, HttpServletRequest request) {
        return ok(service.skuCandidates(context,seriesId),request);
    }
    @PostMapping("/jobs")
    public ResponseVO<?> submit(@PathVariable long context, @RequestBody ObjectNode input, HttpServletRequest request) {
        return ok(service.submit(context,input),request);
    }
    @PostMapping("/jobs/{jobId}/retry")
    public ResponseVO<?> retry(@PathVariable long context, @PathVariable long jobId, HttpServletRequest request) {
        return ok(service.retry(context,jobId),request);
    }
    public record ConfirmSkuAbsence(long skuId, boolean previousWriteEnded) {}

    @PostMapping("/sku-write/confirm-absence")
    public ResponseVO<?> confirmSkuAbsence(@PathVariable long context, @RequestBody ConfirmSkuAbsence input,
                                           HttpServletRequest request) {
        return ok(service.confirmSkuAbsent(context, input.skuId(), input.previousWriteEnded()), request);
    }
    private ResponseVO<?> ok(Object data,HttpServletRequest request) {
        return ResponseVO.success(data,RequestIdUtil.getRequestId(request),OffsetDateTime.now());
    }
}
