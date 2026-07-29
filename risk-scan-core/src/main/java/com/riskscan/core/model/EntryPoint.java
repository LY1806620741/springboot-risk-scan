package com.riskscan.core.model;

import java.util.Objects;

/**
 * A program entry point: HTTP controller method, scheduled task, event listener,
 * MQ listener, or main().
 *
 * <p>This core model is PSI-free; the live-plugin wraps it with an optional
 * {@code PsiMethod} reference for navigation.</p>
 */
public final class EntryPoint {
    private final String methodName;
    private final String className;
    private final String type;
    private final String moduleName;
    /** HTTP path / cron expression / queue name, depending on {@link #type}. */
    private final String triggerDescriptor;

    public EntryPoint(String methodName, String className, String type, String moduleName) {
        this(methodName, className, type, moduleName, null);
    }

    public EntryPoint(String methodName, String className, String type, String moduleName, String triggerDescriptor) {
        this.methodName = methodName;
        this.className = className;
        this.type = type;
        this.moduleName = moduleName;
        this.triggerDescriptor = triggerDescriptor;
    }

    public String getMethodName() { return methodName; }
    public String getClassName() { return className; }
    public String getType() { return type; }
    public String getModuleName() { return moduleName; }
    public String getTriggerDescriptor() { return triggerDescriptor; }

    /** Stable identity used for de-duplication and map keys. */
    public String key() {
        return className + "." + methodName;
    }

    /** True if this entry point can be invoked concurrently by external callers. */
    public boolean isConcurrent() {
        if (type == null) return false;
        String t = type.toUpperCase();
        return t.contains("MAPPING") || t.equals("MAIN") || t.contains("LISTENER")
                || t.equals("SCHEDULED") || t.equals("CONTROLLER_METHOD");
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof EntryPoint)) return false;
        EntryPoint that = (EntryPoint) o;
        return Objects.equals(key(), that.key()) && Objects.equals(moduleName, that.moduleName);
    }

    @Override
    public int hashCode() {
        return Objects.hash(key(), moduleName);
    }

    @Override
    public String toString() {
        return "[" + type + "] " + key() + " (" + moduleName + ")";
    }
}
