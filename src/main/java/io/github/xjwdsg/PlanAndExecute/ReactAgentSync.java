package io.github.xjwdsg.PlanAndExecute;

import io.github.xjwdsg.dto.ChatTransferData;
import dev.langchain4j.service.MemoryId;
import dev.langchain4j.service.UserMessage;

/**
 * 非流式 React 执行智能体。
 * <p>
 * 使用同步 {@code ChatModel} 执行"推理-行动"工具循环，工具调用结果能可靠回传给模型，
 * 避免流式（{@code Flux<String>}）工具循环在部分模型/接入上不收敛导致死循环。
 * 方法执行完返回最终文本结果，由调用方自行决定如何流式输出。
 */
public interface ReactAgentSync {
    String react(@MemoryId ChatTransferData chatTransferData, @UserMessage String question);
}
