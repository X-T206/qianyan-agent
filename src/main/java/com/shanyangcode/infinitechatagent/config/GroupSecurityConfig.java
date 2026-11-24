package com.shanyangcode.infinitechatagent.config;

import com.shanyangcode.infinitechatagent.Exception.BusinessException;
import com.shanyangcode.infinitechatagent.common.ErrorCode;
import com.shanyangcode.infinitechatagent.service.GroupAuthService;
import jakarta.annotation.Resource;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.net.URI;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
public class GroupSecurityConfig implements WebMvcConfigurer {

    @Resource
    private GroupAuthService groupAuthService;

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry
            .addInterceptor(
                new HandlerInterceptor() {
                    @Override
                    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
                        if ("OPTIONS".equals(request.getMethod())) return true;
                        response.setHeader("Cache-Control", "no-store");
                        response.setHeader("X-Content-Type-Options", "nosniff");
                        String origin = request.getHeader("Origin");
                        if (!"GET".equals(request.getMethod()) && origin != null) {
                            URI uri;
                            try {
                                uri = URI.create(origin);
                            } catch (IllegalArgumentException e) {
                                throw new BusinessException(ErrorCode.NO_AUTH_ERROR);
                            }
                            int port = uri.getPort() == -1
                                ? ("https".equals(uri.getScheme()) ? 443 : 80)
                                : uri.getPort();
                            if (
                                !request.getScheme().equals(uri.getScheme()) ||
                                !request.getServerName().equalsIgnoreCase(uri.getHost()) ||
                                port != request.getServerPort()
                            ) {
                                throw new BusinessException(ErrorCode.NO_AUTH_ERROR, "请从千言页面发起操作");
                            }
                        }
                        String path = request.getServletPath();
                        if (path.equals("/auth/login") || path.equals("/auth/register")) return true;
                        request.setAttribute(
                            GroupAuthService.USER_ATTRIBUTE,
                            groupAuthService.authenticate(token(request))
                        );
                        return true;
                    }
                }
            )
            .addPathPatterns("/auth/**", "/groups/**", "/group-tasks/**");
    }

    public static String token(HttpServletRequest request) {
        if (request.getCookies() != null) {
            for (Cookie cookie : request.getCookies()) {
                if (GroupAuthService.COOKIE_NAME.equals(cookie.getName())) return cookie.getValue();
            }
        }
        return null;
    }
}
