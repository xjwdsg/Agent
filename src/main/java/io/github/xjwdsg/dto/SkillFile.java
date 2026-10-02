package io.github.xjwdsg.dto;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * AI Skill 文件清单表 skill_file
 * 内容在磁盘，此表只存清单（列表展示各分组文件名/数量时用，避免读盘）
 */
@Data
@TableName("skill_file")
public class SkillFile {
    /** 主键 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** FK → skill.id */
    @TableField("skill_id")
    private Long skillId;

    /** 分组：references / assets / scripts */
    @TableField("group_type")
    private String groupType;

    /** 文件名（含后缀） */
    @TableField("filename")
    private String filename;

    /** 创建时间 */
    @TableField("created_at")
    private LocalDateTime createdAt;
}
