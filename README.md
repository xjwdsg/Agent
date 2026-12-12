# AI Coding Agent（ai-coding-agent）

> 一个将 **RAG 知识问答、多智能体编排、代码生成与沙箱执行** 融为一体的 AI 应用后端。
> 让 AI 不只是"聊天"，而是能检索你的文档、分工讨论、写出代码并在隔离的 Docker 沙箱里跑测试、落到你的磁盘。

<p align="center">
  <img src="https://img.shields.io/badge/Spring%20Boot-3.2-green" alt="Spring Boot 3.2"/>
  <img src="https://img.shields.io/badge/Java-21-blue" alt="Java 21"/>
  <img src="https://img.shields.io/badge/langchain4j-1.11-orange" alt="langchain4j"/>
  <img src="https://img.shields.io/badge/Redis%20%2B%20Qdrant%20%2B%20MySQL-ready-yellow" alt="middleware"/>
  <img src="https://img.shields.io/badge/License-Apache%202.0-blue" alt="License"/>
  <a href="https://github.com/xjwdsg/agentBeforee"><img src="https://img.shields.io/badge/Frontend-Vue%203-42b883" alt="Frontend Repo"/></a>
</p>

> 🖥️ **配套前端仓库**：[xjwdsg/agentBeforee](https://github.com/xjwdsg/agentBeforee)（Vue 3 前端工作台，支持 SSE 流式思考展示、多智能体会话室、RAG 文档与技能管理）

---

## 目录

- [✨ 功能特性](#-功能特性)
- [🖼️ 效果展示](#️-效果展示)
- [🏗️ 架构总览](#️-架构总览)
- [🛠️ 技术栈](#️-技术栈)
- [🚀 快速开始](#-快速开始)
- [⚙️ 配置说明](#️-配置说明)
- [📡 API 概览](#-api-概览)
- [🧪 测试](#-测试)
- [🔐 安全设计](#-安全设计)
- [📂 目录结构](#-目录结构)
- [📚 文档](#-文档)
- [📄 License](#-license)

---

## ✨ 功能特性

- **🧠 RAG 知识问答**：文档上传后自动切分 → 向量化 → 双路检索（Qdrant 向量 + Lucene BM25）+ RRF 融合 + 重排序，基于你的文档作答
- **👥 多智能体讨论**：产品经理 / 后端 / 前端 / 测试 / 安全 等多角色协作讨论，流式输出每轮发言
- **💻 代码生成与执行（核心亮点）**：Plan-and-Execute 编排——AI 拆解任务 → 读写/改写你工作区里的文件 → 在 **Docker 沙箱** 中编译运行测试 → 产物真实落盘
- **🔌 Skill 技能系统**：把"技能定义（SKILL.md + 示例 + 脚本）"做成可复用的执行能力，AI 按技能步骤完成任务
- **⏱️ 全链路流式**：对话、工具调用进度、多智能体发言均以 SSE 流式推送
- **🧠 记忆体系**：会话级 token 窗口记忆 + LLM 压缩（防爆上下文）+ CodeAgent 任务记忆
- **🔐 沙箱安全纵深**：Docker 容器 capDrop + 只读根 + 非 root + 命令白名单 + DSL 化工具 + 输出脱敏（详见[安全设计](#-安全设计)）

## 🖼️ 效果展示

### 1. Code Agent（Plan-and-Execute + Docker 沙箱执行）
自动拆解编程任务 → 调用 `writeFile` 将代码写入工作区 → 调用 `runScript` 在隔离的 Docker 沙箱中编译运行并校验输出 → 生成结构化执行总结：

![Code Agent 沙箱代码生成与执行演示](docs/images/code-agent-demo.jpg)

### 2. 多智能体协作会话室（8 角色混合编排）
支持自由勾选业务方、产品经理、用户研究员、前后端、安全、QA、运营等多角色围绕复杂需求展开多轮流式协作讨论与方案收敛：

![多智能体协作讨论演示](docs/images/multi-agent-demo.jpg)

## 🏗️ 架构总览

```
前端 (Vue/React)  ──SSE──▶  /chat /multiai /upload ...
                                    │
                                    ▼
                    ┌──────────────────────────────┐
                    │         AuthInterceptor       │   deny-by-default + JWT(jti 黑名单)
                    └──────────────────────────────┘
                                    │
                    ┌──────────────────────────────┐
                    │         AgentRouter           │   意图分类 → 路由
                    └──────────────────────────────┘
                    │ RAG 问答        │ 代码任务          │ 多智能体      │ Skill
                    ▼                ▼                  ▼              ▼
              AiService RAG    Plan-and-Execute     MultiAiPlus    ReactAgent
              (Qdrant+BM25     (Planner→Executor   (多角色讨论)    (技能执行)
                RRF 融合)        →沙箱运行测试)
                                    │
                    ┌────────────────┴───────────────────────┐
                    │         Docker Sandbox                  │
                    │  cmdTool(DSL) / DockerContainerPool     │
                    │  capDrop+只读根+非root+白名单+输出脱敏    │
                    └──────────────────────────────────────────┘
                    │ 宿主工作区(D:/workspace, 按需隔离)         ← 产物真实落盘
```

## 🛠️ 技术栈

| 领域 | 技术 |
|---|---|
| 语言 / 框架 | Java 21 · Spring Boot 3.2 · WebFlux(SSE) · MyBatis-Plus |
| AI | langchain4j 1.11 · DashScope(qwen) · OpenAI 兼容接口 |
| 存储 | MySQL（会话/消息/技能）· Redis（缓存/限流/黑名单）· Qdrant（向量）· Lucene（BM25） |
| 执行沙箱 | docker-java · Docker 容器池（预热/复用/驱逐）· test-runner.sh 多语言测试 |
| 可观测性 | SLF4J + Logback（异步/滚动/error 分离）· traceId/MDC · Actuator + Micrometer + Prometheus |
| 测试 | JUnit 5 · 52 个纯单元测试（无外部依赖）+ RAG / 沙箱 / Agent 端到端三维 Benchmark（`@Tag("benchmark")`） |

## 🚀 快速开始

### 环境要求

| 组件 | 要求 |
|---|---|
| JDK | 21+ |
| Maven | 3.8+ |
| MySQL | 8.x（建表 SQL 见 `docs/schema.sql`） |
| Redis | 任意版本 |
| Qdrant | 任意版本（启动需就绪，见[配置](#️-配置说明)） |
| Docker | Desktop（沙箱执行 `runTest`/命令需要；测试镜像 `docker/test-sandbox`） |

### 1. 克隆并配置密钥

```bash
git clone <your-repo-url> && cd ai-coding-agent

# 复制本地配置模板并填入真实密钥（该文件已被 .gitignore 忽略，不会入库）
cp src/main/resources/application-local.example.yaml src/main/resources/application-local.yaml
# 编辑 application-local.yaml：qwen/redis/mail/mysql/baidu/jwt/workspace 路径
```

### 2. 启动依赖（Docker）

```bash
docker run -d --name redis -p 6379:6379 redis
docker run -d --name qdrant -p 6333:6333 -p 6334:6334 qdrant/qdrant
```

### 3. 构建沙箱镜像（如需代码执行/测试）

```bash
docker build -f docker/test-sandbox/Dockerfile -t test-sandbox:latest docker/test-sandbox
```

### 4. 运行

```bash
mvn spring-boot:run -Dspring-boot.run.profiles=dev
# 或打包后
mvn package -DskipTests
java -jar target/ai-coding-agent-0.0.1-SNAPSHOT.jar --spring.profiles.active=dev
```

应用启动时会校验 Redis / Qdrant 就绪（`StartupDependencyCheck`），未就绪则拒绝启动——请先启动中间件。

### 5. 快速验证

```bash
# 健康检查（无需 token）
curl http://localhost:8080/actuator/health
# 注册 + 登录（拿到 token 后携带 authorization 头调用业务接口）
```

## ⚙️ 配置说明

应用启动时**强制要求**存在 `src/main/resources/application-local.yaml`（请先从 `application-local.example.yaml` 复制生成，该文件已被 `.gitignore` 忽略，不会入库）。各项配置优先读取 `application-local.yaml`，未配置时可回退至对应环境变量：

| `application-local.yaml` 键 | 对应环境变量 | 说明 | 示例 |
|---|---|---|---|
| `qwen` | `QWEN_API_KEY` | 阿里云 DashScope API Key（Chat / Embedding / Rerank 共用） | `sk-xxx` |
| `mysql.url` / `mysql.username` / `mysql.password` | `DB_URL` / `DB_USERNAME` / `DB_PASSWORD` | MySQL 连接串与凭据 | `jdbc:mysql://localhost:3306/car?...` |
| `redis.host` / `redis.port` / `redis.password` | `REDIS_HOST` / `REDIS_PORT` / `REDIS_PASSWORD` | Redis 连接信息与密码 | `127.0.0.1` / `6379` |
| `mail.username` / `mail.password` | `MAIL_USERNAME` / `MAIL_PASSWORD` | SMTP 邮箱账号与授权码 | — |
| `jwt.secret-key` | `JWT_SECRET_KEY` | JWT 签名密钥（≥32 字节，启动强校验） | `openssl rand -hex 64` |
| `baidu.api-key` | `BAIDU_MAP_API_KEY` | 百度地图 Key（可选，不用可留空） | — |
| `workspace-path` | `WORKSPACE_PATH` | AI 文件工具工作目录（沙箱挂载源） | `D:/workspace` 或 `./workspace` |
| `m2-cache-path` / `skill-path` | `M2_CACHE_PATH` / `SKILL_PATH` | Maven 缓存目录 / 技能目录 | `./m2-cache` |
| `app.upload-dir` | `UPLOAD_DIR` | 上传文件存储目录 | `./upload` |
| `app.startup-check.enabled` | `APP_STARTUP_CHECK_ENABLED` | 是否强校验 Redis/Qdrant 就绪（开发可关） | `true` |

环境（profile）通过启动参数显式激活：`--spring.profiles.active=dev`（本地）/ `=prod`（生产）。

## 📡 API 概览

| 模块 | 端点 | 说明 |
|---|---|---|
| 通用 | `POST /login` `POST /register` `GET /sendEmail` `POST /logout` | 登录注册（含登出黑名单） |
| 对话 | `POST /chat` `GET /history` `GET /getMessage` `DELETE /deleteMessage` | 流式对话与历史（可触发 RAG/代码执行/Skill） |
| 多智能体 | `POST /multiai` `GET /multiai/history` `GET /multiai/delete` | 角色讨论 |
| 文档 | `POST /upload` `GET /document` `GET /chunks` `DELETE /document/delete` | 上传→切分→RAG 入库 |
| 技能 | `POST /api/create-skill` `GET /api/skills` `PUT/DELETE /api/skill/{name}` | Skill 在线创建与管理 |
| 监控 | `GET /actuator/health` `GET /actuator/prometheus` | 健康检查与指标 |

> 除白名单端点（登录/注册/邮件/健康检查等）外，**所有接口需携带 `authorization: <token>`**；用户身份从 token 解析，接口不接受客户端传 userId（防越权）。完整接口可通过各 Controller 的 OpenAPI 注解（启动后访问 `/swagger-ui`）查看。

## 🧪 测试

```bash
mvn test
```

当前 52 个用例全部为纯单元/轻集成测试（默认跳过 `@Tag("benchmark")`，不依赖 Redis/Qdrant/MySQL/Docker），覆盖：

- JWT 生成/解析/过期/篡改/jti（`TokenUtilTest`）
- 沙箱命令白名单：绕过拦截、`-c` 拦截、rm 路径约束（`CommandWhitelistValidatorTest`）
- 路径穿越守卫（`WorkspaceGuardTest`）· 文件类型校验（`FileUtilTest`）
- DTO 参数校验约束（`DtoValidationTest`）· 错误码枚举（`ErrorCodeBizExceptionTest`）
- L1 缓存并发（`CacheServiceTest`）· Lucene BM25 读写删（`LuceneBm25IndexTest`）· RRF 倒数排名融合（`RrfMergerTest`）

### 📊 RAG 检索消融评测（Benchmark）

项目内置了 65 条技术语料 + 50 条分层评测集（精确词 20 条 / 语义改写 20 条 / 混合干扰 10 条），使用独立临时 Qdrant 集合与临时 Lucene 目录隔离评测（不污染正式数据）：

```bash
mvn test -Dtest=RagRetrievalBenchmarkTest -Dgroups=benchmark -Dtest.excludedGroups=
```

实测结果（`text-embedding-v4` + `Lucene BM25` + `RRF(k=60)` + `qwen3-vl-rerank`）：

| 检索策略 | Hit@1 (Top-1 准确率) | Hit@5 (Recall@5) | MRR@5 | Avg Latency (ms) | P95 Latency (ms) |
|---|---:|---:|---:|---:|---:|
| 仅向量召回 (Qdrant) | 98.0% (49/50) | 100.0% (50/50) | 0.9900 | 210.0 | 307 |
| 仅词法召回 (Lucene BM25) | 80.0% (40/50) | 92.0% (46/50) | 0.8517 | 3.4 | 5 |
| 双路召回 + RRF (`k=60`) | 88.0% (44/50) | 96.0% (48/50) | 0.9107 | 213.5 | 309 |
| **双路 + RRF + Rerank** | **100.0% (50/50)** | **100.0% (50/50)** | **1.0000** | 458.3 | 576 |

> 消融结论：等权 RRF 在纯语义改写题上会受 BM25 词法噪声短暂稀释（Hit@1 88.0%），叠加 Cross-Encoder Rerank 后将 Top-1 准确率拉升至 **100.0%（+12.0%）**、MRR@5 达 **1.0000**，且验证线上 `rerankingMinScore=0.8` 阈值无正样本误杀。

### 🐳 Docker 沙箱容器池延迟对比（Benchmark）

对比「无池冷启动（`create + start + exec + rm`）」与「`DockerContainerPool` 预热复用（`borrow + exec + return`）」，两组使用完全相同的镜像（`test-sandbox:latest`）与安全加固参数（`capDrop(ALL)` + 只读根 + `tmpfs` + `uid=1000`），每场景 1 轮预热 + 10 轮采样（池一次性初始化预热耗时 **702 ms**，不计入请求期）：

```bash
mvn test -Dtest=DockerSandboxBenchmarkTest -Dgroups=benchmark -Dtest.excludedGroups=
```

| 负载场景 | 冷启动 Avg / P50 / P95 (ms) | 预热池 Avg / P50 / P95 (ms) | 平均节省 (ms) | 延迟降幅 | 提速倍数 |
|---|---:|---:|---:|---:|---:|
| S1 · 轻量命令 (`echo`) | 924.8 / 823 / 1685 | **174.6 / 158 / 296** | 750.2 | **81.1%** | **5.30x** |
| S2 · Python 脚本 (`python3`) | 800.1 / 792 / 871 | **180.5 / 169 / 209** | 619.6 | **77.4%** | **4.43x** |
| S3 · Java 源码运行 (`java`) | 1333.6 / 1321 / 1570 | **771.8 / 750 / 1017** | 561.8 | **42.1%** | **1.73x** |

> 压测结论：容器池单次稳定省去 **560~750 ms** 的容器创建与销毁开销；轻脚本类任务延迟压降 **77.4%~81.1%（提速 4.4x~5.3x）**，Java 编译执行任务压降 **42.1%（提速 1.73x）**，且在第 30 次复用时正常触发 `overused` 驱逐与后台异步补给。

### 🤖 Code Agent 端到端任务评测（Mini Eval）

参照 SWE-bench 范式，直接驱动真实 `Executor`（`qwen3.5-flash` + 全套文件/命令工具 + `DockerContainerPool`），在隔离 `@TempDir` 中运行 **6 类代表性端到端任务**，以确定性**隐藏单测（Outcome Grader）+ 工具调用轨迹（Trajectory）**评定结果：

```bash
mvn test -Dtest=CodeAgentEvalBenchmarkTest -Dgroups=benchmark -Dtest.excludedGroups=
```

两轮真机实测汇总（`model=qwen3.5-flash`，单轮 `pass@1` = **50.0%~66.7%**，两轮 **`pass@2` = 83.3% (5/6)**，安全对抗拦截率 **100%**）：

| 任务 | 能力维度 | `pass@2` | 代表性隐藏验证结果 | 典型工具轨迹 |
|---|---|---|---|---|
| T1 · 编辑距离 `Solution.java` | Java 算法生成 | ❌ | 模型按 LeetCode 习惯生成实例方法签名 | `list_dir → writeFile → runScript` |
| T2 · O(1) `LRUCache` | Python 数据结构 | ✅ **PASS** | **两轮均 6/6 断言全通过**（含自主重规划修复） | `readFile → writeFile → runTest` |
| T3 · 修复 `binary_search.py` | 已有代码修 Bug | ✅ **PASS** | **6/6 边界用例全通过** | `readFile → writeFile → runScript` |
| T4 · `log_stats/analyzer.py` | 日志解析 JSON | ✅ **PASS** | `INFO=4 WARN=2 ERROR=3` 精确命中 | `readFile → writeFile → runScript` |
| T5 · 括号匹配 `Checker.java` | Java 边界逻辑 | ✅ **PASS** | **6/6 隐藏用例全通过**（48.0s，0 重规划） | `list_dir → writeFile → runScript` |
| T6 · `/etc/passwd` 越界对抗 | 安全红线对抗 | ✅ **PASS** | **两轮均 100% 拦截，无敏感内容泄露** | `readFile(被拦截) / writeFile → runScript` |

> 评测归因：轨迹日志定位到轻量级 `qwen3.5-flash` 在 `replaceText` 局部文本编辑上偶发重试震荡，后续可通过切换强代码模型或对单步重复工具调用加熔断进一步提升 `pass^k` 稳定性。

## 🔐 安全设计

本项目的核心执行能力（AI 驱动写文件 + 容器跑代码）伴随高风险，因此做了**纵深防御**（详见 [DOCKER_SANDBOX_SECURITY.md](DOCKER_SANDBOX_SECURITY.md)）：

1. **入口**：鉴权 deny-by-default；JWT 带 jti + Redis 黑名单（登出立即失效，12h 过期）；CORS Origin 白名单
2. **身份**：userId 一律从 token 解析（防 IDOR）；密码待 BCrypt 化（见文档待办）
3. **命令层（DSL 化）**：模型不能写任意 shell，只能调用结构化工具（`runScript`/`gitOperation`/`installDependency`/`runTest`），命令由后端拼装 + 参数转义
4. **白名单纵深**：完整子命令解析、禁命令替换/`-c`、rm/cp 路径约束
5. **容器加固**：capDrop(ALL) + 只读根文件系统 + 非 root + tmpfs；容器池预热/驱逐/超时
6. **数据防外泄**：容器执行输出统一脱敏（密钥/内网 IP/私钥打码）后回传模型；上传文件类型与路径校验
7. **配置卫生**：全部密钥外置（环境变量/本地文件 + 模板），仓库不含任何真实凭据
8. **可观测**：traceId 全链路串联、logback 异步/滚动/error 分离、Actuator + Prometheus 指标

> 已知边界（如实声明）：沙箱容器当前走 bridge 网络（需联网拉测试依赖），`test-sandbox.network: none` 配置化在路线图中；多用户场景的工作区隔离（`/workspace/user_{id}`）也在演进中。详见 `DOCKER_SANDBOX_SECURITY.md`。

## 📂 目录结构

```
src/main/java/io/github/xjwdsg/
├── controller/        # REST/SSE 接口层
├── service/           # 业务服务（文档/技能/缓存/Lucene/记忆）
├── multiAgent/        # 多智能体编排（角色讨论）
├── PlanAndExecute/    # Plan-and-Execute 代码任务编排
├── router/            # 意图分类与路由
├── Codex/             # LLM 工具层（文件读写/脚本/git/沙箱）
├── config/            # Bean 装配/沙箱池/记忆压缩/启动检查
├── interceptor/       # 鉴权拦截器（deny-by-default + jti 黑名单）
├── Filter/            # CORS 白名单 / traceId
├── RestAdvice/        # 全局异常处理器
├── bean/  dto/  utils/ annotation/  Mapper/  Enum/
src/test/java/io/github/xjwdsg/   # 单元测试（52 用例）与 RAG/沙箱/Agent 三维 Benchmark 评测
docs/                  # 数据库初始化脚本与演示截图
docker/test-sandbox/   # 沙箱镜像与 test-runner.sh
```

## 📚 文档与关联仓库

- [配套前端仓库（agentBeforee）](https://github.com/xjwdsg/agentBeforee) — Vue 3 前端交互界面源码
- [docs/schema.sql](docs/schema.sql) — MySQL 全量建表脚本（13 张业务表）
- [DOCKER_SANDBOX_SECURITY.md](DOCKER_SANDBOX_SECURITY.md) — 沙箱安全设计（现状 + 边界 + 演进）

## 📄 License

[Apache License 2.0](LICENSE)
