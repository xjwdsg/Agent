package io.github.xjwdsg.dto;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Builder;
import lombok.Data;
import lombok.ToString;

import java.time.LocalDateTime;

@ToString
@Data
@Builder
@TableName("chat")
public class Chat {
    /** 消息主键：chat 表独立自增 id（不要用 sessionid 当主键，否则同会话多条消息会冲突） */
    @TableId(value = "id", type = IdType.AUTO)
    private Integer id;
    /** 会话号（普通列，非主键） */
    @TableField("sessionid")
    private Integer sessionId;
    private Integer role;
    private String content;
    @TableField("create_time")
    private LocalDateTime createTime;
    @TableField("user_id")
    private Integer userId;
}
