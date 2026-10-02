package io.github.xjwdsg.RAGS;

import io.github.xjwdsg.SpringbootApplication;
import dev.langchain4j.rag.content.Content;
import dev.langchain4j.rag.content.aggregator.ContentAggregator;
import dev.langchain4j.rag.content.retriever.ContentRetriever;
import dev.langchain4j.rag.query.Query;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Slf4j
public class RagTest {
    public static void main(String[] args) {
        List<TestCase> testCases = List.of(
                // ========== Spring Boot 原文用例 ==========
                new TestCase(
                        "Spring Boot 的设计目的是什么？",
                        List.of("Spring Boot 是由 Pivotal 团队提供的全新框架，其设计目的是用来简化新 Spring 应用的初始搭建以及开发过程。它并非一个独立的新框架，而是对 Spring Framework、Spring MVC、Spring Data 等成熟模块的高度封装与智能整合。")
                ),
                new TestCase(
                        "Spring Boot 的核心设计哲学是什么？",
                        List.of("核心设计哲学：约定优于配置（Convention over Configuration）。")
                ),
                new TestCase(
                        "Spring Boot 四大核心支柱是什么？",
                        List.of("Spring Boot 能够极大降低开发门槛，主要依赖于以下四大核心机制：1. 自动配置 (Auto-configuration)；2. 起步依赖 (Starter Dependencies)；3. 嵌入式容器 (Embedded Container)；4. 外部化配置 (Externalized Configuration)")
                ),
                new TestCase(
                        "Spring Boot 自动配置的工作原理是什么？",
                        List.of("工作原理：框架会根据项目中引入的 jar 包依赖，自动配置所需的 Bean。例如，当检测到 H2 数据库驱动和 Spring JDBC 存在时，自动配置内嵌 H2 数据源；当引入 spring-boot-starter-web 后，自动启用 Tomcat 并配置 DispatcherServlet。")
                ),
                new TestCase(
                        "spring-boot-starter-web 包含哪些内容？",
                        List.of("spring-boot-starter-web：包含 Spring MVC、Jackson JSON 处理器和嵌入式 Tomcat。")
                ),
                new TestCase(
                        "Spring Boot 默认嵌入式容器是什么？",
                        List.of("默认支持：默认集成 Tomcat 作为 Servlet 容器，同时也原生支持 Jetty 与 Undertow，并可通过简单配置进行切换。")
                ),
                new TestCase(
                        "Spring Boot 外部化配置优先级顺序是什么？",
                        List.of("配置优先级：支持多层级配置，优先级从高到低通常为：命令行参数 > 系统属性 > 操作系统环境变量 > 特定 Profile 的配置文件（如 application-dev.yml） > 默认配置文件（application.yml）。")
                ),

                // ========== MySQL 原文用例 ==========
                new TestCase(
                        "MySQL 默认的存储引擎是什么？",
                        List.of("1. 插件式存储引擎 (Pluggable Storage Engines) 这是 MySQL 最独特的特性。它将数据存储和索引的管理从 SQL 层剥离，由不同的存储引擎负责。InnoDB (默认引擎)：支持 ACID 事务、行级锁、外键约束和崩溃恢复，是绝大多数业务场景的首选。")
                ),
                new TestCase(
                        "MySQL 的 Redo Log 作用是什么？",
                        List.of("Redo Log (重做日志)：InnoDB 引擎特有，记录事务操作后的物理页修改，用于保证事务的持久性（Durability）和崩溃恢复。")
                ),
                new TestCase(
                        "MySQL InnoDB 事务隔离级别有哪些？",
                        List.of("事务隔离级别：o READ UNCOMMITTED (读未提交)；o READ COMMITTED (读已提交)；o REPEATABLE READ (可重复读，MySQL 默认级别)；o SERIALIZABLE (串行化)")
                ),
                new TestCase(
                        "MySQL MVCC 的作用是什么？",
                        List.of("MVCC (多版本并发控制)：通过在每行记录后面保存两个隐藏的列（创建版本号和删除版本号），结合 Undo Log，实现了读写不阻塞，极大地提升了并发性能。")
                ),
                new TestCase(
                        "MySQL 主从复制的原理是什么？",
                        List.of("原理：主库（Master）将数据变更记录到 Binlog，从库（Slave）通过 I/O 线程拉取 Binlog 并写入中继日志（Relay Log），再由 SQL 线程重放，实现数据同步。")
                )
        );
// ==================== Spring Boot 测试用例（共15个） ====================
// 基础概念类
        log.info("开始生成RAG测试数据...");
        try (ConfigurableApplicationContext context = new SpringApplicationBuilder(SpringbootApplication.class)
                .web(WebApplicationType.NONE)
                .run(args)) {
            ContentRetriever contentRetriever = context.getBean(ContentRetriever.class);
            ContentAggregator contentAggregator = context.getBean(ContentAggregator.class);
            log.info("内容检索器已加载");
            List<TestResult> results = new ArrayList<>();
            for (TestCase testCase : testCases) {
                log.info("正在测试案例: {}", testCase.userInput);
                List<String> retrievedContexts = extractContexts(contentRetriever, contentAggregator, testCase.userInput);
                results.add(new TestResult(testCase.userInput,retrievedContexts, testCase.groundTruthChunk));
            }
            log.info("RAG测试数据生成完成，共{}个案例。", testCases.size());
            String output = buildTestData(results);
            Path outputPath = Paths.get("test");
            Files.writeString(outputPath, output, StandardCharsets.UTF_8);
            log.info("RAG测试数据已生成并保存到: {}", outputPath.toAbsolutePath());
        } catch (Exception e) {
            throw new RuntimeException("生成RAG测试数据失败", e);
        }
    }

    private static List<String> extractContexts(ContentRetriever contentRetriever, ContentAggregator contentAggregator, String userInput) {
        Query query = Query.from(userInput);
        List<Content> contents = contentRetriever.retrieve(query);
        List<String> contexts = new ArrayList<>();
        if (contents == null || contents.isEmpty()) {
            return contexts;
        }

        Map<Query, Collection<List<Content>>> queryToContents = new HashMap<>();
        queryToContents.put(query, List.of(contents));
        List<Content> rerankedContents = contentAggregator.aggregate(queryToContents);

        for (Content content : rerankedContents) {
            if (content == null || content.textSegment() == null || content.textSegment().text() == null) {
                continue;
            }
            String text = content.textSegment().text().trim();
            if (!text.isEmpty()) {
                contexts.add(text);
            }
        }
        return contexts;
    }

    private static String buildTestData(List<TestResult> results) {
        StringBuilder builder = new StringBuilder();
        builder.append("test_data = [\n");
        for (int i = 0; i < results.size(); i++) {
            TestResult result = results.get(i);
            builder.append("    {\n");
            builder.append("        \"user_input\": \"").append(escape(result.userInput)).append("\",\n");
            builder.append("        \"retrieved_contexts\": [\n");
            List<String> contexts = result.contexts == null ? new ArrayList<>() : result.contexts;
            for (int j = 0; j < contexts.size(); j++) {
                builder.append("            \"").append(escape(contexts.get(j))).append("\"");
                if (j < contexts.size() - 1) {
                    builder.append(",");
                }
                builder.append("\n");
            }
            builder.append("        ],\n");
            List<String> groundTruth = result.groundTruthChunk == null ? new ArrayList<>() : result.groundTruthChunk;
            builder.append("        \"ground_truth_chunks\": [\n");
            for (int k = 0; k < groundTruth.size(); k++) {
                builder.append("            \"").append(escape(groundTruth.get(k))).append("\"");
                if (k < groundTruth.size() - 1) {
                    builder.append(",");
                }
                builder.append("\n");
            }
            builder.append("        ]\n");
            builder.append("    }");
            if (i < results.size() - 1) {
                builder.append(",");
            }
            builder.append("\n");
        }
        builder.append("]\n");
        return builder.toString();
    }


    private static class TestCase {
        private final String userInput;
        private final List<String> groundTruthChunk;
        
        private TestCase(String userInput, List<String> groundTruthChunk) {
            this.userInput = userInput;
            this.groundTruthChunk = groundTruthChunk;
        }
    }

    private static class TestResult {
        private final String userInput;
        private final List<String> contexts;
        private final List<String> groundTruthChunk;

        private TestResult(String userInput,List<String> contexts,List<String> groundTruthChunk) {
            this.userInput = userInput;
            this.contexts = contexts;
            this.groundTruthChunk = groundTruthChunk;
        }
    }

    private static String escape(String value) {
        if (value == null) {
            return "";
        }
        return value
                .replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", "\\n")
                .replace("\r", "\\r")
                .replace("\t", "\\t");
    }
}
