package com.hmdm.rest.resource;

import com.hmdm.event.ConfigurationUpdatedEvent;
import com.hmdm.event.Event;
import com.hmdm.event.EventService;
import com.hmdm.notification.AgentWakeHub;
import com.hmdm.notification.PushService;
import com.hmdm.persistence.AgentCommandDAO;
import com.hmdm.persistence.ApplicationDAO;
import com.hmdm.persistence.domain.Application;
import com.hmdm.persistence.domain.ApplicationVersion;
import com.hmdm.persistence.domain.User;
import com.hmdm.rest.json.LinkConfigurationsToAppRequest;
import com.hmdm.rest.json.LinkConfigurationsToAppVersionRequest;
import com.hmdm.rest.json.Response;
import com.hmdm.rest.resource.support.AgentConfigUpdatedListener;
import com.hmdm.security.SecurityContext;
import com.hmdm.security.SecurityException;
import com.hmdm.testsupport.Fakes;
import com.hmdm.util.BackgroundTaskRunnerService;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * Linking apps to configurations from the Apps page, or auto-updating following configurations on a new/updated/deleted
 * version, tells the changed configurations' devices, like a configuration save does: a
 * {@link ConfigurationUpdatedEvent} per configuration, which wakes MDMesh agents (AgentConfigUpdatedListener, after its
 * commit delay). Nothing is sent when nothing changed.
 */
public class ApplicationLinkWakeTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private final List<String> log = new ArrayList<>();
    private Set<Integer> changed = Collections.emptySet();
    private boolean legacyPushCrossTenantThrows;
    private boolean legacyPushRuntimeThrows;
    private ApplicationDAO dao;
    private PushService push;
    private ApplicationResource resource;

    @Before
    public void setUp() {
        dao = new ApplicationDAO(null, null, "files", "https://mdm.example.com", "", null) {
            @Override public Set<Integer> updateApplicationConfigurations(LinkConfigurationsToAppRequest request) {
                log.add("saved");
                return changed;
            }
            @Override public Set<Integer> updateApplicationVersionConfigurations(
                    LinkConfigurationsToAppVersionRequest request, User user) {
                log.add("saved");
                return changed;
            }
            @Override public int insertApplicationVersion(ApplicationVersion version, Set<Integer> updated) {
                log.add("inserted");
                version.setId(200);
                if (updated != null) updated.addAll(changed);
                return 200;
            }
            @Override public Set<Integer> updateApplicationVersion(ApplicationVersion version) {
                log.add("version-updated");
                return changed;
            }
            @Override public Set<Integer> removeApplicationVersionByIdWithAPKFile(Integer id) {
                log.add("version-removed");
                return changed;
            }
            @Override public ApplicationVersion findApplicationVersionById(int id) {
                ApplicationVersion v = new ApplicationVersion();
                v.setId(id);
                v.setApplicationId(100);
                v.setVersion("2.0");
                return v;
            }
            @Override public Application findById(int id) {
                Application app = new Application();
                app.setId(id);
                app.setName("kiosk");
                app.setPkg("com.example.kiosk");
                return app;
            }
        };
        EventService events = new EventService(null) {
            @Override public void fireEvent(Event event) {
                log.add("updated " + ((ConfigurationUpdatedEvent) event).getConfigurationId());
            }
        };
        push = new PushService(null, null, null, null, false) {
            @Override public void notifyDevicesOnUpdate(Integer configurationId) {
                if (legacyPushCrossTenantThrows && configurationId == 5) {
                    throw SecurityException.onConfigurationAccessViolation(configurationId);
                }
                if (legacyPushRuntimeThrows && configurationId == 5) {
                    throw new RuntimeException("legacy push unavailable");
                }
                log.add("push " + configurationId);
            }
        };
        resource = new ApplicationResource(dao, null, push, events, tmp.getRoot().getAbsolutePath());
        SecurityContext.init(Fakes.user(1, 1, "edit_applications", "edit_application_versions"));
    }

    @After
    public void tearDown() {
        SecurityContext.release();
    }

    private static LinkConfigurationsToAppRequest appRequest() {
        LinkConfigurationsToAppRequest r = new LinkConfigurationsToAppRequest();
        r.setApplicationId(100);
        r.setConfigurations(new ArrayList<>());
        return r;
    }

    private static LinkConfigurationsToAppVersionRequest versionRequest() {
        LinkConfigurationsToAppVersionRequest r = new LinkConfigurationsToAppVersionRequest();
        r.setApplicationVersionId(1000);
        r.setConfigurations(new ArrayList<>());
        return r;
    }

    @Test
    public void appLinksTellEveryChangedConfigurationAfterTheSave() {
        changed = new LinkedHashSet<>(Arrays.asList(5, 6));
        assertEquals(Response.ResponseStatus.OK, resource.updateApplicationConfigurations(appRequest()).getStatus());
        assertEquals(Arrays.asList("saved", "updated 5", "updated 6"), log);
    }

    @Test
    public void versionLinksTellEveryChangedConfigurationAfterTheSave() {
        changed = Collections.singleton(5);
        assertEquals(Response.ResponseStatus.OK,
                resource.updateApplicationVersionConfigurations(versionRequest()).getStatus());
        assertEquals(Arrays.asList("saved", "updated 5"), log);
    }

    @Test
    public void newVersionWakesEveryFollowingConfigurationThatMoved() {
        changed = new LinkedHashSet<>(Arrays.asList(5, 6));
        ApplicationVersion v = new ApplicationVersion();
        v.setApplicationId(100);
        v.setVersion("2.0");
        assertEquals(Response.ResponseStatus.OK, resource.updateApplicationVersion(v).getStatus());
        assertEquals(Arrays.asList("inserted", "updated 5", "push 5", "updated 6", "push 6"), log);
    }

    @Test
    public void editedVersionWakesEveryFollowingConfigurationThatMoved() {
        changed = Collections.singleton(5);
        ApplicationVersion v = new ApplicationVersion();
        v.setId(200);
        v.setApplicationId(100);
        v.setVersion("2.1");
        assertEquals(Response.ResponseStatus.OK, resource.updateApplicationVersion(v).getStatus());
        assertEquals(Arrays.asList("version-updated", "updated 5", "push 5"), log);
    }

    @Test
    public void deletedVersionWakesEveryFollowingConfigurationThatMoved() {
        changed = Collections.singleton(6);
        assertEquals(Response.ResponseStatus.OK, resource.removeApplicationVersion(200).getStatus());
        assertEquals(Arrays.asList("version-removed", "updated 6", "push 6"), log);
    }

    @Test
    public void crossTenantLegacyPushSecurityExceptionDoesNotBlockWakes() {
        legacyPushCrossTenantThrows = true;
        changed = new LinkedHashSet<>(Arrays.asList(5, 6));
        ApplicationVersion v = new ApplicationVersion();
        v.setApplicationId(100);
        v.setVersion("2.0");
        assertEquals(Response.ResponseStatus.OK, resource.updateApplicationVersion(v).getStatus());
        assertEquals(Arrays.asList("inserted", "updated 5", "updated 6", "push 6"), log);
    }

    @Test
    public void legacyPushRuntimeFailureDoesNotAbortRemainingWakes() {
        legacyPushRuntimeThrows = true;
        changed = new LinkedHashSet<>(Arrays.asList(5, 6));
        ApplicationVersion v = new ApplicationVersion();
        v.setApplicationId(100);
        v.setVersion("2.0");
        assertEquals(Response.ResponseStatus.OK, resource.updateApplicationVersion(v).getStatus());
        assertEquals(Arrays.asList("inserted", "updated 5", "updated 6", "push 6"), log);
    }

    @Test
    public void newVersionWakesDevicesThroughAgentConfigUpdatedListener() throws Exception {
        CountDownLatch woken = new CountDownLatch(2);
        List<String> wakes = new CopyOnWriteArrayList<>();
        AgentCommandDAO commandDAO = new AgentCommandDAO(null, null, null, null) {
            @Override public List<String> listDeviceNumbersByConfigurationId(int configurationId) {
                return configurationId == 5 ? Arrays.asList("DEV-01", "DEV-02") : Collections.emptyList();
            }
        };
        AgentWakeHub previousHub = AgentWakeHub.INSTANCE;
        try {
            AgentWakeHub wakeHub = new AgentWakeHub(null) {
                @Override public boolean wake(String deviceNumber, String reason) {
                    wakes.add(deviceNumber + ":" + reason);
                    woken.countDown();
                    return true;
                }
            };
            EventService realEvents = new EventService(new BackgroundTaskRunnerService() {
                @Override public void submitTask(Runnable task) {
                    task.run();
                }
            });
            realEvents.addEventListener(new AgentConfigUpdatedListener(commandDAO, wakeHub));
            ApplicationResource wired = new ApplicationResource(dao, null, push, realEvents, tmp.getRoot().getAbsolutePath());

            changed = Collections.singleton(5);
            ApplicationVersion v = new ApplicationVersion();
            v.setApplicationId(100);
            v.setVersion("2.0");
            assertEquals(Response.ResponseStatus.OK, wired.updateApplicationVersion(v).getStatus());
            assertTrue("expected AgentWakeHub wake for moved configuration devices", woken.await(5, TimeUnit.SECONDS));
            assertEquals(Arrays.asList("DEV-01:commands", "DEV-02:commands"), wakes);
        } finally {
            AgentWakeHub.INSTANCE = previousHub;
        }
    }

    @Test
    public void nothingChangedTellsNobody() {
        resource.updateApplicationConfigurations(appRequest());
        resource.updateApplicationVersionConfigurations(versionRequest());
        ApplicationVersion v = new ApplicationVersion();
        v.setApplicationId(100);
        v.setVersion("0.9");
        resource.updateApplicationVersion(v);
        resource.removeApplicationVersion(200);
        assertEquals(Arrays.asList("saved", "saved", "inserted", "version-removed"), log);
    }
}
