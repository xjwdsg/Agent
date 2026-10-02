package io.github.xjwdsg.service;

import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.rag.content.Content;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Lucene BM25 索引集成测试（临时目录，不污染工作区）。
 * 覆盖：写入、检索命中、未命中、按文档删除（幂等清理）。
 */
class LuceneBm25IndexTest {

    @TempDir
    Path tempDir;

    @Test
    void indexAndSearch_shouldHit() {
        LuceneBm25Index index = new LuceneBm25Index(tempDir.toString());
        index.indexDocument(1, 1L, List.of(TextSegment.from("hello world test document")));

        List<Content> results = index.search("hello", 5);
        assertEquals(1, results.size());
        assertTrue(results.get(0).textSegment().text().contains("hello"));
    }

    @Test
    void searchUnmatchedQuery_shouldReturnEmpty() {
        LuceneBm25Index index = new LuceneBm25Index(tempDir.toString());
        index.indexDocument(1, 1L, List.of(TextSegment.from("hello world")));

        List<Content> results = index.search("unmatchedterm", 5);
        assertTrue(results.isEmpty());
    }

    @Test
    void deleteByDocument_shouldRemove() {
        LuceneBm25Index index = new LuceneBm25Index(tempDir.toString());
        index.indexDocument(1, 1L, List.of(TextSegment.from("hello world")));

        index.deleteByDocument(1, 1L);
        assertTrue(index.search("hello", 5).isEmpty());
    }

    @Test
    void differentDocument_shouldBeIsolated() {
        LuceneBm25Index index = new LuceneBm25Index(tempDir.toString());
        index.indexDocument(1, 1L, List.of(TextSegment.from("apple banana")));
        index.indexDocument(2, 1L, List.of(TextSegment.from("orange grape")));

        // 按 userId+documentId 隔离：删除 1 号不影响 2 号
        index.deleteByDocument(1, 1L);
        assertEquals(1, index.search("orange", 5).size());
        assertTrue(index.search("apple", 5).isEmpty());
    }

    @Test
    void nullOrBlankQuery_shouldReturnEmpty() {
        LuceneBm25Index index = new LuceneBm25Index(tempDir.toString());
        index.indexDocument(1, 1L, List.of(TextSegment.from("hello world")));

        assertTrue(index.search(null, 5).isEmpty());
        assertTrue(index.search("   ", 5).isEmpty());
    }
}