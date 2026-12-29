/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */
package com.hmdm.persistence;

import com.hmdm.persistence.domain.User;
import com.hmdm.persistence.mapper.ApplicationMapper;
import com.hmdm.persistence.mapper.UserMapper;
import com.hmdm.rest.json.ApplicationConfigurationLink;
import com.hmdm.rest.json.ApplicationVersionConfigurationLink;
import com.hmdm.rest.json.LinkConfigurationsToAppVersionRequest;
import com.hmdm.rest.json.LookupItem;
import com.hmdm.security.SecurityContext;
import com.hmdm.security.SecurityException;
import com.hmdm.testsupport.PgDatabase;
import org.junit.After;
import org.junit.ClassRule;
import org.junit.Test;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Shared-mode tenant isolation for user device-group and configuration access on real PostgreSQL 18:
 * <ul>
 *     <li>every {@code UserMapper} query built on {@code userDataSelect} reads only the account's own customer's
 *     groups and configurations — a stored access row naming another customer's group or configuration shows neither
 *     its id nor its name;</li>
 *     <li>a limited user unlinking or updating an application version's configuration links (including a shared master
 *     application) changes only configurations of their own customer that they may reach, and leaves the other
 *     tenant's links completely unchanged even when a cross-tenant {@code userConfigurationAccess} row exists;</li>
 *     <li>user access cleanup and customer-ownership lookup queries in {@code UserMapper} act only on the caller's
 *     customer and leave foreign-tenant rows unchanged.</li>
 * </ul>
 *
 * <p>Runs when MDMESH_TEST_PG_URL is set ({@link PgDatabase}).</p>
 */
public class UserAccessTenantPgTest {

    private static final int PLAIN_USER = 3;
    private static final String LEGACY_MD5 = "0123456789abcdef0123456789abcdef";

    @ClassRule
    public static final PgDatabase DB = new PgDatabase("user_access_it_");

    @After
    public void tearDown() {
        SecurityContext.release();
    }

    @Test
    public void everyUserDataSelectQueryReturnsOnlyOwnTenantsGroupsAndConfigurations() throws Exception {
        int tenantA = DB.customer();
        int tenantB = DB.customer();
        int groupA = group(tenantA, "tenant-a-group");
        group(tenantA, "tenant-a-ungranted-group");
        int groupB = group(tenantB, "tenant-b-secret-group");
        group(tenantB, "tenant-b-ungranted-group");
        int configA = DB.configuration(tenantA, "tenant-a-config");
        DB.configuration(tenantA, "tenant-a-ungranted-config");
        int configB = DB.configuration(tenantB, "tenant-b-secret-config");
        DB.configuration(tenantB, "tenant-b-ungranted-config");

        String tag = uniqueTag();
        String loginA = "shared-filter-" + tag + "-a";
        String emailA = loginA + "@tenant-a.example.test";
        String tokenA = "reset-" + tag;
        int userA = limitedUser(tenantA, loginA, emailA, LEGACY_MD5, tokenA);

        String loginB = "shared-filter-" + tag + "-b";
        String emailB = loginB + "@tenant-b.example.test";
        int userB = limitedUser(tenantB, loginB, emailB, "x", null);

        // Both tenants carry a valid own-tenant row AND a cross-tenant row in each access table.
        DB.sql(
                "INSERT INTO userDeviceGroupsAccess (userId, groupId) VALUES "
                        + "(" + userA + ", " + groupA + "), (" + userA + ", " + groupB + "), "
                        + "(" + userB + ", " + groupB + "), (" + userB + ", " + groupA + ")",
                "INSERT INTO userConfigurationAccess (userId, configurationId) VALUES "
                        + "(" + userA + ", " + configA + "), (" + userA + ", " + configB + "), "
                        + "(" + userB + ", " + configB + "), (" + userB + ", " + configA + ")"
        );

        UserMapper users = DB.get(UserMapper.class);

        assertOnlyAccess(users.findById(userA), groupA, "tenant-a-group", configA, "tenant-a-config");
        assertOnlyAccess(users.findByLogin(loginA), groupA, "tenant-a-group", configA, "tenant-a-config");
        assertOnlyAccess(users.findByEmail(emailA), groupA, "tenant-a-group", configA, "tenant-a-config");
        assertOnlyAccess(users.findByPasswordResetToken(tokenA), groupA, "tenant-a-group", configA, "tenant-a-config");

        List<User> allA = users.findAll(tenantA);
        assertEquals("findAll(tenantA) must return only Tenant A's user",
                Collections.singletonList(userA),
                allA.stream().map(User::getId).collect(Collectors.toList()));
        assertOnlyAccess(allA.get(0), groupA, "tenant-a-group", configA, "tenant-a-config");

        List<User> filteredA = users.findAllByFilter(tenantA, "%shared-filter-" + tag + "%");
        assertEquals("findAllByFilter(tenantA) must exclude Tenant B's matching user",
                Collections.singletonList(userA),
                filteredA.stream().map(User::getId).collect(Collectors.toList()));
        assertOnlyAccess(filteredA.get(0), groupA, "tenant-a-group", configA, "tenant-a-config");

        User oldPasswordA = users.findAllWithOldPassword().stream()
                .filter(u -> Integer.valueOf(userA).equals(u.getId()))
                .findFirst()
                .orElse(null);
        assertNotNull("findAllWithOldPassword must return userA", oldPasswordA);
        assertOnlyAccess(oldPasswordA, groupA, "tenant-a-group", configA, "tenant-a-config");

        // Symmetry: Tenant B's user reads Tenant B's own group and configuration, never Tenant A's.
        assertOnlyAccess(users.findById(userB), groupB, "tenant-b-secret-group", configB, "tenant-b-secret-config");
        List<User> allB = users.findAll(tenantB);
        assertEquals(Collections.singletonList(userB),
                allB.stream().map(User::getId).collect(Collectors.toList()));
        assertOnlyAccess(allB.get(0), groupB, "tenant-b-secret-group", configB, "tenant-b-secret-config");
    }

    @Test
    public void foreignOnlyAccessRowsYieldEmptyAccessAndCrossTenantUserReadIsDenied() throws Exception {
        int tenantA = DB.customer();
        int tenantB = DB.customer();
        group(tenantA, "tenant-a-ungranted-group");
        DB.configuration(tenantA, "tenant-a-ungranted-config");
        int groupB = group(tenantB, "tenant-b-only-group");
        int configB = DB.configuration(tenantB, "tenant-b-only-config");

        String tag = uniqueTag();
        String loginA = "foreign-only-" + tag + "-a";
        String emailA = loginA + "@a.test";
        String tokenA = "foreign-reset-" + tag;
        int userA = limitedUser(tenantA, loginA, emailA, LEGACY_MD5, tokenA);
        int userB = limitedUser(tenantB, "foreign-only-" + tag + "-b", "b-" + tag + "@b.test", "x", null);

        DB.sql(
                "INSERT INTO userDeviceGroupsAccess (userId, groupId) VALUES "
                        + "(" + userA + ", " + groupB + "), (" + userB + ", " + groupB + ")",
                "INSERT INTO userConfigurationAccess (userId, configurationId) VALUES "
                        + "(" + userA + ", " + configB + "), (" + userB + ", " + configB + ")"
        );

        String tenantBGroupAccessBefore = tenantGroupAccessSnapshot(tenantB);
        String tenantBConfigAccessBefore = tenantConfigAccessSnapshot(tenantB);

        UserMapper users = DB.get(UserMapper.class);

        List<User> allA = users.findAll(tenantA);
        assertEquals("findAll(tenantA) must return only Tenant A's user",
                Collections.singletonList(userA),
                allA.stream().map(User::getId).collect(Collectors.toList()));

        List<User> filteredA = users.findAllByFilter(tenantA, "%foreign-only-" + tag + "%");
        assertEquals("findAllByFilter(tenantA) must exclude Tenant B's matching user",
                Collections.singletonList(userA),
                filteredA.stream().map(User::getId).collect(Collectors.toList()));

        User oldPasswordA = users.findAllWithOldPassword().stream()
                .filter(u -> Integer.valueOf(userA).equals(u.getId()))
                .findFirst()
                .orElse(null);
        assertNotNull("findAllWithOldPassword must return userA", oldPasswordA);

        for (User read : Arrays.asList(
                users.findById(userA),
                users.findByLogin(loginA),
                users.findByEmail(emailA),
                users.findByPasswordResetToken(tokenA),
                allA.get(0),
                filteredA.get(0),
                oldPasswordA)) {
            assertNotNull(read);
            assertTrue("foreign group row must yield empty groups, got " + read.getGroups(),
                    read.getGroups() == null || read.getGroups().isEmpty());
            assertTrue("foreign configuration row must yield empty configurations, got " + read.getConfigurations(),
                    read.getConfigurations() == null || read.getConfigurations().isEmpty());
        }

        SecurityContext.init(users.findById(userA));
        try {
            DB.get(UserDAO.class).getUserDetails(userB);
            fail("Tenant A user must not read Tenant B user via UserDAO.getUserDetails");
        } catch (SecurityException expected) {
            // denied
        }

        assertEquals(tenantBGroupAccessBefore, tenantGroupAccessSnapshot(tenantB));
        assertEquals(tenantBConfigAccessBefore, tenantConfigAccessSnapshot(tenantB));
    }

    @Test
    public void limitedUserVersionUnlinkTouchesOwnAccessibleConfigsOnlyAndLeavesTenantBUnchanged() throws Exception {
        int master = masterCustomer();
        int tenantA = DB.customer();
        int tenantB = DB.customer();

        int[] commonApp = appWithVersion(master, "com.example.common." + uniqueTag(), "1.0");
        int commonAppId = commonApp[0];
        int commonVersionId = commonApp[1];
        int otherVersionId = addVersion(commonAppId, "2.0");

        int configAAllowed = DB.configuration(tenantA, "a-allowed");
        int configAUngranted = DB.configuration(tenantA, "a-ungranted");
        int configBRogueAccess = DB.configuration(tenantB, "b-rogue");
        int configBOther = DB.configuration(tenantB, "b-other");

        String tag = uniqueTag();
        int userA = limitedUser(tenantA, "lim-a-" + tag, "lim-a-" + tag + "@a.test", "x", null);
        int otherUserA = limitedUser(tenantA, "lim-a2-" + tag, "lim-a2-" + tag + "@a.test", "x", null);
        int userB = limitedUser(tenantB, "lim-b-" + tag, "lim-b-" + tag + "@b.test", "x", null);

        // userA has own configAAllowed AND a rogue cross-tenant row to configBRogueAccess.
        // otherUserA has configAUngranted (proving userId=#{userId} prevents unlinking another user's config).
        // userB has configBRogueAccess and configBOther.
        DB.sql(
                "INSERT INTO userConfigurationAccess (userId, configurationId) VALUES "
                        + "(" + userA + ", " + configAAllowed + "), "
                        + "(" + userA + ", " + configBRogueAccess + "), "
                        + "(" + otherUserA + ", " + configAUngranted + "), "
                        + "(" + userB + ", " + configBRogueAccess + "), "
                        + "(" + userB + ", " + configBOther + ")"
        );

        linkAppVersion(configAAllowed, commonAppId, commonVersionId, 1, true, false);
        linkAppVersion(configAAllowed, commonAppId, otherVersionId, 1, true, false);
        linkAppVersion(configAUngranted, commonAppId, commonVersionId, 1, false, false);
        linkAppVersion(configBRogueAccess, commonAppId, commonVersionId, 1, false, false);
        linkAppVersion(configBOther, commonAppId, commonVersionId, 2, true, true);

        String tenantBLinksBefore = tenantConfigAppLinksSnapshot(tenantB);
        String tenantAUngrantedBefore = configAppLinksSnapshot(configAUngranted);
        String otherVersionLinkBefore = configAppLinksForVersionSnapshot(configAAllowed, otherVersionId);

        ApplicationMapper apps = DB.get(ApplicationMapper.class);

        // Same-tenant limited-user unlink: only Tenant A's accessible config + targeted version is removed.
        apps.removeApplicationVersionConfigurationsForLimitedUser(tenantA, userA, commonVersionId);

        assertEquals("accessible Tenant A link for target version must be removed",
                0, countConfigAppLinks(configAAllowed, commonVersionId));
        assertEquals("other version on same config must stay intact",
                otherVersionLinkBefore, configAppLinksForVersionSnapshot(configAAllowed, otherVersionId));
        assertEquals("ungranted Tenant A config (granted only to otherUserA) must stay intact",
                tenantAUngrantedBefore, configAppLinksSnapshot(configAUngranted));
        assertEquals("Tenant B links must remain completely unchanged despite rogue userA access row",
                tenantBLinksBefore, tenantConfigAppLinksSnapshot(tenantB));

        // Cross-tenant attempt passing Tenant A's customerId with Tenant B's userId: 0 rows affected.
        apps.removeApplicationVersionConfigurationsForLimitedUser(tenantA, userB, commonVersionId);
        assertEquals("cross-tenant userId must not touch Tenant B rows",
                tenantBLinksBefore, tenantConfigAppLinksSnapshot(tenantB));
        assertEquals("cross-tenant userId must not touch Tenant A's remaining rows",
                tenantAUngrantedBefore, configAppLinksSnapshot(configAUngranted));

        // Repeated call when userA only has the rogue foreign access row left: 0 rows affected.
        apps.removeApplicationVersionConfigurationsForLimitedUser(tenantA, userA, commonVersionId);
        assertEquals("foreign-only remaining access row must leave Tenant B unchanged",
                tenantBLinksBefore, tenantConfigAppLinksSnapshot(tenantB));
    }

    @Test
    public void limitedUserDaoOperationsIsolateTenantsAndDenyForeignPrivateApp() throws Exception {
        int master = masterCustomer();
        int tenantA = DB.customer();
        int tenantB = DB.customer();

        int[] commonApp = appWithVersion(master, "com.example.dao.common." + uniqueTag(), "1.0");
        int commonAppId = commonApp[0];
        int commonVersionId = commonApp[1];

        int[] privateAppB = appWithVersion(tenantB, "com.example.dao.privateb." + uniqueTag(), "1.0");
        int privateAppBId = privateAppB[0];
        int privateVersionBId = privateAppB[1];

        int configAAllowed = DB.configuration(tenantA, "dao-a-allowed");
        int configAUngranted = DB.configuration(tenantA, "dao-a-ungranted");
        int configB = DB.configuration(tenantB, "dao-b");

        String tag = uniqueTag();
        int userAId = limitedUser(tenantA, "dao-lim-a-" + tag, "dao-lim-a-" + tag + "@a.test", "x", null);

        // Grant userA access to configAAllowed AND plant a rogue cross-tenant row to Tenant B's configB.
        DB.sql("INSERT INTO userConfigurationAccess (userId, configurationId) VALUES "
                + "(" + userAId + ", " + configAAllowed + "), (" + userAId + ", " + configB + ")");

        linkAppVersion(configAAllowed, commonAppId, commonVersionId, 1, true, false);
        linkAppVersion(configAUngranted, commonAppId, commonVersionId, 1, true, false);
        linkAppVersion(configB, commonAppId, commonVersionId, 1, false, false);
        linkAppVersion(configB, privateAppBId, privateVersionBId, 1, true, false);

        String tenantBLinksBefore = tenantConfigAppLinksSnapshot(tenantB);
        String tenantAUngrantedBefore = configAppLinksSnapshot(configAUngranted);

        User userA = DB.get(UserMapper.class).findById(userAId);
        SecurityContext.init(userA);
        ApplicationMapper apps = DB.get(ApplicationMapper.class);
        ApplicationDAO dao = DB.get(ApplicationDAO.class);

        // Read paths for the common app must return only Tenant A's accessible configuration.
        List<ApplicationConfigurationLink> appLinks = apps.getApplicationConfigurations(tenantA, userAId, commonAppId);
        assertEquals(Collections.singletonList(configAAllowed),
                appLinks.stream().map(ApplicationConfigurationLink::getConfigurationId).collect(Collectors.toList()));

        List<ApplicationVersionConfigurationLink> versionLinks = apps.getApplicationVersionConfigurationsWithCandidates(
                tenantA, userAId, commonAppId, commonVersionId);
        assertEquals(Collections.singletonList(configAAllowed),
                versionLinks.stream().map(ApplicationVersionConfigurationLink::getConfigurationId)
                        .collect(Collectors.toList()));

        // DAO unlink of the common app version removes only configAAllowed and leaves Tenant B untouched.
        dao.removeApplicationConfigurationsByVersionId(commonVersionId, userA);
        assertEquals(0, countConfigAppLinks(configAAllowed, commonVersionId));
        assertEquals(tenantAUngrantedBefore, configAppLinksSnapshot(configAUngranted));
        assertEquals(tenantBLinksBefore, tenantConfigAppLinksSnapshot(tenantB));

        // DAO update attempting to link configAAllowed, configAUngranted, and Tenant B's configB:
        // only configAAllowed is written; configAUngranted and Tenant B stay unchanged.
        LinkConfigurationsToAppVersionRequest request = new LinkConfigurationsToAppVersionRequest();
        request.setApplicationVersionId(commonVersionId);
        request.setConfigurations(new ArrayList<>(Arrays.asList(
                versionLink(configAAllowed, 1, false),
                versionLink(configAUngranted, 2, false),
                versionLink(configB, 2, true)
        )));
        assertEquals(Collections.singleton(configAAllowed),
                dao.updateApplicationVersionConfigurations(request, userA));

        assertEquals(1, countConfigAppLinks(configAAllowed, commonVersionId));
        assertEquals(tenantAUngrantedBefore, configAppLinksSnapshot(configAUngranted));
        assertEquals(tenantBLinksBefore, tenantConfigAppLinksSnapshot(tenantB));

        // Cross-tenant private app version unlink is denied and leaves Tenant B untouched.
        try {
            dao.removeApplicationConfigurationsByVersionId(privateVersionBId, userA);
            fail("Tenant A user must not unlink Tenant B's private application version");
        } catch (SecurityException expected) {
            // denied
        }
        assertEquals(tenantBLinksBefore, tenantConfigAppLinksSnapshot(tenantB));
    }

    @Test
    public void userAccessCleanupAndOwnershipLookupsAreScopedToTheCallersTenant() throws Exception {
        int tenantA = DB.customer();
        int tenantB = DB.customer();
        int groupA = group(tenantA, "cleanup-a-group");
        int groupB = group(tenantB, "cleanup-b-group");
        int configA = DB.configuration(tenantA, "cleanup-a-config");
        int configB = DB.configuration(tenantB, "cleanup-b-config");

        String tag = uniqueTag();
        int userA = limitedUser(tenantA, "clean-a-" + tag, "clean-a-" + tag + "@a.test", "x", null);
        int userB = limitedUser(tenantB, "clean-b-" + tag, "clean-b-" + tag + "@b.test", "x", null);

        DB.sql(
                "INSERT INTO userDeviceGroupsAccess (userId, groupId) VALUES "
                        + "(" + userA + ", " + groupA + "), (" + userB + ", " + groupB + ")",
                "INSERT INTO userConfigurationAccess (userId, configurationId) VALUES "
                        + "(" + userA + ", " + configA + "), (" + userB + ", " + configB + ")"
        );

        String tenantAGroupAccessBefore = tenantGroupAccessSnapshot(tenantA);
        String tenantAConfigAccessBefore = tenantConfigAccessSnapshot(tenantA);
        String tenantBGroupAccessBefore = tenantGroupAccessSnapshot(tenantB);
        String tenantBConfigAccessBefore = tenantConfigAccessSnapshot(tenantB);

        UserMapper users = DB.get(UserMapper.class);

        // Customer ownership lookups return only own-tenant IDs and empty for foreign-only IDs.
        assertEquals(Collections.singletonList(groupA),
                users.findCustomerGroupIds(tenantA, Arrays.asList(groupA, groupB)));
        assertEquals(Collections.emptyList(),
                users.findCustomerGroupIds(tenantA, Collections.singletonList(groupB)));
        assertEquals(Collections.singletonList(configA),
                users.findCustomerConfigurationIds(tenantA, Arrays.asList(configA, configB)));
        assertEquals(Collections.emptyList(),
                users.findCustomerConfigurationIds(tenantA, Collections.singletonList(configB)));

        // Cross-tenant delete attempts using Tenant A's customerId against Tenant B's userId change 0 rows
        // in either tenant.
        users.removeDeviceGroupsAccessByUserId(tenantA, userB);
        users.removeConfigurationAccessByUserId(tenantA, userB);
        assertEquals(tenantAGroupAccessBefore, tenantGroupAccessSnapshot(tenantA));
        assertEquals(tenantAConfigAccessBefore, tenantConfigAccessSnapshot(tenantA));
        assertEquals(tenantBGroupAccessBefore, tenantGroupAccessSnapshot(tenantB));
        assertEquals(tenantBConfigAccessBefore, tenantConfigAccessSnapshot(tenantB));

        // Same-tenant cleanup deletes Tenant A's rows and leaves Tenant B's rows untouched.
        users.removeDeviceGroupsAccessByUserId(tenantA, userA);
        users.removeConfigurationAccessByUserId(tenantA, userA);
        assertEquals(0, DB.scalar("SELECT count(*) FROM userDeviceGroupsAccess WHERE userId = " + userA));
        assertEquals(0, DB.scalar("SELECT count(*) FROM userConfigurationAccess WHERE userId = " + userA));
        assertEquals(tenantBGroupAccessBefore, tenantGroupAccessSnapshot(tenantB));
        assertEquals(tenantBConfigAccessBefore, tenantConfigAccessSnapshot(tenantB));
    }

    // ---------------------------------------------------------------------------------------------------- helpers

    private static void assertOnlyAccess(User user, int expectedGroupId, String expectedGroupName,
                                         int expectedConfigId, String expectedConfigName) {
        assertNotNull(user);
        assertEquals(1, user.getGroups().size());
        assertEquals(expectedGroupId, (int) user.getGroups().get(0).getId());
        assertEquals(expectedGroupName, user.getGroups().get(0).getName());

        assertEquals(1, user.getConfigurations().size());
        assertEquals(expectedConfigId, (int) user.getConfigurations().get(0).getId());
        assertEquals(expectedConfigName, user.getConfigurations().get(0).getName());
    }

    private static String uniqueTag() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 8);
    }

    private static int masterCustomer() throws SQLException {
        String name = "m" + uniqueTag();
        return DB.scalar("INSERT INTO customers (name, filesDir, prefix, master) VALUES ('" + name + "', '" + name
                + "', '" + name + "', TRUE) RETURNING id");
    }

    private static int group(int customerId, String name) throws SQLException {
        return DB.scalar("INSERT INTO groups (name, customerId) VALUES ('" + name + "', " + customerId
                + ") RETURNING id");
    }

    private static int limitedUser(int customerId, String login, String email, String password, String resetToken)
            throws SQLException {
        String tokenSql = resetToken == null ? "NULL" : "'" + resetToken + "'";
        return DB.scalar("INSERT INTO users (login, email, name, password, customerId, userRoleId, "
                + "allDevicesAvailable, allConfigAvailable, passwordResetToken) VALUES ('"
                + login + "', '" + email + "', '" + login + "', '" + password + "', " + customerId + ", "
                + PLAIN_USER + ", FALSE, FALSE, " + tokenSql + ") RETURNING id");
    }

    private static int[] appWithVersion(int customerId, String pkg, String version) throws SQLException {
        int appId = DB.scalar("INSERT INTO applications (pkg, name, customerId) VALUES ('" + pkg + "', '" + pkg
                + "', " + customerId + ") RETURNING id");
        int versionId = addVersion(appId, version);
        DB.sql("UPDATE applications SET latestVersion = " + versionId + " WHERE id = " + appId);
        return new int[]{appId, versionId};
    }

    private static int addVersion(int appId, String version) throws SQLException {
        return DB.scalar("INSERT INTO applicationVersions (applicationId, version) VALUES (" + appId + ", '" + version
                + "') RETURNING id");
    }

    private static void linkAppVersion(int configurationId, int applicationId, int applicationVersionId,
                                       int action, boolean showIcon, boolean remove) throws SQLException {
        DB.sql("INSERT INTO configurationApplications "
                + "(configurationId, applicationId, applicationVersionId, action, showIcon, remove) VALUES ("
                + configurationId + ", " + applicationId + ", " + applicationVersionId + ", "
                + action + ", " + showIcon + ", " + remove + ")");
    }

    private static ApplicationVersionConfigurationLink versionLink(int configurationId, int action, boolean showIcon) {
        ApplicationVersionConfigurationLink link = new ApplicationVersionConfigurationLink();
        link.setConfigurationId(configurationId);
        link.setAction(action);
        link.setShowIcon(showIcon);
        return link;
    }

    private static int countConfigAppLinks(int configurationId, int applicationVersionId) throws SQLException {
        return DB.scalar("SELECT count(*) FROM configurationApplications WHERE configurationId = " + configurationId
                + " AND applicationVersionId = " + applicationVersionId);
    }

    private static String tenantConfigAppLinksSnapshot(int customerId) throws SQLException {
        return DB.text("SELECT COALESCE(jsonb_agg(to_jsonb(t) ORDER BY t.id), '[]'::jsonb)::text "
                + "FROM configurationApplications t "
                + "WHERE t.configurationId IN (SELECT id FROM configurations WHERE customerId = " + customerId + ")");
    }

    private static String configAppLinksSnapshot(int configurationId) throws SQLException {
        return DB.text("SELECT COALESCE(jsonb_agg(to_jsonb(t) ORDER BY t.id), '[]'::jsonb)::text "
                + "FROM configurationApplications t WHERE t.configurationId = " + configurationId);
    }

    private static String configAppLinksForVersionSnapshot(int configurationId, int applicationVersionId)
            throws SQLException {
        return DB.text("SELECT COALESCE(jsonb_agg(to_jsonb(t) ORDER BY t.id), '[]'::jsonb)::text "
                + "FROM configurationApplications t WHERE t.configurationId = " + configurationId
                + " AND t.applicationVersionId = " + applicationVersionId);
    }

    private static String tenantGroupAccessSnapshot(int customerId) throws SQLException {
        return DB.text("SELECT COALESCE(jsonb_agg(to_jsonb(t) ORDER BY t.id), '[]'::jsonb)::text "
                + "FROM userDeviceGroupsAccess t "
                + "WHERE t.userId IN (SELECT id FROM users WHERE customerId = " + customerId + ")");
    }

    private static String tenantConfigAccessSnapshot(int customerId) throws SQLException {
        return DB.text("SELECT COALESCE(jsonb_agg(to_jsonb(t) ORDER BY t.id), '[]'::jsonb)::text "
                + "FROM userConfigurationAccess t "
                + "WHERE t.userId IN (SELECT id FROM users WHERE customerId = " + customerId + ")");
    }
}
