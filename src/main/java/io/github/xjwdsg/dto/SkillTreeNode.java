package io.github.xjwdsg.dto;

import lombok.Data;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 技能目录树节点
 * type = "folder"（用户/分组文件夹，children 非空） | "skill"（技能，含内部文件结构） | "file"（文件叶子）
 * 目录树已按用户隔离（由接口层从 token 解析 userId 后查询）
 */
@Data
public class SkillTreeNode {
    /** 节点类型：folder / skill / file */
    private String type;

    /** 节点名：文件夹名 / 技能名 / 文件名 */
    private String name;

    /** 相对路径：文件夹如 skills/team-a/backend；技能即 storagePath；文件如 skills/team-a/backend/code-reviewer/references/guide.md */
    private String path;

    /** 以下字段仅 type=skill 时有值 */
    private String description;
    private Long refCount;
    private Long assetCount;
    private Long scriptCount;
    private LocalDateTime updatedAt;

    /** type=folder（用户/分组文件夹）与 type=skill 时非空；type=file 为空 */
    private List<SkillTreeNode> children = new ArrayList<>();
}
