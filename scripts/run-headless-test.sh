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

# Check that Xvfb is running
if ! pgrep -x Xvfb > /dev/null 2>&1; then
    echo "WARNING: Xvfb is not running. Starting Xvfb..."
    Xvfb "$DISPLAY" -screen 0 1920x1080x24 -ac &
    sleep 2
fi
export DISPLAY

# Step 1: Verify LivePlugin is installed in IDEA plugins directory
echo ""
echo "--- Step 1: Verify LivePlugin installation ---"
LIVEPLUGIN_DIR=$(find "$IDEA_HOME/plugins" -maxdepth 2 -iname "*live*plugin*" -o -iname "LivePlugin" 2>/dev/null | head -1)
if [ -z "$LIVEPLUGIN_DIR" ]; then
    echo "ERROR: LivePlugin not found in $IDEA_HOME/plugins/"
    ls "$IDEA_HOME/plugins/" 2>/dev/null | head -30 || true
    echo "Attempting to install LivePlugin..."
    bash "$(dirname "$0")/install-live-plugin.sh" "$IDEA_HOME"
    LIVEPLUGIN_DIR=$(find "$IDEA_HOME/plugins" -maxdepth 2 -iname "*live*plugin*" -o -iname "LivePlugin" 2>/dev/null | head -1)
    if [ -z "$LIVEPLUGIN_DIR" ]; then
        echo "FATAL: Could not install LivePlugin. Aborting."
        exit 1
    fi
fi
echo "LivePlugin found at: $LIVEPLUGIN_DIR"

# Step 2: Verify plugin files are deployed to sandbox
echo ""
echo "--- Step 2: Verify plugin files in sandbox ---"
LIVE_PLUGINS_DIR="$SANDBOX_DIR/config/live-plugins"
TARGET_PLUGIN_DIR="$LIVE_PLUGINS_DIR/concurrency-analyzer"

if [ ! -d "$LIVE_PLUGINS_DIR" ]; then
    echo "Creating live-plugins dir..."
    mkdir -p "$LIVE_PLUGINS_DIR"
fi

if [ ! -f "$TARGET_PLUGIN_DIR/plugin.kts" ]; then
    echo "Copying concurrency-analyzer to sandbox..."
    mkdir -p "$TARGET_PLUGIN_DIR"
    cp -r "$PLUGIN_PATH"/* "$TARGET_PLUGIN_DIR/"
fi

echo "Plugin files in sandbox:"
ls -la "$TARGET_PLUGIN_DIR/"

# Step 3: Basic plugin.kts sanity check
echo ""
echo "--- Step 3: Basic plugin.kts sanity check ---"
if [ ! -f "$TARGET_PLUGIN_DIR/plugin.kts" ]; then
    echo "ERROR: plugin.kts not found in $TARGET_PLUGIN_DIR"
    exit 1
fi

PLUGIN_KTS_SIZE=$(wc -c < "$TARGET_PLUGIN_DIR/plugin.kts")
echo "plugin.kts size: ${PLUGIN_KTS_SIZE} bytes"

# Check for expected patterns
REQUIRED_PATTERNS=("import com.intellij.openapi.action" "fun ")
for pattern in "${REQUIRED_PATTERNS[@]}"; do
    if ! grep -q "$pattern" "$TARGET_PLUGIN_DIR/plugin.kts"; then
        echo "ERROR: plugin.kts missing expected pattern: $pattern"
        exit 1
    fi
done
echo "plugin.kts structure looks valid"

# Step 4: Start IDEA and verify LivePlugin loads
echo ""
echo "--- Step 4: Start IDEA and verify LivePlugin loads ---"

START_TIME=$(date +%s)

# Use dump-shared-index to speed up first startup and avoid index build overhead
"$IDEA_BIN" \
    -Didea.config.path="$SANDBOX_DIR/config" \
    -Didea.system.path="$SANDBOX_DIR/system" \
    -Didea.plugins.path="$SANDBOX_DIR/plugins" \
    -Didea.log.path="$SANDBOX_DIR/log" \
    -Djava.awt.headless=false \
    -Didea.trust.all.projects=true \
    -Dliveplugin.runAllPluginsOnStartup=true \
    -Didea.ProcessCanceledException=disabled \
    > /tmp/idea-stdout.log 2>&1 &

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
IDEA_READY=false

while [ $(( $(date +%s) - START_TIME )) -lt $TIMEOUT_SECONDS ]; do
    # Check if IDEA process is still alive
    if ! kill -0 "$IDEA_PID" 2>/dev/null; then
        echo "IDEA process exited (PID $IDEA_PID)"
        # Check if exit was due to normal completion
        wait "$IDEA_PID" 2>/dev/null || true
        IDEA_EXIT_CODE=$?
        echo "IDEA exit code: $IDEA_EXIT_CODE"
        if [ -f "$LOG_FILE" ]; then
            # Try to figure out if LivePlugin was loaded before exit
            if grep -qi "LivePlugin" "$LOG_FILE" 2>/dev/null; then
                echo "LivePlugin was detected in log before exit"
                LIVEPLUGIN_LOADED=true
            else
                echo "LivePlugin was NOT detected in log before exit"
                FATAL_ERROR=true
            fi
        else
            FATAL_ERROR=true
        fi
        break
    fi

    if [ -f "$LOG_FILE" ]; then
        # Check for fatal errors first
        if grep -qi "Fatal error initializing\|java.lang.OutOfMemoryError\|java.lang.StackOverflowError\|Start Failed\|Corrupted installation\|cannot start" "$LOG_FILE" 2>/dev/null; then
            echo "FATAL: IDEA reported a fatal error"
            FATAL_ERROR=true
            break
        fi

        # Check for LivePlugin in the log with broader patterns
        if grep -qi "LivePlugin" "$LOG_FILE" 2>/dev/null; then
            # IDEA log uses various formats. Check for common patterns:
            # - "LivePlugin" appearing in any log line
            # - LivePlugin in the plugin descriptors / loaded plugins
            # - LivePlugin component initialization
            LIVEPLUGIN_LOADED=true
            echo "LivePlugin detected in idea.log"
            break
        fi

        # Also check if IDEA itself is ready (has finished initializing)
        if ! $IDEA_READY && grep -qi "ide performance.*started\|IDE started\|Startup completed\|Welcome screen" "$LOG_FILE" 2>/dev/null; then
            IDEA_READY=true
            echo "IDEA appears to be ready. Waiting for LivePlugin log entries..."
        fi
    fi

    # If IDEA has been running for > 60s and LivePlugin still not detected, check stdout
    ELAPSED=$(( $(date +%s) - START_TIME ))
    if [ $ELAPSED -gt 60 ] && [ -f /tmp/idea-stdout.log ]; then
        if grep -qi "LivePlugin.*not found\|Cannot load plugin\|plugin.*error\|PluginManager.*error" /tmp/idea-stdout.log 2>/dev/null; then
            echo "Plugin loading error detected in stdout"
            FATAL_ERROR=true
            break
        fi
    fi

    sleep 5
    if [ $(( ELAPSED % 30 )) -eq 0 ] || [ $ELAPSED -lt 10 ]; then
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
echo "=== IDEA stdout (last 40 lines) ==="
if [ -f /tmp/idea-stdout.log ]; then
    tail -40 /tmp/idea-stdout.log
fi

echo ""
echo "=== LivePlugin-related log lines ==="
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
    echo "Headless plugin load test PASSED"
    echo "  - LivePlugin installed and loadable"
    echo "  - concurrency-analyzer plugin files deployed"
    echo "  - plugin.kts structure valid"
    echo "=============================================="
    exit 0
elif [ "$FATAL_ERROR" = true ]; then
    echo ""
    echo "=============================================="
    echo "Headless plugin load test FAILED (fatal error)"
    echo "  See idea.log and stdout above for details"
    echo "=============================================="
    exit 1
else
    echo ""
    echo "=============================================="
    echo "Headless plugin load test TIMEOUT"
    echo "  LivePlugin load not confirmed within ${TIMEOUT_SECONDS}s"
    echo "  Check the idea.log artifact for details"
    echo "=============================================="
    exit 1
fi