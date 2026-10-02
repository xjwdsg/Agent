package io.github.xjwdsg.dto;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Builder;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@Builder
@TableName("react_conclusion")
public class ReactConclusion {
    @TableField("session_id")
    private int sessionId;
    @TableField("user_id")
    private int userId;
    @TableField("content")
    private String content;
    @TableField("create_time")
    private LocalDateTime createTime;
}
