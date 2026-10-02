package io.github.xjwdsg.RestAdvice;

import io.github.xjwdsg.bean.ErrorCode;
import io.github.xjwdsg.bean.Result;
import io.github.xjwdsg.exception.BizException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.util.concurrent.RejectedExecutionException;

/**
 * 全局异常处理器。
 * <p>
 * 原则：
 * <ul>
 *   <li>异常堆栈一律进日志（log.error/warn 带异常对象），不 printStackTrace；</li>
 *   <li>返回给前端的 message 不泄露内部细节（SQL/路径/堆栈），统一文案；</li>
 *   <li>按异常类型映射统一错误码（见 {@link ErrorCode}）。</li>
 * </ul>
 */
@Slf4j
@RestControllerAdvice
public class AdviceHandler {

    /** 业务异常：预期内的失败，按错误码返回（warn 记录，message 本身是业务文案，可回显） */
    @ExceptionHandler(BizException.class)
    public Result bizException(BizException e) {
        log.warn("业务异常: code={}, message={}", e.getErrorCode().getCode(), e.getMessage());
        return new Result(e.getErrorCode().getCode(), e.getMessage(), null);
    }

    /** @Valid 校验失败：统一 400 + 第一条错误信息（提示具体规则） */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public Result validException(MethodArgumentNotValidException e) {
        String msg = e.getBindingResult().getFieldErrors().stream()
                .findFirst()
                .map(FieldError::getDefaultMessage)
                .orElse(ErrorCode.BAD_REQUEST.getMessage());
        log.warn("参数校验失败: {}", msg);
        return new Result(ErrorCode.BAD_REQUEST.getCode(), msg, null);
    }

    /** 参数类异常：统一 400 */
    @ExceptionHandler({
            MissingServletRequestParameterException.class,
            HttpMessageNotReadableException.class,
            MethodArgumentTypeMismatchException.class
    })
    public Result badRequest(Exception e) {
        log.warn("请求参数错误: {}", e.getMessage());
        return new Result(ErrorCode.BAD_REQUEST.getCode(), ErrorCode.BAD_REQUEST.getMessage(), null);
    }

    /** 线程池拒绝执行：系统过载（error + 堆栈） */
    @ExceptionHandler(RejectedExecutionException.class)
    public Result rejected(RejectedExecutionException e) {
        log.error("线程池拒绝执行请求", e);
        return new Result(ErrorCode.RATE_LIMITED.getCode(), ErrorCode.RATE_LIMITED.getMessage(), null);
    }

    /** 兜底：未知异常 → 500，message 不外泄，堆栈进日志 */
    @ExceptionHandler(Exception.class)
    public Result exception(Exception e) {
        log.error("系统异常", e);
        return new Result(ErrorCode.INTERNAL_ERROR.getCode(), ErrorCode.INTERNAL_ERROR.getMessage(), null);
    }
}
