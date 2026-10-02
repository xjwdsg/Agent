package io.github.xjwdsg.dto;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.google.type.DateTime;
import lombok.Builder;
import lombok.Data;

import java.time.LocalDateTime;

@Builder
@Data
@TableName("memory_cache")
public class MemoryCache {
    @TableField("user_id")
    private Integer userId;
    @TableId(value = "id",type = IdType.AUTO )
    private Integer id;
    @TableField("session_id")
    private Integer sessionId;
    @TableField("create_time")
    private LocalDateTime dateTime;
    @TableField("content")
    private String content;
}
