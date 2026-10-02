package io.github.xjwdsg.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;

/** 发送邮箱验证码请求（POST /send-email，JSON body） */
@Data
public class EmailRequest {
    @NotBlank(message = "邮箱不能为空")
    @Email(message = "邮箱格式不正确")
    private String username;
}
