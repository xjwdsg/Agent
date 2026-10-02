package io.github.xjwdsg.config.PropertyConfig;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@ConfigurationProperties(prefix = "scoring")
@Component
@Data
public class ScoringConfiguration {
    private String apiKey;
    private String modelName;
    private Double rerankingMinScore;
}
