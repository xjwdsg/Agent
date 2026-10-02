package io.github.xjwdsg.interceptor;

import io.github.xjwdsg.Mapper.CommonMapper;
import io.github.xjwdsg.bean.ErrorCode;
import io.github.xjwdsg.utils.TokenUtil;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Component;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.ModelAndView;

import java.io.IOException;

/**
 * 全局鉴权拦截器（deny-by-default）。
 * <p>
 * 除白名单路径外，所有 Controller 请求都必须携带有效 token（Authorization 头，原始值直接传递）。
 * 校验通过后将当前登录用户 id 放入 request attribute（{@link #ATTR_CURRENT_USER_ID}），
 * Controller 一律从该 attribute 获取 userId，禁止信任客户端传入的 userId 参数（防 IDOR 越权）。
 */
@Slf4j
@Component
public class AuthInterceptor implements HandlerInterceptor {

    /** 当前登录用户 id 的 request attribute 名 */
    public static final String ATTR_CURRENT_USER_ID = "currentUserId";

    /** 无需鉴权的路径白名单（Ant 风格） */
    private static final String[] WHITELIST = {
            // 登录 / 注册 / 邮箱验证码
            "/login",
            "/register",
            "/send-email",
            // Spring 默认端点
            "/error",
            "/favicon.ico",
            // 接口文档（生产环境建议通过 profile 关闭 springdoc）
            "/swagger-ui/**",
            "/swagger-ui.html",
            "/v3/api-docs/**",
            "/webjars/**",
            // 健康检查与指标端点（供监控系统探活/采集）
            "/actuator/**"
    };

    /** jti 黑名单的 Redis key 前缀（登出/拉黑后 jti 存到此直到 token 过期） */
    public static final String JWT_BLACKLIST_PREFIX = "jwt:blacklist:";

    private final TokenUtil tokenUtil;
    private final CommonMapper commonMapper;
    private final RedisTemplate<String, String> redisTemplate;
    private final AntPathMatcher pathMatcher = new AntPathMatcher();

    public AuthInterceptor(TokenUtil tokenUtil, CommonMapper commonMapper, RedisTemplate<String, String> redisTemplate) {
        this.tokenUtil = tokenUtil;
        this.commonMapper = commonMapper;
        this.redisTemplate = redisTemplate;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {
        // OPTIONS 预检请求直接放行（CORS 响应由 CorsFilter 处理）
        if ("OPTIONS".equalsIgnoreCase(request.getMethod())) {
            return true;
        }
        // 白名单路径直接放行
        String uri = request.getRequestURI();
        for (String pattern : WHITELIST) {
            if (pathMatcher.match(pattern, uri)) {
                return true;
            }
        }
        // 非 HandlerMethod（不存在的路径等）放行，交由 Spring 统一返回 404
        if (!(handler instanceof HandlerMethod)) {
            return true;
        }
        // deny-by-default：其余请求必须携带有效 token
        String token = request.getHeader("authorization");
        if (token == null || token.isBlank()) {
            log.warn("未授权访问被拦截（缺少 token）: method={}, uri={}", request.getMethod(), uri);
            unauthorized(response, "未登录或登录已过期");
            return false;
        }
        String username = tokenUtil.getUsernameFromToken(token);
        if (username == null) {
            log.warn("未授权访问被拦截（token 无效）: method={}, uri={}", request.getMethod(), uri);
            unauthorized(response, "未登录或登录已过期");
            return false;
        }
        // jti 黑名单校验：登出/改密后的 token 立即失效（P1-24）
        String jti = tokenUtil.getJtiFromToken(token);
        if (jti != null && Boolean.TRUE.equals(redisTemplate.hasKey(JWT_BLACKLIST_PREFIX + jti))) {
            log.warn("未授权访问被拦截（token 已登出/被拉黑）: method={}, uri={}", request.getMethod(), uri);
            unauthorized(response, "登录已失效，请重新登录");
            return false;
        }
        Integer userId = commonMapper.selectIdByUsername(username);
        if (userId == null) {
            log.warn("未授权访问被拦截（用户不存在）: username={}, uri={}", username, uri);
            unauthorized(response, "用户不存在");
            return false;
        }
        // 注入当前登录用户 id，供 Controller 使用（防客户端伪造 userId）
        request.setAttribute(ATTR_CURRENT_USER_ID, userId);
        return true;
    }

    private void unauthorized(HttpServletResponse response, String message) throws IOException {
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setContentType("application/json;charset=UTF-8");
        response.getWriter().write("{\"code\":" + ErrorCode.UNAUTHORIZED.getCode() + ",\"message\":\"" + message + "\"}");
    }

    @Override
    public void postHandle(HttpServletRequest request, HttpServletResponse response, Object handler, @Nullable ModelAndView modelAndView) throws Exception {
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response, Object handler, @Nullable Exception ex) throws Exception {
    }
}
