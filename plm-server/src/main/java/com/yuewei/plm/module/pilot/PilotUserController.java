package com.yuewei.plm.module.pilot;
import com.yuewei.plm.common.vo.ResponseVO;import com.yuewei.plm.common.util.RequestIdUtil;
import jakarta.servlet.http.HttpServletRequest;import jakarta.validation.Valid;import jakarta.validation.constraints.*;import java.time.OffsetDateTime;import lombok.RequiredArgsConstructor;import org.springframework.validation.annotation.Validated;import org.springframework.web.bind.annotation.*;
@RestController @RequiredArgsConstructor @Validated @RequestMapping("/api/v1/pilot")
public class PilotUserController {
 private final PilotAccessService access;
 private final com.yuewei.plm.module.auth.service.UserLanguageService languages;
 private final com.yuewei.plm.module.auth.service.UserTimeZoneService timeZones;
 private <T>ResponseVO<T> ok(T data,HttpServletRequest r){return ResponseVO.success(data,RequestIdUtil.getRequestId(r),OffsetDateTime.now());}
 @GetMapping("/me") public ResponseVO<?> me(HttpServletRequest r){return ok(access.userView(access.actor()),r);}
 @PatchMapping("/users/{id}/language") public ResponseVO<?> language(@PathVariable @Positive long id,@Valid @RequestBody com.yuewei.plm.module.auth.service.UserLanguageService.Input input,HttpServletRequest r){return ok(languages.save(id,input,r),r);}
 @PatchMapping("/users/{id}/time-zone") public ResponseVO<?> timeZone(@PathVariable @Positive long id,@Valid @RequestBody com.yuewei.plm.module.auth.service.UserTimeZoneService.Input input,HttpServletRequest r){return ok(timeZones.save(id,input,r),r);}
}
