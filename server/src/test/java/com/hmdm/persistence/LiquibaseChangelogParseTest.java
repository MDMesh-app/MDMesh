/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */
package com.hmdm.persistence;

import com.google.inject.Module;
import com.hmdm.guice.module.AbstractLiquibaseModule;
import com.hmdm.guice.module.LiquibaseModule;
import com.hmdm.notification.guice.module.NotificationLiquibaseModule;
import com.hmdm.plugin.PluginDiscoveryTest;
import com.hmdm.plugin.PluginList;
import com.hmdm.plugin.guice.module.PluginLiquibaseModule;
import io.github.classgraph.ClassGraph;
import io.github.classgraph.ClassInfo;
import io.github.classgraph.Resource;
import io.github.classgraph.ScanResult;
import liquibase.ChecksumVersion;
import liquibase.change.CheckSum;
import liquibase.changelog.ChangeLogParameters;
import liquibase.changelog.ChangeSet;
import liquibase.changelog.DatabaseChangeLog;
import liquibase.parser.ChangeLogParserFactory;
import liquibase.resource.ClassLoaderResourceAccessor;
import liquibase.resource.ResourceAccessor;
import org.junit.Test;

import javax.servlet.ServletContext;
import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Every shipped Liquibase changelog as Liquibase itself reads it at startup (schema-validated, element order included),
 * the inventory wiring every shipped changelog to its {@link AbstractLiquibaseModule}, and the checksums a database
 * that ran an earlier build of a changeSet may have recorded.
 */
public class LiquibaseChangelogParseTest {

    private static final String CORE_CHANGELOG = "liquibase/db.changelog.xml";

    /** All 10 shipped Liquibase changelog roots across server, notification, platform, and bundled plugins. */
    private static final Set<String> SHIPPED_CHANGELOGS = Collections.unmodifiableSet(new TreeSet<>(Arrays.asList(
            CORE_CHANGELOG,
            "liquibase/notification.changelog.xml",
            "liquibase/plugin.changelog.xml",
            "liquibase/audit.changelog.xml",
            "liquibase/deviceinfo.changelog.xml",
            "liquibase/devicelog.changelog.xml",
            "liquibase/devicelog.postgres.changelog.xml",
            "liquibase/messaging.changelog.xml",
            "liquibase/push.changelog.xml",
            "liquibase/xtra.changelog.xml"
    )));

    private static DatabaseChangeLog parse(String resourcePath) throws Exception {
        ResourceAccessor accessor = new ClassLoaderResourceAccessor(LiquibaseChangelogParseTest.class.getClassLoader());
        return ChangeLogParserFactory.getInstance().getParser(resourcePath, accessor)
                .parse(resourcePath, new ChangeLogParameters(), accessor);
    }

    @Test
    public void liquibaseParsesTheChangelog() throws Exception {
        assertTrue(parse(CORE_CHANGELOG).getChangeSets().size() > 100);
    }

    @Test
    public void liquibaseParsesAllShippedChangelogs() throws Exception {
        Set<String> repoChangelogs = discoverRepoChangelogs();
        assertEquals("shipped liquibase XML files in repository must match inventory",
                SHIPPED_CHANGELOGS, repoChangelogs);

        List<AbstractLiquibaseModule> wiredModules = wiredLiquibaseModules();
        Set<String> wiredClassNames = new TreeSet<>();
        Set<String> wiredResourcePaths = new TreeSet<>();
        for (AbstractLiquibaseModule module : wiredModules) {
            wiredClassNames.add(module.getClass().getName());
            wiredResourcePaths.add(changeLogResourcePath(module));
        }

        Set<String> discoveredModuleClasses = new TreeSet<>();
        try (ScanResult scan = new ClassGraph().enableClassInfo()
                .acceptPackages(PluginList.PACKAGES.toArray(new String[0]))
                .scan()) {
            for (ClassInfo info : scan.getSubclasses(AbstractLiquibaseModule.class.getName())) {
                if (!info.isAbstract() && !info.isInterface()) {
                    discoveredModuleClasses.add(info.getName());
                }
            }
        }

        Set<String> classpathChangelogs = new TreeSet<>();
        try (ScanResult scan = new ClassGraph().acceptPathsNonRecursive("liquibase").scan()) {
            for (Resource resource : scan.getResourcesWithExtension("xml")) {
                classpathChangelogs.add(resource.getPath());
            }
        }

        assertEquals("every concrete AbstractLiquibaseModule must be wired into Initializer or PluginList",
                discoveredModuleClasses, wiredClassNames);
        assertTrue("wired Liquibase modules must cover all shipped changelogs; wired=" + wiredResourcePaths,
                wiredResourcePaths.containsAll(SHIPPED_CHANGELOGS));
        assertTrue("classpath must contain all shipped changelogs; classpath=" + classpathChangelogs,
                classpathChangelogs.containsAll(SHIPPED_CHANGELOGS));
        assertTrue("classpath must contain every wired module's changelog; wired=" + wiredResourcePaths
                + ", classpath=" + classpathChangelogs,
                classpathChangelogs.containsAll(wiredResourcePaths));

        // Parse every shipped changelog and any fork changelog present on the classpath.
        Set<String> allChangelogs = new TreeSet<>(SHIPPED_CHANGELOGS);
        allChangelogs.addAll(wiredResourcePaths);
        allChangelogs.addAll(classpathChangelogs);

        for (String resourcePath : allChangelogs) {
            DatabaseChangeLog changeLog = parse(resourcePath);
            assertNotNull("parsed changelog for " + resourcePath, changeLog);
            assertNotNull("logicalFilePath declared on " + resourcePath, changeLog.getLogicalFilePath());
            assertFalse("logicalFilePath non-empty on " + resourcePath,
                    changeLog.getLogicalFilePath().trim().isEmpty());
            assertFalse("at least one changeSet in " + resourcePath, changeLog.getChangeSets().isEmpty());
            for (ChangeSet cs : changeLog.getChangeSets()) {
                assertNotNull("changeSet id in " + resourcePath, cs.getId());
                assertNotNull("changeSet author in " + resourcePath + "#" + cs.getId(), cs.getAuthor());
                assertNotNull("checksum for " + resourcePath + "#" + cs.getId(),
                        cs.generateCheckSum(ChecksumVersion.latest()));
            }
        }
    }

    /**
     * Builds 2f60d172 to ba627ad1 recorded the fit/focal changeSet with its SQL before IF NOT EXISTS; their databases
     * must still start (Liquibase validates recorded checksums), so that checksum stays valid.
     */
    @Test
    public void theFitFocalChangeSetAcceptsTheEarlierBuildsChecksum() throws Exception {
        ChangeSet fitFocal = changeSet("26.11.11-configurations-backgroundImageFitFocal");
        assertTrue(fitFocal.isCheckSumValid(CheckSum.parse("9:cb0e74fa797947549547ac1d31d0a37f")));
        // And the current one, of course.
        assertTrue(fitFocal.isCheckSumValid(fitFocal.generateCheckSum(ChecksumVersion.latest())));
    }

    /**
     * 0.6.5 and 0.7.0 ship this changeSet from two branches, and a database records its checksum once: a copy that
     * differs by a character on either one stops every database that ran the other from starting.
     */
    @Test
    public void theDefaultAdminChangeSetKeepsItsChecksumOnEveryBranch() throws Exception {
        ChangeSet unset = changeSet("26.12.17-users-default-admin-unset");
        assertEquals("9:e4c1b14f4813fad98593ab3434e6bc6e",
                unset.generateCheckSum(ChecksumVersion.latest()).toString());
    }

    private static ChangeSet changeSet(String id) throws Exception {
        ChangeSet found = null;
        for (ChangeSet cs : parse(CORE_CHANGELOG).getChangeSets()) {
            if (id.equals(cs.getId())) found = cs;
        }
        assertNotNull(id, found);
        return found;
    }

    private static List<AbstractLiquibaseModule> wiredLiquibaseModules() {
        ServletContext context = PluginDiscoveryTest.context();
        PluginList.init(context);
        List<AbstractLiquibaseModule> modules = new ArrayList<>();
        modules.add(new LiquibaseModule(context));
        modules.add(new NotificationLiquibaseModule(context));
        modules.add(new PluginLiquibaseModule(context));
        for (Module module : PluginList.getPluginModules()) {
            if (module instanceof AbstractLiquibaseModule) {
                modules.add((AbstractLiquibaseModule) module);
            }
        }
        return modules;
    }

    private static String changeLogResourcePath(AbstractLiquibaseModule module) throws Exception {
        Method method = AbstractLiquibaseModule.class.getDeclaredMethod("getChangeLogResourcePath");
        method.setAccessible(true);
        return (String) method.invoke(module);
    }

    private static Set<String> discoverRepoChangelogs() throws IOException {
        Path root = repoRoot();
        Path forkPlugins = root.resolve("plugins").resolve("fork");
        Set<String> found = new TreeSet<>();
        Files.walkFileTree(root, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                String name = dir.getFileName() == null ? "" : dir.getFileName().toString();
                if (".git".equals(name) || "target".equals(name) || "reference".equals(name)
                        || "node_modules".equals(name) || dir.equals(forkPlugins)) {
                    return FileVisitResult.SKIP_SUBTREE;
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                String normalized = root.relativize(file).toString().replace('\\', '/');
                int marker = normalized.indexOf("src/main/resources/liquibase/");
                if (marker >= 0 && normalized.endsWith(".xml")) {
                    found.add(normalized.substring(marker + "src/main/resources/".length()));
                }
                return FileVisitResult.CONTINUE;
            }
        });
        return found;
    }

    private static Path repoRoot() {
        Path dir = Paths.get(System.getProperty("basedir", ".")).toAbsolutePath().normalize();
        while (dir != null && !(Files.isDirectory(dir.resolve("server")) && Files.isDirectory(dir.resolve("plugins")))) {
            dir = dir.getParent();
        }
        assertNotNull("found repository root", dir);
        return dir;
    }
}
