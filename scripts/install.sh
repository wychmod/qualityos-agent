#!/usr/bin/env sh
# QualityOS CLI (qos-agent / qos) 一键安装脚本（macOS / Linux）
# 用法: curl -fsSL https://raw.githubusercontent.com/wychmod/qualityos-agent/main/scripts/install.sh | sh
set -eu

REPO="${QUALITYOS_UPDATE_REPO:-wychmod/qualityos-agent}"
CHANNEL="${QUALITYOS_CHANNEL:-stable}"
VERSION="${QUALITYOS_VERSION:-}"
INSTALL_HOME="${QUALITYOS_HOME:-$HOME/.qualityos-cli}"

BIN_DIR="$INSTALL_HOME/bin"
LIB_DIR="$INSTALL_HOME/lib"
RELEASES_DIR="$LIB_DIR/releases"
mkdir -p "$BIN_DIR" "$RELEASES_DIR"

if [ -n "$VERSION" ]; then
  case "$VERSION" in v*) TAG="$VERSION" ;; *) TAG="v$VERSION" ;; esac
  API_URL="https://api.github.com/repos/$REPO/releases/tags/$TAG"
else
  API_URL="https://api.github.com/repos/$REPO/releases/latest"
fi

echo "[QualityOS] 正在获取发行版元数据: $API_URL"
TMP_DIR="$(mktemp -d)"
trap 'rm -rf "$TMP_DIR"' EXIT

curl -fsSL -H "Accept: application/vnd.github+json" -H "User-Agent: qualityos-installer" "$API_URL" -o "$TMP_DIR/release.json"

TAG="$(sed -n 's/.*"tag_name"[[:space:]]*:[[:space:]]*"\([^"]*\)".*/\1/p' "$TMP_DIR/release.json" | head -n 1)"
CLEAN_VERSION="$(printf '%s' "$TAG" | sed 's/^[vV]//')"
if [ -z "$CLEAN_VERSION" ]; then
  echo "[QualityOS] 无法解析最新版本号" >&2
  exit 1
fi

JAR_URL="$(grep -o '"browser_download_url"[[:space:]]*:[[:space:]]*"[^"]*qualityos-boot-[^"]*\.jar"' "$TMP_DIR/release.json" | head -n 1 | sed 's/.*"browser_download_url"[[:space:]]*:[[:space:]]*"\([^"]*\)".*/\1/')"
SUMS_URL="$(grep -o '"browser_download_url"[[:space:]]*:[[:space:]]*"[^"]*SHA256SUMS"' "$TMP_DIR/release.json" | head -n 1 | sed 's/.*"browser_download_url"[[:space:]]*:[[:space:]]*"\([^"]*\)".*/\1/')"

if [ -z "$JAR_URL" ] || [ -z "$SUMS_URL" ]; then
  echo "[QualityOS] Release $TAG 缺少 JAR 或 SHA256SUMS 资产" >&2
  exit 1
fi

JAR_NAME="$(basename "$JAR_URL")"
curl -fsSL "$SUMS_URL" -o "$TMP_DIR/SHA256SUMS"
curl -fsSL "$JAR_URL" -o "$TMP_DIR/$JAR_NAME"

EXPECTED_SHA="$(awk -v f="$JAR_NAME" '$2==f || $2=="*"f {print tolower($1); exit}' "$TMP_DIR/SHA256SUMS")"
if command -v sha256sum >/dev/null 2>&1; then
  ACTUAL_SHA="$(sha256sum "$TMP_DIR/$JAR_NAME" | awk '{print tolower($1)}')"
else
  ACTUAL_SHA="$(shasum -a 256 "$TMP_DIR/$JAR_NAME" | awk '{print tolower($1)}')"
fi

if [ -z "$EXPECTED_SHA" ] || [ "$EXPECTED_SHA" != "$ACTUAL_SHA" ]; then
  echo "[QualityOS] SHA-256 校验失败（期望 $EXPECTED_SHA，实际 $ACTUAL_SHA）" >&2
  exit 1
fi

TARGET_JAR="$RELEASES_DIR/qualityos-boot-$CLEAN_VERSION.jar"
mv -f "$TMP_DIR/$JAR_NAME" "$TARGET_JAR"
POINTER_REL="releases/qualityos-boot-$CLEAN_VERSION.jar"
printf '%s\n' "$POINTER_REL" > "$LIB_DIR/current.txt"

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

echo "[QualityOS] 安装成功！版本: $CLEAN_VERSION"
case ":$PATH:" in
  *":$BIN_DIR:"*) ;;
  *) echo "[QualityOS] 请将以下行加入 ~/.zshrc 或 ~/.bashrc：export PATH=\"$BIN_DIR:\$PATH\"" ;;
esac
"$BIN_DIR/qos-agent" --version
