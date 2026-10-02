package io.github.xjwdsg.utils;

import io.github.xjwdsg.config.PropertyConfig.JwtConfiguration;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * TokenUtil 单元测试（不依赖 Spring 上下文，纯逻辑）。
 * 覆盖：生成/解析、无效 token、过期、篡改、jti 唯一性、剩余有效期。
 */
class TokenUtilTest {

    private static final String TEST_SECRET = "0123456789abcdef0123456789abcdef0123456789abcdef"; // 50 字节 >= 32

    /** 构造过期 1 分钟的 TokenUtil */
    private TokenUtil newTokenUtil(long expireMs) {
        JwtConfiguration cfg = new JwtConfiguration();
        cfg.setSecretKey(TEST_SECRET);
        cfg.setExpire(expireMs);
        return new TokenUtil(cfg);
    }

    @Test
    void generateAndParse_shouldReturnUsername() {
        TokenUtil util = newTokenUtil(60_000L);
        String token = util.generateToken("admin");
        assertNotNull(token);
        assertEquals("admin", util.getUsernameFromToken(token));
    }

    @Test
    void invalidToken_shouldReturnNull() {
        TokenUtil util = newTokenUtil(60_000L);
        assertNull(util.getUsernameFromToken("not-a-jwt"));
        assertNull(util.getUsernameFromToken(""));
        assertNull(util.getUsernameFromToken(null));
    }

    @Test
    void expiredToken_shouldReturnNull() {
        TokenUtil util = newTokenUtil(-1_000L);   // 过期时间在签发时已过去
        String token = util.generateToken("admin");
        assertNull(util.getUsernameFromToken(token));
    }

    @Test
    void tamperedToken_shouldReturnNull() {
        TokenUtil util = newTokenUtil(60_000L);
        String token = util.generateToken("admin");
        // 篡改最后两个字符破坏签名
        String tampered = token.substring(0, token.length() - 2) + "xx";
        assertNull(util.getUsernameFromToken(tampered));
    }

    @Test
    void jti_shouldBeUniquePerToken() {
        TokenUtil util = newTokenUtil(60_000L);
        String t1 = util.generateToken("admin");
        String t2 = util.generateToken("admin");
        assertNotNull(util.getJtiFromToken(t1));
        assertNotEquals(util.getJtiFromToken(t1), util.getJtiFromToken(t2));
    }

    @Test
    void remainingMillis_shouldBePositiveForValidToken() {
        TokenUtil util = newTokenUtil(60_000L);
        String token = util.generateToken("admin");
        long remaining = util.getRemainingMillis(token);
        assertTrue(remaining > 0);
        assertTrue(remaining <= 60_000L);
    }

    @Test
    void weakSecret_shouldFailStartup() {
        JwtConfiguration cfg = new JwtConfiguration();
        cfg.setSecretKey("short");   // < 32 字节，应触发启动校验
        cfg.setExpire(60_000L);
        assertThrows(IllegalStateException.class, () -> new TokenUtil(cfg));
    }
}