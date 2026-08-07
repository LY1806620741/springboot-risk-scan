#!/bin/bash
set -euo pipefail

# =========================================================================
# 日志埋点工具函数
# =========================================================================
ts() { date '+%Y-%m-%d %H:%M:%S'; }
log_step()  { echo "[$(ts)] [INTEG] === $1 ==="; }
log_info()  { echo "[$(ts)] [INTEG]   $1"; }
log_warn()  { echo "[$(ts)] [INTEG]   ⚠️  $1" >&2; }
log_error() { echo "[$(ts)] [INTEG]   ❌ $1" >&2; }
# Helper: trim whitespace/newlines from numeric value
trim_num() { echo "$1" | tr -d ' \n\r\t' | head -1; }

log_step "Running Integration Test (Sample Project Analysis)"

IDEA_HOME="${IDEA_HOME:-$HOME/idea}"
SANDBOX_DIR="${SANDBOX_DIR:-$HOME/idea-sandbox}"
PLUGIN_PATH="${PLUGIN_PATH:-$(pwd)/concurrency-analyzer}"
SAMPLE_PROJECT="${SAMPLE_PROJECT:-$(pwd)/sample-project}"
OUTPUT_DIR="${OUTPUT_DIR:-$(pwd)/test-results}"
DISPLAY="${DISPLAY:-:99}"
TIMEOUT_SECONDS="${TIMEOUT_SECONDS:-600}"

mkdir -p "$OUTPUT_DIR"

# ---- 环境变量：XDG_RUNTIME_DIR（某些 JDK/GTK 组件会要求）----
if [ -z "${XDG_RUNTIME_DIR:-}" ]; then
    export XDG_RUNTIME_DIR="/tmp/xdg-runtime-$(id -u)"
    mkdir -p "$XDG_RUNTIME_DIR"
    chmod 700 "$XDG_RUNTIME_DIR"
fi

log_info "IDEA_HOME      = $IDEA_HOME"
log_info "SANDBOX_DIR    = $SANDBOX_DIR"
log_info "PLUGIN_PATH    = $PLUGIN_PATH"
log_info "SAMPLE_PROJECT = $SAMPLE_PROJECT"
log_info "OUTPUT_DIR     = $OUTPUT_DIR"
log_info "DISPLAY        = $DISPLAY"
log_info "XDG_RUNTIME_DIR= $XDG_RUNTIME_DIR"
log_info "TIMEOUT        = ${TIMEOUT_SECONDS}s"
log_info "PWD            = $(pwd)"

# ---- 磁盘和内存 ----
log_step "System resources at start"
df -h / /opt /tmp 2>/dev/null || true
log_info "Memory: $(free -m 2>/dev/null | grep Mem || true)"

# ---- 检查关键路径 ----
log_step "Checking key paths"
for p in "$IDEA_HOME" "$IDEA_HOME/bin" "$SANDBOX_DIR" "$PLUGIN_PATH" "$SAMPLE_PROJECT"; do
    if [ -e "$p" ]; then
        log_info "EXISTS: $p"
        if [ -d "$p" ]; then
            log_info "  $(find "$p" -maxdepth 1 -type f | wc -l) files, $(find "$p" -maxdepth 1 -type d | wc -l) dirs"
        fi
    else
        log_warn "MISSING: $p"
    fi
done

# ---- 检查 sample-project 结构 ----
if [ -d "$SAMPLE_PROJECT" ]; then
    log_info "Sample project modules:"
    ls -la "$SAMPLE_PROJECT/"
    log_info "Sample project pom.xml:"
    head -20 "$SAMPLE_PROJECT/pom.xml" 2>/dev/null || log_warn "No pom.xml found"
fi

# ================================================================
# Create the CI test runner plugin
# ================================================================
log_step "Creating CI test runner plugin"
TEST_PLUGIN_DIR="$SANDBOX_DIR/config/live-plugins/ci-test-runner"
rm -rf "$TEST_PLUGIN_DIR"
mkdir -p "$TEST_PLUGIN_DIR"

log_info "Copying .kt files from $PLUGIN_PATH to ci-test-runner..."
if [ -d "$PLUGIN_PATH" ]; then
    KTFILES=$(find "$PLUGIN_PATH" -maxdepth 1 -name "*.kt" | wc -l)
    log_info "Found $KTFILES .kt files to copy"
    cp "$PLUGIN_PATH"/*.kt "$TEST_PLUGIN_DIR/"
    log_info "Copied files:"
    ls -la "$TEST_PLUGIN_DIR/"
else
    log_error "Plugin path not found: $PLUGIN_PATH"
    exit 1
fi

log_info "Creating plugin.kts for CI test runner..."

# Create the test plugin.kts that runs analysis headlessly
cat > "$TEST_PLUGIN_DIR/plugin.kts" << 'TEST_PLUGIN_EOF'
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.progress.Task
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import java.io.File

val LOG = Logger.getInstance("CITestRunner")
val OUTPUT_DIR = System.getenv("OUTPUT_DIR") ?: "./test-results"

LOG.info("[CI-TEST] ========================================")
LOG.info("[CI-TEST] CI Test Runner plugin loaded")
LOG.info("[CI-TEST] OUTPUT_DIR = $OUTPUT_DIR")
LOG.info("[CI-TEST] java.version = ${System.getProperty("java.version")}")
LOG.info("[CI-TEST] java.home = ${System.getProperty("java.home")}")
LOG.info("[CI-TEST] os.name = ${System.getProperty("os.name")}")
LOG.info("[CI-TEST] ========================================")

fun findOpenProject(): Project? {
    val projectManager = ProjectManager.getInstance()
    val projects = projectManager.openProjects
    LOG.info("[CI-TEST] Open projects: ${projects.size}")
    projects.forEach { LOG.info("[CI-TEST]   - ${it.name} @ ${it.basePath}") }
    return projects.firstOrNull()
}

fun writeResult(status: String, message: String) {
    val outDir = File(OUTPUT_DIR)
    outDir.mkdirs()
    File(outDir, "test-result.txt").writeText("STATUS: $status\nMESSAGE: $message\n")
    LOG.info("[CI-TEST] Result: $status - $message")
}

fun saveResultsToFiles(result: AnalysisResult) {
    val outDir = File(OUTPUT_DIR)
    outDir.mkdirs()

    val high = result.risks.count { it.level == RiskLevel.HIGH }
    val med = result.risks.count { it.level == RiskLevel.MEDIUM }
    val low = result.risks.count { it.level == RiskLevel.LOW }

    // Summary JSON
    File(outDir, "analysis-summary.json").writeText("""
{
  "modules": ${result.modules.size},
  "entryPoints": ${result.entryPoints.size},
  "dbCalls": ${result.dbCalls.size},
  "distributedLocks": ${result.distributedLocks.size},
  "optimisticLocks": ${result.optimisticLocks.size},
  "risks": ${result.risks.size},
  "callChains": ${result.callChains.size},
  "tables": ${result.tableStats.size},
  "highRisks": $high,
  "mediumRisks": $med,
  "lowRisks": $low
}
    """.trimIndent())

    // Risks list
    File(outDir, "risks-list.txt").writeText(buildString {
        result.risks.sortedByDescending { it.level.ordinal }.forEach { risk ->
            appendLine("[${risk.level}] [${risk.category}] ${risk.title}")
            appendLine("  Location: ${risk.location}")
            appendLine("  Module: ${risk.moduleName}")
            appendLine("  Description: ${risk.description.take(200)}")
            appendLine()
        }
    })

    // Entry points
    File(outDir, "entry-points.txt").writeText(buildString {
        result.entryPoints.forEach { ep ->
            appendLine("[${ep.type}] ${ep.className}.${ep.methodName} (${ep.moduleName})")
        }
    })

    // DB calls
    File(outDir, "db-calls.txt").writeText(buildString {
        result.dbCalls.forEach { call ->
            appendLine("[${call.operation}] ${call.tableName} - ${call.className}.${call.methodName} (${call.framework})")
        }
    })

    // Tables
    File(outDir, "tables.txt").writeText(buildString {
        result.tableStats.forEach { table ->
            appendLine("${table.tableName}: reads=${table.readCount} writes=${table.writeCount} modules=${table.modules.size} optLock=${table.hasOptimisticLock} distLock=${table.hasDistributedLock}")
        }
    })

    // Call chains
    File(outDir, "call-chains.txt").writeText(buildString {
        result.callChains.forEach { chain ->
            appendLine("Entry: ${chain.entryPoint}")
            chain.dbCalls.forEach { call ->
                appendLine("  -> DB: ${call.tableName} (${call.operation})")
            }
            appendLine()
        }
    })

    // Locks
    File(outDir, "locks.txt").writeText(buildString {
        result.distributedLocks.forEach { lock ->
            appendLine("[${lock.lockType}] ${lock.operation} key=${lock.lockKey} method=${lock.methodName} tryLock=${lock.hasTryLock} timeout=${lock.hasTimeout} finally=${lock.inFinally}")
        }
    })

    // Optimistic locks
    File(outDir, "optimistic-locks.txt").writeText(buildString {
        result.optimisticLocks.forEach { lock ->
            appendLine("[${lock.lockType}] table=${lock.tableName} field=${lock.versionField} class=${lock.className}")
        }
    })

    LOG.info("[CI-TEST] Results saved to $OUTPUT_DIR")
}

fun runHeadlessAnalysis(project: Project) {
    LOG.info("[CI-TEST] Running headless concurrency analysis...")
    LOG.info("[CI-TEST] Project: ${project.name}, basePath: ${project.basePath}")
    LOG.info("[CI-TEST] Project modules: ${com.intellij.openapi.module.ModuleManager.getInstance(project).modules.size}")

    ProgressManager.getInstance().run(object : Task.Backgroundable(project, "CI Concurrency Analysis", true) {
        override fun run(indicator: ProgressIndicator) {
            try {
                indicator.text = "Initializing analyzer..."
                LOG.info("[CI-TEST] Creating ConcurrencyAnalyzer...")

                val analyzer = ConcurrencyAnalyzer(project, indicator)
                LOG.info("[CI-TEST] ConcurrencyAnalyzer created, starting analyze()...")

                val startTime = System.currentTimeMillis()
                val result = analyzer.analyze()
                val elapsed = System.currentTimeMillis() - startTime

                LOG.info("[CI-TEST] Analysis complete! (took ${elapsed}ms)")
                LOG.info("[CI-TEST] Modules: ${result.modules.size}")
                LOG.info("[CI-TEST] Entry points: ${result.entryPoints.size}")
                LOG.info("[CI-TEST] DB calls: ${result.dbCalls.size}")
                LOG.info("[CI-TEST] Locks: ${result.distributedLocks.size}")
                LOG.info("[CI-TEST] Optimistic locks: ${result.optimisticLocks.size}")
                LOG.info("[CI-TEST] Risks: ${result.risks.size}")
                LOG.info("[CI-TEST] Call chains: ${result.callChains.size}")
                LOG.info("[CI-TEST] Table stats: ${result.tableStats.size}")

                val high = result.risks.count { it.level == RiskLevel.HIGH }
                val med = result.risks.count { it.level == RiskLevel.MEDIUM }
                val low = result.risks.count { it.level == RiskLevel.LOW }

                saveResultsToFiles(result)

                writeResult("SUCCESS",
                    "Modules=${result.modules.size}, " +
                    "EntryPoints=${result.entryPoints.size}, " +
                    "DbCalls=${result.dbCalls.size}, " +
                    "DistributedLocks=${result.distributedLocks.size}, " +
                    "OptimisticLocks=${result.optimisticLocks.size}, " +
                    "Risks=${result.risks.size} (H:$high M:$med L:$low), " +
                    "CallChains=${result.callChains.size}, " +
                    "Tables=${result.tableStats.size}"
                )

                LOG.info("[CI-TEST] Exiting with success...")
                ApplicationManager.getApplication().invokeLater {
                    try {
                        Runtime.getRuntime().halt(0)
                    } catch (e: Exception) {
                        LOG.error("[CI-TEST] Exit failed", e)
                    }
                }

            } catch (e: Exception) {
                LOG.error("[CI-TEST] Analysis failed", e)
                writeResult("ERROR", "Analysis exception: ${e.message}\n${e.stackTraceToString()}")
                ApplicationManager.getApplication().invokeLater {
                    Runtime.getRuntime().halt(1)
                }
            }
        }
    })
}

// Entry point: wait for project, then run analysis
LOG.info("[CI-TEST] Scheduling project wait on pooled thread...")
ApplicationManager.getApplication().executeOnPooledThread {
    try {
        LOG.info("[CI-TEST] Waiting for project to open...")
        var project: Project? = null
        var attempts = 0
        while (project == null && attempts < 60) {
            project = findOpenProject()
            if (project == null) {
                if (attempts % 10 == 0) {
                    LOG.info("[CI-TEST]   Still waiting for project... (attempt ${attempts}/60)")
                }
                Thread.sleep(1000)
                attempts++
            }
        }

        if (project == null) {
            LOG.error("[CI-TEST] No project opened after 60s")
            LOG.info("[CI-TEST] ProjectManager open projects: ${ProjectManager.getInstance().openProjects.size}")
            ProjectManager.getInstance().openProjects.forEach { p ->
                LOG.info("[CI-TEST]   Open project: ${p.name} @ ${p.basePath}")
            }
            writeResult("ERROR", "No project opened within timeout")
            ApplicationManager.getApplication().invokeLater {
                Runtime.getRuntime().halt(1)
            }
            return@executeOnPooledThread
        }

        LOG.info("[CI-TEST] Project opened: ${project.name}")
        LOG.info("[CI-TEST] Base path: ${project.basePath}")

        LOG.info("[CI-TEST] Waiting for smart mode (DumbService)...")
        DumbService.getInstance(project).waitForSmartMode()
        LOG.info("[CI-TEST] Smart mode achieved")

        // Give LivePlugin a moment to fully initialize
        Thread.sleep(3000)

        runHeadlessAnalysis(project)
    } catch (e: Exception) {
        LOG.error("[CI-TEST] Test runner failed", e)
        writeResult("ERROR", "Test runner exception: ${e.message}")
        ApplicationManager.getApplication().invokeLater {
            Runtime.getRuntime().halt(1)
        }
    }
}
TEST_PLUGIN_EOF

log_info "plugin.kts created ($(wc -c < "$TEST_PLUGIN_DIR/plugin.kts") bytes)"

# ---- 移除 concurrency-analyzer UI 插件，防止干扰 ----
# setup-sandbox.sh 部署了 concurrency-analyzer（UI 版），
# 其 plugin.kts 在加载时调用 show() 会在无头模式下抛异常，
# 导致 LivePlugin 中止加载后续插件（包括 ci-test-runner）。
# integration test 只需要 ci-test-runner，不需要 UI 插件。
log_step "Removing concurrency-analyzer UI plugin to prevent interference"
UI_PLUGIN_DIR="$SANDBOX_DIR/config/live-plugins/concurrency-analyzer"
if [ -d "$UI_PLUGIN_DIR" ]; then
    log_info "Removing $UI_PLUGIN_DIR ..."
    rm -rf "$UI_PLUGIN_DIR"
    log_info "UI plugin removed successfully"
else
    log_info "No concurrency-analyzer UI plugin found (ok)"
fi

# ---- 验证 ci-test-runner 部署 ----
log_step "Verifying ci-test-runner deployment"
log_info "ci-test-runner files:"
ls -la "$TEST_PLUGIN_DIR/"
log_info "Total .kt files in ci-test-runner: $(find "$TEST_PLUGIN_DIR" -name "*.kt" | wc -l)"

LOG_FILE="$SANDBOX_DIR/log/idea.log"
mkdir -p "$(dirname "$LOG_FILE")"

log_step "Starting IDEA with sample project"
log_info "Sample project: $SAMPLE_PROJECT"

IDEA_BIN="$IDEA_HOME/bin/idea.sh"
if [ ! -f "$IDEA_BIN" ]; then
    IDEA_BIN="$IDEA_HOME/bin/idea"
fi

if [ ! -f "$IDEA_BIN" ]; then
    log_error "IDEA binary not found at $IDEA_HOME/bin/"
    ls -la "$IDEA_HOME/bin/" 2>/dev/null || true
    exit 1
fi

export DISPLAY
export OUTPUT_DIR

# Ensure Xvfb is running
if ! pgrep -x Xvfb > /dev/null 2>&1; then
    log_info "Starting Xvfb..."
    Xvfb "$DISPLAY" -screen 0 1920x1080x24 -ac +extension RANDR &
    sleep 2
    if pgrep -x Xvfb > /dev/null 2>&1; then
        log_info "Xvfb started"
    else
        log_error "Xvfb failed to start"
        exit 1
    fi
else
    log_info "Xvfb already running"
fi

# ---- Dump IDEA command line ----
log_info "IDEA command line:"
echo "  $IDEA_BIN \"$SAMPLE_PROJECT\" \\"
echo "    -Didea.config.path=$SANDBOX_DIR/config \\"
echo "    -Didea.system.path=$SANDBOX_DIR/system \\"
echo "    -Didea.plugins.path=$SANDBOX_DIR/plugins \\"
echo "    -Didea.log.path=$SANDBOX_DIR/log \\"
echo "    -Djava.awt.headless=false \\"
echo "    -Didea.trust.disabled=true \\"
echo "    -Didea.headless.environment=true \\"
echo "    -Didea.suppress.statistics.report=true \\"
echo "    -Dliveplugin.runAllPluginsOnStartup=true \\"
echo "    -Dai.promo.window.disabled=true \\"
echo "    -Djb.promo.disabled=true \\"
echo "    -Djb.consents.config.enabled=false \\"
echo "    -Didea.license.check=false \\"
echo "    -Djb.lifecycle.tracker.enabled=false \\"
echo "    -Dcom.intellij.license.check.skip=true \\"
echo "    -Dlicense.promo.disabled=true \\"
echo "    -Djb.license.promo.disabled=true \\"
echo "    -Dcom.jetbrains.license.promo.disabled=true \\"
echo "    -Didea.platform.license.check.enabled=false \\"
echo "    -Dcom.intellij.platform.license.promo.disabled=true \\"
echo "    -Djb.license.fast.fail=true \\"
echo "    -Dcom.intellij.license.fast.fail=true \\"
echo "    -Djb.license.ui.promo.disabled=true \\"
echo "    -Dcom.intellij.license.ui.promo.disabled=true \\"
echo "    -Djb.promo.sdk.disabled=true \\"
echo "    -Dai.promo.disabled=true \\"
echo "    -Didea.promo.disabled=true \\"
echo "    -Dpromo.window.disabled=true \\"
echo "    -Didea.license.validation.skip=true \\"
echo "    -Didea.license.update.skip=true \\"
echo "    -Didea.license.auto.check.skip=true \\"
echo "    -Dcom.intellij.license.check.disabled=true \\"
echo "    -Djetbrains.account.login.skip=true"

START_TIME=$(date +%s)

# Start IDEA with the sample project
# NOTE: 必须带上和 run-headless-test.sh 相同的 AI/promo/license 抑制参数，
# 否则 AIPromoWindowAdvisor 会阻塞在 LicensingFacade.getInstance() 上，
# 导致 IDEA 启动卡住、LivePlugin 无法加载、plugin.kts 永远不执行。
# IDEA 2026.2+ 把 AIPromo 和 LicensingFacade 移到了 com.intellij.license
# 插件/平台包内（路径 license.ui.promo），需要额外的 license.promo 属性。
# 额外的 aggressive 属性（fast.fail / sdk.disabled 等）用于在属性名变化时
# 增加命中概率；未识别的 -D 参数会被 JVM 静默忽略，因此无害。
"$IDEA_BIN" \
    "$SAMPLE_PROJECT" \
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
    -Didea.suppress.statistics.report=true \
    -Dcom.intellij.license.check.skip=true \
    -Dlicense.promo.disabled=true \
    -Djb.license.promo.disabled=true \
    -Dcom.jetbrains.license.promo.disabled=true \
    -Didea.platform.license.check.enabled=false \
    -Dcom.intellij.platform.license.promo.disabled=true \
    -Djb.license.fast.fail=true \
    -Dcom.intellij.license.fast.fail=true \
    -Djb.license.ui.promo.disabled=true \
    -Dcom.intellij.license.ui.promo.disabled=true \
    -Djb.promo.sdk.disabled=true \
    -Dai.promo.disabled=true \
    -Didea.promo.disabled=true \
    -Dpromo.window.disabled=true \
    -Didea.license.validation.skip=true \
    -Didea.license.update.skip=true \
    -Didea.license.auto.check.skip=true \
    -Dcom.intellij.license.check.disabled=true \
    -Djetbrains.account.login.skip=true \
    > /tmp/idea-integration-stdout.log 2>&1 &

IDEA_PID=$!
log_info "IDEA started with PID: $IDEA_PID"

# ---- 确认进程存活 ----
sleep 2
if kill -0 "$IDEA_PID" 2>/dev/null; then
    log_info "IDEA process confirmed alive (PID $IDEA_PID)"
else
    log_error "IDEA process died immediately!"
    log_info "Stdout dump:"
    cat /tmp/idea-integration-stdout.log 2>/dev/null || log_info "(stdout empty)"
    exit 1
fi

log_info "Waiting for analysis to complete..."
SUCCESS=false
ERROR_OCCURRED=false
RESULT_FILE="$OUTPUT_DIR/test-result.txt"
LAST_LOG_CHECK=$(date +%s)

while [ $(( $(date +%s) - START_TIME )) -lt $TIMEOUT_SECONDS ]; do
    ELAPSED=$(( $(date +%s) - START_TIME ))

    # Check if IDEA process died
    if ! kill -0 "$IDEA_PID" 2>/dev/null; then
        log_info "IDEA process exited (PID $IDEA_PID) at ${ELAPSED}s"
        wait "$IDEA_PID" 2>/dev/null || true
        IDEA_EXIT_CODE=$?
        log_info "IDEA exit code: $IDEA_EXIT_CODE"

        if [ -f "$RESULT_FILE" ]; then
            RESULT_STATUS=$(head -1 "$RESULT_FILE" | sed 's/STATUS: //')
            log_info "Result file status: $RESULT_STATUS"
            if [ "$RESULT_STATUS" = "SUCCESS" ]; then
                log_info "Integration test passed (IDEA exited normally after success)"
                SUCCESS=true
            else
                log_info "Integration test failed (IDEA exited with error)"
                ERROR_OCCURRED=true
            fi
        else
            log_info "IDEA exited without producing result file"
            log_info "Checking for partial results..."
            ls -la "$OUTPUT_DIR/" 2>/dev/null || log_info "(output dir empty)"
            ERROR_OCCURRED=true
        fi
        break
    fi

    if [ -f "$RESULT_FILE" ]; then
        RESULT_STATUS=$(head -1 "$RESULT_FILE" | sed 's/STATUS: //')
        if [ "$RESULT_STATUS" = "SUCCESS" ]; then
            log_info "Integration test passed! (${ELAPSED}s)"
            SUCCESS=true
            break
        elif [ "$RESULT_STATUS" = "ERROR" ]; then
            log_info "Integration test failed! (${ELAPSED}s)"
            ERROR_OCCURRED=true
            break
        fi
    fi

    # ---- 早失败检测 1: LivePlugin 版本不兼容 ----
    # 不兼容时 LivePlugin 不会加载 → plugin.kts 永远不会执行 → 永远超时
    # 检测到不兼容立即失败，避免空等 600 秒
    if [ -f "$LOG_FILE" ] && grep -qi "not compatible with the current version of the IDE" "$LOG_FILE" 2>/dev/null; then
        log_error "FATAL: LivePlugin is NOT compatible with the installed IDEA version (${ELAPSED}s)"
        log_info "Incompatibility details:"
        grep -i "not compatible" "$LOG_FILE" 2>/dev/null | head -5 || true
        log_info "plugin.kts scripts will NOT execute → test can never complete"
        log_info "Fix: rebuild the sandbox image with a compatible IDEA version"
        ERROR_OCCURRED=true
        break
    fi

    # ---- 早失败检测 2: 90 秒后仍无 [CI-TEST] 日志 ----
    # LivePlugin 正常加载后，ci-test-runner/plugin.kts 应在 ~60s 内写入 [CI-TEST] 日志
    # 90 秒后仍无日志说明 LivePlugin 未加载或未在启动时运行插件
    if [ "$ELAPSED" -ge 90 ] && [ -f "$LOG_FILE" ] && [ -z "${CI_TEST_CHECKED:-}" ]; then
        if ! grep -q "\[CI-TEST\]" "$LOG_FILE" 2>/dev/null; then
            log_error "FATAL: No [CI-TEST] log entries after ${ELAPSED}s — plugin.kts never executed"
            log_info "This means LivePlugin did not load or did not run plugins on startup."
            log_info "Plugin-related log entries:"
            grep -i "not compatible\|plugin.*error\|cannot load\|Problems found loading" "$LOG_FILE" 2>/dev/null | head -10 || echo "  (none found)"
            ERROR_OCCURRED=true
            break
        else
            CI_TEST_CHECKED=1
        fi
    fi

    # ---- 早失败检测 3: AIPromo / LicensingFacade 阻塞 ----
    # IDEA 2026.2+ 把 AIPromoWindowAdvisor / AIPromoUtil / LicensingFacade 放在
    # com.intellij.license 插件中。如果禁用插件失败或抑制属性不生效，
    # AIPromo 会循环 await LicensingFacade.getInstance()（每次 30s+），
    # 导致 600s 超时。检测到明确的阻塞迹象立即失败。
    # 注意：AIPromoWindowStatistics 类加载本身不代表阻塞，只有
    # "awaiting LicensingFacade" / "Verdict calculation took too long" 才是可靠信号。
    if (( ELAPSED > 60 )); then
        AIPROMO_AWAIT_COUNT=$(grep -c "awaiting LicensingFacade\|LicenseFacadeFail\|Verdict calculation took too long" "$LOG_FILE" 2>/dev/null || true)
        AIPROMO_AWAIT_COUNT=$(trim_num "${AIPROMO_AWAIT_COUNT:-0}")
        case "$AIPROMO_AWAIT_COUNT" in
            ''|*[!0-9]*) AIPROMO_AWAIT_COUNT=0 ;;
        esac
        if [ "$AIPROMO_AWAIT_COUNT" -ge 2 ]; then
            log_error "FATAL: AIPromo/LicensingFacade blocking detected (${AIPROMO_AWAIT_COUNT} hits at ${ELAPSED}s)"
            log_info "  License/Promo 插件未被成功禁用，或 JVM 抑制属性未生效。"
            log_info "  检查点："
            log_info "    1. disabled_plugins.txt 是否包含 com.intellij.license 等插件 id"
            log_info "    2. -Dlicense.promo.disabled / -Djb.license.promo.disabled 是否传入"
            log_info "    3. IDEA 2026.2+ 可能使用了新的插件 id，需要补充到禁用列表"
            log_info "  相关日志行："
            grep -i "awaiting.*LicensingFacade\|LicenseFacadeFail\|Verdict calculation" "$LOG_FILE" 2>/dev/null | head -15 || true
            ERROR_OCCURRED=true
            break
        fi
    fi

    # ---- 定期状态输出 ----
    if [ $(( ELAPSED % 15 )) -eq 0 ] && [ $(( ELAPSED - LAST_LOG_CHECK )) -ge 15 ]; then
        LAST_LOG_CHECK=$ELAPSED
        log_info "  ... still running (${ELAPSED}s elapsed, PID=$IDEA_PID)"
        if [ -f "$LOG_FILE" ]; then
            log_info "  Log file: $(wc -c < "$LOG_FILE") bytes, $(wc -l < "$LOG_FILE") lines"
            RECENT=$(tail -5 "$LOG_FILE" | grep "\[CI-TEST\]" || true)
            if [ -n "$RECENT" ]; then
                log_info "  Latest CI log: $RECENT"
            fi
        fi
        # 进程资源
        if ps -p "$IDEA_PID" -o pid,rss,vsz,pcpu,comm 2>/dev/null | tail -1; then
            true
        fi
    fi
    sleep 3
done

# ---- 诊断输出 ----
log_step "Diagnostic output"

echo ""
echo "=== Test Result ==="
if [ -f "$RESULT_FILE" ]; then
    cat "$RESULT_FILE"
else
    echo "No result file found"
fi

echo ""
echo "=== Analysis Summary ==="
if [ -f "$OUTPUT_DIR/analysis-summary.json" ]; then
    cat "$OUTPUT_DIR/analysis-summary.json"
else
    echo "No analysis summary found"
fi

echo ""
echo "=== IDEA log (last 200 lines) ==="
if [ -f "$LOG_FILE" ]; then
    log_info "Log file: $(wc -c < "$LOG_FILE") bytes, $(wc -l < "$LOG_FILE") lines"
    tail -200 "$LOG_FILE"
else
    log_warn "Log file not found: $LOG_FILE"
fi

echo ""
echo "=== CI-TEST log entries ==="
if [ -f "$LOG_FILE" ]; then
    grep "\[CI-TEST\]" "$LOG_FILE" 2>/dev/null | head -50 || echo "(no CI-TEST entries found)"
fi

echo ""
echo "=== IDEA stdout (last 40 lines) ==="
if [ -f /tmp/idea-integration-stdout.log ]; then
    tail -40 /tmp/idea-integration-stdout.log
else
    log_info "(stdout log not found)"
fi

echo ""
echo "=== Plugin/error entries in log ==="
if [ -f "$LOG_FILE" ]; then
    echo "--- Plugin errors ---"
    grep -i "plugin.*error\|cannot load.*plugin\|plugin.*fail\|plugin.*not found" "$LOG_FILE" 2>/dev/null | head -20 || echo "(none)"
    echo "--- Fatal errors ---"
    grep -i "Fatal\|Exception\|Error" "$LOG_FILE" 2>/dev/null | head -20 || echo "(none)"
fi

echo ""
echo "=== Output files ==="
ls -la "$OUTPUT_DIR/" 2>/dev/null || echo "No output directory"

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

if [ "$SUCCESS" = true ]; then
    echo "Integration test PASSED"
    exit 0
elif [ "$ERROR_OCCURRED" = true ]; then
    echo "Integration test FAILED"
    exit 1
else
    echo "Integration test TIMEOUT"
    exit 1
fi