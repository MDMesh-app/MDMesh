/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */
package com.hmdm.guice;

import com.hmdm.plugin.PluginDiscoveryTest;
import com.hmdm.testsupport.PgDatabase;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import javax.servlet.ServletContextEvent;
import java.io.File;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/** A server that can't start ends its process, so that Docker or systemd starts it again. */
public class InitializerTest {

    private static final String DEVICELOG_PERSISTENCE = "plugin.devicelog.persistence.config.class";

    @Rule
    public final TemporaryFolder folder = new TemporaryFolder();

    @Test
    public void aStartThatFailsSaysWhyAndEndsTheProcess() throws Exception {
        File signal = folder.newFile("initialized.txt");
        Files.write(signal.toPath(), "OK".getBytes("UTF-8"));   // a native install's, from the start before
        AtomicInteger exits = new AtomicInteger();

        // No JDBC.driver or other database setting: the injector can't be made. PluginList keeps the first context's
        // plugins for the whole JVM, so this one gives devicelog the setting the other tests give it.
        Map<String, String> params = new HashMap<>();
        params.put("initialization.completion.signal.file", signal.getPath());
        params.put(DEVICELOG_PERSISTENCE, PluginDiscoveryTest.context().getInitParameter(DEVICELOG_PERSISTENCE));
        new Initializer(exits::incrementAndGet)
                .contextInitialized(new ServletContextEvent(PgDatabase.servletContext(params)));

        assertEquals(1, exits.get());
        String written = new String(Files.readAllBytes(signal.toPath()), "UTF-8");
        assertTrue(written, written.contains("Exception") && !written.startsWith("OK"));
    }
}
