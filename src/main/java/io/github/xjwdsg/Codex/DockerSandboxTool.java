package io.github.xjwdsg.Codex;

import io.github.xjwdsg.config.DockerContainerPool;
import dev.langchain4j.agent.tool.P;
import dev.langchain4j.agent.tool.Tool;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * 全能测试沙箱执行工具 —— LangChain4j @Tool 入口。
 * <p>
 * 职责单一：只用于「编译 + 运行测试」，通过镜像内置 test-runner.sh 自动识别
 * maven / gradle / python / node / go / cpp / java 并执行。不做文件编辑、不做任意 shell 交互。
 * 实际执行逻辑委托给 {@link DockerContainerPool}（复用预热容器池）。
 * </p>
 */
@Slf4j
@Component
public class DockerSandboxTool {

    private final DockerContainerPool pool;

    public DockerSandboxTool(DockerContainerPool pool) {
        this.pool = pool;
    }

    @Tool("在测试沙箱中编译并运行测试，返回测试报告。容器只做测试，不做其他操作。项目路径相对于工作目录，构建类型留空自动识别")
    public String runTest(@P("项目在工作目录中的相对路径") String projectPath,
                          @P("构建类型: maven/gradle/python/node/go/cpp/java，留空自动识别") String type,
                          @P("附加参数(可选)，例如指定单个测试类") String extraArgs) {
        log.info("runTest 调用: path={}, type={}, extraArgs={}", projectPath, type, extraArgs);
        return pool.executeTest(projectPath, type, extraArgs);
    }
}
