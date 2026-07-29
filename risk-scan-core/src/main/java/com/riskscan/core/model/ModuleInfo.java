package com.riskscan.core.model;

import java.util.Objects;

/**
 * Lightweight info about a discovered module / sub-module.
 * Immutable value object.
 */
public final class ModuleInfo {
    private final String name;
    private final String path;
    private final int entryPointCount;
    private final int dbCallCount;
    private final int riskCount;

    public ModuleInfo(String name, String path, int entryPointCount, int dbCallCount, int riskCount) {
        this.name = name;
        this.path = path;
        this.entryPointCount = entryPointCount;
        this.dbCallCount = dbCallCount;
        this.riskCount = riskCount;
    }

    public String getName() { return name; }
    public String getPath() { return path; }
    public int getEntryPointCount() { return entryPointCount; }
    public int getDbCallCount() { return dbCallCount; }
    public int getRiskCount() { return riskCount; }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof ModuleInfo)) return false;
        ModuleInfo that = (ModuleInfo) o;
        return Objects.equals(name, that.name) && Objects.equals(path, that.path);
    }

    @Override
    public int hashCode() {
        return Objects.hash(name, path);
    }

    @Override
    public String toString() {
        return "ModuleInfo{name='" + name + "', entryPoints=" + entryPointCount
                + ", dbCalls=" + dbCallCount + ", risks=" + riskCount + '}';
    }
}
