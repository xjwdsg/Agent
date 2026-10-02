package io.github.xjwdsg.Codex;

import dev.langchain4j.agent.tool.P;
import dev.langchain4j.agent.tool.Tool;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * 代码/全文搜索工具类（仅允许在工作目录内操作）。
 * <p>
 * 提供两类搜索能力：
 * 1. {@link #grep}: 按关键字或正则递归搜索文件内容，返回 文件:行号:代码；
 * 2. {@link #findFiles}: 按 glob 通配符递归查找文件名。
 * 输出均设上限，防止匹配过多导致 token 爆炸。
 * </p>
 */
@Slf4j
public class SearchFile {

    private final WorkspaceGuard guard;

    /** grep 默认 / 硬上限：防止输出爆 token */
    private static final int DEFAULT_MAX_RESULTS = 50;
    private static final int HARD_MAX_RESULTS    = 200;
    /** findFiles 默认 / 硬上限 */
    private static final int DEFAULT_MAX_FILES   = 100;
    private static final int HARD_MAX_FILES      = 500;
    /** 匹配行超长截断 */
    private static final int MAX_LINE_CHARS      = 200;
    /** 超过该大小(字节)的文件跳过，避免大文件读爆内存 */
    private static final long MAX_FILE_SIZE      = 8L * 1024 * 1024;
    /** 默认忽略的目录（构建产物/版本库/依赖等） */
    private static final List<String> IGNORED_DIRS = List.of(
            ".git", ".idea", ".svn", ".hg", "node_modules", "target",
            "build", "out", "dist", ".m2", ".gradle", "logs", "data",
            ".cache", "classes", "generated-sources");

    public SearchFile(WorkspaceGuard guard) {
        this.guard = guard;
    }

    /**
     * 在指定目录下递归搜索文件内容。
     * 支持关键字或正则、大小写敏感控制、扩展名过滤、上下文行数、返回条数上限。
     *
     * @return 匹配结果（文件:行号:代码），末尾带统计摘要
     */
    @Tool("在指定目录下递归搜索文件内容(支持关键字/正则)，返回 文件:行号:代码，用于快速定位代码")
    public String grep(@P("搜索根目录(相对工作目录)") String path,
                       @P("搜索关键字或正则表达式") String pattern,
                       @P("文件扩展名过滤(可选, 逗号分隔, 如 java,xml,yml)") String fileExt,
                       @P("是否按正则匹配(默认false)") Boolean regex,
                       @P("是否忽略大小写(默认false)") Boolean ignoreCase,
                       @P("最大返回条数(默认50, 上限200)") Integer maxResults,
                       @P("匹配行前后上下文行数(可选, 默认0)") Integer contextLines) {
        long t0 = System.currentTimeMillis();
        log.info("SearchFile.grep 调用: path={}, pattern={}, fileExt={}, regex={}, ignoreCase={}, maxResults={}, contextLines={}",
                path, pattern, fileExt, regex, ignoreCase, maxResults, contextLines);

        if (pattern == null || pattern.isBlank()) {
            return "搜索关键字为空";
        }
        Path root;
        try {
            root = guard.resolve(path);
        } catch (SecurityException e) {
            return e.getMessage();
        }
        if (!Files.exists(root)) {
            return "目录不存在: " + path;
        }
        if (!Files.isDirectory(root)) {
            return "不是目录: " + path;
        }

        int limit = (maxResults == null || maxResults <= 0)
                ? DEFAULT_MAX_RESULTS : Math.min(maxResults, HARD_MAX_RESULTS);
        int ctx = (contextLines == null || contextLines < 0)
                ? 0 : Math.min(contextLines, 5);
        boolean isRegex = Boolean.TRUE.equals(regex);
        boolean noCase = Boolean.TRUE.equals(ignoreCase);

        Pattern p;
        try {
            p = isRegex
                    ? Pattern.compile(pattern, noCase ? Pattern.CASE_INSENSITIVE : 0)
                    : Pattern.compile(Pattern.quote(pattern), noCase ? Pattern.CASE_INSENSITIVE : 0);
        } catch (PatternSyntaxException e) {
            return "正则表达式无效: " + e.getMessage();
        }

        List<String> exts = parseExts(fileExt);
        List<String> results = new ArrayList<>();
        List<String> matchedFiles = new ArrayList<>();
        int[] matchCount = {0};
        boolean[] truncated = {false};

        try {
            Files.walkFileTree(root, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                    String name = dir.getFileName() == null ? "" : dir.getFileName().toString();
                    if (!dir.equals(root) && IGNORED_DIRS.contains(name)) {
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    if (matchCount[0] >= limit) {
                        truncated[0] = true;
                        return FileVisitResult.TERMINATE;
                    }
                    if (attrs.isRegularFile()
                            && attrs.size() <= MAX_FILE_SIZE
                            && (exts.isEmpty() || matchesExt(file, exts))) {
                        searchFileContent(file, p, ctx, limit, matchCount, results, matchedFiles);
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path file, IOException exc) {
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            log.error("搜索失败: {}", path, e);
            return "搜索失败: " + e.getMessage();
        }

        StringBuilder sb = new StringBuilder();
        sb.append("--- 搜索 \"").append(pattern)
          .append("\" 于 ").append(path).append(" ---\n");
        for (String r : results) {
            sb.append(r).append('\n');
        }
        sb.append("--- 共显示 ").append(matchCount[0]).append(" 处匹配");
        if (truncated[0]) {
            sb.append(" (已达显示上限 ").append(limit).append(" 条，可能还有更多，请缩小范围重试)");
        }
        sb.append("，涉及 ").append(matchedFiles.size()).append(" 个文件，耗时 ")
          .append(String.format(Locale.ROOT, "%.2fs", (System.currentTimeMillis() - t0) / 1000.0))
          .append(" ---");
        return sb.toString();
    }

    /**
     * 在指定目录下递归查找文件名匹配的文件（glob 通配符）。
     * 支持多级目录通配（如 java、xml 等），或跨目录匹配 Test 类文件。
     *
     * @return 匹配的文件相对路径列表，末尾带统计
     */
    @Tool("在指定目录下递归查找文件名匹配的文件(支持 glob 通配符, 如 **/*.java 或 *.xml)")
    public String findFiles(@P("搜索根目录(相对工作目录)") String path,
                            @P("文件名通配符(glob), 例如 **/*.java") String glob,
                            @P("最大返回条数(默认100, 上限500)") Integer maxResults) {
        long t0 = System.currentTimeMillis();
        log.info("SearchFile.findFiles 调用: path={}, glob={}, maxResults={}", path, glob, maxResults);

        if (glob == null || glob.isBlank()) {
            return "通配符为空";
        }
        Path root;
        try {
            root = guard.resolve(path);
        } catch (SecurityException e) {
            return e.getMessage();
        }
        if (!Files.exists(root)) {
            return "目录不存在: " + path;
        }
        if (!Files.isDirectory(root)) {
            return "不是目录: " + path;
        }

        int limit = (maxResults == null || maxResults <= 0)
                ? DEFAULT_MAX_FILES : Math.min(maxResults, HARD_MAX_FILES);

        final Pattern fp;
        try {
            fp = Pattern.compile(globToRegex(glob.trim()), Pattern.CASE_INSENSITIVE);
        } catch (PatternSyntaxException e) {
            return "通配符无效: " + e.getMessage();
        }

        List<String> found = new ArrayList<>();
        boolean[] truncated = {false};

        try {
            Files.walkFileTree(root, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                    String name = dir.getFileName() == null ? "" : dir.getFileName().toString();
                    if (!dir.equals(root) && IGNORED_DIRS.contains(name)) {
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    if (found.size() >= limit) {
                        truncated[0] = true;
                        return FileVisitResult.TERMINATE;
                    }
                    if (attrs.isRegularFile()) {
                        String rel = toRel(file);
                        if (fp.matcher(rel).matches()) {
                            found.add(rel);
                        }
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path file, IOException exc) {
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            log.error("查找失败: {}", path, e);
            return "查找失败: " + e.getMessage();
        }

        if (found.isEmpty()) {
            return "未找到匹配文件: " + glob + " (目录 " + path + ")";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("--- 匹配 \"").append(glob).append("\" 于 ").append(path)
          .append(" (共 ").append(found.size()).append(" 个文件");
        if (truncated[0]) {
            sb.append(", 已达显示上限 ").append(limit);
        }
        sb.append(") ---\n");
        for (String f : found) {
            sb.append(f).append('\n');
        }
        sb.append("--- 耗时 ").append(String.format(Locale.ROOT, "%.2fs", (System.currentTimeMillis() - t0) / 1000.0)).append(" ---");
        return sb.toString();
    }

    // ── 内部辅助 ───────────────────────────────────────────────────

    /** 逐文件读行匹配，收集 文件:行号:代码（可带上下文）。 */
    private void searchFileContent(Path file, Pattern p, int ctx, int limit,
                                   int[] matchCount, List<String> results, List<String> matchedFiles) {
        List<String> lines;
        try {
            lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            return; // 编码错误/二进制等跳过
        }

        String rel = toRel(file);
        boolean fileAdded = false;
        for (int i = 0; i < lines.size(); i++) {
            if (matchCount[0] >= limit) {
                return;
            }
            String line = lines.get(i);
            if (line == null || !p.matcher(line).find()) {
                continue;
            }
            matchCount[0]++;
            if (!fileAdded) {
                matchedFiles.add(rel);
                fileAdded = true;
            }
            if (ctx > 0) {
                int start = Math.max(0, i - ctx);
                int end = Math.min(lines.size() - 1, i + ctx);
                for (int j = start; j <= end; j++) {
                    boolean isMatch = (j == i);
                    results.add(rel + ":" + (j + 1) + (isMatch ? " >> " : "    ") + truncate(lines.get(j)));
                }
                results.add("---");
            } else {
                results.add(rel + ":" + (i + 1) + ": " + truncate(line));
            }
        }
    }

    /** 解析扩展名过滤，如 "java,xml" -> ["java","xml"] */
    private static List<String> parseExts(String fileExt) {
        if (fileExt == null || fileExt.isBlank()) {
            return List.of();
        }
        List<String> exts = new ArrayList<>();
        for (String s : fileExt.split(",")) {
            String t = s.trim().toLowerCase(Locale.ROOT);
            if (t.isEmpty()) {
                continue;
            }
            if (t.startsWith(".")) {
                t = t.substring(1);
            }
            exts.add(t);
        }
        return exts;
    }

    private static boolean matchesExt(Path file, List<String> exts) {
        String name = file.getFileName().toString();
        int dot = name.lastIndexOf('.');
        if (dot < 0) {
            return false;
        }
        String ext = name.substring(dot + 1).toLowerCase(Locale.ROOT);
        return exts.contains(ext);
    }

    /** 文件相对工作目录的路径，统一用 / 分隔，便于模型与工具调用一致 */
    private String toRel(Path file) {
        try {
            return guard.root().relativize(file).toString().replace('\\', '/');
        } catch (Exception e) {
            return file.toString().replace('\\', '/');
        }
    }

    /** 超长行截断 */
    private static String truncate(String line) {
        if (line == null || line.isEmpty()) {
            return "";
        }
        if (line.length() <= MAX_LINE_CHARS) {
            return line;
        }
        return line.substring(0, MAX_LINE_CHARS) + " …(截断, 全长 " + line.length() + " 字符)";
    }

    /** 简单 glob -> 正则转换，支持 **、*、?，/ 作为目录分隔符 */
    private static String globToRegex(String glob) {
        StringBuilder sb = new StringBuilder("^");
        for (int i = 0; i < glob.length(); i++) {
            char c = glob.charAt(i);
            switch (c) {
                case '*':
                    if (i + 1 < glob.length() && glob.charAt(i + 1) == '*') {
                        i++; // 消费第二个 *
                        if (i + 1 < glob.length() && glob.charAt(i + 1) == '/') {
                            i++; // 消费 **/ 末尾的 /
                            sb.append("(?:.*/)?");
                        } else {
                            sb.append(".*");
                        }
                    } else {
                        sb.append("[^/]*");
                    }
                    break;
                case '?':
                    sb.append("[^/]");
                    break;
                case '.':
                case '(': case ')': case '[': case ']': case '{': case '}':
                case '+': case '^': case '$': case '|': case '\\':
                    sb.append('\\').append(c);
                    break;
                default:
                    sb.append(c);
            }
        }
        sb.append("$");
        return sb.toString();
    }
}
