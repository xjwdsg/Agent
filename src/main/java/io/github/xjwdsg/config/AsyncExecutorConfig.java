package io.github.xjwdsg.config;

import io.github.xjwdsg.config.AsyncConfig.MdcTaskDecorator;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

/**
 * asyncExecutor 线程池 Bean 的定义类（独立于 AsyncConfig）。
 * <p>
 * 之前该 @Bean 定义在 AsyncConfig 内部，而 AsyncConfig 又字段注入了同名 Bean，
 * 导致 asyncConfig 自我循环依赖（asyncConfig ↔ asyncExecutor）。
 * 将其抽到独立配置类后，@Bean 不再与注入方同处一个配置类，循环即被打破。
 * <p>
 * Bean 名保持 "asyncExecutor"，被 DocumentService 的 @Async("asyncExecutor") 引用，不可改名。
 */
@Configuration
public class AsyncExecutorConfig {

    @Bean("asyncExecutor")
    public ThreadPoolTaskExecutor asyncExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        int cpuCores = Runtime.getRuntime().availableProcessors();
        executor.setCorePoolSize(cpuCores);
        executor.setMaxPoolSize(cpuCores * 2);
        executor.setQueueCapacity(100);
        executor.setKeepAliveSeconds(60);
        executor.setThreadNamePrefix("task-");
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(60);
        // traceId 透传：提交线程的 MDC 快照在任务执行线程恢复
        executor.setTaskDecorator(MdcTaskDecorator.INSTANCE);
        return executor;
    }
}
