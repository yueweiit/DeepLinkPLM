package com.yuewei.plm.module.integration.mes;

import com.yuewei.plm.common.constant.ErrorCodeConstants;
import com.yuewei.plm.common.exception.BusinessException;
import com.yuewei.plm.common.util.ProductBusinessCodeGenerator;
import com.yuewei.plm.common.util.RequestIdUtil;
import com.yuewei.plm.common.vo.ResponseVO;
import jakarta.servlet.http.HttpServletRequest;
import java.time.OffsetDateTime;
import java.util.Locale;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
public class MesMoldCodeController {
    private static final Set<String> QUERY_FIELDS = Set.of("productSpecificCode", "phoneModelCode", "after", "limit");
    private final MesMoldCodeCatalog catalog;

    @GetMapping(MesOpenApiSecurityConfig.MOLD_CODES_PATH)
    public ResponseVO<MesMoldCodeCatalog.Page> list(@RequestParam MultiValueMap<String, String> query,
                                                   HttpServletRequest request) {
        for (var field : query.entrySet()) {
            if (!QUERY_FIELDS.contains(field.getKey()) || field.getValue().size() != 1
                    || field.getValue().get(0).isBlank()) {
                throw invalid("查询参数无效，请检查字段名、空值及重复参数");
            }
        }
        String productCode = query.getFirst("productSpecificCode");
        String phoneCode = query.getFirst("phoneModelCode");
        String after = query.getFirst("after");
        if (productCode != null && !productCode.matches("[A-Za-z]{2}")) throw invalid("productSpecificCode 须为两位英文字母");
        if (phoneCode != null && !phoneCode.matches("[0-9]{4}")) throw invalid("phoneModelCode 须为四位数字字符串");
        if (after != null && (!after.equals(after.strip()) || !ProductBusinessCodeGenerator.isCompleteMoldCode(after))) {
            throw invalid("after 须使用上页返回的 nextCursor");
        }
        var page = catalog.page(productCode == null ? "" : productCode.toUpperCase(Locale.ROOT),
            phoneCode == null ? "" : phoneCode, after == null ? "" : after.toUpperCase(Locale.ROOT), limit(query.getFirst("limit")));
        return ResponseVO.success(page, RequestIdUtil.getRequestId(request), OffsetDateTime.now());
    }

    private static int limit(String value) {
        if (value == null) return 100;
        if (!value.matches("[1-9][0-9]{0,2}")) throw invalid("limit 须为 1–200 的整数");
        int limit = Integer.parseInt(value);
        if (limit > 200) throw invalid("limit 须为 1–200 的整数");
        return limit;
    }

    private static BusinessException invalid(String message) {
        return new BusinessException(ErrorCodeConstants.VALIDATION_ERROR, message);
    }
}
