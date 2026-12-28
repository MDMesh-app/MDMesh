/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */
package com.hmdm.rest.resource;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.hmdm.notification.PushService;
import com.hmdm.persistence.ApplicationDAO;
import com.hmdm.persistence.ConfigurationDAO;
import com.hmdm.persistence.CustomerDAO;
import com.hmdm.persistence.UserDAO;
import com.hmdm.persistence.domain.ApplicationVersion;
import com.hmdm.persistence.domain.Configuration;
import com.hmdm.persistence.mapper.ApplicationMapper;
import com.hmdm.rest.json.Response;
import com.hmdm.security.SecurityContext;
import com.hmdm.testsupport.Fakes;
import com.hmdm.testsupport.PgDatabase;
import org.junit.After;
import org.junit.Before;
import org.junit.ClassRule;
import org.junit.Test;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * "Follow latest versions" (autoUpdate) on real PostgreSQL: a save, from the console or the API, can't move a following
 * configuration's apps back to an older version, and a new version leaves an app set to Remove alone, its main and
 * content app included.
 *
 * <p>Runs when MDMESH_TEST_PG_URL is set ({@link PgDatabase}).</p>
 */
public class ConfigurationFollowLatestPgTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @ClassRule
    public static final PgDatabase DB = new PgDatabase("follow_it_");

    private ConfigurationResource resource;
    private ApplicationDAO applicationDAO;
    private int customer;
    private int app, v1, v2;

    @Before
    public void setUp() throws Exception {
        customer = DB.customer();
        app = DB.scalar("INSERT INTO applications (pkg, name, customerId) VALUES ('com.example.kiosk', 'kiosk', "
                + customer + ") RETURNING id");
        v1 = DB.scalar("INSERT INTO applicationVersions (applicationId, version) VALUES (" + app + ", '1.0') RETURNING id");
        DB.sql("UPDATE applications SET latestVersion = " + v1 + " WHERE id = " + app);
        SecurityContext.init(Fakes.user(DB.user(customer, PgDatabase.ORG_ADMIN, true), customer,
                "configurations", "add_config", "edit_applications", "edit_application_versions"));
        applicationDAO = DB.get(ApplicationDAO.class);
        resource = new ConfigurationResource(DB.get(ConfigurationDAO.class), applicationDAO,
                new PushService(null, null, null, null, false), DB.get(CustomerDAO.class), DB.get(UserDAO.class),
                "https://mdm.example.test", Fakes.noExtensionPoints());
    }

    @After
    public void tearDown() {
        SecurityContext.release();
    }

    @Test
    public void aSaveOpenedBeforeANewVersionKeepsTheNewVersion() throws Exception {
        int id = configuration("follows", true, 1);
        ObjectNode opened = opened(id);
        newVersion();
        assertEquals(v2 + "|" + v2 + "|" + v2, stored(id));

        opened.put("description", "an unrelated change");
        save(opened);
        assertEquals(v2 + "|" + v2 + "|" + v2, stored(id));
    }

    @Test
    public void withoutFollowASaveKeepsTheVersionItSends() throws Exception {
        int id = configuration("pinned", false, 1);
        ObjectNode opened = opened(id);
        newVersion();
        save(opened);
        assertEquals(v1 + "|" + v1 + "|" + v1, stored(id));
    }

    @Test
    public void aNewFollowingConfigurationStartsOnTheLatest() throws Exception {
        int id = configuration("template", true, 1);
        ObjectNode opened = opened(id);
        newVersion();
        opened.remove("id");
        opened.put("name", "created");
        save(opened);
        int created = DB.scalar("SELECT id FROM configurations WHERE customerId = " + customer + " AND name = 'created'");
        assertEquals(v2 + "|" + v2 + "|" + v2, stored(created));
    }

    @Test
    public void aNewVersionLeavesAnAppSetToRemoveAndItsMainAndContentApp() throws Exception {
        int id = configuration("removes", true, 2);
        int installs = configuration("installs", true, 1);
        newVersion();
        assertEquals(v1 + "|" + v1 + "|" + v1, stored(id));
        assertEquals("another configuration's Remove holds nothing back", v2 + "|" + v2 + "|" + v2, stored(installs));
    }

    @Test
    public void anotherVersionSetToRemoveDoesNotHoldTheMainAndContentApp() throws Exception {
        int id = configuration("replaces", true, 1);
        int old = DB.scalar("INSERT INTO applicationVersions (applicationId, version) VALUES (" + app + ", '0.9') RETURNING id");
        link(id, old, 2);
        newVersion();
        assertEquals(old + "," + v2 + "|" + v2 + "|" + v2, stored(id));
    }

    @Test
    public void aPutWithoutAutoUpdateKeepsFollowingOnWhileExplicitFalseTurnsItOff() throws Exception {
        int id = configuration("api-follows", true, 1);
        ObjectNode body = (ObjectNode) JSON.readTree(JSON.writeValueAsString(resource.getConfigurationById(id).getData()));
        body.remove("autoUpdate");
        body.put("description", "scripted edit");
        save(body);
        assertEquals("true", DB.text("SELECT autoUpdate::text FROM configurations WHERE id = " + id));
        Configuration afterFirstSave = (Configuration) resource.getConfigurationById(id).getData();
        assertTrue(afterFirstSave.isAutoUpdate());

        body = (ObjectNode) JSON.readTree(JSON.writeValueAsString(afterFirstSave));
        body.put("autoUpdate", false);
        save(body);
        assertEquals("false", DB.text("SELECT autoUpdate::text FROM configurations WHERE id = " + id));
        assertFalse(((Configuration) resource.getConfigurationById(id).getData()).isAutoUpdate());
    }

    @Test
    public void switchingFollowOnWithoutApplicationsCatchesUpToLatest() throws Exception {
        int id = configuration("catch-up", false, 1);
        newVersion();
        assertEquals(v1 + "|" + v1 + "|" + v1, stored(id));

        ObjectNode body = (ObjectNode) JSON.readTree(JSON.writeValueAsString(resource.getConfigurationById(id).getData()));
        body.remove("applications");
        body.put("autoUpdate", true);
        save(body);
        assertEquals(v2 + "|" + v2 + "|" + v2, stored(id));
    }

    @Test
    public void insertingNewLatestVersionMovesFollowersOnlyAndReportsMovedConfigurationIds() throws Exception {
        int follower = configuration("dao-follower", true, 1);
        int pinned = configuration("dao-pinned", false, 1);
        int removed = configuration("dao-removed", true, 2);

        ApplicationVersion v = new ApplicationVersion();
        v.setApplicationId(app);
        v.setVersion("2.0");
        Set<Integer> moved = new LinkedHashSet<>();
        int createdId = applicationDAO.insertApplicationVersion(v, moved);

        assertEquals(Collections.singleton(follower), moved);
        assertEquals(createdId + "|" + createdId + "|" + createdId, stored(follower));
        assertEquals(v1 + "|" + v1 + "|" + v1, stored(pinned));
        assertEquals(v1 + "|" + v1 + "|" + v1, stored(removed));

        ApplicationVersion older = new ApplicationVersion();
        older.setApplicationId(app);
        older.setVersion("0.8");
        Set<Integer> movedOlder = new LinkedHashSet<>();
        applicationDAO.insertApplicationVersion(older, movedOlder);
        assertTrue(movedOlder.isEmpty());
        assertEquals(createdId + "|" + createdId + "|" + createdId, stored(follower));
    }

    // ---------------------------------------------------------------------------------------------------- helpers

    /** A kiosk configuration with the app on version 1.0 as its link (with that action), main and content app. */
    private int configuration(String name, boolean follow, int action) throws Exception {
        int id = DB.configuration(customer, name);
        link(id, v1, action);
        DB.sql("UPDATE configurations SET autoUpdate = " + follow + ", kioskMode = true, mainAppId = " + v1
                + ", contentAppId = " + v1 + ", scheduleAppUpdate = false WHERE id = " + id);
        return id;
    }

    private void link(int configuration, int version, int action) throws Exception {
        DB.sql("INSERT INTO configurationApplications (configurationId, applicationId, applicationVersionId, action, "
                + "remove, showIcon) VALUES (" + configuration + ", " + app + ", " + version + ", " + action + ", "
                + (action == 2) + ", true)");
    }

    /** What the console holds once the editor is open: GET /{id} with the app list from GET /applications/{id}. */
    private ObjectNode opened(int id) throws Exception {
        ObjectNode body = (ObjectNode) JSON.readTree(JSON.writeValueAsString(resource.getConfigurationById(id).getData()));
        body.putArray("applications").addObject().put("id", app).put("action", 1).put("showIcon", true)
                .put("usedVersionId", v1);
        return body;
    }

    /** Version 2.0 becomes the latest, and the following configurations move to it as ApplicationDAO moves them. */
    private void newVersion() throws Exception {
        v2 = DB.scalar("INSERT INTO applicationVersions (applicationId, version) VALUES (" + app + ", '2.0') RETURNING id");
        DB.sql("UPDATE applications SET latestVersion = " + v2 + " WHERE id = " + app);
        ApplicationMapper mapper = DB.get(ApplicationMapper.class);
        mapper.autoUpdateConfigurationsApplication(app, v2);
        mapper.autoUpdateConfigurationsMainApplication(app, v2);
        mapper.autoUpdateConfigurationsContentApplication(app, v2);
    }

    private void save(ObjectNode body) throws Exception {
        Response r = resource.updateConfiguration(JSON.readValue(body.toString(), Configuration.class));
        assertEquals(r.getMessage(), Response.ResponseStatus.OK, r.getStatus());
    }

    /** The versions of the links, the main app and the content app. */
    private static String stored(int id) throws Exception {
        return DB.text("SELECT (SELECT string_agg(applicationVersionId::text, ',' "
                + "ORDER BY applicationVersionId) FROM configurationApplications "
                + "WHERE configurationId = c.id) || '|' || COALESCE(mainAppId::text, 'none') || '|' || "
                + "COALESCE(contentAppId::text, 'none') FROM configurations c WHERE id = " + id);
    }
}
