package com.riskscan.core;

import com.riskscan.core.model.DbCall;
import com.riskscan.core.model.DbOperation;
import com.riskscan.core.model.DistributedLock;
import com.riskscan.core.model.LockType;
import com.riskscan.core.model.OptimisticLockInfo;
import com.riskscan.core.model.WritePoint;

/** Fluent builders for constructing sample model objects in tests. */
final class TestData {

    private TestData() {}

    static DbCall dbRead(String table, String method, String cls, String module) {
        return new DbCall(table, DbOperation.SELECT, method, cls, module, "MyBatis",
                "SELECT * FROM " + table, false, false, false);
    }

    static DbCall dbWrite(String table, DbOperation op, String method, String cls, String module) {
        return new DbCall(table, op, method, cls, module, "MyBatis",
                "UPDATE " + table + " SET ...", false, false, false);
    }

    static DbCall dbWrite(String table, DbOperation op, String method, String cls, String module,
                          boolean tx, boolean optLock, boolean distLock) {
        return new DbCall(table, op, method, cls, module, "MyBatis",
                "UPDATE " + table + " SET ...", tx, optLock, distLock);
    }

    static WritePoint wp(String entryKey, String entryType, String module, DbCall call,
                         boolean locked, boolean tx) {
        return new WritePoint(entryKey, entryType, module, call, locked, tx);
    }

    static DistributedLock redissonLock(String method, String cls, String module, String key,
                                        boolean tryLock, boolean timeout, boolean inFinally, boolean unlock) {
        return new DistributedLock(LockType.REDISSON, tryLock ? "TRY_LOCK" : "LOCK",
                key, method, cls, module, tryLock, timeout, inFinally, unlock);
    }

    static DistributedLock redisLock(String method, String cls, String module, String key,
                                     boolean inFinally, boolean unlock) {
        return new DistributedLock(LockType.REDIS_TEMPLATE, "SET_IF_ABSENT",
                key, method, cls, module, true, false, inFinally, unlock);
    }

    static DistributedLock casLock(String method, String cls, String module, String key,
                                   boolean unlock) {
        return new DistributedLock(LockType.CAS, "CAS", key, method, cls, module,
                false, false, false, unlock);
    }

    static OptimisticLockInfo optLock(String table, String cls, String module, String field) {
        return new OptimisticLockInfo(table, "JPA @Version", "", cls, module, field);
    }
}
