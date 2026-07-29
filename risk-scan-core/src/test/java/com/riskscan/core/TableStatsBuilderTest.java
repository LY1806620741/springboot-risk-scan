package com.riskscan.core;

import com.riskscan.core.analyze.TableStatsBuilder;
import com.riskscan.core.model.DbCall;
import com.riskscan.core.model.DbOperation;
import com.riskscan.core.model.DistributedLock;
import com.riskscan.core.model.LockType;
import com.riskscan.core.model.OptimisticLockInfo;
import com.riskscan.core.model.TableStats;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** Tests for {@link TableStatsBuilder}. */
public class TableStatsBuilderTest implements TestCase {

    @Override public String name() { return "TableStatsBuilder: aggregate reads/writes/modules/locks"; }

    @Override public void run() {
        DbCall r1 = TestData.dbRead("users", "findById", "com.example.UserMapper", "user-service");
        DbCall r2 = TestData.dbRead("orders", "findById", "com.example.OrderMapper", "order-service");
        DbCall w1 = TestData.dbWrite("users", DbOperation.UPDATE, "update", "com.example.UserMapper", "user-service");
        DbCall w2 = TestData.dbWrite("users", DbOperation.INSERT, "insert", "com.example.UserMapper", "order-service");
        DbCall w3 = TestData.dbWrite("orders", DbOperation.DELETE, "delete", "com.example.OrderMapper", "order-service");
        // unknown table ignored
        DbCall unknown = TestData.dbWrite("unknown", DbOperation.UPDATE, "u", "c", "m");

        List<DbCall> calls = Arrays.asList(r1, r2, w1, w2, w3, unknown);
        List<DistributedLock> locks = Collections.singletonList(
                new DistributedLock(LockType.REDISSON, "LOCK", "user:update:1",
                        "update", "com.example.UserService", "user-service",
                        false, false, false, true));
        List<OptimisticLockInfo> optLocks = Collections.singletonList(
                TestData.optLock("users", "com.example.UserEntity", "user-service", "version"));

        List<TableStats> stats = TableStatsBuilder.build(calls, locks, optLocks);

        // sorted by writeCount desc; "users" has 2 writes, "orders" has 1
        Assert.assertEquals(2, stats.size(), "two non-unknown tables");
        TableStats users = stats.get(0);
        Assert.assertEquals("users", users.getTableName(), "first table is users (more writes)");
        Assert.assertEquals(1, users.getReadCount(), "users reads=1");
        Assert.assertEquals(2, users.getWriteCount(), "users writes=2");
        Assert.assertEquals(2, users.getModules().size(), "users touched by 2 modules");
        Assert.assertEquals(2, users.getWriteModules().size(), "users written by 2 modules");
        Assert.assertTrue(users.isCrossProjectWrite(), "users is cross-project write");
        Assert.assertTrue(users.hasOptimisticLock(), "users has opt lock");
        Assert.assertTrue(users.hasDistributedLock(), "users has dist lock (key contains 'user')");

        TableStats orders = stats.get(1);
        Assert.assertEquals("orders", orders.getTableName(), "second table is orders");
        Assert.assertEquals(1, orders.getReadCount(), "orders reads=1");
        Assert.assertEquals(1, orders.getWriteCount(), "orders writes=1");
        Assert.assertFalse(orders.hasOptimisticLock(), "orders has no opt lock");
        Assert.assertFalse(orders.hasDistributedLock(), "orders has no dist lock (key doesn't contain 'orders')");
        Assert.assertFalse(orders.isCrossProjectWrite(), "orders single-module write");

        // empty input
        Assert.assertEquals(0, TableStatsBuilder.build(null, null, null).size(), "empty -> empty");
    }
}
