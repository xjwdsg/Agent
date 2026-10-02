package io.github.xjwdsg.config.PropertyConfig;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.stereotype.Component;

@ConfigurationProperties(prefix = "chat-model")
@Component
@Data
public class ChatModelConfiguration {
    private String modelName;
    private String apiKey;
    private String modelPath;
    private Integer maxTokens;
    private Long timeOut;
}
