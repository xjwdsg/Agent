package io.github.xjwdsg.config;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import io.github.xjwdsg.Mapper.ConclusionMapper;
import io.github.xjwdsg.Mapper.LlmMapper;
import io.github.xjwdsg.Mapper.SessionMapper;
import io.github.xjwdsg.config.PropertyConfig.MemoryConfiguration;
import io.github.xjwdsg.dto.Chat;
import io.github.xjwdsg.dto.ChatTransferData;
import io.github.xjwdsg.dto.Conclusion;
import io.github.xjwdsg.dto.Session;
import dev.langchain4j.agent.tool.P;
import dev.langchain4j.data.message.*;
import dev.langchain4j.model.openai.OpenAiChatModel;
import dev.langchain4j.model.TokenCountEstimator;
import dev.langchain4j.model.openai.OpenAiTokenCountEstimator;
import dev.langchain4j.store.memory.chat.ChatMemoryStore;
import dev.langchain4j.store.memory.chat.InMemoryChatMemoryStore;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;


@Component
@Slf4j
public class CompressingChatMemoryStore implements ChatMemoryStore {
    //TODO:可以考虑换一个模型，减少费用花费
    private OpenAiChatModel compressionModel;
    // 压缩触发阈值，单位为 token（与滑动窗口统一口径）
    private final int tokenThreshold;
    private final TokenCountEstimator tokenCountEstimator;
    private LlmMapper llmMapper;
    private ConclusionMapper conclusionMapper;
    // 会话级 token 计数：Guava 有界缓存（超限/过期自动淘汰），防止会话累积导致内存无界增长（P1-17）
    private final Cache<ChatTransferData, Integer> tokenCountCache = CacheBuilder.newBuilder()
            .maximumSize(200)
            .expireAfterAccess(24, TimeUnit.HOURS)
            .build();
    // 系统消息持久化：TokenWindowChatMemory 是 store-backed 的（messages() 每次从 store 重载），
    // 若不保存 SystemMessage，langchain4j 通过 systemMessageProvider/@SystemMessage 注入的系统提示词
    // 会在随后的重载中丢失，表现为"系统提示词不生效"。同样有界，防内存无界增长。
    private final Cache<ChatTransferData, SystemMessage> latestSystemMessage = CacheBuilder.newBuilder()
            .maximumSize(200)
            .expireAfterAccess(24, TimeUnit.HOURS)
            .build();
    private MemoryConfiguration memoryConfiguration;
    private SessionMapper sessionMapper;
    private RedisTemplate<String, Object> redisTemplate;
    private final Integer HISTORY_CACHE_EXPIRATION_SECONDS = 60 * 60 * 3;

    public CompressingChatMemoryStore(MemoryConfiguration memoryConfiguration, OpenAiChatModel openAiChatModel, LlmMapper llmMapper, ConclusionMapper conclusionMapper, SessionMapper sessionMapper, RedisTemplate<String, Object> redisTemplate) {
        //这里设计的是内存的存储，以后可以参考其他方式接入进行存储
        this.memoryConfiguration = memoryConfiguration;
        this.compressionModel = openAiChatModel;
        this.tokenThreshold = memoryConfiguration.getCompressingTokenThreshold();
        this.tokenCountEstimator = new OpenAiTokenCountEstimator(memoryConfiguration.getTokenCountEstimator());
        this.llmMapper = llmMapper;
        this.conclusionMapper = conclusionMapper;
        this.sessionMapper = sessionMapper;
        this.redisTemplate = redisTemplate;
    }

    @Override
    public List<ChatMessage> getMessages(Object o) {
        ChatTransferData chatTransferData = (ChatTransferData) o;
        LambdaQueryWrapper<Conclusion> conclusionLambdaQueryWrapper = new LambdaQueryWrapper<>();
        conclusionLambdaQueryWrapper.eq(Conclusion::getSessionId, chatTransferData.getSessionId()).eq(Conclusion::getUserId, chatTransferData.getUserId());
        Conclusion one = conclusionMapper.selectOne(conclusionLambdaQueryWrapper);
        List<ChatMessage> outcome = new ArrayList<>();
        // 恢复持久化的系统消息（放最前，保证身份/人设提示词始终有效）
        SystemMessage latestSys = latestSystemMessage.getIfPresent(chatTransferData);
        if (latestSys != null) {
            outcome.add(latestSys);
        }
        LambdaQueryWrapper<Chat> chatLambdaQueryWrapper = new LambdaQueryWrapper<>();
        Integer totalCount = 0;
        CacheValue cacheValue = readHistory(chatTransferData);
        if (cacheValue != null) {
            log.info("对话缓存命中");
            if(cacheValue.conclusionContent() != null && !cacheValue.conclusionContent().isBlank()){
                outcome.add(new SystemMessage(cacheValue.conclusionContent()));
                totalCount += tokenCountEstimator.estimateTokenCountInText(cacheValue.conclusionContent());
            }
            for(Chat chat:cacheValue.messages()){
                outcome.add(chat.getRole() == 0 ? new AiMessage(chat.getContent()) : new UserMessage(chat.getContent()));
                totalCount += tokenCountEstimator.estimateTokenCountInText(chat.getContent());
            }
        } else {
            if (one != null) {
                SystemMessage sys = new SystemMessage(one.getContent());
                outcome.add(sys);
                chatLambdaQueryWrapper.eq(Chat::getSessionId, chatTransferData.getSessionId()).eq(Chat::getUserId, chatTransferData.getUserId()).gt(Chat::getCreateTime, one.getCreateTime());
                totalCount += tokenCountEstimator.estimateTokenCountInText(one.getContent());
            } else {
                chatLambdaQueryWrapper.eq(Chat::getSessionId, chatTransferData.getSessionId()).eq(Chat::getUserId, chatTransferData.getUserId());
            }
            List<Chat> chatList = llmMapper.selectList(chatLambdaQueryWrapper);
            for (Chat chat : chatList) {
                if (chat.getRole() == 0) {
                    AiMessage ai = new AiMessage(chat.getContent());
                    outcome.add(ai);
                    totalCount += tokenCountEstimator.estimateTokenCountInText(chat.getContent());
                } else {
                    UserMessage user = new UserMessage(chat.getContent());
                    outcome.add(user);
                    totalCount += tokenCountEstimator.estimateTokenCountInText(chat.getContent());
                }
            }
            writeHistory(chatTransferData, one == null ? "" : one.getContent(), chatList);
        }
        final Integer total = totalCount;
        // 缓存命中说明计数已在；未命中（新会话/被淘汰）写入当前累计值
        if (tokenCountCache.getIfPresent(chatTransferData) == null) {
            tokenCountCache.put(chatTransferData, total);
        }
        return outcome;
    }

    private record CacheValue(String conclusionContent, List<Chat> messages) {
    }

    private String historyCacheKey(ChatTransferData chatTransferData) {
        return "chat_history:" + chatTransferData.getSessionId() + ":" + chatTransferData.getUserId();
    }
    private CacheValue readHistory(ChatTransferData chatTransferData){
        try {
            Object raw = redisTemplate.opsForValue().get(historyCacheKey(chatTransferData));
            if (raw instanceof Map<?, ?> map) {
                Object content = map.get("conclusionContent");
                String conclusionContent = content == null ? null : String.valueOf(content);
                return new CacheValue(conclusionContent, toChatList(map.get("messages")));
            }
        } catch (Exception e) {
            log.warn("读取 chat 历史缓存失败", e);
        }
        return null;
    }
    private void writeHistory(ChatTransferData chatTransferData, String conclusionContent, List<Chat> messages) {
        try{
            Map<String, Object> value = new HashMap<>();
            value.put("conclusionContent", conclusionContent);
            value.put("messages", messages == null ? new ArrayList<>() : messages);
            redisTemplate.opsForValue().set(historyCacheKey(chatTransferData), value, HISTORY_CACHE_EXPIRATION_SECONDS);
        } catch (Exception e) {
            log.warn("写入 chat 历史缓存失败", e);
        }
    }
    private List<Chat> toChatList(Object raw) {
        List<Chat> result = new ArrayList<>();
        if (raw instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Chat chat) {
                    result.add(chat);
                } else if (item instanceof Map<?, ?> m) { // 兜底：类型信息丢失时按字段重建
                    // 注意：Jackson 反序列化出的数字字段是 Integer/Long，不能强转 String
                    // （原 (String) 强转会抛 ClassCastException，导致 Redis 历史缓存永远 miss，P1-18）
                    // toInt(Object) 本身兼容 Number/String，直接传即可
                    result.add(Chat.builder()
                            .sessionId(toInt(m.get("sessionId")))
                            .userId(toInt(m.get("userId")))
                            .role(toInt(m.get("role")))
                            .content(m.get("content") == null ? null : String.valueOf(m.get("content")))
                            .build());
                }
            }
        }
        return result;
    }

    private void appendToHistory(ChatTransferData chatTransferData, Chat newMessage) {
        try {
            String cacheKey = historyCacheKey(chatTransferData);
            Object raw = redisTemplate.opsForValue().get(cacheKey);
            if (raw instanceof Map<?, ?> map) {
                List<Chat> messages = new ArrayList<>(toChatList(map.get("messages")));
                messages.add(newMessage);
                Map<String, Object> value = new HashMap<>();
                value.put("conclusionContent", map.get("conclusionContent"));
                value.put("messages", messages);
                redisTemplate.opsForValue().set(cacheKey, value, HISTORY_CACHE_EXPIRATION_SECONDS);
            }
        } catch (Exception e) {
            log.warn("写入 chat 历史缓存失败", e);
        }
    }

    private Integer toInt(Object o) {
        if (o == null) return null;
        return o instanceof Number n ? n.intValue() : Integer.valueOf(String.valueOf(o));
    }

    private void deleteHistoryCache(ChatTransferData chatTransferData) {
        try {
            redisTemplate.delete(historyCacheKey(chatTransferData));
        } catch (Exception e) {
            log.warn("删除 chat 历史缓存失败", e);
        }
    }

    @Override
    @Transactional
    public void updateMessages(Object o, List<ChatMessage> list) {
        ChatTransferData chat = (ChatTransferData) o;
        Integer integer = tokenCountCache.getIfPresent(chat);
        // 兜底：首次进入 updateMessages（未经过 getMessages/缓存被淘汰）时避免 null 拆箱 NPE
        if (integer == null) {
            integer = 0;
        }
        Chat newMessage = null;
        // 持久化系统消息，防止 TokenWindowChatMemory 重载时丢失系统提示词
        for (ChatMessage chatMessage : list) {
            if (chatMessage instanceof SystemMessage sys) {
                latestSystemMessage.put(chat, sys);
            }
        }
        for (int i = list.size() - 1; i >= 0; i--) {
            ChatMessage chatMessage = list.get(i);
            Chat temp = Chat.builder().sessionId(chat.getSessionId()).userId(chat.getUserId()).createTime(LocalDateTime.now()).build();
            if (chatMessage instanceof AiMessage ai) {
                temp.setRole(0);
                temp.setContent(ai.text());
                llmMapper.insert(temp);
                integer += tokenCountEstimator.estimateTokenCountInText(ai.text());
                newMessage = temp;
                break;
            } else if (chatMessage instanceof UserMessage user) {
                temp.setRole(1);
                temp.setContent(user.singleText());
                llmMapper.insert(temp);
                integer += tokenCountEstimator.estimateTokenCountInText(user.singleText());
                newMessage = temp;
                break;
            }
        }
        if (integer > tokenThreshold) {
            String compressMessages = compressMessages(list);
            LambdaQueryWrapper<Conclusion> conclusionLambdaQueryWrapper = new LambdaQueryWrapper<>();
            conclusionLambdaQueryWrapper.eq(Conclusion::getSessionId, chat.getSessionId()).eq(Conclusion::getUserId, chat.getUserId());
            Conclusion one = Conclusion.builder().sessionId(chat.getSessionId()).userId(chat.getUserId()).content(compressMessages).createTime(LocalDateTime.now()).build();
            Conclusion conclusion = conclusionMapper.selectOne(conclusionLambdaQueryWrapper);
            if (conclusion != null) {
                conclusionMapper.update(one, conclusionLambdaQueryWrapper);
            } else {
                conclusionMapper.insert(one);
            }
            int countInText = tokenCountEstimator.estimateTokenCountInText(compressMessages);
            tokenCountCache.put(chat, countInText);
            writeHistory(chat,compressMessages,new ArrayList<>());
        }else if(newMessage != null){
            appendToHistory(chat, newMessage);
        }
    }

    @Override
    @Transactional
    public void deleteMessages(Object o) {
        ChatTransferData chatTransferData = (ChatTransferData) o;
        deleteHistoryCache(chatTransferData);
        latestSystemMessage.invalidate(chatTransferData);
        // 删除会话时同步清理 token 计数（P1-17：此前只清 DB/Redis，计数残留导致泄漏与脏数据）
        tokenCountCache.invalidate(chatTransferData);
        LambdaQueryWrapper<Chat> chatLambdaQueryWrapper = new LambdaQueryWrapper<>();
        chatLambdaQueryWrapper.eq(Chat::getSessionId, chatTransferData.getSessionId()).eq(Chat::getUserId, chatTransferData.getUserId());
        LambdaQueryWrapper<Conclusion> conclusionLambdaQueryWrapper = new LambdaQueryWrapper<>();
        conclusionLambdaQueryWrapper.eq(Conclusion::getSessionId, chatTransferData.getSessionId()).eq(Conclusion::getUserId, chatTransferData.getUserId());
        conclusionMapper.delete(conclusionLambdaQueryWrapper);
        llmMapper.delete(chatLambdaQueryWrapper);
        LambdaQueryWrapper<Session> sessionLambdaQueryWrapper = new LambdaQueryWrapper<>();
        sessionLambdaQueryWrapper.eq(Session::getSessionId, chatTransferData.getSessionId()).eq(Session::getUserId, chatTransferData.getUserId());
        sessionMapper.delete(sessionLambdaQueryWrapper);
    }

    private int estimateTokens(List<ChatMessage> messages) {
        int total = 0;
        for (ChatMessage message : messages) {
            total += tokenCountEstimator.estimateTokenCountInMessage(message);
        }
        return total;
    }

    private boolean shouldSkipCompression(List<ChatMessage> messages) {
        if (messages.isEmpty()) return true;
        ChatMessage lastMessage = messages.get(messages.size() - 1);
        // 工具调用请求或工具执行结果都处于工具链中间，保留完整上下文，跳过压缩
        if (lastMessage instanceof AiMessage aiMessage && aiMessage.hasToolExecutionRequests()) {
            return true;
        }
        return lastMessage instanceof ToolExecutionResultMessage;
    }

    private String compressMessages(List<ChatMessage> messages) {
//        List<ChatMessage> result = new ArrayList<>();
        SystemMessage system = null;
        //这个变量用于保证第一个系统提示词不会被压缩，而是第二个查询出来的系统提示词会被压缩
        boolean flag = false;
        for (ChatMessage message : messages) {
            if (message instanceof SystemMessage && !flag) {
                flag = true;
                continue;
            } else if (message instanceof SystemMessage) {
                system = (SystemMessage) message;
            }
        }
        StringBuilder sb = new StringBuilder();
        sb.append("请将下面的的文本压缩为简洁摘要,保留关键信息");
        for (ChatMessage message : messages) {
            if (message instanceof UserMessage) {
                sb.append("用户:").append(((UserMessage) message).singleText()).append("\n");
            } else if (message instanceof AiMessage) {
                sb.append("助手:").append(((AiMessage) message).text()).append("\n");
            }
        }
        if (system != null)
            sb.append("系统").append(system.text());
        ;
        String chat = compressionModel.chat(sb.toString());
        //TODO:这边可以考虑保留两个信息作为缓冲
        return chat;
    }
}
