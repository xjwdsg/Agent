package io.github.xjwdsg.config;

import io.github.xjwdsg.interceptor.AuthInterceptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
public class WebConfig implements WebMvcConfigurer {

    @Autowired
    private AuthInterceptor authInterceptor;

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        // deny-by-default：白名单逻辑在 AuthInterceptor 内部维护
        registry.addInterceptor(authInterceptor).addPathPatterns("/**");
    }

}
