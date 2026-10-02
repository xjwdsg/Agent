package io.github.xjwdsg.dto;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Builder;
import lombok.Data;

import java.time.LocalDateTime;

@Builder
@Data
@TableName("react_chat")
public class ReactAgentChat {
    @TableId(type = com.baomidou.mybatisplus.annotation.IdType.AUTO)
    private int id;
    @TableField("sessionid")
    private int sessionId;
    @TableField("user_id")
    private int userId;
    @TableField("role")
    private int role;
    @TableField("content")
    private String content;
    @TableField("create_time")
    private LocalDateTime createTime;
}
