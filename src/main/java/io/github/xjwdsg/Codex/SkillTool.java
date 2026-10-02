package io.github.xjwdsg.Codex;

import io.github.xjwdsg.Mapper.SkillMapper;
import io.github.xjwdsg.dto.Skill;
import dev.langchain4j.agent.tool.P;
import dev.langchain4j.agent.tool.Tool;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * 技能渐进式加载工具：把磁盘 skills/ 目录下的技能按需批量提供给智能体。
 * <p>
 * 工作流（避免把所有技能塞进上下文导致 token 爆炸）：
 * 1. 发现：{@link #listSkills} / {@link #searchSkills} —— 只返回技能名 + 一行描述；
 * 2. 批量加载：{@link #loadSkills} —— 一次加载 1~5 个技能的 SKILL.md 核心指令（可带文件清单）；
 * 3. 渐进深化：{@link #loadSkillFile} —— 按需读取某技能下的具体文件（references/scripts 等）。
 * <p>
 * 路径安全复用 {@link WorkspaceGuard}：技能统一位于 工作目录/skills/{parentPath}/{name}，
 * 与 DB storage_path 的 skills/ 前缀一致。
 */
@Slf4j
@Component
public class SkillTool {

    private final WorkspaceGuard guard;
    private final SkillMapper skillMapper;
    /** 技能根目录（相对工作目录） */
    private static final String SKILLS_SUB_PATH = "skills";

    /** 单次批量加载的技能数上限 */
    private static final int MAX_BATCH = 5;
    /** 单个技能 SKILL.md 输出上限（防 token 爆炸） */
    private static final int MAX_SKILL_CHARS = 6000;
    /** listSkills 单技能描述长度上限 */
    private static final int MAX_DESC_CHARS = 120;
    /** loadSkillFile 单文件读取大小上限 */
    private static final long MAX_FILE_SIZE = 512 * 1024;
    /** searchSkills 默认/硬上限 */
    private static final int DEFAULT_MAX_SEARCH = 20;
    private static final int HARD_MAX_SEARCH = 50;
    /** 与 SkillService 一致的非法字符：/ \ : * ? " < > | */
    private static final Pattern ILLEGAL = Pattern.compile("[\\\\/:*?\"<>|]");

    public SkillTool(WorkspaceGuard guard, SkillMapper skillMapper) {
        this.guard = guard;
        this.skillMapper = skillMapper;
    }

    /**
     * 供外部(ReactAgentImp)调用：根据技能 DB id + 磁盘绝对路径，生成要拼接进提示词的技能上下文。
     * 从 DB 查当前技能的粗略描述（name/description/storage_path），再带上磁盘绝对路径。
     * 技能不存在或已删除时返回空串（调用方可选择不拼接）。
     */
    public String buildSkillContext(Long skillId, String skillPath) {
        if (skillId == null) {
            return "";
        }
        Skill skill = skillMapper.selectById(skillId);
        if (skill == null || skill.getStatus() == null || skill.getStatus() != 1) {
            log.warn("buildSkillContext: 技能不存在或已删除 skillId={}", skillId);
            return "";
        }
        StringBuilder sb = new StringBuilder("【当前技能】\n");
        sb.append("- 名称: ").append(skill.getName()).append('\n');
        sb.append("- 描述: ").append(nvl(skill.getDescription())).append('\n');
        sb.append("- 存储路径: ").append(nvl(skill.getStoragePath())).append('\n');
        if (skillPath != null && !skillPath.isBlank()) {
            sb.append("- 磁盘绝对路径: ").append(skillPath.trim()).append('\n');
        }
        // 把技能文件清单 + SKILL.md 执行步骤直接内联进提示词，
        // 智能体无需再调用 listSkills/loadSkills/loadSkillFile 重复加载（避免死循环）
        appendSkillContent(sb, skill.getName());
        return sb.toString();
    }

    /** 把某技能的 SKILL.md 原文与内部文件清单追加进上下文 */
    private void appendSkillContent(StringBuilder sb, String skillName) {
        Path dir = resolveSkillDir(skillName);
        if (dir == null || !Files.isDirectory(dir)) {
            return;
        }
        sb.append("【技能文件清单】\n").append(fileTree(dir)).append('\n');
        Path md = dir.resolve("SKILL.md");
        if (Files.isRegularFile(md)) {
            try {
                String content = Files.readString(md, StandardCharsets.UTF_8);
                if (content.length() > MAX_SKILL_CHARS) {
                    content = content.substring(0, MAX_SKILL_CHARS)
                            + "\n...(已截断，如需完整内容可调用 loadSkillFile 深入)";
                }
                sb.append("【技能执行步骤(SKILL.md 原文)】\n").append(content).append('\n');
            } catch (IOException e) {
                sb.append("(读取 SKILL.md 失败: ").append(e.getMessage()).append(")\n");
            }
        }
    }

    /**
     * 批量版本：根据多个技能 DB id + 磁盘绝对路径，拼接所有技能的上下文。
     * 按索引一一对应；skillPaths 可缺失（对应项按 null 处理）。
     * 任一技能不存在/已删除会被跳过，全部无效时返回空串。
     */
    public String buildSkillContext(List<Long> skillIds, List<String> skillPaths) {
        if (skillIds == null || skillIds.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        int size = skillIds.size();
        for (int i = 0; i < size; i++) {
            Long id = skillIds.get(i);
            String path = (skillPaths != null && i < skillPaths.size()) ? skillPaths.get(i) : null;
            String one = buildSkillContext(id == null ? null : id.longValue(), path);
            if (!one.isEmpty()) {
                if (sb.length() > 0) {
                    sb.append('\n');
                }
                sb.append(one);
            }
        }
        return sb.toString();
    }

    @Tool("根据技能在数据库中的 id 查询其粗略描述与存储路径(技能元数据)")
    public String getSkillBrief(@P("技能在数据库中的 id") Long skillId) {
        log.info("SkillTool.getSkillBrief 调用: skillId={}", skillId);
        if (skillId == null) {
            return "技能 id 不能为空";
        }
        Skill skill = skillMapper.selectById(skillId);
        if (skill == null || skill.getStatus() == null || skill.getStatus() != 1) {
            return "技能不存在或已删除: id=" + skillId;
        }
        return "技能名: " + skill.getName()
                + "\n描述: " + nvl(skill.getDescription())
                + "\n存储路径: " + nvl(skill.getStoragePath());
    }

    @Tool("列出所有已安装技能(名称+一行描述)，用于挑选要加载的技能")
    public String listSkills() {
        log.info("SkillTool.listSkills 调用");
        Path root = resolveSkillsRoot();
        if (root == null) {
            return "技能目录不存在";
        }
        List<String> lines = new ArrayList<>();
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(root)) {
            for (Path skillDir : ds) {
                if (!Files.isDirectory(skillDir)) {
                    continue;
                }
                String name = skillDir.getFileName().toString();
                String desc = readSkillDescription(skillDir);
                lines.add("- " + name + (desc.isEmpty() ? "" : "：" + desc));
            }
        } catch (IOException e) {
            log.error("listSkills 失败", e);
            return "读取技能目录失败: " + e.getMessage();
        }
        if (lines.isEmpty()) {
            return "(未安装任何技能)";
        }
        return String.join("\n", lines);
    }

    @Tool("在全部技能定义中按关键字搜索，返回命中技能名与摘要，用于挑选要加载的技能")
    public String searchSkills(@P("搜索关键字或正则表达式") String pattern,
                               @P("是否按正则匹配(默认false)") Boolean regex,
                               @P("最大返回条数(默认20, 上限50)") Integer maxResults) {
        long t0 = System.currentTimeMillis();
        log.info("SkillTool.searchSkills 调用: pattern={}, regex={}", pattern, regex);
        if (pattern == null || pattern.isBlank()) {
            return "搜索关键字为空";
        }
        Path root = resolveSkillsRoot();
        if (root == null) {
            return "技能目录不存在";
        }
        int limit = (maxResults == null || maxResults <= 0)
                ? DEFAULT_MAX_SEARCH : Math.min(maxResults, HARD_MAX_SEARCH);
        Pattern p;
        try {
            p = Boolean.TRUE.equals(regex)
                    ? Pattern.compile(pattern)
                    : Pattern.compile(Pattern.quote(pattern), Pattern.CASE_INSENSITIVE);
        } catch (PatternSyntaxException e) {
            return "正则表达式无效: " + e.getMessage();
        }

        List<String> hits = new ArrayList<>();
        try (var walk = Files.walk(root)) {
            walk.filter(f -> Files.isRegularFile(f) && f.getFileName().toString().equals("SKILL.md"))
                .forEach(md -> {
                    if (hits.size() >= limit) {
                        return;
                    }
                    try {
                        String text = Files.readString(md, StandardCharsets.UTF_8);
                        if (p.matcher(text).find()) {
                            String skill = root.relativize(md.getParent()).toString().replace('\\', '/');
                            String snippet = snippetAround(text, pattern, MAX_DESC_CHARS);
                            hits.add("- " + skill + "：" + snippet);
                        }
                    } catch (IOException ignored) {
                        // 单个技能读取失败不影响整体搜索
                    }
                });
        } catch (IOException e) {
            return "搜索失败: " + e.getMessage();
        }
        if (hits.isEmpty()) {
            return "无匹配技能";
        }
        return String.join("\n", hits)
                + "\n--- 共 " + hits.size() + " 个技能命中，耗时 "
                + String.format("%.2fs", (System.currentTimeMillis() - t0) / 1000.0) + " ---";
    }

    @Tool("批量加载 1~5 个技能的完整定义(SKILL.md 核心指令)，多个技能名用逗号分隔")
    public String loadSkills(@P("技能名，多个用逗号分隔，如 code-reviewer,api-docs") String names,
                             @P("是否同时列出每个技能的内部文件清单(默认false，只返回 SKILL.md)") Boolean includeFiles) {
        log.info("SkillTool.loadSkills 调用: names={}, includeFiles={}", names, includeFiles);
        List<String> skillNames = parseNames(names);
        if (skillNames.isEmpty()) {
            return "技能名为空";
        }
        if (skillNames.size() > MAX_BATCH) {
            return "一次最多批量加载 " + MAX_BATCH + " 个技能，请分批调用";
        }

        StringBuilder sb = new StringBuilder();
        for (String name : skillNames) {
            Path dir = resolveSkillDir(name);
            if (dir == null || !Files.isDirectory(dir)) {
                sb.append("===== 技能[").append(name).append("]：不存在或名称非法 =====\n");
                continue;
            }
            sb.append("===== 技能: ").append(name).append(" =====\n");
            Path md = dir.resolve("SKILL.md");
            if (Files.isRegularFile(md)) {
                try {
                    String content = Files.readString(md, StandardCharsets.UTF_8);
                    if (content.length() > MAX_SKILL_CHARS) {
                        content = content.substring(0, MAX_SKILL_CHARS)
                                + "\n...(已截断，如需要可用 loadSkillFile 深入)";
                    }
                    sb.append(content).append('\n');
                } catch (IOException e) {
                    sb.append("(读取 SKILL.md 失败: ").append(e.getMessage()).append(")\n");
                }
            } else {
                sb.append("(该技能缺少 SKILL.md)\n");
            }
            if (Boolean.TRUE.equals(includeFiles)) {
                sb.append("-- 文件清单 --\n").append(fileTree(dir)).append('\n');
            }
        }
        return sb.toString();
    }

    @Tool("读取某个已加载技能内部的具体文件内容(渐进深入)，路径相对该技能目录，如 references/guide.md")
    public String loadSkillFile(@P("技能名") String skillName,
                                @P("相对该技能目录的文件路径，如 references/guide.md") String filePath) {
        log.info("SkillTool.loadSkillFile 调用: skill={}, file={}", skillName, filePath);
        if (skillName == null || filePath == null || skillName.isBlank() || filePath.isBlank()) {
            return "技能名与文件路径不能为空";
        }
        if (filePath.contains("..") || ILLEGAL.matcher(filePath).find()) {
            return "非法文件路径: " + filePath;
        }
        Path file = resolveSkillPath(skillName, filePath);
        if (file == null) {
            return "路径越界或技能不存在: " + skillName;
        }
        if (!Files.isRegularFile(file)) {
            return "文件不存在: " + skillName + "/" + filePath;
        }
        try {
            if (Files.size(file) > MAX_FILE_SIZE) {
                return "文件过大，跳过: " + filePath;
            }
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "读取文件失败: " + e.getMessage();
        }
    }

    // ==================== 私有工具 ====================

    /** 解析技能根目录 */
    private Path resolveSkillsRoot() {
        try {
            Path root = guard.resolve(SKILLS_SUB_PATH);
            return Files.isDirectory(root) ? root : null;
        } catch (SecurityException e) {
            return null;
        }
    }

    /** 校验技能名并解析到技能目录（防 ../ 与非法字符） */
    private Path resolveSkillDir(String name) {
        if (name == null || name.isBlank() || name.equals(".") || name.equals("..")
                || ILLEGAL.matcher(name).find()) {
            return null;
        }
        try {
            return guard.resolve(SKILLS_SUB_PATH + "/" + name.trim());
        } catch (SecurityException e) {
            return null;
        }
    }

    /** 校验技能名+相对文件路径后解析（防 ../ 与非法字符） */
    private Path resolveSkillPath(String skillName, String filePath) {
        if (resolveSkillDir(skillName) == null) {
            return null;
        }
        try {
            return guard.resolve(SKILLS_SUB_PATH + "/" + skillName.trim() + "/" + filePath.trim());
        } catch (SecurityException e) {
            return null;
        }
    }

    private List<String> parseNames(String names) {
        List<String> out = new ArrayList<>();
        if (names == null || names.isBlank()) {
            return out;
        }
        for (String s : names.split(",")) {
            if (!s.trim().isEmpty()) {
                out.add(s.trim());
            }
        }
        return out;
    }

    /** 空值兜底 */
    private String nvl(String s) {
        return s == null ? "" : s;
    }

    /** 读 SKILL.md 第一段非空正文当描述（跳过 markdown 标题） */
    private String readSkillDescription(Path skillDir) {
        Path md = skillDir.resolve("SKILL.md");
        if (!Files.isRegularFile(md)) {
            return "";
        }
        try {
            return Files.readString(md, StandardCharsets.UTF_8).lines()
                    .map(String::trim)
                    .filter(l -> !l.isEmpty() && !l.startsWith("#"))
                    .findFirst()
                    .map(l -> l.length() > MAX_DESC_CHARS ? l.substring(0, MAX_DESC_CHARS) + "…" : l)
                    .orElse("");
        } catch (IOException e) {
            return "";
        }
    }

    /** 提取关键字附近的一段文本作为摘要 */
    private String snippetAround(String text, String keyword, int len) {
        int idx = text.indexOf(keyword);
        if (idx < 0) {
            idx = 0;
        }
        int start = Math.max(0, idx - len / 2);
        int end = Math.min(text.length(), start + len);
        String s = text.substring(start, end).replace('\n', ' ').trim();
        return (start > 0 ? "…" : "") + s + (end < text.length() ? "…" : "");
    }

    /** 列出技能目录内全部文件（相对路径，按名排序） */
    private String fileTree(Path dir) {
        List<String> files = new ArrayList<>();
        try (var walk = Files.walk(dir)) {
            walk.filter(Files::isRegularFile).sorted().forEach(p ->
                    files.add("  " + dir.relativize(p).toString().replace('\\', '/')));
        } catch (IOException e) {
            return "(读取文件清单失败)";
        }
        return files.isEmpty() ? "  (无文件)" : String.join("\n", files);
    }
}
