package io.github.xjwdsg.PlanAndExecute;

import io.github.xjwdsg.Codex.SkillTool;
import io.github.xjwdsg.Mapper.ReactChatMapper;
import io.github.xjwdsg.Mapper.ReactConclusionMapper;
import io.github.xjwdsg.dto.ChatTransferData;
import io.github.xjwdsg.service.CodeTaskMemoryService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;
import reactor.core.scheduler.Schedulers;

import java.util.List;

@Component
@Slf4j
public class ReactAgentImp {
    private final ReactAgentSync reactAgent;
    private final SkillTool skillTool;
    private final CodeTaskMemoryService codeTaskMemoryService;
    private ReactChatMapper reactChatMapper;
    private ReactConclusionMapper reactConclusionMapper;
    public ReactAgentImp(ReactAgentSync reactAgent, SkillTool skillTool, CodeTaskMemoryService codeTaskMemoryService) {
        this.reactAgent = reactAgent;
        this.skillTool = skillTool;
        this.codeTaskMemoryService = codeTaskMemoryService;
    }
    public Flux<String> execute(String prompt, ChatTransferData chatTransferData,List<Long> skillId, List<String> skillPath){
        long start = System.currentTimeMillis();
        // 关键链路埋点：ReactAgent(skill 智能体)执行开始
        log.info("ReactAgent执行开始: sessionId={}, userId={}, skillId={}, promptLen={}",
                chatTransferData.getSessionId(), chatTransferData.getUserId(), skillId,
                prompt == null ? 0 : prompt.length());
        // 1) 使用本智能体(ReactAgent)自己的记忆之前，先查询同会话的历史记忆：
        //    AiService 对话历史 + Code Agent 历史任务记录 + ReactAgent 历史（与 Executor 给
        //    CodePlanner 注入的 loadHistory 方式一致），作为背景参考
        String history = codeTaskMemoryService.loadHistory(
                chatTransferData.getUserId(), chatTransferData.getSessionId());
        // 2) 按传入的 skillId 数组从 DB 批量查技能的上下文（SKILL.md 步骤 + 文件清单）
        String skillContext = skillTool.buildSkillContext(skillId, skillPath);
        // 3) 把「历史背景 + 当前技能上下文」放进系统消息(经 ReactAgentContext)，
        //    用户消息只保留用户真正输入的问题(prompt)，避免系统注入内容被当作用户输入落库/展示
        StringBuilder systemExtra = new StringBuilder();
        if (!history.isEmpty()) {
            systemExtra.append(history).append('\n');
        }
        if (!skillContext.isEmpty()) {
            systemExtra.append('\n').append(skillContext);
        }
        String extra = systemExtra.toString();
        // 4) 使用非流式工具循环执行：同步 ChatModel 会把工具结果可靠回传，避免流式 Flux 工具循环
        //    不收敛导致的死循环。在后台线程跑完后以异步 Flux 返回最终结果。
        //    同时把工具执行进度(经 ReactAgentEventBus)实时推给前端，达到"流式"效果：
        //    每步工具调用前/后推送一行进度，最后推送最终答案。
        Sinks.Many<String> sink = Sinks.many().replay().limit(500);
        return Mono.fromRunnable(() -> {
                    ReactAgentEventBus.bind(sink);
                    ReactAgentContext.setSystemExtra(extra);
                    try {
                        String answer = reactAgent.react(chatTransferData, prompt);
                        if (answer != null && !answer.isBlank()) {
                            sink.tryEmitNext(answer);
                        } else {
                            // 工具循环已结束但模型未输出最终结果（qwen3.5-flash 偶发空响应）：
                            // 此前静默 complete 会让前端"执行一半就结束且无任何提示"，
                            // 这里打告警并给用户一条兜底提示，便于定位与重试
                            log.warn("ReactAgent 执行结束但未生成最终结果, sessionId={}, prompt={}",
                                    chatTransferData.getSessionId(), prompt);
                            sink.tryEmitNext("任务执行已结束，但未生成最终结果（工具循环无更多输出）。"
                                    + "请重试，或参考上方工具执行进度检查。");
                        }
                    } catch (Exception e) {
                        log.error("ReactAgent 执行失败", e);
                        sink.tryEmitNext("执行出错: " + e.getMessage());
                    } finally {
                        ReactAgentContext.clearSystemExtra();
                        ReactAgentEventBus.unbind();
                        // 关键链路埋点：ReactAgent 执行结束 + 总耗时
                        log.info("ReactAgent执行结束: sessionId={}, 耗时={}ms",
                                chatTransferData.getSessionId(), System.currentTimeMillis() - start);
                        sink.tryEmitComplete();
                    }
                })
                .subscribeOn(Schedulers.boundedElastic())
                .thenMany(sink.asFlux());
    }


}
