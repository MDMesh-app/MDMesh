package com.hmdm.rest.resource;

import com.hmdm.persistence.domain.Configuration;
import com.hmdm.persistence.domain.ManagedAppAccess;
import com.hmdm.security.SecurityContext;
import com.hmdm.testsupport.Fakes;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * PUT /configurations: managedAppAccess is checked before anything is saved. A list left out (null) is not checked: an
 * older console or API client that doesn't know it must not erase it (ConfigurationUpdateKeepsListsTest).
 */
public class ConfigurationResourceAppAccessTest {

    @Before
    public void setUp() {
        SecurityContext.init(Fakes.user(5, 1, "configurations"));
    }

    @After
    public void tearDown() {
        SecurityContext.release();
    }

    private static ManagedAppAccess rule(String pkg, String state) {
        ManagedAppAccess r = new ManagedAppAccess();
        r.setPackageName(pkg);
        r.setState(state);
        return r;
    }

    private static Configuration withRules(ManagedAppAccess... rules) {
        Configuration c = new Configuration();
        c.setId(3);
        c.setName("warehouse");
        c.setManagedAppAccess(rules == null ? null : new ArrayList<>(Arrays.asList(rules)));
        return c;
    }

    /** Refused, with the reason, before any DAO is touched (none is wired). */
    private static void refused(ManagedAppAccess... rules) {
        Configuration c = withRules(rules);
        assertTrue(Fakes.badRequestMessage(() -> new ConfigurationResource().updateConfiguration(c))
                .startsWith("managedAppAccess must be unique package names"));
    }

    private static String name(int length) {
        StringBuilder name = new StringBuilder("a.");
        while (name.length() < length) name.append('b');
        return name.toString();
    }

    @Test
    public void aSaveWithoutTheListIsNotCheckedAndKeepsWhatIsStored() {
        Configuration c = withRules((ManagedAppAccess[]) null);
        ConfigurationResource.validateManagedAppAccess(c);
        assertNull(c.getManagedAppAccess());
    }

    @Test
    public void anEmptyListClearsAndIsValid() {
        ConfigurationResource.validateManagedAppAccess(withRules());
    }

    @Test
    public void aSystemAppNotInTheLibraryAndAnyOfTheThreeStatesAreValid() {
        Configuration c = withRules(rule("com.android.chrome", "hidden"), rule("com.google.android.youtube", "suspended"),
                rule("com.example.My_App2", "allowed"), rule("com.android.vending", "hidden"));
        ConfigurationResource.validateManagedAppAccess(c);
        assertEquals(4, c.getManagedAppAccess().size());
    }

    @Test
    public void aBadStateIsABadRequest() {
        refused(rule("com.android.chrome", "ask"));
        refused(rule("com.android.chrome", "required"));
        refused(rule("com.android.chrome", "Hidden"));
        refused(rule("com.android.chrome", ""));
        refused(rule("com.android.chrome", null));
    }

    @Test
    public void aBadPackageNameIsABadRequest() {
        refused(rule("chrome", "hidden"));                       // no dot
        refused(rule("com.android chrome", "hidden"));           // a space
        refused(rule(" com.android.chrome", "hidden"));
        refused(rule("com.android.chrome ", "hidden"));
        refused(rule("1com.android.chrome", "hidden"));          // a digit first
        refused(rule("com.1android.chrome", "hidden"));          // a digit first in a part
        refused(rule("com..chrome", "hidden"));
        refused(rule(".com.chrome", "hidden"));
        refused(rule("com.chrome.", "hidden"));
        refused(rule("com.android-chrome.app", "hidden"));
        refused(rule("com.android.chrome'); DROP TABLE x;--", "hidden"));
        refused(rule("", "hidden"));
        refused(rule(null, "hidden"));
        refused((ManagedAppAccess) null);
    }

    @Test
    public void aPackageNameOver255CharactersIsABadRequest() {
        refused(rule(name(256), "hidden"));
        ConfigurationResource.validateManagedAppAccess(withRules(rule(name(255), "hidden")));
    }

    @Test
    public void aDuplicatePackageIsABadRequestWhateverItsState() {
        refused(rule("com.android.chrome", "hidden"), rule("com.android.chrome", "hidden"));
        refused(rule("com.android.chrome", "hidden"), rule("com.android.chrome", "allowed"));
        refused(rule("com.android.chrome", "hidden"), rule("com.example.ok", "hidden"),
                rule("com.android.chrome", "suspended"));
    }

    @Test
    public void moreThan500AppsIsABadRequest() {
        List<ManagedAppAccess> rules = new ArrayList<>();
        for (int i = 0; i <= ConfigurationResource.MAX_APP_ACCESS_RULES; i++) rules.add(rule("com.example.a" + i, "hidden"));
        assertEquals(501, rules.size());
        refused(rules.toArray(new ManagedAppAccess[0]));
        rules.remove(0);
        Configuration atTheLimit = withRules(rules.toArray(new ManagedAppAccess[0]));
        ConfigurationResource.validateManagedAppAccess(atTheLimit);
        assertEquals(ConfigurationResource.MAX_APP_ACCESS_RULES, atTheLimit.getManagedAppAccess().size());
    }

    @Test
    public void aBadListIsRefusedWithoutAnythingElseInTheSave() {
        refused(rule("com.android.chrome", "hidden"), rule("bad", "hidden"));
    }
}
