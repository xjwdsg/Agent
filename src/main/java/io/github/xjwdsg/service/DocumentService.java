package io.github.xjwdsg.service;

import io.github.xjwdsg.Mapper.DocumentMapper;
import io.github.xjwdsg.bean.Result;
import io.github.xjwdsg.dto.Document;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import dev.langchain4j.data.document.DocumentSplitter;
import dev.langchain4j.data.document.loader.FileSystemDocumentLoader;
import dev.langchain4j.data.document.parser.apache.tika.ApacheTikaDocumentParser;
import dev.langchain4j.data.document.splitter.DocumentByParagraphSplitter;
import dev.langchain4j.data.document.splitter.DocumentBySentenceSplitter;
import dev.langchain4j.data.document.splitter.DocumentSplitters;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.store.embedding.EmbeddingMatch;
import dev.langchain4j.store.embedding.EmbeddingSearchRequest;
import dev.langchain4j.store.embedding.EmbeddingSearchResult;
import dev.langchain4j.store.embedding.filter.Filter;
import dev.langchain4j.store.embedding.qdrant.QdrantEmbeddingStore;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Pattern;

import org.springframework.util.StringUtils;

import static dev.langchain4j.store.embedding.filter.Filter.and;
import static dev.langchain4j.store.embedding.filter.MetadataFilterBuilder.metadataKey;

@Slf4j
@Service
public class DocumentService {
    /**
     * 需要剔除的非法字符：
     * - C0 控制字符（保留 \t \n \r）
     * - DEL(\u007F) 与 C1 控制字符(\u0080-\u009F，含 NEL)
     * - 零宽空格/连字、LRM/RLM(\u200B-\u200F)
     * - BOM(\uFEFF)
     */
    private static final Pattern INVALID_CHARS = Pattern.compile(
            "[\\x00-\\x08\\x0B\\x0C\\x0E-\\x1F"
                    + "\\x7F-\\x9F"
                    + "\\u200B-\\u200F"
                    + "\\uFEFF"
                    + "]");

    /**
     * LLM 动态切割参数：
     * - LLM_SPLIT_MAX_CHARS：单个片段目标最大长度（汉字），与递归切割 500 保持一致
     * - LLM_BATCH_MAX_CHARS：单次喂给大模型的文本上限（按段落分批），防止超长文档
     *   超出模型的输出 token 限制导致 JSON 被截断
     */
    private static final int LLM_SPLIT_MAX_CHARS = 500;
    private static final int LLM_BATCH_MAX_CHARS = 3000;

    @Autowired
    private EmbeddingModel embeddingModel;
    @Autowired
    private QdrantEmbeddingStore qdrantEmbeddingStore;
    @Autowired
    private LuceneBm25Index luceneBm25Index;
    @Autowired
    private DocumentMapper documentMapper;
    @Autowired
    private dev.langchain4j.model.openai.OpenAiChatModel chatModel;
    @Async("asyncExecutor")
    public CompletableFuture<Result> splitByRecursive(Integer userid, String FileName, Long documentId){
        try {
            // 1) 入参校验
            Objects.requireNonNull(userid, "userId不能为空");
            Objects.requireNonNull(documentId, "documentId不能为空");
            if (!StringUtils.hasText(FileName)) {
                throw new IllegalArgumentException("文件名不能为空");
            }
            log.info("开始分割文档:{},切割方式是:{}",FileName,"递归分割，最大片段长度500,重叠80");
            DocumentSplitter documentSplitter = DocumentSplitters.recursive(500,80);
//        EmbeddingStoreIngestor ingestor = EmbeddingStoreIngestor.builder()
//                .embeddingModel(embeddingModel)
//                .embeddingStore(qdrantEmbeddingStore)
//                .documentTransformer(Document -> {
//                    Document.metadata().put("userId",userid);
//                    Document.metadata().put("documentId",documentId);
//                    return Document;
//                })
//                .build();
//
            Path path = Paths.get(FileName);
            dev.langchain4j.data.document.Document document = FileSystemDocumentLoader.loadDocument(path, new ApacheTikaDocumentParser());
            dev.langchain4j.data.document.Document cleanedDocument = cleanDocumentContent(document,userid);
            List<TextSegment> splitDocuments = documentSplitter.split(cleanedDocument);
            if (splitDocuments == null || splitDocuments.isEmpty()) {
                return CompletableFuture.completedFuture(Result.fail("文档分割结果为空"));
            }

            // 2) 先删后插保证幂等：
            //    - Qdrant：按 userId+documentId 清理旧向量
            //    - Lucene：indexDocument 内部已按 documentKey 先删后插
            try {
                qdrantEmbeddingStore.removeAll(and(
                        metadataKey("userId").isEqualTo(userid),
                        metadataKey("documentId").isEqualTo(documentId)
                ));
            } catch (Exception e) {
                log.warn("清理Qdrant旧数据失败，将直接覆盖 userId={}, documentId={}", userid, documentId, e);
            }

            // 3) 先写 Lucene
            luceneBm25Index.indexDocument(userid, documentId, splitDocuments);

            // 4) 逐个向量化入库，任一失败则回滚本次写入
            try {
                for (TextSegment segment : splitDocuments) {
                    // 把元数据放进每个片段
                    segment.metadata().put("userId", userid);
                    segment.metadata().put("documentId", documentId);
                    // 直接向量化入库 → 不做任何切割！
                    qdrantEmbeddingStore.add(
                            embeddingModel.embed(segment).content(),
                            segment
                    );
                }
            } catch (Exception e) {
                log.error("向量化入库失败，开始回滚 userId={}, documentId={}", userid, documentId, e);
                rollback(userid, documentId, FileName);
                return CompletableFuture.completedFuture(Result.fail("文档分割失败(已回滚): " + e.getMessage()));
            }

            log.info("文档分割完成"+FileName);
            return CompletableFuture.completedFuture(Result.ok("文档分割完成",null));
        } catch (Exception e) {
            log.error("分割文档失败 userId={}, documentId={}, file={}", userid, documentId, FileName, e);
            return CompletableFuture.completedFuture(Result.fail("分割失败: " + e.getMessage()));
        }
    }

    /**
     * 失败补偿：清理本次已写入的数据，保证 DB / Lucene / Qdrant / 磁盘文件四处一致。
     */
    private void rollback(Integer userId, Long documentId, String filePath) {
        try {
            luceneBm25Index.deleteByDocument(userId, documentId);
        } catch (Exception e) {
            log.error("回滚Lucene索引失败 userId={}, documentId={}", userId, documentId, e);
        }
        try {
            qdrantEmbeddingStore.removeAll(and(
                    metadataKey("userId").isEqualTo(userId),
                    metadataKey("documentId").isEqualTo(documentId)
            ));
        } catch (Exception e) {
            log.error("回滚Qdrant向量失败 userId={}, documentId={}", userId, documentId, e);
        }
        cleanupUpload(userId, documentId, filePath);
    }

    /**
     * 上传失败兜底清理：删除 DB 元数据行 + 磁盘上传文件（防止孤儿数据）。
     * 供 rollback（切分失败）与 DocumentController（线程池拒绝）共用。
     */
    public void cleanupUpload(Integer userId, Long documentId, String filePath) {
        try {
            documentMapper.deleteDocumentByUserIdAndDocumentId(userId, documentId);
        } catch (Exception e) {
            log.error("回滚DB元数据失败 userId={}, documentId={}", userId, documentId, e);
        }
        if (filePath != null && !filePath.isBlank()) {
            try {
                java.nio.file.Files.deleteIfExists(java.nio.file.Paths.get(filePath));
            } catch (Exception e) {
                log.error("回滚删除上传文件失败: {}", filePath, e);
            }
        }
    }
    private void examineContent(Integer userid, String FileName, Long documentId){
        Objects.requireNonNull(userid, "userId不能为空");
        Objects.requireNonNull(documentId, "documentId不能为空");
        if (!StringUtils.hasText(FileName)) {
            throw new IllegalArgumentException("文件名不能为空");
        }
    }
    private CompletableFuture<Result> commonField(Integer userid, String FileName, Long documentId,DocumentSplitter documentSplitter){
        Path path = Paths.get(FileName);
        dev.langchain4j.data.document.Document document = FileSystemDocumentLoader.loadDocument(path, new ApacheTikaDocumentParser());
        dev.langchain4j.data.document.Document cleanedDocument = cleanDocumentContent(document,userid);
        List<TextSegment> splitDocuments = documentSplitter.split(cleanedDocument);
        if (splitDocuments == null || splitDocuments.isEmpty()) {
            return CompletableFuture.completedFuture(Result.fail("文档分割结果为空"));
        }
        // 2) 先删后插保证幂等：
        //    - Qdrant：按 userId+documentId 清理旧向量
        //    - Lucene：indexDocument 内部已按 documentKey 先删后插
        try {
            qdrantEmbeddingStore.removeAll(and(
                    metadataKey("userId").isEqualTo(userid),
                    metadataKey("documentId").isEqualTo(documentId)
            ));
        } catch (Exception e) {
            log.warn("清理Qdrant旧数据失败，将直接覆盖 userId={}, documentId={}", userid, documentId, e);
        }

        // 3) 先写 Lucene
        luceneBm25Index.indexDocument(userid, documentId, splitDocuments);

        // 4) 逐个向量化入库，任一失败则回滚本次写入
        try {
            for (TextSegment segment : splitDocuments) {
                // 把元数据放进每个片段
                segment.metadata().put("userId", userid);
                segment.metadata().put("documentId", documentId);
                // 直接向量化入库 → 不做任何切割！
                qdrantEmbeddingStore.add(
                        embeddingModel.embed(segment).content(),
                        segment
                );
            }
        } catch (Exception e) {
            log.error("向量化入库失败，开始回滚 userId={}, documentId={}", userid, documentId, e);
            rollback(userid, documentId, FileName);
            return CompletableFuture.completedFuture(Result.fail("文档分割失败(已回滚): " + e.getMessage()));
        }

        log.info("文档分割完成"+FileName);
        return CompletableFuture.completedFuture(Result.ok("文档分割完成",null));
    }
    @Async("asyncExecutor")
    public CompletableFuture<Result> splitByParagraph(Integer userid, String FileName, Long documentId){
        try {
            // 1) 入参校验
            examineContent(userid,FileName,documentId);
            log.info("开始分割文档:{},切割方式是:{}",FileName,"按段落切割,最大片段长度1024,重叠150");
            DocumentSplitter documentSplitter = new DocumentByParagraphSplitter(1024,150);
            return commonField(userid,FileName,documentId,documentSplitter);
        }catch (Exception e) {
            log.error("分割文档失败 userId={}, documentId={}, file={}", userid, documentId, FileName, e);
            return CompletableFuture.completedFuture(Result.fail("分割失败: " + e.getMessage()));
        }
    }
    @Async("asyncExecutor")
    public CompletableFuture<Result> splitBySentence(Integer userid, String FileName, Long documentId){
        try {
            // 1) 入参校验
            examineContent(userid,FileName,documentId);
            log.info("开始分割文档:{},切割方式是:{}",FileName,"递归分割，最大片段长度500,重叠80");
            DocumentSplitter documentSplitter = new DocumentBySentenceSplitter(512,50);
            return commonField(userid,FileName,documentId,documentSplitter);
        }catch (Exception e) {
            log.error("分割文档失败 userId={}, documentId={}, file={}", userid, documentId, FileName, e);
            return CompletableFuture.completedFuture(Result.fail("分割失败: " + e.getMessage()));
        }
    }
    @Async("asyncExecutor")
    public CompletableFuture<Result> splitByLlm(Integer userid, String FileName, Long documentId){
        try {
            // 1) 入参校验
            examineContent(userid,FileName,documentId);
            log.info("开始分割文档:{},切割方式是:{}",FileName,"LLM动态切割");

            // 2) 加载并清洗文档内容
            Path path = Paths.get(FileName);
            dev.langchain4j.data.document.Document document = FileSystemDocumentLoader.loadDocument(path, new ApacheTikaDocumentParser());
            dev.langchain4j.data.document.Document cleanedDocument = cleanDocumentContent(document,userid);

            // 3) 大模型自动阅读文本，按自身语义判断返回 JSON 格式的切割结果，程序解析 JSON 得到片段
            List<TextSegment> splitDocuments = splitByLlmContent(cleanedDocument.text());
            if (splitDocuments == null || splitDocuments.isEmpty()) {
                return CompletableFuture.completedFuture(Result.fail("LLM切割结果为空"));
            }
            log.info("LLM动态切割完成，共 {} 个片段", splitDocuments.size());

            // 4) 先删后插保证幂等：Qdrant 按 userId+documentId 清理旧向量，Lucene 内部已先删后插
            try {
                qdrantEmbeddingStore.removeAll(and(
                        metadataKey("userId").isEqualTo(userid),
                        metadataKey("documentId").isEqualTo(documentId)
                ));
            } catch (Exception e) {
                log.warn("清理Qdrant旧数据失败，将直接覆盖 userId={}, documentId={}", userid, documentId, e);
            }

            // 5) 先写 Lucene BM25
            luceneBm25Index.indexDocument(userid, documentId, splitDocuments);

            // 6) 逐个向量化入库，任一失败则回滚本次写入
            try {
                for (TextSegment segment : splitDocuments) {
                    // 把元数据放进每个片段
                    segment.metadata().put("userId", userid);
                    segment.metadata().put("documentId", documentId);
                    qdrantEmbeddingStore.add(
                            embeddingModel.embed(segment).content(),
                            segment
                    );
                }
            } catch (Exception e) {
                log.error("向量化入库失败，开始回滚 userId={}, documentId={}", userid, documentId, e);
                rollback(userid, documentId, FileName);
                return CompletableFuture.completedFuture(Result.fail("文档分割失败(已回滚): " + e.getMessage()));
            }

            log.info("文档分割完成 "+FileName);
            return CompletableFuture.completedFuture(Result.ok("文档分割完成",null));
        } catch (Exception e) {
            log.error("分割文档失败 userId={}, documentId={}, file={}", userid, documentId, FileName, e);
            return CompletableFuture.completedFuture(Result.fail("分割失败: " + e.getMessage()));
        }
    }

    /**
     * 将清洗后的文本按段落分批，逐批交给大模型做语义切割，汇总所有片段返回。
     * 分批是为了控制单次调用喂给模型的文本量，避免超长文档突破模型输出 token 上限导致 JSON 截断。
     */
    private List<TextSegment> splitByLlmContent(String text) {
        List<String> batches = splitIntoBatches(text, LLM_BATCH_MAX_CHARS);
        List<TextSegment> segments = new ArrayList<>();
        for (int i = 0; i < batches.size(); i++) {
            List<TextSegment> batchSegments = llmSplitBatch(batches.get(i), i);
            if (batchSegments != null) {
                segments.addAll(batchSegments);
            }
        }
        return segments;
    }

    /**
     * 单批文本交给大模型切割：大模型返回 JSON，程序解析成片段列表。
     * 连续解析失败则降级为按段落切割，保证该批内容不丢失。
     */
    private List<TextSegment> llmSplitBatch(String batchText, int batchIndex) {
        String prompt = buildLlmSplitPrompt(batchText);
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                String llmOutput = chatModel.chat(prompt);
                List<String> contents = parseLlmChunks(llmOutput);
                List<TextSegment> segments = new ArrayList<>();
                for (String content : contents) {
                    if (content != null && !content.isBlank()) {
                        segments.add(TextSegment.from(content));
                    }
                }
                if (!segments.isEmpty()) {
                    return segments;
                }
                log.warn("第{}批LLM切割未解析到有效片段(第{}次)", batchIndex + 1, attempt + 1);
            } catch (Exception e) {
                log.warn("第{}批LLM切割返回非法JSON(第{}次): {}", batchIndex + 1, attempt + 1, e.getMessage());
            }
        }
        log.warn("第{}批LLM切割连续失败，降级为按段落切割", batchIndex + 1);
        return new DocumentByParagraphSplitter(LLM_SPLIT_MAX_CHARS, 50)
                .split(dev.langchain4j.data.document.Document.from(batchText));
    }

    /**
     * 构造大模型切割提示词：要求大模型阅读全文，按语义切分并只返回严格 JSON。
     */
    private String buildLlmSplitPrompt(String text) {
        return """
                你是专业的文档智能切分助手。请阅读下面 <text> 标签中的文本内容，根据内容的语义和结构进行智能切分。
                切分要求：
                1. 每个片段必须语义完整、相互独立，尽量保持段落完整，禁止在句子中间硬切。
                2. 单个片段内容控制在 %d 个汉字以内。
                3. 必须严格按原文顺序输出所有内容，不得遗漏、不得增删改写原文。
                4. 只输出一条严格合法的 JSON，不要输出任何解释文字，不要使用 markdown 代码块标记。

                输出格式（必须完全一致，字段名不可改）：
                {"chunks": [{"content": "第一个片段"}, {"content": "第二个片段"}]}

                <text>
                %s
                </text>
                """.formatted(LLM_SPLIT_MAX_CHARS, text);
    }

    /**
     * 解析大模型返回的 JSON 切割结果：兼容 ```json 代码块包裹，提取 chunks[].content。
     */
    private List<String> parseLlmChunks(String llmOutput) {
        if (llmOutput == null || llmOutput.isBlank()) {
            throw new IllegalArgumentException("LLM返回内容为空");
        }
        // 去掉可能存在的 markdown 代码块标记 ```json ...
        String json = llmOutput.replaceAll("(?s)```(?:json)?\\s*", "").trim();
        int start = json.indexOf('{');
        int end = json.lastIndexOf('}');
        if (start < 0 || end <= start) {
            throw new IllegalArgumentException("未找到合法JSON对象: " + truncate(llmOutput, 200));
        }
        json = json.substring(start, end + 1);

        JSONObject root = JSONObject.parseObject(json);
        JSONArray chunks = root == null ? null : root.getJSONArray("chunks");
        if (chunks == null || chunks.isEmpty()) {
            throw new IllegalArgumentException("JSON中缺少chunks数组: " + truncate(json, 200));
        }
        List<String> contents = new ArrayList<>(chunks.size());
        for (int i = 0; i < chunks.size(); i++) {
            JSONObject item = chunks.getJSONObject(i);
            String content = item == null ? null : item.getString("content");
            if (content != null && !content.isBlank()) {
                contents.add(content);
            }
        }
        return contents;
    }

    /**
     * 按段落分批：尽量以段落边界切分，单批不超过 maxChars；超长段落（如整页无换行文本）按字符硬切。
     */
    private List<String> splitIntoBatches(String text, int maxChars) {
        List<String> batches = new ArrayList<>();
        String[] paragraphs = text.split("\\n");
        StringBuilder sb = new StringBuilder();
        for (String raw : paragraphs) {
            String para = raw.trim();
            if (para.isEmpty()) {
                continue;
            }
            // 超长段落直接按字符硬切
            while (para.length() > maxChars) {
                if (sb.length() > 0) {
                    batches.add(sb.toString());
                    sb.setLength(0);
                }
                batches.add(para.substring(0, maxChars));
                para = para.substring(maxChars);
            }
            if (sb.length() + para.length() + 1 > maxChars) {
                batches.add(sb.toString());
                sb.setLength(0);
            }
            if (sb.length() > 0) {
                sb.append('\n');
            }
            sb.append(para);
        }
        if (sb.length() > 0) {
            batches.add(sb.toString());
        }
        return batches;
    }

    private String truncate(String s, int max) {
        if (s == null) {
            return "";
        }
        return s.length() <= max ? s : s.substring(0, max) + "...";
    }
    private dev.langchain4j.data.document.Document cleanDocumentContent(dev.langchain4j.data.document.Document rawDocument, Integer userId) {
        if (rawDocument == null) {
            throw new IllegalArgumentException("原始文档不能为空");
        }
        if (userId == null) {
            throw new IllegalArgumentException("userId不能为空");
        }

        String text = rawDocument.text() == null ? "" : rawDocument.text();

        // 1) 剔除控制字符 / DEL / C1 / BOM / 零宽字符，避免第三方接口拒绝输入或干扰向量化
        String cleanedContent = INVALID_CHARS.matcher(text).replaceAll("");

        // 2) NFKC 规范化：全角字母/数字/符号统一为半角（１２３→123、Ａ→A、（）→()），
        //    同时兼容字符(①→1)、全角空格(\u3000)、NBSP(\u00A0) 一并归一，
        //    保证 BM25 分词与向量检索的一致性
        cleanedContent = Normalizer.normalize(cleanedContent, Normalizer.Form.NFKC);

        // 3) 行/段分隔符统一为换行，再 strip 去除首尾空白（含 Unicode 空白，trim 做不到）
        cleanedContent = cleanedContent
                .replace('\u2028', '\n')
                .replace('\u2029', '\n')
                .strip();

        if (cleanedContent.isBlank()) {
            throw new IllegalArgumentException("文档内容为空或仅包含非法字符");
        }

        // 复制元数据后再写入 userId，避免污染传入的原始文档
        dev.langchain4j.data.document.Metadata cleanedMetadata = rawDocument.metadata().copy().put("userId", userId);
        return dev.langchain4j.data.document.Document.from(cleanedContent, cleanedMetadata);
    }

    public int saveDocument(Integer userId,Long documentId,String fileName) {
        return documentMapper.insertDocument(userId, documentId, fileName);
    }
    public Long selectMaxDocumentIdByUserId(int id){
        return documentMapper.selectMaxDocumentIdByUserId(id) == null ? 0L : documentMapper.selectMaxDocumentIdByUserId(id);
    }

    public List<Document> selectDocumentByUserId(int id) {
        return documentMapper.selectDocumentByUserId(id);
    }

    public List<String>  getChunks(Integer userId, Integer documentId) {
        try {
            Filter complexFilter = and(
                    metadataKey("userId").isEqualTo(userId),
                    metadataKey("documentId").isEqualTo(documentId)
            );
            float[] embeddingArray = new float[1536];
            Embedding embedding = Embedding.from(embeddingArray);
            EmbeddingSearchResult<TextSegment> segments = qdrantEmbeddingStore.search(
                    EmbeddingSearchRequest.builder()
                            .queryEmbedding(embedding)
                            .filter(complexFilter)
                            .maxResults(1000)
                            .minScore(0.0)
                            .build()
            );
            List<String> outcome = new ArrayList<>();
            List<EmbeddingMatch<TextSegment>> matches = segments.matches();
            for (EmbeddingMatch<TextSegment> match : matches) {
                TextSegment embedded = match.embedded();
                outcome.add(embedded.text());
            }
            return outcome;
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }
    /**
     * 删除文档：与写入逻辑对称，保证三处数据源（Lucene/Qdrant/DB）同步清理。
     * - Lucene：按 userId+documentId 删除 BM25 索引
     * - Qdrant：按 userId+documentId 删除向量
     * - DB：删除 document 元数据记录
     */
    @Async("asyncExecutor")
    public CompletableFuture<Result> deleteDocument(Integer userId, Long documentId) {
        try {
            // 1) 入参校验
            Objects.requireNonNull(userId, "userId不能为空");
            Objects.requireNonNull(documentId, "documentId不能为空");
            log.info("开始删除文档 userId={}, documentId={}", userId, documentId);

            // 2) 删除 Lucene BM25 索引
            try {
                luceneBm25Index.deleteByDocument(userId, documentId);
            } catch (Exception e) {
                log.error("删除Lucene索引失败 userId={}, documentId={}", userId, documentId, e);
                return CompletableFuture.completedFuture(Result.fail("删除失败: " + e.getMessage()));
            }

            // 3) 删除 Qdrant 向量
            try {
                qdrantEmbeddingStore.removeAll(and(
                        metadataKey("userId").isEqualTo(userId),
                        metadataKey("documentId").isEqualTo(documentId)
                ));
            } catch (Exception e) {
                log.error("删除Qdrant向量失败 userId={}, documentId={}", userId, documentId, e);
                return CompletableFuture.completedFuture(Result.fail("删除失败: " + e.getMessage()));
            }

            // 4) 删除数据库中的文档元数据
            try {
                documentMapper.deleteDocumentByUserIdAndDocumentId(userId, documentId);
            } catch (Exception e) {
                log.error("删除数据库元数据失败 userId={}, documentId={}", userId, documentId, e);
                return CompletableFuture.completedFuture(Result.fail("删除失败: " + e.getMessage()));
            }

            log.info("文档删除完成 userId={}, documentId={}", userId, documentId);
            return CompletableFuture.completedFuture(Result.ok("文档删除完成", null));
        } catch (Exception e) {
            log.error("删除文档失败 userId={}, documentId={}", userId, documentId, e);
            return CompletableFuture.completedFuture(Result.fail("删除失败: " + e.getMessage()));
        }
    }
}
