package com.riskscan.core.model;

import java.util.Objects;

/**
 * A single database access point detected in the code.
 * Includes the table, operation, owning method, framework, transaction / lock context.
 */
public final class DbCall {
    private final String tableName;
    private final DbOperation operation;
    private final String methodName;
    private final String className;
    private final String moduleName;
    private final String framework;
    private final String sql;
    private final boolean hasTransaction;
    private final boolean hasOptimisticLock;
    private final boolean hasDistributedLock;

    public DbCall(String tableName, DbOperation operation, String methodName, String className,
                  String moduleName, String framework, String sql, boolean hasTransaction,
                  boolean hasOptimisticLock, boolean hasDistributedLock) {
        this.tableName = tableName;
        this.operation = operation;
        this.methodName = methodName;
        this.className = className;
        this.moduleName = moduleName;
        this.framework = framework;
        this.sql = sql;
        this.hasTransaction = hasTransaction;
        this.hasOptimisticLock = hasOptimisticLock;
        this.hasDistributedLock = hasDistributedLock;
    }

    public String getTableName() { return tableName; }
    public DbOperation getOperation() { return operation; }
    public String getMethodName() { return methodName; }
    public String getClassName() { return className; }
    public String getModuleName() { return moduleName; }
    public String getFramework() { return framework; }
    public String getSql() { return sql; }
    public boolean hasTransaction() { return hasTransaction; }
    public boolean hasOptimisticLock() { return hasOptimisticLock; }
    public boolean hasDistributedLock() { return hasDistributedLock; }

    public boolean isWrite() {
        return operation != null && operation.isWrite();
    }

    /** Identity for de-duplication: same table+operation+method. */
    public String key() {
        return tableName + ":" + operation + ":" + className + "." + methodName;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof DbCall)) return false;
        DbCall dbCall = (DbCall) o;
        return Objects.equals(key(), dbCall.key());
    }

    @Override
    public int hashCode() {
        return Objects.hash(key());
    }

    @Override
    public String toString() {
        return "[" + operation + "] " + tableName + " @ " + className + "." + methodName + " (" + framework + ")";
    }
}
