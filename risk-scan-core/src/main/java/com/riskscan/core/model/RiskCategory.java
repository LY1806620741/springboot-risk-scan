package com.riskscan.core.model;

/**
 * Functional category of a concurrency / consistency risk.
 */
public enum RiskCategory {
    /** Two or more modules / branches write the same table without coordination. */
    CROSS_PROJECT,
    /** Distributed lock usage issues (leak, native redis lock, missing lock). */
    DISTRIBUTED_LOCK,
    /** Optimistic lock missing or misused. */
    OPTIMISTIC_LOCK,
    /** Race condition on shared state / multi-write without transaction. */
    RACE_CONDITION,
    /** Static mutable field shared across threads. */
    STATIC_STATE,
    /** Singleton Spring Bean holding mutable instance state. */
    SINGLETON_THREAD_SAFETY,
    /** Transaction isolation / long transaction issues. */
    TRANSACTION,
    /** Multiple locks acquired, possible deadlock. */
    LOCK_ORDER,
    /** Missing synchronization on thread entry points. */
    SYNCHRONIZATION,
    /** CAS lock usage issues (AtomicReference / setIfAbsent). */
    CAS_LOCK,
    /** Two logical branches conflict on the same write target. */
    BRANCH_CONFLICT,
    /** Data-flow / consistency issue across the call chain. */
    DATA_FLOW
}
