package com.riskscan.core;

/**
 * A single test case (one logical test). Implementations live in the test source
 * set and are discovered by {@link TestRunner} via reflection.
 */
public interface TestCase {

    /** Human-readable label, e.g. "WriteConflictDetector detects uncoordinated writers". */
    String name();

    /** Run the test, calling {@link Assert} methods. Throw {@link AssertionError} on failure. */
    void run() throws Exception;
}
