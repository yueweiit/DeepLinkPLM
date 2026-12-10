package com.yuewei.plm.module.integration.erp.catalog;

import com.yuewei.plm.common.util.RequestIdUtil;
import com.yuewei.plm.common.vo.ResponseVO;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.time.OffsetDateTime;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/erp-catalog-sync")
class ErpCatalogController {
    private final ErpCatalogService service;

    @GetMapping("/status")
    ResponseVO<?> status(HttpServletRequest request) {
        return response(service.status(), request);
    }

    @GetMapping("/sources")
    ResponseVO<?> sources(@RequestParam ErpCatalogSources.Kind kind, @RequestParam(defaultValue = "") String keyword,
                          @RequestParam(defaultValue = "1") int page, HttpServletRequest request) {
        return response(service.sources(kind, keyword, page), request);
    }

    @GetMapping("/groups")
    ResponseVO<?> groups(@RequestParam(defaultValue = "") String keyword, @RequestParam(required = false) String parent,
                         @RequestParam(required = false) Boolean branch, @RequestParam(defaultValue = "1") int page,
                         HttpServletRequest request) {
        return response(service.groups(keyword, parent, branch, page), request);
    }

    @PostMapping("/previews/groups")
    ResponseVO<?> previewGroup(@Valid @RequestBody ErpCatalogService.GroupSelection input, HttpServletRequest request) {
        return response(service.previewGroup(input), request);
    }

    @PostMapping("/previews/items")
    ResponseVO<?> previewItems(@Valid @RequestBody ErpCatalogService.ItemBatch input, HttpServletRequest request) {
        return response(service.previewItems(input), request);
    }

    @PostMapping("/previews/{id}/confirm")
    ResponseVO<?> confirm(@PathVariable UUID id, HttpServletRequest request) {
        return response(Map.of("submitted", service.confirm(id)), request);
    }

    @GetMapping("/jobs")
    ResponseVO<?> history(@RequestParam(defaultValue = "1") int page, HttpServletRequest request) {
        return response(service.history(page), request);
    }

    @PostMapping("/jobs/{id}/retry")
    ResponseVO<?> retry(@PathVariable long id, @RequestBody(required = false) Retry input, HttpServletRequest request) {
        service.retry(id, input != null && input.absenceConfirmed());
        return response(Map.of("queued", true), request);
    }

    record Retry(boolean absenceConfirmed) {}

    private static <T> ResponseVO<T> response(T value, HttpServletRequest request) {
        return ResponseVO.success(value, RequestIdUtil.getRequestId(request), OffsetDateTime.now());
    }
}
