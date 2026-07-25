#!/bin/bash
set -euo pipefail

echo "=== Running Headless Plugin Load Test ==="

IDEA_HOME="${IDEA_HOME:-$HOME/idea}"
SANDBOX_DIR="${SANDBOX_DIR:-$HOME/idea-sandbox}"
DISPLAY="${DISPLAY:-:99}"
TIMEOUT_SECONDS="${TIMEOUT_SECONDS:-120}"

LOG_FILE="$SANDBOX_DIR/log/idea.log"
mkdir -p "$(dirname "$LOG_FILE")"

TEST_PLUGIN_DIR="$SANDBOX_DIR/config/live-plugins/concurrency-analyzer"
mkdir -p "$(dirname "$TEST_PLUGIN_DIR")"

cat > "$SANDBOX_DIR/config/options/other.xml" << 'EOF'
<application>
  <component name="GeneralSettings">
    <option name="showTipsOnStartup" value="false" />
  </component>
  <component name="PrivacyPolicy">
    <option name="accepted" value="true" />
  </component>
  <component name="LivePluginSettings">
    <option name="runAllPluginsOnStartup" value="true" />
    <option name="projectdefault" value="RUN_ALL" />
  </component>
</application>
EOF

echo "Starting IDEA in headless mode for plugin load verification..."

IDEA_BIN="$IDEA_HOME/bin/idea.sh"
if [ ! -f "$IDEA_BIN" ]; then
    IDEA_BIN="$IDEA_HOME/bin/idea"
fi

echo "Using IDEA binary: $IDEA_BIN"
ls -la "$IDEA_HOME/bin/" | head -20

export DISPLAY

START_TIME=$(date +%s)

"$IDEA_BIN" \
    -Didea.config.path="$SANDBOX_DIR/config" \
    -Didea.system.path="$SANDBOX_DIR/system" \
    -Didea.plugins.path="$SANDBOX_DIR/plugins" \
    -Didea.log.path="$SANDBOX_DIR/log" \
    -Djava.awt.headless=false \
    -Dliveplugin.runAllPluginsOnStartup=true \
    &

IDEA_PID=$!
echo "IDEA started with PID: $IDEA_PID"

echo "Waiting for IDEA to start and load plugin..."
LOADED=false
ERROR_OCCURRED=false
while [ $(( $(date +%s) - START_TIME )) -lt $TIMEOUT_SECONDS ]; do
    if [ -f "$LOG_FILE" ]; then
        if grep -q "\[CI\] concurrency-analyzer plugin loaded successfully" "$LOG_FILE" 2>/dev/null; then
            echo "✅ Plugin loaded successfully!"
            LOADED=true
            break
        fi
        if grep -q "\[CI\] Failed to load concurrency-analyzer plugin" "$LOG_FILE" 2>/dev/null; then
            echo "❌ Plugin failed to load!"
            ERROR_OCCURRED=true
            break
        fi
        if grep -qi "error.*liveplugin\|liveplugin.*error\|exception.*plugin\|plugin.*exception" "$LOG_FILE" 2>/dev/null; then
            echo "⚠️  Found potential errors in log"
        fi
    fi
    sleep 5
    echo "  ... still waiting ($(( $(date +%s) - START_TIME ))s elapsed)"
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
