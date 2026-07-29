package com.riskscan.core.model;

import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * A call chain rooted at an entry point. Holds both the legacy flat list of
 * {@link DbCall}s and the richer {@link CallChainNode} tree (which may be null
 * when only flat data is available).
 */
public final class CallChain {
    private final String entryPoint;
    private final List<DbCall> dbCalls;
    private final CallChainNode root;

    public CallChain(String entryPoint, List<DbCall> dbCalls) {
        this(entryPoint, dbCalls, null);
    }

    public CallChain(String entryPoint, List<DbCall> dbCalls, CallChainNode root) {
        this.entryPoint = entryPoint;
        this.dbCalls = dbCalls == null ? Collections.emptyList() : Collections.unmodifiableList(dbCalls);
        this.root = root;
    }

    public String getEntryPoint() { return entryPoint; }
    public List<DbCall> getDbCalls() { return dbCalls; }
    public CallChainNode getRoot() { return root; }

    public boolean hasTree() { return root != null; }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof CallChain)) return false;
        return Objects.equals(entryPoint, ((CallChain) o).entryPoint);
    }

    @Override
    public int hashCode() {
        return Objects.hash(entryPoint);
    }
}
