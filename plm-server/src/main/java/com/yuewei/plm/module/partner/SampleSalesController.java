package com.yuewei.plm.module.partner;

import com.yuewei.plm.common.vo.ResponseVO;
import com.yuewei.plm.common.util.RequestIdUtil;
import com.yuewei.plm.module.integration.crm.openapi.CrmOpenApiProperties;
import jakarta.servlet.http.HttpServletRequest;
import java.time.OffsetDateTime;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;
import static com.yuewei.plm.module.partner.PartnerValues.*;

@RestController @RequiredArgsConstructor @RequestMapping("/api/v1/sample-identities")
public class SampleSalesController {
    private final PartnerStore store;
    private final CrmSampleService service;
    private final CrmOpenApiProperties config;
    private boolean enabled(){return config.configured()&&config.isSamplesEnabled()&&!config.getSampleOrganization().isBlank()
        &&config.getScopes().containsAll(List.of("crm:samples:read","crm:samples:write"));}
    @GetMapping("/sales-departments")
    public Object departments(HttpServletRequest r){
        store.access.requireDomesticView();store.access.requirePermission("partner:view");
        var items=enabled()?store.jdbc.queryForList("select department as id,name from plm_crm_sample_department where org=? and active order by name",config.getSampleOrganization()):List.of();
        return ResponseVO.success(items,RequestIdUtil.getRequestId(r),OffsetDateTime.now());
    }
    @PostMapping("/sales-transfers")
    public Object dispatch(@RequestBody Map<String,Object> in,HttpServletRequest r){
        store.access.requireDomesticView();store.access.requirePermission("samples:write");require(enabled(),"销售样品未启用");
        in.put("actorId",store.access.actorId());in.put("actorName",store.access.actor().displayName());
        var result=service.write(config.getSampleOrganization(),"plm-"+required(in.get("requestId"),"提交编号"),"dispatch",in);
        return ResponseVO.success(result,RequestIdUtil.getRequestId(r),OffsetDateTime.now());
    }
}
