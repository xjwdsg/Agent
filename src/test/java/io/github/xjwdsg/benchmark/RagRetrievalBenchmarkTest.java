package io.github.xjwdsg.benchmark;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.langchain4j.data.document.Metadata;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.openai.OpenAiEmbeddingModel;
import dev.langchain4j.model.scoring.ScoringModel;
import dev.langchain4j.rag.content.Content;
import dev.langchain4j.rag.content.retriever.ContentRetriever;
import dev.langchain4j.rag.content.retriever.EmbeddingStoreContentRetriever;
import dev.langchain4j.rag.query.Query;
import dev.langchain4j.store.embedding.qdrant.QdrantEmbeddingStore;
import io.github.xjwdsg.config.DashScope.DashScope;
import io.github.xjwdsg.service.LuceneBm25Index;
import io.github.xjwdsg.utils.RrfMerger;
import io.qdrant.client.QdrantClient;
import io.qdrant.client.QdrantGrpcClient;
import io.qdrant.client.grpc.Collections;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * RAG 检索消融评测基准（Benchmark 2）。
 * <p>
 * 对比 4 组检索策略在 65 条带干扰项语料 + 50 条分层评测集（EXACT 20 / SEMANTIC 20 / HYBRID 10）上的表现：
 * <ul>
 *   <li>G1：仅向量召回（Qdrant + text-embedding-v4）</li>
 *   <li>G2：仅词法召回（Lucene BM25 + CJKAnalyzer）</li>
 *   <li>G3：双路召回 + RRF 融合（k=60，复用线上 {@link RrfMerger}）</li>
 *   <li>G4：双路召回 + RRF 融合 + Rerank（DashScope qwen3-vl-rerank）</li>
 * </ul>
 * 隔离保证：Lucene 使用 {@code @TempDir} 临时目录；Qdrant 使用独立临时集合并在 {@code finally} 自动删除，
 * 绝不污染正式知识库。
 * </p>
 * <p>
 * 运行命令：
 * {@code mvn test -Dtest=RagRetrievalBenchmarkTest -Dgroups=benchmark -Dtest.excludedGroups=}
 * </p>
 */
@Tag("benchmark")
class RagRetrievalBenchmarkTest {

    private static final String EMBEDDING_MODEL_NAME = "text-embedding-v4";
    private static final String EMBEDDING_BASE_URL = "https://dashscope.aliyuncs.com/compatible-mode/v1";
    private static final int EMBEDDING_DIM = 1536;
    private static final String RERANK_MODEL_NAME = "qwen3-vl-rerank";

    private static final String QDRANT_HOST = "localhost";
    private static final int QDRANT_PORT = 6334;

    private static final int RECALL_TOP_K = 15;
    private static final int RRF_K = 60;
    private static final int EVAL_TOP_K = 5;
    private static final double PROD_RERANK_MIN_SCORE = 0.8;

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    @TempDir
    Path tempLuceneDir;

    record CorpusDoc(String docId, String topic, String text) {}
    record EvalQuery(String id, String category, String expectedDocId, String query) {}

    static final class StrategyMetrics {
        final String name;
        int total;
        int hit1;
        int hit5;
        double mrrSum;
        final List<Long> latenciesMs = new ArrayList<>();
        final Map<String, int[]> catStats = new LinkedHashMap<>(); // category -> [total, hit1, hit5]

        StrategyMetrics(String name) {
            this.name = name;
            catStats.put("EXACT", new int[3]);
            catStats.put("SEMANTIC", new int[3]);
            catStats.put("HYBRID", new int[3]);
        }

        void record(String category, List<String> retrievedDocIds, String expectedDocId, long latencyMs) {
            total++;
            latenciesMs.add(latencyMs);
            int[] cs = catStats.computeIfAbsent(category, k -> new int[3]);
            cs[0]++;

            int rank = -1;
            int limit = Math.min(EVAL_TOP_K, retrievedDocIds.size());
            for (int i = 0; i < limit; i++) {
                if (expectedDocId.equals(retrievedDocIds.get(i))) {
                    rank = i + 1;
                    break;
                }
            }
            if (rank == 1) {
                hit1++;
                cs[1]++;
            }
            if (rank >= 1 && rank <= EVAL_TOP_K) {
                hit5++;
                cs[2]++;
                mrrSum += 1.0 / rank;
            }
        }

        double hit1Rate() { return total == 0 ? 0 : (hit1 * 100.0 / total); }
        double hit5Rate() { return total == 0 ? 0 : (hit5 * 100.0 / total); }
        double mrr5() { return total == 0 ? 0 : (mrrSum / total); }
        double avgLatencyMs() {
            return latenciesMs.stream().mapToLong(Long::longValue).average().orElse(0);
        }
        long p95LatencyMs() {
            if (latenciesMs.isEmpty()) return 0;
            List<Long> sorted = new ArrayList<>(latenciesMs);
            java.util.Collections.sort(sorted);
            int idx = Math.min(sorted.size() - 1, (int) Math.ceil(sorted.size() * 0.95) - 1);
            return sorted.get(Math.max(0, idx));
        }
    }

    @Test
    void runRagAblationBenchmark() throws Exception {
        String apiKey = resolveDashScopeApiKey();
        assertNotNull(apiKey, "未找到 DashScope API Key（请配置环境变量 qwen / QWEN_API_KEY 或 application-local.yaml 的 qwen）");

        List<CorpusDoc> corpus = loadJson("/benchmark/rag-corpus.json", new TypeReference<>() {});
        List<EvalQuery> queries = loadJson("/benchmark/rag-queries-50.json", new TypeReference<>() {});
        assertFalse(corpus.isEmpty(), "语料库不能为空");
        assertFalse(queries.isEmpty(), "评测集不能为空");

        Map<String, String> textToDocId = new HashMap<>();
        for (CorpusDoc doc : corpus) {
            textToDocId.put(doc.text().trim(), doc.docId());
        }

        String tempCollection = "rag_eval_benchmark_" + System.currentTimeMillis();
        QdrantClient qdrantClient = new QdrantClient(
                QdrantGrpcClient.newBuilder(QDRANT_HOST, QDRANT_PORT, false).build());
        LuceneBm25Index bm25Index = new LuceneBm25Index(tempLuceneDir.toString());

        try {
            // 1. 创建隔离的临时 Qdrant 集合
            qdrantClient.createCollectionAsync(
                    tempCollection,
                    Collections.VectorParams.newBuilder()
                            .setSize(EMBEDDING_DIM)
                            .setDistance(Collections.Distance.Cosine)
                            .build()
            ).get();

            EmbeddingModel embeddingModel = OpenAiEmbeddingModel.builder()
                    .apiKey(apiKey)
                    .baseUrl(EMBEDDING_BASE_URL)
                    .modelName(EMBEDDING_MODEL_NAME)
                    .dimensions(EMBEDDING_DIM)
                    .timeout(Duration.ofSeconds(60))
                    .build();

            QdrantEmbeddingStore embeddingStore = QdrantEmbeddingStore.builder()
                    .collectionName(tempCollection)
                    .host(QDRANT_HOST)
                    .port(QDRANT_PORT)
                    .build();

            ScoringModel scoringModel = new DashScope(apiKey, RERANK_MODEL_NAME);

            // 2. 写入语料到 Qdrant（每批 10 条，兼容 DashScope batch 上限）+ 写入 Lucene BM25
            List<TextSegment> allSegments = new ArrayList<>(corpus.size());
            for (CorpusDoc doc : corpus) {
                Metadata meta = new Metadata();
                meta.put("docId", doc.docId());
                meta.put("topic", doc.topic());
                allSegments.add(TextSegment.from(doc.text(), meta));
            }

            long indexStart = System.currentTimeMillis();
            int batchSize = 10;
            for (int i = 0; i < allSegments.size(); i += batchSize) {
                List<TextSegment> batch = allSegments.subList(i, Math.min(i + batchSize, allSegments.size()));
                List<Embedding> embeddings = embeddingModel.embedAll(batch).content();
                embeddingStore.addAll(embeddings, batch);
            }
            bm25Index.indexDocument(999999, 1L, allSegments);
            long indexCostMs = System.currentTimeMillis() - indexStart;
            System.out.printf("%n[Benchmark] 语料入库完成：%d 条切片（Qdrant=%s + Lucene），耗时 %d ms%n",
                    corpus.size(), tempCollection, indexCostMs);

            // 使用 minScore=0.0 获取完整 Top-15 向量召回，公平对比排序与召回质量
            ContentRetriever vectorRetriever = EmbeddingStoreContentRetriever.builder()
                    .embeddingModel(embeddingModel)
                    .embeddingStore(embeddingStore)
                    .maxResults(RECALL_TOP_K)
                    .minScore(0.0)
                    .build();

            StrategyMetrics g1Vector = new StrategyMetrics("G1: 仅向量召回 (Qdrant)");
            StrategyMetrics g2Bm25 = new StrategyMetrics("G2: 仅词法召回 (Lucene BM25)");
            StrategyMetrics g3HybridRrf = new StrategyMetrics("G3: 双路召回 + RRF (k=60)");
            StrategyMetrics g4Rerank = new StrategyMetrics("G4: 双路 + RRF + Rerank");
            StrategyMetrics g4RerankStrict = new StrategyMetrics("G4b: 双路 + RRF + Rerank (minScore=0.8)");

            // 3. 逐题执行 4 组消融评测
            for (int idx = 0; idx < queries.size(); idx++) {
                EvalQuery q = queries.get(idx);

                // G1: Vector Only
                long t0 = System.nanoTime();
                List<Content> vectorResults = vectorRetriever.retrieve(Query.from(q.query()));
                long vecMs = (System.nanoTime() - t0) / 1_000_000;
                g1Vector.record(q.category(), extractDocIds(vectorResults, textToDocId), q.expectedDocId(), vecMs);

                // G2: BM25 Only
                long t1 = System.nanoTime();
                List<Content> bm25Results = bm25Index.search(q.query(), RECALL_TOP_K);
                long bm25Ms = (System.nanoTime() - t1) / 1_000_000;
                g2Bm25.record(q.category(), extractDocIds(bm25Results, textToDocId), q.expectedDocId(), bm25Ms);

                // G3: Hybrid + RRF
                long t2 = System.nanoTime();
                List<Content> rrfResults = RrfMerger.merge(vectorResults, bm25Results, RRF_K, RECALL_TOP_K);
                long rrfMergeMs = (System.nanoTime() - t2) / 1_000_000;
                long hybridMs = vecMs + bm25Ms + rrfMergeMs;
                g3HybridRrf.record(q.category(), extractDocIds(rrfResults, textToDocId), q.expectedDocId(), hybridMs);

                // G4: Hybrid + RRF + Rerank
                long t3 = System.nanoTime();
                List<TextSegment> segments = rrfResults.stream().map(Content::textSegment).toList();
                List<Double> scores = segments.isEmpty()
                        ? List.of()
                        : scoringModel.scoreAll(segments, q.query()).content();
                long rerankOnlyMs = (System.nanoTime() - t3) / 1_000_000;
                long totalRerankMs = hybridMs + rerankOnlyMs;

                List<Integer> order = new ArrayList<>();
                for (int i = 0; i < rrfResults.size(); i++) {
                    order.add(i);
                }
                order.sort((a, b) -> Double.compare(scores.get(b), scores.get(a)));

                List<Content> rerankedAll = new ArrayList<>(order.size());
                List<Content> rerankedStrict = new ArrayList<>(order.size());
                for (int pos : order) {
                    rerankedAll.add(rrfResults.get(pos));
                    if (scores.get(pos) >= PROD_RERANK_MIN_SCORE) {
                        rerankedStrict.add(rrfResults.get(pos));
                    }
                }
                g4Rerank.record(q.category(), extractDocIds(rerankedAll, textToDocId), q.expectedDocId(), totalRerankMs);
                g4RerankStrict.record(q.category(), extractDocIds(rerankedStrict, textToDocId), q.expectedDocId(), totalRerankMs);

                if ((idx + 1) % 10 == 0 || idx == queries.size() - 1) {
                    System.out.printf("[Benchmark] 进度: %d / %d%n", idx + 1, queries.size());
                }
            }

            // 4. 生成并输出 Markdown 报告
            List<StrategyMetrics> allMetrics = List.of(g1Vector, g2Bm25, g3HybridRrf, g4Rerank, g4RerankStrict);
            String report = buildMarkdownReport(corpus.size(), queries.size(), allMetrics);
            System.out.println("\n" + report);

            Path reportPath = Paths.get("target", "benchmark", "rag-benchmark-report.md");
            Files.createDirectories(reportPath.getParent());
            Files.writeString(reportPath, report, StandardCharsets.UTF_8);
            System.out.println("[Benchmark] 报告已写入: " + reportPath.toAbsolutePath());

        } finally {
            bm25Index.close();
            try {
                qdrantClient.deleteCollectionAsync(tempCollection).get();
                System.out.println("[Benchmark] 已清理临时 Qdrant 集合: " + tempCollection);
            } catch (Exception e) {
                System.err.println("[Benchmark] 清理临时 Qdrant 集合失败: " + e.getMessage());
            }
            qdrantClient.close();
        }
    }

    private static List<String> extractDocIds(List<Content> contents, Map<String, String> textToDocId) {
        List<String> ids = new ArrayList<>(contents.size());
        for (Content c : contents) {
            if (c == null || c.textSegment() == null) continue;
            String id = c.textSegment().metadata().getString("docId");
            if (id == null) {
                id = textToDocId.getOrDefault(c.textSegment().text().trim(), "UNKNOWN");
            }
            ids.add(id);
        }
        return ids;
    }

    private static String buildMarkdownReport(int corpusSize, int queryCount, List<StrategyMetrics> metrics) {
        StringBuilder sb = new StringBuilder();
        sb.append("## RAG 检索消融评测报告（").append(corpusSize).append(" 条语料 / ").append(queryCount).append(" 条评测集）\n\n");
        sb.append("### 1. 总体指标对比\n\n");
        sb.append("| 检索策略 | Hit@1 (Top-1 准确率) | Hit@5 (Recall@5) | MRR@5 | Avg Latency (ms) | P95 Latency (ms) |\n");
        sb.append("|---|---:|---:|---:|---:|---:|\n");
        for (StrategyMetrics m : metrics) {
            sb.append(String.format(Locale.ROOT,
                    "| %s | %.1f%% (%d/%d) | %.1f%% (%d/%d) | %.4f | %.1f | %d |\n",
                    m.name, m.hit1Rate(), m.hit1, m.total, m.hit5Rate(), m.hit5, m.total,
                    m.mrr5(), m.avgLatencyMs(), m.p95LatencyMs()));
        }

        sb.append("\n### 2. 分场景表现对比（EXACT 精确词 20 条 / SEMANTIC 语义改写 20 条 / HYBRID 混合干扰 10 条）\n\n");
        sb.append("| 检索策略 | EXACT Hit@1 / Hit@5 | SEMANTIC Hit@1 / Hit@5 | HYBRID Hit@1 / Hit@5 |\n");
        sb.append("|---|---|---|---|\n");
        for (StrategyMetrics m : metrics) {
            int[] ex = m.catStats.get("EXACT");
            int[] se = m.catStats.get("SEMANTIC");
            int[] hy = m.catStats.get("HYBRID");
            sb.append(String.format(Locale.ROOT,
                    "| %s | %.0f%% / %.0f%% | %.0f%% / %.0f%% | %.0f%% / %.0f%% |\n",
                    m.name,
                    pct(ex[1], ex[0]), pct(ex[2], ex[0]),
                    pct(se[1], se[0]), pct(se[2], se[0]),
                    pct(hy[1], hy[0]), pct(hy[2], hy[0])));
        }
        return sb.toString();
    }

    private static double pct(int num, int den) {
        return den == 0 ? 0.0 : (num * 100.0 / den);
    }

    private static <T> T loadJson(String classpathLocation, TypeReference<T> typeRef) throws IOException {
        try (InputStream in = RagRetrievalBenchmarkTest.class.getResourceAsStream(classpathLocation)) {
            if (in == null) {
                throw new IllegalStateException("未找到评测数据文件: " + classpathLocation);
            }
            return OBJECT_MAPPER.readValue(in, typeRef);
        }
    }

    private static String resolveDashScopeApiKey() {
        String key = System.getProperty("qwen");
        if (key == null || key.isBlank()) key = System.getenv("qwen");
        if (key == null || key.isBlank()) key = System.getenv("QWEN_API_KEY");
        if (key != null && !key.isBlank()) {
            return key.trim();
        }
        Path localYaml = Paths.get("src", "main", "resources", "application-local.yaml");
        if (Files.exists(localYaml)) {
            try {
                String content = Files.readString(localYaml, StandardCharsets.UTF_8);
                Matcher m = Pattern.compile("(?m)^qwen\\s*:\\s*['\"]?([^'\"\\r\\n#]+)['\"]?").matcher(content);
                if (m.find()) {
                    return m.group(1).trim();
                }
            } catch (IOException ignored) {
            }
        }
        return null;
    }
}
