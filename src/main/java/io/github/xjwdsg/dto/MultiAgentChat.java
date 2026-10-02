package io.github.xjwdsg.dto;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;

import java.time.LocalDateTime;

@TableName("multi_agent_chat")
@AllArgsConstructor
@Builder
@Data
public class MultiAgentChat {
    @TableId(type = IdType.AUTO)
    private Integer id;
    @TableField("session_id")
    private Integer sessionId;
    @TableField("role")
    private Integer role;
    @TableField("content")
    private String content;
    @TableField("user_id")
    private Integer userId;
    @TableField("create_time")
    private LocalDateTime createTime;
}
