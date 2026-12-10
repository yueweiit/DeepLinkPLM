package com.yuewei.plm.module.process.controller;

import com.yuewei.plm.common.util.RequestIdUtil;
import com.yuewei.plm.common.vo.ResponseVO;
import com.yuewei.plm.module.process.dto.ProcessRouteSaveDTO;
import com.yuewei.plm.module.process.service.EngineeringRouteLibrary;
import com.fasterxml.jackson.core.JsonProcessingException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;
import java.util.List;
import java.time.OffsetDateTime;

@RestController @RequiredArgsConstructor @RequestMapping("/api/v1")
public class EngineeringRouteLibraryController {
    private final EngineeringRouteLibrary library;
    public record Publish(@NotBlank @Size(max=120) String name,@NotBlank String revision) {}
    private <T> ResponseVO<T> result(T value,HttpServletRequest r) {
        return ResponseVO.success(value,RequestIdUtil.getRequestId(r),OffsetDateTime.now());
    }
    @GetMapping("/process-library/products")
    public ResponseVO<List<EngineeringRouteLibrary.ProductRoute>> products(HttpServletRequest r) {return result(library.products(),r);}
    @GetMapping("/process-library")
    public ResponseVO<List<EngineeringRouteLibrary.Entry>> list(HttpServletRequest r) {return result(library.list(),r);}
    @GetMapping("/process-library/{id}")
    public ResponseVO<ProcessRouteSaveDTO> read(@PathVariable long id,HttpServletRequest r) throws JsonProcessingException {return result(library.read(id),r);}
    @PostMapping("/process-routes/{id}/common-template")
    public ResponseVO<EngineeringRouteLibrary.Entry> publish(@PathVariable long id,@Valid @RequestBody Publish input,HttpServletRequest r) throws JsonProcessingException {
        return result(library.publish(id,input.name(),input.revision()),r);
    }
}
