package io.github.xjwdsg.PlanAndExecute;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.xjwdsg.service.CodeTaskMemoryService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;
import reactor.core.scheduler.Schedulers;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Slf4j
@Component
public class Executor {
    private final CodePlanner planner;
    private final CodeExecutor executor;
    private Concluder concluder;
    private final CodeTaskMemoryService memoryService;

    /** 线程安全的单例，避免每次解析都 new ObjectMapper */
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    /** 单次任务最大重规划次数，防止某一步反复失败导致无限循环重规划 */
    private static final int MAX_REPLAN = 3;

    /** 从单步执行结果中提取"文件写入成功: xxx"这类成功提示里的文件路径 */
    private static final Pattern FILE_CHANGE_PATTERN = Pattern.compile(
            "(?:文件写入成功|文件更新成功|文件创建成功)\\s*[:：]?\\s*([^\\s,，。；;]+)");

    public Executor(CodePlanner planner, CodeExecutor executor, Concluder concluder, CodeTaskMemoryService memoryService) {
        this.planner = planner;
        this.executor = executor;
        this.concluder = concluder;
        this.memoryService = memoryService;
    }

    public Flux<String> executeCode(Integer sessionId, Integer userId, String question) {
        Sinks.Many<String> sink = Sinks.many().unicast().onBackpressureBuffer();
        Mono.fromRunnable(() -> runPlanExecute(sessionId, userId, question, sink))
                .subscribeOn(Schedulers.boundedElastic())
                .subscribe();
        return sink.asFlux();
    }

    public void runPlanExecute(Integer sessionId, Integer userId, String question, Sinks.Many<String> sink) {
        long start = System.currentTimeMillis();
        Set<String> fileChanges = new LinkedHashSet<>();
        // 关键链路埋点：CodeAgent 任务开始
        log.info("CodeAgent任务开始: sessionId={}, userId={}, questionLen={}",
                sessionId, userId, question == null ? 0 : question.length());
        try {
            // ① 加载历史任务记忆并注入 planner（仅 planner 需要历史，单步执行器与总结器保持无状态）
            //    历史 = AiService 对话 + CodeAgent 任务记录 + ReactAgent 智能体历史
            String history = memoryService.loadHistory(userId, sessionId);
            String reactHistory = memoryService.loadReactAgentHistory(userId, sessionId);
            StringBuilder historySb = new StringBuilder();
            if (!history.isEmpty()) {
                historySb.append(history);
            }
            if (!reactHistory.isEmpty()) {
                historySb.append(reactHistory);
            }
            String planInput = historySb.length() == 0 ? question : historySb + "\n\n【当前任务】\n" + question;
            List<String> plan = parsePlan(planner.plan(planInput));
            if (plan.isEmpty()) {
                emit(sink, "error", "任务失败，请重试");
                persistTask(sessionId, userId, question, "任务失败：计划解析为空", fileChanges);
                return;
            }
            StringBuilder context = new StringBuilder();
            int replanCount = 0;
            int i = 0;
            while (i < plan.size()) {
                String step = plan.get(i);
                String stepInput = "当前步骤：" + step + "\n已完成步骤的上下文：\n" + context;
                StringBuilder result = new StringBuilder();
                // 步骤开始：通知前端新开一个"步骤 N"思考块
                Map<String, Object> stepStart = new HashMap<>();
                stepStart.put("type", "step_start");
                stepStart.put("index", i + 1);
                stepStart.put("step", step);
                sink.tryEmitNext(toJson(stepStart));
                // 该步的实时推理/工具输出 → reasoning，实时推给前端思考面板
                executor.execute(stepInput)
                        .doOnNext(chunk -> {
                            result.append(chunk);
                            emit(sink, "reasoning", chunk);
                        })
                        .blockLast();
                emit(sink, "step_end", null);

                String resultStr = result.toString();
                context.append("步骤").append(i + 1).append("结果: ").append(result).append("\n");

                // 收集本步骤改动的文件（从工具成功提示里解析路径）
                collectFileChanges(resultStr, fileChanges);

                if (isStepFailed(resultStr)) {
                    // 重规划次数达到上限则终止，避免无限循环
                    if (replanCount >= MAX_REPLAN) {
                        emit(sink, "error", "任务失败：重规划次数已达上限(" + MAX_REPLAN + "次)，请重试");
                        persistTask(sessionId, userId, question, "任务失败：重规划次数已达上限(" + MAX_REPLAN + "次)", fileChanges);
                        return;
                    }
                    replanCount++;
                    emit(sink, "status", "步骤" + (i + 1) + "执行失败，正在重新规划剩余步骤...");
                    List<String> newPlan = parsePlan(planner.plan(
                            "原任务：" + question + "\n已完成：" + context +
                                    "\n请基于已完成结果重新规划剩余步骤，只输出剩余步骤 JSON。"));
                    if (newPlan.isEmpty()) {
                        emit(sink, "error", "任务失败：重新规划失败，请重试");
                        persistTask(sessionId, userId, question, "任务失败：重新规划失败", fileChanges);
                        return;
                    }
                    // 模型只输出"剩余步骤"，因此把游标重置到新计划的第 0 步继续执行
                    // 注意：while 循环没有自动递增，必须设为 0（若设为 -1，下一次 plan.get(-1) 会越界）
                    plan = newPlan;
                    i = 0;
                } else {
                    i++;
                }
            }
            emit(sink, "status", "任务完成");

            // 最终答案 → content，同时收集完整汇报用于持久化
            StringBuilder finalAnswer = new StringBuilder();
            concluder.conclude(context.toString())
                    .doOnNext(chunk -> {
                        finalAnswer.append(chunk);
                        emit(sink, "content", chunk);
                    })
                    .blockLast();
            emit(sink, "done", null);
            // 关键链路埋点：CodeAgent 任务完成 + 总耗时
            log.info("CodeAgent任务完成: sessionId={}, 耗时={}ms", sessionId, System.currentTimeMillis() - start);

            // ② 任务结束：持久化任务级记忆（用户任务 + 最终汇报 + 文件变更）
            persistTask(sessionId, userId, question, finalAnswer.toString(), fileChanges);
        } catch (Exception e) {
            log.error("Plan-and-Execute 执行异常", e);
            emit(sink, "error", "执行异常: " + e.getMessage());
            persistTask(sessionId, userId, question, "执行异常: " + e.getMessage(), fileChanges);
        } finally {
            sink.tryEmitComplete();
        }
    }

    /** 从步骤执行结果中提取被修改的文件路径，去重收集 */
    private void collectFileChanges(String stepResult, Set<String> fileChanges) {
        if (stepResult == null || stepResult.isBlank()) {
            return;
        }
        Matcher matcher = FILE_CHANGE_PATTERN.matcher(stepResult);
        while (matcher.find()) {
            String path = matcher.group(1).trim();
            if (!path.isEmpty()) {
                fileChanges.add(path);
            }
        }
    }

    /** 持久化一次 code agent 任务记忆；失败只记录日志，不中断主流程 */
    private void persistTask(Integer sessionId, Integer userId, String question, String summary, Set<String> fileChanges) {
        try {
            memoryService.saveTask(userId, sessionId, question, summary, fileChanges);
        } catch (Exception e) {
            log.error("Code agent 任务记忆持久化失败", e);
        }
    }

    /** 统一发送结构化事件（type + content），前端按 type 分流渲染 */
    private void emit(Sinks.Many<String> sink, String type, String content) {
        Map<String, Object> event = new HashMap<>();
        event.put("type", type);
        if (content != null) {
            event.put("content", content);
        }
        sink.tryEmitNext(toJson(event));
    }

    /** 事件序列化为 JSON，失败时返回一条 error 兜底事件 */
    private String toJson(Map<String, Object> event) {
        try {
            return OBJECT_MAPPER.writeValueAsString(event);
        } catch (JsonProcessingException e) {
            log.error("序列化事件失败", e);
            return "{\"type\":\"error\",\"content\":\"序列化事件失败\"}";
        }
    }

    /** 启发式判断单步是否执行失败（后续可替换为结构化的成功/失败标记） */
    private boolean isStepFailed(String result) {
        return result.contains("失败") || result.contains("异常") || result.contains("错误");
    }

    /**
     * 解析大模型返回的计划 JSON。
     * 不做"对同一字符串盲目重试"的无意义循环，而是依次尝试不同的格式归一化策略：
     *   1) 直接解析（模型按约定输出纯 JSON 数组）
     *   2) 剥掉 ```json 代码块围栏后再解析
     *   3) 提取第一个 [ 到最后一个 ] 之间的内容（容忍模型输出前后缀文字）
     * 全部失败才返回空列表，由调用方决定重规划或终止。
     */
    private List<String> parsePlan(String plan) {
        if (plan == null || plan.isBlank()) {
            log.warn("解析计划失败: 计划内容为空");
            return new ArrayList<>(0);
        }
        String[] candidates = { plan, stripCodeFence(plan), extractJsonArray(plan) };
        for (String candidate : candidates) {
            if (candidate == null || candidate.isBlank()) {
                continue;
            }
            try {
                JsonNode json = OBJECT_MAPPER.readTree(candidate);
                if (json != null && json.isArray()) {
                    List<String> steps = new ArrayList<>(json.size());
                    for (JsonNode node : json) {
                        steps.add(node.toString());
                    }
                    return steps;
                }
                log.debug("计划不是JSON数组, 忽略该候选格式");
            } catch (JsonProcessingException e) {
                log.debug("候选格式解析失败: {}", e.getMessage());
            }
        }
        log.error("解析计划失败: {}", plan);
        return new ArrayList<>(0);
    }

    /** 去掉 markdown 代码块围栏（```json ... ```），兼容模型用代码块包裹输出的情况 */
    private String stripCodeFence(String text) {
        return text == null ? null : text.replaceAll("(?s)```(?:json)?\\s*", "").trim();
    }

    /** 提取第一个 [ 到最后一个 ] 之间的子串，容忍模型在 JSON 前后附加解释文字 */
    private String extractJsonArray(String text) {
        String s = stripCodeFence(text);
        if (s == null) {
            return null;
        }
        int start = s.indexOf('[');
        int end = s.lastIndexOf(']');
        if (start < 0 || end <= start) {
            return null;
        }
        return s.substring(start, end + 1);
    }
}
