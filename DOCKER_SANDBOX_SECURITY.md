# Docker 沙箱安全设计说明（当前实现）

> 本文档**如实记录** `DockerContainerPool` / `CommandWhitelistValidator` / `CmdTool` 的当前实现，
> 包括已实现的安全措施、因环境约束而做的降级项、以及残余风险。
> 相比"理想蓝图"，本文档是"现状 + 原因 + 演进"，避免安全声明与实际实现脱节。

---

## 一、沙箱定位

本项目的沙箱用于 **AI 生成的代码的安全执行**：LLM 通过工具在 Docker 容器内运行脚本、跑测试、做 git 操作。
容器内 `sh -c` 执行的命令**全部由后端拼装**（`CmdTool` DSL 化 + `test-runner.sh` 唯一入口），
模型只能选择"动作 + 参数"，无法直接编写 shell 命令。

```
模型 → {动作, 参数} → 后端拼装（路径/参数转义）→ CommandWhitelistValidator（纵深防御）→ 容器 sh -c 执行
```

---

## 二、已实现的安全措施

### 2.1 容器级加固（`DockerContainerPool.createContainer()`）

| 措施 | 实现 | 说明 |
|---|---|---|
| 丢弃全部 Capabilities | `withCapDrop(Capability.ALL)` | 最小权限原则 |
| 追加最小 Capabilities | `withCapAdd(NET_BIND_SERVICE, SETUID, SETGID)` | 仅满足测试进程（如绑定测试端口）所需，后续评估可否移除 |
| 只读根文件系统 | `withReadonlyRootfs(true)` | 镜像层只读，仅挂载卷与 tmpfs 可写 |
| 非特权模式 | `withPrivileged(false)` | 禁止特权容器 |
| 非 root 运行 | `withUser("1000")` | 容器内以低权限用户运行（与 Dockerfile 的 sandbox 用户一致） |
| 临时文件系统 | tmpfs `/tmp`（`rw,nosuid,nodev,size=1g`） | 限制 /tmp 大小并禁 setuid/设备节点 |

### 2.2 资源限制（防资源耗尽）

| 参数 | 值 | 代码位置 |
|---|---|---|
| 内存上限 | 4 GB | `:454` |
| CPU | 2 核（2e9 nanoCPUs） | `:455` |
| 单次 exec 超时 | 600 秒 | `:50` |
| 容器最大存活 | 60 分钟 | `:47` |
| 单容器最大复用次数 | 30 次 | `:48` |
| 容器池总量上限 | 3 | `:45` |
| 命令输出回传上限 | 20000 字符（防爆 token） | `:51` |

> 注：超时/生命周期/复用达到上限的容器会被标记不健康并驱逐，池维护线程每 20s 巡检（`maintenance()`）。

### 2.3 命令执行防线（三层）

**第一层：执行入口唯一化**
- `executeTest`：只拼 `test-runner.sh <path> <type> <args>`，参数经 `escapeArg` 转义，`test-runner.sh` 是白名单中唯一允许的最外层命令（`CommandWhitelistValidator:24`）。
- `executeCommand`：供后端拼装后的命令使用，同样过白名单。

**第二层：DSL 工具（`CmdTool`）**
模型不再有"执行任意 shell 命令"的入口，只暴露固定动作：
- `runScript(path, args)`：运行脚本（按扩展名选解释器），路径经 `WorkspaceGuard` 校验，参数过滤 shell 元字符
- `gitOperation(action, ...)`：git 动作枚举（status/log/diff/add/commit/push/branch），commit 信息转义，**push 目标域名需白名单**（`test-sandbox.git.allowed-remotes`）
- `installDependency(manager, packages)`：npm/pip 安装，包名过滤元字符

**第三层：命令白名单（`CommandWhitelistValidator`，纵深防御）**
- 禁止命令替换：`$(...)`、反引号
- 按 `; | &` 与换行拆分**所有子命令逐个校验**（不只校验第一个命令）
- 主命令必须在白名单（允许：java/mvn/gradle/git/python/node/npm/go/gcc/make/文件与文本操作等）
- 解释器类命令（bash/sh/python/node/ruby 等）**禁止 `-c/-e` 直接执行代码**
- `rm/mv/cp` 目标路径约束：禁止指向 `/workspace` 之外的绝对路径、禁止 `..` 逃逸、禁止 `rm -rf /` 类通配

### 2.4 宿主侧文件保护

- `WorkspaceGuard`：所有 LLM 文件工具（ReadFile/WriteFile/ChangeFile/FileFind/SearchFile）的路径统一校验——相对路径解析到工作区、绝对路径必须位于工作区内、normalize 防 `../`、符号链接逃逸拦截。
- 文件工具（写代码）**在宿主侧直写** `workspace.path`，不经容器；容器仅用于执行与测试。

### 2.5 镜像侧（`docker/test-sandbox/Dockerfile`）

- 基于 `maven:3.9-eclipse-temurin-21-jammy`，内置 Java/Python/Node/Go/GCC 工具链与 `test-runner.sh`
- 固定非 root 用户 `sandbox`（uid 1000）运行
- 下载走国内镜像（腾讯/清华/淘宝/阿里），构建方式见 Dockerfile 注释

---

## 三、设计约束与降级项（如实说明）

以下两项与"理想设计"不同，是**环境约束下的有意降级**，不是疏忽。

### 3.1 Seccomp：使用 Docker 内置默认策略（未启用自定义 default-deny）

- **现状**：`loadSeccompProfileJson()` 返回 `null`（`DockerContainerPool:642-645`），容器使用 Docker 引擎内置默认 seccomp 策略（默认拒绝 44 个高危 syscall）。
- **原因**：自定义 `default-deny`（`SCMP_ACT_ERRNO`）策略在 **Docker Desktop Windows 上会导致容器 init 阶段 bind-mount 网络命名空间失败**，容器无法启动（踩坑记录见代码注释 `:631-641`）。
- **配套缓解**：即使 seccomp 为默认策略，仍有 `capDrop(ALL)` + 非 root + 只读根文件系统 + 命令白名单 + DSL 工具多层防护。
- **保留文件**：`src/main/resources/docker/seccomp-java-sandbox.json`（default-deny + 显式允许列表）保留，供 **Linux 宿主**启用（见第五节演进路线）。

### 3.2 网络：默认 bridge（未启用 network=none）

- **现状**：创建容器时**不设置** `networkMode(none)`，走 Docker 默认 bridge 网络（`DockerContainerPool:466` 注释）。
- **原因**：沙箱内执行 `mvn test` / `npm install` 需要联网拉取依赖（本地 `m2-cache` 只能命中已缓存部分）。
- **已知风险**：被注入的恶意代码（如 RAG 文档中的 prompt 注入诱导模型写入并运行恶意脚本）理论上可出网外传数据或反弹 shell。
- **配套缓解**：
  - DSL 工具限制模型只能执行白名单动作，无法直接运行任意 shell；
  - 命令白名单禁止 `curl/wget/nc/ssh` 等网络工具直接出现；
  - 执行输出截断 20000 字符，降低信息外带面；
  - 工作区挂载为 rw（见 3.3），但对外传数据是"本次会话交给 AI 的文件"，不是全盘数据。
- **演进**：计划将网络模式做成配置项（`test-sandbox.network: none|bridge`），默认 `none`，需要拉依赖时显式开启。

### 3.3 挂载：宿主工作区以 rw 挂入容器

- **现状**：`withBinds(workspaceHost → /workspace rw, m2Host → /m2 rw)`（`DockerContainerPool:458-460`）。
- **原因**：产品需求是"AI 改动的代码实打实留在宿主磁盘供用户查看"，故工作区必须可写且保留产物；归还容器时**不清理**工作目录（`executeTest:252` 注释）。
- **已知风险**：容器内 `rm -rf /workspace` 可删除宿主工作区文件；多用户共用一台电脑时存在串数据风险。
- **配套缓解**：单用户本地工具场景下，删除的是用户自己的工作区；文件工具的宿主侧写入受 `WorkspaceGuard` 约束。
- **演进**：多用户场景按用户子目录挂载（`/workspace/user_{id}`）+ 公共文件只读挂载（`/shared`）。

---

## 四、残余风险与缓解矩阵

| 风险 | 触发条件 | 缓解措施 | 残余级别 |
|---|---|---|---|
| 数据外传 | prompt 注入 → 模型写恶意脚本 → runScript 执行 | DSL 限制 + 白名单 + 输出截断 + （规划中）network=none | 中 |
| 删除/篡改宿主工作区 | 恶意脚本执行 `rm -rf /workspace` | 白名单 rm 路径约束 + 单用户场景 | 中（本地可接受） |
| 容器逃逸/提权 | 内核漏洞 | capDrop ALL + 非 root + 只读根 + 默认 seccomp | 低 |
| 资源耗尽（成本攻击） | 恶意循环触发沙箱 | 容器池上限 3 + 内存/CPU/超时限制 + 池维护驱逐 | 低 |
| 多用户数据串扰 | 共用电脑 | （规划中）按用户挂载隔离 | 中（多用户时） |

> 结论：当前防护栈对"本地单用户工具"场景足够；**开源/多用户/公网部署前**，需优先完成演进路线中的网络配置化与挂载隔离。

---

## 五、演进路线（按优先级）

| 优先级 | 事项 | 状态 |
|---|---|---|
| P0 | `test-sandbox.network` 配置化（默认 none，按需 bridge） | 规划中 |
| P0 | `rm` 目标约束强化（禁止 `/workspace` 根通配删除） | 已部分实现，待验证 |
| P1 | 多用户工作区隔离：`/workspace/user_{id}` 挂载 + 容器池按用户分桶 + 公共文件只读挂载 | 规划中 |
| P1 | seccomp 配置开关：Linux 宿主启用 `seccomp-java-sandbox.json`（default-deny），Windows 自动回退默认策略 | 规划中 |
| P2 | 移除 `capAdd(NET_BIND_SERVICE, SETUID, SETGID)` 中不必要的项 | 待评估 |
| P2 | 补安全回归测试（命令注入、路径逃逸、网络拦截） | 待补 |

---

## 六、与代码的对应关系

| 组件 | 代码位置 |
|---|---|
| 容器池与加固 | `src/main/java/com/xjw/config/DockerContainerPool.java` |
| 命令白名单 | `src/main/java/com/xjw/config/CommandWhitelistValidator.java` |
| DSL 工具（runScript/gitOperation/installDependency） | `src/main/java/com/xjw/Codex/CmdTool.java` |
| 测试执行入口（test-runner.sh） | `src/main/java/com/xjw/Codex/DockerSandboxTool.java` |
| 宿主侧文件守卫 | `src/main/java/com/xjw/Codex/WorkspaceGuard.java` |
| 沙箱镜像 | `docker/test-sandbox/Dockerfile`、`docker/test-sandbox/test-runner.sh` |
| seccomp 配置（保留待用） | `src/main/resources/docker/seccomp-java-sandbox.json` |
| push 域名白名单配置 | `application.yaml → test-sandbox.git.allowed-remotes` |

---

*本文档随代码演进同步更新。原则：文档永远如实描述实现；设计意图与实现差距必须写明原因。*
