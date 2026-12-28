package com.yuewei.plm.module.notification;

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
public class SystemNotificationController {
    private final SystemNotificationService notifications;

    private ResponseVO<?> ok(Object data, HttpServletRequest request) {
        return ResponseVO.success(data, RequestIdUtil.getRequestId(request), OffsetDateTime.now());
    }

    @GetMapping("/api/v1/system/notifications/settings")
    public ResponseVO<?> settings(HttpServletRequest request) {
        return ok(notifications.settings(), request);
    }

    @PutMapping("/api/v1/system/notifications/settings")
    public ResponseVO<?> save(@RequestBody Map<String, Object> body, HttpServletRequest request) {
        return ok(notifications.saveSettings(body), request);
    }

    @PostMapping("/api/v1/system/notifications/dingtalk/test-private")
    public ResponseVO<?> testPrivate(@RequestBody Map<String, Object> body, HttpServletRequest request) {
        return ok(notifications.testPrivate(number(body.get("userId"))), request);
    }

    @PostMapping("/api/v1/system/notifications/dingtalk/groups/{groupId}/test")
    public ResponseVO<?> testGroup(@PathVariable @Positive long groupId, @RequestBody(required = false) Map<String, Object> body,
                                   HttpServletRequest request) {
        return ok(notifications.testGroup(groupId, body == null ? Map.of() : body), request);
    }

    @GetMapping("/api/v1/system/notifications/deliveries")
    public ResponseVO<?> deliveries(HttpServletRequest request) {
        return ok(notifications.deliveries(), request);
    }

    @PostMapping("/api/v1/system/notifications/deliveries/{notificationId}/retry")
    public ResponseVO<?> retry(@PathVariable @Positive long notificationId, HttpServletRequest request) {
        notifications.retry(notificationId);
        return ok(Map.of("queued", true), request);
    }

    @GetMapping("/api/v1/notifications")
    public ResponseVO<?> inbox(HttpServletRequest request) {
        return ok(notifications.inbox(), request);
    }

    @GetMapping("/api/v1/notifications/unread-count")
    public ResponseVO<?> unreadCount(HttpServletRequest request) {
        return ok(notifications.unreadCount(), request);
    }

    @PostMapping("/api/v1/notifications/{notificationId}/read")
    public ResponseVO<?> markRead(@PathVariable @Positive long notificationId, HttpServletRequest request) {
        notifications.markRead(notificationId);
        return ok(Map.of("read", true), request);
    }

    private static long number(Object value) {
        return value instanceof Number number ? number.longValue() : Long.parseLong(String.valueOf(value));
    }
}
