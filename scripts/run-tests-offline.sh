#!/usr/bin/env bash
#
# Offline test runner for risk-scan-core.
#
# Why this exists:
#   `mvn test` needs maven-compiler-plugin / maven-resources-plugin /
#   exec-maven-plugin to be resolvable. In a fully offline sandbox with an
#   empty local plugin cache those artifacts cannot be downloaded and the
#   build fails before any test runs.
#
#   risk-scan-core is deliberately zero-dependency pure Java, so we can fall
#   back to plain javac + java and still exercise the full test suite. This
#   script is the canonical "does the analysis core still pass?" gate for
#   offline / CI sandboxes. When network is available, prefer `mvn -P offline test`.
#
# Usage:
#   scripts/run-tests-offline.sh            # compile + run tests
#   scripts/run-tests-offline.sh --clean    # remove target/offline-classes first
#
# Exit codes:
#   0  all tests passed
#   1  compilation or test failure
#   2  environment problem (javac missing, wrong cwd, etc.)
set -euo pipefail

# =========================================================================
# 日志埋点工具函数
# =========================================================================
ts() { date '+%Y-%m-%d %H:%M:%S'; }
log_step()  { echo "[$(ts)] [OFFLINE] === $1 ==="; }
log_info()  { echo "[$(ts)] [OFFLINE]   $1"; }
log_error() { echo "[$(ts)] [OFFLINE]   ❌ $1" >&2; }

log_step "Starting offline test run"

# Locate the project root by finding the aggregator pom.xml.
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"
CORE_DIR="$ROOT_DIR/risk-scan-core"

log_info "SCRIPT_DIR = $SCRIPT_DIR"
log_info "ROOT_DIR   = $ROOT_DIR"
log_info "CORE_DIR   = $CORE_DIR"
log_info "PWD         = $(pwd)"

if [[ ! -d "$CORE_DIR/src/main/java" || ! -d "$CORE_DIR/src/test/java" ]]; then
    log_error "risk-scan-core sources not found at $CORE_DIR"
    log_error "       Run this script from the repository root or via scripts/."
    exit 2
fi

if ! command -v javac >/dev/null 2>&1; then
    log_error "javac not found on PATH. Install a JDK (>= 11) first."
    exit 2
fi

JAVA_VERSION="$(javac -version 2>&1)"
log_info "Using: $JAVA_VERSION"
log_info "javac path: $(which javac)"
log_info "java path: $(which java)"

# ---- 磁盘和内存 ----
log_step "System resources"
df -h . 2>/dev/null || true
log_info "Memory: $(free -m 2>/dev/null | grep Mem || true)"

OUT_DIR="$CORE_DIR/target/offline-classes"
MAIN_OUT="$OUT_DIR/main"
TEST_OUT="$OUT_DIR/test"

if [[ "${1:-}" == "--clean" ]]; then
    log_info "Cleaning $OUT_DIR"
    rm -rf "$OUT_DIR"
fi

mkdir -p "$MAIN_OUT" "$TEST_OUT"

# --- 1. Compile main sources -------------------------------------------------
log_step "Compiling main sources (risk-scan-core)"
MAIN_SOURCES=( $(find "$CORE_DIR/src/main/java" -name '*.java') )
log_info "Found ${#MAIN_SOURCES[@]} main source files"
if ! javac -d "$MAIN_OUT" "${MAIN_SOURCES[@]}" 2>&1; then
    log_error "Main compilation failed."
    exit 1
fi
log_info "Compiled ${#MAIN_SOURCES[@]} main source files"
log_info "Main class files: $(find "$MAIN_OUT" -name '*.class' | wc -l)"

# --- 2. Compile test sources -------------------------------------------------
log_step "Compiling test sources"
TEST_SOURCES=( $(find "$CORE_DIR/src/test/java" -name '*.java') )
log_info "Found ${#TEST_SOURCES[@]} test source files"
if ! javac -cp "$MAIN_OUT" -d "$TEST_OUT" "${TEST_SOURCES[@]}" 2>&1; then
    log_error "Test compilation failed."
    exit 1
fi
log_info "Compiled ${#TEST_SOURCES[@]} test source files"
log_info "Test class files: $(find "$TEST_OUT" -name '*.class' | wc -l)"

# --- 3. Run the self-contained TestRunner ------------------------------------
log_step "Running TestRunner"
log_info "Classpath: $MAIN_OUT:$TEST_OUT"
log_info "Test classes dir: $TEST_OUT"
# TestRunner scans target/test-classes by default; point it at our test output.
java -cp "$MAIN_OUT:$TEST_OUT" \
     -DtestClassesDir="$TEST_OUT" \
     com.riskscan.core.TestRunner

# TestRunner exits non-zero on failure; with set -e that propagates.
log_step "Offline test run complete"
log_info "All tests passed successfully"