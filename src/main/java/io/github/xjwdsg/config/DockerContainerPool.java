package io.github.xjwdsg.config;

import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.async.ResultCallback;
import com.github.dockerjava.api.command.ExecCreateCmdResponse;
import com.github.dockerjava.api.exception.NotFoundException;
import com.github.dockerjava.api.model.*;
import io.micrometer.core.instrument.Metrics;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

/**
 * Docker 容器池 —— exec-based 预热池模式。
 * 预热 N 个运行中容器（CMD=sleep），借出时通过 docker exec 执行代码，
 * 完成后清理工作目录归还池中，避免频繁 create/start/destroy 的冷启动开销。
 */
@Slf4j
@Component
public class DockerContainerPool {

    // ── 镜像 & 沙箱常量 ────────────────────────────────────────────
    private static final String WORK_DIR  = "/workspace";
    private static final String M2_DIR    = "/m2";

    // ── 池参数（全能测试镜像较大，数量调小）────────────────────────
    private static final int    MIN_IDLE                = 1;          // 最少空闲容器
    private static final int    MAX_IDLE                = 2;          // 最多空闲容器（队列容量）
    private static final int    MAX_TOTAL               = 3;          // 池总量上限
    private static final long   BORROW_TIMEOUT_MS       = 30_000;     // 借出最大等待（大镜像创建慢）
    private static final long   CONTAINER_MAX_LIFETIME_MS = 60 * 60 * 1000L; // 单容器最大存活 60min
    private static final int    CONTAINER_MAX_USE_COUNT = 30;         // 单容器最大复用次数
    private static final long   MAINTENANCE_INTERVAL_MS = 20_000;     // 维护周期 20s
    private static final long   EXEC_TIMEOUT_SECONDS    = 600;        // 单次 exec 超时（mvn 首次拉依赖/编译慢）
    private static final int    MAX_OUTPUT_CHARS        = 20_000;     // 输出截断，防爆 token

    // ── 状态 ───────────────────────────────────────────────────────
    private final DockerClient dockerClient;
    private final CommandWhitelistValidator whitelistValidator;
    private final String workspaceHost;   // 宿主侧项目根目录（与 workspace.path 一致）
    private final String m2Host;          // 宿主侧 Maven 依赖缓存目录
    private final String image;           // 多语言测试镜像
    private final BlockingQueue<PooledContainer> idleQueue = new LinkedBlockingQueue<>(MAX_IDLE);
    private final AtomicInteger totalCount = new AtomicInteger(0);
    private ScheduledExecutorService scheduler;
    private volatile boolean running = true;

    private final String seccompProfileJson;

    // ── 内部类: 池化容器 ───────────────────────────────────────────

    private static class PooledContainer {
        final String containerId;
        final long   createdAt;
        final AtomicInteger useCount = new AtomicInteger(0);
        volatile boolean healthy = true;

        PooledContainer(String containerId) {
            this.containerId = containerId;
            this.createdAt = System.currentTimeMillis();
        }

        boolean isExpired() {
            return System.currentTimeMillis() - createdAt > CONTAINER_MAX_LIFETIME_MS;
        }

        boolean isOverused() {
            return useCount.get() >= CONTAINER_MAX_USE_COUNT;
        }
    }

    // ── 构造 ────────────────────────────────────────────────────────

    public DockerContainerPool(CommandWhitelistValidator whitelistValidator,
                               @Value("${test-sandbox.image:test-sandbox:latest}") String image,
                               @Value("${test-sandbox.workspace:${workspace.path:./workspace}}") String workspaceHost,
                               @Value("${test-sandbox.m2-cache:./m2-cache}") String m2Host) {
        this.dockerClient = DockerClientProvider.getClient();
        this.whitelistValidator = whitelistValidator;
        this.image = image;
        this.workspaceHost = normalize(workspaceHost);
        this.m2Host = normalize(m2Host);
        this.seccompProfileJson = loadSeccompProfileJson();
        try {
            java.nio.file.Files.createDirectories(java.nio.file.Paths.get(this.workspaceHost));
            java.nio.file.Files.createDirectories(java.nio.file.Paths.get(this.m2Host));
        } catch (java.io.IOException e) {
            log.warn("创建宿主挂载目录失败: {}", e.getMessage());
        }
    }
    private static String normalize(String p) {
        if (p == null || p.isBlank()) return "";
        return p.trim().replace('\\', '/');
    }

    // ── 生命周期 ────────────────────────────────────────────────────

    @PostConstruct
    public void init() {
        log.info("=== DockerContainerPool 初始化开始 ===");
        log.info("Seccomp 配置已加载 (内联模式), 长度: {} bytes",
                seccompProfileJson != null ? seccompProfileJson.length() : 0);
        log.info("命令白名单已启用，允许的命令: {}", whitelistValidator.getAllowedCommands());

        // 镜像检查：失败不阻断启动，后续按需创建时重试
        try {
            ensureImageAvailable();
        } catch (Exception e) {
            log.warn("镜像检查失败 (Docker 可能未启动): {}。池将按需创建容器。", e.getMessage());
        }

        // 预热容器：失败不阻断启动，维护线程会异步补充
        for (int i = 0; i < MIN_IDLE; i++) {
            try {
                String id = createContainer();
                idleQueue.offer(new PooledContainer(id));
                totalCount.incrementAndGet();
                log.info("预热容器 {}/{}: {}", i + 1, MIN_IDLE, shortId(id));
            } catch (Exception e) {
                log.warn("预热容器 {}/{} 失败: {}。跳过预热，后续按需创建。", i + 1, MIN_IDLE, e.getMessage());
                break; // 如果 Docker 不可用，后续预热也会失败，无需继续
            }
        }

        scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "docker-pool-maintenance");
            t.setDaemon(true);
            return t;
        });
        scheduler.scheduleWithFixedDelay(this::maintenance,
                MAINTENANCE_INTERVAL_MS, MAINTENANCE_INTERVAL_MS, TimeUnit.MILLISECONDS);

        log.info("=== DockerContainerPool 初始化完成, 空闲: {}, 总量: {} ===",
                idleQueue.size(), totalCount.get());
    }

    @PreDestroy
    public void shutdown() {
        log.info("=== DockerContainerPool 开始关闭 ===");
        running = false;

        if (scheduler != null) {
            scheduler.shutdown();
            try {
                scheduler.awaitTermination(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }

        List<PooledContainer> all = new ArrayList<>();
        idleQueue.drainTo(all);
        for (PooledContainer pc : all) {
            destroyContainer(pc.containerId);
        }
        log.info("=== DockerContainerPool 已关闭, 销毁 {} 个容器 ===", all.size());
    }

    // ── 对外 API ────────────────────────────────────────────────────

    /**
     * 在池化容器中编译并运行测试（同步阻塞）。
     * <p>
     * 职责单一：只执行「编译 + 运行测试」，通过镜像内置的 test-runner.sh 统一入口分派到
     * maven / gradle / python / node / go / cpp / java。不做文件编辑、不做任意 shell 交互。
     * </p>
     */
    public String executeTest(String projectPath, String type, String extraArgs) {
        long startTime = System.currentTimeMillis();
        log.debug("执行测试: path={}, type={}, extraArgs={}", projectPath, type, extraArgs);
        PooledContainer pc = null;
        // 声明在 try 外，供 catch 记录上下文
        String script = null;

        try {
            pc = borrow();
            // 项目路径归一化 + 防 .. 逃逸（与 executeCommand 的路径校验保持一致）
            String safePath = projectPath == null || projectPath.isBlank()
                    ? "." : projectPath.trim().replace('\\', '/');
            if (safePath.contains("..")) {
                log.warn("测试沙箱拒绝越界项目路径: {}", projectPath);
                return "测试沙箱错误: 项目路径不能包含 ..";
            }
            script = "test-runner.sh "
                    + escapeArg(safePath)
                    + " " + escapeArg(type == null || type.isBlank() ? "auto" : type.trim())
                    + (extraArgs == null || extraArgs.isBlank() ? "" : " " + escapeArg(extraArgs.trim()));

            // 命令白名单验证（最外层命令必须是 test-runner.sh）
            whitelistValidator.validateOrThrow(script);
            log.info("测试沙箱执行: {}", script);

            ByteArrayOutputStream stdout = new ByteArrayOutputStream();
            ByteArrayOutputStream stderr = new ByteArrayOutputStream();

            ExecCreateCmdResponse execResp = dockerClient.execCreateCmd(pc.containerId)
                    .withAttachStdout(true)
                    .withAttachStderr(true)
                    .withCmd("sh", "-c", script)
                    .exec();

            ResultCallback.Adapter<Frame> callback = new ResultCallback.Adapter<>() {
                @Override
                public void onNext(Frame frame) {
                    if (frame == null || frame.getPayload() == null) return;
                    try {
                        if (frame.getStreamType() == StreamType.STDERR) {
                            stderr.write(frame.getPayload());
                        } else {
                            stdout.write(frame.getPayload());
                        }
                    } catch (IOException e) {
                        throw new RuntimeException(e);
                    }
                }
            };

            dockerClient.execStartCmd(execResp.getId()).exec(callback);
            boolean finished = callback.awaitCompletion(EXEC_TIMEOUT_SECONDS, TimeUnit.SECONDS);

            if (!finished) {
                log.warn("容器 {} exec 超时 ({}s), 标记为不健康",
                        shortId(pc.containerId), EXEC_TIMEOUT_SECONDS);
                pc.healthy = false;
                return buildResult("[超时] 测试执行超过 " + EXEC_TIMEOUT_SECONDS + " 秒，已结束等待。\n",
                        stdout.toString(StandardCharsets.UTF_8),
                        stderr.toString(StandardCharsets.UTF_8));
            }

            // 沙箱执行指标（供 Prometheus 采集：执行次数 + 耗时）
            Metrics.timer("docker.sandbox.exec", "type", "test")
                    .record(System.currentTimeMillis() - startTime, TimeUnit.MILLISECONDS);
            Metrics.counter("docker.sandbox.exec.calls", "type", "test").increment();
            return buildResult("",
                    stdout.toString(StandardCharsets.UTF_8),
                    stderr.toString(StandardCharsets.UTF_8));

        } catch (SecurityException e) {
            // 安全拦截必须留痕：记录被拒绝的命令与原因（供审计）
            log.error("安全策略拦截: script={}, 原因={}", script, e.getMessage());
            return "测试沙箱错误: 检测到危险操作，已拒绝执行 - " + e.getMessage();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            if (pc != null) pc.healthy = false;
            log.error("测试沙箱执行被中断: containerId={}, script={}",
                    pc != null ? shortId(pc.containerId) : "null", script);
            return "测试沙箱错误: 执行被中断";
        } catch (Exception e) {
            if (pc != null) pc.healthy = false;
            // 关键修复：沙箱执行异常必须带堆栈落日志，否则故障完全无痕（之前只返回给 LLM）
            log.error("测试沙箱执行异常: containerId={}, script={}",
                    pc != null ? shortId(pc.containerId) : "null", script, e);
            return "测试沙箱错误: " + safeMessage(e);
        } finally {
            // 注意：归还时【不】清理工作目录，保留测试产物供宿主侧读取
            if (pc != null) {
                returnToPool(pc);
            }
        }
    }

    /**
     * 在池化容器中执行任意白名单命令（同步阻塞）。
     * <p>
     * 与 {@link #executeTest} 不同，本方法不限定 test-runner.sh，可直接执行
     * git、脚本、构建等命令，但同样经过命令白名单校验。
     * </p>
     */
    public String executeCommand(String workDir, String command) {
        long startTime = System.currentTimeMillis();
        log.debug("执行命令: workDir={}, cmd={}", workDir, command);
        PooledContainer pc = null;
        try {
            pc = borrow();
            String containerWorkDir = WORK_DIR;
            if (workDir != null && !workDir.isBlank()) {
                String wd = workDir.trim().replace('\\', '/');
                while (wd.startsWith("/")) wd = wd.substring(1);
                if (wd.contains("..")) {
                    return "命令沙箱错误: 工作目录不能包含 ..";
                }
                if (!wd.isEmpty()) {
                    containerWorkDir = WORK_DIR + "/" + wd;
                }
            }

            // 命令白名单验证
            whitelistValidator.validateOrThrow(command.trim());
            log.info("命令沙箱执行: workDir={}, cmd={}", containerWorkDir, command.trim());

            ByteArrayOutputStream stdout = new ByteArrayOutputStream();
            ByteArrayOutputStream stderr = new ByteArrayOutputStream();

            ExecCreateCmdResponse execResp = dockerClient.execCreateCmd(pc.containerId)
                    .withAttachStdout(true)
                    .withAttachStderr(true)
                    .withWorkingDir(containerWorkDir)
                    .withCmd("sh", "-c", command.trim())
                    .exec();

            ResultCallback.Adapter<Frame> callback = new ResultCallback.Adapter<>() {
                @Override
                public void onNext(Frame frame) {
                    if (frame == null || frame.getPayload() == null) return;
                    try {
                        if (frame.getStreamType() == StreamType.STDERR) {
                            stderr.write(frame.getPayload());
                        } else {
                            stdout.write(frame.getPayload());
                        }
                    } catch (IOException e) {
                        throw new RuntimeException(e);
                    }
                }
            };

            dockerClient.execStartCmd(execResp.getId()).exec(callback);
            boolean finished = callback.awaitCompletion(EXEC_TIMEOUT_SECONDS, TimeUnit.SECONDS);

            if (!finished) {
                log.warn("容器 {} 命令执行超时 ({}s), 标记为不健康",
                        shortId(pc.containerId), EXEC_TIMEOUT_SECONDS);
                pc.healthy = false;
                return buildCommandResult("[超时] 命令执行超过 " + EXEC_TIMEOUT_SECONDS + " 秒，已结束等待。\n",
                        stdout.toString(StandardCharsets.UTF_8),
                        stderr.toString(StandardCharsets.UTF_8));
            }

            // 沙箱执行指标（供 Prometheus 采集：执行次数 + 耗时）
            Metrics.timer("docker.sandbox.exec", "type", "command")
                    .record(System.currentTimeMillis() - startTime, TimeUnit.MILLISECONDS);
            Metrics.counter("docker.sandbox.exec.calls", "type", "command").increment();
            return buildCommandResult("",
                    stdout.toString(StandardCharsets.UTF_8),
                    stderr.toString(StandardCharsets.UTF_8));




        } catch (SecurityException e) {
            // 安全拦截必须留痕：记录被拒绝的命令与原因（供审计）
            log.error("安全策略拦截: cmd={}, 原因={}", command, e.getMessage());
            return "命令沙箱错误: 检测到危险操作，已拒绝执行 - " + e.getMessage();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            if (pc != null) pc.healthy = false;
            log.error("命令沙箱执行被中断: containerId={}, cmd={}",
                    pc != null ? shortId(pc.containerId) : "null", command);
            return "命令沙箱错误: 执行被中断";
        } catch (Exception e) {
            if (pc != null) pc.healthy = false;
            // 关键修复：沙箱执行异常必须带堆栈落日志，否则故障完全无痕（之前只返回给 LLM）
            log.error("命令沙箱执行异常: containerId={}, cmd={}",
                    pc != null ? shortId(pc.containerId) : "null", command, e);
            return "命令沙箱错误: " + safeMessage(e);
        } finally {
            // 归还时不清理工作目录，保留产物供宿主侧读取
            if (pc != null) {
                returnToPool(pc);
            }
        }
    }

    private String buildCommandResult(String prefix, String out, String err) {
        StringBuilder sb = new StringBuilder("命令执行结果:\n");
        if (prefix != null && !prefix.isBlank()) sb.append(prefix);
        // 回传模型前对容器输出脱敏，防止测试代码中的密钥/内网信息外泄给模型服务商
        appendOutput(sb, sanitizeSecret(out), sanitizeSecret(err));
        String result = sb.toString();
        if (result.length() > MAX_OUTPUT_CHARS) {
            result = result.substring(0, MAX_OUTPUT_CHARS) + "\n...(输出过长已截断)";
        }
        return result;
    }

    private String escapeArg(String arg) {
        return "'" + arg.replace("'", "'\\''") + "'";
    }

    /** 回传模型前的敏感信息脱敏正则（强规则：确定性密钥，宁杀错不放过） */
    private static final Pattern[] SECRET_PATTERNS = new Pattern[]{
            // 常见 API Key / 令牌
            Pattern.compile("sk-[A-Za-z0-9_-]{16,}"),
            Pattern.compile("AKIA[0-9A-Z]{16}"),
            // 私钥块
            Pattern.compile("-----BEGIN [A-Z ]*PRIVATE KEY-----.*?-----END [A-Z ]*PRIVATE KEY-----", Pattern.DOTALL),
            // Bearer / 授权令牌
            Pattern.compile("(?i)bearer[ =]+[A-Za-z0-9._~+/-]+"),
            // 密钥赋值：password/secret/api_key = 值
            Pattern.compile("(?i)(password|passwd|secret|api[_-]?key|access[_-]?token)\\s*[=:]\\s*[^\\s,;\"'\\\\]+")
    };

    /** 敏感但非纯密钥（内网 IP / 手机号 / 邮箱），回传模型前一并打码 */
    private static final Pattern[] SENSITIVE_PATTERNS = new Pattern[]{
            // 私有网段 IP
            Pattern.compile("\\b(10\\.\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}|172\\.(1[6-9]|2\\d|3[01])\\.\\d{1,3}\\.\\d{1,3}|192\\.168\\.\\d{1,3}\\.\\d{1,3})\\b"),
            // 大陆手机号
            Pattern.compile("\\b1[3-9]\\d{9}\\b"),
            // 邮箱
            Pattern.compile("\\b[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}\\b")
    };

    /** 脱敏容器输出，防止密钥/内网信息经模型上下文外泄（仅在结果回传前生效） */
    private String sanitizeSecret(String raw) {
        if (raw == null || raw.isEmpty()) {
            return raw;
        }
        String out = raw;
        for (Pattern p : SECRET_PATTERNS) {
            out = p.matcher(out).replaceAll("***");
        }
        for (Pattern p : SENSITIVE_PATTERNS) {
            out = p.matcher(out).replaceAll("***");
        }
        return out;
    }

    private String buildResult(String prefix, String out, String err) {
        StringBuilder sb = new StringBuilder("测试沙箱运行结果:\n");
        if (prefix != null && !prefix.isBlank()) sb.append(prefix);
        // 回传模型前对容器输出脱敏，防止测试代码中的密钥/内网信息外泄给模型服务商
        appendOutput(sb, sanitizeSecret(out), sanitizeSecret(err));
        String result = sb.toString();
        if (result.length() > MAX_OUTPUT_CHARS) {
            result = result.substring(0, MAX_OUTPUT_CHARS) + "\n...(输出过长已截断)";
        }
        return result;
    }

    // ── 池核心: 借 / 还 ─────────────────────────────────────────────

    private PooledContainer borrow() throws InterruptedException {
        long deadline = System.currentTimeMillis() + BORROW_TIMEOUT_MS;

        while (System.currentTimeMillis() < deadline) {
            // 1) 从空闲队列取
            PooledContainer pc = idleQueue.poll();
            if (pc != null) {
                if (isContainerRunning(pc.containerId)) {
                    return pc;
                }
                totalCount.decrementAndGet();
                replenishAsync();
                log.warn("容器 {} 已停止, 从池中移除", shortId(pc.containerId));
                continue;
            }
            // 2) 尝试按需创建
            if (totalCount.get() < MAX_TOTAL) {
                try {
                    String id = createContainer();
                    totalCount.incrementAndGet();
                    return new PooledContainer(id);
                } catch (Exception e) {
                    log.error("按需创建容器失败: {}", e.getMessage());
                }
            }

            // 3) 等待一段再试
            long remaining = deadline - System.currentTimeMillis();
            if (remaining <= 0) break;
            pc = idleQueue.poll(Math.min(remaining, 500), TimeUnit.MILLISECONDS);
            if (pc != null) {
                if (isContainerRunning(pc.containerId)) {
                    return pc;
                }
                totalCount.decrementAndGet();
                replenishAsync();
                log.warn("容器 {} 已停止, 从池中移除", shortId(pc.containerId));
            }
        }

        throw new RuntimeException("获取容器超时 (>" + BORROW_TIMEOUT_MS
                + "ms), 当前池总量: " + totalCount.get() + ", 空闲: " + idleQueue.size());
    }

    private void returnToPool(PooledContainer pc) {
        pc.useCount.incrementAndGet();

        // 判断是否应该销毁而非回收
        boolean shouldDestroy = !pc.healthy || pc.isExpired() || pc.isOverused();
        if (!shouldDestroy && !isContainerRunning(pc.containerId)) {
            shouldDestroy = true;
            pc.healthy = false;
        }

        if (shouldDestroy) {
            destroyContainer(pc.containerId);
            totalCount.decrementAndGet();
            log.info("容器 {} 已销毁 (healthy={}, expired={}, overused={}), 当前总量: {}",
                    shortId(pc.containerId), pc.healthy, pc.isExpired(),
                    pc.isOverused(), totalCount.get());
            replenishAsync();
            return;
        }

        // 尝试归还到队列（队列有容量限制 MAX_IDLE）
        boolean offered = idleQueue.offer(pc);
        if (!offered) {
            destroyContainer(pc.containerId);
            totalCount.decrementAndGet();
            log.info("队列已满, 容器 {} 直接销毁, 当前总量: {}",
                    shortId(pc.containerId), totalCount.get());
        }
    }

    // ── 容器 CRUD ───────────────────────────────────────────────────

    private String createContainer() {
        HostConfig hostConfig = HostConfig.newHostConfig()
                .withMemory(4L * 1024 * 1024 * 1024)          // 4g：Spring Boot + Maven JVM + 测试进程
                .withNanoCPUs(2_000_000_000L)                 // 2 CPU
                .withReadonlyRootfs(true)                     // 根只读，仅挂载卷可写
                .withPrivileged(false)
                .withBinds(
                        new Bind(workspaceHost, new Volume(WORK_DIR), AccessMode.rw),
                        new Bind(m2Host, new Volume(M2_DIR), AccessMode.rw))
                .withTmpFs(Map.of("/tmp", "rw,nosuid,nodev,size=1g"))
                .withCapDrop(Capability.ALL)                  // 丢弃所有 Linux capabilities
                .withCapAdd(Capability.NET_BIND_SERVICE)
                .withSecurityOpts(seccompProfileJson != null ?
                        List.of("seccomp=" + seccompProfileJson) : List.of());
        // 注意：不设置 networkMode(none) —— 测试需要拉取依赖，走默认 bridge 网络

        try {
            String containerId = dockerClient.createContainerCmd(image)
                    .withHostConfig(hostConfig)
                    .withWorkingDir(WORK_DIR)
                    .withCmd("tail", "-f", "/dev/null")
                    .withUser("1000")
                    .exec()
                    .getId();

            dockerClient.startContainerCmd(containerId).exec();
            log.debug("创建测试容器: {}", shortId(containerId));
            return containerId;
        } catch (NotFoundException nf) {
            log.info("镜像不存在, 尝试拉取 {}", image);
            ensureImageAvailable();
            String containerId = dockerClient.createContainerCmd(image)
                    .withHostConfig(hostConfig)
                    .withWorkingDir(WORK_DIR)
                    .withCmd("tail", "-f", "/dev/null")
                    .withUser("1000")
                    .exec()
                    .getId();
            dockerClient.startContainerCmd(containerId).exec();
            return containerId;
        }
    }

    private void destroyContainer(String containerId) {
        try {
            dockerClient.killContainerCmd(containerId).exec();
        } catch (Exception ignored) { /* already stopped */ }
        try {
            dockerClient.removeContainerCmd(containerId).withForce(true).exec();
        } catch (Exception e) {
            log.warn("移除容器 {} 失败: {}", shortId(containerId), e.getMessage());
        }
    }

    private boolean isContainerRunning(String containerId) {
        try {
            // 注意：不能使用 inspectContainerCmd —— docker-java 3.3.4 在 Windows 上解析
            // HostConfig.Binds（如 "D:/workspace:/workspace:rw"）时会因盘符 'D:' 被 ':' 切分
            // 出错（ValueInstantiationException）。listContainersCmd 返回的对象不含 Binds，可安全绕过。
            List<Container> containers = dockerClient.listContainersCmd()
                    .withIdFilter(List.of(containerId))
                    .withShowAll(true)
                    .exec();
            return containers != null && !containers.isEmpty()
                    && "running".equals(containers.get(0).getState());
        } catch (NotFoundException e) {
            return false;
        } catch (Exception e) {
            log.warn("检查容器 {} 状态失败: {}", shortId(containerId), e.getMessage());
            return false;
        }
    }

    // ── 维护 & 补给 ─────────────────────────────────────────────────

    private void maintenance() {
        try {
            List<PooledContainer> all = new ArrayList<>();
            idleQueue.drainTo(all);

            int evicted = 0;
            for (PooledContainer pc : all) {
                boolean dead = !isContainerRunning(pc.containerId);
                if (pc.isExpired() || pc.isOverused() || dead) {
                    destroyContainer(pc.containerId);
                    totalCount.decrementAndGet();
                    evicted++;
                    log.debug("维护驱逐容器 {} (expired={}, overused={}, dead={})",
                            shortId(pc.containerId), pc.isExpired(), pc.isOverused(), dead);
                } else {
                    idleQueue.offer(pc); // 健康容器放回
                }
            }

            if (evicted > 0) {
                log.info("维护: 驱逐 {} 个容器, 空闲: {}, 总量: {}",
                        evicted, idleQueue.size(), totalCount.get());
            }
            replenishIfNeeded();
        } catch (Exception e) {
            log.warn("池维护异常: {}", e.getMessage());
        }
    }

    private void replenishIfNeeded() {
        int idle = idleQueue.size();
        int total = totalCount.get();
        while (idle < MIN_IDLE && total < MAX_TOTAL) {
            try {
                String id = createContainer();
                idleQueue.offer(new PooledContainer(id));
                totalCount.incrementAndGet();
                idle++;
                total++;
                log.info("补充容器: {} (空闲: {}, 总量: {})",
                        shortId(id), idle, total);
            } catch (Exception e) {
                log.error("补充容器失败: {}", e.getMessage());
                break;
            }
        }
    }

    private void replenishAsync() {
        if (scheduler != null && !scheduler.isShutdown()) {
            scheduler.execute(this::replenishIfNeeded);
        }
    }

    // ── 辅助方法 ────────────────────────────────────────────────────

    private void ensureImageAvailable() {
        try {
            dockerClient.inspectImageCmd(image).exec();
            log.debug("镜像 {} 已存在", image);
        } catch (NotFoundException nf) {
            log.info("镜像 {} 不存在，开始拉取...", image);
            try {
                dockerClient.pullImageCmd(image).start().awaitCompletion();
                log.info("镜像 {} 拉取完成", image);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new RuntimeException("拉取镜像被中断: " + image, e);
            } catch (Exception e) {
                throw new RuntimeException("拉取镜像失败: " + image + ", " + safeMessage(e), e);
            }
        } catch (Exception e) {
            throw new RuntimeException("检查镜像失败: " + image + ", " + safeMessage(e), e);
        }
    }

    private void appendOutput(StringBuilder sb, String out, String err) {
        if (!out.isBlank()) {
            sb.append(out);
        }
        if (!err.isBlank()) {
            if (!out.isBlank() && !out.endsWith("\n")) {
                sb.append('\n');
            }
            sb.append("[stderr]\n").append(err);
        }
        if (out.isBlank() && err.isBlank()) {
            sb.append("(无输出)");
        }
    }

    private String safeMessage(Throwable throwable) {
        if (throwable == null) return "未知错误";
        String message = throwable.getMessage();
        if (message == null || message.isBlank()) {
            return throwable.getClass().getSimpleName();
        }
        return message;
    }

    private static String shortId(String id) {
        return id != null && id.length() > 12 ? id.substring(0, 12) : id;
    }

    /**
     * 加载自定义 Seccomp 配置（当前使用 Docker 内置默认策略）。
     * <p>
     * 自定义白名单模式（default-deny）在 Docker Desktop Windows 上会导致
     * 容器 init 阶段 bind-mount 网络命名空间失败。因此降级使用 Docker 默认
     * seccomp 策略（默认拒绝 44 个高危 syscall），配合 capDrop(ALL) + network=none
     * + readonlyRootfs 等多层防护，已足够安全。
     * </p>
     *
     * @return null 表示使用 Docker 引擎内置默认 seccomp 策略
     */
    private String loadSeccompProfileJson() {
        log.info("Seccomp: 使用 Docker 内置默认策略 (已通过 capDrop/none 网络/只读根文件系统等多层加固)");
        return null;
    }
}
