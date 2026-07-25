#!/bin/bash
set -euo pipefail

echo "=== Running Headless Plugin Load Test ==="

IDEA_HOME="${IDEA_HOME:-$HOME/idea}"
SANDBOX_DIR="${SANDBOX_DIR:-$HOME/idea-sandbox}"
DISPLAY="${DISPLAY:-:99}"
TIMEOUT_SECONDS="${TIMEOUT_SECONDS:-120}"

LOG_FILE="$SANDBOX_DIR/log/idea.log"
mkdir -p "$(dirname "$LOG_FILE")"

echo "Starting IDEA in headless mode for plugin load verification..."

IDEA_BIN="$IDEA_HOME/bin/idea.sh"
if [ ! -f "$IDEA_BIN" ]; then
    echo "ERROR: IDEA binary not found at $IDEA_BIN"
    ls "$IDEA_HOME/bin/" 2>/dev/null || true
    exit 1
fi

echo "Using IDEA binary: $IDEA_BIN"

export DISPLAY

START_TIME=$(date +%s)

# 启动 IDEA（无项目，仅测试插件加载）
"$IDEA_BIN" \
    -Didea.config.path="$SANDBOX_DIR/config" \
    -Didea.system.path="$SANDBOX_DIR/system" \
    -Didea.plugins.path="$SANDBOX_DIR/plugins" \
    -Didea.log.path="$SANDBOX_DIR/log" \
    -Djava.awt.headless=false \
    &

IDEA_PID=$!
echo "IDEA started with PID: $IDEA_PID"

echo "Waiting for IDEA to start and load plugin..."
LOADED=false
ERROR_OCCURRED=false
while [ $(( $(date +%s) - START_TIME )) -lt $TIMEOUT_SECONDS ]; do
    if [ -f "$LOG_FILE" ]; then
        # 检测 LivePlugin 加载了 concurrency-analyzer 插件
        if grep -q "concurrency-analyzer" "$LOG_FILE" 2>/dev/null && \
           grep -qi "LivePlugin\|live-plugin\|live_plugin" "$LOG_FILE" 2>/dev/null; then
            echo "✅ LivePlugin loaded concurrency-analyzer plugin!"
            LOADED=true
            break
        fi
        # 检测插件加载错误
        if grep -qi "Loading plugin.*failed\|cannot load.*plugin\|plugin.*error.*concurrency" "$LOG_FILE" 2>/dev/null; then
            echo "❌ Plugin failed to load!"
            ERROR_OCCURRED=true
            break
        fi
        # 检测 plugin.kts 编译/执行错误
        if grep -qi ".*\.kts.*error\|.*\.kts.*exception\|Compilation.*failed" "$LOG_FILE" 2>/dev/null; then
            echo "❌ Plugin script compilation/execution error!"
            ERROR_OCCURRED=true
            break
        fi
    fi
    sleep 5
    ELAPSED=$(( $(date +%s) - START_TIME ))
    echo "  ... still waiting (${ELAPSED}s elapsed)"
done

echo ""
echo "=== IDEA log snippet (last 100 lines) ==="
if [ -f "$LOG_FILE" ]; then
    tail -100 "$LOG_FILE"
else
    echo "Log file not found: $LOG_FILE"
fi

echo ""
echo "=== Cleanup ==="
kill $IDEA_PID 2>/dev/null || true
sleep 2
pkill -f "idea" 2>/dev/null || true
sleep 2

if [ "$LOADED" = true ]; then
    echo "✅ Headless plugin load test PASSED"
    exit 0
elif [ "$ERROR_OCCURRED" = true ]; then
    echo "❌ Headless plugin load test FAILED - plugin threw exception during load"
    exit 1
else
    echo "⚠️  Headless plugin load test TIMEOUT - could not verify plugin load"
    echo "Check the idea.log artifact for details"
    exit 1
fi
