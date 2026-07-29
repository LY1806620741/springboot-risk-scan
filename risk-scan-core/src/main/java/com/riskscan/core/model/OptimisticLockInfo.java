package com.riskscan.core.model;

import java.util.Objects;

/**
 * Detected optimistic-lock usage (JPA @Version, MyBatis-Plus @Version, or MyBatis
 * SQL pattern {@code version = version + 1 where version = ?}).
 */
public final class OptimisticLockInfo {
    private final String tableName;
    private final String lockType;
    private final String methodName;
    private final String className;
    private final String moduleName;
    private final String versionField;

    public OptimisticLockInfo(String tableName, String lockType, String methodName, String className,
                              String moduleName, String versionField) {
        this.tableName = tableName;
        this.lockType = lockType;
        this.methodName = methodName;
        this.className = className;
        this.moduleName = moduleName;
        this.versionField = versionField;
    }

    public String getTableName() { return tableName; }
    public String getLockType() { return lockType; }
    public String getMethodName() { return methodName; }
    public String getClassName() { return className; }
    public String getModuleName() { return moduleName; }
    public String getVersionField() { return versionField; }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof OptimisticLockInfo)) return false;
        OptimisticLockInfo that = (OptimisticLockInfo) o;
        return Objects.equals(tableName, that.tableName)
                && Objects.equals(className, that.className)
                && Objects.equals(methodName, that.methodName);
    }

    @Override
    public int hashCode() {
        return Objects.hash(tableName, className, methodName);
    }
}
