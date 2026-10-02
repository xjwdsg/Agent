package io.github.xjwdsg.config.PropertyConfig;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@ConfigurationProperties(prefix = "workspace")
@Component
@Data
public class WorkDirectoryConfiguration {
    private String path;
}
