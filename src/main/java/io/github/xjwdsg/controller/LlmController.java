package io.github.xjwdsg.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import io.github.xjwdsg.Mapper.MultiAgentChatMapper;
import io.github.xjwdsg.Mapper.MultiAgentSessionMapper;
import io.github.xjwdsg.Mapper.SessionMapper;
import io.github.xjwdsg.annotation.ImportantMethodLog;
import io.github.xjwdsg.bean.ErrorCode;
import io.github.xjwdsg.bean.Result;
import io.github.xjwdsg.config.CompressingChatMemoryStore;
import io.github.xjwdsg.config.CompressingReactAgentStore;
import io.github.xjwdsg.config.RedisLimiter;
import io.github.xjwdsg.dto.*;
import io.github.xjwdsg.exception.BizException;
import io.github.xjwdsg.interceptor.AuthInterceptor;
import io.github.xjwdsg.multiAgent.MultiAiPlus;
import io.github.xjwdsg.router.AgentRouter;
import io.github.xjwdsg.service.CacheService;
import io.github.xjwdsg.service.CodeTaskMemoryService;
import io.github.xjwdsg.service.LlmService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Flux;

import java.util.Comparator;
import java.util.List;

/**
 * 会话/对话 REST 接口。
 * 路径统一小写短横线 + 资源化（/sessions、/sessions/{id}/messages）；
 * 参数统一小写驼峰（sessionId / storagePath）；写操作只允许 POST/DELETE。
 */
@Slf4j
@Tag(name = "大语言模型接口", description = "提供 AI 对话、历史记录查询等功能")
@RestController
public class LlmController {
    @Autowired
    private LlmService llmservice;
    @Autowired
    private CacheService cacheService;
    @Autowired
    private RedisLimiter redisLimiter;
    @Autowired
    private AgentRouter agentRouter;
    @Autowired
    private MultiAiPlus multiAiPlus;
    @Autowired
    private MultiAgentSessionMapper multiAgentSessionMapper;
    @Autowired
    private MultiAgentChatMapper multiAgentChatMapper;
    @Autowired
    private SessionMapper sessionMapper;
    @Autowired
    private CompressingChatMemoryStore compressingChatMemoryStore;
    @Autowired
    private CompressingReactAgentStore compressingReactAgentStore;
    @Autowired
    private CodeTaskMemoryService codeTaskMemoryService;

    /**
     * 从 AuthInterceptor 注入的 request attribute 获取当前登录用户 id。
     * 禁止使用客户端传入的 userId（防 IDOR 越权）。
     */
    private Integer currentUserId(HttpServletRequest request) {
        return (Integer) request.getAttribute(AuthInterceptor.ATTR_CURRENT_USER_ID);
    }

    /**
     * AI 对话（流式）。限流命中时返回 HTTP 429（而非 200 文本）。
     */
    @Operation(summary = "AI 对话接口", description = "流式返回 AI 对话结果", tags = {"对话功能"})
    @ImportantMethodLog
    @PostMapping("/chat")
    public Flux<String> chat(@RequestParam("sessionId") Integer sessionId,
                             @RequestParam("prompt") String prompt,
                             @RequestParam(value = "id", required = false) List<Long> ids,
                             @RequestParam(value = "storagePath", required = false) List<String> storagePaths,
                             HttpServletRequest request, HttpServletResponse response) {
        long start = System.currentTimeMillis();
        Integer userId = currentUserId(request);
        String ip = request.getRemoteAddr();
        // 关键链路埋点：记录对话开始（不打 prompt 全文，打长度）
        log.info("对话开始: sessionId={}, userId={}, promptLen={}", sessionId, userId, prompt == null ? 0 : prompt.length());
        boolean allowed = redisLimiter.tryAcquire("rate:limit" + ip, 2, 10);
        if(!allowed){
            log.warn("对话限流: ip={}, sessionId={}", ip, sessionId);
            response.setStatus(429); // HTTP 429 Too Many Requests（Servlet API 无对应常量，用字面量）
            return Flux.just("请求过于频繁，请稍后再试");
        }
        StringBuilder fullanswer = new StringBuilder();
        return agentRouter.routeStream(sessionId,prompt,userId,ids,storagePaths).doOnNext(fullanswer::append).doOnComplete(
                () -> {
                    cacheService.addToL1Cache(prompt,fullanswer.toString());
                    cacheService.addToL2Cache(prompt,fullanswer.toString());
                    log.info("对话完成: sessionId={}, answerLen={}, 总耗时={}ms",
                            sessionId, fullanswer.length(), System.currentTimeMillis() - start);
                }
        );
    }

    /** 会话列表 */
    @GetMapping("/sessions")
    public Result sessions(HttpServletRequest request){
        Integer userId = currentUserId(request);
        List<Session> history = llmservice.history(userId);
        return Result.ok("查询成功",history);
    }

    /** 新建会话行（INSERT）：客户端携带 sessionId + title */
    @PostMapping("/sessions")
    public Result createSession(@RequestBody @Valid SessionCreateRequest req, HttpServletRequest request){
        Integer userId = currentUserId(request);
        int result = llmservice.insertSession(req.getSessionId(), userId, req.getTitle());
        if(result != 0)
            return Result.ok("创建成功",null);
        // 业务失败通过异常传递 + 统一错误码（P1-12 改造示范）
        throw new BizException(ErrorCode.INTERNAL_ERROR, "会话创建失败");
    }

    /** 下一个可用会话号（读操作：MAX(sessionid)+1，不落库） */
    @GetMapping("/sessions/next")
    public Result nextSessionId(HttpServletRequest request){
        Integer userId = currentUserId(request);
        LambdaQueryWrapper<Session> sessionLambdaQueryWrapper = new LambdaQueryWrapper<>();
        sessionLambdaQueryWrapper.eq(Session::getUserId,userId).orderByDesc(Session::getSessionId).last("limit 1");
        Session session = sessionMapper.selectOne(sessionLambdaQueryWrapper);
        if(session == null){
            return Result.ok("新建会话成功",1);
        }else{
            return Result.ok("查询成功",session.getSessionId()+1);
        }
    }

    /** 单会话全部消息（合并 Code/React 智能体历史后按时间排序） */
    @GetMapping("/sessions/{sessionId}/messages")
    public Result getMessages(@PathVariable Integer sessionId, HttpServletRequest request){
        Integer userId = currentUserId(request);
        log.info("sessionId:"+sessionId+"userId:"+userId);
        List<Chat> history = llmservice.getMessage(sessionId,userId);
        // 合并 Code Agent 任务级记忆（转成与 AiService 一致的消息结构），并按时间排序，同一时刻用户在前
        history.addAll(codeTaskMemoryService.loadHistoryAsChat(userId, sessionId));
        // 合并 ReactAgent(skill 智能体) 历史消息（含压缩摘要），统一按时间排序
        history.addAll(codeTaskMemoryService.loadReactAgentHistoryAsChat(userId, sessionId));
        history.sort(Comparator
                .comparing(Chat::getCreateTime, Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(Comparator.comparing(Chat::getRole).reversed()));
        return Result.ok("查询成功",history);
    }

    /** 删除整条会话（含消息与智能体记忆） */
    @ImportantMethodLog
    @DeleteMapping("/sessions/{sessionId}")
    public Result deleteSession(@PathVariable Integer sessionId, HttpServletRequest request){
        Integer userId = currentUserId(request);
        ChatTransferData chatTransferData = ChatTransferData.builder()
                .SessionId(sessionId)
                .UserId(userId)
                .build();
        compressingChatMemoryStore.deleteMessages(chatTransferData);
        // 联动清理 Code Agent 任务级记忆
        codeTaskMemoryService.deleteBySession(userId, sessionId);
        // 联动清理 ReactAgent(skill 智能体) 记忆（react_chat + react_conclusion，含内存缓存）
        compressingReactAgentStore.deleteMessages(chatTransferData);
        return Result.ok("删除成功",null);
    }

    // ============================ 多智能体 ============================

    @Operation(summary = "多智能体对话（SSE）", tags = {"多智能体"})
    @PostMapping(value = "/multiai", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<String> multiAi(@RequestBody @Valid MultiAgentRequest request, HttpServletRequest httpRequest) {
        long start = System.currentTimeMillis();
        Integer userId = currentUserId(httpRequest);
        List<Integer> roles = request.getRole() == null ? List.of() : request.getRole();
        String question = request.getQuestion() == null ? "" : request.getQuestion();
        log.info("多智能体讨论开始: userId={}, sessionId={}, roles={}, questionLen={}",
                userId, request.getSessionId(), roles, question.length());
        // 直接使用响应式方法，每轮发言作为独立 Flux 元素，天然具备异步边界
        return multiAiPlus.chatReactive(roles, question, userId, request.getSessionId())
                .doOnComplete(() -> log.info("多智能体讨论完成: userId={}, sessionId={}, 总耗时={}ms",
                        userId, request.getSessionId(), System.currentTimeMillis() - start));
    }

    /** 多智能体会话列表 */
    @GetMapping("/multiai/sessions")
    public Result multiAiSessions(HttpServletRequest request){
        Integer userId = currentUserId(request);
        LambdaQueryWrapper<MultiAgentSession> queryWrapper = new LambdaQueryWrapper<>();
        queryWrapper.eq(MultiAgentSession::getUserId,userId);
        List<MultiAgentSession> multiAgentSessions = multiAgentSessionMapper.selectList(queryWrapper);
        return Result.ok("查询成功", multiAgentSessions);
    }

    /** 下一个多智能体会话号（读操作：不落库） */
    @GetMapping("/multiai/sessions/next")
    public Result multiAiNextSessionId(HttpServletRequest request){
        Integer userId = currentUserId(request);
        LambdaQueryWrapper<MultiAgentSession> queryWrapper = new LambdaQueryWrapper<>();
        queryWrapper.eq(MultiAgentSession::getUserId,userId).orderByDesc(MultiAgentSession::getSessionId).last("limit 1");
        List<MultiAgentSession> sessions = multiAgentSessionMapper.selectList(queryWrapper);
        if(sessions.isEmpty())
            return Result.ok("新建会话成功",1);
        return Result.ok("新建会话成功",sessions.getFirst().getSessionId()+1);
    }

    /** 删除多智能体会话（DELETE，带会话号路径变量） */
    @DeleteMapping("/multiai/sessions/{sessionId}")
    public Result multiAiDeleteSession(@PathVariable Integer sessionId, HttpServletRequest request){
        Integer userId = currentUserId(request);
        LambdaQueryWrapper<MultiAgentSession> queryWrapper = new LambdaQueryWrapper<>();
        queryWrapper.eq(MultiAgentSession::getUserId,userId).eq(MultiAgentSession::getSessionId,sessionId);
        int i = multiAgentSessionMapper.delete(queryWrapper);
        if(i != 0)
            return Result.ok("删除成功",null);
        return Result.error("删除失败");
    }

    /** 多智能体会话消息列表 */
    @GetMapping("/multiai/sessions/{sessionId}/messages")
    public Result multiAiMessages(@PathVariable Integer sessionId, HttpServletRequest request){
        Integer userId = currentUserId(request);
        LambdaQueryWrapper<MultiAgentChat> queryWrapper = new LambdaQueryWrapper<>();
        queryWrapper.eq(MultiAgentChat::getUserId,userId).eq(MultiAgentChat::getSessionId,sessionId);
        return Result.ok("查询成功",multiAgentChatMapper.selectList(queryWrapper));
    }
}
