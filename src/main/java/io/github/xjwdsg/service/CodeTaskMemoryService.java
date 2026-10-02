package io.github.xjwdsg.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import io.github.xjwdsg.Mapper.CodeAgentMemoryMapper;
import io.github.xjwdsg.Mapper.ConclusionMapper;
import io.github.xjwdsg.Mapper.LlmMapper;
import io.github.xjwdsg.Mapper.ReactChatMapper;
import io.github.xjwdsg.Mapper.ReactConclusionMapper;
import io.github.xjwdsg.config.PropertyConfig.MemoryConfiguration;
import io.github.xjwdsg.dto.Chat;
import io.github.xjwdsg.dto.CodeAgentMemory;
import io.github.xjwdsg.dto.Conclusion;
import io.github.xjwdsg.dto.ReactAgentChat;
import io.github.xjwdsg.dto.ReactConclusion;
import io.github.xjwdsg.multiAgent.agent.Compressor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Code Agent 任务级记忆服务：
 * 1) 任务结束后把「用户任务 + concluder 最终汇报 + 文件变更」落库（round_no 自动递增）；
 * 2) 为新任务加载历史记忆，格式化为注入 planner 的上下文；
 * 3) 明细任务超过阈值时，用 Compressor 把旧任务压缩成摘要行（round_no=0, summary 非空）。
 */
@Slf4j
@Service
public class CodeTaskMemoryService {

    /** 压缩后保留的最近明细轮数 */
    private static final int KEEP_RECENT_ROUNDS = 2;

    /** 注入 planner 时，AiService 历史最多取最近多少条消息（不含压缩摘要） */
    private static final int MAX_AI_HISTORY_MESSAGES = 6;

    /** 明细任务轮数超过该值触发压缩（默认 10，可经 memory.CodeAgentMaxRounds 配置） */
    private final int maxDetailRounds;

    private final CodeAgentMemoryMapper codeAgentMemoryMapper;
    private final ConclusionMapper conclusionMapper;
    private final LlmMapper llmMapper;
    private final ReactChatMapper reactChatMapper;
    private final ReactConclusionMapper reactConclusionMapper;
    private final Compressor compressor;

    public CodeTaskMemoryService(CodeAgentMemoryMapper codeAgentMemoryMapper,
                                 ConclusionMapper conclusionMapper,
                                 LlmMapper llmMapper,
                                 ReactChatMapper reactChatMapper,
                                 ReactConclusionMapper reactConclusionMapper,
                                 Compressor compressor,
                                 MemoryConfiguration memoryConfiguration) {
        this.codeAgentMemoryMapper = codeAgentMemoryMapper;
        this.conclusionMapper = conclusionMapper;
        this.llmMapper = llmMapper;
        this.reactChatMapper = reactChatMapper;
        this.reactConclusionMapper = reactConclusionMapper;
        this.compressor = compressor;
        Integer configured = memoryConfiguration.getCodeAgentMaxRounds();
        this.maxDetailRounds = configured == null || configured <= 0 ? 10 : configured;
    }

    /**
     * 加载某会话的历史记忆（供 planner 参考）：AiService 对话历史 + Code Agent 任务记录。
     * 返回空串表示无任何历史。
     */
    public String loadHistory(Integer userId, Integer sessionId) {
        StringBuilder sb = new StringBuilder();
        String aiHistory = loadAiServiceHistory(userId, sessionId);
        if (!aiHistory.isEmpty()) {
            sb.append(aiHistory);
        }
        String codeHistory = loadCodeAgentHistory(userId, sessionId);
        if (!codeHistory.isEmpty()) {
            sb.append(codeHistory);
        }
        return sb.toString();
    }

    /**
     * 重建同会话的 AiService 历史（参考 CompressingChatMemoryStore.getMessages 的恢复逻辑）：
     * conclusion 压缩摘要 + 之后新产生的 chat 消息，格式化为文本。
     * 供 CodePlanner(经 Executor) 与 ReactAgentImp(触发智能体前) 复用：
     * 智能体使用自身记忆之前，先读取同会话的 AiService 对话作为背景参考。
     */
    public String loadAiServiceHistory(Integer userId, Integer sessionId) {
        LambdaQueryWrapper<Conclusion> conclusionWrapper = new LambdaQueryWrapper<>();
        conclusionWrapper.eq(Conclusion::getSessionId, sessionId).eq(Conclusion::getUserId, userId);
        Conclusion conclusion = conclusionMapper.selectOne(conclusionWrapper);

        StringBuilder sb = new StringBuilder();
        sb.append("【同会话 AI 助手历史对话】（仅作背景参考）\n");
        boolean hasContent = false;
        if (conclusion != null && conclusion.getContent() != null && !conclusion.getContent().isBlank()) {
            sb.append("- 历史摘要: ").append(conclusion.getContent()).append("\n");
            hasContent = true;
        }
        LambdaQueryWrapper<Chat> chatWrapper = new LambdaQueryWrapper<>();
        chatWrapper.eq(Chat::getSessionId, sessionId).eq(Chat::getUserId, userId);
        if (conclusion != null && conclusion.getCreateTime() != null) {
            chatWrapper.gt(Chat::getCreateTime, conclusion.getCreateTime());
        }
        chatWrapper.orderByAsc(Chat::getCreateTime);
        List<Chat> chatList = llmMapper.selectList(chatWrapper);
        if (chatList != null && !chatList.isEmpty()) {
            // 只取最近若干条，避免过长挤占 planner 上下文
            int from = Math.max(0, chatList.size() - MAX_AI_HISTORY_MESSAGES);
            for (int i = from; i < chatList.size(); i++) {
                Chat chat = chatList.get(i);
                if (chat.getContent() == null || chat.getContent().isBlank()) {
                    continue;
                }
                if (chat.getRole() != null && chat.getRole() == 0) {
                    sb.append("- 助手: ").append(chat.getContent()).append("\n");
                } else {
                    sb.append("- 用户: ").append(chat.getContent()).append("\n");
                }
                hasContent = true;
            }
        }
        if (!hasContent) {
            return "";
        }
        sb.append("\n");
        return sb.toString();
    }

    /**
     * 重建同会话的 ReactAgent 智能体历史（参考 CompressingReactAgentStore.getMessages 的恢复逻辑）：
     * react_conclusion 压缩摘要 + 之后新产生的 react_chat 消息，格式化为文本。
     * 供 CodePlanner(经 Executor) 在执行前读取 ReactAgent 的历史作为背景参考。
     */
    public String loadReactAgentHistory(Integer userId, Integer sessionId) {
        LambdaQueryWrapper<ReactConclusion> conclusionWrapper = new LambdaQueryWrapper<>();
        conclusionWrapper.eq(ReactConclusion::getSessionId, sessionId).eq(ReactConclusion::getUserId, userId);
        ReactConclusion conclusion = reactConclusionMapper.selectOne(conclusionWrapper);

        StringBuilder sb = new StringBuilder();
        sb.append("【React 智能体历史对话】（仅作背景参考）\n");
        boolean hasContent = false;
        if (conclusion != null && conclusion.getContent() != null && !conclusion.getContent().isBlank()) {
            sb.append("- 历史摘要: ").append(conclusion.getContent()).append("\n");
            hasContent = true;
        }
        LambdaQueryWrapper<ReactAgentChat> chatWrapper = new LambdaQueryWrapper<>();
        chatWrapper.eq(ReactAgentChat::getSessionId, sessionId).eq(ReactAgentChat::getUserId, userId);
        if (conclusion != null && conclusion.getCreateTime() != null) {
            chatWrapper.gt(ReactAgentChat::getCreateTime, conclusion.getCreateTime());
        }
        chatWrapper.orderByAsc(ReactAgentChat::getCreateTime);
        List<ReactAgentChat> chatList = reactChatMapper.selectList(chatWrapper);
        if (chatList != null && !chatList.isEmpty()) {
            int from = Math.max(0, chatList.size() - MAX_AI_HISTORY_MESSAGES);
            for (int i = from; i < chatList.size(); i++) {
                ReactAgentChat chat = chatList.get(i);
                if (chat.getContent() == null || chat.getContent().isBlank()) {
                    continue;
                }
                if (chat.getRole() == 0) {
                    sb.append("- 助手: ").append(chat.getContent()).append("\n");
                } else {
                    sb.append("- 用户: ").append(chat.getContent()).append("\n");
                }
                hasContent = true;
            }
        }
        if (!hasContent) {
            return "";
        }
        sb.append("\n");
        return sb.toString();
    }

    /**
     * 加载 Code Agent 的历史任务记录，格式化为供 planner 参考的文本。
     */
    private String loadCodeAgentHistory(Integer userId, Integer sessionId) {
        List<CodeAgentMemory> all = codeAgentMemoryMapper.listBySession(userId, sessionId);
        if (all == null || all.isEmpty()) {
            return "";
        }
        // 若存在摘要行（round_no=0 且 summary 非空），说明旧任务已被压缩：
        // 只读「摘要行 + 它之后的明细」，避免重复读取已被压缩的旧记录。
        int fromIndex = 0;
        CodeAgentMemory lastSummary = null;
        for (int i = 0; i < all.size(); i++) {
            CodeAgentMemory m = all.get(i);
            if (m.getSummary() != null && !m.getSummary().isBlank()) {
                lastSummary = m;
                fromIndex = i;
            }
        }
        StringBuilder sb = new StringBuilder();
        sb.append("【Code Agent 历史任务记录】（仅作参考，不要重复执行已完成的事）\n");
        if (lastSummary != null) {
            sb.append("- 历史摘要: ").append(lastSummary.getSummary()).append("\n");
            fromIndex += 1; // 跳过摘要行本身
        }
        for (int i = fromIndex; i < all.size(); i++) {
            CodeAgentMemory m = all.get(i);
            sb.append("- 第").append(m.getRoundNo()).append("轮任务\n");
            sb.append("  用户: ").append(m.getUserQuestion()).append("\n");
            if (m.getAgentSummary() != null && !m.getAgentSummary().isBlank()) {
                sb.append("  结果: ").append(m.getAgentSummary()).append("\n");
            }
            if (m.getFileChanges() != null && !m.getFileChanges().isBlank()) {
                sb.append("  改动: ").append(m.getFileChanges()).append("\n");
            }
        }
        return sb.toString();
    }

    /**
     * 把 code agent 的任务记忆转成与 AiService 一致的消息列表（Chat），供历史查询合并展示。
     * 每条任务 = 用户问题(role=1) + 最终汇报(role=0)；
     * 摘要行（round_no=0 且 summary 非空）属于内部压缩产物，不展示。
     */
    public List<Chat> loadHistoryAsChat(Integer userId, Integer sessionId) {
        List<CodeAgentMemory> all = codeAgentMemoryMapper.listBySession(userId, sessionId);
        List<Chat> result = new ArrayList<>();
        if (all == null || all.isEmpty()) {
            return result;
        }
        for (CodeAgentMemory m : all) {
            if (m.getSummary() != null && !m.getSummary().isBlank()) {
                continue; // 跳过压缩摘要行
            }
            result.add(Chat.builder()
                    .sessionId(sessionId)
                    .userId(userId)
                    .role(1)
                    .content(m.getUserQuestion())
                    .createTime(m.getCreateTime())
                    .build());
            if (m.getAgentSummary() != null && !m.getAgentSummary().isBlank()) {
                result.add(Chat.builder()
                        .sessionId(sessionId)
                        .userId(userId)
                        .role(0)
                        .content(m.getAgentSummary())
                        .createTime(m.getCreateTime())
                        .build());
            }
        }
        return result;
    }

    /**
     * 把 ReactAgent(skill 智能体) 的历史消息转成与 AiService 一致的消息列表(Chat)，供历史查询合并展示。
     * 若存在压缩摘要(react_conclusion)，以一条 AI 摘要消息置于最前，再加载摘要之后产生的增量 react_chat 消息；
     * role 与 AiService 一致：0=AI，1=用户。
     */
    public List<Chat> loadReactAgentHistoryAsChat(Integer userId, Integer sessionId) {
        List<Chat> result = new ArrayList<>();
        LambdaQueryWrapper<ReactConclusion> conclusionWrapper = new LambdaQueryWrapper<>();
        conclusionWrapper.eq(ReactConclusion::getSessionId, sessionId)
                .eq(ReactConclusion::getUserId, userId);
        ReactConclusion conclusion = reactConclusionMapper.selectOne(conclusionWrapper);

        LambdaQueryWrapper<ReactAgentChat> chatWrapper = new LambdaQueryWrapper<>();
        chatWrapper.eq(ReactAgentChat::getSessionId, sessionId)
                .eq(ReactAgentChat::getUserId, userId);
        if (conclusion != null && conclusion.getContent() != null
                && !conclusion.getContent().isBlank() && conclusion.getCreateTime() != null) {
            // 有压缩摘要：用一条 AI 摘要消息承载被压缩的历史，再加载摘要之后产生的增量消息
            result.add(Chat.builder()
                    .sessionId(sessionId)
                    .userId(userId)
                    .role(0)
                    .content("【React 智能体历史摘要】" + conclusion.getContent())
                    .createTime(conclusion.getCreateTime())
                    .build());
            chatWrapper.gt(ReactAgentChat::getCreateTime, conclusion.getCreateTime());
        }
        chatWrapper.orderByAsc(ReactAgentChat::getCreateTime);
        List<ReactAgentChat> chatList = reactChatMapper.selectList(chatWrapper);
        if (chatList != null) {
            for (ReactAgentChat c : chatList) {
                if (c.getContent() == null || c.getContent().isBlank()) {
                    continue;
                }
                result.add(Chat.builder()
                        .sessionId(sessionId)
                        .userId(userId)
                        .role(c.getRole() == 0 ? 0 : 1)
                        .content(c.getContent())
                        .createTime(c.getCreateTime())
                        .build());
            }
        }
        return result;
    }

    /**
     * 任务执行结束后保存一条任务记录（round_no 自动递增），并检查是否需要压缩。
     */
    @Transactional
    public void saveTask(Integer userId, Integer sessionId, String question, String agentSummary, Set<String> fileChanges) {
        CodeAgentMemory memory = CodeAgentMemory.builder()
                .userId(userId)
                .sessionId(sessionId)
                .roundNo(nextRoundNo(userId, sessionId))
                .userQuestion(question == null ? "" : question)
                .agentSummary(agentSummary == null ? "" : agentSummary)
                .fileChanges(fileChanges == null || fileChanges.isEmpty() ? null : String.join(", ", fileChanges))
                .createTime(LocalDateTime.now())
                .build();
        codeAgentMemoryMapper.insert(memory);
        compressIfNeeded(userId, sessionId);
    }

    /** 删除某会话的全部任务记忆（会话清理时联动调用） */
    @Transactional
    public void deleteBySession(Integer userId, Integer sessionId) {
        codeAgentMemoryMapper.deleteBySession(userId, sessionId);
    }

    private int nextRoundNo(Integer userId, Integer sessionId) {
        Integer max = codeAgentMemoryMapper.maxRoundNo(userId, sessionId);
        return (max == null ? 0 : max) + 1;
    }

    /**
     * 明细任务轮数超过阈值时，把最旧的若干轮压缩成摘要：
     * 保留最近 KEEP_RECENT_ROUNDS 轮明细，其余合并交给 Compressor；
     * 摘要 upsert 到摘要行（round_no=0），并删除被压缩的明细行。
     */
    private void compressIfNeeded(Integer userId, Integer sessionId) {
        List<CodeAgentMemory> all = codeAgentMemoryMapper.listBySession(userId, sessionId);
        List<CodeAgentMemory> details = new ArrayList<>();
        for (CodeAgentMemory m : all) {
            if (m.getSummary() == null || m.getSummary().isBlank()) {
                details.add(m);
            }
        }
        if (details.size() <= maxDetailRounds) {
            return;
        }
        int toCompress = details.size() - KEEP_RECENT_ROUNDS;
        StringBuilder sb = new StringBuilder();
        // 先拼接已有摘要，保证历史连续性
        for (CodeAgentMemory m : all) {
            if (m.getSummary() != null && !m.getSummary().isBlank()) {
                sb.append("历史摘要:\n").append(m.getSummary()).append("\n\n");
                break;
            }
        }
        List<Long> compressIds = new ArrayList<>();
        for (int i = 0; i < toCompress; i++) {
            CodeAgentMemory m = details.get(i);
            sb.append("第").append(m.getRoundNo()).append("轮任务\n")
                    .append("用户: ").append(m.getUserQuestion()).append("\n");
            if (m.getAgentSummary() != null && !m.getAgentSummary().isBlank()) {
                sb.append("结果: ").append(m.getAgentSummary()).append("\n");
            }
            if (m.getFileChanges() != null && !m.getFileChanges().isBlank()) {
                sb.append("改动: ").append(m.getFileChanges()).append("\n");
            }
            sb.append("\n");
            compressIds.add(m.getId());
        }
        String compressed = compressor.compress(sb.toString());

        // upsert 摘要行
        CodeAgentMemory summaryRow = null;
        for (CodeAgentMemory m : all) {
            if (m.getSummary() != null && !m.getSummary().isBlank()) {
                summaryRow = m;
                break;
            }
        }
        if (summaryRow != null) {
            summaryRow.setSummary(compressed);
            codeAgentMemoryMapper.updateById(summaryRow);
        } else {
            codeAgentMemoryMapper.insert(CodeAgentMemory.builder()
                    .userId(userId)
                    .sessionId(sessionId)
                    .roundNo(0)
                    .summary(compressed)
                    .createTime(LocalDateTime.now())
                    .build());
        }
        // 删除被压缩的明细行
        if (!compressIds.isEmpty()) {
            codeAgentMemoryMapper.deleteBatchIds(compressIds);
        }
    }
}
