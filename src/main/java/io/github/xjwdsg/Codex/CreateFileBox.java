package io.github.xjwdsg.Codex;

import dev.langchain4j.agent.tool.P;
import dev.langchain4j.agent.tool.Tool;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 创建文件夹工具类（仅允许在工作目录内操作）
 */
@Slf4j
public class CreateFileBox {

    private final WorkspaceGuard guard;

    public CreateFileBox(WorkspaceGuard guard) {
        this.guard = guard;
    }

    @Tool("创建一个文件夹（支持多层目录），如果已存在则忽略")
    public String createDir(@P("需要创建的文件夹路径") String path) {
        log.info("CreateFileBox.createDir 调用: path={}", path);
        if (path == null || path.isBlank()) {
            return "路径为空";
        }
        try {
            Path dir = guard.resolve(path);
            Files.createDirectories(dir);
            return "文件夹创建成功: " + path;
        } catch (SecurityException e) {
            return e.getMessage();
        } catch (IOException e) {
            log.error("创建文件夹失败: {}", path, e);
            return "创建文件夹失败: " + e.getMessage();
        }
    }
}
