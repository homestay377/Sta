#!/bin/sh
# ---------------------------------------------------------------------------
# StockDesk 精简版 Gradle 启动脚本
#
# 行为：
#   1. 定位工程根目录（本脚本所在目录）。
#   2. 若 JAVA_HOME 未设置，尝试用 `java` 反推。
#   3. 若 gradle/wrapper/gradle-wrapper.jar 存在，直接拉起官方 GradleWrapperMain。
#   4. 若 wrapper jar 缺失，但系统里有 gradle，则自动执行
#        gradle wrapper --gradle-version 8.7
#      生成 wrapper（jar + 脚本 + properties），然后再拉起。
#   5. 两者都没有时，打印补救命令并以 1 退出。
# ---------------------------------------------------------------------------

set -e

APP_HOME=$(cd "$(dirname "$0")" && pwd)
WRAPPER_JAR="$APP_HOME/gradle/wrapper/gradle-wrapper.jar"
WRAPPER_PROPS="$APP_HOME/gradle/wrapper/gradle-wrapper.properties"
GRADLE_VERSION="8.7"

# ---- JDK 探测 ------------------------------------------------------------
if [ -n "$JAVA_HOME" ] && [ -x "$JAVA_HOME/bin/java" ]; then
    JAVACMD="$JAVA_HOME/bin/java"
elif command -v java >/dev/null 2>&1; then
    JAVACMD=$(command -v java)
    JAVA_HOME=$(dirname "$(dirname "$(readlink -f "$JAVACMD" 2>/dev/null || echo "$JAVACMD")")")
    export JAVA_HOME
else
    echo "错误：未找到 java。请安装 JDK 17 并设置 JAVA_HOME。" >&2
    echo "  macOS:  brew install openjdk@17" >&2
    echo "  Linux:  sudo apt install openjdk-17-jdk" >&2
    exit 1
fi

# ---- 启动参数 ------------------------------------------------------------
DEFAULT_JVM_OPTS="-Xmx2048m -Dfile.encoding=UTF-8"
JAVA_OPTS="${JAVA_OPTS:-$DEFAULT_JVM_OPTS}"
GRADLE_OPTS="${GRADLE_OPTS:-}"

# 官方 wrapper 需要的系统属性
APP_BASE_NAME=$(basename "$0")

if [ -f "$APP_HOME/gradle.properties" ]; then
    # 把 gradle.properties 里的 org.gradle.jvmargs 也带上，避免 daemon 内存过小
    PROPS_JVM=$(sed -n 's/^org\.gradle\.jvmargs=//p' "$APP_HOME/gradle.properties" | head -n 1)
    if [ -n "$PROPS_JVM" ]; then
        JAVA_OPTS="$JAVA_OPTS $PROPS_JVM"
    fi
fi

# ---- wrapper 缺失时的自动补全 --------------------------------------------
if [ ! -f "$WRAPPER_JAR" ]; then
    echo "gradle/wrapper/gradle-wrapper.jar 不存在，尝试自动生成……" >&2
    if command -v gradle >/dev/null 2>&1; then
        ( cd "$APP_HOME" && gradle wrapper --gradle-version "$GRADLE_VERSION" --distribution-type bin )
        echo "wrapper 已生成。" >&2
    else
        cat >&2 <<'EOF'
错误：wrapper jar 缺失，且系统里没有 gradle。

请在工程根目录执行下面任意一条，生成 gradle/wrapper/gradle-wrapper.jar：

  # 方式一：本机已装 Gradle 8.x
  gradle wrapper --gradle-version 8.7 --distribution-type bin

  # 方式二：先装 Gradle 再生成（macOS）
  brew install gradle && gradle wrapper --gradle-version 8.7

  # 方式三：直接从官方仓库拉取 wrapper 文件
  curl -L -o gradle/wrapper/gradle-wrapper.jar \
    https://raw.githubusercontent.com/gradle/gradle/v8.7.0/gradle/wrapper/gradle-wrapper.jar

生成后本脚本即可正常使用；其余工程文件已齐全，无需改动。
EOF
        exit 1
    fi
fi

# ---- 拉起 ----------------------------------------------------------------
if [ ! -f "$WRAPPER_JAR" ]; then
    echo "错误：wrapper jar 仍未就绪，请按上面的提示手工生成。" >&2
    exit 1
fi

exec "$JAVACMD" \
    $JAVA_OPTS \
    $GRADLE_OPTS \
    -Dorg.gradle.appname="$APP_BASE_NAME" \
    -Dorg.gradle.wrapper.properties="$WRAPPER_PROPS" \
    -classpath "$WRAPPER_JAR" \
    org.gradle.wrapper.GradleWrapperMain "$@"