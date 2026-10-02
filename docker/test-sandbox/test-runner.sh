#!/bin/sh
# 多语言测试统一入口：按项目结构自动识别构建类型并执行测试
# 用法: test-runner.sh <projectPath> <type|auto> [extraArgs...]
set -e

PROJECT_PATH="${1:-.}"
TYPE="${2:-auto}"
shift 2 2>/dev/null || true
EXTRA_ARGS="$*"

# HOME 指到挂载的 /workspace 下，保证 mvn/gradle/npm/go 的缓存与配置可写（根文件系统只读）
export HOME=/workspace/.home
mkdir -p "$HOME"
export GOPATH="$HOME/go"

# 进入项目目录
if [ -n "$PROJECT_PATH" ] && [ "$PROJECT_PATH" != "." ]; then
  cd "/workspace/$PROJECT_PATH" || { echo "ERROR: 无法进入项目路径: $PROJECT_PATH"; exit 2; }
else
  cd /workspace || { echo "ERROR: 无法进入 /workspace"; exit 2; }
fi

detect() {
  [ -f pom.xml ]        && echo maven   && return
  [ -f build.gradle ]   && echo gradle  && return
  [ -f package.json ]   && echo node    && return
  [ -f go.mod ]         && echo go      && return
  [ -f requirements.txt ] && echo python && return
  [ -f pytest.ini ]     && echo python  && return
  [ -f pyproject.toml ] && echo python  && return
  [ -f CMakeLists.txt ] && echo cpp     && return
  # 纯 Java 源码目录（无 pom.xml/build.gradle 等构建文件）：按 java 处理
  [ "$(find . -maxdepth 1 -name '*.java' | wc -l)" -gt 0 ] && echo java && return
  echo unknown
}

[ "$TYPE" = "auto" ] && TYPE="$(detect)"
echo "==> 构建类型: $TYPE"
echo "==> 项目路径: /workspace/$PROJECT_PATH"
echo "==> 附加参数: $EXTRA_ARGS"

mkdir -p /workspace/reports

case "$TYPE" in
  maven)
    mvn -B -Dmaven.repo.local=/m2 \
        -DargLine="-Xmx2g" \
        test "$EXTRA_ARGS"
    [ -d target/surefire-reports ] && cp -r target/surefire-reports /workspace/reports/ 2>/dev/null || true
    ;;
  gradle)
    gradle test --no-daemon "$EXTRA_ARGS"
    [ -d build/reports/tests ] && cp -r build/reports/tests /workspace/reports/ 2>/dev/null || true
    ;;
  python)
    python3 -m pytest -q --junitxml=/workspace/reports/pytest.xml "$EXTRA_ARGS"
    ;;
  node)
    npm config set cache "$HOME/.npm" >/dev/null 2>&1 || true
    npm install --no-audit --no-fund >/dev/null 2>&1 || true
    npm test -- --reporter junit --reporter-options output=/workspace/reports/junit.xml "$EXTRA_ARGS"
    ;;
  go)
    go test ./... "$EXTRA_ARGS"
    ;;
  cpp)
    mkdir -p build && cd build && cmake .. && make && ctest --output-on-failure
    ;;
  java)
    # Java 源码编译运行：支持单个/多个 .java 文件（无 pom.xml 的裸源码）
    # 先 javac 全量编译校验（抓编译错误），再尝试运行含 main 的类
    SRC_FILES=$(find . -type f -name '*.java')
    if [ -z "$SRC_FILES" ]; then
      echo "ERROR: 未找到 .java 文件"
      exit 1
    fi
    rm -rf /workspace/classes && mkdir -p /workspace/classes
    echo "==> 编译: javac -d /workspace/classes $SRC_FILES"
    javac -encoding UTF-8 -d /workspace/classes $SRC_FILES
    MAIN_CLASS=""
    for f in $SRC_FILES; do
      if grep -q 'public[[:space:]]\+static[[:space:]]\+void[[:space:]]\+main' "$f"; then
        MAIN_CLASS=$(basename "$f" .java)
        break
      fi
    done
    if [ -n "$MAIN_CLASS" ]; then
      echo "==> 运行: java -cp /workspace/classes $MAIN_CLASS $EXTRA_ARGS"
      java -cp /workspace/classes "$MAIN_CLASS" $EXTRA_ARGS
    else
      echo "==> 编译成功，但未找到含 main 方法的类（仅完成编译校验）。"
    fi
    ;;
  *)
    echo "ERROR: 无法识别的项目类型（未找到 pom.xml / build.gradle / package.json / go.mod / requirements.txt / CMakeLists.txt / .java 文件）"
    exit 1
    ;;
esac

echo "==> 测试执行完成，报告目录: /workspace/reports"
