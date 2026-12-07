package com.hmdm.testsupport;

import java.io.File;

import static org.junit.Assert.fail;

/** The repository root, for tests that read files outside the module (sources, {@code proto/vectors}). */
public final class RepoRoot {
    private RepoRoot() {
    }

    /** Surefire runs with the module dir (common/) as basedir; the repo root is its parent. */
    public static File get() {
        File module = new File(System.getProperty("basedir", System.getProperty("user.dir"))).getAbsoluteFile();
        File root = module.getParentFile();
        if (root == null || !new File(root, "pom.xml").isFile() || !new File(module, "pom.xml").isFile()) {
            fail("Cannot resolve repo root from module dir " + module + " (expected <root>/common/pom.xml)");
        }
        return root;
    }
}
