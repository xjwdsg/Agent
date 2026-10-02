package io.github.xjwdsg.config.PropertyConfig;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@ConfigurationProperties(prefix = "qdrant")
@Component
@Data
public class QdrantConfiguration {
    private String collectionName;
    private String host;
    private Integer port;
}
