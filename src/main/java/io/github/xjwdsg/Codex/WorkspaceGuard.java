package io.github.xjwdsg.Codex;

import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * 工作目录守卫：所有文件工具的路径都必须经过本类校验，
 * 保证只允许在配置的工作目录（workspace.path）内进行读写操作。
 *
 * 防护点：
 * 1. 相对路径统一解析到工作目录下
 * 2. 绝对路径必须位于工作目录内
 * 3. normalize 消除 ../ 目录穿越
 * 4. 对已存在的祖先目录做 toRealPath 校验，防止符号链接逃逸
 */
@Slf4j
public class WorkspaceGuard {

    private final Path root;

    public WorkspaceGuard(String workspacePath) {
        if (workspacePath == null || workspacePath.isBlank()) {
            throw new IllegalStateException("workspace.path 未配置，文件工具拒绝启动");
        }
        try {
            Path p = Paths.get(workspacePath.trim()).toAbsolutePath().normalize();
            Files.createDirectories(p);
            this.root = p.toRealPath();
            log.info("WorkspaceGuard 初始化成功, 工作目录: {}", this.root);
        } catch (IOException e) {
            throw new IllegalStateException("初始化工作目录失败: " + workspacePath, e);
        }
    }

    /**
     * 校验并解析路径，路径不在工作目录内时抛出 SecurityException。
     */
    public Path resolve(String userPath) {
        if (userPath == null || userPath.isBlank()) {
            throw new SecurityException("路径为空");
        }
        Path candidate = Paths.get(userPath.trim());
        Path resolved = candidate.isAbsolute()
                ? candidate.normalize()
                : root.resolve(candidate).normalize();

        if (!resolved.startsWith(root)) {
            log.warn("拦截越界文件访问: {}", userPath);
            throw new SecurityException("禁止访问工作目录之外的路径: " + userPath);
        }

        // 防符号链接逃逸：找到最近的已存在祖先，校验其真实路径仍在工作目录内
        try {
            Path existing = resolved;
            while (existing != null && !Files.exists(existing, LinkOption.NOFOLLOW_LINKS)) {
                existing = existing.getParent();
            }
            if (existing != null) {
                Path real = existing.toRealPath();
                if (!real.startsWith(root)) {
                    log.warn("拦截符号链接逃逸: {} -> {}", userPath, real);
                    throw new SecurityException("禁止访问工作目录之外的路径(符号链接): " + userPath);
                }
            }
        } catch (IOException e) {
            throw new SecurityException("路径校验失败: " + userPath);
        }
        return resolved;
    }

    public Path root() {
        return root;
    }
}
