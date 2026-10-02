package io.github.xjwdsg.dto;

import com.baomidou.mybatisplus.annotation.*;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;

@AllArgsConstructor
@NoArgsConstructor
@Data
@Builder
@TableName("users")
public class User {
    @TableId(type = IdType.AUTO)
    private int id;
    @TableField(value = "username")
    private String username;
    @TableField(value = "password")
    private String password;
}
