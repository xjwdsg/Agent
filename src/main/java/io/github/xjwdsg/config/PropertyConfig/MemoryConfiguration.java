package io.github.xjwdsg.config.PropertyConfig;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@ConfigurationProperties(prefix = "memory")
@Component
@Data
public class MemoryConfiguration {
    private String TokenCountEstimator;
    // 压缩触发阈值，单位为 token（与滑动窗口统一口径）。当窗口内消息 token 数超过该值时触发 LLM 压缩。
    private Integer CompressingTokenThreshold;
    // React 执行智能体（带工具调用）专用压缩阈值：工具循环期间消息快速累积，窗口更大（12000），
    // 阈值相应调大，避免窗口过早截断把用户任务消息挤掉导致模型死循环。未配置时回退到 CompressingTokenThreshold。
    private Integer CompressingReactAgentTokenThreshold;
    // 多智能体触发压缩的阈值
    private Integer MultiAgentCompressingTokenThreshold;
    // Code Agent 任务级记忆：明细任务轮数超过该值触发压缩（默认 10）
    private Integer CodeAgentMaxRounds;
}
