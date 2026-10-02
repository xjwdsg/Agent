package io.github.xjwdsg.dto;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * AI Skill 元数据表 skill
 * 文件内容仍写磁盘 skills/ 目录，此表只存元数据（列表/详情用）
 */
@Data
@TableName("skill")
public class Skill {
    /** 主键 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 所属用户ID（后端从 token 解析） */
    @TableField("user_id")
    private Long userId;

    /** 上级文件夹（相对 skills/，多级用 / 分隔；空 = 根目录） */
    @TableField("parent_path")
    private String parentPath;

    /** 技能名称（目录名） */
    @TableField("name")
    private String name;

    /** 简短描述（元数据） */
    @TableField("description")
    private String description;

    /** SKILL.md 正文（存一份便于详情/搜索，避免读盘） */
    @TableField("core_instructions")
    private String coreInstructions;

    /** 完整存储目录，如 skills/team-a/backend/code-reviewer */
    @TableField("storage_path")
    private String storagePath;

    /** 1=正常 0=已删除（软删除） */
    @TableField("status")
    private Integer status;

    /** 创建时间 */
    @TableField("created_at")
    private LocalDateTime createdAt;

    /** 更新时间 */
    @TableField("updated_at")
    private LocalDateTime updatedAt;
}
