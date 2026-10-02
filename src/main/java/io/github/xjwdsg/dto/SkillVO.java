package io.github.xjwdsg.dto;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * 技能列表响应项（不含 core_instructions，避免列表时传输大文本）
 * 附带各分组文件数量（来自 skill_file 清单表）
 */
@Data
public class SkillVO {
    private Long id;
    private String parentPath;
    private String name;
    private String description;
    private String storagePath;
    private Integer status;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    /** references 分组文件数 */
    private Long refCount;
    /** assets 分组文件数 */
    private Long assetCount;
    /** scripts 分组文件数 */
    private Long scriptCount;
}
