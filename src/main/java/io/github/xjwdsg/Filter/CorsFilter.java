package io.github.xjwdsg.Filter;

import jakarta.servlet.*;
import jakarta.servlet.annotation.WebFilter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.util.List;

/**
 * 跨域过滤器（Origin 白名单化）。
 * <p>
 * 原实现 {@code Access-Control-Allow-Origin: *} 配合允许 Authorization 头，
 * 等于允许任意恶意站点携带用户 token 跨站读写接口。现改为仅放行可信前端 Origin：
 * - 白名单内的 Origin：精确回显（不用 *）+ 允许 Authorization/Content-Type
 * - 白名单外的 Origin：不返回 CORS 头 → 浏览器拦截跨域读取/预检
 * - 同源请求（无 Origin 头）不涉及 CORS，照常放行
 * </p>
 * 注意：本 Filter 由 {@code @WebFilter} 注册（Servlet 容器直接实例化，非 Spring bean），
 * 无法用 @Value 注入；此处使用常量白名单。如需配置化，可改为 Spring bean +
 * FilterRegistrationBean（并保留 asyncSupported），从 application.yaml 读取。
 */
@Slf4j
@WebFilter(urlPatterns = "/*", filterName = "CorsFilter", asyncSupported = true)
public class CorsFilter implements Filter {

    /** 允许的前端 Origin 白名单（新增前端地址时在此追加） */
    private static final List<String> ALLOWED_ORIGINS = List.of(
            "http://localhost:3000",
            "http://localhost:5173"
            //TODO:添加到配置文件里面进行处理
    );

    @Override
    public void init(FilterConfig filterConfig) throws ServletException {
        Filter.super.init(filterConfig);
        log.info("CorsFilter init, allowedOrigins={}", ALLOWED_ORIGINS);
    }

    @Override
    public void doFilter(ServletRequest servletRequest, ServletResponse servletResponse, FilterChain filterChain) throws IOException, ServletException {
        HttpServletRequest req = (HttpServletRequest) servletRequest;
        HttpServletResponse resp = (HttpServletResponse) servletResponse;
        String origin = req.getHeader("Origin");

        // 仅对白名单内的 Origin 设置跨域响应头（精确回显，不用 *）
        if (origin != null && ALLOWED_ORIGINS.contains(origin)) {
            resp.setHeader("Access-Control-Allow-Origin", origin);
            resp.setHeader("Access-Control-Allow-Methods", "GET, POST, PUT, DELETE, OPTIONS");
            resp.setHeader("Access-Control-Allow-Headers", "Authorization, Content-Type");
            resp.setHeader("Access-Control-Max-Age", "3600");
        } else if (origin != null) {
            // 非白名单 Origin：不返回 CORS 头（浏览器会拦截跨域读取/预检），留痕便于排查
            log.warn("跨域请求被拒绝(Origin不在白名单): origin={}, uri={}", origin, req.getRequestURI());
            // 在这里不能写return，不然同源部署的时候会报错
        }

        resp.setStatus(HttpServletResponse.SC_OK);
        // 预检请求：直接返回，不继续执行后续 Filter 和 Controller
        if ("OPTIONS".equalsIgnoreCase(req.getMethod())) {
            return;
        }

        // 非预检请求正常处理（同源请求无 Origin 头，不受影响）
        filterChain.doFilter(servletRequest, servletResponse);
    }
}