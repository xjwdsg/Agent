# 多语言测试沙箱镜像
# 基础：Maven + Temurin JDK 21（Ubuntu jammy，自带 mvn + curl）
# 构建：docker build -f docker/test-sandbox/Dockerfile -t test-sandbox:latest docker/test-sandbox
FROM maven:3.9-eclipse-temurin-21-jammy

ARG GRADLE_VERSION=8.10.2
ARG NODE_VERSION=20.18.0
# Go 版本按需调整
ARG GO_VERSION=1.22.12

# 固定 uid 1000 与宿主挂载目录权限对齐
RUN useradd -m -u 1000 sandbox \
 && mkdir -p /workspace /m2 \
 && chown -R sandbox:sandbox /workspace /m2

# Gradle（腾讯云镜像，国内速度快；镜像无 unzip，用 JDK 自带 jar 解压）
RUN curl -fsSL -o /tmp/gradle.zip \
      https://mirrors.cloud.tencent.com/gradle/gradle-${GRADLE_VERSION}-bin.zip \
 && mkdir -p /opt/gradle && cd /opt/gradle \
 && jar xf /tmp/gradle.zip \
 && ln -s /opt/gradle/gradle-${GRADLE_VERSION}/bin/gradle /usr/local/bin/gradle \
 && rm /tmp/gradle.zip

# jar 解压不保留 Unix 执行位，补齐 gradle 可执行权限
RUN chmod +x /opt/gradle/gradle-${GRADLE_VERSION}/bin/gradle

# Python3 + pytest（pip 走清华源；顺带安装解压工具 xz-utils/gzip，供 Node/Go 解压）
RUN apt-get update && apt-get install -y --no-install-recommends python3 python3-pip xz-utils gzip \
 && python3 -m pip install --no-cache-dir -i https://pypi.tuna.tsinghua.edu.cn/simple pytest \
 && rm -rf /var/lib/apt/lists/*

# Node.js（淘宝 npmmirror 镜像，免 nodesource）
RUN curl -fsSL -o /tmp/node.tar.xz \
      https://npmmirror.com/mirrors/node/v${NODE_VERSION}/node-v${NODE_VERSION}-linux-x64.tar.xz \
 && tar -C /usr/local -xJf /tmp/node.tar.xz --strip-components=1 \
 && rm /tmp/node.tar.xz

# Go（阿里云镜像）
RUN curl -fsSL -o /tmp/go.tgz https://mirrors.aliyun.com/golang/go${GO_VERSION}.linux-amd64.tar.gz \
 && tar -C /usr/local -xzf /tmp/go.tgz \
 && ln -s /usr/local/go/bin/go /usr/local/bin/go \
 && rm /tmp/go.tgz

# C/C++ / Git / 基础工具
RUN apt-get update && apt-get install -y --no-install-recommends \
        gcc g++ make cmake git ca-certificates \
 && rm -rf /var/lib/apt/lists/*

# 统一测试入口（脚本见 test-runner.sh）
COPY test-runner.sh /usr/local/bin/test-runner.sh
RUN chmod +x /usr/local/bin/test-runner.sh

# 默认非 root 运行
USER sandbox
WORKDIR /workspace
CMD ["tail", "-f", "/dev/null"]
