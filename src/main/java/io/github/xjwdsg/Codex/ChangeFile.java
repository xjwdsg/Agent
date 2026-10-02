package io.github.xjwdsg.Codex;

import dev.langchain4j.agent.tool.P;
import dev.langchain4j.agent.tool.Tool;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * 文件编辑工具类（仅允许在工作目录内操作）。
 * <p>
 * 提供两种不易算错的编辑方式（替代原先的字符偏移）：
 * 1. 文本精确匹配替换 {@link #replaceText}：oldText → newText，可指定第几次出现；
 * 2. 按行号操作 {@link #replaceLines} / {@link #insertLines} / {@link #deleteLines}。
 * 写回磁盘时保留原文件的行结束符风格（CRLF/LF）。
 * </p>
 */
@Slf4j
public class ChangeFile {

    private final WorkspaceGuard guard;

    public ChangeFile(WorkspaceGuard guard) {
        this.guard = guard;
    }

    // ── 文本精确匹配替换 ──────────────────────────────────────────

    @Tool("按文本精确匹配替换文件内容并写回磁盘，返回 文件更新成功: 路径 (第x/y处, 位于第n行)")
    public String replaceText(@P("文件路径") String path,
                              @P("要查找的旧文本(必须与文件内容完全一致, 可含换行)") String oldText,
                              @P("替换成的新文本(可含换行)") String newText,
                              @P("替换第几次出现(从1开始, 默认1)") Integer occurrence) {
        log.info("ChangeFile.replaceText 调用: path={}, oldLen={}, newLen={}, occurrence={}",
                path, oldText == null ? 0 : oldText.length(), newText == null ? 0 : newText.length(), occurrence);
        if (oldText == null || oldText.isEmpty()) {
            return "旧文本不能为空";
        }
        Path filePath = resolvePath(path);
        if (filePath == null) {
            return "路径无效或禁止访问: " + path;
        }
        String original = readFile(filePath, path);
        if (original == null) {
            return "读取文件失败: " + path;
        }

        int count = countOccurrences(original, oldText);
        if (count == 0) {
            return "未找到匹配文本: \"" + abbreviate(oldText) + "\"。请先用 readFile 查看实际内容，确保文本与文件完全一致";
        }
        int target = (occurrence == null || occurrence < 1) ? 1 : occurrence;
        if (target > count) {
            return "该文本共出现 " + count + " 次，指定的第 " + target + " 次不存在";
        }

        int idx = indexOfNth(original, oldText, target);
        String updated = original.substring(0, idx)
                + (newText == null ? "" : newText)
                + original.substring(idx + oldText.length());

        try {
            Files.writeString(filePath, updated, StandardCharsets.UTF_8);
        } catch (IOException e) {
            log.error("写入文件失败: {}", path, e);
            return "写入文件失败: " + e.getMessage();
        }
        int lineNo = lineNumberOf(original, idx);
        return "文件更新成功: " + path + " (第" + target + "/" + count + "处, 位于第" + lineNo + "行)";
    }

    // ── 按行号操作 ────────────────────────────────────────────────

    @Tool("替换文件指定行范围并写回磁盘，行号从1开始，含结束行")
    public String replaceLines(@P("文件路径") String path,
                               @P("起始行号(从1开始)") int startLine,
                               @P("结束行号(含, 从1开始)") int endLine,
                               @P("替换内容(可多行)") String content) {
        log.info("ChangeFile.replaceLines 调用: path={}, start={}, end={}, contentLen={}",
                path, startLine, endLine, content == null ? 0 : content.length());
        return applyLineEdit(path, startLine, endLine, content, false, false);
    }

    @Tool("在文件指定行号之前插入内容并写回磁盘，行号从1开始")
    public String insertLines(@P("文件路径") String path,
                              @P("插入位置行号(从1开始, 在该行之前插入)") int line,
                              @P("插入内容(可多行)") String content) {
        log.info("ChangeFile.insertLines 调用: path={}, line={}, contentLen={}",
                path, line, content == null ? 0 : content.length());
        return applyLineEdit(path, line, line, content, true, false);
    }

    @Tool("删除文件指定行范围并写回磁盘，行号从1开始，含结束行")
    public String deleteLines(@P("文件路径") String path,
                              @P("起始行号(从1开始)") int startLine,
                              @P("结束行号(含, 从1开始)") int endLine) {
        log.info("ChangeFile.deleteLines 调用: path={}, start={}, end={}", path, startLine, endLine);
        return applyLineEdit(path, startLine, endLine, "", false, true);
    }

    // ── 内部实现 ──────────────────────────────────────────────────

    private String applyLineEdit(String path, int startLine, int endLine, String content,
                                 boolean isInsert, boolean isDelete) {
        Path filePath = resolvePath(path);
        if (filePath == null){
            return "路径无效或禁止访问: " + path;
        }
        String original = readFile(filePath, path);
        if (original == null) {
            return "读取文件失败: " + path;
        }
        FileLines fl = splitLines(original);
        int total = fl.lines.size();
        int maxLine = isInsert ? total + 1 : total; // 插入允许定位到末尾之后一行
        if (startLine < 1) {
            return "行号必须从1开始, 当前=" + startLine;
        }
        if (isInsert) {
            if (startLine > maxLine) {
                return "插入行号越界: 文件共 " + total + " 行, 插入位置最多为 " + maxLine;
            }
        } else {
            if (endLine < startLine) {
                return "结束行号(" + endLine + ")不能小于起始行号(" + startLine + ")";
            }
            if (endLine > maxLine) {
                return "行号越界: 文件共 " + total + " 行, 范围 " + startLine + "~" + endLine + " 无效";
            }
        }

        List<String> newLines = new ArrayList<>();
        if (isInsert) {
            newLines.addAll(fl.lines.subList(0, startLine - 1));
            newLines.addAll(splitContent(content));
            newLines.addAll(fl.lines.subList(startLine - 1, total));
        } else {
            newLines.addAll(fl.lines.subList(0, startLine - 1));
            if (!isDelete) {
                newLines.addAll(splitContent(content));
            }
            newLines.addAll(fl.lines.subList(endLine, total));
        }

        String updated = joinLines(fl, newLines);
        try {
            Files.writeString(filePath, updated, StandardCharsets.UTF_8);
        } catch (IOException e) {
            log.error("写入文件失败: {}", path, e);
            return "写入文件失败: " + e.getMessage();
        }
        return "文件更新成功: " + path + " (原" + total + "行, 现" + newLines.size() + "行)";
    }

    // ── 辅助方法 ──────────────────────────────────────────────────

    private Path resolvePath(String path) {
        if (path == null || path.isBlank()) {
            return null;
        }
        try {
            Path p = guard.resolve(path);
            if (!Files.exists(p)) {
                return null;
            }
            if (Files.isDirectory(p)) {
                return null;
            }
            return p;
        } catch (SecurityException e) {
            log.warn("拦截越界访问: {}", path);
            return null;
        }
    }

    private String readFile(Path filePath, String path) {
        try {
            return Files.readString(filePath, StandardCharsets.UTF_8);
        } catch (IOException e) {
            log.error("读取文件异常: {}", path, e);
            return null;
        }
    }

    /** 文件行拆分结果：保留换行风格与末尾换行信息 */
    private static class FileLines {
        List<String> lines = new ArrayList<>();
        String eol = "\n";
        boolean endsWithNewline;
    }

    private FileLines splitLines(String original) {
        FileLines fl = new FileLines();
        fl.eol = original.contains("\r\n") ? "\r\n" : "\n";
        fl.endsWithNewline = original.endsWith("\n");
        String body = original;
        if (fl.endsWithNewline) {
            body = body.substring(0, body.length() - 1);
            if (body.endsWith("\r")) {
                body = body.substring(0, body.length() - 1);
            }
        }
        if (body.isEmpty()) {
            return fl;
        }
        for (String s : body.split("\n", -1)) {
            fl.lines.add(s.endsWith("\r") ? s.substring(0, s.length() - 1) : s);
        }
        return fl;
    }

    private String joinLines(FileLines fl, List<String> lines) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < lines.size(); i++) {
            if (i > 0) {
                sb.append(fl.eol);
            }
            sb.append(lines.get(i));
        }
        if (fl.endsWithNewline && !lines.isEmpty()) {
            sb.append(fl.eol);
        }
        return sb.toString();
    }

    private List<String> splitContent(String content) {
        if (content == null || content.isEmpty()) {
            return new ArrayList<>();
        }
        return splitLines(content).lines;
    }

    /** 统计子串出现次数（非重叠） */
    private int countOccurrences(String text, String sub) {
        int count = 0, idx = 0;
        while ((idx = text.indexOf(sub, idx)) >= 0) {
            count++;
            idx += sub.length();
        }
        return count;
    }

    /** 查找第 n 次出现的起始位置，找不到返回 -1 */
    private int indexOfNth(String text, String sub, int n) {
        int idx = -1;
        for (int i = 0; i < n; i++) {
            idx = text.indexOf(sub, idx + 1);
            if (idx < 0) {
                break;
            }
        }
        return idx;
    }

    /** 计算字符偏移所在的 1 起始行号 */
    private int lineNumberOf(String text, int charIndex) {
        int line = 1;
        for (int i = 0; i < charIndex && i < text.length(); i++) {
            if (text.charAt(i) == '\n') {
                line++;
            }
        }
        return line;
    }

    private String abbreviate(String s) {
        String one = s.replace("\n", "\\n").replace("\r", "\\r");
        return one.length() <= 60 ? one : one.substring(0, 60) + "...";
    }
}
