package io.github.xjwdsg.dto;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import io.netty.channel.local.LocalAddress;
import lombok.Builder;
import lombok.Data;

import java.time.LocalDateTime;

@Builder
@Data
@TableName("conclusion")
public class Conclusion {
    @TableField("session_id")
    private Integer sessionId;
    @TableField("user_id")
    private Integer userId;
    @TableField("content")
    private String content;
    @TableField("create_time")
    private LocalDateTime createTime;
}
