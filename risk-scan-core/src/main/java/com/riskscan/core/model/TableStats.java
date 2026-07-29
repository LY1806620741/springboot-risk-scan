package com.riskscan.core.model;

import java.util.Collections;
import java.util.Set;

/**
 * Aggregated access statistics for a single table across all modules.
 */
public final class TableStats {
    private final String tableName;
    private final int readCount;
    private final int writeCount;
    private final Set<String> modules;
    private final Set<String> writeModules;
    private final boolean hasOptimisticLock;
    private final boolean hasDistributedLock;

    public TableStats(String tableName, int readCount, int writeCount, Set<String> modules,
                      Set<String> writeModules, boolean hasOptimisticLock, boolean hasDistributedLock) {
        this.tableName = tableName;
        this.readCount = readCount;
        this.writeCount = writeCount;
        this.modules = modules == null ? Collections.emptySet() : Collections.unmodifiableSet(modules);
        this.writeModules = writeModules == null ? Collections.emptySet() : Collections.unmodifiableSet(writeModules);
        this.hasOptimisticLock = hasOptimisticLock;
        this.hasDistributedLock = hasDistributedLock;
    }

    public String getTableName() { return tableName; }
    public int getReadCount() { return readCount; }
    public int getWriteCount() { return writeCount; }
    public Set<String> getModules() { return modules; }
    public Set<String> getWriteModules() { return writeModules; }
    public boolean hasOptimisticLock() { return hasOptimisticLock; }
    public boolean hasDistributedLock() { return hasDistributedLock; }

    /** True if the table is written by 2+ modules - a cross-project hotspot. */
    public boolean isCrossProjectWrite() {
        return writeModules.size() >= 2;
    }
}
