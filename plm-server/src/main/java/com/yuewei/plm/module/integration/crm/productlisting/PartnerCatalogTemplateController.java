package com.yuewei.plm.module.integration.crm.productlisting;

import com.yuewei.plm.common.util.RequestIdUtil;
import com.yuewei.plm.common.vo.ResponseVO;
import jakarta.servlet.http.HttpServletRequest;
import java.time.OffsetDateTime;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/partner-catalog-templates")
public class PartnerCatalogTemplateController {
    private final PartnerCatalogTemplateService service;
    private ResponseVO<?> ok(Object data, HttpServletRequest request) {
        return ResponseVO.success(data, RequestIdUtil.getRequestId(request), OffsetDateTime.now());
    }
    @GetMapping public ResponseVO<?> list(@RequestParam(required=false) String supplierCode, HttpServletRequest request) {
        return ok(service.list(supplierCode), request);
    }
    @PostMapping public ResponseVO<?> save(@RequestBody Map<String,Object> input, HttpServletRequest request) {
        return ok(service.save(input), request);
    }
}
