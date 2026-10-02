package io.github.xjwdsg.config.PropertyConfig;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@ConfigurationProperties(prefix = "embedding-model")
@Component
@Data
public class EmbeddingModelConfiguration {
    private String modelName;
    private String apiKey;
    private String modelPath;
    private Integer dimension;
}
