#!/bin/bash
set -euo pipefail

# =========================================================================
# 日志埋点工具函数
# =========================================================================
ts() { date '+%Y-%m-%d %H:%M:%S'; }
log_step()  { echo "[$(ts)] [HEADLESS] === $1 ==="; }
log_info()  { echo "[$(ts)] [HEADLESS]   $1"; }
log_warn()  { echo "[$(ts)] [HEADLESS]   ⚠️  $1" >&2; }
log_error() { echo "[$(ts)] [HEADLESS]   ❌ $1" >&2; }

log_step "Running Headless Plugin Load Test"

IDEA_HOME="${IDEA_HOME:-$HOME/idea}"
SANDBOX_DIR="${SANDBOX_DIR:-$HOME/idea-sandbox}"
PLUGIN_PATH="${PLUGIN_PATH:-$(pwd)/concurrency-analyzer}"
DISPLAY="${DISPLAY:-:99}"
TIMEOUT_SECONDS="${TIMEOUT_SECONDS:-180}"

LOG_FILE="$SANDBOX_DIR/log/idea.log"
mkdir -p "$(dirname "$LOG_FILE")"

log_info "IDEA_HOME     = $IDEA_HOME"
log_info "SANDBOX_DIR   = $SANDBOX_DIR"
log_info "PLUGIN_PATH   = $PLUGIN_PATH"
log_info "DISPLAY       = $DISPLAY"
log_info "TIMEOUT       = ${TIMEOUT_SECONDS}s"
log_info "LOG_FILE      = $LOG_FILE"
log_info "PWD           = $(pwd)"

# ---- 磁盘空间和内存 ----
log_step "System resources at start"
df -h / /opt /tmp 2>/dev/null || true
log_info "Memory: $(free -m 2>/dev/null | grep Mem || true)"

# ---- 检查 IDEA 二进制 ----
IDEA_BIN="$IDEA_HOME/bin/idea.sh"
if [ ! -f "$IDEA_BIN" ]; then
    IDEA_BIN="$IDEA_HOME/bin/idea"
fi

if [ ! -f "$IDEA_BIN" ]; then
    log_error "IDEA binary not found at $IDEA_HOME/bin/"
    ls -la "$IDEA_HOME/bin/" 2>/dev/null || true
    exit 1
fi

_BIN_SIZE=$(wc -c < "$IDEA_BIN" 2>/dev/null || echo 0)
_BIN_SIZE=$(echo "$_BIN_SIZE" | tr -d ' \n\r\t' | head -1)
log_info "Using IDEA binary: $IDEA_BIN"
log_info "IDEA binary size: ${_BIN_SIZE} bytes"
log_info "IDEA binary type: $(file "$IDEA_BIN" 2>/dev/null || true)"

# ---- 检查 Java ----
log_step "Java environment"
java -version 2>&1 || true
log_info "JAVA_HOME = ${JAVA_HOME:-<not set>}"
log_info "which java = $(which java 2>/dev/null || echo '<not found>')"

# ---- 检查 Xvfb ----
log_step "Xvfb status"
if ! pgrep -x Xvfb > /dev/null 2>&1; then
    log_warn "Xvfb is not running. Starting Xvfb..."
    Xvfb "$DISPLAY" -screen 0 1920x1080x24 -ac &
    sleep 2
    if pgrep -x Xvfb > /dev/null 2>&1; then
        log_info "Xvfb started successfully"
    else
        log_error "Xvfb failed to start"
        exit 1
    fi
else
    log_info "Xvfb already running"
fi
export DISPLAY
log_info "DISPLAY exported as $DISPLAY"

# Step 1: Verify LivePlugin is installed in IDEA plugins directory
log_step "Step 1: Verify LivePlugin installation"
LIVEPLUGIN_DIR=$(find "$IDEA_HOME/plugins" -maxdepth 2 -iname "*live*plugin*" -o -iname "LivePlugin" 2>/dev/null | head -1 || true)
if [ -z "$LIVEPLUGIN_DIR" ]; then
    log_error "LivePlugin not found in $IDEA_HOME/plugins/"
    log_info "Plugins directory contents:"
    ls -la "$IDEA_HOME/plugins/" 2>/dev/null | head -30 || true
    log_info "Attempting to install LivePlugin..."
    bash "$(dirname "$0")/install-live-plugin.sh" "$IDEA_HOME"
    LIVEPLUGIN_DIR=$(find "$IDEA_HOME/plugins" -maxdepth 2 -iname "*live*plugin*" -o -iname "LivePlugin" 2>/dev/null | head -1 || true)
    if [ -z "$LIVEPLUGIN_DIR" ]; then
        log_error "FATAL: Could not install LivePlugin. Aborting."
        exit 1
    fi
fi
log_info "LivePlugin found at: $LIVEPLUGIN_DIR"
log_info "LivePlugin contents:"
ls -la "$LIVEPLUGIN_DIR/" 2>/dev/null | head -10 || true

# Step 2: Verify plugin files are deployed to sandbox
log_step "Step 2: Verify plugin files in sandbox"
LIVE_PLUGINS_DIR="$SANDBOX_DIR/config/live-plugins"
TARGET_PLUGIN_DIR="$LIVE_PLUGINS_DIR/concurrency-analyzer"

if [ ! -d "$LIVE_PLUGINS_DIR" ]; then
    log_info "Creating live-plugins dir..."
    mkdir -p "$LIVE_PLUGINS_DIR"
fi

if [ ! -f "$TARGET_PLUGIN_DIR/plugin.kts" ]; then
    log_info "Copying concurrency-analyzer to sandbox..."
    mkdir -p "$TARGET_PLUGIN_DIR"
    if [ -d "$PLUGIN_PATH" ]; then
        cp -r "$PLUGIN_PATH"/* "$TARGET_PLUGIN_DIR/"
        log_info "Copied $(ls "$TARGET_PLUGIN_DIR" | wc -l) files"
    else
        log_error "Plugin source not found: $PLUGIN_PATH"
        exit 1
    fi
fi

log_info "Plugin files in sandbox:"
ls -la "$TARGET_PLUGIN_DIR/"

# ---- 列出 sandbox 结构 ----
log_info "Sandbox config/live-plugins structure:"
find "$LIVE_PLUGINS_DIR" -type f 2>/dev/null | sort | head -30 || true

# Step 3: Basic plugin.kts sanity check
log_step "Step 3: Basic plugin.kts sanity check"
if [ ! -f "$TARGET_PLUGIN_DIR/plugin.kts" ]; then
    log_error "plugin.kts not found in $TARGET_PLUGIN_DIR"
    exit 1
fi

PLUGIN_KTS_SIZE=$(wc -c < "$TARGET_PLUGIN_DIR/plugin.kts" 2>/dev/null || echo 0)
PLUGIN_KTS_SIZE=$(echo "$PLUGIN_KTS_SIZE" | tr -d ' \n\r\t' | head -1)
log_info "plugin.kts size: ${PLUGIN_KTS_SIZE} bytes"

# Check for expected patterns
REQUIRED_PATTERNS=("import com.intellij.openapi.action" "fun ")
all_ok=true
for pattern in "${REQUIRED_PATTERNS[@]}"; do
    if ! grep -q "$pattern" "$TARGET_PLUGIN_DIR/plugin.kts"; then
        log_error "plugin.kts missing expected pattern: $pattern"
        all_ok=false
    else
        log_info "Found pattern in plugin.kts: $pattern"
    fi
done
if [ "$all_ok" = false ]; then
    log_error "plugin.kts structure check failed"
    log_info "plugin.kts content (first 30 lines):"
    head -30 "$TARGET_PLUGIN_DIR/plugin.kts" || true
    exit 1
fi
log_info "plugin.kts structure looks valid"

# Step 4: Start IDEA and verify LivePlugin loads
log_step "Step 4: Start IDEA and verify LivePlugin loads"

# ---- Dump the full command line for debugging ----
log_info "IDEA command line:"
echo "  $IDEA_BIN \\"
echo "    -Didea.config.path=$SANDBOX_DIR/config \\"
echo "    -Didea.system.path=$SANDBOX_DIR/system \\"
echo "    -Didea.plugins.path=$SANDBOX_DIR/plugins \\"
echo "    -Didea.log.path=$SANDBOX_DIR/log \\"
echo "    -Djava.awt.headless=false \\"
echo "    -Didea.trust.disabled=true \\"
echo "    -Dliveplugin.runAllPluginsOnStartup=true \\"
echo "    -Didea.ProcessCanceledException=disabled \\"
echo "    -Dai.promo.window.disabled=true \\"
echo "    -Djb.promo.disabled=true \\"
echo "    -Dide.show.tips.on.startup=false \\"
echo "    -Djb.consents.config.enabled=false \\"
echo "    -Didea.license.check=false"

START_TIME=$(date +%s)

# Use dump-shared-index to speed up first startup and avoid index build overhead
# AI Promo / LicensingFacade 跳过参数：
#   -Dai.promo.window.disabled=true       禁用 AIPromoWindowAdvisor（否则会反复重试）
#   -Djb.consents.config.enabled=false    禁用 consent 流程（headless 无需用户同意）
#   -Didea.license.check=false            跳过启动期 license 检查
#   -Djb.lifecycle.tracker.enabled=false  关闭生命周期 tracker（避免网络等待）
"$IDEA_BIN" \
    -Didea.config.path="$SANDBOX_DIR/config" \
    -Didea.system.path="$SANDBOX_DIR/system" \
    -Didea.plugins.path="$SANDBOX_DIR/plugins" \
    -Didea.log.path="$SANDBOX_DIR/log" \
    -Djava.awt.headless=false \
    -Didea.trust.disabled=true \
    -Didea.headless.environment=true \
    -Didea.suppress.statistics.report=true \
    -Dliveplugin.runAllPluginsOnStartup=true \
    -Didea.ProcessCanceledException=disabled \
    -Dai.promo.window.disabled=true \
    -Djb.promo.disabled=true \
    -Dide.show.tips.on.startup=false \
    -Djb.consents.config.enabled=false \
    -Didea.license.check=false \
    -Djb.lifecycle.tracker.enabled=false \
    > /tmp/idea-stdout.log 2>&1 &

IDEA_PID=$!
log_info "IDEA started with PID: $IDEA_PID"

# ---- 等待 IDEA 进程确认存活 ----
sleep 2
if kill -0 "$IDEA_PID" 2>/dev/null; then
    log_info "IDEA process confirmed alive (PID $IDEA_PID)"
else
    log_error "IDEA process died immediately after start!"
    log_info "Checking stdout for errors:"
    cat /tmp/idea-stdout.log 2>/dev/null || log_info "(stdout log empty)"
    exit 1
fi

# 等待日志文件出现
log_info "Waiting for IDEA log file to appear..."
LOG_WAIT_START=$(date +%s)
_LOG_WAIT_ELAPSED=0
while [ ! -f "$LOG_FILE" ] && [ "$_LOG_WAIT_ELAPSED" -lt 60 ]; do
    sleep 2
    _LOG_WAIT_ELAPSED=$(( $(date +%s) - LOG_WAIT_START ))
done
if [ -f "$LOG_FILE" ]; then
    _LOG_FSIZE=$(wc -c < "$LOG_FILE" 2>/dev/null || echo 0)
    _LOG_FSIZE=$(echo "$_LOG_FSIZE" | tr -d ' \n\r\t' | head -1)
    log_info "✅ Log file found at $LOG_FILE (${_LOG_FSIZE} bytes)"
else
    log_warn "Log file not found after 60s, continuing anyway"
    log_info "Checking /tmp for any idea logs:"
    find /tmp -name "idea*" -type f 2>/dev/null | head -10 || true
fi

LIVEPLUGIN_LOADED=false
FATAL_ERROR=false
IDEA_READY=false
AIPROMO_CHECK_COUNT=0
LAST_LOG_CHECK=$(date +%s)

# Helper: trim whitespace/newlines from numeric value
trim_num() { echo "$1" | tr -d ' \n\r\t' | head -1; }

ELAPSED=0
while (( ELAPSED < TIMEOUT_SECONDS )); do
    _NOW=$(date +%s)
    ELAPSED=$(( _NOW - START_TIME ))
    ELAPSED=$(trim_num "$ELAPSED")

    # Check if IDEA process is still alive
    if ! kill -0 "$IDEA_PID" 2>/dev/null; then
        log_info "IDEA process exited (PID $IDEA_PID) at ${ELAPSED}s"
        wait "$IDEA_PID" 2>/dev/null || true
        IDEA_EXIT_CODE=$?
        log_info "IDEA exit code: $IDEA_EXIT_CODE"

        if [ -f "$LOG_FILE" ]; then
            _LOG_BYTES=$(wc -c < "$LOG_FILE" 2>/dev/null || echo 0); _LOG_BYTES=$(trim_num "$_LOG_BYTES")
            log_info "Log file size: ${_LOG_BYTES} bytes"
            # Check for incompatibility first (the word "LivePlugin" appears in
            # incompatibility errors, so a plain grep would be a false positive)
            if grep -qi "not compatible with the current version of the IDE" "$LOG_FILE" 2>/dev/null; then
                log_error "FATAL: LivePlugin is NOT compatible with the installed IDEA version"
                grep -i "not compatible" "$LOG_FILE" 2>/dev/null | head -5 || true
                FATAL_ERROR=true
            elif grep -qi "Loaded plugins" "$LOG_FILE" 2>/dev/null && \
                 grep -i "Loaded plugins" "$LOG_FILE" 2>/dev/null | grep -qi "LivePlugin"; then
                log_info "LivePlugin was detected in loaded plugins list before exit"
                LIVEPLUGIN_LOADED=true
            else
                log_info "LivePlugin was NOT detected in loaded plugins list before exit"
                log_info "Last 30 lines of log:"
                tail -30 "$LOG_FILE" || true
                FATAL_ERROR=true
            fi
        else
            log_error "No log file found at exit"
            FATAL_ERROR=true
        fi
        break
    fi

    if [ -f "$LOG_FILE" ]; then
        # Check for fatal errors first
        if grep -qi "Fatal error initializing\|java.lang.OutOfMemoryError\|java.lang.StackOverflowError\|Start Failed\|Corrupted installation\|cannot start" "$LOG_FILE" 2>/dev/null; then
            log_error "FATAL: IDEA reported a fatal error"
            log_info "Fatal error context:"
            grep -i -A2 -B2 "Fatal error\|OutOfMemory\|StackOverflow\|Start Failed\|Corrupted\|cannot start" "$LOG_FILE" 2>/dev/null | head -20 || true
            FATAL_ERROR=true
            break
        fi

        # Check if Kotlin is disabled (this would prevent LivePlugin from loading)
        if grep -qi "Kotlin.*disabled\|Disabled plugins.*Kotlin" "$LOG_FILE" 2>/dev/null; then
            log_error "FATAL: Kotlin plugin appears to be disabled in IDEA log"
            log_info "This prevents LivePlugin from loading."
            log_info "Disabled plugins line:"
            grep -i "Disabled plugins" "$LOG_FILE" 2>/dev/null | head -3 || true
            FATAL_ERROR=true
            break
        fi

        # Check for AIPromoWindowAdvisor stuck (CI blocking issue)
        if grep -qi "AIPromoWindowAdvisor.*awaiting LicensingFacade\|AIPromoUtil - awaiting LicensingFacade" "$LOG_FILE" 2>/dev/null; then
            AIPROMO_CHECK_COUNT=$(( AIPROMO_CHECK_COUNT + 1 ))
            if (( AIPROMO_CHECK_COUNT >= 3 )); then
                log_error "FATAL: AIPromoWindowAdvisor still awaiting LicensingFacade (${AIPROMO_CHECK_COUNT} times)"
                log_info "  这说明 -Dai.promo.window.disabled=true 没有生效，或者 AI 插件没有被禁用。"
                log_info "  已尝试通过以下方式修复："
                log_info "    1. 在 disabled_plugins.txt 中禁用 com.intellij.ml / com.jetbrains.ai 等 AI 插件"
                log_info "    2. 在 idea.sh 启动参数中追加 -Dai.promo.window.disabled=true -Djb.promo.disabled=true"
                log_info "  如果仍出现此问题，检查 idea.sh 是否吞掉了 -D 参数，或尝试更新 IDEA 版本。"
                log_info "  相关日志行："
                grep -i "AIPromoWindowAdvisor\|AIPromoUtil\|AIPromoWindowStatistics" "$LOG_FILE" 2>/dev/null | head -20 || true
                FATAL_ERROR=true
                break
            fi
        fi

        # Check for LivePlugin incompatibility (MUST be before the "LivePlugin" grep,
        # because the incompatibility error message also contains the word "LivePlugin")
        if grep -qi "not compatible with the current version of the IDE" "$LOG_FILE" 2>/dev/null; then
            log_error "FATAL: LivePlugin is NOT compatible with the installed IDEA version"
            log_info "Incompatibility details:"
            grep -i "not compatible" "$LOG_FILE" 2>/dev/null | head -5 || true
            log_info "The sandbox image has an IDEA version too old for the installed LivePlugin."
            log_info "Fix: rebuild the sandbox image (trigger docker-image.yml or update Dockerfile)."
            FATAL_ERROR=true
            break
        fi

        # Early-detect AIPromo / LicensingFacade 阻塞：
        # 如果反复 await LicensingFacade.getInstance() 超过 3 次，说明
        # JVM 参数 -Dai.promo.window.disabled=true 没生效，立即失败给出
        # 明确建议，而不是等 180s 超时。
        AIPROMO_AWAIT_COUNT=$(grep -c "awaiting LicensingFacade" "$LOG_FILE" 2>/dev/null || echo 0)
        if [ "${AIPROMO_AWAIT_COUNT:-0}" -ge 3 ]; then
            log_error "FATAL: AIPromoWindowAdvisor still awaiting LicensingFacade (${AIPROMO_AWAIT_COUNT} times)"
            log_info "  这说明 -Dai.promo.window.disabled=true 没有生效。"
            log_info "  可能原因："
            log_info "    1. AI 插件未在 disabled_plugins.txt 中（检查 setup-sandbox.sh 输出）"
            log_info "    2. JVM 参数未传到 IDEA（检查 idea.sh 是否吞掉了 -D 参数）"
            log_info "    3. 该 IDEA 版本的 AIPromo 不响应此属性，需要换属性名"
            log_info "  相关日志行："
            grep -i "AIPromo\|LicensingFacade\|Verdict calculation" "$LOG_FILE" 2>/dev/null | head -10 || true
            FATAL_ERROR=true
            break
        fi

        # Check for LivePlugin successful loading
        # Use "Loaded plugins" list or LivePlugin's own log entries, NOT just the word "LivePlugin"
        # (the word also appears in incompatibility errors, checked above)
        if grep -qi "Loaded plugins" "$LOG_FILE" 2>/dev/null && \
           grep -i "Loaded plugins" "$LOG_FILE" 2>/dev/null | grep -qi "LivePlugin"; then
            LIVEPLUGIN_LOADED=true
            log_info "LivePlugin detected in loaded plugins list at ${ELAPSED}s"
            log_info "Loaded plugins line:"
            grep -i "Loaded plugins" "$LOG_FILE" 2>/dev/null | head -3 || true
            break
        fi

        # Also check if IDEA itself is ready
        if ! $IDEA_READY && grep -qi "ide performance.*started\|IDE started\|Startup completed\|Welcome screen" "$LOG_FILE" 2>/dev/null; then
            IDEA_READY=true
            log_info "IDEA appears to be ready at ${ELAPSED}s. Waiting for LivePlugin log entries..."
        fi
    fi

    # If IDEA has been running for > 60s and LivePlugin still not detected, check stdout
    if (( ELAPSED > 60 )) && [ -f /tmp/idea-stdout.log ]; then
        if grep -qi "LivePlugin.*not found\|Cannot load plugin\|plugin.*error\|PluginManager.*error" /tmp/idea-stdout.log 2>/dev/null; then
            log_error "Plugin loading error detected in stdout"
            log_info "Error context from stdout:"
            grep -i -A2 "LivePlugin\|plugin.*error\|PluginManager" /tmp/idea-stdout.log 2>/dev/null | head -20 || true
            FATAL_ERROR=true
            break
        fi
    fi

    # ---- 定期输出进程状态 ----
    _MOD=$(( ELAPSED % 30 )); _MOD=$(trim_num "$_MOD")
    _DIFF=$(( ELAPSED - LAST_LOG_CHECK )); _DIFF=$(trim_num "$_DIFF")
    if (( _MOD == 0 )) && (( _DIFF >= 30 )); then
        LAST_LOG_CHECK=$ELAPSED
        log_info "  ... still waiting (${ELAPSED}s elapsed, PID=$IDEA_PID alive)"
        if [ -f "$LOG_FILE" ]; then
            _BYTES=$(wc -c < "$LOG_FILE" 2>/dev/null || echo 0); _BYTES=$(trim_num "$_BYTES")
            _LINES=$(wc -l < "$LOG_FILE" 2>/dev/null || echo 0); _LINES=$(trim_num "$_LINES")
            log_info "  Log file: ${_BYTES} bytes, ${_LINES} lines"
            log_info "  Log tail (last 3 lines):"
            tail -3 "$LOG_FILE" 2>/dev/null | while IFS= read -r line; do log_info "    $line"; done || true
        fi
        # 进程资源使用
        ps -p "$IDEA_PID" -o pid,rss,vsz,pcpu,etime,comm 2>/dev/null | tail -1 || true
    fi

    sleep 5
done

# ---- 输出诊断信息 ----
log_step "Diagnostic output"

echo ""
echo "=== IDEA log snippet (last 80 lines) ==="
if [ -f "$LOG_FILE" ]; then
    _BYTES=$(wc -c < "$LOG_FILE" 2>/dev/null || echo 0); _BYTES=$(trim_num "$_BYTES")
    _LINES=$(wc -l < "$LOG_FILE" 2>/dev/null || echo 0); _LINES=$(trim_num "$_LINES")
    log_info "Log file: ${_BYTES} bytes, ${_LINES} lines"
    tail -80 "$LOG_FILE"
else
    log_warn "Log file not found: $LOG_FILE"
fi

echo ""
echo "=== IDEA stdout (last 40 lines) ==="
if [ -f /tmp/idea-stdout.log ]; then
    tail -40 /tmp/idea-stdout.log
else
    log_info "(stdout log not found)"
fi

echo ""
echo "=== LivePlugin-related log lines ==="
if [ -f "$LOG_FILE" ]; then
    grep -i "Loaded.*plugins" "$LOG_FILE" 2>/dev/null | head -3 | tr ',' '\n' | grep -i live || echo "(LivePlugin not found in loaded plugins list)"
    echo ""
    echo "=== All LivePlugin mentions ==="
    grep -i "liveplugin\|LivePlugin" "$LOG_FILE" 2>/dev/null | head -20 || echo "(no LivePlugin mentions found)"
    echo ""
    echo "=== Plugin loading errors ==="
    grep -i "plugin.*error\|cannot load.*plugin\|plugin.*disabled\|plugin.*fail" "$LOG_FILE" 2>/dev/null | head -15 || echo "(no plugin errors found)"
fi

echo ""
echo "=== IDEA process info ==="
if kill -0 "$IDEA_PID" 2>/dev/null; then
    ps -p "$IDEA_PID" -o pid,rss,vsz,pcpu,etime,comm 2>/dev/null || true
else
    echo "IDEA process not running"
fi

echo ""
echo "=== System resources at end ==="
df -h / /opt /tmp 2>/dev/null || true
log_info "Memory: $(free -m 2>/dev/null | grep Mem || true)"

echo ""
echo "=== Cleanup ==="
kill $IDEA_PID 2>/dev/null || true
sleep 2
pkill -f "idea" 2>/dev/null || true
sleep 2
log_info "Cleanup complete"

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