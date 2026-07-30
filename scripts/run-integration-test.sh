#!/bin/bash
set -euo pipefail

echo "=== Running Integration Test (Sample Project Analysis) ==="

IDEA_HOME="${IDEA_HOME:-$HOME/idea}"
SANDBOX_DIR="${SANDBOX_DIR:-$HOME/idea-sandbox}"
PLUGIN_PATH="${PLUGIN_PATH:-$(pwd)/concurrency-analyzer}"
SAMPLE_PROJECT="${SAMPLE_PROJECT:-$(pwd)/sample-project}"
OUTPUT_DIR="${OUTPUT_DIR:-$(pwd)/test-results}"
DISPLAY="${DISPLAY:-:99}"
TIMEOUT_SECONDS="${TIMEOUT_SECONDS:-600}"

mkdir -p "$OUTPUT_DIR"

echo "IDEA_HOME: $IDEA_HOME"
echo "SAMPLE_PROJECT: $SAMPLE_PROJECT"
echo "OUTPUT_DIR: $OUTPUT_DIR"

# ================================================================
# Create the CI test runner plugin
#
# Strategy: copy all .kt files from concurrency-analyzer into the
# ci-test-runner directory so they share the same LivePlugin
# classloader. Then create a plugin.kts that directly instantiates
# the analyzers and saves results to files, WITHOUT showing any
# dialogs (which would block in headless CI).
# ================================================================
TEST_PLUGIN_DIR="$SANDBOX_DIR/config/live-plugins/ci-test-runner"
rm -rf "$TEST_PLUGIN_DIR"
mkdir -p "$TEST_PLUGIN_DIR"

# Copy all .kt files from concurrency-analyzer into the test plugin
# This ensures ci-test-runner can reference ConcurrencyAnalyzer, models, etc.
echo "Copying concurrency-analyzer .kt files into ci-test-runner..."
cp "$PLUGIN_PATH"/*.kt "$TEST_PLUGIN_DIR/"
echo "Copied files:"
ls -la "$TEST_PLUGIN_DIR/"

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

    ProgressManager.getInstance().run(object : Task.Backgroundable(project, "CI Concurrency Analysis", true) {
        override fun run(indicator: ProgressIndicator) {
            try {
                indicator.text = "Initializing analyzer..."
                LOG.info("[CI-TEST] Creating ConcurrencyAnalyzer...")

                val analyzer = ConcurrencyAnalyzer(project, indicator)
                val result = analyzer.analyze()

                LOG.info("[CI-TEST] Analysis complete!")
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
ApplicationManager.getApplication().executeOnPooledThread {
    try {
        LOG.info("[CI-TEST] Waiting for project to open...")
        var project: Project? = null
        var attempts = 0
        while (project == null && attempts < 60) {
            project = findOpenProject()
            if (project == null) {
                Thread.sleep(1000)
                attempts++
            }
        }

        if (project == null) {
            LOG.error("[CI-TEST] No project opened after 60s")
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

LOG_FILE="$SANDBOX_DIR/log/idea.log"
mkdir -p "$(dirname "$LOG_FILE")"

echo "Starting IDEA with sample project for integration test..."

IDEA_BIN="$IDEA_HOME/bin/idea.sh"
if [ ! -f "$IDEA_BIN" ]; then
    IDEA_BIN="$IDEA_HOME/bin/idea"
fi

export DISPLAY
export OUTPUT_DIR

# Ensure Xvfb is running
if ! pgrep -x Xvfb > /dev/null 2>&1; then
    echo "Starting Xvfb..."
    Xvfb "$DISPLAY" -screen 0 1920x1080x24 -ac +extension RANDR &
    sleep 2
fi

START_TIME=$(date +%s)

# Start IDEA with the sample project
"$IDEA_BIN" \
    "$SAMPLE_PROJECT" \
    -Didea.config.path="$SANDBOX_DIR/config" \
    -Didea.system.path="$SANDBOX_DIR/system" \
    -Didea.plugins.path="$SANDBOX_DIR/plugins" \
    -Didea.log.path="$SANDBOX_DIR/log" \
    -Djava.awt.headless=false \
    -Didea.trust.all.projects=true \
    -Dliveplugin.runAllPluginsOnStartup=true \
    > /tmp/idea-integration-stdout.log 2>&1 &

IDEA_PID=$!
echo "IDEA started with PID: $IDEA_PID"

echo "Waiting for analysis to complete..."
SUCCESS=false
ERROR_OCCURRED=false
RESULT_FILE="$OUTPUT_DIR/test-result.txt"

while [ $(( $(date +%s) - START_TIME )) -lt $TIMEOUT_SECONDS ]; do
    # Check if IDEA process died
    if ! kill -0 "$IDEA_PID" 2>/dev/null; then
        echo "IDEA process exited (PID $IDEA_PID)"
        wait "$IDEA_PID" 2>/dev/null || true
        if [ -f "$RESULT_FILE" ]; then
            RESULT_STATUS=$(head -1 "$RESULT_FILE" | sed 's/STATUS: //')
            if [ "$RESULT_STATUS" = "SUCCESS" ]; then
                echo "Integration test passed (IDEA exited normally after success)"
                SUCCESS=true
            else
                echo "Integration test failed (IDEA exited with error)"
                ERROR_OCCURRED=true
            fi
        else
            echo "IDEA exited without producing result file"
            ERROR_OCCURRED=true
        fi
        break
    fi

    if [ -f "$RESULT_FILE" ]; then
        RESULT_STATUS=$(head -1 "$RESULT_FILE" | sed 's/STATUS: //')
        if [ "$RESULT_STATUS" = "SUCCESS" ]; then
            echo "Integration test passed!"
            SUCCESS=true
            break
        elif [ "$RESULT_STATUS" = "ERROR" ]; then
            echo "Integration test failed!"
            ERROR_OCCURRED=true
            break
        fi
    fi

    ELAPSED=$(( $(date +%s) - START_TIME ))
    if [ $(( ELAPSED % 15 )) -eq 0 ]; then
        echo "  ... still running (${ELAPSED}s elapsed)"
        if [ -f "$LOG_FILE" ]; then
            RECENT=$(tail -5 "$LOG_FILE" | grep "\[CI-TEST\]" || true)
            if [ -n "$RECENT" ]; then
                echo "  Latest CI log: $RECENT"
            fi
        fi
    fi
    sleep 3
done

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
fi

echo ""
echo "=== IDEA log (last 200 lines) ==="
if [ -f "$LOG_FILE" ]; then
    tail -200 "$LOG_FILE"
fi

echo ""
echo "=== IDEA stdout (last 40 lines) ==="
if [ -f /tmp/idea-integration-stdout.log ]; then
    tail -40 /tmp/idea-integration-stdout.log
fi

echo ""
echo "=== Output files ==="
ls -la "$OUTPUT_DIR/" 2>/dev/null || echo "No output directory"

echo ""
echo "=== Cleanup ==="
kill $IDEA_PID 2>/dev/null || true
sleep 2
pkill -f "idea" 2>/dev/null || true
sleep 2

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