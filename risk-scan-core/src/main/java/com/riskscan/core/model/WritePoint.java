package com.riskscan.core.model;

import java.util.Objects;

/**
 * A first-class database WRITE point: a specific {@link DbCall} that mutates data,
 * together with the entry point that reaches it and the coordination (lock / tx)
 * observed along the way.
 *
 * <p>Write points are the anchor for branch-conflict detection: two write points
 * hitting the same table from different entry points without shared coordination
 * form a {@link ConflictPoint}.</p>
 */
public final class WritePoint {
    private final String entryPointKey;
    private final String entryPointType;
    private final String moduleName;
    private final DbCall dbCall;
    /** True if some lock (distributed / CAS / optimistic) protects this write. */
    private final boolean protectedByLock;
    /** True if the write runs inside a transaction. */
    private final boolean inTransaction;

    public WritePoint(String entryPointKey, String entryPointType, String moduleName,
                      DbCall dbCall, boolean protectedByLock, boolean inTransaction) {
        this.entryPointKey = entryPointKey;
        this.entryPointType = entryPointType;
        this.moduleName = moduleName;
        this.dbCall = dbCall;
        this.protectedByLock = protectedByLock;
        this.inTransaction = inTransaction;
    }

    public String getEntryPointKey() { return entryPointKey; }
    public String getEntryPointType() { return entryPointType; }
    public String getModuleName() { return moduleName; }
    public DbCall getDbCall() { return dbCall; }
    public boolean isProtectedByLock() { return protectedByLock; }
    public boolean isInTransaction() { return inTransaction; }

    /** The table being written. */
    public String table() {
        return dbCall.getTableName();
    }

    /** Identity for de-duplication. */
    public String key() {
        return entryPointKey + "->" + dbCall.key();
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof WritePoint)) return false;
        return Objects.equals(key(), ((WritePoint) o).key());
    }

    @Override
    public int hashCode() {
        return Objects.hash(key());
    }

    @Override
    public String toString() {
        return "WritePoint{" + entryPointKey + " -> " + dbCall
                + ", lock=" + protectedByLock + ", tx=" + inTransaction + '}';
    }
}
