package com.riskscan.core.analyze;

import com.riskscan.core.model.ConcurrencyRisk;
import com.riskscan.core.model.DistributedLock;
import com.riskscan.core.model.LockType;
import com.riskscan.core.model.RiskCategory;
import com.riskscan.core.model.RiskLevel;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Checks correctness of each detected lock / CAS usage:
 * <ul>
 *   <li>lock acquired but never unlocked, or not in finally -&gt; leak risk</li>
 *   <li>native RedisTemplate setIfAbsent lock -&gt; fragility risk</li>
 *   <li>CAS (AtomicReference.compareAndSet) used for cross-process coordination -&gt; wrong-scope risk</li>
 *   <li>tryLock without timeout -&gt; deadlock risk</li>
 * </ul>
 *
 * <p>Pure logic over the collected {@link DistributedLock}s - fully unit-testable.</p>
 */
public final class LockConsistencyChecker {

    private LockConsistencyChecker() {}

    public static List<ConcurrencyRisk> check(List<DistributedLock> locks) {
        if (locks == null) {
            return Collections.emptyList();
        }
        List<ConcurrencyRisk> risks = new ArrayList<>();
        for (DistributedLock lock : locks) {
            String op = lock.getOperation() == null ? "" : lock.getOperation().toUpperCase();

            // 1) leak: acquire without unlock / finally.
            //    CAS is atomic and does NOT follow the lock/unlock pattern, so it never leaks
            //    in the "forgot to unlock" sense - skip it here (it gets its own scope risk below).
            if (op.equals("LOCK") || op.equals("TRY_LOCK") || op.equals("ACQUIRE")
                    || op.equals("SET_IF_ABSENT")) {
                if (!lock.hasUnlock() && !lock.isInFinally()) {
                    risks.add(leakRisk(lock));
                }
            }

            // 2) native RedisTemplate setIfAbsent
            if (lock.getLockType() == LockType.REDIS_TEMPLATE) {
                risks.add(nativeRedisRisk(lock));
            }

            // 3) CAS used as if it were a distributed lock
            if (lock.getLockType() == LockType.CAS) {
                risks.add(casScopeRisk(lock));
            }

            // 4) tryLock without timeout
            if (op.equals("TRY_LOCK") && !lock.hasTimeout()) {
                risks.add(tryLockNoTimeoutRisk(lock));
            }
        }
        return risks;
    }

    private static ConcurrencyRisk leakRisk(DistributedLock lock) {
        return new ConcurrencyRisk(
                "Potential lock leak: " + lock.getLockType() + " lock not released in finally",
                RiskLevel.HIGH,
                RiskCategory.DISTRIBUTED_LOCK,
                lock.getLockType() + " lock '" + lock.getLockKey() + "' acquired in '"
                        + lock.getMethodName() + "' is not guaranteed to be released. "
                        + "No unlock call found and not in a finally block.",
                "Always release locks in a finally block: "
                        + "lock.lock(); try { ... } finally { lock.unlock(); }",
                lock.getClassName() + "." + lock.getMethodName(),
                lock.getModuleName(), lock.getClassName(), lock.getMethodName(), null);
    }

    private static ConcurrencyRisk nativeRedisRisk(DistributedLock lock) {
        return new ConcurrencyRisk(
                "Native Redis lock (setIfAbsent): use Redisson instead",
                RiskLevel.MEDIUM,
                RiskCategory.DISTRIBUTED_LOCK,
                "Method '" + lock.getMethodName() + "' uses setIfAbsent for distributed locking. "
                        + "Native Redis locks have pitfalls: no automatic renewal, no reentrant support, "
                        + "harder to handle correctly.",
                "Use Redisson's RLock which provides automatic watch-dog renewal, reentrant locking, "
                        + "fair locking, and a safer API.",
                lock.getClassName() + "." + lock.getMethodName(),
                lock.getModuleName(), lock.getClassName(), lock.getMethodName(), null);
    }

    private static ConcurrencyRisk casScopeRisk(DistributedLock lock) {
        return new ConcurrencyRisk(
                "CAS lock used for what looks like cross-thread / shared state coordination",
                RiskLevel.MEDIUM,
                RiskCategory.CAS_LOCK,
                "Method '" + lock.getMethodName() + "' uses a CAS operation ("
                        + lock.getOperation() + ") as a coordination primitive. "
                        + "CAS only serializes threads within a single JVM - it does NOT protect against "
                        + "concurrent writes from other processes / pods.",
                "If this guard protects a DB write or other cross-process resource, replace the CAS with a "
                        + "distributed lock (Redisson) or an optimistic lock (DB @Version). Keep CAS only for "
                        + "pure in-memory state within one JVM.",
                lock.getClassName() + "." + lock.getMethodName(),
                lock.getModuleName(), lock.getClassName(), lock.getMethodName(), null);
    }

    private static ConcurrencyRisk tryLockNoTimeoutRisk(DistributedLock lock) {
        return new ConcurrencyRisk(
                "tryLock called without timeout: deadlock risk",
                RiskLevel.MEDIUM,
                RiskCategory.DISTRIBUTED_LOCK,
                "Method '" + lock.getMethodName() + "' calls tryLock without a timeout. A no-arg tryLock "
                        + "can block indefinitely if the holder dies, defeating the purpose of tryLock.",
                "Use tryLock(waitTime, leaseTime, TimeUnit) so the call gives up and so the lock auto-releases.",
                lock.getClassName() + "." + lock.getMethodName(),
                lock.getModuleName(), lock.getClassName(), lock.getMethodName(), null);
    }
}
