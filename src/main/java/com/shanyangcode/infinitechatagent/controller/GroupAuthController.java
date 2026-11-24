package com.shanyangcode.infinitechatagent.controller;

import com.shanyangcode.infinitechatagent.common.BaseResponse;
import com.shanyangcode.infinitechatagent.common.ResultUtils;
import com.shanyangcode.infinitechatagent.config.GroupSecurityConfig;
import com.shanyangcode.infinitechatagent.model.dto.GroupRequests;
import com.shanyangcode.infinitechatagent.model.group.GroupModels.User;
import com.shanyangcode.infinitechatagent.service.GroupAuthService;
import com.shanyangcode.infinitechatagent.service.GroupEventHub;
import jakarta.annotation.Resource;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/auth")
public class GroupAuthController {

    @Resource
    private GroupAuthService groupAuthService;

    @Resource
    private GroupEventHub groupEventHub;

    @PostMapping("/register")
    public BaseResponse<User> register(
        @RequestBody GroupRequests.Auth body,
        HttpServletRequest request,
        HttpServletResponse response
    ) {
        User user = groupAuthService.register(body, request.getRemoteAddr());
        replaceSession(user, request, response);
        return ResultUtils.success(user);
    }

    @PostMapping("/login")
    public BaseResponse<User> login(
        @RequestBody GroupRequests.Auth body,
        HttpServletRequest request,
        HttpServletResponse response
    ) {
        User user = groupAuthService.login(body, request.getRemoteAddr());
        replaceSession(user, request, response);
        return ResultUtils.success(user);
    }

    @GetMapping("/me")
    public BaseResponse<User> me(HttpServletRequest request) {
        return ResultUtils.success((User) request.getAttribute(GroupAuthService.USER_ATTRIBUTE));
    }

    @PostMapping("/logout")
    public BaseResponse<Boolean> logout(HttpServletRequest request, HttpServletResponse response) {
        User user = (User) request.getAttribute(GroupAuthService.USER_ATTRIBUTE);
        groupAuthService.logout(GroupSecurityConfig.token(request));
        groupEventHub.disconnectUser(user.getId());
        cookie(request, response, "", 0);
        return ResultUtils.success(true);
    }

    private void replaceSession(User user, HttpServletRequest request, HttpServletResponse response) {
        groupAuthService.logout(GroupSecurityConfig.token(request));
        cookie(request, response, groupAuthService.createSession(user), GroupAuthService.SESSION_TTL);
    }

    private static void cookie(HttpServletRequest request, HttpServletResponse response, String token, long ttl) {
        response.addHeader(
            HttpHeaders.SET_COOKIE,
            ResponseCookie.from(GroupAuthService.COOKIE_NAME, token)
                .httpOnly(true)
                .secure(request.isSecure())
                .sameSite("Strict")
                .path(request.getContextPath().isEmpty() ? "/" : request.getContextPath())
                .maxAge(ttl)
                .build()
                .toString()
        );
    }
}
