package com.riskscan.core;

import java.util.Objects;

/**
 * Minimal assertion helper for the self-contained test suite.
 * Throws {@link AssertionError} on failure (just like JUnit), so {@link TestRunner}
 * can catch it, record the failure, and continue with the next test.
 *
 * <p>This exists so the test suite has zero external dependencies and runs in any
 * environment (including fully offline sandboxes with an empty Maven cache).</p>
 */
public final class Assert {

    private Assert() {}

    public static void assertTrue(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError("expected true: " + message);
        }
    }

    public static void assertFalse(boolean condition, String message) {
        if (condition) {
            throw new AssertionError("expected false: " + message);
        }
    }

    public static void assertEquals(Object expected, Object actual, String message) {
        if (!Objects.equals(expected, actual)) {
            throw new AssertionError(message + " - expected <" + expected + "> but was <" + actual + ">");
        }
    }

    public static void assertEquals(int expected, int actual, String message) {
        if (expected != actual) {
            throw new AssertionError(message + " - expected <" + expected + "> but was <" + actual + ">");
        }
    }

    public static void assertEquals(long expected, long actual, String message) {
        if (expected != actual) {
            throw new AssertionError(message + " - expected <" + expected + "> but was <" + actual + ">");
        }
    }

    public static void assertNotNull(Object o, String message) {
        if (o == null) {
            throw new AssertionError("expected non-null: " + message);
        }
    }

    public static void assertNull(Object o, String message) {
        if (o != null) {
            throw new AssertionError("expected null but was <" + o + ">: " + message);
        }
    }

    public static void assertContains(String haystack, String needle, String message) {
        if (haystack == null || !haystack.contains(needle)) {
            throw new AssertionError(message + " - expected <" + haystack + "> to contain <" + needle + ">");
        }
    }

    public static void fail(String message) {
        throw new AssertionError(message);
    }
}
