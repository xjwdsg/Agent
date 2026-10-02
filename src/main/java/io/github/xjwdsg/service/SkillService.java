package io.github.xjwdsg.service;

import io.github.xjwdsg.Mapper.SkillFileMapper;
import io.github.xjwdsg.Mapper.SkillMapper;
import io.github.xjwdsg.bean.Result;
import io.github.xjwdsg.config.PropertyConfig.SkillConfiguration;
import io.github.xjwdsg.dto.FileItem;
import io.github.xjwdsg.dto.Skill;
import io.github.xjwdsg.dto.SkillDetail;
import io.github.xjwdsg.dto.SkillFile;
import io.github.xjwdsg.dto.SkillListVO;
import io.github.xjwdsg.dto.SkillRequest;
import io.github.xjwdsg.dto.SkillTreeNode;
import io.github.xjwdsg.dto.SkillVO;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * AI Skill 在线创建器业务层
 * <p>
 * 目录约定：磁盘目录 = 配置 skill.path 的值（如 D:/workspace/skills）拼在最前 + 前端传来的 parentPath + 技能名；
 * DB 中 storage_path 存相对路径（如 skills/code-reviewer 或 skills/team-a/backend/code-reviewer，与前端展示一致）。
 * <p>
 * 安全校验（与前端保持一致并做兜底）：
 * 1. name 禁止 / \ : * ? " &lt; &gt; |（避免破坏目录结构），且不能为 . / ..
 * 2. filename 只允许普通文件名，禁止路径分隔符与 ..
 * 3. 所有文件归一化后必须仍落在技能根目录之下（防路径穿越）
 */
@Slf4j
@Service
public class SkillService {

    /** 与前端一致的非法字符：/ \ : * ? " < > | */
    private static final Pattern ILLEGAL = Pattern.compile("[\\\\/:*?\"<>|]");
    private static final int NAME_MAX_LENGTH = 60;
    private static final int DESCRIPTION_MAX_LENGTH = 255;

    public static final String GROUP_REFERENCES = "references";
    public static final String GROUP_ASSETS = "assets";
    public static final String GROUP_SCRIPTS = "scripts";

    @Autowired
    private SkillMapper skillMapper;
    @Autowired
    private SkillFileMapper skillFileMapper;
    @Autowired
    private SkillConfiguration skillConfiguration;

    // ============================== 创建 ==============================

    /**
     * 创建技能：写磁盘 + 写元数据 + 写文件清单
     * 顺序：先整体校验 → 重名校验 → 写磁盘 → 写 DB（失败则回滚磁盘与刚插入的元数据行）
     */
    @Transactional
    public Result createSkill(Long userId, SkillRequest req) {
        // 1) 基础校验
        String name = trimToNull(req == null ? null : req.getName());
        if (name == null) {
            return fail(400, "技能名称不能为空");
        }
        if (name.length() > NAME_MAX_LENGTH) {
            return fail(400, "技能名称不能超过 60 个字符");
        }
        if (ILLEGAL.matcher(name).find() || name.equals(".") || name.equals("..")) {
            return fail(400, "名称不能包含 / \\ : * ? \" < > | 等非法字符");
        }
        String parentPath = normalizeParentPath(req.getParentPath());
        if (parentPath == null) {
            return fail(400, "非法的上级文件夹路径");
        }
        if (!StringUtils.hasText(req.getDescription())) {
            return fail(400, "请输入技能描述");
        }
        if (!StringUtils.hasText(req.getCoreInstructions())) {
            return fail(400, "请输入 SKILL.md 正文内容");
        }
        String description = req.getDescription().trim();
        if (description.length() > DESCRIPTION_MAX_LENGTH) {
            description = description.substring(0, DESCRIPTION_MAX_LENGTH);
        }
        String coreInstructions = req.getCoreInstructions().trim();
        // 2) 文件名校验（先整体校验，避免写了一半才失败）
        String fileErr = validateFileGroups(req);
        if (fileErr != null) {
            return fail(400, fileErr);
        }

        // 3) 重名校验：每个用户同一上级文件夹下技能名唯一
        if (skillMapper.selectByUserAndName(userId, name, parentPath) != null) {
            return fail(400, "同名技能已存在");
        }

        // 4) 计算目标目录：skill.path + parentPath + name（含路径穿越兜底）
        Path dir = resolveSkillDir(parentPath, name);
        if (dir == null) {
            return fail(400, "非法的技能名称");
        }

        // 5) 先写磁盘
        try {
            writeSkillToDisk(dir, coreInstructions, req);
        } catch (Exception e) {
            log.error("写入技能文件失败 name={}, dir={}", name, dir, e);
            deleteDirectoryRecursively(dir);
            return fail(500, "写入文件失败: " + e.getMessage());
        }

        // 6) 再写数据库（失败则回滚磁盘与刚插入的元数据行）
        String storagePath = buildStoragePath(parentPath, name);
        Skill skill = new Skill();
        skill.setUserId(userId);
        skill.setParentPath(parentPath);
        skill.setName(name);
        skill.setDescription(description);
        skill.setCoreInstructions(coreInstructions);
        skill.setStoragePath(storagePath);
        skill.setStatus(1);
        skill.setCreatedAt(LocalDateTime.now());
        skill.setUpdatedAt(LocalDateTime.now());
        try {
            skillMapper.insert(skill);
            insertSkillFiles(skill.getId(), req);
        } catch (Exception e) {
            log.error("保存技能元数据失败 name={}", name, e);
            if (skill.getId() != null) {
                skillMapper.deleteById(skill.getId());
            }
            deleteDirectoryRecursively(dir);
            return fail(500, "保存失败: " + e.getMessage());
        }
        return Result.ok("Skill 创建成功", Map.of("path", storagePath));
    }

    // ============================== 列表 ==============================

    /**
     * 当前用户未删除的技能列表（按用户隔离：userId 由登录 token 解析）。
     * 返回 skill 表的精简字段列表：id、name、storage_path（未删除，按更新时间倒序）。
     */
    public Result listSkills(Long userId) {
        List<SkillListVO> skills = skillMapper.selectListBriefByUserId(userId);
        return Result.ok("获取成功", skills);
    }

    /**
     * 当前用户的完整技能目录树（按用户隔离，仅未删除技能）：
     * 根 → 用户文件夹(type=folder) → 技能(type=skill) → SKILL.md + references/assets/scripts 分组文件夹 → 文件叶子(type=file)。
     * 前端可逐级展开，直到看到具体技能目录下的文件。
     */
    public Result listSkillTree(Long userId) {
        List<SkillVO> skills = skillMapper.selectListByUserId(userId);
        List<SkillFile> files = skillFileMapper.selectByUserId(userId);
        return Result.ok("获取成功", buildSkillTree(skills, files));
    }
    /**
     * 把扁平的技能列表与文件清单组装成完整目录树：
     * 根 → 用户文件夹(type=folder) → 技能(type=skill) → 内部文件
     *     （SKILL.md + references/assets/scripts 分组文件夹 + 文件叶子 type=file）
     * 例：parent_path=team-a/backend + name=code-reviewer
     *     → 根/team-a(folder)/backend(folder)/code-reviewer(skill)/references(folder)/guide.md(file)
     */
    private List<SkillTreeNode> buildSkillTree(List<SkillVO> skills, List<SkillFile> files) {
        // 文件清单按 skillId 分组，避免每技能再查库
        Map<Long, List<SkillFile>> filesBySkill = new HashMap<>();
        for (SkillFile f : files) {
            filesBySkill.computeIfAbsent(f.getSkillId(), k -> new ArrayList<>()).add(f);
        }

        // 用户文件夹节点缓存：parent_path 相对路径 -> 节点
        Map<String, SkillTreeNode> folderMap = new HashMap<>();
        SkillTreeNode root = new SkillTreeNode();
        root.setType("folder");
        root.setName("");
        root.setPath("");
        folderMap.put("", root);

        for (SkillVO vo : skills) {
            String parentPath = vo.getParentPath() == null ? "" : vo.getParentPath();
            // 1) 逐级补齐用户文件夹节点（父文件夹先于子文件夹创建，必已存在）
            if (!parentPath.isEmpty()) {
                String key = "";
                for (String segment : parentPath.split("/")) {
                    key = key.isEmpty() ? segment : key + "/" + segment;
                    SkillTreeNode folder = folderMap.get(key);
                    if (folder == null) {
                        folder = new SkillTreeNode();
                        folder.setType("folder");
                        folder.setName(segment);
                        folder.setPath("skills/" + key);
                        folderMap.put(key, folder);
                        folderMap.get(parentPathOf(key)).getChildren().add(folder);
                    }
                }
            }
            // 2) 技能节点：挂到所属文件夹下，并展开其内部文件结构
            SkillTreeNode node = new SkillTreeNode();
            node.setType("skill");
            node.setName(vo.getName());
            node.setPath(vo.getStoragePath());
            node.setDescription(vo.getDescription());
            node.setRefCount(vo.getRefCount());
            node.setAssetCount(vo.getAssetCount());
            node.setScriptCount(vo.getScriptCount());
            node.setUpdatedAt(vo.getUpdatedAt());
            attachSkillFiles(node, vo, filesBySkill.getOrDefault(vo.getId(), List.of()));
            folderMap.get(parentPath).getChildren().add(node);
        }
        return root.getChildren();
    }

    /** 给技能节点挂上内部文件结构：SKILL.md + references/assets/scripts 分组（分组下是文件叶子） */
    private void attachSkillFiles(SkillTreeNode skillNode, SkillVO vo, List<SkillFile> files) {
        // SKILL.md（每个技能都有）
        SkillTreeNode skillMd = new SkillTreeNode();
        skillMd.setType("file");
        skillMd.setName("SKILL.md");
        skillMd.setPath(vo.getStoragePath() + "/SKILL.md");
        skillNode.getChildren().add(skillMd);

        // 三个分组：references / assets / scripts
        attachGroup(skillNode, vo, files, GROUP_REFERENCES);
        attachGroup(skillNode, vo, files, GROUP_ASSETS);
        attachGroup(skillNode, vo, files, GROUP_SCRIPTS);
    }

    /** 把一个分组挂到技能节点下（分组内无文件则不展示该分组） */
    private void attachGroup(SkillTreeNode skillNode, SkillVO vo, List<SkillFile> files, String group) {
        List<SkillTreeNode> fileNodes = new ArrayList<>();
        for (SkillFile f : files) {
            if (!group.equals(f.getGroupType())) {
                continue;
            }
            SkillTreeNode fileNode = new SkillTreeNode();
            fileNode.setType("file");
            fileNode.setName(f.getFilename());
            fileNode.setPath(vo.getStoragePath() + "/" + group + "/" + f.getFilename());
            fileNodes.add(fileNode);
        }
        if (fileNodes.isEmpty()) {
            return;
        }
        SkillTreeNode groupNode = new SkillTreeNode();
        groupNode.setType("folder");
        groupNode.setName(group);
        groupNode.setPath(vo.getStoragePath() + "/" + group);
        groupNode.setChildren(fileNodes);
        skillNode.getChildren().add(groupNode);
    }

    /** 取文件夹路径的上级路径（如 team-a/backend → team-a，根目录 → ""） */
    private String parentPathOf(String path) {
        int idx = path.lastIndexOf('/');
        return idx < 0 ? "" : path.substring(0, idx);
    }

    // ============================== 详情 ==============================

    /** 详情：元数据来自 DB（避免读盘），references/assets/scripts 内容从磁盘读取 */
    public Result getSkillDetail(Long userId, String name, String parentPath) {
        String normalizedParent = normalizeParentPath(parentPath);
        if (normalizedParent == null) {
            return fail(400, "非法的上级文件夹路径");
        }
        Skill skill = skillMapper.selectByUserAndName(userId, trimToNull(name), normalizedParent);
        if (skill == null) {
            return fail(404, "技能不存在");
        }
        List<SkillFile> files = skillFileMapper.selectListBySkillId(skill.getId());
        // 磁盘目录：skill.path + parentPath + name（parentPath/name 来自 DB，已校验，不会穿越）
        Path dir = resolveSkillDir(skill.getParentPath(), skill.getName());

        SkillDetail detail = new SkillDetail();
        detail.setId(skill.getId());
        detail.setParentPath(skill.getParentPath());
        detail.setName(skill.getName());
        detail.setDescription(skill.getDescription());
        detail.setCoreInstructions(skill.getCoreInstructions());
        detail.setStoragePath(skill.getStoragePath());
        detail.setReferences(readFiles(dir, files, GROUP_REFERENCES));
        detail.setAssets(readFiles(dir, files, GROUP_ASSETS));
        detail.setScripts(readFiles(dir, files, GROUP_SCRIPTS));
        return Result.ok("获取成功", detail);
    }

    // ============================== 删除 ==============================

    /** 软删除：status 置 0，列表不再展示（磁盘文件与 skill_file 清单保留，便于后续恢复/物理清理任务） */
    public Result deleteSkill(Long userId, String name, String parentPath) {
        String normalizedParent = normalizeParentPath(parentPath);
        if (normalizedParent == null) {
            return fail(400, "非法的上级文件夹路径");
        }
        int rows = skillMapper.softDeleteByUserAndName(userId, trimToNull(name), normalizedParent);
        if (rows == 0) {
            return fail(404, "技能不存在");
        }
        return Result.ok("删除成功", null);
    }

    // ============================== 更新 ==============================

    /**
     * 更新技能：名称/上级文件夹作为目录定位键不可改。
     * 顺序：先更新 DB（事务内，DB 为权威源）→ 后重写磁盘。
     * DB 失败 → 事务回滚（磁盘未动，保持一致旧状态）；
     * 磁盘写入失败 → DB 已是新状态，磁盘留旧内容（返回错误提示，下次更新基于新状态重写，自愈）。
     */
    @Transactional
    public Result updateSkill(Long userId, String name, String parentPath, SkillRequest req) {
        name = trimToNull(name);
        if (name == null) {
            return fail(400, "技能名称不能为空");
        }
        String normalizedParent = normalizeParentPath(parentPath);
        if (normalizedParent == null) {
            return fail(400, "非法的上级文件夹路径");
        }
        if (req == null || !StringUtils.hasText(req.getDescription())) {
            return fail(400, "请输入技能描述");
        }
        if (!StringUtils.hasText(req.getCoreInstructions())) {
            return fail(400, "请输入 SKILL.md 正文内容");
        }
        String description = req.getDescription().trim();
        if (description.length() > DESCRIPTION_MAX_LENGTH) {
            description = description.substring(0, DESCRIPTION_MAX_LENGTH);
        }
        String fileErr = validateFileGroups(req);
        if (fileErr != null) {
            return fail(400, fileErr);
        }

        Skill exist = skillMapper.selectByUserAndName(userId, name, normalizedParent);
        if (exist == null) {
            return fail(404, "技能不存在");
        }
        Path dir = resolveSkillDir(normalizedParent, name);
        if (dir == null) {
            return fail(400, "非法的技能名称");
        }

        // ① 先更新 DB（事务内：元数据 + 重建文件清单）—— DB 是权威源，必须先成功
        try {
            skillMapper.updateMetaByUserAndName(userId, name, normalizedParent,
                    description, req.getCoreInstructions().trim(), exist.getStoragePath());
            skillFileMapper.deleteBySkillId(exist.getId());
            insertSkillFiles(exist.getId(), req);
        } catch (Exception e) {
            log.error("更新技能元数据失败 name={}", name, e);
            return fail(500, "保存失败: " + e.getMessage());
        }

        // ② 后重写磁盘：DB 已提交新状态，磁盘写入失败仅留旧内容（返回错误，下次更新自愈）
        try {
            writeSkillToDisk(dir, req.getCoreInstructions().trim(), req);
        } catch (Exception e) {
            log.error("更新技能文件失败 name={}, dir={}", name, dir, e);
            return fail(500, "写入文件失败: " + e.getMessage());
        }
        return Result.ok("Skill 更新成功", Map.of("path", exist.getStoragePath()));
    }

    // ============================== 私有工具 ==============================

    /**
     * 计算技能磁盘目录：技能统一落在 配置 skill.path 下的 skills/ 目录，
     * 与 DB storage_path 的 skills/ 前缀保持一致。
     * 例：skill.path=D:/workspace, parentPath=team-a/backend, name=code-reviewer
     *     → D:/workspace/skills/team-a/backend/code-reviewer
     * normalize() 后必须仍以 skills 根目录开头（防路径穿越，纵深防御）。
     */
    private Path resolveSkillDir(String parentPath, String name) {
        String configPath = skillConfiguration.getPath();
        // skill.path 未配置时，skills 目录落在当前工作目录下的 skills/
        Path root = Paths.get(StringUtils.hasText(configPath) ? configPath : ".")
                .toAbsolutePath().normalize();
        Path skillsRoot = root.resolve("skills").normalize();
        Path dir = skillsRoot.resolve(parentPath).resolve(name).normalize();
        if (!dir.startsWith(skillsRoot)) {
            return null;
        }
        return dir;
    }
    /** 写 SKILL.md 与 references/assets/scripts 三个分组 */
    private void writeSkillToDisk(Path dir, String coreInstructions, SkillRequest req) throws IOException {
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("SKILL.md"), coreInstructions, StandardCharsets.UTF_8);
        writeFiles(dir.resolve(GROUP_REFERENCES), req.getReferences());
        writeFiles(dir.resolve(GROUP_ASSETS), req.getAssets());
        writeFiles(dir.resolve(GROUP_SCRIPTS), req.getScripts());
    }
    /**
     * 写一组文件。与前端一致：filename 为空的行跳过；
     * 非空文件名已在上层 validateFileGroups 校验过（含路径穿越防护），此处直接写。
     */
    private void writeFiles(Path parent, List<FileItem> items) throws IOException {
        if (items == null || items.isEmpty()) {
            return;
        }
        Files.createDirectories(parent);
        for (FileItem item : items) {
            if (item == null) {
                continue;
            }
            String filename = item.getFilename() == null ? "" : item.getFilename().trim();
            if (filename.isEmpty()) {
                continue;
            }
            Files.writeString(parent.resolve(filename),
                    item.getContent() == null ? "" : item.getContent(), StandardCharsets.UTF_8);
        }
    }

    /** 整体校验三个分组的文件名，返回第一个错误信息（null 表示通过） */
    private String validateFileGroups(SkillRequest req) {
        for (List<FileItem> group : List.of(req.getReferences(), req.getAssets(), req.getScripts())) {
            if (group == null) {
                continue;
            }
            for (FileItem item : group) {
                if (item == null) {
                    continue;
                }
                String filename = item.getFilename() == null ? "" : item.getFilename().trim();
                if (filename.isEmpty()) {
                    continue;
                }
                String err = validateFileName(filename);
                if (err != null) {
                    return err;
                }
            }
        }
        return null;
    }

    /** 文件名安全校验：只允许普通文件名 */
    private String validateFileName(String filename) {
        if (filename.equals(".") || filename.equals("..")) {
            return "非法文件名: " + filename;
        }
        if (filename.contains("/") || filename.contains("\\")) {
            return "文件名不能包含路径分隔符: " + filename;
        }
        if (ILLEGAL.matcher(filename).find()) {
            return "文件名不能包含 / \\ : * ? \" < > | 等非法字符: " + filename;
        }
        if (!filename.equals(new File(filename).getName())) {
            return "非法文件名: " + filename;
        }
        return null;
    }
    /**
     * 归一化上级文件夹：去首尾斜杠、统一 /，逐段校验；
     * 返回 null 表示非法，否则返回归一化后的 parentPath（根目录为 ""）。
     */
    private String normalizeParentPath(String parentPath) {
        if (parentPath == null) {
            return "";
        }
        String normalized = parentPath.trim().replace('\\', '/').replaceAll("^/+|/+$", "");
        if (normalized.isEmpty()) {
            return "";
        }
        for (String segment : normalized.split("/")) {
            if (segment.isEmpty() || segment.equals(".") || segment.equals("..")
                    || ILLEGAL.matcher(segment).find()) {
                return null;
            }
        }
        return normalized;
    }

    /** 拼接相对存储路径：skills/{parentPath}/{name}（根目录时 skills/{name}） */
    private String buildStoragePath(String parentPath, String name) {
        return parentPath.isEmpty() ? "skills/" + name : "skills/" + parentPath + "/" + name;
    }

    /** 把请求体三个分组收集成 skill_file 清单并批量插入（空行跳过） */
    private void insertSkillFiles(Long skillId, SkillRequest req) {
        List<SkillFile> files = new ArrayList<>();
        collectFileItems(files, skillId, GROUP_REFERENCES, req.getReferences());
        collectFileItems(files, skillId, GROUP_ASSETS, req.getAssets());
        collectFileItems(files, skillId, GROUP_SCRIPTS, req.getScripts());
        if (!files.isEmpty()) {
            skillFileMapper.insertBatch(files);
        }
    }

    private void collectFileItems(List<SkillFile> out, Long skillId, String group, List<FileItem> items) {
        if (items == null) {
            return;
        }
        for (FileItem item : items) {
            if (item == null) {
                continue;
            }
            String filename = item.getFilename() == null ? "" : item.getFilename().trim();
            if (filename.isEmpty()) {
                continue;
            }
            SkillFile f = new SkillFile();
            f.setSkillId(skillId);
            f.setGroupType(group);
            f.setFilename(filename);
            f.setCreatedAt(LocalDateTime.now());
            out.add(f);
        }
    }

    /** 从磁盘读取某分组文件内容（清单来自 DB） */
    private List<FileItem> readFiles(Path dir, List<SkillFile> files, String group) {
        List<FileItem> result = new ArrayList<>();
        for (SkillFile f : files) {
            if (!group.equals(f.getGroupType())) {
                continue;
            }
            FileItem item = new FileItem();
            item.setFilename(f.getFilename());
            Path file = dir.resolve(group).resolve(f.getFilename());
            try {
                item.setContent(Files.readString(file, StandardCharsets.UTF_8));
            } catch (IOException e) {
                log.warn("读取技能文件失败，已跳过: {}", file, e);
                item.setContent(null);
            }
            result.add(item);
        }
        return result;
    }

    private void deleteDirectoryRecursively(Path dir) {
        if (dir == null || !Files.exists(dir)) {
            return;
        }
        try (var stream = Files.walk(dir)) {
            stream.sorted(Comparator.reverseOrder())
                    .forEach(p -> {
                        try {
                            Files.deleteIfExists(p);
                        } catch (IOException ignored) {
                            // 忽略单个文件删除失败
                        }
                    });
        } catch (IOException e) {
            log.warn("清理目录失败: {}", dir, e);
        }
    }

    private String trimToNull(String s) {
        if (s == null) {
            return null;
        }
        String trimmed = s.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private Result fail(int code, String message) {
        return new Result(code, message, null);
    }
}
