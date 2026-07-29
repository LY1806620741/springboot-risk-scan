#!/bin/bash
set -euo pipefail

echo "=== Verifying Analysis Results ==="

OUTPUT_DIR="${OUTPUT_DIR:-$(pwd)/test-results}"
PASSED=0
FAILED=0

check_file_exists() {
    local file="$1"
    local description="$2"
    if [ -f "$OUTPUT_DIR/$file" ]; then
        echo "PASSED: $description"
        PASSED=$((PASSED + 1))
        return 0
    else
        echo "FAILED: $description - file not found: $file"
        FAILED=$((FAILED + 1))
        return 1
    fi
}

check_min_count() {
    local file="$1"
    local min_count="$2"
    local description="$3"
    local count=0

    if [ ! -f "$OUTPUT_DIR/$file" ]; then
        echo "FAILED: $description - file not found"
        FAILED=$((FAILED + 1))
        return 1
    fi

    count=$(wc -l < "$OUTPUT_DIR/$file" 2>/dev/null || echo "0")
    if [ "$count" -ge "$min_count" ]; then
        echo "PASSED: $description (found $count lines, expected >= $min_count)"
        PASSED=$((PASSED + 1))
        return 0
    else
        echo "FAILED: $description - found $count lines, expected >= $min_count"
        FAILED=$((FAILED + 1))
        return 1
    fi
}

check_content_contains() {
    local file="$1"
    local pattern="$2"
    local description="$3"

    if [ ! -f "$OUTPUT_DIR/$file" ]; then
        echo "FAILED: $description - file not found"
        FAILED=$((FAILED + 1))
        return 1
    fi

    if grep -q "$pattern" "$OUTPUT_DIR/$file" 2>/dev/null; then
        echo "PASSED: $description"
        PASSED=$((PASSED + 1))
        return 0
    else
        echo "FAILED: $description - pattern '$pattern' not found"
        FAILED=$((FAILED + 1))
        return 1
    fi
}

# Extract a JSON integer field without python3
# Handles: "field": 123,  or  "field": 123
check_json_field() {
    local field="$1"
    local min_value="$2"
    local description="$3"
    local summary_file="$OUTPUT_DIR/analysis-summary.json"

    if [ ! -f "$summary_file" ]; then
        echo "FAILED: $description - summary file not found"
        FAILED=$((FAILED + 1))
        return 1
    fi

    # Extract the numeric value using grep + sed (no python3 dependency)
    local value
    value=$(grep "\"$field\"" "$summary_file" 2>/dev/null | head -1 | sed 's/.*: *//' | sed 's/[^0-9].*//' | tr -d ' ')

    if [ -z "$value" ]; then
        echo "FAILED: $description - field '$field' not found in JSON"
        echo "  Summary file content:"
        cat "$summary_file"
        FAILED=$((FAILED + 1))
        return 1
    fi

    if [ "$value" -ge "$min_value" ] 2>/dev/null; then
        echo "PASSED: $description (value=$value, expected >= $min_value)"
        PASSED=$((PASSED + 1))
        return 0
    else
        echo "FAILED: $description - value=$value, expected >= $min_value"
        FAILED=$((FAILED + 1))
        return 1
    fi
}

echo ""
echo "--- File existence checks ---"
check_file_exists "test-result.txt" "Test result file exists"
check_file_exists "analysis-summary.json" "Analysis summary JSON exists"
check_file_exists "risks-list.txt" "Risks list file exists"
check_file_exists "entry-points.txt" "Entry points file exists"
check_file_exists "db-calls.txt" "DB calls file exists"
check_file_exists "tables.txt" "Tables stats file exists"
check_file_exists "call-chains.txt" "Call chains file exists"
check_file_exists "locks.txt" "Distributed locks file exists"
check_file_exists "optimistic-locks.txt" "Optimistic locks file exists"

echo ""
echo "--- Core analysis result checks ---"
check_json_field "modules" "1" "At least 1 module detected"
check_json_field "entryPoints" "3" "At least 3 entry points detected"
check_json_field "dbCalls" "5" "At least 5 DB calls detected"
check_json_field "distributedLocks" "3" "At least 3 distributed locks detected"
check_json_field "optimisticLocks" "1" "At least 1 optimistic lock detected"
check_json_field "risks" "5" "At least 5 concurrency risks detected"
check_json_field "callChains" "2" "At least 2 call chains built"
check_json_field "tables" "1" "At least 1 table in statistics"

echo ""
echo "--- Content quality checks ---"
check_content_contains "test-result.txt" "STATUS: SUCCESS" "Test result is SUCCESS"
check_content_contains "entry-points.txt" "RestController\|Controller" "Spring controller entry points found"
check_content_contains "entry-points.txt" "Scheduled" "Scheduled task entry points found"
check_content_contains "db-calls.txt" "MyBatis\|JPA\|JDBC" "At least one DB framework detected"
check_content_contains "risks-list.txt" "HIGH" "High severity risks found"
check_content_contains "locks.txt" "Redisson\|RedisTemplate" "Distributed lock implementation detected"
check_content_contains "tables.txt" "users\|orders" "users or orders table found in stats"

echo ""
echo "========================================"
echo "SUMMARY: $PASSED passed, $FAILED failed"
echo "========================================"

if [ "$FAILED" -gt 0 ]; then
    echo ""
    echo "=== Full risks list:"
    cat "$OUTPUT_DIR/risks-list.txt" 2>/dev/null || echo "No risks file"

    echo ""
    echo "=== Full entry points:"
    cat "$OUTPUT_DIR/entry-points.txt" 2>/dev/null || echo "No entry points file"

    exit 1
else
    echo "All verification checks passed!"
    exit 0
fi