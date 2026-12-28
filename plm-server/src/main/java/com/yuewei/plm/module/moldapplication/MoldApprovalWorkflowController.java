package com.yuewei.plm.module.moldapplication;

import com.yuewei.plm.common.util.RequestIdUtil;
import com.yuewei.plm.common.vo.ResponseVO;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.constraints.Positive;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.time.OffsetDateTime;
import java.util.Map;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/approval-center")
public class MoldApprovalWorkflowController {
    private final MoldApprovalWorkflowService service;
    private final MoldApplicationService moldApplications;

    private ResponseVO<?> ok(Object data,HttpServletRequest request){return ResponseVO.success(data, RequestIdUtil.getRequestId(request), OffsetDateTime.now());}

    @GetMapping("/mold-workflows")
    public ResponseVO<?> list(@RequestParam(required=false) String sourceType,@RequestParam(required=false) String status,HttpServletRequest request){return ok(service.list(sourceType,status),request);}
    @GetMapping("/mold-workflows/options")
    public ResponseVO<?> options(HttpServletRequest request){return ok(service.options(),request);}
    @GetMapping("/mold-workflows/{id}")
    public ResponseVO<?> detail(@PathVariable @Positive long id,HttpServletRequest request){return ok(service.detail(id),request);}
    @PostMapping("/mold-workflows/{id}/simulate")
    public ResponseVO<?> simulate(@PathVariable @Positive long id,@RequestBody(required=false) Map<String,Object> body,HttpServletRequest request){return ok(service.simulate(id,body==null?"":java.util.Objects.toString(body.get("manufacturingLocation"),"")),request);}
    @PostMapping("/mold-workflows")
    public ResponseVO<?> create(@RequestBody Map<String,Object> body,HttpServletRequest request){return ok(service.create(body),request);}
    @PutMapping("/mold-workflows/{id}")
    public ResponseVO<?> update(@PathVariable @Positive long id,@RequestBody Map<String,Object> body,HttpServletRequest request){return ok(service.update(id,body),request);}
    @PostMapping("/mold-workflows/{id}/copy")
    public ResponseVO<?> copy(@PathVariable @Positive long id,HttpServletRequest request){return ok(service.copy(id),request);}
    @PostMapping("/mold-workflows/{id}/publish")
    public ResponseVO<?> publish(@PathVariable @Positive long id,HttpServletRequest request){return ok(service.publish(id),request);}

    @GetMapping("/mold-tasks")
    public ResponseVO<?> tasks(HttpServletRequest request){return ok(service.myTasks(),request);}
    @GetMapping("/mold-cc")
    public ResponseVO<?> cc(HttpServletRequest request){return ok(service.myCc(),request);}
    @GetMapping("/notifications")
    public ResponseVO<?> notifications(HttpServletRequest request){return ok(service.myNotifications(),request);}
    @PostMapping("/notifications/{notificationId}/retry")
    public ResponseVO<?> retryNotification(@PathVariable @Positive long notificationId,HttpServletRequest request){service.retryNotification(notificationId);return ok(Map.of("queued",true),request);}
    @PostMapping("/mold-tasks/{taskId}/decision")
    public ResponseVO<?> decide(@PathVariable @Positive long taskId,@RequestBody Map<String,Object> body,HttpServletRequest request){
        return ok(service.decide(taskId,java.util.Objects.toString(body.get("decision"),""),java.util.Objects.toString(body.get("comment"),"")),request);
    }
    @GetMapping("/mold-instances/{instanceId}")
    public ResponseVO<?> instance(@PathVariable @Positive long instanceId,HttpServletRequest request){return ok(service.instance(instanceId),request);}
    @GetMapping("/mold-applications/{applicationId}")
    public ResponseVO<?> applicationInstance(@PathVariable @Positive long applicationId,HttpServletRequest request){return ok(service.applicationInstance(applicationId),request);}
    @PostMapping("/mold-actions/{actionEventId}/retry")
    public ResponseVO<?> retryAction(@PathVariable @Positive long actionEventId,HttpServletRequest request){service.retryAction(actionEventId);return ok(Map.of("queued",true),request);}
    @PostMapping("/mold-applications/{applicationId}/submit-internal")
    public ResponseVO<?> submitInternal(@PathVariable @Positive long applicationId,HttpServletRequest request){return ok(service.submit(applicationId),request);}
}
