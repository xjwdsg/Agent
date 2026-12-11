package io.github.xjwdsg.utils;

import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.rag.content.Content;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * RRF 融合算法单元测试（无外部依赖）。
 */
class RrfMergerTest {

    @Test
    void merge_shouldBoostDocumentsPresentInBothPathsAndDeduplicate() {
        Content docA = Content.from(TextSegment.from("Redis 缓存穿透防护：布隆过滤器与空值缓存"));
        Content docB = Content.from(TextSegment.from("Redis 缓存击穿防护：互斥锁与逻辑过期"));
        Content docC = Content.from(TextSegment.from("Redis 缓存雪崩防护：随机 TTL 与多级缓存"));

        // 向量召回：B 排第 1，A 排第 2
        List<Content> vectorResults = List.of(docB, docA);
        // BM25 召回：C 排第 1，A 排第 2（带首尾空白，验证 trim 去重）
        List<Content> bm25Results = List.of(docC, Content.from(TextSegment.from("  Redis 缓存穿透防护：布隆过滤器与空值缓存  ")));

        List<Content> merged = RrfMerger.merge(vectorResults, bm25Results, 60, 10);

        assertEquals(3, merged.size());
        // docA 在两路都命中（2/(60+2) ≈ 0.0322），高于单路第 1（1/(60+1) ≈ 0.0164）
        assertEquals("Redis 缓存穿透防护：布隆过滤器与空值缓存", merged.get(0).textSegment().text().trim());
    }

    @Test
    void merge_shouldRespectMaxResultsLimit() {
        List<Content> vectorResults = List.of(
                Content.from(TextSegment.from("doc1")),
                Content.from(TextSegment.from("doc2")),
                Content.from(TextSegment.from("doc3"))
        );
        List<Content> bm25Results = List.of(
                Content.from(TextSegment.from("doc4")),
                Content.from(TextSegment.from("doc5"))
        );

        List<Content> merged = RrfMerger.merge(vectorResults, bm25Results, 60, 2);
        assertEquals(2, merged.size());
    }

    @Test
    void merge_shouldHandleNullAndEmptyInputsGracefully() {
        assertTrue(RrfMerger.merge(null, null, 60, 5).isEmpty());
        assertTrue(RrfMerger.merge(List.of(), List.of(), 60, 5).isEmpty());
        assertTrue(RrfMerger.merge(List.of(Content.from(TextSegment.from("only"))), null, 60, 0).isEmpty());

        List<Content> singlePath = RrfMerger.merge(List.of(Content.from(TextSegment.from("only"))), null, 60, 5);
        assertEquals(1, singlePath.size());
        assertEquals("only", singlePath.get(0).textSegment().text());
    }
}
