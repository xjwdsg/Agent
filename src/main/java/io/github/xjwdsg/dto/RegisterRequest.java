package io.github.xjwdsg.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;

/** 注册请求（POST /register，JSON body）。type：1-普通用户，2-司机 */
@Data
public class RegisterRequest {
    @NotBlank(message = "用户名（邮箱）不能为空")
    @Email(message = "用户名必须是合法邮箱")
    private String username;
    @NotBlank(message = "密码不能为空")
    @Size(min = 6, max = 20, message = "密码长度需在6-20位之间")
    private String password;
    @NotNull(message = "注册类型不能为空")
    @Min(value = 1, message = "注册类型仅支持 1-普通用户 / 2-司机")
    @Max(value = 2, message = "注册类型仅支持 1-普通用户 / 2-司机")
    private Integer type;
    @NotBlank(message = "邮箱验证码不能为空")
    @Pattern(regexp = "^\\d{6}$", message = "验证码必须是6位数字")
    private String emailcode;
}
