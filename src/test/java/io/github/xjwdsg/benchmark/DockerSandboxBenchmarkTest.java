package io.github.xjwdsg.benchmark;

import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.async.ResultCallback;
import com.github.dockerjava.api.command.ExecCreateCmdResponse;
import com.github.dockerjava.api.model.*;
import io.github.xjwdsg.config.CommandWhitelistValidator;
import io.github.xjwdsg.config.DockerClientProvider;
import io.github.xjwdsg.config.DockerContainerPool;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.*;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Docker 沙箱容器池性能基准评测（Benchmark 1）：无池冷启动 vs 预热容器池（exec 复用）。
 * <p>
 * 两组使用完全相同的镜像（{@code test-sandbox:latest}）和安全加固配置
 * （capDrop ALL、只读根文件系统、tmpfs、非 root UID 1000、Seccomp、挂载临时工作区），
 * 覆盖 3 个不同负载梯度的典型场景（先 1 轮预热去抖，再各跑 10 轮）：
 * <ul>
 *   <li>S1 轻量命令：{@code echo ok}（纯测容器调度与 exec 开销）</li>
 *   <li>S2 Python 脚本：{@code python3 /workspace/hello.py}</li>
 *   <li>S3 Java 单文件运行：{@code java /workspace/Hello.java}</li>
 * </ul>
 * 隔离保证：使用 {@code @TempDir} 临时挂载目录，冷启动容器每次在 {@code finally} 强删，
 * 预热池在 {@code finally} 调用 {@code shutdown()} 销毁全部容器，零残留、不污染正式工作区。
 * </p>
 * <p>
 * 运行命令：
 * {@code mvn test -Dtest=DockerSandboxBenchmarkTest -Dgroups=benchmark -Dtest.excludedGroups=}
 * </p>
 */
@Tag("benchmark")
class DockerSandboxBenchmarkTest {

    private static final String IMAGE = System.getProperty("test.sandbox.image", "test-sandbox:latest");
    private static final String WORK_DIR = "/workspace";
    private static final String M2_DIR = "/m2";
    private static final int WARMUP_ROUNDS = 1;
    private static final int MEASURE_ROUNDS = 10;

    @TempDir
    Path tempRoot;

    record Scenario(String id, String name, String command, String expectedSubstring) {}

    record LatencyStats(double avgMs, long p50Ms, long p95Ms, long minMs, long maxMs) {
        static LatencyStats from(List<Long> samples) {
            List<Long> sorted = new ArrayList<>(samples);
            Collections.sort(sorted);
            double avg = sorted.stream().mapToLong(Long::longValue).average().orElse(0.0);
            long p50 = percentile(sorted, 0.50);
            long p95 = percentile(sorted, 0.95);
            return new LatencyStats(avg, p50, p95, sorted.get(0), sorted.get(sorted.size() - 1));
        }

        private static long percentile(List<Long> sorted, double p) {
            int idx = Math.min(sorted.size() - 1, (int) Math.ceil(sorted.size() * p) - 1);
            return sorted.get(Math.max(0, idx));
        }
    }

    record ScenarioResult(Scenario scenario, LatencyStats cold, LatencyStats pooled) {}

    @Test
    void runColdStartVsWarmPoolBenchmark() throws Exception {
        Path workspaceDir = tempRoot.resolve("workspace");
        Path m2Dir = tempRoot.resolve("m2");
        Files.createDirectories(workspaceDir);
        Files.createDirectories(m2Dir);

        // 准备隔离测试脚本
        Files.writeString(workspaceDir.resolve("hello.py"),
                "print('python_bench_ok:' + str(sum(range(100))))\n",
                StandardCharsets.UTF_8);
        Files.writeString(workspaceDir.resolve("Hello.java"),
                """
                public class Hello {
                    public static void main(String[] args) {
                        int s = 0;
                        for (int i = 0; i < 100; i++) s += i;
                        System.out.println("java_bench_ok:" + s);
                    }
                }
                """,
                StandardCharsets.UTF_8);

        String workspaceHost = workspaceDir.toAbsolutePath().toString().replace('\\', '/');
        String m2Host = m2Dir.toAbsolutePath().toString().replace('\\', '/');
        // 与 DockerContainerPool 当前运行时保持一致：使用 Docker 引擎默认 Seccomp 策略
        String seccompJson = null;

        DockerClient dockerClient = DockerClientProvider.getClient();
        CommandWhitelistValidator validator = new CommandWhitelistValidator();
        DockerContainerPool pool = new DockerContainerPool(validator, IMAGE, workspaceHost, m2Host);

        List<Scenario> scenarios = List.of(
                new Scenario("S1", "轻量命令 (echo)", "echo sandbox_bench_ok", "sandbox_bench_ok"),
                new Scenario("S2", "Python 脚本 (python3)", "python3 /workspace/hello.py", "python_bench_ok:4950"),
                new Scenario("S3", "Java 源码运行 (java)", "java /workspace/Hello.java", "java_bench_ok:4950")
        );

        long poolInitMs;
        List<ScenarioResult> results = new ArrayList<>();

        try {
            // 1. 记录预热池一次性初始化耗时
            long initStart = System.nanoTime();
            pool.init();
            poolInitMs = (System.nanoTime() - initStart) / 1_000_000;
            System.out.printf("%n[Benchmark] DockerContainerPool 初始化预热耗时: %d ms (image=%s)%n",
                    poolInitMs, IMAGE);

            // 2. 逐场景执行：对照组（冷启动）vs 实验组（预热容器池）
            for (Scenario sc : scenarios) {
                System.out.printf("[Benchmark] 开始测试 %s: %s (%d 轮预热 + %d 轮采样)%n",
                        sc.id(), sc.name(), WARMUP_ROUNDS, MEASURE_ROUNDS);

                // Warmup（不计入统计）
                for (int w = 0; w < WARMUP_ROUNDS; w++) {
                    String coldOut = executeColdStart(dockerClient, workspaceHost, m2Host, seccompJson, sc.command());
                    assertTrue(coldOut.contains(sc.expectedSubstring()),
                            "冷启动预热输出异常: " + coldOut);
                    String poolOut = pool.executeCommand("", sc.command());
                    assertTrue(poolOut.contains(sc.expectedSubstring()),
                            "预热池预热输出异常: " + poolOut);
                }

                List<Long> coldLatencies = new ArrayList<>(MEASURE_ROUNDS);
                List<Long> poolLatencies = new ArrayList<>(MEASURE_ROUNDS);

                for (int r = 0; r < MEASURE_ROUNDS; r++) {
                    long t0 = System.nanoTime();
                    String coldOut = executeColdStart(dockerClient, workspaceHost, m2Host, seccompJson, sc.command());
                    long coldMs = (System.nanoTime() - t0) / 1_000_000;
                    assertTrue(coldOut.contains(sc.expectedSubstring()),
                            "冷启动输出不符合预期: " + coldOut);
                    coldLatencies.add(coldMs);

                    long t1 = System.nanoTime();
                    String poolOut = pool.executeCommand("", sc.command());
                    long poolMs = (System.nanoTime() - t1) / 1_000_000;
                    assertTrue(poolOut.contains(sc.expectedSubstring()),
                            "预热池输出不符合预期: " + poolOut);
                    poolLatencies.add(poolMs);
                }

                results.add(new ScenarioResult(
                        sc,
                        LatencyStats.from(coldLatencies),
                        LatencyStats.from(poolLatencies)));
            }

            // 3. 输出并保存 Markdown 报告
            String report = buildMarkdownReport(poolInitMs, results);
            System.out.println("\n" + report);

            Path reportPath = Paths.get("target", "benchmark", "docker-sandbox-benchmark-report.md");
            Files.createDirectories(reportPath.getParent());
            Files.writeString(reportPath, report, StandardCharsets.UTF_8);
            System.out.println("[Benchmark] 报告已写入: " + reportPath.toAbsolutePath());

        } finally {
            pool.shutdown();
        }
    }

    /**
     * 对照组：每次执行完整经历 createContainer -> startContainer -> exec -> kill & removeContainer，
     * 安全加固参数与 {@link DockerContainerPool} 保持 100% 一致。
     */
    private String executeColdStart(DockerClient dockerClient,
                                    String workspaceHost,
                                    String m2Host,
                                    String seccompJson,
                                    String command) throws InterruptedException {
        HostConfig hostConfig = HostConfig.newHostConfig()
                .withMemory(4L * 1024 * 1024 * 1024)
                .withNanoCPUs(2_000_000_000L)
                .withReadonlyRootfs(true)
                .withPrivileged(false)
                .withBinds(
                        new Bind(workspaceHost, new Volume(WORK_DIR), AccessMode.rw),
                        new Bind(m2Host, new Volume(M2_DIR), AccessMode.rw))
                .withTmpFs(Map.of("/tmp", "rw,nosuid,nodev,size=1g"))
                .withCapDrop(Capability.ALL)
                .withCapAdd(Capability.NET_BIND_SERVICE)
                .withSecurityOpts(seccompJson != null ? List.of("seccomp=" + seccompJson) : List.of());

        String containerId = null;
        try {
            containerId = dockerClient.createContainerCmd(IMAGE)
                    .withHostConfig(hostConfig)
                    .withWorkingDir(WORK_DIR)
                    .withCmd("tail", "-f", "/dev/null")
                    .withUser("1000")
                    .exec()
                    .getId();
            dockerClient.startContainerCmd(containerId).exec();

            ByteArrayOutputStream stdout = new ByteArrayOutputStream();
            ByteArrayOutputStream stderr = new ByteArrayOutputStream();
            ExecCreateCmdResponse execResp = dockerClient.execCreateCmd(containerId)
                    .withAttachStdout(true)
                    .withAttachStderr(true)
                    .withWorkingDir(WORK_DIR)
                    .withCmd("sh", "-c", command)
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
            callback.awaitCompletion(60, TimeUnit.SECONDS);
            return stdout.toString(StandardCharsets.UTF_8) + stderr.toString(StandardCharsets.UTF_8);
        } finally {
            if (containerId != null) {
                try {
                    dockerClient.removeContainerCmd(containerId).withForce(true).exec();
                } catch (Exception ignored) {
                }
            }
        }
    }

    private static String buildMarkdownReport(long poolInitMs, List<ScenarioResult> results) {
        StringBuilder sb = new StringBuilder();
        sb.append("## Docker 沙箱容器池延迟对比评测报告（每场景 ").append(MEASURE_ROUNDS).append(" 轮采样）\n\n");
        sb.append("- 测试镜像：`").append(IMAGE).append("`\n");
        sb.append("- 安全配置：`capDrop(ALL)` + `readonlyRootfs` + `tmpfs /tmp` + `uid=1000` + `Seccomp`（对照组与实验组完全一致）\n");
        sb.append("- 容器池一次性初始化预热耗时：**").append(poolInitMs).append(" ms**（应用启动阶段完成，不计入请求期）\n\n");

        sb.append("| 负载场景 | 冷启动 Avg / P50 / P95 (ms) | 预热池 Avg / P50 / P95 (ms) | 平均节省 (ms) | 延迟降幅 | 提速倍数 |\n");
        sb.append("|---|---:|---:|---:|---:|---:|\n");
        for (ScenarioResult r : results) {
            double savedMs = r.cold().avgMs() - r.pooled().avgMs();
            double reductionPct = r.cold().avgMs() > 0 ? (savedMs / r.cold().avgMs() * 100.0) : 0.0;
            double speedup = r.pooled().avgMs() > 0 ? (r.cold().avgMs() / r.pooled().avgMs()) : 0.0;
            sb.append(String.format(Locale.ROOT,
                    "| %s · %s | %.1f / %d / %d | %.1f / %d / %d | %.1f | %.1f%% | %.2fx |\n",
                    r.scenario().id(), r.scenario().name(),
                    r.cold().avgMs(), r.cold().p50Ms(), r.cold().p95Ms(),
                    r.pooled().avgMs(), r.pooled().p50Ms(), r.pooled().p95Ms(),
                    savedMs, reductionPct, speedup));
        }
        return sb.toString();
    }

    private static String loadSeccompProfileJson() {
        try (InputStream is = DockerSandboxBenchmarkTest.class.getClassLoader()
                .getResourceAsStream("docker/seccomp-java-sandbox.json")) {
            if (is == null) return null;
            return new String(is.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return null;
        }
    }
}
