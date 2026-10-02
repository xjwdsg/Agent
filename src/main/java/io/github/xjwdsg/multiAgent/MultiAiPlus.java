package io.github.xjwdsg.multiAgent;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.junrar.unpack.decode.Compress;
import io.github.xjwdsg.Mapper.CommonMapper;
import io.github.xjwdsg.Mapper.MemoryCacheMapper;
import io.github.xjwdsg.Mapper.MultiAgentChatMapper;
import io.github.xjwdsg.Mapper.MultiAgentSessionMapper;
import io.github.xjwdsg.config.PropertyConfig.MemoryConfiguration;
import io.github.xjwdsg.dto.MemoryCache;
import io.github.xjwdsg.dto.MultiAgentChat;
import io.github.xjwdsg.dto.MultiAgentSession;
import io.github.xjwdsg.multiAgent.agent.*;
import dev.langchain4j.model.TokenCountEstimator;
import dev.langchain4j.model.openai.OpenAiChatModel;
import dev.langchain4j.model.openai.OpenAiTokenCountEstimator;
import dev.langchain4j.service.AiServices;
import dev.langchain4j.service.SystemMessage;
import dev.langchain4j.service.V;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.lang.reflect.Array;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/*
 * 多智能体对话编排器（混合控制器方案）。
 * 由外部传入一个 ArrayList<Integer>，表示本轮参与对话的 agent 编号（见 AgentRole：0~7）。
 * 编排器据此解析出对应的 agent Bean，按"规则引擎 + AI 协调器"混合决策进行多轮讨论。
 * 当 AI 协调器返回 stop 决策（结构化 JSON）或达到最大轮次时结束，并输出总结。
 */
@Slf4j
@Component
public class MultiAiPlus {

    /**
     * 角色编号 -> 该 agent 的对话函数（接收历史拼接后的 prompt，返回流式响应）
     */
    private final Map<Integer, Function<String, Flux<String>>> agentChat = new HashMap<>();
    /**
     * 角色编号 -> 角色中文名
     */
    private final Map<Integer, String> agentName = new HashMap<>();

    private final AiCoordinator aiCoordinator;
    private final HybridController hybridController = new HybridController();
    private final CommonMapper commonMapper;
    private MultiAgentSessionMapper multiAgentSessionMapper;
    private MultiAgentChatMapper multiAgentChatMapper;
    private MemoryConfiguration memoryConfiguration;
    private TokenCountEstimator tokenCountEstimator;
    private Compressor compressor;
    private MemoryCacheMapper memoryCacheMapper;
    private static final ObjectMapper objectMapper = new ObjectMapper();

    public MultiAiPlus(OpenAiChatModel openAiChatModel,
                       ProductManager productManager,
                       ProductOperator productOperator,
                       BussinessAnalyzor bussinessAnalyzor,
                       Uer uer,
                       FrontEngineer frontEngineer,
                       Backend backend,
                       Qa qa,
                       Security security, CommonMapper commonMapper, MultiAgentSessionMapper multiAgentSessionMapper, MultiAgentChatMapper multiAgentChatMapper
            , MemoryConfiguration memoryConfiguration
            , Compressor compressor
            , MemoryCacheMapper memoryCacheMapper) {
        // 顺序: 业务方→产品经理→用户研究员→后端→前端→安全→质量保障→产品运营
        register(0, bussinessAnalyzor::chat, AgentRole.BUSINESS_ANALYZOR.getRoleName());
        register(1, productManager::chat, AgentRole.PRODUCT_MANAGER.getRoleName());
        register(2, uer::chat, AgentRole.USER_RESEARCHER.getRoleName());
        register(3, backend::chat, AgentRole.BACKEND_ENGINEER.getRoleName());
        register(4, frontEngineer::chat, AgentRole.FRONTEND_ENGINEER.getRoleName());
        register(5, security::chat, AgentRole.SECURITY.getRoleName());
        register(6, qa::chat, AgentRole.QA.getRoleName());
        register(7, productOperator::chat, AgentRole.PRODUCT_OPERATOR.getRoleName());
        this.commonMapper = commonMapper;
        this.multiAgentSessionMapper = multiAgentSessionMapper;
        this.multiAgentChatMapper = multiAgentChatMapper;
        this.memoryConfiguration = memoryConfiguration;
        // AI 协调器：负责在复杂情况下判断是否收束讨论
        this.aiCoordinator = AiServices.builder(AiCoordinator.class)
                .chatModel(openAiChatModel)
                .build();
        this.compressor = compressor;
        this.memoryCacheMapper = memoryCacheMapper;
        this.tokenCountEstimator = new OpenAiTokenCountEstimator(memoryConfiguration.getTokenCountEstimator());
    }

    private void register(int code, Function<String, Flux<String>> chatFn, String name) {
        agentChat.put(code, chatFn);
        agentName.put(code, name);
    }

    public final int MAX_ROUND = 15;

    /**
     * 启动一轮多智能体对话（回调式，保留向后兼容）。
     *
     * @param participantCodes 参与对话的 agent 编号列表（对应 AgentRole 的 0~7）
     * @param question         用户初始问题
     * @param onMessage        每个 agent 发言时的回调：(角色名, 发言内容)
     */
//    public void chat(List<Integer> participantCodes, String question, BiConsumer<String, String> onMessage) {
//        chatReactive(participantCodes, question,username)
//                .doOnNext(msg -> {
//                    // 格式: "【角色名】内容"，需要拆回去给回调
//                    int idx = msg.indexOf("】");
//                    if (idx > 0 && msg.startsWith("【")) {
//                        String role = msg.substring(1, idx);
//                        String content = msg.substring(idx + 1);
//                        onMessage.accept(role, content);
//                    } else {
//                        onMessage.accept("系统", msg);
//                    }
//                })
//                .blockLast(); // 阻塞等待所有发言完成（保持旧调用方的同步语义）
//    }

    /**
     * 响应式多智能体对话（推荐用于 SSE 推流）。
     * 每轮 agent 发言作为 Flux 中的一个独立元素发射，天然保证各元素间存在异步边界，避免 Netty 缓冲合并。
     *
     * @param participantCodes 参与对话的 agent 编号列表
     * @param question         用户初始问题
     * @return 每轮发言的 Flux，格式为 "【角色名】发言内容"
     */
    public Flux<String> chatReactive(List<Integer> participantCodes, String question, int userId, Integer sessionId) {
        // 1. 按编号升序排列，确保小号先发言
        List<Integer> sortedCodes = new ArrayList<>(participantCodes);
        Collections.sort(sortedCodes);
        List<Function<String, Flux<String>>> participants = new ArrayList<>();
        List<String> names = new ArrayList<>();
        for (Integer code : sortedCodes) {
            Function<String, Flux<String>> fn = agentChat.get(code);
            if (fn == null) {
                log.warn("忽略未知的角色编号: {}", code);
                continue;
            }
            participants.add(fn);
            names.add(agentName.get(code));
        }
        if (participants.isEmpty()) {
            return Flux.just("【系统】未指定任何有效参与角色");
        }

        // 2. 初始化对话历史
        LambdaQueryWrapper<MultiAgentSession> queryWrapper = new LambdaQueryWrapper<>();
        queryWrapper.eq(MultiAgentSession::getUserId, userId).eq(MultiAgentSession::getSessionId, sessionId);
        List<MultiAgentSession> sessions = multiAgentSessionMapper.selectList(queryWrapper);
        StringBuilder temp = new StringBuilder();
        for (Integer code : sortedCodes) {
            temp.append(code).append(",");
        }
        temp.deleteCharAt(temp.length() - 1);
        ArrayList<MessageDemo> messageDemos = new ArrayList<>();
        if (sessions.isEmpty()) {
            MultiAgentSession session = MultiAgentSession.builder().userId(userId).sessionId(sessionId).title(question).agentId(temp.toString()).build();
            multiAgentSessionMapper.insert(session);
        } else {
            handleMemory(userId, sessionId, messageDemos);
        }
        messageDemos.add(new MessageDemo(question, "用户"));
//        -1表示的是用户的消息
        MultiAgentChat chat = MultiAgentChat.builder().sessionId(sessionId).userId(userId).role(-1).content(question).build();
        multiAgentChatMapper.insert(chat);
        // 3. 使用 Mono.defer 递归，每轮都是一个独立的 Mono，保证异步边界
        return roundFlux(participants, names, sortedCodes, messageDemos, -1, 1, userId, sessionId);
    }

    public void handleMemory(int userId, int sessionId, ArrayList<MessageDemo> messageDemo) {
        QueryWrapper<MemoryCache> queryWrapper = new QueryWrapper<>();
        queryWrapper.eq("session_id", sessionId).eq("user_id", userId);
        MemoryCache cache = memoryCacheMapper.selectOne(queryWrapper);
        if (cache != null){
            messageDemo.add(new MessageDemo(cache.getContent(),"系统总结"));
            LambdaQueryWrapper<MultiAgentChat> lambdaQueryWrapper = new LambdaQueryWrapper<>();
            lambdaQueryWrapper.eq(MultiAgentChat::getUserId,userId).eq(MultiAgentChat::getSessionId,sessionId).gt(MultiAgentChat::getCreateTime,cache.getDateTime());
            List<MultiAgentChat> chats = multiAgentChatMapper.selectList(lambdaQueryWrapper);
            for (MultiAgentChat chat : chats) {
                String roleName = agentName.get(chat.getRole());
                messageDemo.add(new MessageDemo(chat.getContent(),roleName));
            }
        }else {
            LambdaQueryWrapper<MultiAgentChat> lambdaQueryWrapper = new LambdaQueryWrapper<>();
            lambdaQueryWrapper.eq(MultiAgentChat::getUserId,userId).eq(MultiAgentChat::getSessionId,sessionId);
            List<MultiAgentChat> chats = multiAgentChatMapper.selectList(lambdaQueryWrapper);
            for (MultiAgentChat chat : chats) {
                String roleName = agentName.get(chat.getRole());
                messageDemo.add(new MessageDemo(chat.getContent(),roleName));
            }
        }
    }

    /**
     * 递归执行单轮讨论。
     * 使用 Mono.defer 包裹每轮逻辑，确保每次订阅都是一次新的异步执行，
     * 避免所有 sink.next 在同一个同步调用栈中触发。
     */
    private Flux<String> roundFlux(List<Function<String, Flux<String>>> participants,
                                   List<String> names,
                                   List<Integer> codes,
                                   List<MessageDemo> messageDemos,
                                   int prevSpeaker,
                                   int round, int id, int sessionId) {
        // 达到最大轮次：强制收尾（走只允许生成总结的 summarizeOnly，避免把 CONTINUE 当总结发出去）
        if (round >= MAX_ROUND) {
            String summary = safeSummarize(messageDemos);
            persistSummary(sessionId, id, summary);
            return Flux.just("【总结】" + summary);
        }
        return Mono.fromCallable(() -> hybridController.decideNextStep(messageDemos, aiCoordinator, round))
                .subscribeOn(Schedulers.boundedElastic())
                .flatMapMany(decision -> {
                    boolean stop = "stop".equals(decision.getAction());
                    // 未完成完整一轮时，忽略任何 stop 决策，强制继续
                    if (stop && round <= participants.size()) {
                        log.info("尚未完成完整一轮（第{}轮/共{}人），忽略停止继续", round, participants.size());
                        stop = false;
                    }
                    if (stop) {
                        String summary = decision.getSummary();
                        if (summary == null || summary.isBlank()) {
                            summary = safeSummarize(messageDemos);
                        }
                        persistSummary(sessionId, id, summary);
                        // 只记录长度，不落盘完整总结内容（隐私 + 日志体积）
                        log.info("多智能体讨论结束: 总结长度={}", summary.length());
                        return Flux.just("【总结】" + summary);
                    }
                    // 按编号升序选择下一个发言者，小的先发言，一轮结束后从头循环
                    final int speakerIdx = (prevSpeaker + 1) % participants.size();
                    String prompt = buildPrompt(names.get(speakerIdx), messageDemos);
                    // 调用 agent 获取流式响应，collectList 汇总后作为单条消息发射
                    return participants.get(speakerIdx).apply(prompt)
                            .collectList()
                            .flatMapMany(chunks -> {
                                String answer = String.join("", chunks);
                                int countInText = tokenCountEstimator.estimateTokenCountInText(prompt);
                                if (countInText > memoryConfiguration.getMultiAgentCompressingTokenThreshold()) {
                                    String compress = compressor.compress(prompt);
                                    LambdaQueryWrapper<MemoryCache> queryWrapper = new LambdaQueryWrapper<>();
                                    queryWrapper.eq(MemoryCache::getUserId,id).eq(MemoryCache::getSessionId,sessionId);
                                    MemoryCache cache = memoryCacheMapper.selectOne(queryWrapper);
                                    if(cache != null){
                                        cache.setContent(compress);
                                        cache.setDateTime(LocalDateTime.now());
                                        memoryCacheMapper.updateById(cache);
                                        messageDemos.clear();
                                        messageDemos.add(new MessageDemo(compress, "系统总结"));
                                    }else {
                                        MemoryCache memoryCache = MemoryCache.builder().userId(id).sessionId(sessionId).content(compress).dateTime(LocalDateTime.now()).build();
                                        memoryCacheMapper.insert(memoryCache);
                                        messageDemos.clear();
                                        messageDemos.add(new MessageDemo(compress, "系统总结"));
                                    }
                                }
                                messageDemos.add(new MessageDemo(answer, names.get(speakerIdx)));
                                int realCode = codes.get(speakerIdx);
                                MultiAgentChat chat = MultiAgentChat.builder().sessionId(sessionId).userId(id).role(realCode).content(answer).createTime(LocalDateTime.now()).build();
                                multiAgentChatMapper.insert(chat);
                                // 只记录发言长度，不落盘完整发言内容（隐私 + 日志体积）
                                log.info("{} 发言完成: 长度={}", names.get(speakerIdx), answer.length());
                                return Flux.just("【" + names.get(speakerIdx) + "】" + answer)
                                        .concatWith(roundFlux(participants, names, codes, messageDemos, speakerIdx, round + 1, id, sessionId));
                            });
                });
    }

    /**
     * 将当前讨论历史 + 当前发言角色，拼接为传给 agent 的 prompt
     */
    private String buildPrompt(String currentRoleName, List<MessageDemo> messageDemos) {
        StringBuilder sb = new StringBuilder();
        sb.append("以下是目前多智能体讨论的历史记录（每行 role 表示发言角色，message 表示发言内容）：\n");
        for (MessageDemo m : messageDemos) {
            sb.append(m.getRole()).append(": ").append(m.getMessage()).append("\n");
        }
        sb.append("\n现在轮到【").append(currentRoleName)
                .append("】发言，请基于上述讨论，以你的角色视角发表下一轮观点，并尽可能向统一结论收敛、简洁。");
        return sb.toString();
    }

    // ============================ 决策解析与收尾 ============================

    /**
     * 结构化决策：action ∈ stop / continue / change_speaker（替代原先的 BREAK 魔法串协议）
     */
    public static class Decision {
        private final String action;
        private final String summary;

        Decision(String action, String summary) {
            this.action = action;
            this.summary = summary;
        }

        public String getAction() {
            return action;
        }

        public String getSummary() {
            return summary;
        }

        static Decision goOn() {
            return new Decision("continue", null);
        }

        static Decision switchSpeaker() {
            return new Decision("change_speaker", null);
        }
    }

    /**
     * 把协调器返回的文本解析为 Decision。
     * 兼容模型偶尔在 JSON 前后夹带说明文字 / Markdown 代码块的情况（截取首尾花括号）。
     * 任何解析失败 / action 非法 / stop 但 summary 为空，一律安全回退为 continue，绝不中断讨论。
     */
    private static Decision parseDecision(String raw) {
        if (raw == null || raw.isBlank()) {
            return Decision.goOn();
        }
        String text = raw.trim();
        int start = text.indexOf('{');
        int end = text.lastIndexOf('}');
        if (start >= 0 && end > start) {
            text = text.substring(start, end + 1);
        }
        try {
            JsonNode node = objectMapper.readTree(text);
            String action = node.path("action").asText("").trim();
            if (!"stop".equals(action) && !"change_speaker".equals(action)) {
                action = "continue";
            }
            String summary = node.hasNonNull("summary") ? node.path("summary").asText("") : "";
            if ("stop".equals(action) && (summary == null || summary.isBlank())) {
                log.warn("协调器返回 stop 但 summary 为空，按 continue 处理");
                return Decision.goOn();
            }
            return new Decision(action, summary == null ? null : summary.trim());
        } catch (Exception e) {
            log.warn("协调器决策解析失败({})，本轮按 continue 处理: {}", raw, e.getMessage());
            return Decision.goOn();
        }
    }

    /**
     * 生成最终总结（兜底路径）：summarizeOnly 只允许输出总结正文；任何失败都给固定文案，避免中断 SSE 流
     */
    private String safeSummarize(List<MessageDemo> messageDemos) {
        try {
            String s = aiCoordinator.summarizeOnly(messageDemos);
            return (s == null || s.isBlank()) ? "讨论已结束，未能生成总结。" : s.trim();
        } catch (Exception e) {
            log.error("生成最终总结失败，使用兜底文案", e);
            return "讨论已达到轮次上限，请开启新一轮对话继续。";
        }
    }

    /**
     * 落库最终总结（role=9）。summary 已保证不含任何控制标记，可直接作为历史记忆复用。
     */
    private void persistSummary(int sessionId, int userId, String summary) {
        MultiAgentChat chat = MultiAgentChat.builder()
                .sessionId(sessionId).userId(userId).role(9)
                .content(summary).createTime(LocalDateTime.now()).build();
        multiAgentChatMapper.insert(chat);
    }

    // ============================ 混合控制器 ============================

    /**
     * 混合控制器：简单情况用规则引擎，复杂情况交给 AI 协调器
     */
    public static class HybridController {

        /**
         * 第1步：判断当前情况简单还是复杂，返回复杂度评分
         */
        public int calculateComplexityScore(List<MessageDemo> messages) {
            int score = 0;
            if (messages == null || messages.isEmpty()) {
                return score;
            }

            if (messages.size() > 10) {
                score += 15;
            }

            boolean isArguing = false;
            boolean isTechHard = false;
            boolean isRepeating = false;

            int checkCount = Math.min(messages.size(), 6);
            List<MessageDemo> recentMsgs = messages.subList(messages.size() - checkCount, messages.size());

            for (int i = 0; i < recentMsgs.size(); i++) {
                String content = recentMsgs.get(i).getMessage();
                if (content == null) continue;

                if (content.contains("反对") || content.contains("胡扯") || content.contains("不同意") || content.contains("胡说") || content.contains("不行")) {
                    isArguing = true;
                }
                if (content.contains("bug") || content.contains("报错") || content.contains("异常") || content.contains("架构") || content.contains("服务器")) {
                    isTechHard = true;
                }
                if (i >= 2) {
                    String prev2Content = recentMsgs.get(i - 2).getMessage();
                    if (content.equals(prev2Content)) {
                        isRepeating = true;
                    }
                }
            }

            if (isArguing) score += 20;
            if (isTechHard) score += 15;
            if (isRepeating) score += 25;

            return score;
        }

        /**
         * 统一控制决策入口：返回结构化 Decision（action ∈ stop / continue / change_speaker）。
         * 是否需要 AI 协调器判断由复杂度评分 / 周期 / 历史长度决定；AI 输出解析失败时一律按 continue 兜底。
         */
        public Decision decideNextStep(List<MessageDemo> messages, AiCoordinator aiCoordinator, int currentRound) {
            int score = calculateComplexityScore(messages);

            // 每三轮强制做一次 AI 判断；或复杂度高；或历史已足够长进入收口判断
            boolean needCoordinator = (currentRound > 1 && currentRound % 3 == 0)
                    || score >= 40
                    || (messages != null && messages.size() > 10);
            if (needCoordinator) {
                try {
                    return parseDecision(aiCoordinator.decide(messages));
                } catch (Exception e) {
                    log.warn("协调器决策异常，本轮按 continue 处理: {}", e.getMessage());
                    return Decision.goOn();
                }
            }
            return ruleEngine(messages);
        }

        /**
         * 规则引擎：处理简单情况，只产生 continue / change_speaker，绝不在规则层直接收尾
         */
        private Decision ruleEngine(List<MessageDemo> messages) {
            if (messages == null || messages.isEmpty()) {
                return Decision.goOn();
            }

            if (messages.size() >= 3) {
                String r1 = messages.get(messages.size() - 1).getRole();
                String r2 = messages.get(messages.size() - 2).getRole();
                String r3 = messages.get(messages.size() - 3).getRole();
                if (r1 != null && r1.equals(r2) && r2.equals(r3)) {
                    return Decision.switchSpeaker();
                }
            }

            return Decision.goOn();
        }
    }

    // ============================ AI 协调器 ============================

    /**
     * AI 协调器：负责管控讨论进程、判断是否收束。
     * decide() 必须只输出三种 JSON 之一（结构化协议，替代原 BREAK 魔法串）；
     * summarizeOnly() 只用于轮次到达硬上限时的强制总结，永远不允许返回控制词。
     */
    interface AiCoordinator {
        @SystemMessage(
                "你是一名负责管控多智能体讨论进程的协调器，我会把目前的历史发言发送给你（role 表示说话角色，message 表示发言内容）。\n" +
                        "你必须只输出一个 JSON 对象，不要输出任何多余文字、解释或 Markdown 代码块标记。\n" +
                        "JSON 格式只能是以下三种之一：\n" +
                        "1. {\"action\":\"stop\",\"summary\":\"面向用户的最终结论总结\"} —— 当你认为讨论已充分、可以收敛出结论时使用，summary 必须为非空的中文总结。\n" +
                        "2. {\"action\":\"continue\"} —— 讨论还需要继续时使用。\n" +
                        "3. {\"action\":\"change_speaker\"} —— 你认为应该换一个角色继续推动讨论时使用。\n" +
                        "约束：action 只能是 stop / continue / change_speaker 之一；只有所有参与角色都至少发言过一次、\n" +
                        "并且确认没有新的信息需要补充时才能选择 stop。"
        )
        String decide(List<MessageDemo> messages);

        @SystemMessage(
                "你是多智能体讨论的总结者。讨论轮次已经到达上限，请基于历史发言（role 表示说话角色，message 表示发言内容）\n" +
                        "输出一份完整的最终结论总结。直接输出总结正文，不要输出任何控制词、标记符或额外说明。"
        )
        String summarizeOnly(List<MessageDemo> messages);
    }
}
