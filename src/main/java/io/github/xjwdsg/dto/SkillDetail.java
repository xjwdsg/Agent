package io.github.xjwdsg.dto;

import lombok.Data;

import java.util.List;

/**
 * 技能详情响应（元数据 + 从磁盘读取的 references/assets/scripts 文件内容）
 */
@Data
public class SkillDetail {
    private Long id;
    private String parentPath;
    private String name;
    private String description;
    private String coreInstructions;
    private String storagePath;

    private List<FileItem> references;
    private List<FileItem> assets;
    private List<FileItem> scripts;
}
