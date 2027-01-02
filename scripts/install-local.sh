#!/usr/bin/env sh
# 从本地源码仓将 qualityos-boot 构建产物安装/热更新为全局 qos-agent / qos 命令（macOS / Linux）
set -eu

REPO_ROOT="$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)"
INSTALL_HOME="${QUALITYOS_HOME:-$HOME/.qualityos-cli}"
BIN_DIR="$INSTALL_HOME/bin"
LIB_DIR="$INSTALL_HOME/lib"
RELEASES_DIR="$LIB_DIR/releases"
mkdir -p "$BIN_DIR" "$RELEASES_DIR"

JAR="$(ls -t "$REPO_ROOT"/qualityos-boot/target/qualityos-boot-*.jar 2>/dev/null | grep -v -- '-sources\.jar$' | grep -v -- '-javadoc\.jar$' | head -n 1 || true)"
if [ -z "$JAR" ]; then
  echo "[QualityOS] 未找到 qualityos-boot-*.jar，请先运行 mvn -B package -DskipTests" >&2
  exit 1
fi

JAR_NAME="$(basename "$JAR")"
cp -f "$JAR" "$RELEASES_DIR/$JAR_NAME"
printf 'releases/%s\n' "$JAR_NAME" > "$LIB_DIR/current.txt"

cat > "$BIN_DIR/qos-agent" <<'EOF'
#!/usr/bin/env sh
set -eu
SCRIPT_DIR="$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)"
QOS_HOME="$(CDPATH= cd -- "$SCRIPT_DIR/.." && pwd)"
if [ -x "$QOS_HOME/runtime/bin/java" ]; then
  JAVA_BIN="$QOS_HOME/runtime/bin/java"
elif [ -n "${JAVA_HOME:-}" ] && [ -x "$JAVA_HOME/bin/java" ]; then
  JAVA_BIN="$JAVA_HOME/bin/java"
else
  JAVA_BIN="java"
fi
JAR_REL="qualityos-boot.jar"
if [ -f "$QOS_HOME/lib/current.txt" ]; then
  JAR_REL="$(tr -d '\r\n' < "$QOS_HOME/lib/current.txt")"
fi
exec "$JAVA_BIN" -jar "$QOS_HOME/lib/$JAR_REL" "$@"
EOF

chmod +x "$BIN_DIR/qos-agent"
ln -sf "$BIN_DIR/qos-agent" "$BIN_DIR/qos"
echo "[QualityOS] 本地安装完成：$RELEASES_DIR/$JAR_NAME"
echo "[QualityOS] 命令入口：$BIN_DIR/qos-agent （短别名：qos）"
