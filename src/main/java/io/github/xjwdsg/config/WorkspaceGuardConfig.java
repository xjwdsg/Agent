package io.github.xjwdsg.config;

import io.github.xjwdsg.Codex.WorkspaceGuard;
import io.github.xjwdsg.config.PropertyConfig.WorkDirectoryConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * WorkspaceGuard Bean 的定义独立于 Llmconfig。
 * 之前 WorkspaceGuard 作为 @Bean 定义在 Llmconfig 中，导致：
 *   构造 CmdTool 需要 WorkspaceGuard，而 WorkspaceGuard 又要经由 Llmconfig 的 @Bean 方法生成，
 *   但 Llmconfig 自己又字段注入了 CmdTool —— 形成 llmconfig ↔ cmdTool 的循环依赖。
 * 将其抽到独立配置类后，WorkspaceGuard 与 Llmconfig 解耦，循环即被打破。
 */
@Configuration
public class WorkspaceGuardConfig {
    @Bean
    public WorkspaceGuard workspaceGuard(WorkDirectoryConfiguration workDirectoryConfiguration) {
        return new WorkspaceGuard(workDirectoryConfiguration.getPath());
    }
}
