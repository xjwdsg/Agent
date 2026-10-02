package io.github.xjwdsg.multiAgent.agent;

import dev.langchain4j.model.openai.OpenAiStreamingChatModel;
import dev.langchain4j.service.AiServices;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class AgentImp {

    @Bean
    public Backend backendAgent(OpenAiStreamingChatModel chatModel) {
        return AiServices.builder(Backend.class)
                .streamingChatModel(chatModel)
                .build();
    }

    @Bean
    public BussinessAnalyzor bussinessAnalyzorAgent(OpenAiStreamingChatModel chatModel) {
        return AiServices.builder(BussinessAnalyzor.class)
                .streamingChatModel(chatModel)
                .build();
    }

    @Bean
    public FrontEngineer frontEngineerAgent(OpenAiStreamingChatModel chatModel) {
        return AiServices.builder(FrontEngineer.class)
                .streamingChatModel(chatModel)
                .build();
    }

    @Bean
    public ProductManager productManagerAgent(OpenAiStreamingChatModel chatModel) {
        return AiServices.builder(ProductManager.class)
                .streamingChatModel(chatModel)
                .build();
    }

    @Bean
    public ProductOperator productOperatorAgent(OpenAiStreamingChatModel chatModel) {
        return AiServices.builder(ProductOperator.class)
                .streamingChatModel(chatModel)
                .build();
    }

    @Bean
    public Qa qaAgent(OpenAiStreamingChatModel chatModel) {
        return AiServices.builder(Qa.class)
                .streamingChatModel(chatModel)
                .build();
    }

    @Bean
    public Security securityAgent(OpenAiStreamingChatModel chatModel) {
        return AiServices.builder(Security.class)
                .streamingChatModel(chatModel)
                .build();
    }

    @Bean
    public Uer uerAgent(OpenAiStreamingChatModel chatModel) {
        return AiServices.builder(Uer.class)
                .streamingChatModel(chatModel)
                .build();
    }
}
