package io.github.xjwdsg.dto;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;

@NoArgsConstructor
@AllArgsConstructor
@Builder
@Data
@TableName("car")
public class Driver {
    @TableId(type = IdType.AUTO)
    private Integer id;
    @TableField("username")
    private String username;
    private String password;
    private BigDecimal locationn;
    private BigDecimal locatione;
    private Integer start;
    private String car;
}
