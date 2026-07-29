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

# Locate the project root by finding the aggregator pom.xml.
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"
CORE_DIR="$ROOT_DIR/risk-scan-core"

if [[ ! -d "$CORE_DIR/src/main/java" || ! -d "$CORE_DIR/src/test/java" ]]; then
    echo "ERROR: risk-scan-core sources not found at $CORE_DIR" >&2
    echo "       Run this script from the repository root or via scripts/." >&2
    exit 2
fi

if ! command -v javac >/dev/null 2>&1; then
    echo "ERROR: javac not found on PATH. Install a JDK (>= 11) first." >&2
    exit 2
fi

JAVA_VERSION="$(javac -version 2>&1)"
echo "Using: $JAVA_VERSION"

OUT_DIR="$CORE_DIR/target/offline-classes"
MAIN_OUT="$OUT_DIR/main"
TEST_OUT="$OUT_DIR/test"

if [[ "${1:-}" == "--clean" ]]; then
    echo "Cleaning $OUT_DIR"
    rm -rf "$OUT_DIR"
fi

mkdir -p "$MAIN_OUT" "$TEST_OUT"

# --- 1. Compile main sources -------------------------------------------------
echo ""
echo "=== Compiling main sources (risk-scan-core) ==="
MAIN_SOURCES=( $(find "$CORE_DIR/src/main/java" -name '*.java') )
if ! javac -d "$MAIN_OUT" "${MAIN_SOURCES[@]}" 2>&1; then
    echo "❌ Main compilation failed." >&2
    exit 1
fi
echo "✅ Compiled ${#MAIN_SOURCES[@]} main source files"

# --- 2. Compile test sources -------------------------------------------------
echo ""
echo "=== Compiling test sources ==="
TEST_SOURCES=( $(find "$CORE_DIR/src/test/java" -name '*.java') )
if ! javac -cp "$MAIN_OUT" -d "$TEST_OUT" "${TEST_SOURCES[@]}" 2>&1; then
    echo "❌ Test compilation failed." >&2
    exit 1
fi
echo "✅ Compiled ${#TEST_SOURCES[@]} test source files"

# --- 3. Run the self-contained TestRunner ------------------------------------
echo ""
echo "=== Running TestRunner ==="
# TestRunner scans target/test-classes by default; point it at our test output.
java -cp "$MAIN_OUT:$TEST_OUT" \
     -DtestClassesDir="$TEST_OUT" \
     com.riskscan.core.TestRunner

# TestRunner exits non-zero on failure; with set -e that propagates.
echo ""
echo "✅ Offline test run complete."
