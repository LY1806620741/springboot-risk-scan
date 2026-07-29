package com.riskscan.core.util;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Shared naming helpers (table inference, camel-&gt;snake, SQL table extraction).
 * Pure functions, no PSI dependency.
 */
public final class NameUtil {

    private static final Pattern CAMEL_PATTERN = Pattern.compile("([a-z])([A-Z])");
    private static final Pattern TABLE_FROM_SQL =
            Pattern.compile("(?i)(?:from|update|into)\\s+`?(\\w+)`?");

    private NameUtil() {}

    /** {@code OrderMapper -&gt; order}, {@code UserRepository -&gt; user}. */
    public static String camelToSnake(String camel) {
        if (camel == null || camel.isEmpty()) {
            return "";
        }
        return CAMEL_PATTERN.matcher(camel).replaceAll("$1_$2").toLowerCase(Locale.ROOT);
    }

    /**
     * Returns true if the lock key mentions the table (or its singular form).
     * E.g. key {@code "user:update:1"} matches table {@code "users"} (singular {@code "user"}).
     */
    public static boolean lockKeyMentionsTable(String lockKey, String tableName) {
        if (lockKey == null || tableName == null || tableName.isEmpty()) {
            return false;
        }
        String k = lockKey.toLowerCase(Locale.ROOT);
        String t = tableName.toLowerCase(Locale.ROOT);
        if (k.contains(t)) {
            return true;
        }
        String singular = t.endsWith("s") ? t.substring(0, t.length() - 1) : t;
        return singular.length() >= 2 && k.contains(singular);
    }

    /** Strip Mapper / Dao / Repository suffix and convert to snake_case. */
    public static String inferTableNameFromMapperOrRepo(String className) {
        if (className == null) {
            return "unknown";
        }
        String entity = className;
        for (String suffix : new String[]{"Mapper", "Dao", "Repository", "Repo"}) {
            if (entity.endsWith(suffix)) {
                entity = entity.substring(0, entity.length() - suffix.length());
                break;
            }
        }
        return camelToSnake(entity);
    }

    /** Extract the first table name from a SQL string, or null if not found. */
    public static String extractTableFromSql(String sql) {
        if (sql == null) {
            return null;
        }
        java.util.regex.Matcher m = TABLE_FROM_SQL.matcher(sql);
        if (m.find()) {
            return m.group(1);
        }
        return null;
    }

    /**
     * Infer the DB operation from a method name (MyBatis / JPA convention).
     */
    public static String inferOperationByMethodName(String methodName) {
        if (methodName == null) {
            return "UNKNOWN";
        }
        String n = methodName.toLowerCase(Locale.ROOT);
        if (n.startsWith("select") || n.startsWith("find") || n.startsWith("get")
                || n.startsWith("query") || n.startsWith("list") || n.startsWith("count")
                || n.startsWith("exists")) {
            return "SELECT";
        }
        if (n.startsWith("insert") || n.startsWith("save") || n.startsWith("add")
                || n.startsWith("create") || n.startsWith("persist")) {
            return "INSERT";
        }
        if (n.startsWith("update") || n.startsWith("modify") || n.startsWith("merge")
                || n.startsWith("set")) {
            return "UPDATE";
        }
        if (n.startsWith("delete") || n.startsWith("remove")) {
            return "DELETE";
        }
        return "UNKNOWN";
    }
}
