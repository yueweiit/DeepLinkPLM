package com.yuewei.plm.module.pilot;

import com.yuewei.plm.common.util.RequestIdUtil;
import com.yuewei.plm.common.vo.ResponseVO;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.time.OffsetDateTime;
import lombok.RequiredArgsConstructor;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;
import static com.yuewei.plm.module.pilot.ProjectPermissionService.*;

@RestController
@Validated
@RequiredArgsConstructor
@RequestMapping("/api/v1/projects/{projectId}/permissions")
class ProjectPermissionController {
    private final ProjectPermissionService service;

    @GetMapping("/members") ResponseVO<?> members(@PathVariable @Positive long projectId,HttpServletRequest request) {
        return ok(service.members(projectId),request);
    }

    @GetMapping("/member-options") ResponseVO<?> memberOptions(@PathVariable @Positive long projectId,
        @RequestParam(defaultValue="") @Size(max=128) String keyword,HttpServletRequest request) {
        return ok(service.candidateMembers(projectId,keyword),request);
    }

    @PutMapping("/members") ResponseVO<?> saveMembers(@PathVariable @Positive long projectId,
        @Valid @RequestBody MemberChange input,HttpServletRequest request) {
        return ok(service.saveMembers(projectId,input,request),request);
    }

    private <T> ResponseVO<T> ok(T data,HttpServletRequest request) {
        return ResponseVO.success(data,RequestIdUtil.getRequestId(request),OffsetDateTime.now());
    }
}
