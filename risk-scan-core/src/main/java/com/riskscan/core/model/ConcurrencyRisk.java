package com.riskscan.core.model;

import java.util.Objects;

/**
 * A detected concurrency / consistency risk, ready to be displayed or exported.
 */
public final class ConcurrencyRisk {
    private final String title;
    private final RiskLevel level;
    private final RiskCategory category;
    private final String description;
    private final String suggestion;
    private final String location;
    private final String moduleName;
    private final String className;
    private final String methodName;
    private final String relatedTable;

    public ConcurrencyRisk(String title, RiskLevel level, RiskCategory category, String description,
                           String suggestion, String location, String moduleName,
                           String className, String methodName, String relatedTable) {
        this.title = title;
        this.level = level;
        this.category = category;
        this.description = description;
        this.suggestion = suggestion;
        this.location = location;
        this.moduleName = moduleName;
        this.className = className;
        this.methodName = methodName;
        this.relatedTable = relatedTable;
    }

    public String getTitle() { return title; }
    public RiskLevel getLevel() { return level; }
    public RiskCategory getCategory() { return category; }
    public String getDescription() { return description; }
    public String getSuggestion() { return suggestion; }
    public String getLocation() { return location; }
    public String getModuleName() { return moduleName; }
    public String getClassName() { return className; }
    public String getMethodName() { return methodName; }
    public String getRelatedTable() { return relatedTable; }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof ConcurrencyRisk)) return false;
        ConcurrencyRisk that = (ConcurrencyRisk) o;
        return Objects.equals(title, that.title) && Objects.equals(location, that.location)
                && category == that.category;
    }

    @Override
    public int hashCode() {
        return Objects.hash(title, location, category);
    }
}
