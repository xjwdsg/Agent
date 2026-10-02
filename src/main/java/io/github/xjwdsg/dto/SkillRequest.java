package io.github.xjwdsg.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.util.List;

/**
 * 创建/更新 Skill 请求体
 * 字段名使用 snake_case：core_instructions / references / assets / scripts
 */
@Data
public class SkillRequest {

    /** 技能名称（目录名，前端限制 ≤60 且禁止 / \ : * ? " < > |） */
    @NotBlank(message = "技能名称不能为空")
    @Size(max = 60, message = "技能名称长度不能超过60")
    private String name;

    /** 上级文件夹（相对 skills/，多级用 / 分隔；空 = 根目录）—— 可选，当前页面不传 */
    @JsonProperty("parent_path")
    private String parentPath;

    /** 简短描述（元数据） */
    @Size(max = 500, message = "描述长度不能超过500")
    private String description;

    /** SKILL.md 正文内容 */
    @NotBlank(message = "SKILL.md 内容不能为空")
    @JsonProperty("core_instructions")
    private String coreInstructions;

    /** references/ 目录下的文件 */
    private List<FileItem> references;

    /** assets/ 目录下的文件 */
    private List<FileItem> assets;

    /** scripts/ 目录下的文件 */
    private List<FileItem> scripts;
}
