#!/bin/bash
set -euo pipefail

echo "=== Running Integration Test (Sample Project Analysis) ==="

IDEA_HOME="${IDEA_HOME:-$HOME/idea}"
SANDBOX_DIR="${SANDBOX_DIR:-$HOME/idea-sandbox}"
PLUGIN_PATH="${PLUGIN_PATH:-$(pwd)/concurrency-analyzer}"
SAMPLE_PROJECT="${SAMPLE_PROJECT:-$(pwd)/sample-project}"
OUTPUT_DIR="${OUTPUT_DIR:-$(pwd)/test-results}"
DISPLAY="${DISPLAY:-:99}"
TIMEOUT_SECONDS="${TIMEOUT_SECONDS:-300}"

mkdir -p "$OUTPUT_DIR"

echo "IDEA_HOME: $IDEA_HOME"
echo "SAMPLE_PROJECT: $SAMPLE_PROJECT"
echo "OUTPUT_DIR: $OUTPUT_DIR"

TEST_PLUGIN_DIR="$SANDBOX_DIR/config/live-plugins/ci-test-runner"
rm -rf "$TEST_PLUGIN_DIR"
mkdir -p "$TEST_PLUGIN_DIR"

# 复制 concurrency-analyzer 的所有 .kt 文件，使测试脚本能引用分析器类
cp "$PLUGIN_PATH"/*.kt "$TEST_PLUGIN_DIR/"

cat > "$TEST_PLUGIN_DIR/plugin.kts" << 'TEST_PLUGIN_EOF'
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.progress.Task
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.project.ProjectManagerListener
import com.intellij.openapi.roots.ProjectRootManager
import com.intellij.openapi.startup.StartupActivity
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.search.GlobalSearchScope
import java.io.File

val LOG = Logger.getInstance("CITestRunner")
val OUTPUT_DIR = System.getenv("OUTPUT_DIR") ?: "./test-results"

class CITestRunnerStartupActivity : StartupActivity {
    override fun runActivity(project: Project) {
        LOG.info("[CI-TEST] Project opened: ${project.name}")
        LOG.info("[CI-TEST] Base path: ${project.basePath}")
        
        ApplicationManager.getApplication().executeOnPooledThread {
            try {
                LOG.info("[CI-TEST] Waiting for smart mode...")
                DumbService.getInstance(project).waitForSmartMode()
                LOG.info("[CI-TEST] Smart mode achieved")
                
                Thread.sleep(3000)
                
                runAnalysis(project)
            } catch (e: Exception) {
                LOG.error("[CI-TEST] Test runner failed", e)
                writeResult("ERROR", "Test runner exception: ${e.message}")
            }
        }
    }
    
    private fun runAnalysis(project: Project) {
        LOG.info("[CI-TEST] Starting concurrency analysis...")
        
        ProgressManager.getInstance().run(object : Task.Backgroundable(project, "CI Concurrency Analysis", true) {
            override fun run(indicator: ProgressIndicator) {
                try {
                    indicator.text = "Initializing analyzer..."
                    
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
                    
                    saveResults(result)
                    
                    val highRisks = result.risks.count { it.level == RiskLevel.HIGH }
                    val mediumRisks = result.risks.count { it.level == RiskLevel.MEDIUM }
                    val lowRisks = result.risks.count { it.level == RiskLevel.LOW }
                    
                    writeResult("SUCCESS", 
                        "Modules=${result.modules.size}, " +
                        "EntryPoints=${result.entryPoints.size}, " +
                        "DbCalls=${result.dbCalls.size}, " +
                        "DistributedLocks=${result.distributedLocks.size}, " +
                        "OptimisticLocks=${result.optimisticLocks.size}, " +
                        "Risks=${result.risks.size} (H:$highRisks M:$mediumRisks L:$lowRisks), " +
                        "CallChains=${result.callChains.size}, " +
                        "Tables=${result.tableStats.size}"
                    )
                    
                    LOG.info("[CI-TEST] Results saved successfully")
                    
                    ApplicationManager.getApplication().invokeLater {
                        try {
                            LOG.info("[CI-TEST] Exiting IDEA with success...")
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
    
    private fun saveResults(result: AnalysisResult) {
        val outDir = File(OUTPUT_DIR)
        outDir.mkdirs()
        
        val summaryFile = File(outDir, "analysis-summary.json")
        summaryFile.writeText(buildString {
            appendLine("{")
            appendLine("  \"modules\": ${result.modules.size},")
            appendLine("  \"entryPoints\": ${result.entryPoints.size},")
            appendLine("  \"dbCalls\": ${result.dbCalls.size},")
            appendLine("  \"distributedLocks\": ${result.distributedLocks.size},")
            appendLine("  \"optimisticLocks\": ${result.optimisticLocks.size},")
            appendLine("  \"risks\": ${result.risks.size},")
            appendLine("  \"callChains\": ${result.callChains.size},")
            appendLine("  \"tables\": ${result.tableStats.size},")
            appendLine("  \"highRisks\": ${result.risks.count { it.level == RiskLevel.HIGH }},")
            appendLine("  \"mediumRisks\": ${result.risks.count { it.level == RiskLevel.MEDIUM }},")
            appendLine("  \"lowRisks\": ${result.risks.count { it.level == RiskLevel.LOW }}")
            append("}")
        })
        
        val risksFile = File(outDir, "risks-list.txt")
        risksFile.writeText(buildString {
            result.risks.sortedByDescending { it.level.ordinal }.forEach { risk ->
                appendLine("[${risk.level}] [${risk.category}] ${risk.title}")
                appendLine("  Location: ${risk.location}")
                appendLine("  Module: ${risk.moduleName}")
                appendLine("  Description: ${risk.description.take(200)}")
                appendLine()
            }
        })
        
        val entryPointsFile = File(outDir, "entry-points.txt")
        entryPointsFile.writeText(buildString {
            result.entryPoints.forEach { ep ->
                appendLine("[${ep.type}] ${ep.className}.${ep.methodName} (${ep.moduleName})")
            }
        })
        
        val dbCallsFile = File(outDir, "db-calls.txt")
        dbCallsFile.writeText(buildString {
            result.dbCalls.forEach { call ->
                appendLine("[${call.operation}] ${call.tableName} - ${call.className}.${call.methodName} (${call.framework})")
            }
        })
        
        val tablesFile = File(outDir, "tables.txt")
        tablesFile.writeText(buildString {
            result.tableStats.forEach { table ->
                appendLine("${table.tableName}: reads=${table.readCount} writes=${table.writeCount} modules=${table.modules.size} optLock=${table.hasOptimisticLock} distLock=${table.hasDistributedLock}")
            }
        })
        
        val callChainsFile = File(outDir, "call-chains.txt")
        callChainsFile.writeText(buildString {
            result.callChains.forEach { chain ->
                appendLine("Entry: ${chain.entryPoint}")
                chain.dbCalls.forEach { call ->
                    appendLine("  -> DB: ${call.tableName} (${call.operation})")
                }
                appendLine()
            }
        })
        
        val locksFile = File(outDir, "locks.txt")
        locksFile.writeText(buildString {
            result.distributedLocks.forEach { lock ->
                appendLine("[${lock.lockType}] ${lock.operation} key=${lock.lockKey} method=${lock.methodName} tryLock=${lock.hasTryLock} timeout=${lock.hasTimeout} finally=${lock.inFinally}")
            }
        })
        
        val optLocksFile = File(outDir, "optimistic-locks.txt")
        optLocksFile.writeText(buildString {
            result.optimisticLocks.forEach { lock ->
                appendLine("[${lock.lockType}] table=${lock.tableName} field=${lock.versionField} class=${lock.className}")
            }
        })
    }
    
    private fun writeResult(status: String, message: String) {
        val outDir = File(OUTPUT_DIR)
        outDir.mkdirs()
        File(outDir, "test-result.txt").writeText("STATUS: $status\nMESSAGE: $message\n")
        LOG.info("[CI-TEST] Test result: $status - $message")
    }
}

val actionManager = ActionManager.getInstance()
LOG.info("[CI-TEST] CI Test Runner plugin loaded")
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

START_TIME=$(date +%s)

"$IDEA_BIN" \
    "$SAMPLE_PROJECT" \
    -Didea.config.path="$SANDBOX_DIR/config" \
    -Didea.system.path="$SANDBOX_DIR/system" \
    -Didea.plugins.path="$SANDBOX_DIR/plugins" \
    -Didea.log.path="$SANDBOX_DIR/log" \
    -Djava.awt.headless=false \
    -Dliveplugin.runAllPluginsOnStartup=true \
    &

IDEA_PID=$!
echo "IDEA started with PID: $IDEA_PID"

echo "Waiting for analysis to complete..."
SUCCESS=false
ERROR_OCCURRED=false
RESULT_FILE="$OUTPUT_DIR/test-result.txt"

while [ $(( $(date +%s) - START_TIME )) -lt $TIMEOUT_SECONDS ]; do
    if [ -f "$RESULT_FILE" ]; then
        RESULT_STATUS=$(head -1 "$RESULT_FILE" | sed 's/STATUS: //')
        if [ "$RESULT_STATUS" = "SUCCESS" ]; then
            echo "✅ Integration test passed!"
            SUCCESS=true
            break
        elif [ "$RESULT_STATUS" = "ERROR" ]; then
            echo "❌ Integration test failed!"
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
echo "=== Output files ==="
ls -la "$OUTPUT_DIR/" 2>/dev/null || echo "No output directory"

echo ""
echo "=== Cleanup ==="
kill $IDEA_PID 2>/dev/null || true
sleep 2
pkill -f "idea" 2>/dev/null || true
sleep 2

if [ "$SUCCESS" = true ]; then
    echo "✅ Integration test PASSED"
    exit 0
elif [ "$ERROR_OCCURRED" = true ]; then
    echo "❌ Integration test FAILED"
    exit 1
else
    echo "⚠️  Integration test TIMEOUT"
    exit 1
fi
