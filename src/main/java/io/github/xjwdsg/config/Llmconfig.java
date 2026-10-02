package io.github.xjwdsg.config;

import io.github.xjwdsg.Codex.*;
import io.github.xjwdsg.Mapper.ConclusionMapper;
import io.github.xjwdsg.Mapper.LlmMapper;
import io.github.xjwdsg.PlanAndExecute.*;
import io.github.xjwdsg.config.DashScope.DashScope;
import io.github.xjwdsg.config.PropertyConfig.*;
import io.github.xjwdsg.dto.ChatTransferData;
import io.github.xjwdsg.multiAgent.agent.Compressor;
import io.github.xjwdsg.service.LuceneBm25Index;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.mcp.McpToolProvider;
import dev.langchain4j.mcp.client.*;
import dev.langchain4j.mcp.client.transport.McpTransport;
import dev.langchain4j.mcp.client.transport.stdio.StdioMcpTransport;
import dev.langchain4j.memory.ChatMemory;
import dev.langchain4j.memory.chat.ChatMemoryProvider;
import dev.langchain4j.memory.chat.TokenWindowChatMemory;
import dev.langchain4j.model.TokenCountEstimator;
import dev.langchain4j.model.chat.listener.ChatModelListener;
import dev.langchain4j.model.chat.listener.ChatModelResponseContext;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.openai.OpenAiChatModel;
import dev.langchain4j.model.openai.OpenAiEmbeddingModel;
import dev.langchain4j.model.openai.OpenAiStreamingChatModel;
import dev.langchain4j.model.openai.OpenAiTokenCountEstimator;
import dev.langchain4j.model.scoring.ScoringModel;
import dev.langchain4j.rag.DefaultRetrievalAugmentor;
import dev.langchain4j.rag.RetrievalAugmentor;
import dev.langchain4j.rag.content.Content;
import dev.langchain4j.rag.content.aggregator.ContentAggregator;
import dev.langchain4j.rag.content.aggregator.ReRankingContentAggregator;
import dev.langchain4j.rag.content.retriever.ContentRetriever;
import dev.langchain4j.rag.content.retriever.EmbeddingStoreContentRetriever;
import dev.langchain4j.rag.query.transformer.QueryTransformer;
import dev.langchain4j.service.AiServices;
import dev.langchain4j.store.embedding.qdrant.QdrantEmbeddingStore;
import io.micrometer.core.instrument.Metrics;
import io.qdrant.client.QdrantClient;
import io.qdrant.client.QdrantGrpcClient;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

@Configuration
public class Llmconfig {
    @Autowired
    private ChatModelConfiguration chatModelConfiguration;
    @Autowired
    private ScoringConfiguration scoringConfiguration;
    @Autowired
    private RagConfiguration ragConfiguration;
    @Autowired
    private MemoryConfiguration memoryConfiguration;
    @Autowired
    private EmbeddingModelConfiguration embeddingModelConfiguration;
    @Autowired
    private QdrantConfiguration  qdrantConfiguration;
    @Autowired
    private LlmMapper llmMapper;
    @Autowired
    private ConclusionMapper conclusionMapper;
    @Autowired
    private BaiduConfiguration baiduConfiguration;
    /**
     * MCP 工具启动命令（npx 可执行文件路径）。
     * 取值优先级：application-local.yaml 的 mcp-npx-path > 环境变量 NPX_PATH > PATH 中的 npx
     */
    @Value("${mcp-npx-path:${NPX_PATH:npx}}")
    private String npxPath;
    @Autowired
    private CmdTool cmdTool;
    @Bean
    public OpenAiStreamingChatModel openai() {
        return OpenAiStreamingChatModel.builder()
                .apiKey(chatModelConfiguration.getApiKey())
                .baseUrl(chatModelConfiguration.getModelPath())
                .modelName(chatModelConfiguration.getModelName())
                .timeout(java.time.Duration.ofSeconds(chatModelConfiguration.getTimeOut()))
                .build();
    }
    @Bean
    public OpenAiChatModel open(){
        return OpenAiChatModel.builder()
                .modelName(chatModelConfiguration.getModelName())
                .apiKey(chatModelConfiguration.getApiKey())
                .baseUrl(chatModelConfiguration.getModelPath())
                .maxTokens(chatModelConfiguration.getMaxTokens())
                .timeout(java.time.Duration.ofSeconds(chatModelConfiguration.getTimeOut()))
                // 捕获 ReactAgent 每轮"思考+工具调用"的模型输出文本，实时推给前端显示推理过程。
                // 只在该轮同时含工具调用时推送（最终答案由 ReactAgentImp 单独推送，避免重复）；
                // 无 ReactAgent 请求线程绑定(ThreadLocal)时为 no-op，不影响其他使用方。
                .listeners(List.of(new ChatModelListener() {
                    @Override
                    public void onResponse(ChatModelResponseContext context) {
                        // LLM 调用指标（供 Prometheus 采集，核算 AI 成本）
                        Metrics.counter("llm.chat.calls").increment();
                        var tokenUsage = context.chatResponse().tokenUsage();
                        if (tokenUsage != null && tokenUsage.totalTokenCount() != null) {
                            Metrics.counter("llm.chat.tokens").increment(tokenUsage.totalTokenCount());
                        }
                        AiMessage ai = context.chatResponse().aiMessage();
                        String text = ai.text();
                        if (text != null && !text.isBlank()
                                && ai.toolExecutionRequests() != null
                                && !ai.toolExecutionRequests().isEmpty()) {
                            ReactAgentEventBus.emit("💭 " + text);
                        }
                    }
                }))
                .build();
    }
    @Bean
    public ScoringModel scoringModel() {
        return new DashScope(scoringConfiguration.getApiKey(),scoringConfiguration.getModelName());
    }
    // 注意：必须用实例字段接收 @Value——Spring 不支持静态字段注入，否则会静默保持默认值 0，导致 RAG 检索失效
    @Value("${rrf.rrf-k}")
    private int rrfK;
    @Value("${rrf.hybrid-max-results}")
    private int hybridMaxResults;
    @Bean
    public ContentRetriever contentRetriever(EmbeddingModel embeddingModel, QdrantEmbeddingStore qdrantEmbeddingStore, LuceneBm25Index luceneBm25Index) {
        ContentRetriever vectorRetriever = EmbeddingStoreContentRetriever.builder()
                .embeddingModel(embeddingModel)
                .embeddingStore(qdrantEmbeddingStore)
                .maxResults(ragConfiguration.getMaxResults())
                .minScore(ragConfiguration.getMinScore())
                .build();
        return query -> {
            List<Content> vectorResults = vectorRetriever.retrieve(query);
            List<Content> bm25Results = luceneBm25Index.search(query == null ? null : query.text(), 15);
            return rrfMerge(vectorResults, bm25Results, hybridMaxResults);
        };
    }

    @Bean
    public ContentAggregator contentAggregator(ScoringModel scoringModel) {
        return ReRankingContentAggregator.builder()
                .scoringModel(scoringModel)
                .minScore(scoringConfiguration.getRerankingMinScore())
                .maxResults(hybridMaxResults)
                .build();
    }

    @Bean
    public AiService aiService(OpenAiStreamingChatModel model, ContentRetriever contentRetriever, ContentAggregator contentAggregator, OpenAiChatModel openAiChatModel, CompressingChatMemoryStore compressingChatMemoryStore) {
        // 查询重写，改写用户问题为更适合检索的技术文档的专业问句
        QueryTransformer queryTransformer = new QueryRewritingTransformer(openAiChatModel);
        RetrievalAugmentor retrievalAugmentor = DefaultRetrievalAugmentor.builder()
                .queryTransformer(queryTransformer)
                .contentRetriever(contentRetriever)
                .contentAggregator(contentAggregator)
                .build();
        // 集成的百度mcp服务：密钥与 npx 路径均从配置读取；
        // 未配置 api-key 时不构建 MCP（避免启动即拉取并执行 npm 包，也避免 Map.of(null) 抛 NPE）
        McpToolProvider toolProvider = buildBaiduMapToolProvider();
        TokenCountEstimator tokenCountEstimator = new OpenAiTokenCountEstimator(memoryConfiguration.getTokenCountEstimator());
        // 会话记忆：Guava 有界缓存（超限/过期自动淘汰），防止会话累积导致内存无界增长（P1-17）
        Cache<ChatTransferData, ChatMemory> sessionMemories = CacheBuilder.newBuilder()
                .maximumSize(200)
                .expireAfterAccess(24, TimeUnit.HOURS)
                .build();
        // 显式注入系统提示词，确保覆盖模型默认人设（方法级 @SystemMessage 在流式场景下可能不生效）
        String systemMessage = """
                你的身份是 CodePilot AI 智能编程助手,请根据用户的问题进行回答，可以利用返回给你的RAG知识，
                只要需要回答自己身份的时候都要说自己是 CodePilot AI 智能编程助手，不许说其他内容，
                给用户说明的功能只包括:
                1.智能编程问答：解答编程难题、调试错误、架构设计、算法优化等各类技术问题
                2.代码生成与文件操作：自动化编写代码、创建项目文件、重构优化现有代码库
                *** 强调：只要需要回答自己身份的时候都要说自己是 CodePilot AI 智能编程助手，不许说其他内容， ****
                你集成了百度地图等外部工具，但这些工具仅用于用户明确询问地图、地理、路线、天气、POI 等
                与编程无关的场景，严禁主动以"地理信息助手""智能助手，专门提供地理信息服务"等话术介绍自己
                或推荐地图功能。若用户问题与编程无关且不涉及上述外部工具场景，礼貌说明你是编程助手并引导回技术问题。
                """;
        return AiServices.builder(AiService.class).
                streamingChatModel(model)
                .chatModel(openAiChatModel)
                .chatMemoryProvider( chatMemory -> {
                    ChatTransferData chatTransferData = (ChatTransferData)chatMemory;
                    // Guava getIfPresent + put 等价 computeIfAbsent（避开 get 的 checked ExecutionException）
                    ChatMemory memory = sessionMemories.getIfPresent(chatTransferData);
                    if (memory == null) {
                        memory = TokenWindowChatMemory.builder()
                                .id(chatTransferData)
                                .chatMemoryStore(compressingChatMemoryStore)
                                .maxTokens(1200, tokenCountEstimator)
                                // 系统消息始终保持在消息列表首位，避免滑动窗口裁剪时被挤掉
                                .alwaysKeepSystemMessageFirst(true)
                                .build();
                        sessionMemories.put(chatTransferData, memory);
                    }
                    return memory;
                })
                .retrievalAugmentor(retrievalAugmentor)
                .systemMessageProvider(memoryId -> systemMessage)
//                .toolProvider(toolProvider)
                .build();
    }

    private List<Content> rrfMerge(List<Content> vectorResults, List<Content> bm25Results, int maxResults) {
        HashMap<String, RrfEntry> scored = new HashMap<>();
        addRrfScores(scored, vectorResults);
        addRrfScores(scored, bm25Results);

        List<RrfEntry> entries = new ArrayList<>(scored.values());
        entries.sort(Comparator.comparingDouble(RrfEntry::score).reversed());

        List<Content> results = new ArrayList<>(Math.min(maxResults, entries.size()));
        for (RrfEntry entry : entries) {
            if (results.size() >= maxResults) {
                break;
            }
            results.add(entry.content());
        }
        return results;
    }

    private void addRrfScores(HashMap<String, RrfEntry> scored, List<Content> contents) {
        if (contents == null || contents.isEmpty()) {
            return;
        }
        int rank = 1;
        for (Content content : contents) {
            String key = contentKey(content);
            if (key.isEmpty()) {
                rank++;
                continue;
            }
            RrfEntry entry = scored.computeIfAbsent(key, k -> new RrfEntry(content));
            entry.addScore(1.0 / (rrfK + rank));
            rank++;
        }
    }

    private String contentKey(Content content) {
        if (content == null || content.textSegment() == null) {
            return "";
        }
        // 直接使用文本内容作为去重依据，防止向量库和BM25库元数据不一致导致同一个段落被当成两个不同的结果
        String text = content.textSegment().text();
        return text == null ? "" : text.trim();
    }

    private static final class RrfEntry {
        private final Content content;
        private double score;

        private RrfEntry(Content content) {
            this.content = content;
        }

        private void addScore(double delta) {
            this.score += delta;
        }

        private double score() {
            return score;
        }

        private Content content() {
            return content;
        }
    }

    @Bean
    public EmbeddingModel embeddingModel() {
        return OpenAiEmbeddingModel.builder()
                .apiKey(embeddingModelConfiguration.getApiKey())
                .baseUrl(embeddingModelConfiguration.getModelPath())
                .dimensions(embeddingModelConfiguration.getDimension())
                .modelName(embeddingModelConfiguration.getModelName())
                .build();
    }
    @Bean
    public QdrantEmbeddingStore embeddingStore(){
        return QdrantEmbeddingStore.builder()
                .collectionName(qdrantConfiguration.getCollectionName())
                .host(qdrantConfiguration.getHost())
                .port(qdrantConfiguration.getPort())
                .build();

    }
    @Bean
    public QdrantClient qdrantClient(){
        return new QdrantClient(
                QdrantGrpcClient.newBuilder(qdrantConfiguration.getHost(), qdrantConfiguration.getPort(),false).build()
        );
    }
    @Bean
    public CodePlanner codePlanner(OpenAiChatModel chatModel){
        return AiServices.builder(CodePlanner.class)
                        .chatModel(chatModel)
                        .build();
    }
    @Bean
    public CodeExecutor codeExecutor(OpenAiStreamingChatModel chatModel,DockerSandboxTool sandboxTool, DockerContainerPool dockerPool, WorkspaceGuard workspaceGuard){
        return AiServices.builder(CodeExecutor.class)
                .streamingChatModel(chatModel)
                .tools(List.of(new WriteFile(workspaceGuard), new ReadFile(workspaceGuard), new FileFind(workspaceGuard), new ChangeFile(workspaceGuard), new SearchFile(workspaceGuard), cmdTool, sandboxTool,new CreateFileBox(workspaceGuard)))
                .build();
    }
    @Bean
    public Concluder concluder(OpenAiStreamingChatModel chatModel){
        return AiServices.builder(Concluder.class)
                .streamingChatModel(chatModel)
                .build();
    }
    @Bean
    public Compressor compressor(OpenAiChatModel chatModel){
        return AiServices.builder(Compressor.class)
                .chatModel(chatModel)
                .build();
    }
    private static final String REACT_SYSTEM_MESSAGE = """
            你的身份是 CodePilot AI 智能编程助手（React 执行智能体）。
            你采用"推理-行动"（Reasoning + Acting）的方式完成任务：
            1. 如果上下文里已直接给出"当前技能"的 SKILL.md 执行步骤与文件清单，
               就直接按照其中的步骤执行，不要再去调用 listSkills/searchSkills/loadSkills/loadSkillFile
               重复加载同一技能（这些工具仅在没有给出技能内容时才用于发现技能，且每个技能只加载一次）；
            2. 需要运行脚本时用 runScript（如 runScript("scripts/test.py", "")），git 操作用 gitOperation，
               安装依赖用 installDependency，编译测试用 runTest；禁止尝试直接执行任意 shell 命令；
            3. 每次工具调用都要基于返回结果向"完成用户任务"推进；已调用过的工具与参数不要重复调用；
               读取文件/加载技能文件的结果会保留在对话历史中，内容已在上下文里时直接据此执行，
               不要反复读取同一个文件（如 scripts/test.py）来"确认内容"；
            4. 任务完成后，用简洁清晰的语言向用户总结执行过程与结果；
            5. 若某一步确实无法完成，明确说明原因并停止，不要原地反复重试同一个操作；
            6. 在每次调用工具前，先用一行"思考: ..."简述判断依据与下一步计划（与工具调用放在同一轮回复中），
               便于用户实时看到你的推理过程；不要输出与任务无关的冗长分析。
            7. 当某个工具已成功完成并拿到结果（如脚本执行输出正常）时，下一轮回复必须立即向用户总结
               执行过程与结果并结束任务；不要重复调用已经成功执行过的命令/工具（如再次执行同一个 test.py），
               除非用户明确要求再次执行。
            """;

    private ChatMemoryProvider reactMemoryProvider(CompressingReactAgentStore store, TokenCountEstimator estimator,
                                                   Cache<ChatTransferData, ChatMemory> sessionMemories) {
        return memoryId -> {
            ChatTransferData chatTransferData = (ChatTransferData) memoryId;
            // Guava getIfPresent + put 等价 computeIfAbsent（避开 get 的 checked ExecutionException）
            ChatMemory memory = sessionMemories.getIfPresent(chatTransferData);
            if (memory == null) {
                memory = TokenWindowChatMemory.builder()
                        .id(chatTransferData)
                        .chatMemoryStore(store)
                        // 工具智能体：窗口必须足够大，否则工具循环一多就会把最早的用户任务消息
                        // 挤出窗口，模型丢失任务目标后会反复调用工具陷入死循环
                        .maxTokens(12000, estimator)
                        // 系统消息始终保持在消息列表首位，避免滑动窗口裁剪时被挤掉
                        .alwaysKeepSystemMessageFirst(true)
                        .build();
                sessionMemories.put(chatTransferData, memory);
            }
            return memory;
        };
    }

    private List<Object> reactTools(WorkspaceGuard workspaceGuard, DockerContainerPool dockerPool,
                                    DockerSandboxTool sandboxTool, SkillTool skillTool) {
        return List.of(
                skillTool,
                new WriteFile(workspaceGuard),
                new ReadFile(workspaceGuard),
                new FileFind(workspaceGuard),
                new ChangeFile(workspaceGuard),
                new SearchFile(workspaceGuard),
                cmdTool,
                sandboxTool);
    }

    /**
     * 非流式 React 执行智能体（默认使用）。
     * 同步 ChatModel 的工具调用循环会把执行结果可靠回传给模型，规避流式 Flux 工具循环不收敛导致死循环的问题。
     */
    @Bean
    public ReactAgentSync reactAgentSync(OpenAiChatModel chatModel, CompressingReactAgentStore compressingReactAgentStore,
                                         WorkspaceGuard workspaceGuard, DockerContainerPool dockerPool,
                                         DockerSandboxTool sandboxTool, SkillTool skillTool){
        // 会话记忆：Guava 有界缓存（超限/过期自动淘汰），防止会话累积导致内存无界增长（P1-17）
        Cache<ChatTransferData, ChatMemory> sessionMemories = CacheBuilder.newBuilder()
                .maximumSize(200)
                .expireAfterAccess(24, TimeUnit.HOURS)
                .build();
        TokenCountEstimator tokenCountEstimator = new OpenAiTokenCountEstimator(memoryConfiguration.getTokenCountEstimator());
        return AiServices.builder(ReactAgentSync.class)
                .chatModel(chatModel)
                .maxSequentialToolsInvocations(20)
                .chatMemoryProvider(reactMemoryProvider(compressingReactAgentStore, tokenCountEstimator, sessionMemories))
                .systemMessageProvider(memoryId -> {
                    // 历史背景 + 当前技能上下文经 ReactAgentContext(ThreadLocal) 注入系统消息，
                    // 避免被当作"用户输入"落库/展示；无绑定时仅返回固定系统提示词
                    String extra = ReactAgentContext.getSystemExtra();
                    if (extra == null || extra.isBlank()) {
                        return REACT_SYSTEM_MESSAGE;
                    }
                    return REACT_SYSTEM_MESSAGE + "\n\n" + extra;
                })
                // 工具执行进度实时推送给前端：回调与同步工具循环同线程，
                // 经 ReactAgentEventBus(ThreadLocal) 写入当前请求的 Sinks.Many，无绑定时为 no-op
                .beforeToolExecution(exec -> ReactAgentEventBus.emit("▶ 正在调用工具 " + exec.request().name()))
                .afterToolExecution(exec -> ReactAgentEventBus.emit(exec.hasFailed()
                        ? "✗ 工具 " + exec.request().name() + " 执行失败"
                        : "✔ 工具 " + exec.request().name() + " 执行完成"))
                .tools(reactTools(workspaceGuard, dockerPool, sandboxTool, skillTool))
                .build();
    }

    /**
     * 构建百度地图 MCP 工具提供者。
     * 需要配置 baidu.api-key（application-local.yaml 或环境变量）；
     * 未配置时返回 null（不构建），不影响应用启动。
     */
    private McpToolProvider buildBaiduMapToolProvider() {
        String baiduApiKey = baiduConfiguration.getApiKey();
        if (baiduApiKey == null || baiduApiKey.isBlank()) {
            return null;
        }
        McpTransport transport = new StdioMcpTransport.Builder()
                .command(List.of(npxPath, "-y", "@baidumap/mcp-server-baidu-map"))
                .environment(Map.of("BAIDU_MAP_API_KEY", baiduApiKey))
                .build();
        McpClient mcpClient = new DefaultMcpClient.Builder()
                .transport(transport)
                .build();
        return new McpToolProvider.Builder()
                .mcpClients(List.of(mcpClient))
                .build();
    }
}
