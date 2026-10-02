package io.github.xjwdsg.config.PropertyConfig;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.stereotype.Component;

@Data
@Component
@ConfigurationProperties(prefix = "skill")
public class SkillConfiguration {
    private String path;
}
