package io.github.xjwdsg.router;

import dev.langchain4j.model.openai.OpenAiChatModel;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.regex.Pattern;

@Component
public class IntentClassifier {
    @Autowired
    private OpenAiChatModel chatModel;

    // 计算机操作意图：写代码、文件操作、执行命令等 → CODE
    private static final Pattern CODE_PATTERN = Pattern.compile(
            // 编写 / 生成 / 实现代码
            "(写|帮我写|生成|实现|编写|开发|构建|做一个).{0,8}(代码|程序|类|方法|函数|接口|Controller|Service|项目|模块|算法|脚本|多线程|并发|功能|逻辑|前端|后端|页面|数据库)" +
                    // 文件 / 目录操作
                    "|(创建|新建|写|写入|追加|修改|删除|重命名|移动|复制).{0,4}(文件|文件夹|目录|路径)" +
                    // 命令执行 / 运行 / 环境操作
                    "|(运行|执行|编译|调试|debug|Debug|部署|启动|停止|安装|卸载|打包|构建|测试|git|mvn|maven|gradle|npm|yarn|pip|docker|命令|命令行|终端|terminal|shell|环境变量|依赖)" +
                    // 代码排错
                    "|(这段代码|代码报错|报错|异常|bug|Bug|BUG|错误日志|堆栈|控制台)" +
                    // 修改 / 重构代码
                    "|(修改|重构|优化|改|修复).{0,4}(代码|方法|函数|类|逻辑|bug|Bug|BUG)" +
                    // 给代码添加内容
                    "|(给.{0,4}加|添加|增加).{0,3}(注释|注解|日志|异常处理|事务|缓存|限流|功能)"
    );

    // 纯知识 / 概念问答：怎么、如何、为什么、区别、原理、概念等 → KNOWLEDGE
    private static final Pattern KNOWLEDGE_PATTERN = Pattern.compile(
            "^(怎么|如何|为什么|有哪些|有哪几种|请问|解释|讲解|说明).*" +

            
                    "|.*(区别|原理|概念|优缺点|作用|用途|含义).*"
    );

    public IntentType classifyIntent(String input) {
        if (input == null || input.isBlank()) {
            return IntentType.GENERAL;
        }
        IntentType quickResult =  quickClassify(input);
        if (quickResult != null) {
            return quickResult;
        }
        IntentType llmResult = llmClassify(input);
        return llmResult != null ? llmResult : IntentType.KNOWLEDGE;
    }

    private IntentType quickClassify(String prompt) {
        // 1. 纯概念 / 知识问答优先 → KNOWLEDGE（避免"Spring是什么"被误判为 CODE）
        if (isPureConceptQuestion(prompt)) {
            return IntentType.KNOWLEDGE;
        }
        // 2. 计算机操作（写代码 / 写文件 / 执行命令等）→ CODE
        if (CODE_PATTERN.matcher(prompt).find()) {
            return IntentType.CODE;
        }
        // 3. 其他明显的知识问答 → KNOWLEDGE
        if (KNOWLEDGE_PATTERN.matcher(prompt).find()) {
            return IntentType.KNOWLEDGE;
        }
        return null; // 交给 LLM 兜底
    }

    /**
     * 判断是否为纯概念 / 知识问题（"什么是X / X是什么 / 介绍一下X"），
     * 这类问题即使包含代码关键词也应走知识问答，而非在计算机上执行操作。
     */
    private boolean isPureConceptQuestion(String prompt) {
        return prompt.matches("^(什么是|什么叫|介绍一下|介绍下|简述|概述|解释一下什么是|讲解一下什么是).*")
                || prompt.matches(".*(是什么|是啥|是什么意思|是什么东西).*");
    }

    private IntentType llmClassify(String prompt) {
        // 调用大模型进行意图判断
        String classificationPrompt = """
                你是一个意图分类器。请判断用户输入属于以下哪种意图，只回复括号内的字母：
                
                [CODE]         —— 需要在计算机上执行操作：编写/修改代码、创建或读写文件/文件夹、
                                 执行命令、编译运行、部署、使用命令行/终端、git/maven/docker 等
                [KNOWLEDGE]    —— 知识问答、概念解释、技术原理、文档检索，不涉及在计算机上执行操作
                
                规则：
                1. 只要用户需要在计算机上进行操作（写代码、写文件、执行命令等），回答 CODE
                2. 其余情况（知识问答）回答 KNOWLEDGE
                3. 只回复一个单词：CODE 或 KNOWLEDGE，不要回复任何其他内容
                
                用户输入：%s
                """.formatted(prompt);
        String result = chatModel.chat(classificationPrompt);
        if (result == null) return IntentType.KNOWLEDGE;
        String trimmed = result.trim().toUpperCase();
        if (trimmed.contains("CODE")) return IntentType.CODE;
        return IntentType.KNOWLEDGE;
    }
}
