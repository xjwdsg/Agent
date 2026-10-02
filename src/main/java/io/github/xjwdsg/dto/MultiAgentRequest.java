package io.github.xjwdsg.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.util.List;

@Data
public class MultiAgentRequest {
    @NotBlank(message = "问题不能为空")
    @Size(max = 2000, message = "问题长度不能超过2000")
    private String question;
    private List<Integer> role;
    @NotNull(message = "会话ID不能为空")
    private Integer sessionId;
}
