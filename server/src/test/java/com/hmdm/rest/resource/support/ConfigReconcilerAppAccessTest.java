package com.hmdm.rest.resource.support;

import com.hmdm.persistence.domain.Application;
import com.hmdm.persistence.domain.Configuration;
import com.hmdm.persistence.domain.ManagedAppAccess;
import com.hmdm.persistence.domain.ManagedAppPermission;
import com.hmdm.rest.json.agent.DesiredConfig;
import com.hmdm.rest.resource.support.ConfigReconcilerPermissionCapabilityTest.FakeUnsecureDAO;
import com.hmdm.testsupport.Fakes;
import com.hmdm.util.DesiredConfigBuilder;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static com.hmdm.rest.resource.support.ConfigReconcilerPermissionCapabilityTest.deviceThatApplied;
import static com.hmdm.rest.resource.support.ConfigReconcilerPermissionCapabilityTest.device;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * An agent without {@code app.appAccess} must not acknowledge a list it never received, and the sections it lacks are
 * told apart from the ones it has, alone or together.
 */
public class ConfigReconcilerAppAccessTest {
    private static final Set<String> OLD_AGENT = Collections.singleton(DesiredConfigBuilder.CAPABILITY);
    private static final Set<String> PERMISSIONS_ONLY = tokens(DesiredConfigBuilder.APP_PERMISSIONS_CAPABILITY);
    private static final Set<String> ACCESS_ONLY = tokens(DesiredConfigBuilder.APP_ACCESS_CAPABILITY);
    private static final Set<String> NEW_AGENT = tokens(DesiredConfigBuilder.APP_PERMISSIONS_CAPABILITY,
            DesiredConfigBuilder.APP_ACCESS_CAPABILITY);

    private static Set<String> tokens(String... more) {
        Set<String> all = new HashSet<String>(Collections.singleton(DesiredConfigBuilder.CAPABILITY));
        all.addAll(Arrays.asList(more));
        return all;
    }

    private static ManagedAppAccess access(String pkg, String state) {
        ManagedAppAccess rule = new ManagedAppAccess();
        rule.setPackageName(pkg); rule.setState(state);
        return rule;
    }

    private static ManagedAppPermission denyCamera() {
        ManagedAppPermission rule = new ManagedAppPermission();
        rule.setApplicationId(4); rule.setPermission("android.permission.CAMERA"); rule.setState("deny");
        return rule;
    }

    private static List<ManagedAppAccess> hideChrome() {
        return Collections.singletonList(access("com.android.chrome", "hidden"));
    }

    private static ConfigReconciler reconciler(List<ManagedAppAccess> access, List<ManagedAppPermission> permissions,
                                               com.hmdm.persistence.AgentCommandDAO commands) {
        Configuration configuration = new Configuration();
        configuration.setId(7);
        configuration.setCustomerId(1);
        Application app = new Application();
        app.setId(4); app.setPkg("org.example.camera"); app.setAction(DesiredConfigBuilder.ACTION_INSTALL);
        FakeUnsecureDAO dao = new FakeUnsecureDAO(configuration, Collections.singletonList(app), permissions);
        dao.access = access;
        return new ConfigReconciler(dao, commands, Fakes.noExtensionPoints());
    }

    private static ConfigReconciler reconciler(List<ManagedAppAccess> access) {
        return reconciler(access, Collections.<ManagedAppPermission>emptyList(), null);
    }

    private static String revisionSentTo(ConfigReconciler reconciler, Set<String> tokens) {
        return reconciler.currentDocument(device(), tokens).getRevision();
    }

    /** An existing configuration has no list: no agent's revision moves, whatever it can apply. */
    @Test
    public void aConfigurationWithoutAListGivesEveryAgentTheRevisionItHadBefore() {
        for (List<ManagedAppAccess> none : Arrays.<List<ManagedAppAccess>>asList(null,
                Collections.<ManagedAppAccess>emptyList(),
                Collections.singletonList(access("com.example.a", "allowed")))) {
            ConfigReconciler reconciler = reconciler(none);
            assertNull(reconciler.currentDocument(device(), NEW_AGENT).getAppAccess());
            assertEquals(revisionSentTo(reconciler, OLD_AGENT), revisionSentTo(reconciler, ACCESS_ONLY));
            assertEquals(revisionSentTo(reconciler, PERMISSIONS_ONLY), revisionSentTo(reconciler, NEW_AGENT));
            assertEquals(revisionSentTo(reconciler(null), NEW_AGENT), revisionSentTo(reconciler, NEW_AGENT));
        }
    }

    @Test
    public void anOlderAgentGetsTheDocumentWithoutTheListUnderItsOwnRevision() {
        ConfigReconciler reconciler = reconciler(hideChrome());
        DesiredConfig old = reconciler.currentDocument(device(), OLD_AGENT);
        DesiredConfig capable = reconciler.currentDocument(device(), ACCESS_ONLY);
        assertNull(old.getAppAccess());
        assertEquals(1, capable.getAppAccess().size());
        assertEquals("com.android.chrome", capable.getAppAccess().get(0).getPackageName());
        assertNotEquals(old.getRevision(), capable.getRevision());
        assertEquals("what it gets is what the list-less configuration is",
                revisionSentTo(reconciler(null), OLD_AGENT), old.getRevision());
        assertEquals("the same document is built again, whoever asked first", 1,
                reconciler.currentDocument(device(), NEW_AGENT).getAppAccess().size());
    }

    @Test
    public void anOlderAgentIsInSyncWithoutRulesAndNeverInSyncWithRules() {
        ConfigReconciler reconciler = reconciler(hideChrome());
        assertNotEquals(revisionSentTo(reconciler, OLD_AGENT), reconciler.currentRevision(device(), OLD_AGENT));
        assertEquals(revisionSentTo(reconciler, ACCESS_ONLY), reconciler.currentRevision(device(), ACCESS_ONLY));
        assertEquals(revisionSentTo(reconciler, NEW_AGENT), reconciler.currentRevision(device(), NEW_AGENT));

        ConfigReconciler none = reconciler(Collections.<ManagedAppAccess>emptyList());
        assertEquals(revisionSentTo(none, OLD_AGENT), none.currentRevision(device(), OLD_AGENT));
    }

    @Test
    public void appAccessUnsupportedIsTrueOnlyOnTheRevisionTheAgentCanReach() {
        ConfigReconciler probe = reconciler(hideChrome());
        String applied = revisionSentTo(probe, OLD_AGENT);
        DesiredConfig full = probe.statusDocument(device());
        assertTrue(ConfigReconciler.appAccessUnsupported(full, OLD_AGENT, applied));
        assertTrue("an agent with permissions only still lacks access",
                ConfigReconciler.appAccessUnsupported(full, PERMISSIONS_ONLY, revisionSentTo(probe, PERMISSIONS_ONLY)));
        assertFalse("an agent that can apply it", ConfigReconciler.appAccessUnsupported(full, ACCESS_ONLY, applied));
        assertFalse("one on an older revision is out of sync for that",
                ConfigReconciler.appAccessUnsupported(full, OLD_AGENT, "older"));
        assertFalse("one that never reported", ConfigReconciler.appAccessUnsupported(full, OLD_AGENT, null));
        assertFalse("no document", ConfigReconciler.appAccessUnsupported(null, OLD_AGENT, applied));
        assertFalse("a configuration without a list", ConfigReconciler.appAccessUnsupported(
                reconciler(null).statusDocument(device()), OLD_AGENT, applied));
        assertEquals("the document is left as it was", 1, full.getAppAccess().size());
        assertEquals(full.getRevision(), DesiredConfigBuilder.revision(full));
    }

    @Test
    public void retryNowTellsAnOlderAgentThatAppliedAllButTheListSo() {
        ConfigReconciler probe = reconciler(hideChrome());
        String applied = revisionSentTo(probe, OLD_AGENT);
        ConfigReconciler reconciler = reconciler(hideChrome(), Collections.<ManagedAppPermission>emptyList(),
                deviceThatApplied("{\"device\":[\"configApply\"]}", applied));
        assertEquals(ConfigReconciler.Retry.APP_ACCESS_UNSUPPORTED, reconciler.retryNow(device(), 1000L));
    }

    @Test
    public void anAgentWithPermissionsButNotAccessStillGetsItsPermissionRules() {
        ConfigReconciler reconciler = reconciler(hideChrome(), Collections.singletonList(denyCamera()), null);
        DesiredConfig doc = reconciler.currentDocument(device(), PERMISSIONS_ONLY);
        assertEquals(1, doc.getAppPermissions().size());
        assertNull(doc.getAppAccess());
        assertNotEquals("its own revision, apart from the one with both sections", doc.getRevision(),
                revisionSentTo(reconciler, NEW_AGENT));
        assertNotEquals(doc.getRevision(), reconciler.currentRevision(device(), PERMISSIONS_ONLY));

        DesiredConfig full = reconciler.statusDocument(device());
        assertTrue(ConfigReconciler.appAccessUnsupported(full, PERMISSIONS_ONLY, doc.getRevision()));
        assertFalse(ConfigReconciler.appPermissionsUnsupported(full, PERMISSIONS_ONLY, doc.getRevision()));
    }

    @Test
    public void anAgentWithAccessButNotPermissionsStillGetsItsList() {
        ConfigReconciler reconciler = reconciler(hideChrome(), Collections.singletonList(denyCamera()), null);
        DesiredConfig doc = reconciler.currentDocument(device(), ACCESS_ONLY);
        assertNull(doc.getAppPermissions());
        assertEquals(1, doc.getAppAccess().size());
        DesiredConfig full = reconciler.statusDocument(device());
        assertTrue(ConfigReconciler.appPermissionsUnsupported(full, ACCESS_ONLY, doc.getRevision()));
        assertFalse(ConfigReconciler.appAccessUnsupported(full, ACCESS_ONLY, doc.getRevision()));
    }

    /** Both sections unsupported at once: one document, one revision, and the newer agent is what it needs. */
    @Test
    public void withBothSectionsUnsupportedAccessIsReportedFirst() {
        List<ManagedAppPermission> permissions = Collections.singletonList(denyCamera());
        ConfigReconciler probe = reconciler(hideChrome(), permissions, null);
        DesiredConfig old = probe.currentDocument(device(), OLD_AGENT);
        assertNull(old.getAppPermissions());
        assertNull(old.getAppAccess());
        DesiredConfig full = probe.statusDocument(device());
        assertTrue(ConfigReconciler.appAccessUnsupported(full, OLD_AGENT, old.getRevision()));
        assertTrue(ConfigReconciler.appPermissionsUnsupported(full, OLD_AGENT, old.getRevision()));
        assertEquals(1, full.getAppPermissions().size());
        assertEquals(1, full.getAppAccess().size());
        assertNotEquals(old.getRevision(), probe.currentRevision(device(), OLD_AGENT));

        ConfigReconciler reconciler = reconciler(hideChrome(), permissions,
                deviceThatApplied("{\"device\":[\"configApply\"]}", old.getRevision()));
        assertEquals(ConfigReconciler.Retry.APP_ACCESS_UNSUPPORTED, reconciler.retryNow(device(), 1000L));
    }

    @Test
    public void aNewAgentIsInSyncWithTheWholeDocument() {
        ConfigReconciler reconciler = reconciler(Arrays.asList(access("com.android.chrome", "hidden"),
                access("com.google.android.youtube", "suspended")), Collections.singletonList(denyCamera()), null);
        DesiredConfig doc = reconciler.currentDocument(device(), NEW_AGENT);
        assertEquals(2, doc.getAppAccess().size());
        assertEquals(1, doc.getAppPermissions().size());
        assertEquals(doc.getRevision(), reconciler.currentRevision(device(), NEW_AGENT));
        assertFalse(ConfigReconciler.appAccessUnsupported(reconciler.statusDocument(device()), NEW_AGENT,
                doc.getRevision()));
    }
}
