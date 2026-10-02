package io.github.xjwdsg.config;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import io.github.xjwdsg.Mapper.ReactChatMapper;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import io.github.xjwdsg.Mapper.ReactConclusionMapper;
import io.github.xjwdsg.config.PropertyConfig.MemoryConfiguration;
import io.github.xjwdsg.dto.ChatTransferData;
import io.github.xjwdsg.dto.ReactAgentChat;
import io.github.xjwdsg.dto.ReactConclusion;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.TokenCountEstimator;
import dev.langchain4j.model.openai.OpenAiChatModel;
import dev.langchain4j.model.openai.OpenAiTokenCountEstimator;
import dev.langchain4j.store.memory.chat.ChatMemoryStore;
import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

@Component
@Slf4j
public class CompressingReactAgentStore implements ChatMemoryStore {
    /** 工具调用占位文本前缀（落库后模型重载历史时据此识别自己的历史工具调用） */
    private static final String TOOL_CALL_PREFIX = "调用工具: ";
    //TODO: 可以考虑换一个模型，减少费用花费
    private final OpenAiChatModel compressionModel;
    // 压缩触发阈值，单位为 token（与滑动窗口统一口径）
    private final int tokenThreshold;
    private final TokenCountEstimator tokenCountEstimator;
    private final ReactChatMapper reactChatMapper;
    private final ReactConclusionMapper reactConclusionMapper;
    // 会话当前累计 token 数，用于判断是否触发压缩。
    // Guava 有界缓存（超限/过期自动淘汰），防止会话累积导致内存无界增长（P1-17）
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

    public CompressingReactAgentStore(MemoryConfiguration memoryConfiguration,
                                      OpenAiChatModel openAiChatModel,
                                      ReactChatMapper reactChatMapper,
                                      ReactConclusionMapper reactConclusionMapper) {
        this.compressionModel = openAiChatModel;
        Integer reactThreshold = memoryConfiguration.getCompressingReactAgentTokenThreshold();
        this.tokenThreshold = (reactThreshold != null && reactThreshold > 0)
                ? reactThreshold
                : memoryConfiguration.getCompressingTokenThreshold();
        this.tokenCountEstimator = new OpenAiTokenCountEstimator(memoryConfiguration.getTokenCountEstimator());
        this.reactChatMapper = reactChatMapper;
        this.reactConclusionMapper = reactConclusionMapper;
    }

    @Override
    public List<ChatMessage> getMessages(Object o) {
        ChatTransferData chatTransferData = (ChatTransferData) o;
        List<ChatMessage> outcome = new ArrayList<>();
        // 恢复持久化的系统消息（放最前，保证身份/人设提示词始终有效）
        SystemMessage latestSys = latestSystemMessage.getIfPresent(chatTransferData);
        if (latestSys != null) {
            outcome.add(latestSys);
        }
        LambdaQueryWrapper<ReactConclusion> conclusionWrapper = new LambdaQueryWrapper<>();
        conclusionWrapper.eq(ReactConclusion::getSessionId, chatTransferData.getSessionId())
                .eq(ReactConclusion::getUserId, chatTransferData.getUserId());
        ReactConclusion conclusion = reactConclusionMapper.selectOne(conclusionWrapper);

        LambdaQueryWrapper<ReactAgentChat> chatWrapper = new LambdaQueryWrapper<>();
        int totalCount = 0;
        if (conclusion != null && conclusion.getContent() != null && !conclusion.getContent().isBlank()) {
            // 已压缩过：加载压缩摘要作为系统提示词，再加载摘要之后产生的增量消息
            outcome.add(new SystemMessage(conclusion.getContent()));
            totalCount += tokenCountEstimator.estimateTokenCountInText(conclusion.getContent());
            chatWrapper.eq(ReactAgentChat::getSessionId, chatTransferData.getSessionId())
                    .eq(ReactAgentChat::getUserId, chatTransferData.getUserId())
                    .gt(ReactAgentChat::getCreateTime, conclusion.getCreateTime());
        } else {
            chatWrapper.eq(ReactAgentChat::getSessionId, chatTransferData.getSessionId())
                    .eq(ReactAgentChat::getUserId, chatTransferData.getUserId());
        }
        List<ReactAgentChat> chatList = reactChatMapper.selectList(chatWrapper);
        for (ReactAgentChat chat : chatList) {
            // 防御：内容为空的历史记录直接跳过。否则 new AiMessage(null)/new UserMessage(null)
            // 会抛 "text cannot be null / null or blank"（历史遗留的 content=NULL 记录也由此兜底）
            if (chat.getContent() == null || chat.getContent().isBlank()) {
                log.warn("CompressingReactAgentStore: 跳过内容为空的 react_chat 记录 id={}", chat.getId());
                continue;
            }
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
        tokenCountCache.put(chatTransferData, totalCount);
        return outcome;
    }

    @Override
    @Transactional
    public void updateMessages(Object o, List<ChatMessage> list) {
        ChatTransferData chat = (ChatTransferData) o;
        // Guava getIfPresent + put 等价 computeIfAbsent（避开 get 的 checked ExecutionException）
        Integer integer = tokenCountCache.getIfPresent(chat);
        if (integer == null) {
            integer = 0;
            tokenCountCache.put(chat, 0);
        }
        // 持久化系统消息，防止 TokenWindowChatMemory 重载时丢失系统提示词
        for (ChatMessage chatMessage : list) {
            if (chatMessage instanceof SystemMessage sys) {
                latestSystemMessage.put(chat, sys);
            }
        }
        // 只取最新一条消息落库；工具调用与其返回结果合并成一条"调用工具...=>返回结果"助手消息，
        // 让模型在下一轮 store 重载的历史里一眼看出"自己已调用过该工具并拿到结果"，不再重复调用
        for (int i = list.size() - 1; i >= 0; i--) {
            ChatMessage chatMessage = list.get(i);
            if (chatMessage instanceof ToolExecutionResultMessage resultMsg) {
                // 工具返回结果：与上一条"调用工具..."助手消息合并，避免结果被误当作用户消息
                String resultText = resultMsg.text();
                if (resultText == null) {
                    resultText = "";
                }
                String placeholder = null;
                if (i > 0) {
                    ChatMessage prev = list.get(i - 1);
                    if (prev instanceof AiMessage prevAi) {
                        String prevText = prevAi.text();
                        boolean hasRequests = prevAi.toolExecutionRequests() != null
                                && !prevAi.toolExecutionRequests().isEmpty();
                        if (prevText != null && prevText.contains(TOOL_CALL_PREFIX)) {
                            // 已落库的"调用工具..."占位（含"思考+工具调用"合并形式，用 contains 兜底）
                            placeholder = prevText;
                        } else if (hasRequests) {
                            // 实时工具调用（可能带思考文本）：构造待合并占位
                            StringBuilder sb = new StringBuilder();
                            if (prevText != null && !prevText.isBlank()) {
                                sb.append(prevText).append('\n');
                            }
                            sb.append(TOOL_CALL_PREFIX).append(describeToolCalls(prevAi.toolExecutionRequests()));
                            placeholder = sb.toString();
                        }
                    }
                }
                if (placeholder != null) {
                    // 把上一条落库的工具调用占位更新为"调用工具...=>返回结果"（保持 role=0 AI）
                    updateLastMessage(chat, placeholder + "\n返回结果:\n" + resultText);
                    integer += tokenCountEstimator.estimateTokenCountInText(resultText);
                    break;
                }
                if (resultText.isBlank()) {
                    break;
                }
                // 兜底：未找到对应工具调用占位时，工具返回也按 AI(role=0) 落库并加前缀，
                // 避免被重建为 UserMessage 让模型误认为"用户发送了原始工具输出"
                insertRow(chat, 0, "工具返回: " + resultText);
                integer += tokenCountEstimator.estimateTokenCountInText(resultText);
                break;
            }
            if (chatMessage instanceof AiMessage ai) {
                String text = ai.text();
                List<ToolExecutionRequest> requests = ai.toolExecutionRequests();
                boolean hasRequests = requests != null && !requests.isEmpty();
                if (text == null || text.isBlank()) {
                    // 纯工具调用消息没有文本内容(ai.text()==null)：
                    // 1) 不能把 content 写成 NULL 落库，否则下次恢复时 new AiMessage(null)
                    //    会抛 "text cannot be null"（历史遗留的 content=NULL 记录也由此兜底）；
                    // 2) 更关键：TokenWindowChatMemory 是 store-backed 的，工具循环每一轮都会
                    //    chatMemory.messages() → store.getMessages() 从数据库重载历史。
                    //    若此处把工具调用消息丢弃，模型下一轮看不到"自己已调用过该工具"，
                    //    会反复重读/重载同一个文件，陷入工具循环死循环（循环调用非常乱）。
                    //    因此用可读占位文本落库，让模型在重载历史里能看到自己的历史工具调用。
                    if (!hasRequests) {
                        break;
                    }
                    String placeholder = TOOL_CALL_PREFIX + describeToolCalls(requests);
                    insertRow(chat, 0, placeholder);
                    integer += tokenCountEstimator.estimateTokenCountInText(placeholder);
                    break;
                }
                if (hasRequests) {
                    // 思考文本 + 工具调用（ReAct 风格）：合并成待合并占位，随后与返回结果合并成一条，
                    // 既保留推理内容，也让模型重载历史能看到自己已调用过该工具
                    String combined = text + "\n" + TOOL_CALL_PREFIX + describeToolCalls(requests);
                    insertRow(chat, 0, combined);
                    integer += tokenCountEstimator.estimateTokenCountInText(combined);
                    break;
                }
                // 最终回答
                insertRow(chat, 0, text);
                integer += tokenCountEstimator.estimateTokenCountInText(text);
                break;
            } else if (chatMessage instanceof UserMessage user) {
                String text = user.singleText();
                if (text == null || text.isBlank()) {
                    break;
                }
                insertRow(chat, 1, text);
                integer += tokenCountEstimator.estimateTokenCountInText(text);
                break;
            }
        }
        if (integer > tokenThreshold) {
            String compressMessages = compressMessages(list);
            LambdaQueryWrapper<ReactConclusion> conclusionWrapper = new LambdaQueryWrapper<>();
            conclusionWrapper.eq(ReactConclusion::getSessionId, chat.getSessionId())
                    .eq(ReactConclusion::getUserId, chat.getUserId());
            ReactConclusion one = ReactConclusion.builder()
                    .sessionId(chat.getSessionId())
                    .userId(chat.getUserId())
                    .content(compressMessages)
                    .createTime(LocalDateTime.now())
                    .build();
            ReactConclusion conclusion = reactConclusionMapper.selectOne(conclusionWrapper);
            if (conclusion != null) {
                reactConclusionMapper.update(one, conclusionWrapper);
            } else {
                reactConclusionMapper.insert(one);
            }
            int countInText = tokenCountEstimator.estimateTokenCountInText(compressMessages);
            tokenCountCache.put(chat, countInText);
        }
    }

    @Override
    @Transactional
    public void deleteMessages(Object o) {
        ChatTransferData chatTransferData = (ChatTransferData) o;
        latestSystemMessage.invalidate(chatTransferData);
        tokenCountCache.invalidate(chatTransferData);
        LambdaQueryWrapper<ReactAgentChat> chatWrapper = new LambdaQueryWrapper<>();
        chatWrapper.eq(ReactAgentChat::getSessionId, chatTransferData.getSessionId())
                .eq(ReactAgentChat::getUserId, chatTransferData.getUserId());
        LambdaQueryWrapper<ReactConclusion> conclusionWrapper = new LambdaQueryWrapper<>();
        conclusionWrapper.eq(ReactConclusion::getSessionId, chatTransferData.getSessionId())
                .eq(ReactConclusion::getUserId, chatTransferData.getUserId());
        reactChatMapper.delete(chatWrapper);
        reactConclusionMapper.delete(conclusionWrapper);
    }

    /** 插入一条会话消息记录 */
    private void insertRow(ChatTransferData chat, int role, String content) {
        ReactAgentChat temp = ReactAgentChat.builder()
                .sessionId(chat.getSessionId())
                .userId(chat.getUserId())
                .createTime(LocalDateTime.now())
                .build();
        temp.setRole(role);
        temp.setContent(content);
        reactChatMapper.insert(temp);
    }

    /** 更新该会话最新一条消息的内容（用于把工具调用占位与返回结果合并） */
    private void updateLastMessage(ChatTransferData chat, String newContent) {
        LambdaQueryWrapper<ReactAgentChat> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(ReactAgentChat::getSessionId, chat.getSessionId())
                .eq(ReactAgentChat::getUserId, chat.getUserId())
                .orderByDesc(ReactAgentChat::getId)
                .last("LIMIT 1");
        ReactAgentChat last = reactChatMapper.selectOne(wrapper);
        if (last != null) {
            last.setContent(newContent);
            reactChatMapper.updateById(last);
        }
    }

    /** 把工具调用请求列表格式化为可读文本，供落库后模型重载历史时识别自己的历史操作 */
    private String describeToolCalls(List<ToolExecutionRequest> requests) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < requests.size(); i++) {
            if (i > 0) {
                sb.append("; ");
            }
            ToolExecutionRequest req = requests.get(i);
            sb.append(req.name());
            String args = req.arguments();
            if (args != null && !args.isBlank()) {
                if (args.length() > 200) {
                    args = args.substring(0, 200) + "...";
                }
                sb.append('(').append(args).append(')');
            }
        }
        return sb.toString();
    }

    private String compressMessages(List<ChatMessage> messages) {
        SystemMessage system = null;
        // 保证第一个系统提示词不会被压缩，而是第二个（查询出的历史摘要）会被压缩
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
                String text = ((UserMessage) message).singleText();
                sb.append("用户:").append(text == null ? "(空)" : text).append("\n");
            } else if (message instanceof AiMessage) {
                String text = ((AiMessage) message).text();
                sb.append("助手:").append(text == null || text.isBlank() ? "(工具调用)" : text).append("\n");
            }
        }
        if (system != null && system.text() != null) {
            sb.append("系统").append(system.text());
        }
        //TODO: 这边可以考虑保留两个信息作为缓冲
        return compressionModel.chat(sb.toString());
    }
}
