package com.riskscan.core;

import com.riskscan.core.analyze.LockConsistencyChecker;
import com.riskscan.core.model.ConcurrencyRisk;
import com.riskscan.core.model.DistributedLock;
import com.riskscan.core.model.RiskCategory;

import java.util.Arrays;
import java.util.List;

/** Tests for {@link LockConsistencyChecker}. */
public class LockConsistencyCheckerTest implements TestCase {

    @Override public String name() { return "LockConsistencyChecker: leaks / native redis / CAS / tryLock"; }

    @Override public void run() {
        // 1) Redisson LOCK acquired, no unlock, not in finally -> leak risk
        DistributedLock leak = new DistributedLock(
                com.riskscan.core.model.LockType.REDISSON, "LOCK", "order:1",
                "updateOrder", "com.example.OrderService", "order-service",
                false, false, false, false);

        // 2) RedisTemplate setIfAbsent -> native redis risk (+ leak if no unlock/finally)
        DistributedLock nativeRedis = new DistributedLock(
                com.riskscan.core.model.LockType.REDIS_TEMPLATE, "SET_IF_ABSENT", "user:lock:1",
                "updateUserWithCas", "com.example.UserService", "user-service",
                true, false, true, true);

        // 3) CAS lock -> CAS scope risk
        DistributedLock cas = new DistributedLock(
                com.riskscan.core.model.LockType.CAS, "CAS", "cas-state",
                "increment", "com.example.Counter", "user-service",
                false, false, false, false);

        // 4) tryLock without timeout -> tryLock-no-timeout risk
        DistributedLock tryNoTimeout = new DistributedLock(
                com.riskscan.core.model.LockType.REDISSON, "TRY_LOCK", "x:1",
                "m", "c", "mod", true, false, true, true);

        // 5) healthy: tryLock WITH timeout, in finally, with unlock -> no risk
        DistributedLock healthy = new DistributedLock(
                com.riskscan.core.model.LockType.REDISSON, "TRY_LOCK", "y:1",
                "m2", "c2", "mod", true, true, true, true);

        List<DistributedLock> locks = Arrays.asList(leak, nativeRedis, cas, tryNoTimeout, healthy);
        List<ConcurrencyRisk> risks = LockConsistencyChecker.check(locks);

        // leak risk from `leak`
        long leakRisks = risks.stream().filter(r -> r.getTitle().contains("lock leak")).count();
        Assert.assertEquals(1L, leakRisks, "leak risk for the Redisson lock w/o unlock");

        // native redis risk
        long nativeRisks = risks.stream().filter(r -> r.getTitle().contains("Native Redis lock")).count();
        Assert.assertEquals(1L, nativeRisks, "native redis risk for setIfAbsent");

        // CAS scope risk
        long casRisks = risks.stream().filter(r -> r.getCategory() == RiskCategory.CAS_LOCK).count();
        Assert.assertEquals(1L, casRisks, "CAS scope risk");

        // tryLock-no-timeout risk
        long tryNoToRisks = risks.stream().filter(r -> r.getTitle().contains("tryLock called without timeout")).count();
        Assert.assertEquals(1L, tryNoToRisks, "tryLock no timeout risk");

        // healthy lock produces NO risk
        long healthyRisks = risks.stream().filter(r -> r.getLocation().contains("c2.m2")).count();
        Assert.assertEquals(0L, healthyRisks, "healthy lock -> no risk");

        // null input
        Assert.assertEquals(0, LockConsistencyChecker.check(null).size(), "null -> empty");
    }
}
