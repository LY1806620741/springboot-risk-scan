package com.riskscan.core.analyze;

import com.riskscan.core.model.ConcurrencyRisk;
import com.riskscan.core.model.ConflictPoint;
import com.riskscan.core.model.DbCall;
import com.riskscan.core.model.DistributedLock;
import com.riskscan.core.model.LockType;
import com.riskscan.core.model.OptimisticLockInfo;
import com.riskscan.core.model.RiskCategory;
import com.riskscan.core.model.RiskLevel;
import com.riskscan.core.model.WritePoint;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Detects conflicts between logical branches (entry points) that write the same
 * DB table, and decides whether they are safely coordinated.
 *
 * <p>Two writers on the same table are considered <b>coordinated</b> only if both
 * are protected by the same <em>kind</em> of coordination mechanism that actually
 * serializes them (distributed lock / CAS / optimistic lock / shared transaction).
 * Different mechanisms (e.g. one uses Redisson, the other uses nothing) -&gt; conflict.</p>
 *
 * <p>Pure logic over the already-collected {@link WritePoint}s and lock lists -
 * no PSI dependency, fully unit-testable.</p>
 */
public final class WriteConflictDetector {

    private WriteConflictDetector() {}

    /**
     * @param writePoints all write points collected across the codebase
     * @param distributedLocks all distributed / CAS locks detected
     * @param optimisticLocks all optimistic locks detected
     * @return conflict points (one per contested target) + derived risks
     */
    public static Result detect(List<WritePoint> writePoints,
                                List<DistributedLock> distributedLocks,
                                List<OptimisticLockInfo> optimisticLocks) {

        // group write points by normalized table
        Map<String, List<WritePoint>> byTable = new LinkedHashMap<>();
        for (WritePoint wp : writePoints) {
            String table = wp.table();
            if (table == null || table.equalsIgnoreCase("unknown")) {
                continue;
            }
            byTable.computeIfAbsent(table.toLowerCase(Locale.ROOT), k -> new ArrayList<>()).add(wp);
        }

        List<ConflictPoint> conflicts = new ArrayList<>();
        List<ConcurrencyRisk> risks = new ArrayList<>();

        for (Map.Entry<String, List<WritePoint>> e : byTable.entrySet()) {
            String table = e.getKey();
            List<WritePoint> writers = e.getValue();
            // distinct branches writing this table
            Set<String> branches = new HashSet<>();
            for (WritePoint w : writers) {
                branches.add(w.getEntryPointKey());
            }
            if (branches.size() < 2) {
                // single branch writing this table - no cross-branch conflict
                continue;
            }

            Set<String> mechanismKinds = new HashSet<>();
            boolean allProtected = true;
            boolean anyUnprotected = false;
            for (WritePoint w : writers) {
                String kind = coordinationKind(w, distributedLocks, optimisticLocks, table);
                if (kind == null) {
                    anyUnprotected = true;
                    allProtected = false;
                } else {
                    mechanismKinds.add(kind);
                }
            }
            // coordinated iff every writer has a mechanism AND all mechanisms are the same kind
            boolean coordinated = allProtected && mechanismKinds.size() == 1;
            boolean mixedMechanisms = mechanismKinds.size() > 1;

            String reason = buildReason(writers, mechanismKinds, anyUnprotected, mixedMechanisms);

            conflicts.add(new ConflictPoint(
                    table,
                    ConflictPoint.TargetKind.DB_TABLE,
                    writers,
                    coordinated,
                    reason));

            if (!coordinated) {
                risks.add(buildRisk(table, writers, mechanismKinds, anyUnprotected, mixedMechanisms));
            }
        }

        return new Result(
                Collections.unmodifiableList(conflicts),
                Collections.unmodifiableList(risks));
    }

    /**
     * Determine the coordination kind for a write point, or null if unprotected.
     * Distributed lock &gt; CAS &gt; optimistic lock. Optimistic lock alone counts as
     * coordination but is flagged as weaker (still coordinated, but a softer guarantee).
     */
    private static String coordinationKind(WritePoint wp,
                                           List<DistributedLock> distributedLocks,
                                           List<OptimisticLockInfo> optimisticLocks,
                                           String table) {
        // 1) distributed lock / CAS protecting this write point's call chain.
        //    We match the lock to the write point by module + by the lock living somewhere
        //    along the entry-point -> write path (approximated by class / full-method equality).
        for (DistributedLock lock : distributedLocks) {
            if (!lock.getModuleName().equals(wp.getModuleName())) {
                continue;
            }
            if (!sameMethod(lock, wp)) {
                continue;
            }
            if (lock.getLockType() == LockType.REDISSON || lock.getLockType() == LockType.REDIS_TEMPLATE) {
                return "DISTRIBUTED_LOCK";
            }
            if (lock.getLockType() == LockType.CAS) {
                return "CAS";
            }
        }
        // 2) optimistic lock on this table
        if (optimisticLocks != null) {
            for (OptimisticLockInfo opt : optimisticLocks) {
                if (opt.getTableName() != null && opt.getTableName().equalsIgnoreCase(table)) {
                    return "OPTIMISTIC_LOCK";
                }
            }
        }
        // 3) transaction wraps the write - counts as coordination for single-VM consistency
        //    but NOT across processes. Treat as a weaker, VM-only coordination.
        if (wp.isInTransaction()) {
            return "TRANSACTION_ONLY";
        }
        return null;
    }

    private static boolean sameMethod(DistributedLock lock, WritePoint wp) {
        String lockClass = lock.getClassName();
        String lockMethod = lock.getMethodName();
        DbCall call = wp.getDbCall();
        if (lockClass == null || lockMethod == null) {
            return false;
        }
        String entryKey = wp.getEntryPointKey();
        // The write point's method is the leaf mapper/repository method; the lock is usually
        // in the service method that calls it. We match by module + by the lock being in the
        // entry-point's call chain. Without full call-chain data we approximate via:
        //   (a) lock is in the entry-point method itself (lockClass == full entry key), or
        //   (b) lock is in the entry-point's declaring class, or
        //   (c) lock is in the same class as the DB call (mapper / repository).
        if (lockClass.equals(entryKey)) {
            return true;
        }
        int dot = entryKey == null ? -1 : entryKey.lastIndexOf('.');
        if (dot > 0 && lockClass.equals(entryKey.substring(0, dot))) {
            return true;
        }
        return call != null && lockClass.equals(call.getClassName());
    }

    private static String buildReason(List<WritePoint> writers, Set<String> kinds,
                                      boolean anyUnprotected, boolean mixedMechanisms) {
        if (anyUnprotected && mixedMechanisms) {
            return "Some branches write without any coordination while others use " + kinds
                    + " - mixed protection leaves the unprotected branches racing.";
        }
        if (anyUnprotected) {
            return "Some branches write without any coordination mechanism (no distributed lock / CAS / optimistic lock / transaction).";
        }
        if (mixedMechanisms) {
            return "Branches use different coordination mechanisms (" + kinds
                    + ") that do not mutually serialize - they can still interleave.";
        }
        return "All branches coordinated.";
    }

    private static ConcurrencyRisk buildRisk(String table, List<WritePoint> writers,
                                             Set<String> kinds, boolean anyUnprotected,
                                             boolean mixedMechanisms) {
        StringBuilder locations = new StringBuilder();
        for (WritePoint w : writers) {
            if (locations.length() > 0) locations.append("\n  - ");
            locations.append(w.getModuleName()).append(": ")
                    .append(w.getEntryPointKey()).append(" -> ")
                    .append(w.getDbCall().getClassName()).append(".").append(w.getDbCall().getMethodName())
                    .append(" [").append(w.getDbCall().getOperation()).append("]")
                    .append(w.isProtectedByLock() ? " (locked)" : " (NO LOCK)")
                    .append(w.isInTransaction() ? " (tx)" : "");
        }
        RiskLevel level = anyUnprotected ? RiskLevel.HIGH
                : (mixedMechanisms ? RiskLevel.HIGH : RiskLevel.MEDIUM);

        String title = "Branch conflict on table '" + table + "': " + writers.size()
                + " write points from " + distinctBranches(writers) + " branches";
        String desc = "Table '" + table + "' is written from multiple logical branches (entry points) "
                + "without a single shared coordination mechanism.\n\nWrite points:\n  - " + locations
                + "\n\nMechanisms in use: " + (kinds.isEmpty() ? "NONE" : kinds);
        String suggestion = "Pick ONE coordination mechanism and apply it to every branch that writes '"
                + table + "':\n"
                + "  1. Redisson distributed lock keyed by the table+entity id (recommended for cross-process)\n"
                + "  2. CAS / AtomicReference for single-process hot paths\n"
                + "  3. @Version optimistic lock as a backstop (catches lost updates)\n"
                + "  4. If a single service owns the table, route all writes through it and drop the others.";

        return new ConcurrencyRisk(
                title, level, RiskCategory.BRANCH_CONFLICT, desc, suggestion,
                "Table: " + table, joinModules(writers),
                null, null, table);
    }

    private static int distinctBranches(List<WritePoint> writers) {
        Set<String> s = new HashSet<>();
        for (WritePoint w : writers) s.add(w.getEntryPointKey());
        return s.size();
    }

    private static String joinModules(List<WritePoint> writers) {
        Set<String> s = new HashSet<>();
        for (WritePoint w : writers) s.add(w.getModuleName());
        List<String> sorted = new ArrayList<>(s);
        Collections.sort(sorted);
        return String.join(", ", sorted);
    }

    /** Result bundle: conflicts + the risks derived from uncoordinated ones. */
    public static final class Result {
        private final List<ConflictPoint> conflictPoints;
        private final List<ConcurrencyRisk> risks;

        public Result(List<ConflictPoint> conflictPoints, List<ConcurrencyRisk> risks) {
            this.conflictPoints = conflictPoints;
            this.risks = risks;
        }

        public List<ConflictPoint> getConflictPoints() { return conflictPoints; }
        public List<ConcurrencyRisk> getRisks() { return risks; }
    }
}
