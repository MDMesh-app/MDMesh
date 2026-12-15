package com.hmdm.persistence;

import com.hmdm.event.Event;
import com.hmdm.event.EventService;
import com.hmdm.persistence.domain.Application;
import com.hmdm.persistence.domain.ApplicationSetting;
import com.hmdm.persistence.domain.Configuration;
import com.hmdm.persistence.domain.ConfigurationFile;
import com.hmdm.persistence.domain.ManagedAppAccess;
import com.hmdm.persistence.domain.ManagedAppPermission;
import com.hmdm.persistence.mapper.ApplicationMapper;
import com.hmdm.persistence.mapper.ConfigurationMapper;
import com.hmdm.security.SecurityContext;
import com.hmdm.testsupport.Fakes;
import com.hmdm.testsupport.Fakes.FakeMapper;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;

/**
 * Updating a configuration replaces its apps, files, app settings and app permission rules only when the request carries
 * those lists: a list left out (null) keeps what is stored, and an empty list clears it. Permission rules are kept only
 * for apps the stored configuration installs.
 */
public class ConfigurationUpdateKeepsListsTest {

    private static final int CUSTOMER = 1;

    private FakeMapper<ConfigurationMapper> configs;
    private ConfigurationDAO dao;

    @Before
    public void setUp() throws Exception {
        configs = new FakeMapper<>(ConfigurationMapper.class)
                .answer("getConfigurationById", a -> {
                    Configuration c = new Configuration();
                    c.setId((Integer) a[0]);
                    c.setCustomerId(CUSTOMER);
                    return c;
                });
        ConfigurationFileDAO files = new ConfigurationFileDAO(null, null, null) {
            @Override public List<ConfigurationFile> getConfigurationFiles(Integer id) { return new ArrayList<>(); }
        };
        EventService events = new EventService(null) {
            @Override public void fireEvent(Event event) { }
        };
        dao = new ConfigurationDAO(configs.mapper, new FakeMapper<>(ApplicationMapper.class).mapper, null, files,
                "https://mdm.example.com", Files.createTempDirectory("files").toString(), events);
        SecurityContext.init(Fakes.user(5, CUSTOMER, "configurations"));
    }

    @After
    public void tearDown() {
        SecurityContext.release();
    }

    private static Configuration config(List<ConfigurationFile> files, List<ApplicationSetting> settings) {
        Configuration c = new Configuration();
        c.setId(3);
        c.setName("warehouse");
        c.setApplications(new ArrayList<>());
        c.setFiles(files);
        c.setApplicationSettings(settings);
        return c;
    }

    private static ConfigurationFile file() {
        ConfigurationFile f = new ConfigurationFile();
        f.setId(10);
        f.setFileId(7);
        return f;
    }

    private static ApplicationSetting setting() {
        ApplicationSetting s = new ApplicationSetting();
        s.setApplicationId(2);
        s.setName("server_url");
        s.setValue("https://ops.example.com");
        return s;
    }

    private static Application app(int id, int action) {
        Application a = new Application();
        a.setId(id);
        a.setAction(action);
        return a;
    }

    private static List<ManagedAppPermission> rulesFor(int... apps) {
        List<ManagedAppPermission> rules = new ArrayList<>();
        for (int app : apps) {
            ManagedAppPermission r = new ManagedAppPermission();
            r.setApplicationId(app);
            r.setPermission("android.permission.CAMERA");
            r.setState("deny");
            rules.add(r);
        }
        return rules;
    }

    private int calls(String method) {
        return configs.callsTo(method).size();
    }

    @Test
    public void absentAppsKeepTheStoredOnesAndAnEmptyListClearsThem() {
        Configuration absent = config(null, null);
        absent.setApplications(null);
        dao.updateConfiguration(absent);
        assertEquals(1, calls("updateConfiguration"));
        assertEquals(0, calls("removeConfigurationApplicationsById"));
        assertEquals(0, calls("insertConfigurationApplications"));

        dao.updateConfiguration(config(null, null));
        assertEquals(1, calls("removeConfigurationApplicationsById"));
        assertEquals(0, calls("insertConfigurationApplications"));
    }

    /** With the apps sent, left out, or in a new configuration; the body's list doesn't decide. */
    @Test
    public void permissionRulesAreKeptOnlyForAppsTheConfigurationInstalls() {
        configs.answer("getPlainConfigurationAppsOptimized", a -> Arrays.asList(app(1, 1), app(2, 0)));
        Configuration absent = config(null, null);
        absent.setApplications(null);
        absent.setManagedAppPermissions(rulesFor(1, 2, 3));
        dao.updateConfiguration(absent);
        Configuration sent = config(null, null);
        sent.setApplications(Arrays.asList(app(1, 1), app(2, 1), app(3, 1)));
        sent.setManagedAppPermissions(rulesFor(1, 2, 3));
        dao.updateConfiguration(sent);
        dao.insertConfiguration(sent);
        assertEquals(3, calls("insertManagedAppPermissions"));
        for (Fakes.Call call : configs.callsTo("insertManagedAppPermissions")) {
            List<?> kept = (List<?>) call.args[1];
            assertEquals(1, kept.size());
            assertEquals(Integer.valueOf(1), ((ManagedAppPermission) kept.get(0)).getApplicationId());
        }

        sent.setManagedAppPermissions(rulesFor(2, 3));
        dao.updateConfiguration(sent);
        assertEquals("none left, so nothing to insert", 3, calls("insertManagedAppPermissions"));
    }

    @Test
    public void aNewConfigurationWithoutAppsHasNone() {
        Configuration created = config(null, null);
        created.setApplications(null);
        dao.insertConfiguration(created);
        assertEquals(1, calls("insertConfiguration"));
        assertEquals(0, calls("insertConfigurationApplications"));
    }

    @Test
    public void absentListsKeepTheStoredFilesAndSettings() {
        dao.updateConfiguration(config(null, null));
        assertEquals(1, calls("updateConfiguration"));
        assertEquals(0, calls("removeConfigurationFilesById"));
        assertEquals(0, calls("insertConfigurationFiles"));
        assertEquals(0, calls("removeConfigurationApplicationSettingsById"));
        assertEquals(0, calls("insertConfigurationApplicationSettings"));
    }

    @Test
    public void emptyListsClearThem() {
        dao.updateConfiguration(config(new ArrayList<>(), new ArrayList<>()));
        assertEquals(1, calls("removeConfigurationFilesById"));
        assertEquals(0, calls("insertConfigurationFiles"));
        assertEquals(1, calls("removeConfigurationApplicationSettingsById"));
        assertEquals(0, calls("insertConfigurationApplicationSettings"));
    }

    @Test
    public void sentListsReplaceThem() {
        dao.updateConfiguration(config(new ArrayList<>(Collections.singletonList(file())),
                new ArrayList<>(Collections.singletonList(setting()))));
        assertEquals(1, calls("removeConfigurationFilesById"));
        assertEquals(1, calls("insertConfigurationFiles"));
        assertEquals(1, calls("removeConfigurationApplicationSettingsById"));
        assertEquals(1, calls("insertConfigurationApplicationSettings"));
    }

    private static List<ManagedAppAccess> access(String... pkgs) {
        List<ManagedAppAccess> rules = new ArrayList<>();
        for (String pkg : pkgs) {
            ManagedAppAccess r = new ManagedAppAccess();
            r.setPackageName(pkg);
            r.setState("hidden");
            rules.add(r);
        }
        return rules;
    }

    /** An older console or API client doesn't send the list: its save must not erase it. */
    @Test
    public void anAppAccessListLeftOutKeepsTheStoredOne() {
        Configuration absent = config(null, null);
        absent.setManagedAppAccess(null);
        dao.updateConfiguration(absent);
        assertEquals(1, calls("updateConfiguration"));
        assertEquals(0, calls("removeManagedAppAccess"));
        assertEquals(0, calls("insertManagedAppAccess"));
    }

    @Test
    public void anEmptyAppAccessListClearsTheStoredOne() {
        Configuration empty = config(null, null);
        empty.setManagedAppAccess(new ArrayList<>());
        dao.updateConfiguration(empty);
        assertEquals(1, calls("removeManagedAppAccess"));
        assertEquals(0, calls("insertManagedAppAccess"));
    }

    @Test
    public void anAppAccessListReplacesTheStoredOne() {
        Configuration sent = config(null, null);
        sent.setManagedAppAccess(access("com.android.chrome", "com.google.android.youtube"));
        dao.updateConfiguration(sent);
        assertEquals(1, calls("removeManagedAppAccess"));
        assertEquals(1, calls("insertManagedAppAccess"));
        assertEquals(3, configs.callsTo("insertManagedAppAccess").get(0).args[0]);
        assertEquals(2, ((List<?>) configs.callsTo("insertManagedAppAccess").get(0).args[1]).size());
    }

    @Test
    public void aNewConfigurationInsertsItsAppAccessListOnlyWhenItHasOne() {
        for (List<ManagedAppAccess> none : Arrays.<List<ManagedAppAccess>>asList(null, new ArrayList<>())) {
            Configuration created = config(null, null);
            created.setManagedAppAccess(none);
            dao.insertConfiguration(created);
        }
        assertEquals(0, calls("insertManagedAppAccess"));

        Configuration created = config(null, null);
        created.setManagedAppAccess(access("com.android.chrome"));
        dao.insertConfiguration(created);
        assertEquals(1, calls("insertManagedAppAccess"));
        assertEquals("a new configuration has nothing to remove", 0, calls("removeManagedAppAccess"));
    }
}
