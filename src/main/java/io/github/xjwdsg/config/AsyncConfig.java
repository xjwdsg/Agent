package io.github.xjwdsg.config;

import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.core.task.TaskDecorator;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.web.servlet.config.annotation.AsyncSupportConfigurer;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.util.Map;

/**
 * 异步配置线程池。
 * <p>
 * 通过 {@link TaskDecorator} 实现 traceId 透传：提交任务时捕获调用线程的 MDC
 * （含 TraceIdFilter 写入的 traceId），在任务执行线程恢复，结束后清理，
 * 保证 @Async 异步链路的日志也能按 traceId 串联。
 * </p>
 */
@Slf4j
@EnableAsync
@Configuration
public class AsyncConfig implements WebMvcConfigurer {

    @Autowired
    @Qualifier("asyncExecutor")
    private AsyncTaskExecutor asyncExecutor;

    @Override
    public void configureAsyncSupport(AsyncSupportConfigurer configurer) {
        // 注入同一个容器管理的 executor，避免直接调用 @Bean 方法创建第二个实例
        configurer.setTaskExecutor(asyncExecutor);
    }

    /** 把提交线程的 MDC（traceId 等）快照带到任务执行线程 */
    static class MdcTaskDecorator implements TaskDecorator {
        static final MdcTaskDecorator INSTANCE = new MdcTaskDecorator();

        @Override
        public Runnable decorate(Runnable runnable) {
            Map<String, String> contextMap = MDC.getCopyOfContextMap();
            return () -> {
                if (contextMap != null) {
                    MDC.setContextMap(contextMap);
                }
                try {
                    runnable.run();
                } finally {
                    MDC.clear();
                }
            };
        }
    }
}
