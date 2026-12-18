package com.yuewei.plm.module.integration.crm.openapi;

import com.yuewei.plm.module.partner.CrmSampleService;
import jakarta.servlet.http.HttpServletRequest;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping(CrmOpenApiSecurityConfig.PREFIX)
@RequiredArgsConstructor
public class CrmSampleController {
    private final CrmOpenApiProperties config;
    private final CrmSampleService service;

    private String organization(HttpServletRequest request, boolean write) {
        var principal=CrmServicePrincipal.from(request);
        principal.require("crm:samples:read");
        if(write) principal.require("crm:samples:write");
        if(!config.isSamplesEnabled() || config.getSampleOrganization().isBlank()
                || !config.getSampleOrganization().equals(request.getHeader("X-CRM-Organization")))
            throw new CrmApiException(403,"FORBIDDEN","样品对接尚未启用或组织不匹配");
        return config.getSampleOrganization();
    }
    private ResponseEntity<?> ok(Object value) {
        return ResponseEntity.ok().header("Cache-Control","no-store").body(Map.of("data",value));
    }
    @GetMapping("/samples/health")
    public ResponseEntity<?> health(HttpServletRequest r) {
        organization(r,false);
        return ok(Map.of("read",true,"write",CrmServicePrincipal.from(r).scopes().contains("crm:samples:write")));
    }
    @GetMapping({"/samples","/samples/{view:loans|movements|changes|transfers}","/samples/{id:[0-9]+}"})
    public ResponseEntity<?> read(@PathVariable(required=false) String view,@PathVariable(required=false) Long id,
                                  @RequestParam Map<String,String> query,HttpServletRequest r) {
        return ok(service.read(organization(r,false),view==null?"lots":view,id,query));
    }
    @GetMapping("/samples/operations/{key}")
    public ResponseEntity<?> operation(@PathVariable String key,HttpServletRequest r) {
        return ok(service.operation(organization(r,false),key));
    }
    @PostMapping("/samples/resolve")
    public ResponseEntity<?> resolve(@RequestBody Map<String,Object> body,HttpServletRequest r) {
        return ok(service.resolve(organization(r,false),body));
    }
    @PostMapping({"/samples/{action:receipts|loans|returns|corrections|losses|reassign|withdraw-receipt|match-transfer}",
            "/samples/transfers/{transfer}/receive","/departments/sync","/customers/resolve"})
    public ResponseEntity<?> post(@PathVariable(required=false) String action,@PathVariable(required=false) Long transfer,
                                 @RequestBody Map<String,Object> body,HttpServletRequest r) {
        if(transfer!=null) {action="receive";body.put("transferId",transfer);}
        if(action==null) action=r.getRequestURI().endsWith("/departments/sync")?"departments":"customer";
        return ok(service.write(organization(r,true),r.getHeader("Idempotency-Key"),action,body));
    }
}
