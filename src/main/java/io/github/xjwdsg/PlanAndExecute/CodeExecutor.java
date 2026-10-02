package io.github.xjwdsg.PlanAndExecute;

import dev.langchain4j.service.SystemMessage;
import dev.langchain4j.service.UserMessage;
import reactor.core.publisher.Flux;

public interface CodeExecutor {
    @SystemMessage("""
        你是执行者。严格只执行下面给定的【单个步骤】，调用相应工具完成它。
        不要做步骤以外的操作。完成后用一句话汇报该步骤的结果。
        注意：不要重复输出"步骤N"或"步骤N完成"这类步骤编号前缀，直接说你做了什么、结果是什么即可。
        """)
    Flux<String> execute(@UserMessage String stepAndContext);
}
