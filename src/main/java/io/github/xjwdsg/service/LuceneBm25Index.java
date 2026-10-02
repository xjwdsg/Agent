package io.github.xjwdsg.service;

import dev.langchain4j.data.document.Metadata;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.rag.content.Content;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.apache.lucene.analysis.Analyzer;
import org.apache.lucene.analysis.cjk.CJKAnalyzer;
import org.apache.lucene.document.Field;
import org.apache.lucene.document.StoredField;
import org.apache.lucene.document.StringField;
import org.apache.lucene.document.TextField;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.IndexWriterConfig;
import org.apache.lucene.index.Term;
import org.apache.lucene.queryparser.classic.ParseException;
import org.apache.lucene.queryparser.classic.QueryParser;
import org.apache.lucene.search.IndexSearcher;
import org.apache.lucene.search.ScoreDoc;
import org.apache.lucene.search.TopDocs;
import org.apache.lucene.search.similarities.BM25Similarity;
import org.apache.lucene.store.Directory;
import org.apache.lucene.store.FSDirectory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.locks.ReentrantReadWriteLock;

@Slf4j
@Service
public class LuceneBm25Index {
    private static final String FIELD_CONTENT = "content";
    private static final String FIELD_DOCUMENT_KEY = "documentKey";
    private static final String FIELD_USER_ID = "userId";
    private static final String FIELD_DOCUMENT_ID = "documentId";
    private static final String FIELD_SEGMENT_INDEX = "segmentIndex";

    private final Directory directory;
    private final Analyzer analyzer = new CJKAnalyzer();
    private final IndexWriter writer;
    private final ReentrantReadWriteLock lock = new ReentrantReadWriteLock();

    public LuceneBm25Index(@Value("${lucene.bm25.index-path:./data/lucene-bm25}") String indexPath) {
        try {
            Path path = Paths.get(indexPath);
            Files.createDirectories(path);
            this.directory = FSDirectory.open(path);
            IndexWriterConfig config = new IndexWriterConfig(analyzer);
            this.writer = new IndexWriter(directory, config);
        } catch (IOException e) {
            throw new IllegalStateException("初始化Lucene BM25索引失败", e);
        }
    }

    public void indexDocument(Integer userId, Long documentId, List<TextSegment> segments) {
        if (userId == null || documentId == null || segments == null || segments.isEmpty()) {
            return;
        }

        String documentKey = buildDocumentKey(userId, documentId);
        lock.writeLock().lock();
        try {
            writer.deleteDocuments(new Term(FIELD_DOCUMENT_KEY, documentKey));
            for (int i = 0; i < segments.size(); i++) {
                TextSegment segment = segments.get(i);
                if (segment == null || segment.text() == null || segment.text().trim().isEmpty()) {
                    continue;
                }

                org.apache.lucene.document.Document luceneDocument = new org.apache.lucene.document.Document();
                luceneDocument.add(new StringField(FIELD_DOCUMENT_KEY, documentKey, Field.Store.YES));
                luceneDocument.add(new StringField(FIELD_USER_ID, String.valueOf(userId), Field.Store.YES));
                luceneDocument.add(new StringField(FIELD_DOCUMENT_ID, String.valueOf(documentId), Field.Store.YES));
                luceneDocument.add(new StoredField(FIELD_SEGMENT_INDEX, i));
                luceneDocument.add(new TextField(FIELD_CONTENT, segment.text(), Field.Store.YES));
                writer.addDocument(luceneDocument);
            }
            writer.commit();
        } catch (IOException e) {
            throw new RuntimeException("写入Lucene BM25索引失败", e);
        } finally {
            lock.writeLock().unlock();
        }
    }

    /**
     * 按 userId + documentId 删除该文档的索引，用于幂等重传或失败回滚。
     */
    public void deleteByDocument(Integer userId, Long documentId) {
        if (userId == null || documentId == null) {
            return;
        }
        String documentKey = buildDocumentKey(userId, documentId);
        lock.writeLock().lock();
        try {
            writer.deleteDocuments(new Term(FIELD_DOCUMENT_KEY, documentKey));
            writer.commit();
        } catch (IOException e) {
            throw new RuntimeException("删除Lucene BM25索引失败", e);
        } finally {
            lock.writeLock().unlock();
        }
    }

    public List<Content> search(String queryText, int maxResults) {
        if (queryText == null || queryText.trim().isEmpty() || maxResults <= 0) {
            return List.of();
        }

        lock.readLock().lock();
        try (DirectoryReader reader = DirectoryReader.open(writer)) {
            IndexSearcher searcher = new IndexSearcher(reader);
            searcher.setSimilarity(new BM25Similarity());

            QueryParser parser = new QueryParser(FIELD_CONTENT, analyzer);
            parser.setDefaultOperator(QueryParser.Operator.OR);
            org.apache.lucene.search.Query luceneQuery = parser.parse(QueryParser.escape(queryText));

            TopDocs topDocs = searcher.search(luceneQuery, maxResults);
            List<Content> contents = new ArrayList<>(topDocs.scoreDocs.length);
            for (ScoreDoc scoreDoc : topDocs.scoreDocs) {
                org.apache.lucene.document.Document luceneDocument = reader.storedFields().document(scoreDoc.doc);
                String text = luceneDocument.get(FIELD_CONTENT);
                if (text == null || text.trim().isEmpty()) {
                    continue;
                }

                Metadata metadata = new Metadata();
                metadata.put("source", "bm25");
                metadata.put("score", scoreDoc.score);
                metadata.put(FIELD_USER_ID, luceneDocument.get(FIELD_USER_ID));
                metadata.put(FIELD_DOCUMENT_ID, luceneDocument.get(FIELD_DOCUMENT_ID));
                metadata.put(FIELD_DOCUMENT_KEY, luceneDocument.get(FIELD_DOCUMENT_KEY));
                String segmentIndex = luceneDocument.get(FIELD_SEGMENT_INDEX);
                if (segmentIndex != null) {
                    metadata.put(FIELD_SEGMENT_INDEX, segmentIndex);
                }
                contents.add(Content.from(TextSegment.from(text, metadata)));
            }
            return contents;
        } catch (IOException | ParseException e) {
            log.warn("Lucene BM25检索失败，query=" + queryText, e);
            return List.of();
        } finally {
            lock.readLock().unlock();
        }
    }

    private String buildDocumentKey(Integer userId, Long documentId) {
        return String.format(Locale.ROOT, "%s:%s", Objects.toString(userId, ""), Objects.toString(documentId, ""));
    }

    @PreDestroy
    public void close() {
        lock.writeLock().lock();
        try {
            writer.close();
            analyzer.close();
            directory.close();
        } catch (IOException e) {
            log.warn("关闭Lucene BM25索引资源失败", e);
        } finally {
            lock.writeLock().unlock();
        }
    }
}
