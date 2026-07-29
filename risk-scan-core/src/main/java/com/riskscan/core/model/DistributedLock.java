package com.riskscan.core.model;

import java.util.Objects;

/**
 * A lock / coordination primitive detected in code.
 * Covers Redisson RLock, RedisTemplate setIfAbsent, JVM CAS (Atomic*), and @Version.
 */
public final class DistributedLock {
    private final LockType lockType;
    private final String operation;       // ACQUIRE / LOCK / TRY_LOCK / UNLOCK / CAS / SET_IF_ABSENT
    private final String lockKey;         // raw key expression as written in code (may be null)
    private final String methodName;
    private final String className;
    private final String moduleName;
    private final boolean hasTryLock;
    private final boolean hasTimeout;
    private final boolean inFinally;
    private final boolean hasUnlock;

    public DistributedLock(LockType lockType, String operation, String lockKey, String methodName,
                           String className, String moduleName, boolean hasTryLock, boolean hasTimeout,
                           boolean inFinally, boolean hasUnlock) {
        this.lockType = lockType;
        this.operation = operation;
        this.lockKey = lockKey;
        this.methodName = methodName;
        this.className = className;
        this.moduleName = moduleName;
        this.hasTryLock = hasTryLock;
        this.hasTimeout = hasTimeout;
        this.inFinally = inFinally;
        this.hasUnlock = hasUnlock;
    }

    public LockType getLockType() { return lockType; }
    public String getOperation() { return operation; }
    public String getLockKey() { return lockKey; }
    public String getMethodName() { return methodName; }
    public String getClassName() { return className; }
    public String getModuleName() { return moduleName; }
    public boolean hasTryLock() { return hasTryLock; }
    public boolean hasTimeout() { return hasTimeout; }
    public boolean isInFinally() { return inFinally; }
    public boolean hasUnlock() { return hasUnlock; }

    public String key() {
        return lockType + ":" + operation + ":" + className + "." + methodName + ":" + lockKey;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof DistributedLock)) return false;
        return Objects.equals(key(), ((DistributedLock) o).key());
    }

    @Override
    public int hashCode() {
        return Objects.hash(key());
    }

    @Override
    public String toString() {
        return "[" + lockType + "] " + operation + " key=" + lockKey
                + " @ " + className + "." + methodName
                + " (try=" + hasTryLock + ",timeout=" + hasTimeout
                + ",finally=" + inFinally + ",unlock=" + hasUnlock + ")";
    }
}
