package io.github.xjwdsg.dto;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.sql.Date;
import java.time.LocalDateTime;

@TableName("sessionid")
@Data
public class Session {
    @TableField("userid")
    private Integer userId;
    @TableField("sessionid")
    private Integer sessionId;
    @TableField("title")
    private String title;
    @TableField("create_time")
    private LocalDateTime date;
}
