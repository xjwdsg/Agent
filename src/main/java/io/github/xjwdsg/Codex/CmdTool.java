package io.github.xjwdsg.Codex;

import io.github.xjwdsg.config.DockerContainerPool;
import dev.langchain4j.agent.tool.P;
import dev.langchain4j.agent.tool.Tool;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

/**
 * 沙箱命令执行工具（DSL 化）。
 * <p>
 * 不再向模型暴露"任意 shell 命令"入口，改为固定动作 + 结构化参数：
 * <ul>
 *   <li>{@link #runScript}：运行工作区内的脚本文件（按扩展名自动选解释器）</li>
 *   <li>{@link #gitOperation}：git 动作枚举（status/log/diff/add/commit/push/branch），push 目标域名需白名单</li>
 *   <li>{@link #installDependency}：npm / pip 安装依赖</li>
 * </ul>
 * 所有命令由本类拼装并过滤 shell 元字符，模型无法插入 shell 语法；
 * 拼装后的命令仍会经过 CommandWhitelistValidator 白名单（纵深防御）。
 */
@Slf4j
@Component
public class CmdTool {

    private final DockerContainerPool pool;
    private final WorkspaceGuard workspaceGuard;

    /**
     * 允许 git push 的远程仓库域名白名单（逗号分隔）。
     * 配置项：test-sandbox.git.allowed-remotes，默认常见代码托管平台。
     */
    @Value("${test-sandbox.git.allowed-remotes:github.com,gitee.com,gitlab.com}")
    private String allowedGitRemotes;

    public CmdTool(DockerContainerPool pool, WorkspaceGuard workspaceGuard) {
        this.pool = pool;
        this.workspaceGuard = workspaceGuard;
    }

    /**
     * 运行工作区内的脚本文件。解释器按扩展名自动选择：
     * .py→python3、.js→node、.sh→bash、.go→go run、.java→java、.rb→ruby。
     */
    @Tool("运行工作区内的脚本文件（按扩展名自动选择解释器：.py→python3，.js→node，.sh→bash，.go→go run，.java→java，.rb→ruby），返回脚本输出")
    public String runScript(@P("脚本相对路径，如 scripts/test.py") String scriptPath,
                            @P("传给脚本的参数（可选，多个用空格分隔，仅允许字母数字._-/=:）") String args) {
        if (scriptPath == null || scriptPath.isBlank()) {
            return "错误: 缺少脚本路径";
        }
        try {
            Path resolved = workspaceGuard.resolve(scriptPath);
            if (!Files.isRegularFile(resolved)) {
                return "错误: 文件不存在或不是普通文件: " + scriptPath;
            }
            String interpreter = interpreterFor(extensionOf(resolved.getFileName().toString()));
            if (interpreter == null) {
                return "错误: 不支持的文件类型，仅支持 py/js/sh/go/java/rb";
            }
            String safeArgs = sanitizeArgs(args == null ? "" : args);
            // 容器内路径：/workspace/<相对路径>
            String containerPath = "/workspace/"
                    + workspaceGuard.root().relativize(resolved).toString().replace('\\', '/');
            String cmd = interpreter + " " + containerPath + (safeArgs.isEmpty() ? "" : " " + safeArgs);
            log.info("runScript 执行: {}", cmd);
            return pool.executeCommand("", cmd);
        } catch (SecurityException e) {
            log.warn("runScript 被拦截: {}", e.getMessage());
            return "错误: " + e.getMessage();
        }
    }

    /**
     * Git 操作。动作枚举由后端拼装命令，commit 信息转义防注入；
     * push 前校验 origin 域名在白名单内（防数据被推到未知仓库）。
     */
    @Tool("执行 Git 操作，动作限：status/log/diff/add/commit/push/branch")
    public String gitOperation(@P("动作: status|log|diff|add|commit|push|branch") String action,
                               @P("提交信息（仅 commit 需要）") String message,
                               @P("add 的文件路径（仅 add 需要，多个空格分隔）或 push 的分支名（仅 push 需要，可选）") String param) {
        if (action == null || action.isBlank()) {
            return "错误: 缺少动作";
        }
        switch (action.trim().toLowerCase()) {
            case "status":
                return pool.executeCommand("", "git status");
            case "log":
                return pool.executeCommand("", "git log --oneline -20");
            case "diff":
                return pool.executeCommand("", "git diff");
            case "branch":
                return pool.executeCommand("", "git branch");
            case "add": {
                String paths = sanitizeArgs(param == null ? "" : param);
                if (paths.isBlank()) {
                    return "错误: add 需要文件路径";
                }
                return pool.executeCommand("", "git add " + paths);
            }
            case "commit": {
                String msg = sanitizeGitMessage(message);
                if (msg.isBlank()) {
                    return "错误: commit 需要提交信息";
                }
                return pool.executeCommand("", "git add -A && git commit -m '" + msg + "'");
            }
            case "push":
                return gitPush(param);
            default:
                return "错误: 不支持的动作 " + action + "（仅支持 status/log/diff/add/commit/push/branch）";
        }
    }

    /**
     * 安装依赖（npm / pip）。包名过滤 shell 元字符。
     */
    @Tool("安装依赖（npm 或 pip），包名多个用空格分隔")
    public String installDependency(@P("包管理器: npm|pip") String manager,
                                    @P("包名列表，如 lodash pytest") String packages) {
        String m = manager == null ? "" : manager.trim().toLowerCase();
        if (!"npm".equals(m) && !"pip".equals(m)) {
            return "错误: 仅支持 npm 或 pip";
        }
        String safePkgs = sanitizeArgs(packages == null ? "" : packages);
        if (safePkgs.isBlank()) {
            return "错误: 缺少包名";
        }
        String cmd = "npm".equals(m) ? "npm install " + safePkgs : "pip install " + safePkgs;
        log.info("installDependency 执行: {}", cmd);
        return pool.executeCommand("", cmd);
    }

    // ── 私有工具方法 ───────────────────────────────────────────────

    private String gitPush(String branch) {
        // 1) 获取 origin 地址，校验域名白名单
        String url = pool.executeCommand("", "git remote get-url origin");
        if (url == null || url.isBlank() || url.contains("错误") || url.contains("fatal")) {
            return "错误: 无法获取 origin 远程地址（请先 git remote add origin <url>）: " + url;
        }
        String domain = extractDomain(url.trim());
        if (domain == null || !isAllowedGitRemote(domain)) {
            return "错误: 远程仓库域名 " + domain + " 不在允许推送的白名单内（test-sandbox.git.allowed-remotes）";
        }
        String safeBranch = sanitizeArgs(branch == null ? "" : branch.trim());
        String cmd = safeBranch.isEmpty() ? "git push origin" : "git push origin " + safeBranch;
        log.info("gitPush 执行: {} (domain={})", cmd, domain);
        return pool.executeCommand("", cmd);
    }

    /** 从 remote URL 提取域名，支持 git@host:path 与 https://host/path 两种格式 */
    private String extractDomain(String remoteUrl) {
        String u = remoteUrl.trim();
        if (u.contains("@")) {
            int at = u.indexOf('@');
            int colon = u.indexOf(':', at);
            if (colon > at) {
                return u.substring(at + 1, colon);
            }
        } else if (u.startsWith("http://") || u.startsWith("https://")) {
            String rest = u.substring(u.indexOf("//") + 2);
            int slash = rest.indexOf('/');
            return slash > 0 ? rest.substring(0, slash) : rest;
        }
        return null;
    }

    private boolean isAllowedGitRemote(String domain) {
        if (allowedGitRemotes == null || allowedGitRemotes.isBlank()) {
            return false;
        }
        return Arrays.stream(allowedGitRemotes.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .anyMatch(s -> s.equalsIgnoreCase(domain) || domain.endsWith("." + s));
    }

    private String interpreterFor(String ext) {
        switch (ext) {
            case "py": return "python3";
            case "js": return "node";
            case "sh": return "bash";
            case "go": return "go run";
            case "java": return "java";
            case "rb": return "ruby";
            default: return null;
        }
    }

    private String extensionOf(String fileName) {
        int dot = fileName.lastIndexOf('.');
        return dot < 0 ? "" : fileName.substring(dot + 1).toLowerCase();
    }

    /** 过滤 shell 元字符，只保留安全参数字符（字母数字 . _ - / = :） */
    private String sanitizeArgs(String input) {
        return input.replaceAll("[^A-Za-z0-9._\\-/=: ]", "").trim();
    }

    /** 过滤 git 提交信息：去引号、shell 元字符、换行 */
    private String sanitizeGitMessage(String input) {
        if (input == null) return "";
        return input.replaceAll("['\"`$;|&\\\\<>]", "").replaceAll("[\\r\\n]+", " ").trim();
    }
}
