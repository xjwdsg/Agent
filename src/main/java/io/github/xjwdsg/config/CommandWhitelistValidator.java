package io.github.xjwdsg.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Docker 沙箱命令白名单验证器。
 * <p>
 * 设计定位：作为命令执行的<strong>纵深防御</strong>。命令通常由后端 DSL 拼装（见
 * {@code io.github.xjwdsg.Codex.CmdTool}），本校验器兜底拦截：
 * <ol>
 *   <li>禁止命令替换（$(...) / 反引号）——shell 的"任意代码"通道；</li>
 *   <li>按 <code>; | &</code> 与换行拆分所有子命令，<strong>逐个</strong>校验（不再只看第一个命令）；</li>
 *   <li>每个子命令的主命令必须命中白名单，且不得包含危险模式；</li>
 *   <li>解释器类命令（python/bash/node 等）禁止 <code>-c/-e</code> 直接执行代码参数；</li>
 *   <li>rm/mv/cp 的目标不允许指向工作区之外的路径。</li>
 * </ol>
 * </p>
 */
@Slf4j
@Component
public class CommandWhitelistValidator {

    private static final Set<String> ALLOWED_COMMANDS = new HashSet<>(Arrays.asList(
            // 统一测试入口（全能测试池唯一允许执行的最外层命令）
            "test-runner.sh",

            // Java 构建与运行
            "javac",
            "java",
            "mvn",
            "mvnw",
            "gradle",
            "gradlew",

            // 版本控制 / Git
            "git",

            // Python
            "python",
            "python3",
            "pip",
            "pip3",
            "pytest",

            // Node
            "node",
            "npm",
            "npx",

            // Go
            "go",

            // C/C++
            "gcc",
            "g++",
            "make",
            "cmake",
            "ctest",

            // 脚本解释器（仅允许运行脚本文件，禁止 -c/-e 直接执行代码）
            "bash",
            "sh",
            "ruby",

            // 基本文件操作
            "cat",
            "ls",
            "pwd",
            "echo",
            "head",
            "tail",
            "wc",
            "grep",
            "find",
            "mkdir",
            "touch",
            "cp",
            "mv",
            "rm",
            "unzip",
            "tar",

            // 文本处理
            "sed",
            "awk",
            "sort",
            "uniq",
            "cut",
            "tr",

            // 系统信息（只读）
            "date",
            "whoami",
            "id",
            "uname"
    ));

    private static final Set<String> DANGEROUS_PATTERNS = new HashSet<>(Arrays.asList(
            // 网络相关
            "curl", "wget", "nc", "netcat", "ssh", "scp", "ftp", "telnet",
            "ping", "traceroute", "nmap",

            // 权限提升
            "sudo", "su", "chmod\\s+[7][0-7]{2}", "chown",

            // 进程控制
            "kill", "pkill", "killall",

            // 系统修改
            "mount", "umount", "dd", "mkfs", "fdisk",

            // 系统级包管理（禁止装系统包；npm/pip 已移到白名单，用于测试依赖）
            "apt", "apt-get", "apk", "yum",

            // 敏感工具
            "gdb", "strace", "ltrace", "lsof",

            // Shell 逃逸（带路径的显式调用）
            "/bin/sh", "/bin/bash", "/bin/zsh",
            "eval", "exec", "source",

            // 环境变量操作
            "export\\s+PATH", "unset\\s+PATH"
    ));

    /** 解释器类命令：允许运行脚本文件，但禁止 -c/-e 直接执行代码参数 */
    private static final Set<String> INTERPRETER_COMMANDS = new HashSet<>(Arrays.asList(
            "bash", "sh", "zsh", "python", "python3", "perl", "ruby", "node", "php"
    ));

    /** 危险文件操作：目标路径不得指向工作区之外 */
    private static final Set<String> FILE_OP_COMMANDS = new HashSet<>(Arrays.asList("rm", "mv", "cp"));

    private static final Pattern DANGEROUS_PATTERN_REGEX = Pattern.compile(
            "\\b(" + String.join("|", DANGEROUS_PATTERNS) + ")\\b"
    );

    private static final Pattern EXEC_FLAG_REGEX = Pattern.compile("\\s(-c|-e|--eval|--command)(\\s|=|$)");

    /**
     * 验证命令是否安全。
     */
    public boolean isCommandSafe(String command) {
        if (command == null || command.isBlank()) {
            return false;
        }

        // 1) 禁止命令替换：$(...) 与反引号是 shell 的"任意代码"通道
        if (command.contains("$(") || command.contains("`")) {
            log.warn("命令包含命令替换: {}", command);
            return false;
        }

        // 2) 按分隔符拆成所有子命令，逐个校验（不再只看第一个命令）
        for (String sub : command.split("[;|&\\n]")) {
            if (!validateSingleCommand(sub.trim())) {
                return false;
            }
        }
        return true;
    }

    private boolean validateSingleCommand(String cmd) {
        if (cmd.isEmpty()) {
            return true;
        }
        // 危险模式（作用于整个子命令）
        if (DANGEROUS_PATTERN_REGEX.matcher(cmd).find()) {
            log.warn("命令包含危险模式: {}", cmd);
            return false;
        }
        String[] tokens = cmd.split("\\s+");
        String main = tokens[0];
        // 主命令白名单
        if (!ALLOWED_COMMANDS.contains(main)) {
            log.warn("命令不在白名单中: {}", cmd);
            return false;
        }
        // 解释器禁止 -c/-e 直接执行代码（python3 -c '...' / bash -c '...' / node -e '...'）
        if (INTERPRETER_COMMANDS.contains(main) && EXEC_FLAG_REGEX.matcher(cmd).find()) {
            log.warn("禁止解释器直接执行代码: {}", cmd);
            return false;
        }
        // rm/mv/cp 目标路径约束：不允许指向工作区根/之外的绝对路径，不允许 .. 逃逸
        if (FILE_OP_COMMANDS.contains(main) && isDangerousFileOp(cmd)) {
            log.warn("禁止危险文件操作: {}", cmd);
            return false;
        }
        return true;
    }
    private boolean isDangerousFileOp(String cmd) {
        // 去掉首命令后逐个检查参数
        String[] tokens = cmd.split("\\s+");
        for (int i = 1; i < tokens.length; i++) {
            String arg = tokens[i];
            if (arg.equals("-rf") || arg.equals("-r") || arg.equals("-f")) {
                continue;
            }
            if (arg.startsWith("/") && !arg.startsWith("/workspace")) {
                return true; // 指向工作区之外的绝对路径（根目录/系统目录等）
            }
            if (arg.contains("..")) {
                return true; // 目录穿越
            }
            if (arg.equals("/") || arg.equals("*") || arg.equals("/*")) {
                return true; // 危险通配目标
            }
        }
        return false;
    }

    /**
     * 验证并记录违规命令。
     *
     * @throws SecurityException 如果命令不安全
     */
    public void validateOrThrow(String command) throws SecurityException {
        if (!isCommandSafe(command)) {
            throw new SecurityException("拒绝执行危险命令: " + command);
        }
    }

    /**
     * 获取所有允许的命令列表（用于调试和监控）。
     */
    public Set<String> getAllowedCommands() {
        return Set.copyOf(ALLOWED_COMMANDS);
    }

    /**
     * 获取所有危险模式列表（用于审计）。
     */
    public List<String> getDangerousPatterns() {
        return List.copyOf(DANGEROUS_PATTERNS);
    }
}
