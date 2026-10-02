package io.github.xjwdsg.dto;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Builder;
import lombok.Data;

@Data
@TableName("chat")
@Builder
public class ChatHistory {
    @TableField("sessionid")
    private Integer sessionId;
    @TableField("role")
    private Integer role;
    @TableField("content")
    private String content;
}
