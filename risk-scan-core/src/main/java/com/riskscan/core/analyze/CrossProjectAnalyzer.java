package com.riskscan.core.analyze;

import com.riskscan.core.model.ConcurrencyRisk;
import com.riskscan.core.model.DbCall;
import com.riskscan.core.model.DistributedLock;
import com.riskscan.core.model.OptimisticLockInfo;
import com.riskscan.core.model.RiskCategory;
import com.riskscan.core.model.RiskLevel;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Cross-project (cross-module) consistency analysis.
 * Detects tables written by 2+ modules without distributed lock / optimistic lock.
 *
 * <p>Pure logic, no PSI dependency - fully unit-testable. This is the Java port of
 * the live-plugin's {@code CrossProjectAnalyzer.kt}.</p>
 */
public final class CrossProjectAnalyzer {

    private final List<DbCall> allDbCalls;
    private final List<DistributedLock> allDistributedLocks;
    private final List<OptimisticLockInfo> allOptimisticLocks;

    public CrossProjectAnalyzer(List<DbCall> allDbCalls,
                                List<DistributedLock> allDistributedLocks,
                                List<OptimisticLockInfo> allOptimisticLocks) {
        this.allDbCalls = allDbCalls == null ? Collections.emptyList() : allDbCalls;
        this.allDistributedLocks = allDistributedLocks == null ? Collections.emptyList() : allDistributedLocks;
        this.allOptimisticLocks = allOptimisticLocks == null ? Collections.emptyList() : allOptimisticLocks;
    }

    public List<ConcurrencyRisk> analyzeCrossProjectRisks() {
        List<ConcurrencyRisk> risks = new ArrayList<>();
        risks.addAll(analyzeCrossProjectTableWrites());
        risks.addAll(analyzeMissingDistributedLocks());
        risks.addAll(analyzeCrossProjectOptimisticLocks());
        return risks;
    }

    /** Map of normalized table -&gt; set of modules writing it. */
    public Map<String, Set<String>> buildTableWriteModuleMap() {
        Map<String, Set<String>> map = new LinkedHashMap<>();
        for (DbCall call : allDbCalls) {
            if (call.getTableName() == null || call.getTableName().equalsIgnoreCase("unknown")) {
                continue;
            }
            if (!call.isWrite()) {
                continue;
            }
            map.computeIfAbsent(call.getTableName().toLowerCase(Locale.ROOT), k -> new LinkedHashSet<>())
                    .add(call.getModuleName());
        }
        return map;
    }

    private List<ConcurrencyRisk> analyzeCrossProjectTableWrites() {
        List<ConcurrencyRisk> risks = new ArrayList<>();
        Map<String, Set<String>> tableWriteMap = buildTableWriteModuleMap();

        for (Map.Entry<String, Set<String>> e : tableWriteMap.entrySet()) {
            String table = e.getKey();
            Set<String> modules = e.getValue();
            if (modules.size() < 2) {
                continue;
            }
            List<DbCall> writeCalls = writesOn(table);
            StringBuilder locations = new StringBuilder();
            for (DbCall c : writeCalls) {
                if (locations.length() > 0) locations.append("\n  - ");
                locations.append(c.getModuleName()).append(": ")
                        .append(c.getClassName()).append(".").append(c.getMethodName());
            }
            risks.add(new ConcurrencyRisk(
                    "Cross-project concurrent write on table: " + table,
                    RiskLevel.HIGH,
                    RiskCategory.CROSS_PROJECT,
                    "Table '" + table + "' is written by " + modules.size()
                            + " different modules: " + String.join(", ", modules) + ".\n\n"
                            + "Write locations:\n  - " + locations + "\n\n"
                            + "Multiple services writing the same table can cause data inconsistency, "
                            + "lost updates, and race conditions without proper distributed coordination.",
                    "Consider:\n"
                            + "  1. Distributed locks (Redisson) for write operations on shared tables\n"
                            + "  2. Optimistic locking with a version column\n"
                            + "  3. Consolidating writes into a single service exposed via API\n"
                            + "  4. Database-level constraints and transactions where appropriate",
                    "Table: " + table + ", Modules: " + String.join(", ", modules),
                    String.join(", ", modules),
                    null, null, table));
        }
        return risks;
    }

    private List<ConcurrencyRisk> analyzeMissingDistributedLocks() {
        List<ConcurrencyRisk> risks = new ArrayList<>();
        Map<String, Set<String>> tableWriteMap = buildTableWriteModuleMap();

        for (Map.Entry<String, Set<String>> e : tableWriteMap.entrySet()) {
            String table = e.getKey();
            Set<String> modules = e.getValue();
            if (modules.size() < 2) {
                continue;
            }
            List<DbCall> writeCalls = writesOn(table);
            List<DbCall> unprotected = new ArrayList<>();
            for (DbCall c : writeCalls) {
                if (!hasDistributedLockFor(c, table)) {
                    unprotected.add(c);
                }
            }
            if (unprotected.isEmpty()) {
                continue;
            }
            StringBuilder locations = new StringBuilder();
            for (DbCall c : unprotected) {
                if (locations.length() > 0) locations.append("\n  - ");
                locations.append(c.getModuleName()).append(": ")
                        .append(c.getClassName()).append(".").append(c.getMethodName());
            }
            risks.add(new ConcurrencyRisk(
                    "Missing distributed lock for cross-project table writes: " + table,
                    RiskLevel.HIGH,
                    RiskCategory.CROSS_PROJECT,
                    "Cross-project writes on table '" + table + "' detected without distributed lock protection.\n\n"
                            + "Affected methods:\n  - " + locations + "\n\n"
                            + "When multiple services write to the same table concurrently, "
                            + "distributed locks are required to prevent race conditions.",
                    "Add distributed locks before performing write operations on shared tables.\n"
                            + "  RLock lock = redisson.getLock(\"table:" + table + ":op\");\n"
                            + "  try { if (lock.tryLock(10, 60, SECONDS)) { /* write */ } }\n"
                            + "  finally { if (lock.isHeldByCurrentThread()) lock.unlock(); }",
                    "Table: " + table,
                    String.join(", ", modules),
                    null, null, table));
        }
        return risks;
    }

    private List<ConcurrencyRisk> analyzeCrossProjectOptimisticLocks() {
        List<ConcurrencyRisk> risks = new ArrayList<>();
        Map<String, Set<String>> tableWriteMap = buildTableWriteModuleMap();

        for (Map.Entry<String, Set<String>> e : tableWriteMap.entrySet()) {
            String table = e.getKey();
            Set<String> modules = e.getValue();
            if (modules.size() < 2) {
                continue;
            }
            boolean hasOpt = false;
            for (OptimisticLockInfo o : allOptimisticLocks) {
                if (o.getTableName() != null && o.getTableName().equalsIgnoreCase(table)) {
                    hasOpt = true;
                    break;
                }
            }
            if (hasOpt) {
                continue;
            }
            risks.add(new ConcurrencyRisk(
                    "Missing optimistic lock on cross-project shared table: " + table,
                    RiskLevel.HIGH,
                    RiskCategory.OPTIMISTIC_LOCK,
                    "Table '" + table + "' is written by multiple modules ("
                            + String.join(", ", modules) + ") but has no optimistic lock (version column).\n\n"
                            + "Without optimistic locking, concurrent updates from different services can "
                            + "silently overwrite each other, leading to lost updates.",
                    "Add a 'version' column to '" + table + "' and use optimistic locking:\n"
                            + "  - MyBatis: UPDATE ... SET version = version + 1 WHERE id = ? AND version = ?\n"
                            + "  - JPA:     @Version on entity field\n"
                            + "  - MyBatis-Plus: @Version on entity field",
                    "Table: " + table,
                    String.join(", ", modules),
                    null, null, table));
        }
        return risks;
    }

    private List<DbCall> writesOn(String table) {
        List<DbCall> out = new ArrayList<>();
        for (DbCall c : allDbCalls) {
            if (c.getTableName() != null
                    && c.getTableName().equalsIgnoreCase(table)
                    && c.isWrite()) {
                out.add(c);
            }
        }
        return out;
    }

    private boolean hasDistributedLockFor(DbCall call, String table) {
        for (DistributedLock lock : allDistributedLocks) {
            if (!lock.getModuleName().equals(call.getModuleName())) {
                continue;
            }
            if (!lock.getClassName().equals(call.getClassName())) {
                continue;
            }
            String key = lock.getLockKey();
            if ((key != null && key.toLowerCase(Locale.ROOT).contains(table))
                    || (lock.getMethodName() != null && lock.getMethodName().equals(call.getMethodName()))) {
                return true;
            }
        }
        return false;
    }
}
