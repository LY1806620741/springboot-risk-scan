package com.riskscan.core;

import com.riskscan.core.analyze.CrossProjectAnalyzer;
import com.riskscan.core.model.ConcurrencyRisk;
import com.riskscan.core.model.DbCall;
import com.riskscan.core.model.DbOperation;
import com.riskscan.core.model.DistributedLock;
import com.riskscan.core.model.LockType;
import com.riskscan.core.model.OptimisticLockInfo;
import com.riskscan.core.model.RiskCategory;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Tests for {@link CrossProjectAnalyzer}. */
public class CrossProjectAnalyzerTest implements TestCase {

    @Override public String name() { return "CrossProjectAnalyzer: cross-module table writes"; }

    @Override public void run() {
        // users table written by 2 modules
        DbCall w1 = TestData.dbWrite("users", DbOperation.UPDATE, "update",
                "com.example.UserMapper", "user-service");
        DbCall w2 = TestData.dbWrite("users", DbOperation.UPDATE, "update",
                "com.example.UserMapper", "order-service");
        // orders written by 1 module only -> no cross-project
        DbCall w3 = TestData.dbWrite("orders", DbOperation.INSERT, "insert",
                "com.example.OrderMapper", "order-service");
        // a read -> ignored for writes
        DbCall r1 = TestData.dbRead("users", "findById", "com.example.UserMapper", "user-service");

        List<DbCall> calls = Arrays.asList(w1, w2, w3, r1);
        List<DistributedLock> locks = Collections.emptyList();
        List<OptimisticLockInfo> opt = Collections.emptyList();

        CrossProjectAnalyzer cpa = new CrossProjectAnalyzer(calls, locks, opt);

        // table -> write-modules map
        Map<String, Set<String>> map = cpa.buildTableWriteModuleMap();
        Assert.assertEquals(2, map.size(), "two written tables");
        Assert.assertEquals(2, map.get("users").size(), "users written by 2 modules");
        Assert.assertEquals(1, map.get("orders").size(), "orders written by 1 module");

        List<ConcurrencyRisk> risks = cpa.analyzeCrossProjectRisks();
        // Expect: 1 cross-project write risk + 1 missing-distributed-lock risk + 1 missing-optimistic-lock risk = 3
        // (all on `users` since `orders` is single-module)
        long crossWrite = risks.stream()
                .filter(r -> r.getCategory() == RiskCategory.CROSS_PROJECT
                        && r.getTitle().contains("Cross-project concurrent write")).count();
        long missingLock = risks.stream()
                .filter(r -> r.getCategory() == RiskCategory.CROSS_PROJECT
                        && r.getTitle().contains("Missing distributed lock")).count();
        long missingOpt = risks.stream()
                .filter(r -> r.getCategory() == RiskCategory.OPTIMISTIC_LOCK).count();
        Assert.assertEquals(1L, crossWrite, "one cross-project write risk");
        Assert.assertEquals(1L, missingLock, "one missing-dist-lock risk");
        Assert.assertEquals(1L, missingOpt, "one missing-opt-lock risk");
        Assert.assertEquals("users", risks.get(0).getRelatedTable(), "all on users");

        // ---- now add a distributed lock protecting w1 -> missing-lock risk should drop to the unprotected one ----
        DistributedLock lock1 = new DistributedLock(LockType.REDISSON, "LOCK", "user:update",
                "update", "com.example.UserMapper", "user-service",
                false, false, false, true);
        cpa = new CrossProjectAnalyzer(calls, Collections.singletonList(lock1), opt);
        long missingLock2 = cpa.analyzeCrossProjectRisks().stream()
                .filter(r -> r.getCategory() == RiskCategory.CROSS_PROJECT
                        && r.getTitle().contains("Missing distributed lock")).count();
        Assert.assertEquals(1L, missingLock2, "still 1 missing-lock risk (order-service unprotected)");

        // ---- now add optimistic lock on users -> missing-opt risk disappears ----
        OptimisticLockInfo usersOpt = TestData.optLock("users", "com.example.UserEntity", "user-service", "version");
        cpa = new CrossProjectAnalyzer(calls, Collections.emptyList(), Collections.singletonList(usersOpt));
        long missingOpt2 = cpa.analyzeCrossProjectRisks().stream()
                .filter(r -> r.getCategory() == RiskCategory.OPTIMISTIC_LOCK).count();
        Assert.assertEquals(0L, missingOpt2, "opt lock present -> no missing-opt risk");
    }
}
