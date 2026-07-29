package com.riskscan.core.analyze;

import com.riskscan.core.model.AnalysisResult;
import com.riskscan.core.model.CallChain;
import com.riskscan.core.model.ConcurrencyRisk;
import com.riskscan.core.model.ConflictPoint;
import com.riskscan.core.model.DataFlow;
import com.riskscan.core.model.DbCall;
import com.riskscan.core.model.DistributedLock;
import com.riskscan.core.model.EntryPoint;
import com.riskscan.core.model.ModuleInfo;
import com.riskscan.core.model.OptimisticLockInfo;
import com.riskscan.core.model.TableStats;
import com.riskscan.core.model.WritePoint;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Aggregates the PSI-collected raw facts into the final {@link AnalysisResult} by
 * running all the pure-logic analyzers (table stats, cross-project, write-conflict,
 * lock consistency, data flow) and merging the risks they produce.
 *
 * <p>This is the single entry point the live-plugin calls after collecting raw
 * facts with PSI. Keeping it here means the risk-production logic is identical
 * between the IDE plugin and any future headless / CLI front-end.</p>
 */
public final class RiskAggregator {

    private RiskAggregator() {}

    /**
     * @param moduleRisks   risks already detected by the PSI-side per-module detectors
     *                      (static state, singleton safety, race condition, transaction, etc.)
     */
    public static AnalysisResult aggregate(List<ModuleInfo> modules,
                                           List<EntryPoint> entryPoints,
                                           List<DbCall> dbCalls,
                                           List<DistributedLock> distributedLocks,
                                           List<OptimisticLockInfo> optimisticLocks,
                                           List<CallChain> callChains,
                                           List<WritePoint> writePoints,
                                           List<ConcurrencyRisk> moduleRisks) {

        List<ConcurrencyRisk> allRisks = new ArrayList<>();
        if (moduleRisks != null) {
            allRisks.addAll(moduleRisks);
        }

        // 1) table stats
        List<TableStats> tableStats = TableStatsBuilder.build(dbCalls, distributedLocks, optimisticLocks);

        // 2) cross-project
        CrossProjectAnalyzer cpa = new CrossProjectAnalyzer(dbCalls, distributedLocks, optimisticLocks);
        allRisks.addAll(cpa.analyzeCrossProjectRisks());

        // 3) write-conflict (branch conflicts) + their risks
        WriteConflictDetector.Result wcd = WriteConflictDetector.detect(
                writePoints == null ? Collections.emptyList() : writePoints,
                distributedLocks, optimisticLocks);
        List<ConflictPoint> conflictPoints = wcd.getConflictPoints();
        allRisks.addAll(wcd.getRisks());

        // 4) lock consistency
        allRisks.addAll(LockConsistencyChecker.check(distributedLocks));

        // 5) data flows (carrying conflict peers)
        List<DataFlow> dataFlows = DataFlowBuilder.build(
                entryPoints, callChains, writePoints == null ? Collections.emptyList() : writePoints);

        return new AnalysisResult(
                modules, entryPoints, dbCalls, distributedLocks, optimisticLocks,
                allRisks, tableStats, callChains,
                writePoints == null ? Collections.emptyList() : writePoints,
                conflictPoints, dataFlows);
    }
}
