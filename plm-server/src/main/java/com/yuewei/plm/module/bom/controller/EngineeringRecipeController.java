package com.yuewei.plm.module.bom.controller;

import com.yuewei.plm.common.util.RequestIdUtil;
import com.yuewei.plm.common.vo.ResponseVO;
import com.yuewei.plm.module.bom.service.EngineeringRecipeService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;
import java.time.OffsetDateTime;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/products/{product}/boms/engineering-recipes")
public class EngineeringRecipeController {
    private final EngineeringRecipeService recipes;
    private ResponseVO<EngineeringRecipeService.Receipt> response(EngineeringRecipeService.Receipt receipt,HttpServletRequest request) {
        return ResponseVO.success(receipt,RequestIdUtil.getRequestId(request),OffsetDateTime.now());
    }

    @PostMapping
    public ResponseVO<EngineeringRecipeService.Receipt> create(@PathVariable long product,@Valid @RequestBody EngineeringRecipeService.Save input,HttpServletRequest request) {
        return response(recipes.save(product,null,input,request),request);
    }

    @PutMapping("/{bom}")
    public ResponseVO<EngineeringRecipeService.Receipt> update(@PathVariable long product,@PathVariable long bom,@Valid @RequestBody EngineeringRecipeService.Save input,HttpServletRequest request) {
        return response(recipes.save(product,bom,input,request),request);
    }

    @PostMapping("/{bom}/confirm")
    public ResponseVO<EngineeringRecipeService.Receipt> confirm(@PathVariable long product,@PathVariable long bom,@Valid @RequestBody EngineeringRecipeService.Confirm input,HttpServletRequest request) {
        return response(recipes.confirm(product,bom,input),request);
    }
}
