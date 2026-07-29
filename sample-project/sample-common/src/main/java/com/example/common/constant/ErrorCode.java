package com.example.common.constant;

/**
 * Shared error codes used by both sample services so failures can be
 * interpreted uniformly by callers.
 */
public final class ErrorCode {

    private ErrorCode() {}

    public static final int OK              = 0;
    public static final int NOT_FOUND       = 40400;
    public static final int CONFLICT        = 40900;
    public static final int LOCK_BUSY       = 40901;
    public static final int OPT_LOCK_FAIL   = 40902;
    public static final int INTERNAL_ERROR  = 50000;
}
