package io.github.xjwdsg.bean;

import lombok.Data;
import lombok.extern.slf4j.Slf4j;

@Slf4j
@Data
public class Result {
    private Integer code;
    private String message;
    private Object data;
    public Result(Integer code, String message, Object data) {
        this.code = code;
        this.message = message;
        this.data = data;
    }
    /** 枚举版：成功 */
    public static Result ok(Object data) {
        return new Result(ErrorCode.SUCCESS.getCode(), ErrorCode.SUCCESS.getMessage(), data);
    }
    /** 枚举版：按错误码返回 */
    public static Result error(ErrorCode errorCode) {
        return new Result(errorCode.getCode(), errorCode.getMessage(), null);
    }
    public static Result ok(String msg, Object data){
        return new Result(200,msg,data);
    }
    public static Result error(String msg){
        return new Result(500,msg,null);
    }
    public static Result fail(String msg){
        return error(msg);
    }
    public static Result login(Integer code,String message,String token){
        return new Result(code,message,token);
    }
}
