package com.riskscan.core.model;

import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * A data-flow descriptor: how a piece of data travels from an entry point through
 * intermediate methods down to a DB write (or read). Used to answer "where does
 * the value that ends up in column X come from, and who else writes that column?".
 */
public final class DataFlow {
    /** Ordered list of method keys forming the path: entryPoint -&gt; ... -&gt; writer. */
    private final List<String> path;
    private final EntryPoint entryPoint;
    private final DbCall sink;
    /** Human-readable label for the data item flowing (e.g. "userId", "order.status"). */
    private final String dataItem;
    /** Other entry points that also write the same sink target (the conflict peers). */
    private final List<String> conflictPeers;

    public DataFlow(List<String> path, EntryPoint entryPoint, DbCall sink, String dataItem, List<String> conflictPeers) {
        this.path = path == null ? Collections.emptyList() : Collections.unmodifiableList(path);
        this.entryPoint = entryPoint;
        this.sink = sink;
        this.dataItem = dataItem;
        this.conflictPeers = conflictPeers == null ? Collections.emptyList() : Collections.unmodifiableList(conflictPeers);
    }

    public List<String> getPath() { return path; }
    public EntryPoint getEntryPoint() { return entryPoint; }
    public DbCall getSink() { return sink; }
    public String getDataItem() { return dataItem; }
    public List<String> getConflictPeers() { return conflictPeers; }

    public boolean hasConflict() {
        return !conflictPeers.isEmpty();
    }

    public String key() {
        return entryPoint.key() + "->" + sink.key() + ":" + dataItem;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof DataFlow)) return false;
        return Objects.equals(key(), ((DataFlow) o).key());
    }

    @Override
    public int hashCode() {
        return Objects.hash(key());
    }

    @Override
    public String toString() {
        return "DataFlow{" + String.join(" -> ", path) + " :: " + dataItem
                + (hasConflict() ? " [CONFLICT with " + conflictPeers + "]" : "") + '}';
    }
}
