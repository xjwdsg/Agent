package io.github.xjwdsg.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Data;

/**
 * 技能列表精简响应项：仅返回 skill 表的 id、name、storage_path 三个字段
 */
@Data
public class SkillListVO {
    /** 主键 */
    private Long id;

    /** 技能名称（目录名） */
    private String name;

    /** 完整存储目录，如 skills/team-a/backend/code-reviewer（对应 skill.storage_path） */
    @JsonProperty("storage_path")
    private String storagePath;
}
