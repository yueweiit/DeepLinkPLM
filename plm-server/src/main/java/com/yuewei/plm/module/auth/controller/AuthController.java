package com.yuewei.plm.module.auth.controller;

import com.yuewei.plm.common.constant.ApiConstants;
import com.yuewei.plm.common.util.RequestIdUtil;
import com.yuewei.plm.common.vo.ResponseVO;
import com.yuewei.plm.module.auth.dto.ChangePasswordDTO;
import com.yuewei.plm.module.auth.dto.LoginDTO;
import com.yuewei.plm.module.auth.service.AuthService;
import com.yuewei.plm.module.auth.service.UserLanguageService;
import com.yuewei.plm.module.auth.service.UserTimeZoneService;
import com.yuewei.plm.module.auth.vo.CurrentUserVO;
import com.yuewei.plm.module.auth.vo.LoginVO;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.time.OffsetDateTime;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
@RequestMapping(ApiConstants.API_V1_PREFIX + "/auth")
public class AuthController {

    private final AuthService authService;
    private final UserLanguageService languages;
    private final UserTimeZoneService timeZones;

    @PatchMapping("/language")
    public ResponseVO<UserLanguageService.Result> language(@Valid @RequestBody UserLanguageService.Input input,
                                                          HttpServletRequest request) {
        return ResponseVO.success(languages.save(null, input, request), RequestIdUtil.getRequestId(request), OffsetDateTime.now());
    }

    @PatchMapping("/time-zone")
    public ResponseVO<UserTimeZoneService.Result> timeZone(@Valid @RequestBody UserTimeZoneService.Input input,
                                                            HttpServletRequest request) {
        return ResponseVO.success(timeZones.save(null, input, request), RequestIdUtil.getRequestId(request), OffsetDateTime.now());
    }

    @PatchMapping("/password")
    public ResponseVO<Void> password(@Valid @RequestBody ChangePasswordDTO input, HttpServletRequest request) {
        authService.changePassword(input, request);
        return ResponseVO.success(RequestIdUtil.getRequestId(request), OffsetDateTime.now());
    }

    @PostMapping("/login")
    public ResponseVO<LoginVO> login(@Valid @RequestBody LoginDTO loginDTO, HttpServletRequest request) {
        return ResponseVO.success(authService.login(loginDTO, request), RequestIdUtil.getRequestId(request), OffsetDateTime.now());
    }

    @GetMapping("/profile")
    public ResponseVO<CurrentUserVO> profile(HttpServletRequest request) {
        return ResponseVO.success(authService.profile(), RequestIdUtil.getRequestId(request), OffsetDateTime.now());
    }

    @PostMapping("/logout")
    public ResponseVO<Void> logout(@RequestHeader("Authorization") String authorization, HttpServletRequest request) {
        authService.logout(authorization, request);
        return ResponseVO.success(RequestIdUtil.getRequestId(request), OffsetDateTime.now());
    }
}
