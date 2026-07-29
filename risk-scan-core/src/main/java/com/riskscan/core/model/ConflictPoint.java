package com.riskscan.core.model;

import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * A conflict between two (or more) logical branches that write the same target
 * (table or shared in-memory state) without a shared coordination mechanism.
 *
 * <p>"Logical branches" = distinct entry points (HTTP endpoints, scheduled tasks,
 * listeners...) that flow into write operations on the same target. If they don't
 * share a distributed lock / CAS / optimistic lock on that target, they conflict.</p>
 */
public final class ConflictPoint {
    /** What is being fought over. */
    public enum TargetKind {
        DB_TABLE,
        SHARED_STATE,
        REDIS_KEY
    }

    private final String target;
    private final TargetKind targetKind;
    private final List<WritePoint> writers;
    /** True if every writer is protected by a coordination mechanism of the same kind. */
    private final boolean coordinated;
    private final String reason;

    public ConflictPoint(String target, TargetKind targetKind, List<WritePoint> writers,
                         boolean coordinated, String reason) {
        this.target = target;
        this.targetKind = targetKind;
        this.writers = writers == null ? Collections.emptyList() : Collections.unmodifiableList(writers);
        this.coordinated = coordinated;
        this.reason = reason;
    }

    public String getTarget() { return target; }
    public TargetKind getTargetKind() { return targetKind; }
    public List<WritePoint> getWriters() { return writers; }
    public boolean isCoordinated() { return coordinated; }
    public String getReason() { return reason; }

    /** Number of distinct branches writing the target. */
    public int branchCount() {
        return (int) writers.stream().map(WritePoint::getEntryPointKey).distinct().count();
    }

    public String key() {
        return targetKind + ":" + target + ":" + writers.size();
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof ConflictPoint)) return false;
        ConflictPoint that = (ConflictPoint) o;
        return Objects.equals(target, that.target) && targetKind == that.targetKind
                && Objects.equals(writers, that.writers);
    }

    @Override
    public int hashCode() {
        return Objects.hash(target, targetKind, writers);
    }

    @Override
    public String toString() {
        return "Conflict{" + targetKind + ":" + target
                + ", branches=" + branchCount()
                + ", coordinated=" + coordinated + '}';
    }
}
