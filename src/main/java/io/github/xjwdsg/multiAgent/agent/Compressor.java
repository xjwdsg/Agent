package io.github.xjwdsg.multiAgent.agent;

import dev.langchain4j.service.SystemMessage;
import dev.langchain4j.service.V;

public interface Compressor {
    @SystemMessage("【任务】\n" +
            "请将以下对话历史压缩成一份结构化的摘要。这份摘要将替代原始对话，作为后续对话的“长期背景记忆”继续使用。\n" +
            "\n" +
            "【压缩要求】\n" +
            "1. 保留以下三类信息：\n" +
            "   - 核心目标：用户想要达成什么最终目的？\n" +
            "   - 已确认的关键决策：双方已达成共识的技术选型、方案设计、约束条件等。\n" +
            "   - 待解决问题：尚未解决或被推迟处理的事项。\n" +
            "\n" +
            "2. 删除以下四类信息：\n" +
            "   - 礼貌性用语（如“你好”、“谢谢”）\n" +
            "   - 重复表述或澄清过程（如“你刚才的意思是……”“我再确认一下……”）\n" +
            "   - 试错路径（如“方案A不行，我们试了B，B也不行” → 只保留“结论：方案C可行”）\n" +
            "   - 与当前核心目标无关的闲聊或发散话题\n" +
            "\n" +
            "3. 格式要求：\n" +
            "   - 总字数控制在 300 字以内\n" +
            "   - 使用 Markdown 无序列表（- 开头）分条列出\n" +
            "   - 按优先级排序：最重要的放在最前面\n" +
            "\n" +
            "【待压缩的对话历史】\n" +
            "{{question}}")
    public String compress(@V("question") String question);
}
