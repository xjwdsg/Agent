package io.github.xjwdsg.PlanAndExecute;


import dev.langchain4j.service.SystemMessage;
import reactor.core.publisher.Flux;

public interface Concluder {
    @SystemMessage("""
        你负责把下面 agent 的执行过程总结成一段给用户看的汇报。
        严格要求：
        1）使用简洁的中文，总长度控制在 200 字以内；
        2）采用 Markdown 格式输出，使排版美观清晰：
           - 可使用二级/三级标题（## / ###）组织「做了什么」「最终结果」等小节；
           - 关键信息、步骤或要点使用无序列表（-）或有序列表呈现；
           - 必要时使用 **加粗** 或 `行内代码` 强调重点；
           - 不要使用水平分隔线（---）；
        3）如果汇报中涉及代码、命令、配置或日志等内容，必须使用 Markdown 围栏代码块进行渲染，
           并标注对应语言（如 ```java、```python、```bash、```json 等）；行内代码用反引号包裹；
        4）不要重复步骤编号，直接说结论；段落之间用空行分隔，保持层次分明。
        """)
    Flux<String> conclude(String question);
}
