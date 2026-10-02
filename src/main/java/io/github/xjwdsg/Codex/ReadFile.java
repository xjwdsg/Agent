package io.github.xjwdsg.Codex;

import dev.langchain4j.agent.tool.P;
import dev.langchain4j.agent.tool.Tool;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 读取文件工具类（仅允许在工作目录内操作）
 */
@Slf4j
public class ReadFile {

    private final WorkspaceGuard guard;

    public ReadFile(WorkspaceGuard guard) {
        this.guard = guard;
    }

    @Tool("读取指定的文件内容")
    public String readFile(@P("需要读取的文件指定路径名") String path) {
        log.info("ReadFile 调用: path={}", path);
        Path filePath;
        try {
            filePath = guard.resolve(path);
        } catch (SecurityException e) {
            return e.getMessage();
        }
        if (!Files.exists(filePath)) {
            return "文件不存在: " + path;
        }
        if (Files.isDirectory(filePath)) {
            return "目标不是文件: " + path;
        }
        try {
            return Files.readString(filePath, StandardCharsets.UTF_8);
        } catch (IOException e) {
            log.error("读取文件异常: {}", path, e);
            return "读取文件异常: " + e.getMessage();
        }
    }
}
