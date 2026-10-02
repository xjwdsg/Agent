package io.github.xjwdsg.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.util.Collections;

@Component
@Slf4j
public class RedisLimiter {
    @Autowired
    private StringRedisTemplate stringRedisTemplate;
    public static final DefaultRedisScript<Long> RATE_LIMIT_SCRIPT;
    static {
        RATE_LIMIT_SCRIPT = new DefaultRedisScript<>();
        RATE_LIMIT_SCRIPT.setLocation(new ClassPathResource("lua/rate_limit.lua"));
        RATE_LIMIT_SCRIPT.setResultType(Long.class);
    }
    /**
     * 尝试获取许可
     *
     * @param key        限流键，如 "rate_limit:192.168.1.1:device123"
     * @param maxRequests 最大请求数（如 50）
     * @param windowSeconds 时间窗口（秒，如 60）
     * @return true 表示允许，false 表示被限流
     */
    public boolean tryAcquire(String key,long maxRequests,long windowSeconds){
        try{
            Long result = stringRedisTemplate.execute(RATE_LIMIT_SCRIPT,
                    Collections.singletonList(key),
                    String.valueOf(maxRequests), String.valueOf(windowSeconds)
            );
            return result != null && result == 1L;
        } catch (Exception e) {
            log.warn("Redis限流存在异常,放行请求以保证可用性",e);
            return true;
        }
    }
}
