package com.riskscan.core;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;

/**
 * Discovers every class implementing {@link TestCase} under the test source set,
 * instantiates it, runs it, and reports pass/fail counts.
 *
 * <p>Bound to the Maven {@code test} phase via exec-maven-plugin in {@code pom.xml}.
 * Exits with a non-zero status if any test fails, so {@code mvn test} fails the build.</p>
 *
 * <p>Discovery: scans {@code target/test-classes} for {@code *Test.class} files
 * (and any class whose name contains "Test"), loads them, and runs those that
 * implement {@link TestCase}. This avoids any external test framework dependency.</p>
 */
public final class TestRunner {

    private static int passed = 0;
    private static int failed = 0;
    private static final List<String> FAILURES = new ArrayList<>();

    public static void main(String[] args) throws Exception {
        System.out.println("=== risk-scan-core test suite ===");

        Path testClassesDir = findTestClassesDir();
        List<Class<? extends TestCase>> testClasses = new ArrayList<>();
        collectTestClasses(testClassesDir, testClassesDir, testClasses);

        if (testClasses.isEmpty()) {
            System.out.println("No TestCase implementations found under " + testClassesDir);
            System.exit(0);
        }

        for (Class<? extends TestCase> clazz : testClasses) {
            TestCase tc;
            try {
                tc = clazz.getDeclaredConstructor().newInstance();
            } catch (Exception e) {
                failed++;
                FAILURES.add(clazz.getName() + " :: could not instantiate: " + e);
                continue;
            }
            runOne(tc);
        }

        System.out.println();
        System.out.println("========================================");
        System.out.println("RESULTS: " + passed + " passed, " + failed + " failed"
                + " (of " + (passed + failed) + ")");
        if (!FAILURES.isEmpty()) {
            System.out.println("---- Failures ----");
            for (String f : FAILURES) {
                System.out.println("  ✗ " + f);
            }
        }
        System.out.println("========================================");
        System.exit(failed == 0 ? 0 : 1);
    }

    private static void runOne(TestCase tc) {
        String label = tc.name();
        try {
            tc.run();
            passed++;
            System.out.println("  ✓ " + label);
        } catch (Throwable t) {
            failed++;
            String msg = t.getMessage() == null ? t.toString() : t.getMessage();
            FAILURES.add(label + " :: " + msg);
            System.out.println("  ✗ " + label + "  -> " + msg);
        }
    }

    @SuppressWarnings("unchecked")
    private static void collectTestClasses(Path root, Path currentDir,
                                           List<Class<? extends TestCase>> out) throws IOException {
        if (!Files.isDirectory(currentDir)) {
            return;
        }
        for (Path p : Files.newDirectoryStream(currentDir)) {
            if (Files.isDirectory(p)) {
                collectTestClasses(root, p, out);
            } else {
                String name = p.getFileName().toString();
                if (!name.endsWith(".class") || !name.contains("Test")) {
                    continue;
                }
                if (name.contains("$")) {
                    continue;
                }
                String rel = root.relativize(p).toString().replace('/', '.').replace('\\', '.');
                String className = rel.substring(0, rel.length() - ".class".length());
                try {
                    Class<?> c = Class.forName(className);
                    if (TestCase.class.isAssignableFrom(c) && !c.isInterface()
                            && !java.lang.reflect.Modifier.isAbstract(c.getModifiers())) {
                        out.add((Class<? extends TestCase>) c);
                    }
                } catch (ClassNotFoundException | NoClassDefFoundError ignore) {
                    // not on classpath; skip
                }
            }
        }
    }

    private static Path findTestClassesDir() {
        // 1) explicit arg
        // 2) system property
        // 3) default target/test-classes relative to CWD
        String prop = System.getProperty("testClassesDir");
        if (prop != null) {
            return Paths.get(prop);
        }
        return Paths.get("target", "test-classes");
    }

    /** Allow running from a packaged jar (read the class index resource). */
    @SuppressWarnings("unused")
    private static List<String> readIndex() throws IOException {
        List<String> out = new ArrayList<>();
        InputStream is = TestRunner.class.getResourceAsStream("/test-classes.txt");
        if (is == null) {
            return out;
        }
        try (BufferedReader r = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                out.add(line.trim());
            }
        }
        return out;
    }
}
