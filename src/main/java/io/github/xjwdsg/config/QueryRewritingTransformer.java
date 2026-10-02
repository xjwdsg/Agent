package io.github.xjwdsg.config;
import dev.langchain4j.model.openai.OpenAiChatModel;
import dev.langchain4j.rag.query.Query;
import dev.langchain4j.rag.query.transformer.QueryTransformer;
import lombok.extern.slf4j.Slf4j;

import java.util.Collection;
import java.util.Collections;

@Slf4j
public class QueryRewritingTransformer implements QueryTransformer {

    private final OpenAiChatModel chatModel;

    // 构造方法兼容你的 OpenAiChatModel
    public QueryRewritingTransformer(OpenAiChatModel chatModel) {
        this.chatModel = chatModel;
    }
    /**
     * 真正的【查询重写】
     * 作用：把用户问题 → 改写成更适合检索技术文档的专业问句
     * 不会压缩、不会模糊语义 → 只会增强检索！
     */
    @Override
    public Collection<Query> transform(Query query) {
        String originalQuestion = query.text();

        String prompt = """
            你是专业的检索优化助手。
            请将以下问题优化为适合在技术文档中检索的句式，
            保持原意不变，使用专业术语，不要添加额外内容，只输出改写后的句子。
            
            原问题：%s
            改写后：
            """.formatted(originalQuestion);

        // 模型生成改写后的问题
        String rewrittenQuestion = chatModel.chat(prompt);
        // 只记录长度，不落盘完整对话内容（隐私 + 日志体积）
        log.info("查询改写: 原始长度={}, 改写后长度={}",
                originalQuestion == null ? 0 : originalQuestion.length(),
                rewrittenQuestion == null ? 0 : rewrittenQuestion.length());
        // 返回重写后的查询
        return Collections.singleton(Query.from(rewrittenQuestion));
    }
}