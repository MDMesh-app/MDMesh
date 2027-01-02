/*
 *
 * Headwind MDM: Open Source Android MDM Software
 * https://h-mdm.com
 *
 * Copyright (C) 2019 Headwind Solutions LLC (http://h-sms.com)
 * Modified by the MDMesh contributors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *       http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 */

package com.hmdm.guice;

import com.google.inject.Guice;
import com.google.inject.Injector;
import com.google.inject.Module;
import com.google.inject.Stage;
import com.google.inject.servlet.GuiceServletContextListener;

import java.io.FileWriter;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.LinkedList;
import java.util.List;
import javax.servlet.ServletContext;
import javax.servlet.ServletContextEvent;

import com.hmdm.guice.module.*;
import com.hmdm.notification.guice.module.*;
import com.hmdm.plugin.PluginList;
import com.hmdm.plugin.PluginTaskModule;
import com.hmdm.plugin.guice.module.PluginLiquibaseModule;
import com.hmdm.plugin.guice.module.PluginPersistenceModule;
import com.hmdm.plugin.guice.module.PluginPlatformTaskModule;
import com.hmdm.plugin.guice.module.PluginRestModule;

public final class Initializer extends GuiceServletContextListener {
    /**
     * How long a start that failed keeps the error in the signal file before the JVM ends: the installers look for it
     * every 5 seconds, and the container's next start removes it (docker/entrypoint.sh).
     */
    private static final long FAILURE_SHOWN_MS = 15_000;

    private final Runnable exit;
    private ServletContext context;
    private Injector injector;

    public Initializer() {
        this(Initializer::endJvm);
    }

    /** @param exit what ends the process after a start that failed; tests pass their own */
    Initializer(Runnable exit) {
        this.exit = exit;
    }

    /**
     * Ends the JVM with status 1, so that Docker ({@code restart: unless-stopped}) or systemd
     * ({@code Restart=on-failure}) starts the server again. Without it Tomcat would stay up and answer 404 for good.
     * {@code halt}, as {@code System.exit} runs Tomcat's shutdown hook, which waits for the start this is called from.
     */
    private static void endJvm() {
        try {
            Thread.sleep(FAILURE_SHOWN_MS);
        } catch (InterruptedException e) {
            // The JVM ends now.
        }
        Runtime.getRuntime().halt(1);
    }

    protected Injector getInjector() {
        this.injector = Guice.createInjector(Stage.PRODUCTION, this.getModules());
        return injector;
    }

    /**
     * <p>Signals that the application's initialization is over: "OK", or the error.</p>
     */
    private void onInitializationCompletion(String result) {
        final String signalFilePath = this.context.getInitParameter("initialization.completion.signal.file");
        if (signalFilePath == null || signalFilePath.trim().isEmpty()) {
            System.out.println("Could not find 'initialization.completion.signal.file' parameter in context. " +
                    "Signaling on application initialization completion will be skipped.");
            return;
        }
        // Overwrites the previous start's: after a start that failed, the next one may work.
        try (FileWriter out = new FileWriter(signalFilePath)) {
            out.write(result);
            System.out.println("[HMDM-INITIALIZER]: Wrote the signal file for application initialization completion: "
                    + signalFilePath);
        } catch (IOException e) {
            System.err.println("[HMDM-INITIALIZER]: Failed to write the signal file '" + signalFilePath
                    + "' for application initialization completion: " + e);
        }
    }

    public void contextInitialized(ServletContextEvent servletContextEvent) {
        this.context = servletContextEvent.getServletContext();
        try {
            initialize(servletContextEvent);
        } catch (Throwable e) {
            try {
                StringWriter trace = new StringWriter();
                e.printStackTrace(new PrintWriter(trace, true));
                System.err.println("[HMDM-INITIALIZER]: FATAL: the server could not start and will exit, to be "
                        + "started again: " + trace);
                onInitializationCompletion(trace.toString());
            } finally {
                exit.run();
            }
            return;
        }
        System.out.println("[HMDM-INITIALIZER]: Application initialization was successful");
        onInitializationCompletion("OK");
    }

    private void initialize(ServletContextEvent servletContextEvent) {
        // The session cookie is Secure when the install's public address is https (SecureTransport says why that is
        // the signal). Only possible while the context starts, so before anything else here.
        try {
            if (com.hmdm.util.SecureTransport.secureSessionCookie(this.context)) {
                System.out.println("[HMDM-INITIALIZER]: base.url is https: the session cookie is Secure");
            }
        } catch (IllegalStateException e) {
            System.err.println("[HMDM-INITIALIZER]: " + e.getMessage() + ": " + e.getCause());
        }
        // Logging is the WAR's log4j.xml only. log4j reads it when the first logger is created, which is before this
        // listener runs, so a context parameter can never pick another config at start (the old log4j.config
        // parameter only took effect after a context reload).
        super.contextInitialized(servletContextEvent);

        initTasks();
    }

    private List<Module> getModules() {
        List<Module> modules = new LinkedList<>();
        modules.add(new PersistenceModule(this.context));
        modules.add(new LiquibaseModule(this.context));
        modules.add(new ConfigureModule(this.context));
        modules.add(new ExtensionPointsModule());
        modules.add(new MainRestModule());
        modules.add(new PublicRestModule());
        modules.add(new PrivateRestModule());
        modules.add(new NotificationPersistenceModule(this.context));
        modules.add(new NotificationLiquibaseModule(this.context));
        modules.add(new NotificationRestModule());
        modules.add(new NotificationEngineSelectorModule());
        modules.add(new NotificationMqttConfigModule(this.context));
        modules.add(new PluginPersistenceModule(this.context));
        modules.add(new PluginLiquibaseModule(this.context));
        modules.add(new PluginRestModule());

        PluginList.init(this.context);

        modules.addAll(PluginList.getPluginModules());

        return modules;
    }

    private void initTasks() {
        final NotificationTaskModule notificationTaskModule = this.injector.getInstance(NotificationTaskModule.class);
        notificationTaskModule.init();

        final NotificationMqttTaskModule notificationMqttTaskModule = this.injector.getInstance(NotificationMqttTaskModule.class);
        notificationMqttTaskModule.init();

        final PluginPlatformTaskModule pluginPlatformTaskModule = this.injector.getInstance(PluginPlatformTaskModule.class);
        pluginPlatformTaskModule.init();

        final List<Class<? extends PluginTaskModule>> pluginTaskModules = PluginList.getPluginTaskModules();
        if (pluginTaskModules != null) {
            pluginTaskModules.forEach(clazz -> {
                try {
                    final PluginTaskModule pluginTaskModule = this.injector.getInstance(clazz);
                    pluginTaskModule.init();
                } catch (Exception e) {
                    System.err.println("Failed to instantiate and initialize plugin task module '"
                            + clazz.getName() + "': " + e);
                }
            });
        }

        final EventListenerModule eventListenerModule = this.injector.getInstance(EventListenerModule.class);
        eventListenerModule.init();

        final StartupTaskModule startupTaskModule = this.injector.getInstance(StartupTaskModule.class);
        startupTaskModule.init();
    }

    /**
     * <p>Tomcat is stopping or undeploying us. Let Guice tear down, then end every thread pool the
     * server created — otherwise their non-daemon threads keep the JVM alive after the container has
     * shut down and {@code catalina.sh stop} never completes.</p>
     */
    @Override
    public void contextDestroyed(ServletContextEvent servletContextEvent) {
        try {
            super.contextDestroyed(servletContextEvent);
        } finally {
            com.hmdm.util.ExecutorRegistry.shutdownAll(10);
        }
    }
}
