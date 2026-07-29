package com.riskscan.core.model;

/**
 * Normalized database operation type.
 */
public enum DbOperation {
    SELECT,
    INSERT,
    UPDATE,
    DELETE,
    /** JDBC executeUpdate-style: could be UPDATE / INSERT / DELETE, exact kind not statically known. */
    MIXED_WRITE,
    OTHER,
    UNKNOWN;

    /** True when this operation mutates data. */
    public boolean isWrite() {
        return this == INSERT || this == UPDATE || this == DELETE || this == MIXED_WRITE;
    }

    /** Parse a free-form operation string (as produced by the detectors) into the enum. */
    public static DbOperation fromString(String raw) {
        if (raw == null) {
            return UNKNOWN;
        }
        String s = raw.trim().toUpperCase();
        switch (s) {
            case "SELECT":
                return SELECT;
            case "INSERT":
                return INSERT;
            case "UPDATE":
                return UPDATE;
            case "DELETE":
                return DELETE;
            case "UPDATE/INSERT/DELETE":
            case "MIXED_WRITE":
                return MIXED_WRITE;
            case "OTHER":
                return OTHER;
            default:
                return UNKNOWN;
        }
    }
}
