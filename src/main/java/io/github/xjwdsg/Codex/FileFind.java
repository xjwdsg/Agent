package io.github.xjwdsg.Codex;

import dev.langchain4j.agent.tool.P;
import dev.langchain4j.agent.tool.Tool;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 文件查找工具类
 */
@Slf4j
public class FileFind {

    private final WorkspaceGuard guard;

    public FileFind(WorkspaceGuard guard) {
        this.guard = guard;
    }

    @Tool("列出目录内容，可选通配符过滤")
    public String list_dir(@P("需要列出的目录路径") String path,
                           @P("通配符过滤(可选，例如 *.java)") String pattern) {
        log.info("list_dir 调用: path={}, pattern={}", path, pattern);
        if (path == null || path.isBlank()) {
            return "目录路径为空";
        }
        String effectivePattern = (pattern == null || pattern.isBlank()) ? "*" : pattern.trim();
        Path dir;
        try {
            dir = guard.resolve(path);
        } catch (SecurityException e) {
            return e.getMessage();
        }
        if (!Files.exists(dir)) {
            return "目录不存在: " + path;
        }
        if (!Files.isDirectory(dir)) {
            return "不是目录: " + path;
        }

        List<String> entries = new ArrayList<>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir, effectivePattern)) {
            for (Path entry : stream) {
                String name = entry.getFileName().toString();
                if (Files.isDirectory(entry)) {
                    name = name + "/";
                }
                entries.add(name);
            }
        } catch (IOException e) {
            log.error("列出目录失败: {}", path, e);
            return "列出目录失败: " + e.getMessage();
        }

        Collections.sort(entries);
        if (entries.isEmpty()) {
            return "(目录为空或无匹配项)";
        }
        return String.join("\n", entries);
    }
}
