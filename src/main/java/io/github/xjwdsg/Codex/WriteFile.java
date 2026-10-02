package io.github.xjwdsg.Codex;

import dev.langchain4j.agent.tool.P;
import dev.langchain4j.agent.tool.Tool;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Profile;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 写入文件工具类（仅允许在工作目录内操作）
 */
@Slf4j
public class WriteFile {

    private final WorkspaceGuard guard;

    public WriteFile(WorkspaceGuard guard) {
        this.guard = guard;
    }

    @Tool("把内容写入到指定的文件")
    public String writeFile(@P("需要写入的文件路径") String path, @P("需要写入文件的内容") String content) {
        log.info("WriteFile 调用: path={}, contentLength={}", path, content == null ? 0 : content.length());
        Path filePath;
        try {
            filePath = guard.resolve(path);
        } catch (SecurityException e) {
            return e.getMessage();
        }
        try {
            // 自动创建父目录，避免父目录不存在导致写入失败
            Path parent = filePath.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.writeString(filePath, content == null ? "" : content, StandardCharsets.UTF_8);
            return "文件写入成功: " + path;
        } catch (IOException e) {
            return "文件写入失败:" + e.getMessage();
        }
    }
}
