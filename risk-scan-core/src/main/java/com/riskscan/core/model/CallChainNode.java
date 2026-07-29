package com.riskscan.core.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * One node in a call chain tree. The root is the entry point; children are the
 * methods it calls; leaves that hit the DB carry a {@link DbCall}.
 *
 * <p>This richer tree (vs. the original flat {@code CallChain}) lets the UI render
 * the full path entry -&gt; service -&gt; mapper and supports data-flow tracking.</p>
 */
public final class CallChainNode {
    private final String methodKey;        // e.g. "com.example.service.UserService.updateUser"
    private final String displayName;      // short name for UI
    private final String moduleName;
    private final DbCall dbCall;           // non-null only on DB-leaf nodes
    private final boolean transactional;   // whether @Transactional observed at this frame
    private final List<CallChainNode> children;

    public CallChainNode(String methodKey, String displayName, String moduleName,
                         DbCall dbCall, boolean transactional) {
        this.methodKey = methodKey;
        this.displayName = displayName;
        this.moduleName = moduleName;
        this.dbCall = dbCall;
        this.transactional = transactional;
        this.children = new ArrayList<>();
    }

    public String getMethodKey() { return methodKey; }
    public String getDisplayName() { return displayName; }
    public String getModuleName() { return moduleName; }
    public DbCall getDbCall() { return dbCall; }
    public boolean isDbLeaf() { return dbCall != null; }
    public boolean isTransactional() { return transactional; }

    public List<CallChainNode> getChildren() {
        return Collections.unmodifiableList(children);
    }

    public CallChainNode addChild(CallChainNode child) {
        children.add(child);
        return child;
    }

    /** Flatten the subtree into a list of DB leaves (depth-first). */
    public List<DbCall> collectDbCalls() {
        List<DbCall> result = new ArrayList<>();
        collectDbCalls(result);
        return result;
    }

    private void collectDbCalls(List<DbCall> out) {
        if (dbCall != null) {
            out.add(dbCall);
        }
        for (CallChainNode child : children) {
            child.collectDbCalls(out);
        }
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof CallChainNode)) return false;
        return Objects.equals(methodKey, ((CallChainNode) o).methodKey);
    }

    @Override
    public int hashCode() {
        return Objects.hash(methodKey);
    }
}
