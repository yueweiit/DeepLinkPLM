package com.yuewei.plm.module.masterdata;

import com.yuewei.plm.common.util.RequestIdUtil;
import com.yuewei.plm.common.vo.ResponseVO;
import com.yuewei.plm.module.pilot.PilotAccessService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import com.yuewei.plm.module.bom.service.SkuBomService;
import com.yuewei.plm.module.moldapplication.MoldApplicationProperties;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

@RestController @RequestMapping("/api/v1") @RequiredArgsConstructor
public class MasterDataController {
    private final MasterDataCatalogService catalog;private final MasterDataImportService imports;private final MasterDataSnapshotStore store;private final PilotAccessService access;
    private final MesBomRefreshService mesBoms;
    private final SkuBomService skuBoms;
    private final MoldApplicationProperties moldConfig;

    @GetMapping("/products/current-catalog/model-actions")
    public ResponseVO<?> modelActions(@RequestParam String productKey,HttpServletRequest r) {
        return response(catalog.modelActions(productKey,moldConfig.isEnabled()),r);
    }
    @GetMapping("/products/current-catalog/{source}/bom-edit")
    public ResponseVO<?> edit(@PathVariable String source,@RequestParam long bomId,@RequestParam long routeId,HttpServletRequest r) {
        return response(skuBoms.open(source,bomId,routeId),r);
    }
    @PutMapping("/products/current-catalog/{source}/bom-edit")
    public ResponseVO<?> save(@PathVariable String source,@Valid @RequestBody SkuBomService.Save input,HttpServletRequest r) {
        return response(skuBoms.save(source,input),r);
    }
    @PostMapping("/products/current-catalog/{source}/bom-confirm")
    public ResponseVO<?> confirm(@PathVariable String source,@RequestParam long bomId,@RequestParam long routeId,
                                 @RequestParam String revision,HttpServletRequest r) {
        skuBoms.confirm(source,bomId,routeId,revision);return response(true,r);
    }
    @GetMapping("/master-data/status") public ResponseVO<?> status(HttpServletRequest request){
        var status=new LinkedHashMap<>(catalog.status());
        status.put("mesBomRefreshEnabled",Boolean.TRUE.equals(status.get("ready")) && mesBoms.enabled());
        return response(status,request);
    }
    @PostMapping("/products/{productId}/boms/refresh-mes")
    public ResponseVO<?> refreshMesBoms(@PathVariable long productId,HttpServletRequest request){
        return response(mesBoms.refresh(productId,request),request);
    }
    @PostMapping("/products/boms/refresh-mes")
    public ResponseVO<?> refreshAllMesBoms(HttpServletRequest request) {
        return response(mesBoms.refreshAll(request),request);
    }
    @GetMapping("/master-data/snapshots") public ResponseVO<?> snapshots(HttpServletRequest request){access.requireAdministrator();return response(store.available(),request);}
    @PostMapping("/master-data/preview") public ResponseVO<?> preview(@RequestBody MasterDataImportService.PreviewRequest input,HttpServletRequest request){return response(imports.preview(input),request);}
    @PostMapping("/master-data/commit") public ResponseVO<?> commit(@RequestBody MasterDataImportService.CommitRequest input,HttpServletRequest request){return response(imports.commit(input,request),request);}
    @GetMapping("/products/current-catalog") public ResponseVO<?> skus(MasterDataCatalogService.Query query,HttpServletRequest request){return response(catalog.skus(query),request);}
    @GetMapping("/products/current-catalog/bom-products") public ResponseVO<?> bomProducts(MasterDataCatalogService.Query query,HttpServletRequest request){return response(catalog.bomProducts(query),request);}
    @GetMapping("/products/current-catalog/bom-groups") public ResponseVO<?> bomGroups(MasterDataCatalogService.Query query,@RequestParam String productKey,HttpServletRequest request){return response(catalog.bomGroups(query,productKey),request);}
    @GetMapping("/products/current-catalog/{sourceId}/bom-scope") public ResponseVO<?> scope(@PathVariable String sourceId,@RequestParam long bomId,@RequestParam long routeId,HttpServletRequest request){return response(catalog.confirmationScope(sourceId,bomId,routeId),request);}
    @GetMapping("/products/current-catalog/{sourceId}/bom-details") public ResponseVO<?> bomDetails(@PathVariable String sourceId,HttpServletRequest request){return response(catalog.bomDetails(sourceId),request);}
    @GetMapping("/products/current-catalog/options") public ResponseVO<?> options(HttpServletRequest request){return response(catalog.options(),request);}
    @GetMapping("/process-routes/current") public ResponseVO<?> processes(HttpServletRequest request){return response(catalog.processes(),request);}
    @GetMapping("/products/current-catalog/{sourceId}") public ResponseVO<?> sku(@PathVariable String sourceId,@RequestParam(defaultValue="false") boolean versions,HttpServletRequest request){return response(catalog.sku(sourceId,versions),request);}
    @GetMapping("/process-routes/{routeId}/graph") public ResponseVO<?> graph(@PathVariable long routeId,@RequestParam(defaultValue="false") boolean current,HttpServletRequest request){access.requireDomesticView();access.requirePermission("process:view");return response(catalog.graph(routeId,current),request);}
    private ResponseVO<?> response(Object result,HttpServletRequest request){return ResponseVO.success(result,RequestIdUtil.getRequestId(request),OffsetDateTime.now());}
}
