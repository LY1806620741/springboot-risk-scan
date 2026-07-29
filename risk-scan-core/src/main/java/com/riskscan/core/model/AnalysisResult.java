package com.riskscan.core.model;

import java.util.Collections;
import java.util.List;

/**
 * Immutable aggregate result of a full scan.
 *
 * <p>Includes the legacy flat collections (modules, entry points, db calls, locks,
 * risks, table stats, call chains) plus the new first-class collections:
 * {@link WritePoint}s, {@link ConflictPoint}s and {@link DataFlow}s.</p>
 */
public final class AnalysisResult {
    private final List<ModuleInfo> modules;
    private final List<EntryPoint> entryPoints;
    private final List<DbCall> dbCalls;
    private final List<DistributedLock> distributedLocks;
    private final List<OptimisticLockInfo> optimisticLocks;
    private final List<ConcurrencyRisk> risks;
    private final List<TableStats> tableStats;
    private final List<CallChain> callChains;
    private final List<WritePoint> writePoints;
    private final List<ConflictPoint> conflictPoints;
    private final List<DataFlow> dataFlows;

    public AnalysisResult(List<ModuleInfo> modules, List<EntryPoint> entryPoints, List<DbCall> dbCalls,
                          List<DistributedLock> distributedLocks, List<OptimisticLockInfo> optimisticLocks,
                          List<ConcurrencyRisk> risks, List<TableStats> tableStats, List<CallChain> callChains,
                          List<WritePoint> writePoints, List<ConflictPoint> conflictPoints, List<DataFlow> dataFlows) {
        this.modules = unmod(modules);
        this.entryPoints = unmod(entryPoints);
        this.dbCalls = unmod(dbCalls);
        this.distributedLocks = unmod(distributedLocks);
        this.optimisticLocks = unmod(optimisticLocks);
        this.risks = unmod(risks);
        this.tableStats = unmod(tableStats);
        this.callChains = unmod(callChains);
        this.writePoints = unmod(writePoints);
        this.conflictPoints = unmod(conflictPoints);
        this.dataFlows = unmod(dataFlows);
    }

    private static <T> List<T> unmod(List<T> in) {
        return in == null ? Collections.emptyList() : Collections.unmodifiableList(in);
    }

    public List<ModuleInfo> getModules() { return modules; }
    public List<EntryPoint> getEntryPoints() { return entryPoints; }
    public List<DbCall> getDbCalls() { return dbCalls; }
    public List<DistributedLock> getDistributedLocks() { return distributedLocks; }
    public List<OptimisticLockInfo> getOptimisticLocks() { return optimisticLocks; }
    public List<ConcurrencyRisk> getRisks() { return risks; }
    public List<TableStats> getTableStats() { return tableStats; }
    public List<CallChain> getCallChains() { return callChains; }
    public List<WritePoint> getWritePoints() { return writePoints; }
    public List<ConflictPoint> getConflictPoints() { return conflictPoints; }
    public List<DataFlow> getDataFlows() { return dataFlows; }

    public int highRiskCount() {
        return count(RiskLevel.HIGH);
    }

    public int mediumRiskCount() {
        return count(RiskLevel.MEDIUM);
    }

    public int lowRiskCount() {
        return count(RiskLevel.LOW);
    }

    private int count(RiskLevel level) {
        int c = 0;
        for (ConcurrencyRisk r : risks) {
            if (r.getLevel() == level) {
                c++;
            }
        }
        return c;
    }
}
