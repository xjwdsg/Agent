package io.github.xjwdsg.exception;

import io.github.xjwdsg.bean.ErrorCode;
import lombok.Getter;

/**
 * 业务异常：Service / Controller 层"预期内的失败"用它抛出，
 * 由 {@code AdviceHandler} 统一转换为对应 code 的 Result。
 */
@Getter
public class BizException extends RuntimeException {
    private final ErrorCode errorCode;

    public BizException(ErrorCode errorCode) {
        super(errorCode.getMessage());
        this.errorCode = errorCode;
    }

    public BizException(ErrorCode errorCode, String message) {
        super(message);
        this.errorCode = errorCode;
    }
}
