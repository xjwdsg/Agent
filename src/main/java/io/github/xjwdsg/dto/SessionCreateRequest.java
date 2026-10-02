package io.github.xjwdsg.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

/** 新建会话请求（POST /sessions，JSON body；sessionId 由客户端携带，语义为创建该 id 的会话行） */
@Data
public class SessionCreateRequest {
    @NotNull(message = "sessionId 不能为空")
    private Integer sessionId;
    @NotBlank(message = "标题不能为空")
    private String title;
}
