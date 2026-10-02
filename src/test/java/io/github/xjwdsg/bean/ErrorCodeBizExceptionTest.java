package io.github.xjwdsg.bean;

import io.github.xjwdsg.exception.BizException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 统一错误码与业务异常测试（P1-11/P1-12 回归）。
 */
class ErrorCodeBizExceptionTest {

    @Test
    void errorCode_values_shouldBeStable() {
        assertEquals(200, ErrorCode.SUCCESS.getCode());
        assertEquals(400, ErrorCode.BAD_REQUEST.getCode());
        assertEquals(401, ErrorCode.UNAUTHORIZED.getCode());
        assertEquals(403, ErrorCode.FORBIDDEN.getCode());
        assertEquals(404, ErrorCode.NOT_FOUND.getCode());
        assertEquals(429, ErrorCode.RATE_LIMITED.getCode());
        assertEquals(500, ErrorCode.INTERNAL_ERROR.getCode());
    }

    @Test
    void errorCode_messages_shouldNotBeBlank() {
        for (ErrorCode code : ErrorCode.values()) {
            assertNotNull(code.getMessage());
            assertFalse(code.getMessage().isBlank());
        }
    }

    @Test
    void bizException_shouldCarryCodeAndDefaultMessage() {
        BizException e = new BizException(ErrorCode.NOT_FOUND);
        assertEquals(ErrorCode.NOT_FOUND, e.getErrorCode());
        assertEquals(ErrorCode.NOT_FOUND.getMessage(), e.getMessage());
    }

    @Test
    void bizException_customMessage_shouldOverride() {
        BizException e = new BizException(ErrorCode.FORBIDDEN, "自定义业务文案");
        assertEquals(ErrorCode.FORBIDDEN, e.getErrorCode());
        assertEquals("自定义业务文案", e.getMessage());
    }

    @Test
    void errorCode_shouldCoverAllHttpStatusUsedInProject() {
        // 项目里用到的 http 语义（拦截器 401、限流 429、兜底 500）都应有枚举
        assertNotNull(ErrorCode.UNAUTHORIZED);
        assertNotNull(ErrorCode.RATE_LIMITED);
        assertNotNull(ErrorCode.INTERNAL_ERROR);
    }
}