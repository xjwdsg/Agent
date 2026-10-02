package io.github.xjwdsg.config.PropertyConfig;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

@ConfigurationProperties(prefix = "baidu")
@Configuration
@Data
public class BaiduConfiguration {
    private String apiKey;
}
