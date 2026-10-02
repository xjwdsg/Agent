package io.github.xjwdsg.dto;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Builder;
import lombok.Data;

@Data
@Builder
@TableName("multi_agent_session")
public class MultiAgentSession {
    @TableField("user_id")
    private Integer userId;
    @TableField("session_id")
    private Integer sessionId;
    @TableField("agent_id")
    private String agentId;
    @TableField("title")
    private String title;
}
