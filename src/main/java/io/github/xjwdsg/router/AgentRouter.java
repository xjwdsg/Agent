package io.github.xjwdsg.router;

import io.github.xjwdsg.Mapper.LlmMapper;
import io.github.xjwdsg.Mapper.SessionMapper;
import io.github.xjwdsg.PlanAndExecute.Executor;
import io.github.xjwdsg.PlanAndExecute.ReactAgentImp;
import io.github.xjwdsg.dto.Chat;
import io.github.xjwdsg.dto.ChatTransferData;
import io.github.xjwdsg.service.CacheService;
import io.github.xjwdsg.PlanAndExecute.AiService;
import io.micrometer.core.instrument.Metrics;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;

import java.time.LocalDateTime;
import java.util.List;

@Component
@Slf4j
public class AgentRouter {
    private final LlmMapper llmMapper;
    private AiService aiservice;
    private IntentClassifier intentClassifier;
    private Executor executor;
    private CacheService cacheService;
    private SessionMapper sessionMapper;
    private ReactAgentImp reactAgentImp;
    public AgentRouter(IntentClassifier intentClassifier, AiService aiservice, Executor executor, CacheService cacheService, SessionMapper sessionMapper, LlmMapper llmMapper,ReactAgentImp reactAgentImp){
        this.intentClassifier = intentClassifier;
        this.aiservice =  aiservice;
        this.executor = executor;
        this.cacheService = cacheService;
        this.sessionMapper = sessionMapper;
        this.llmMapper = llmMapper;
        this.reactAgentImp = reactAgentImp;
    }
    public Flux<String> routeStream(Integer sessionId, String prompt,Integer userId,List<Long> skillId, List<String> skillPath){
        IntentType intentType = intentClassifier.classifyIntent(prompt);
        ChatTransferData build = ChatTransferData.builder().SessionId(sessionId).UserId(userId).build();
        // 路由决策留痕：记录意图分类结果与命中分支（排查"为什么走/没走代码执行"）
        log.info("路由决策: sessionId={}, userId={}, intent={}, skillId={}, promptLen={}",
                sessionId, userId, intentType, skillId, prompt == null ? 0 : prompt.length());
        if(skillId != null){
            log.info("路由分支: ReactAgent(skill), sessionId={}", sessionId);
            return reactAgentImp.execute(prompt,build,skillId,skillPath);
        }else if (intentType == IntentType.KNOWLEDGE){
            String s = cacheService.searchInL1Cache(prompt);
            if (s != null){
                Metrics.counter("rag.cache.hit", "level", "L1").increment();
                log.info("路由分支: KNOWLEDGE-L1缓存命中, sessionId={}", sessionId);
                llmMapper.insert(Chat.builder().role(1).content(prompt).sessionId(sessionId).userId(userId).createTime(LocalDateTime.now()).build());
                llmMapper.insert(Chat.builder().role(0).content(s).sessionId(sessionId).userId(userId).createTime(LocalDateTime.now()).build());
                return Flux.just(s);
            }
            s = cacheService.searchInL2Cache(prompt);
            if( s != null){
                Metrics.counter("rag.cache.hit", "level", "L2").increment();
                log.info("路由分支: KNOWLEDGE-L2缓存命中, sessionId={}", sessionId);
                llmMapper.insert(Chat.builder().role(1).content(prompt).sessionId(sessionId).userId(userId).createTime(LocalDateTime.now()).build());
                llmMapper.insert(Chat.builder().role(0).content(s).sessionId(sessionId).userId(userId).createTime(LocalDateTime.now()).build());
                return Flux.just(s);
            }
            Metrics.counter("rag.cache.miss").increment();
            log.info("路由分支: KNOWLEDGE-RAG, sessionId={}", sessionId);
            return aiservice.stream(build, prompt);
        }else if(intentType == IntentType.CODE){
            log.info("路由分支: CODE(代码执行), sessionId={}", sessionId);
            return executor.executeCode(sessionId, userId, prompt);
        }
        log.info("路由分支: GENERAL-直答, sessionId={}", sessionId);
        return aiservice.stream(build,prompt);
    }

}
