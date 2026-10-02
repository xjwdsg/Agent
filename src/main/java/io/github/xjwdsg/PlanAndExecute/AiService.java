package io.github.xjwdsg.PlanAndExecute;


import io.github.xjwdsg.dto.ChatTransferData;
import dev.langchain4j.service.MemoryId;
import dev.langchain4j.service.UserMessage;
import reactor.core.publisher.Flux;

public interface AiService {
    String chat(String question);
    Flux<String> stream(@MemoryId ChatTransferData chatTransferData, @UserMessage String question);
}
