package com.riskscan.core.model;

/**
 * Kind of locking / coordination mechanism detected.
 */
public enum LockType {
    /** Redisson RLock (recommended). */
    REDISSON,
    /** Native RedisTemplate setIfAbsent-based lock (fragile). */
    REDIS_TEMPLATE,
    /** JVM-level CAS: AtomicReference.compareAndSet / getAndSet / LongAdder etc. */
    CAS,
    /** JPA / MyBatis-Plus @Version optimistic lock. */
    OPTIMISTIC,
    /** JVM synchronized / ReentrantLock. */
    JVM,
    UNKNOWN;

    public boolean isDistributed() {
        return this == REDISSON || this == REDIS_TEMPLATE;
    }
}
