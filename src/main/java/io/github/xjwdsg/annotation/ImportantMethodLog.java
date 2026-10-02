package io.github.xjwdsg.annotation;

import org.springframework.context.annotation.Configuration;

@Configuration
public @interface ImportantMethodLog {
    String value() default "";
}
