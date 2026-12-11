package io.github.xjwdsg.utils;

import dev.langchain4j.rag.content.Content;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;

/**
 * 倒数排名融合（Reciprocal Rank Fusion, RRF）工具类。
 * 将向量召回与 BM25 词法召回两路结果按 {@code 1.0 / (rrfK + rank)} 累加打分、按正文去重并按融合分降序截断。
 */
public final class RrfMerger {

    private RrfMerger() {
    }

    /**
     * 融合向量召回与 BM25 召回两路结果。
     *
     * @param vectorResults 向量召回结果（按相关性降序）
     * @param bm25Results   BM25 召回结果（按相关性降序）
     * @param rrfK          平滑常数（通常取 60）
     * @param maxResults    最大返回条数
     * @return 融合排序并去重后的结果列表
     */
    public static List<Content> merge(List<Content> vectorResults,
                                      List<Content> bm25Results,
                                      int rrfK,
                                      int maxResults) {
        if (maxResults <= 0) {
            return List.of();
        }
        int effectiveK = Math.max(rrfK, 1);
        HashMap<String, RrfEntry> scored = new HashMap<>();
        addRrfScores(scored, vectorResults, effectiveK);
        addRrfScores(scored, bm25Results, effectiveK);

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

    private static void addRrfScores(HashMap<String, RrfEntry> scored, List<Content> contents, int rrfK) {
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

    private static String contentKey(Content content) {
        if (content == null || content.textSegment() == null) {
            return "";
        }
        // 使用正文内容作为去重依据，防止向量库和 BM25 库元数据不一致导致同一段落被重复计入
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
}
