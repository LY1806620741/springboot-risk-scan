#!/bin/bash
set -euo pipefail

echo "=== Running Headless Plugin Load Test ==="

IDEA_HOME="${IDEA_HOME:-$HOME/idea}"
SANDBOX_DIR="${SANDBOX_DIR:-$HOME/idea-sandbox}"
PLUGIN_PATH="${PLUGIN_PATH:-$(pwd)/concurrency-analyzer}"
DISPLAY="${DISPLAY:-:99}"
TIMEOUT_SECONDS="${TIMEOUT_SECONDS:-180}"

LOG_FILE="$SANDBOX_DIR/log/idea.log"
mkdir -p "$(dirname "$LOG_FILE")"

IDEA_BIN="$IDEA_HOME/bin/idea.sh"
if [ ! -f "$IDEA_BIN" ]; then
    IDEA_BIN="$IDEA_HOME/bin/idea"
fi

if [ ! -f "$IDEA_BIN" ]; then
    echo "ERROR: IDEA binary not found at $IDEA_HOME/bin/"
    ls "$IDEA_HOME/bin/" 2>/dev/null || true
    exit 1
fi

echo "Using IDEA binary: $IDEA_BIN"

export DISPLAY

# Step 1: 验证 LivePlugin 已正确安装
echo ""
echo "--- Step 1: Verify LivePlugin installation ---"
LIVEPLUGIN_DIR=$(find "$IDEA_HOME/plugins" -maxdepth 2 -iname "*live*plugin*" -o -iname "LivePlugin" 2>/dev/null | head -1)
if [ -z "$LIVEPLUGIN_DIR" ]; then
    echo "❌ LivePlugin not found in $IDEA_HOME/plugins/"
    ls "$IDEA_HOME/plugins/" 2>/dev/null | head -30 || true
    exit 1
fi
echo "✅ LivePlugin found at: $LIVEPLUGIN_DIR"

# Step 2: 验证插件文件已正确部署到 sandbox
echo ""
echo "--- Step 2: Verify plugin files in sandbox ---"
LIVE_PLUGINS_DIR="$SANDBOX_DIR/config/live-plugins"
TARGET_PLUGIN_DIR="$LIVE_PLUGINS_DIR/concurrency-analyzer"

if [ ! -d "$LIVE_PLUGINS_DIR" ]; then
    echo "⚠️  live-plugins dir not found, creating and copying plugin..."
    mkdir -p "$LIVE_PLUGINS_DIR"
fi

if [ ! -f "$TARGET_PLUGIN_DIR/plugin.kts" ]; then
    echo "⚠️  concurrency-analyzer not found in sandbox, copying from $PLUGIN_PATH"
    mkdir -p "$TARGET_PLUGIN_DIR"
    cp -r "$PLUGIN_PATH"/* "$TARGET_PLUGIN_DIR/"
fi

echo "✅ Plugin files in sandbox:"
ls -la "$TARGET_PLUGIN_DIR/"

# Step 3: 验证 plugin.kts 语法完整性（基本检查）
echo ""
echo "--- Step 3: Basic plugin.kts sanity check ---"
if [ ! -f "$TARGET_PLUGIN_DIR/plugin.kts" ]; then
    echo "❌ plugin.kts not found in $TARGET_PLUGIN_DIR"
    exit 1
fi

PLUGIN_KTS_SIZE=$(wc -c < "$TARGET_PLUGIN_DIR/plugin.kts")
echo "plugin.kts size: ${PLUGIN_KTS_SIZE} bytes"

# 检查必要的关键 import 是否存在（防止文件损坏）
REQUIRED_PATTERNS=("import com.intellij.openapi.action" "fun ")
for pattern in "${REQUIRED_PATTERNS[@]}"; do
    if ! grep -q "$pattern" "$TARGET_PLUGIN_DIR/plugin.kts"; then
        echo "❌ plugin.kts missing expected pattern: $pattern"
        exit 1
    fi
done
echo "✅ plugin.kts structure looks valid"

# Step 4: 启动 IDEA 验证 LivePlugin 本身能被加载（不验证具体插件，那是 integration test 的事）
echo ""
echo "--- Step 4: Start IDEA and verify LivePlugin loads ---"

START_TIME=$(date +%s)

"$IDEA_BIN" \
    -Didea.config.path="$SANDBOX_DIR/config" \
    -Didea.system.path="$SANDBOX_DIR/system" \
    -Didea.plugins.path="$SANDBOX_DIR/plugins" \
    -Didea.log.path="$SANDBOX_DIR/log" \
    -Djava.awt.headless=false \
    -Didea.trust.all.projects=true \
    -Dliveplugin.runAllPluginsOnStartup=true \
    &

IDEA_PID=$!
echo "IDEA started with PID: $IDEA_PID"

# 等待日志文件出现
echo "Waiting for IDEA log file to appear..."
LOG_WAIT_START=$(date +%s)
while [ ! -f "$LOG_FILE" ] && [ $(( $(date +%s) - LOG_WAIT_START )) -lt 60 ]; do
    sleep 2
done
if [ -f "$LOG_FILE" ]; then
    echo "✅ Log file found at $LOG_FILE"
else
    echo "⚠️  Log file not found after 60s, continuing anyway"
fi

LIVEPLUGIN_LOADED=false
FATAL_ERROR=false

while [ $(( $(date +%s) - START_TIME )) -lt $TIMEOUT_SECONDS ]; do
    if [ -f "$LOG_FILE" ]; then
        # LivePlugin 加载成功的标志：idea.log 中出现 LivePlugin 相关加载日志
        # 包括：出现在 plugins 列表、插件初始化、组件创建等
        if grep -qi "LivePlugin" "$LOG_FILE" 2>/dev/null; then
            if grep -qi "LivePlugin.*loaded\|loaded.*LivePlugin\|LivePlugin.*init\|LivePlugin.*start\|LivePlugin.*component\|LivePlugin.*initialized" "$LOG_FILE" 2>/dev/null; then
                echo "✅ LivePlugin loaded by IDEA"
                LIVEPLUGIN_LOADED=true
                break
            fi
            # 如果只在 loaded plugins 列表里出现，也算成功
            if grep "Loaded.*plugins" "$LOG_FILE" 2>/dev/null | grep -qi "LivePlugin"; then
                echo "✅ LivePlugin in loaded plugins list"
                LIVEPLUGIN_LOADED=true
                break
            fi
        fi
        # 检测 IDEA 致命错误
        if grep -qi "Fatal error initializing\|java.lang.OutOfMemoryError\|java.lang.StackOverflowError\|Start Failed" "$LOG_FILE" 2>/dev/null; then
            echo "❌ IDEA fatal error detected"
            FATAL_ERROR=true
            break
        fi
        # 检测 LivePlugin 加载失败
        if grep -qi "LivePlugin.*failed\|failed.*LivePlugin\|cannot load.*LivePlugin" "$LOG_FILE" 2>/dev/null; then
            echo "❌ LivePlugin failed to load"
            FATAL_ERROR=true
            break
        fi
    fi

    # 检查进程是否还活着
    if ! kill -0 "$IDEA_PID" 2>/dev/null; then
        echo "❌ IDEA process died unexpectedly"
        FATAL_ERROR=true
        break
    fi

    sleep 5
    ELAPSED=$(( $(date +%s) - START_TIME ))
    if [ $(( ELAPSED % 30 )) -eq 0 ]; then
        echo "  ... still waiting (${ELAPSED}s elapsed)"
    fi
done

echo ""
echo "=== IDEA log snippet (last 80 lines) ==="
if [ -f "$LOG_FILE" ]; then
    tail -80 "$LOG_FILE"
else
    echo "Log file not found: $LOG_FILE"
fi

echo ""
echo "=== LivePlugin-related log lines ==="
if [ -f "$LOG_FILE" ]; then
    grep -i "liveplugin\|live-plugin\|live_plugin" "$LOG_FILE" || echo "(no LivePlugin log lines found)"
fi

echo ""
echo "=== Loaded plugins list from log ==="
if [ -f "$LOG_FILE" ]; then
    grep -i "Loaded.*plugins" "$LOG_FILE" | head -3 | tr ',' '\n' | grep -i live || echo "(LivePlugin not found in loaded plugins list)"
fi

echo ""
echo "=== Cleanup ==="
kill $IDEA_PID 2>/dev/null || true
sleep 2
pkill -f "idea" 2>/dev/null || true
sleep 2

if [ "$LIVEPLUGIN_LOADED" = true ]; then
    echo ""
    echo "=============================================="
    echo "✅ Headless plugin load test PASSED"
    echo "   - LivePlugin installed and loadable"
    echo "   - concurrency-analyzer plugin files deployed"
    echo "   - plugin.kts structure valid"
    echo "=============================================="
    exit 0
elif [ "$FATAL_ERROR" = true ]; then
    echo ""
    echo "=============================================="
    echo "❌ Headless plugin load test FAILED"
    echo "   See idea.log above for details"
    echo "=============================================="
    exit 1
else
    echo ""
    echo "=============================================="
    echo "⚠️  Headless plugin load test TIMEOUT"
    echo "   LivePlugin load not confirmed within ${TIMEOUT_SECONDS}s"
    echo "   Check the idea.log artifact for details"
    echo "=============================================="
    exit 1
fi
