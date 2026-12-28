package com.hmdm.util;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.hmdm.extension.DesiredConfigContributor;
import com.hmdm.persistence.domain.Application;
import com.hmdm.persistence.domain.Configuration;
import com.hmdm.persistence.domain.IconSize;
import com.hmdm.persistence.domain.RequestUpdatesType;
import com.hmdm.rest.json.agent.DesiredConfig;
import org.junit.Test;
import java.io.InputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.AbstractMap;
import java.util.AbstractSet;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Scanner;
import java.util.Set;
import static org.junit.Assert.*;

public class DesiredConfigBuilderTest {

    /** Application ids and version ids are deliberately distinct: mainAppId is an applicationVersions.id. */
    private static Application app(int id, int versionId, String pkg, int action) {
        Application a = new Application(); a.setId(id); a.setUsedVersionId(versionId); a.setPkg(pkg); a.setAction(action); a.setShowIcon(true); return a;
    }

    private static Configuration kioskConfig() {
        Configuration c = new Configuration();
        c.setId(12); c.setWifi(true); c.setBluetooth(false); c.setUsbStorage(null); c.setDisableScreenshots(true);
        c.setKioskMode(true); c.setMainAppId(505); c.setKioskExit(true); c.setKioskHome(true); c.setKioskRecents(false);
        c.setPassword("s3cret"); c.setBackgroundColor("#000000"); c.setTextColor("#ffffff"); c.setIconSize(IconSize.LARGE);
        c.setRequestUpdates(RequestUpdatesType.GPS);
        return c;
    }

    /**
     * Every policy key managed: the kiosk counterpart of {@link #kioskConfig()} for the flat policy block.
     * disableFactoryReset is a "block the wipe" flag, so the wire key factoryReset is its INVERSE;
     * disableSafeBoot likewise inverts into safeBoot.
     */
    private static Configuration policiesConfig() {
        Configuration c = new Configuration();
        c.setId(7);
        c.setWifi(false); c.setBluetooth(true); c.setUsbStorage(true);
        c.setDisableScreenshots(false); c.setDisableFactoryReset(true); c.setDisableSafeBoot(true);
        c.setRequestUpdates(RequestUpdatesType.DONOTTRACK);
        return c;
    }

    /** The document core alone gives: no server plugin's contributor. */
    private static DesiredConfig build(Configuration c, List<Application> apps) {
        return DesiredConfigBuilder.build(c, apps, Collections.<DesiredConfigContributor>emptyList());
    }

    private static String resource(String name) {
        InputStream in = DesiredConfigBuilderTest.class.getResourceAsStream("/contract/v1/" + name);
        return new Scanner(in, StandardCharsets.UTF_8.name()).useDelimiter("\\A").next().trim();
    }

    @Test
    public void tri_state_policies_only_include_managed_keys_and_screenshots_is_inverted() {
        DesiredConfig d = build(kioskConfig(), Collections.emptyList());
        assertEquals(Boolean.TRUE, d.getPolicies().get("wifi"));
        assertEquals(Boolean.FALSE, d.getPolicies().get("bluetooth"));
        assertFalse("null usbStorage = not managed", d.getPolicies().containsKey("usbStorage"));
        assertEquals("disableScreenshots=true -> screenshots=false", Boolean.FALSE, d.getPolicies().get("screenshots"));
    }

    @Test
    public void kiosk_blocks_safe_mode_unless_the_configuration_says_otherwise() {
        // Safe Mode starts the phone's own launcher and gets around kiosk, so a kiosk that leaves it unmanaged blocks it.
        Configuration c = kioskConfig(); c.setDisableSafeBoot(null);
        assertEquals(Boolean.FALSE, build(c, Collections.emptyList()).getPolicies().get("safeBoot"));

        c.setDisableSafeBoot(false);
        assertEquals("an explicit Allow is kept", Boolean.TRUE,
                build(c, Collections.emptyList()).getPolicies().get("safeBoot"));

        c.setDisableSafeBoot(null); c.setKioskMode(false);
        assertFalse("without kiosk, unmanaged stays unmanaged",
                build(c, Collections.emptyList()).getPolicies().containsKey("safeBoot"));
    }

    @Test
    public void kiosk_recents_and_notifications_need_home() {
        // Android refuses them without Home and the whole kiosk entry fails: dropped, Home never turned on.
        Configuration c = kioskConfig(); c.setKioskHome(null); c.setKioskRecents(true); c.setKioskNotifications(true);
        DesiredConfig d = build(c, Collections.emptyList());
        assertNull(d.getKiosk().getFeatures().getHome());
        assertNull(d.getKiosk().getFeatures().getRecents());
        assertNull(d.getKiosk().getFeatures().getNotifications());

        c.setKioskHome(false); c.setKioskRecents(false);
        d = build(c, Collections.emptyList());
        assertEquals("a false is kept (unchanged revision)", Boolean.FALSE, d.getKiosk().getFeatures().getRecents());
        assertNull(d.getKiosk().getFeatures().getNotifications());

        c.setKioskHome(true); c.setKioskRecents(true); c.setKioskNotifications(true);
        d = build(c, Collections.emptyList());
        assertEquals(Boolean.TRUE, d.getKiosk().getFeatures().getRecents());
        assertEquals(Boolean.TRUE, d.getKiosk().getFeatures().getNotifications());
    }

    @Test
    public void kiosk_single_when_main_app_is_the_only_install_app() {
        DesiredConfig d = build(kioskConfig(), Arrays.asList(app(5, 505, "com.acme.pos", 1), app(9, 909, "com.acme.old", 2)));
        assertEquals("single", d.getKiosk().getMode());
        assertEquals("com.acme.pos", d.getKiosk().getPinPackage());
        assertEquals(Collections.singletonList("com.acme.pos"), d.getKiosk().getAllowedPackages());
        assertEquals("visible", d.getKiosk().getExitMode());
        assertEquals("LARGE", d.getKiosk().getTheme().getIconSize());
        assertEquals("active", d.getLocation().getMode());
    }

    @Test
    public void kiosk_launcher_when_several_apps_and_main_app_first() {
        DesiredConfig d = build(kioskConfig(), Arrays.asList(app(1, 101, "com.b", 1), app(5, 505, "com.acme.pos", 1)));
        assertEquals("launcher", d.getKiosk().getMode());
        assertEquals(Arrays.asList("com.acme.pos", "com.b"), d.getKiosk().getAllowedPackages());
    }

    @Test
    public void duplicate_package_rows_for_the_main_app_are_deduplicated() {
        DesiredConfig d = build(kioskConfig(), Arrays.asList(app(5, 505, "com.acme.pos", 1), app(6, 606, "com.acme.pos", 1)));
        assertEquals(Collections.singletonList("com.acme.pos"), d.getKiosk().getAllowedPackages());
        assertEquals("single", d.getKiosk().getMode());
    }

    @Test
    public void application_id_equal_to_mainAppId_is_not_the_main_app() {
        // App 505 (id) has version 777; the main app is the row whose usedVersionId is 505.
        DesiredConfig d = build(kioskConfig(),
                Arrays.asList(app(505, 777, "com.decoy", 1), app(5, 505, "com.acme.pos", 1)));
        assertEquals("com.acme.pos", d.getKiosk().getPinPackage());
        assertEquals(Arrays.asList("com.acme.pos", "com.decoy"), d.getKiosk().getAllowedPackages());

        DesiredConfig onlyDecoy = build(kioskConfig(), Arrays.asList(app(505, 777, "com.decoy", 1)));
        assertNull("id match without version match must not pin", onlyDecoy.getKiosk().getPinPackage());
        assertEquals("launcher", onlyDecoy.getKiosk().getMode());
    }

    @Test
    public void kiosk_absent_when_kioskMode_off() {
        Configuration c = kioskConfig(); c.setKioskMode(false);
        DesiredConfig d = build(c, Collections.emptyList());
        assertNull(d.getKiosk());
        assertFalse(DesiredConfigBuilder.canonicalJson(d).contains("kiosk"));
    }

    @Test
    public void installedAppHiddenFromKioskIsNotAllowedOrPinned() {
        Application hidden = app(5, 505, "com.acme.hidden", 1);
        hidden.setShowIcon(false);
        DesiredConfig d = build(kioskConfig(), Arrays.asList(
                hidden, app(6, 606, "com.acme.visible", 1)));
        assertNull(d.getKiosk().getPinPackage());
        assertEquals(Collections.singletonList("com.acme.visible"), d.getKiosk().getAllowedPackages());
        assertEquals("launcher", d.getKiosk().getMode());
    }

    @Test
    public void revision_is_stable_and_independent_of_field_order_and_revision_field() {
        DesiredConfig a = build(kioskConfig(), Arrays.asList(app(5, 505, "com.acme.pos", 1)));
        DesiredConfig b = build(kioskConfig(), Arrays.asList(app(5, 505, "com.acme.pos", 1)));
        assertEquals(a.getRevision(), b.getRevision());
        assertEquals(64, a.getRevision().length());
        a.setRevision("tampered");
        assertEquals(b.getRevision(), DesiredConfigBuilder.revision(a));
    }

    /** GOLDEN: any change to canonicalisation changes every device's revision fleet-wide. Update deliberately. */
    @Test
    public void golden_canonical_json_and_revision() {
        DesiredConfig d = build(kioskConfig(), Arrays.asList(app(5, 505, "com.acme.pos", 1)));
        assertEquals(resource("desired-config-kiosk.json"), DesiredConfigBuilder.canonicalJson(d));
        assertEquals(resource("desired-config-kiosk.sha256"), d.getRevision());
    }

    @Test
    public void kiosk_background_image_requires_a_server_managed_file_and_hash() {
        Configuration c = kioskConfig();
        c.setBackgroundImageUrl("https://mdm.example/files/kiosk-background.jpg");
        c.setBackgroundImageFileId(42);
        c.setBackgroundImageSha256("0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef");

        assertEquals("https://mdm.example/files/kiosk-background.jpg", build(c, Collections.emptyList())
                .getKiosk().getTheme().getBackgroundImage().getUrl());
        assertEquals("0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef", build(c, Collections.emptyList())
                .getKiosk().getTheme().getBackgroundImage().getSha256());

        c.setBackgroundImageSha256(null);
        assertNull("a URL alone is a legacy value, not a managed image", build(c, Collections.emptyList())
                .getKiosk().getTheme().getBackgroundImage());
    }

    private static Configuration managedImage() {
        Configuration c = kioskConfig();
        c.setBackgroundImageUrl("https://mdm.example/files/kiosk-background.jpg");
        c.setBackgroundImageFileId(42);
        c.setBackgroundImageSha256("0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef");
        return c;
    }

    /** Protocol 1.10: fit and focal point are sent only when they aren't the defaults, so revisions don't move. */
    @Test
    public void kiosk_background_fit_and_focal_are_sent_only_when_not_the_default() {
        String plain = build(managedImage(), Collections.emptyList()).getRevision();
        Configuration defaults = managedImage();
        defaults.setBackgroundImageFit("fill");
        defaults.setBackgroundImageFocalX(0.5);
        defaults.setBackgroundImageFocalY(0.5);
        DesiredConfig d = build(defaults, Collections.emptyList());
        assertEquals("defaults leave the document as it was", plain, d.getRevision());
        assertNull(d.getKiosk().getTheme().getBackgroundImage().getFit());
        assertNull(d.getKiosk().getTheme().getBackgroundImage().getFocalX());

        Configuration focal = managedImage();
        focal.setBackgroundImageFocalX(0.2);
        focal.setBackgroundImageFocalY(0.9);
        DesiredConfig f = build(focal, Collections.emptyList());
        assertEquals(Double.valueOf(0.2), f.getKiosk().getTheme().getBackgroundImage().getFocalX());
        assertEquals(Double.valueOf(0.9), f.getKiosk().getTheme().getBackgroundImage().getFocalY());
        assertNull(f.getKiosk().getTheme().getBackgroundImage().getFit());

        Configuration fit = managedImage();
        fit.setBackgroundImageFit("fit");
        fit.setBackgroundImageFocalX(0.2);
        fit.setBackgroundImageFocalY(0.9);
        DesiredConfig ft = build(fit, Collections.emptyList());
        assertEquals("fit", ft.getKiosk().getTheme().getBackgroundImage().getFit());
        assertNull("fit ignores the focal point", ft.getKiosk().getTheme().getBackgroundImage().getFocalX());
    }

    @Test
    public void factory_reset_is_inverted_into_the_blocking_policy() {
        // disableFactoryReset=true means "block the wipe", so the agent receives factoryReset=false.
        DesiredConfig blocked = build(policiesConfig(), Collections.emptyList());
        assertEquals("disableFactoryReset=true -> policies.factoryReset=false", Boolean.FALSE,
                blocked.getPolicies().get("factoryReset"));

        Configuration allowed = policiesConfig(); allowed.setDisableFactoryReset(false);
        assertEquals("disableFactoryReset=false -> policies.factoryReset=true", Boolean.TRUE,
                build(allowed, Collections.emptyList()).getPolicies().get("factoryReset"));
    }

    @Test
    public void null_factory_reset_is_unmanaged_and_the_key_is_omitted() {
        Configuration unmanaged = policiesConfig(); unmanaged.setDisableFactoryReset(null);
        DesiredConfig d = build(unmanaged, Collections.emptyList());
        assertFalse("null disableFactoryReset = not managed", d.getPolicies().containsKey("factoryReset"));
    }

    @Test
    public void camera_is_a_direct_allow_block_policy_and_null_is_unmanaged() {
        Configuration c = policiesConfig();
        c.setCamera(false);
        assertEquals(Boolean.FALSE, build(c, Collections.emptyList()).getPolicies().get("camera"));
        c.setCamera(true);
        assertEquals(Boolean.TRUE, build(c, Collections.emptyList()).getPolicies().get("camera"));
        c.setCamera(null);
        assertFalse(build(c, Collections.emptyList()).getPolicies().containsKey("camera"));
    }

    @Test
    public void modify_accounts_is_a_direct_allow_block_policy_and_null_is_unmanaged() {
        Configuration c = policiesConfig();
        c.setModifyAccounts(false);
        assertEquals(Boolean.FALSE, build(c, Collections.emptyList()).getPolicies().get("modifyAccounts"));
        c.setModifyAccounts(true);
        assertEquals(Boolean.TRUE, build(c, Collections.emptyList()).getPolicies().get("modifyAccounts"));
        c.setModifyAccounts(null);
        assertFalse(build(c, Collections.emptyList()).getPolicies().containsKey("modifyAccounts"));
    }

    @Test
    public void factory_reset_alone_changes_the_revision() {
        // The whole point of the persisted column: toggling it must re-apply, so it must move the revision.
        DesiredConfig blocked = build(policiesConfig(), Collections.emptyList());
        Configuration allowed = policiesConfig(); allowed.setDisableFactoryReset(false);
        assertNotEquals(blocked.getRevision(), build(allowed, Collections.emptyList()).getRevision());

        Configuration unmanaged = policiesConfig(); unmanaged.setDisableFactoryReset(null);
        assertNotEquals(blocked.getRevision(), build(unmanaged, Collections.emptyList()).getRevision());
    }

    @Test
    public void safe_boot_is_inverted_into_the_blocking_policy() {
        // disableSafeBoot=true means "block Safe Mode", so the agent receives safeBoot=false.
        DesiredConfig blocked = build(policiesConfig(), Collections.emptyList());
        assertEquals("disableSafeBoot=true -> policies.safeBoot=false", Boolean.FALSE,
                blocked.getPolicies().get("safeBoot"));

        Configuration allowed = policiesConfig(); allowed.setDisableSafeBoot(false);
        assertEquals("disableSafeBoot=false -> policies.safeBoot=true", Boolean.TRUE,
                build(allowed, Collections.emptyList()).getPolicies().get("safeBoot"));
    }

    @Test
    public void null_safe_boot_is_unmanaged_and_the_key_is_omitted() {
        Configuration unmanaged = policiesConfig(); unmanaged.setDisableSafeBoot(null);
        DesiredConfig d = build(unmanaged, Collections.emptyList());
        // Configurations without kiosk upgrade with a NULL column and keep their revision: the key stays omitted.
        // Kiosk ones block Safe Mode instead (kiosk_blocks_safe_mode_unless_the_configuration_says_otherwise).
        assertFalse("null disableSafeBoot = not managed", d.getPolicies().containsKey("safeBoot"));
    }

    @Test
    public void safe_boot_alone_changes_the_revision() {
        DesiredConfig blocked = build(policiesConfig(), Collections.emptyList());
        Configuration allowed = policiesConfig(); allowed.setDisableSafeBoot(false);
        assertNotEquals(blocked.getRevision(), build(allowed, Collections.emptyList()).getRevision());

        Configuration unmanaged = policiesConfig(); unmanaged.setDisableSafeBoot(null);
        assertNotEquals(blocked.getRevision(), build(unmanaged, Collections.emptyList()).getRevision());
    }

    @Test
    public void location_do_not_track_is_off_network_is_passive_gps_is_active() {
        Configuration c = policiesConfig();
        c.setRequestUpdates(RequestUpdatesType.DONOTTRACK);
        assertEquals("Do not track must read no location at all", "off",
                build(c, Collections.emptyList()).getLocation().getMode());
        c.setRequestUpdates(RequestUpdatesType.WIFI);
        assertEquals("passive", build(c, Collections.emptyList()).getLocation().getMode());
        c.setRequestUpdates(RequestUpdatesType.GPS);
        assertEquals("active", build(c, Collections.emptyList()).getLocation().getMode());
        c.setRequestUpdates(null);
        assertEquals("the column's own default is DONOTTRACK", "off",
                build(c, Collections.emptyList()).getLocation().getMode());
    }

    @Test
    public void wifi_radio_is_its_own_key_and_wifi_false_still_only_locks_settings() {
        // Stored wifi=false has always meant "lock Wi-Fi settings": it must not start switching the radio off.
        DesiredConfig legacy = build(policiesConfig(), Collections.emptyList());
        assertEquals(Boolean.FALSE, legacy.getPolicies().get("wifi"));
        assertFalse("null wifiRadio = radio not managed", legacy.getPolicies().containsKey("wifiRadio"));

        Configuration off = policiesConfig(); off.setWifiRadio(false);
        DesiredConfig d = build(off, Collections.emptyList());
        assertEquals(Boolean.FALSE, d.getPolicies().get("wifiRadio"));
        assertNotEquals(legacy.getRevision(), d.getRevision());

        Configuration on = policiesConfig(); on.setWifiRadio(true);
        assertEquals(Boolean.TRUE, build(on, Collections.emptyList()).getPolicies().get("wifiRadio"));
        // Existing configurations upgrade with a NULL column: the kiosk golden revision must not move.
        assertEquals(resource("desired-config-kiosk.sha256"),
                build(kioskConfig(), Arrays.asList(app(5, 505, "com.acme.pos", 1))).getRevision());
    }

    @Test
    public void location_services_is_its_own_tri_state_policy_not_location_reporting() {
        Configuration legacy = policiesConfig();
        legacy.setRequestUpdates(RequestUpdatesType.GPS);
        assertFalse("null locationServices = services not managed", build(legacy, Collections.emptyList())
                .getPolicies().containsKey("locationServices"));
        assertEquals("GPS reporting stays active", "active", build(legacy, Collections.emptyList()).getLocation().getMode());

        Configuration off = policiesConfig(); off.setLocationServices(false);
        assertEquals(Boolean.FALSE, build(off, Collections.emptyList()).getPolicies().get("locationServices"));
        assertEquals("telemetry mode is independent", "off", build(off, Collections.emptyList()).getLocation().getMode());

        Configuration on = policiesConfig(); on.setLocationServices(true);
        assertEquals(Boolean.TRUE, build(on, Collections.emptyList()).getPolicies().get("locationServices"));
    }

    @Test
    public void connectivity_is_sent_only_when_managed_and_null_keeps_the_revision() {
        // Existing configurations upgrade with a NULL column (protocol 1.5): no section, and no revision moves.
        DesiredConfig unmanaged = build(policiesConfig(), Collections.emptyList());
        assertNull("null connectivityMode = not managed", unmanaged.getConnectivity());
        assertFalse(DesiredConfigBuilder.canonicalJson(unmanaged).contains("connectivity"));
        assertEquals(resource("desired-config-kiosk.sha256"),
                build(kioskConfig(), Arrays.asList(app(5, 505, "com.acme.pos", 1))).getRevision());

        Configuration always = policiesConfig(); always.setConnectivityMode("alwaysOn");
        DesiredConfig d = build(always, Collections.emptyList());
        assertEquals("alwaysOn", d.getConnectivity().getMode());
        assertTrue(DesiredConfigBuilder.canonicalJson(d).contains("\"connectivity\":{\"mode\":\"alwaysOn\"}"));
        assertNotEquals(unmanaged.getRevision(), d.getRevision());

        Configuration adaptive = policiesConfig(); adaptive.setConnectivityMode("adaptive");
        assertEquals("adaptive", build(adaptive, Collections.emptyList()).getConnectivity().getMode());

        Configuration unknown = policiesConfig(); unknown.setConnectivityMode("turbo");
        DesiredConfig u = build(unknown, Collections.emptyList());
        assertNull("a mode this server doesn't know is not managed", u.getConnectivity());
        assertEquals(unmanaged.getRevision(), u.getRevision());
    }

    @Test
    public void kiosk_volume_lock_is_its_own_opt_in_not_part_of_lock_buttons() {
        // Android mutes the device while volume is locked: lockButtons=true configurations must not start muting.
        Configuration buttons = kioskConfig(); buttons.setKioskLockButtons(true);
        DesiredConfig d = build(buttons, Collections.emptyList());
        assertEquals(Boolean.TRUE, d.getKiosk().getFeatures().getLockButtons());
        assertNull(d.getKiosk().getFeatures().getLockVolume());

        Configuration volume = kioskConfig(); volume.setKioskLockVolume(true);
        assertEquals(Boolean.TRUE,
                build(volume, Collections.emptyList()).getKiosk().getFeatures().getLockVolume());
        // A NULL column (every existing configuration) keeps the golden revision.
        assertEquals(resource("desired-config-kiosk.sha256"),
                build(kioskConfig(), Arrays.asList(app(5, 505, "com.acme.pos", 1))).getRevision());
    }

    /** GOLDEN for the flat policy block. Kept separate from the kiosk fixture so an unmanaged
     *  disableFactoryReset there still proves the key is omitted. Update deliberately. */
    @Test
    public void golden_canonical_json_and_revision_policies() {
        DesiredConfig d = build(policiesConfig(), Collections.emptyList());
        assertEquals(resource("desired-config-policies.json"), DesiredConfigBuilder.canonicalJson(d));
        assertEquals(resource("desired-config-policies.sha256"), d.getRevision());
    }

    // ---- Server plugins' policy keys (DesiredConfigContributor) -------------------------------------------------------

    /** A plugin that answers `keys`, whatever the configuration. */
    private static DesiredConfigContributor contributor(String pluginId, Map<String, Boolean> keys) {
        return new DesiredConfigContributor() {
            @Override public String pluginId() { return pluginId; }
            @Override public Map<String, Boolean> policies(Configuration c, List<Application> apps) { return keys; }
        };
    }

    private static Map<String, Boolean> map(String key, Boolean value) {
        Map<String, Boolean> m = new HashMap<String, Boolean>();
        m.put(key, value);
        return m;
    }

    /** The netaccess plugin of the design: sends x.netaccess.vpn when its namespace says so. */
    private static final DesiredConfigContributor NETACCESS = new DesiredConfigContributor() {
        @Override public String pluginId() { return "netaccess"; }
        @Override public Map<String, Boolean> policies(Configuration c, List<Application> apps) {
            if (c.getExtensions() == null || !c.getExtensions().path("netaccess").has("vpn")) return null;
            return map("vpn", c.getExtensions().path("netaccess").path("vpn").asBoolean());
        }
    };

    /**
     * GOLDEN: no contributor, or only ones that add nothing, gives every configuration the document and revision it had
     * before contributors existed, byte for byte, its extensions data included. So a server upgrade, or installing a
     * plugin, re-applies nothing by itself.
     */
    @Test
    public void golden_revisions_are_unchanged_without_contributed_keys() throws Exception {
        Configuration kiosk = kioskConfig();
        kiosk.setExtensions((ObjectNode) new ObjectMapper().readTree("{\"netaccess\":{\"note\":\"no vpn key\"}}"));
        List<List<DesiredConfigContributor>> silent = Arrays.asList(
                Collections.<DesiredConfigContributor>emptyList(),
                Collections.singletonList(contributor("quiet", null)),
                Collections.singletonList(contributor("quiet", new HashMap<String, Boolean>())),
                Collections.singletonList(contributor("quiet", map("vpn", null))),
                Collections.singletonList(NETACCESS));
        for (List<DesiredConfigContributor> contributors : silent) {
            DesiredConfig k = DesiredConfigBuilder.build(kiosk, Arrays.asList(app(5, 505, "com.acme.pos", 1)), contributors);
            assertEquals(resource("desired-config-kiosk.json"), DesiredConfigBuilder.canonicalJson(k));
            assertEquals(resource("desired-config-kiosk.sha256"), k.getRevision());
            DesiredConfig p = DesiredConfigBuilder.build(policiesConfig(), Collections.<Application>emptyList(), contributors);
            assertEquals(resource("desired-config-policies.json"), DesiredConfigBuilder.canonicalJson(p));
            assertEquals(resource("desired-config-policies.sha256"), p.getRevision());
        }
    }

    @Test
    public void a_contributed_key_goes_under_the_plugins_own_prefix_and_moves_the_revision() throws Exception {
        Configuration c = policiesConfig();
        c.setExtensions((ObjectNode) new ObjectMapper().readTree("{\"netaccess\":{\"vpn\":false}}"));
        DesiredConfig d = DesiredConfigBuilder.build(c, Collections.<Application>emptyList(), Collections.singletonList(NETACCESS));
        assertEquals(Boolean.FALSE, d.getPolicies().get("x.netaccess.vpn"));
        assertTrue(DesiredConfigBuilder.canonicalJson(d).contains("\"x.netaccess.vpn\":false"));
        assertNotEquals(resource("desired-config-policies.sha256"), d.getRevision());
        // Core's keys are as before.
        DesiredConfig plain = build(policiesConfig(), Collections.<Application>emptyList());
        Map<String, Boolean> rest = new HashMap<String, Boolean>(d.getPolicies());
        rest.remove("x.netaccess.vpn");
        assertEquals(plain.getPolicies(), rest);
    }

    @Test
    public void a_plugin_cannot_set_a_core_key_or_another_plugins() {
        // "wifi" from plugin "x" is x.x.wifi; a dotted key that would reach another plugin's prefix is refused.
        DesiredConfig d = DesiredConfigBuilder.build(policiesConfig(), Collections.<Application>emptyList(),
                Collections.singletonList(contributor("x", map("wifi", true))));
        assertEquals(Boolean.FALSE, d.getPolicies().get("wifi"));
        assertEquals(Boolean.TRUE, d.getPolicies().get("x.x.wifi"));
        for (String bad : Arrays.asList("netaccess.vpn", "Vpn", "vpn-on", "", "v" + new String(new char[64]).replace('\0', 'x'))) {
            try {
                DesiredConfigBuilder.build(policiesConfig(), Collections.<Application>emptyList(),
                        Collections.singletonList(contributor("other", map(bad, true))));
                fail("key \"" + bad + "\" was accepted");
            } catch (IllegalStateException expected) {
                assertTrue(expected.getMessage(), expected.getMessage().contains("other"));
            }
        }
    }

    @Test
    public void a_plugin_id_must_be_kebab_case_and_a_key_contributed_once() {
        for (String bad : Arrays.asList(null, "", "Net", "net.access", "net_access")) {
            try {
                DesiredConfigBuilder.build(policiesConfig(), Collections.<Application>emptyList(),
                        Collections.singletonList(contributor(bad, map("vpn", true))));
                fail("pluginId \"" + bad + "\" was accepted");
            } catch (IllegalStateException expected) {
                // refused
            }
        }
        try {
            DesiredConfigBuilder.build(policiesConfig(), Collections.<Application>emptyList(),
                    Arrays.asList(contributor("net", map("vpn", true)), contributor("net", map("vpn", false))));
            fail("the same key from two contributors was accepted");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("x.net.vpn"));
        }
    }

    /**
     * Strict decoding on the agent fails the WHOLE document on one non-boolean in policies, so a raw-typed map that
     * slips a String (or a non-String key) past the compiler is the plugin's failure, never sent.
     */
    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    public void a_value_that_is_not_a_boolean_is_the_plugins_failure_and_never_sent() {
        Map notBoolean = new HashMap();
        notBoolean.put("vpn", "yes");
        Map notStringKey = new HashMap();
        notStringKey.put(7, true);
        for (Map raw : Arrays.asList(notBoolean, notStringKey)) {
            try {
                DesiredConfigBuilder.build(policiesConfig(), Collections.<Application>emptyList(),
                        Collections.singletonList(contributor("netaccess", (Map<String, Boolean>) raw)));
                fail(raw + " was sent");
            } catch (IllegalStateException expected) {
                assertTrue(expected.getMessage(), expected.getMessage().contains("netaccess"));
            }
        }
    }

    /** A plugin built against a missing class, or that recurses, fails like one that throws: named, never fatal. */
    @Test
    public void a_contributor_that_throws_an_error_is_named_like_one_that_throws_an_exception() {
        for (final Error error : Arrays.<Error>asList(new NoClassDefFoundError("org/example/Vpn"), new StackOverflowError())) {
            DesiredConfigContributor broken = new DesiredConfigContributor() {
                @Override public String pluginId() { return "broken"; }
                @Override public Map<String, Boolean> policies(Configuration c, List<Application> apps) { throw error; }
            };
            try {
                DesiredConfigBuilder.build(policiesConfig(), Collections.<Application>emptyList(), Collections.singletonList(broken));
                fail("the error was not wrapped");
            } catch (IllegalStateException expected) {
                assertTrue(expected.getMessage(), expected.getMessage().contains("broken"));
                assertSame(error, expected.getCause());
            }
        }
    }

    /** Kotlin's TODO() throws this: an Error that is neither a LinkageError nor a StackOverflowError. */
    private static final class NotImplementedError extends Error {
        NotImplementedError() { super("An operation is not implemented."); }
    }

    /** Throws a checked exception without declaring it, as Kotlin code or Lombok's @SneakyThrows can. */
    @SuppressWarnings("unchecked")
    private static <T extends Throwable> void sneakyThrow(Throwable t) throws T {
        throw (T) t;
    }

    private static DesiredConfigContributor throwing(String pluginId, Throwable failure) {
        return new DesiredConfigContributor() {
            @Override public String pluginId() { return pluginId; }
            @Override public Map<String, Boolean> policies(Configuration c, List<Application> apps) {
                DesiredConfigBuilderTest.<RuntimeException>sneakyThrow(failure);
                return null;
            }
        };
    }

    /**
     * Any failure of a contributor is that plugin's, named, whatever it throws: an Error such as Kotlin's
     * NotImplementedError or an AssertionError, or a checked exception thrown without being declared.
     */
    @Test
    public void a_contributor_that_throws_anything_is_named() {
        for (Throwable failure : Arrays.<Throwable>asList(new NotImplementedError(), new AssertionError("unreachable"),
                new IOException("sneaky"))) {
            try {
                DesiredConfigBuilder.build(policiesConfig(), Collections.<Application>emptyList(),
                        Collections.singletonList(throwing("broken", failure)));
                fail(failure + " was not wrapped");
            } catch (IllegalStateException expected) {
                assertTrue(expected.getMessage(), expected.getMessage().contains("broken"));
                assertSame(failure, expected.getCause());
            }
        }
    }

    /** The JVM's own failures (out of memory) are not a plugin's to answer for: they pass through as they are. */
    @Test
    public void a_virtual_machine_error_passes_through() {
        OutOfMemoryError oom = new OutOfMemoryError("test");
        try {
            DesiredConfigBuilder.build(policiesConfig(), Collections.<Application>emptyList(),
                    Collections.singletonList(throwing("broken", oom)));
            fail("the error was swallowed");
        } catch (OutOfMemoryError expected) {
            assertSame(oom, expected);
        }
    }

    /**
     * A lazy view (Guava's Maps.transformValues) computes its values while it is read, after policies() returned: a
     * failure there is the plugin's too.
     */
    @Test
    public void a_map_that_fails_while_it_is_read_is_the_plugins_failure() {
        final Map<String, Boolean> lazy = new AbstractMap<String, Boolean>() {
            @Override public Set<Entry<String, Boolean>> entrySet() {
                return new AbstractSet<Entry<String, Boolean>>() {
                    @Override public int size() { return 1; }
                    @Override public Iterator<Entry<String, Boolean>> iterator() {
                        return new Iterator<Entry<String, Boolean>>() {
                            @Override public boolean hasNext() { return true; }
                            @Override public Entry<String, Boolean> next() { throw new NullPointerException("lazy"); }
                        };
                    }
                };
            }
        };
        try {
            DesiredConfigBuilder.build(policiesConfig(), Collections.<Application>emptyList(),
                    Collections.singletonList(contributor("lazy", lazy)));
            fail("the failure was not wrapped");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("lazy"));
            assertTrue(expected.getCause() instanceof NullPointerException);
        }
    }

    /** Contributors run once core's sections are built, and get the apps read-only, so they can't change core's. */
    @Test
    public void a_contributor_cannot_change_cores_sections() {
        DesiredConfigContributor meddler = new DesiredConfigContributor() {
            @Override public String pluginId() { return "meddler"; }
            @Override public Map<String, Boolean> policies(Configuration c, List<Application> apps) {
                c.setKioskMode(false);
                c.setRequestUpdates(RequestUpdatesType.WIFI);
                return null;
            }
        };
        DesiredConfig d = DesiredConfigBuilder.build(kioskConfig(), Arrays.asList(app(5, 505, "com.acme.pos", 1)),
                Collections.singletonList(meddler));
        assertEquals(resource("desired-config-kiosk.json"), DesiredConfigBuilder.canonicalJson(d));

        List<Application> apps = new ArrayList<Application>(Arrays.asList(app(5, 505, "com.acme.pos", 1)));
        DesiredConfigContributor clearer = new DesiredConfigContributor() {
            @Override public String pluginId() { return "clearer"; }
            @Override public Map<String, Boolean> policies(Configuration c, List<Application> a) { a.clear(); return null; }
        };
        try {
            DesiredConfigBuilder.build(kioskConfig(), apps, Collections.singletonList(clearer));
            fail("the apps were writable");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("clearer"));
        }
        assertEquals(1, apps.size());
    }

    @Test
    public void a_contributor_that_throws_is_named() {
        DesiredConfigContributor broken = new DesiredConfigContributor() {
            @Override public String pluginId() { return "broken"; }
            @Override public Map<String, Boolean> policies(Configuration c, List<Application> apps) { throw new NullPointerException(); }
        };
        try {
            DesiredConfigBuilder.build(policiesConfig(), Collections.<Application>emptyList(), Collections.singletonList(broken));
            fail("the throw was swallowed");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("broken"));
            assertTrue(expected.getCause() instanceof NullPointerException);
        }
    }

    /** Zero-revision-drift proof: null or empty configurations.policies leaves canonical JSON and revision byte-identical. */
    @Test
    public void zero_revision_drift_when_policies_null_or_empty() {
        ObjectMapper mapper = new ObjectMapper();
        List<Application> kioskApps = Arrays.asList(app(5, 505, "com.acme.pos", 1));

        Configuration kioskNull = kioskConfig();
        kioskNull.setPolicies(null);
        DesiredConfig dKioskNull = build(kioskNull, kioskApps);
        assertEquals(resource("desired-config-kiosk.json"), DesiredConfigBuilder.canonicalJson(dKioskNull));
        assertEquals(resource("desired-config-kiosk.sha256"), dKioskNull.getRevision());

        Configuration kioskEmpty = kioskConfig();
        kioskEmpty.setPolicies(mapper.createObjectNode());
        DesiredConfig dKioskEmpty = build(kioskEmpty, kioskApps);
        assertEquals(resource("desired-config-kiosk.json"), DesiredConfigBuilder.canonicalJson(dKioskEmpty));
        assertEquals(resource("desired-config-kiosk.sha256"), dKioskEmpty.getRevision());

        Configuration policiesNull = policiesConfig();
        policiesNull.setPolicies(null);
        DesiredConfig dPoliciesNull = build(policiesNull, Collections.<Application>emptyList());
        assertEquals(resource("desired-config-policies.json"), DesiredConfigBuilder.canonicalJson(dPoliciesNull));
        assertEquals(resource("desired-config-policies.sha256"), dPoliciesNull.getRevision());

        Configuration policiesEmpty = policiesConfig();
        policiesEmpty.setPolicies(mapper.createObjectNode());
        DesiredConfig dPoliciesEmpty = build(policiesEmpty, Collections.<Application>emptyList());
        assertEquals(resource("desired-config-policies.json"), DesiredConfigBuilder.canonicalJson(dPoliciesEmpty));
        assertEquals(resource("desired-config-policies.sha256"), dPoliciesEmpty.getRevision());
    }

    @Test
    public void systemUpdate_projects_only_from_policies_and_ignores_legacy_columns() {
        ObjectMapper mapper = new ObjectMapper();

        // Legacy Headwind columns alone must NEVER emit systemUpdate or drift revision.
        Configuration legacyOnly = policiesConfig();
        legacyOnly.setSystemUpdateType(2);
        legacyOnly.setSystemUpdateFrom("02:00");
        legacyOnly.setSystemUpdateTo("05:00");
        legacyOnly.setPolicies(mapper.createObjectNode());
        DesiredConfig dLegacy = build(legacyOnly, Collections.<Application>emptyList());
        assertNull(dLegacy.getSystemUpdate());
        assertEquals(resource("desired-config-policies.json"), DesiredConfigBuilder.canonicalJson(dLegacy));
        assertEquals(resource("desired-config-policies.sha256"), dLegacy.getRevision());

        // Structured policies.systemUpdate projects cleanly into DesiredConfig.systemUpdate.
        Configuration withUpdate = policiesConfig();
        ObjectNode policies = mapper.createObjectNode();
        ObjectNode su = policies.putObject("systemUpdate");
        su.put("policy", "windowed").put("windowStart", 120).put("windowEnd", 300);
        su.putArray("freezePeriods").addObject().put("start", "11-20").put("end", "12-31");
        withUpdate.setPolicies(policies);

        DesiredConfig dWithUpdate = build(withUpdate, Collections.<Application>emptyList());
        assertNotNull(dWithUpdate.getSystemUpdate());
        assertEquals("windowed", dWithUpdate.getSystemUpdate().getPolicy());
        assertEquals(Integer.valueOf(120), dWithUpdate.getSystemUpdate().getWindowStart());
        assertEquals(Integer.valueOf(300), dWithUpdate.getSystemUpdate().getWindowEnd());
        assertEquals(1, dWithUpdate.getSystemUpdate().getFreezePeriods().size());
        assertEquals("11-20", dWithUpdate.getSystemUpdate().getFreezePeriods().get(0).getStart());
        assertEquals("12-31", dWithUpdate.getSystemUpdate().getFreezePeriods().get(0).getEnd());
        assertNotEquals(resource("desired-config-policies.sha256"), dWithUpdate.getRevision());
    }

    @Test
    public void cellular_and_connectivity_policies_project_when_set_and_omit_when_absent() {
        ObjectMapper mapper = new ObjectMapper();
        List<String> keys = Arrays.asList(
                "mobileNetworks", "dataRoaming", "airplaneMode", "tethering",
                "outgoingCalls", "sms", "networkReset", "bluetoothSharing");
        DesiredConfig baseline = build(policiesConfig(), Collections.<Application>emptyList());
        for (String key : keys) {
            assertFalse("unmanaged " + key + " must be omitted", baseline.getPolicies().containsKey(key));
        }

        Configuration blocked = policiesConfig();
        ObjectNode policies = mapper.createObjectNode();
        for (String key : keys) {
            policies.put(key, false);
        }
        blocked.setPolicies(policies);
        DesiredConfig blockedDoc = build(blocked, Collections.<Application>emptyList());
        for (String key : keys) {
            assertEquals(key, Boolean.FALSE, blockedDoc.getPolicies().get(key));
        }
        assertNotEquals(baseline.getRevision(), blockedDoc.getRevision());

        Configuration allowed = policiesConfig();
        ObjectNode allowPolicies = mapper.createObjectNode();
        for (String key : keys) {
            allowPolicies.put(key, true);
        }
        allowed.setPolicies(allowPolicies);
        DesiredConfig allowedDoc = build(allowed, Collections.<Application>emptyList());
        for (String key : keys) {
            assertEquals(key, Boolean.TRUE, allowedDoc.getPolicies().get(key));
        }
        assertNotEquals(blockedDoc.getRevision(), allowedDoc.getRevision());
        assertNotEquals(baseline.getRevision(), allowedDoc.getRevision());
    }

    @Test
    public void usb_debugging_projects_from_policies_jsonb_with_zero_drift_when_absent() {
        ObjectMapper mapper = new ObjectMapper();
        DesiredConfig unmanaged = build(policiesConfig(), Collections.<Application>emptyList());
        assertFalse("absent usbDebugging is omitted", unmanaged.getPolicies().containsKey("usbDebugging"));

        Configuration empty = policiesConfig();
        empty.setPolicies(mapper.createObjectNode());
        DesiredConfig emptyDoc = build(empty, Collections.<Application>emptyList());
        assertFalse(emptyDoc.getPolicies().containsKey("usbDebugging"));
        assertEquals("empty {} policies keeps revision byte-identical", unmanaged.getRevision(), emptyDoc.getRevision());

        Configuration blocked = policiesConfig();
        blocked.setPolicies(mapper.createObjectNode().put("usbDebugging", false));
        DesiredConfig blockedDoc = build(blocked, Collections.<Application>emptyList());
        assertEquals(Boolean.FALSE, blockedDoc.getPolicies().get("usbDebugging"));
        assertNotEquals(unmanaged.getRevision(), blockedDoc.getRevision());

        Configuration on = policiesConfig();
        on.setPolicies(mapper.createObjectNode().put("usbDebugging", true));
        DesiredConfig onDoc = build(on, Collections.<Application>emptyList());
        assertEquals(Boolean.TRUE, onDoc.getPolicies().get("usbDebugging"));
        assertNotEquals(unmanaged.getRevision(), onDoc.getRevision());
        assertNotEquals(blockedDoc.getRevision(), onDoc.getRevision());
    }

    @Test
    public void organization_projects_when_set_and_keeps_zero_drift_when_absent_or_empty() {
        ObjectMapper mapper = new ObjectMapper();
        DesiredConfig baseline = build(policiesConfig(), Collections.<Application>emptyList());
        assertNull(baseline.getOrganization());

        Configuration emptyOrg = policiesConfig();
        ObjectNode emptyPolicies = mapper.createObjectNode();
        emptyPolicies.putObject("organization").put("name", "   ");
        emptyOrg.setPolicies(emptyPolicies);
        DesiredConfig emptyDoc = build(emptyOrg, Collections.<Application>emptyList());
        assertNull(emptyDoc.getOrganization());
        assertEquals(resource("desired-config-policies.json"), DesiredConfigBuilder.canonicalJson(emptyDoc));
        assertEquals(resource("desired-config-policies.sha256"), emptyDoc.getRevision());

        Configuration withOrg = policiesConfig();
        ObjectNode policies = mapper.createObjectNode();
        ObjectNode org = policies.putObject("organization");
        org.put("name", "  Acme Fleet  ");
        org.put("lockScreenInfo", "Call IT on 555-0100");
        org.put("shortSupportMessage", "Managed by IT");
        org.put("longSupportMessage", "Contact help@acme.example");
        withOrg.setPolicies(policies);

        DesiredConfig doc = build(withOrg, Collections.<Application>emptyList());
        assertNotNull(doc.getOrganization());
        assertEquals("Acme Fleet", doc.getOrganization().getName());
        assertEquals("Call IT on 555-0100", doc.getOrganization().getLockScreenInfo());
        assertEquals("Managed by IT", doc.getOrganization().getShortSupportMessage());
        assertEquals("Contact help@acme.example", doc.getOrganization().getLongSupportMessage());
        assertNotEquals(baseline.getRevision(), doc.getRevision());
    }

    @Test
    public void kioskTitle_projects_three_states_into_kiosk_theme_with_zero_drift_when_absent() {
        ObjectMapper mapper = new ObjectMapper();
        List<Application> kioskApps = Arrays.asList(app(5, 505, "com.acme.pos", 1));

        // 1. Null / omitted -> default (zero revision drift).
        Configuration nullTitle = kioskConfig();
        ObjectNode nullPolicies = mapper.createObjectNode();
        nullPolicies.putNull("kioskTitle");
        nullTitle.setPolicies(nullPolicies);
        DesiredConfig nullDoc = build(nullTitle, kioskApps);
        assertNull(nullDoc.getKiosk().getTheme().getTitle());
        assertEquals(resource("desired-config-kiosk.json"), DesiredConfigBuilder.canonicalJson(nullDoc));
        assertEquals(resource("desired-config-kiosk.sha256"), nullDoc.getRevision());

        // 2. Empty string (or whitespace-only) -> explicitly hidden header (emits "title":"").
        Configuration hiddenTitle = kioskConfig();
        hiddenTitle.setPolicies(mapper.createObjectNode().put("kioskTitle", ""));
        DesiredConfig hiddenDoc = build(hiddenTitle, kioskApps);
        assertEquals("", hiddenDoc.getKiosk().getTheme().getTitle());
        assertTrue(DesiredConfigBuilder.canonicalJson(hiddenDoc).contains("\"title\":\"\""));
        assertNotEquals(resource("desired-config-kiosk.sha256"), hiddenDoc.getRevision());

        Configuration whitespaceTitle = kioskConfig();
        whitespaceTitle.setPolicies(mapper.createObjectNode().put("kioskTitle", " \u3000 "));
        DesiredConfig whitespaceDoc = build(whitespaceTitle, kioskApps);
        assertEquals("", whitespaceDoc.getKiosk().getTheme().getTitle());
        assertEquals(hiddenDoc.getRevision(), whitespaceDoc.getRevision());

        // 3. Non-empty string -> custom title (trimmed).
        Configuration titled = kioskConfig();
        titled.setPolicies(mapper.createObjectNode().put("kioskTitle", "  Warehouse Scanner  "));
        DesiredConfig titledDoc = build(titled, kioskApps);
        assertEquals("Warehouse Scanner", titledDoc.getKiosk().getTheme().getTitle());
        assertNotEquals(resource("desired-config-kiosk.sha256"), titledDoc.getRevision());
        assertNotEquals(hiddenDoc.getRevision(), titledDoc.getRevision());

        // When kioskMode is off, kioskTitle does not emit a kiosk block.
        titled.setKioskMode(false);
        assertNull(build(titled, kioskApps).getKiosk());
    }

    @Test
    public void app_and_hardware_lockdown_policies_project_with_zero_drift_when_absent() {
        ObjectMapper mapper = new ObjectMapper();
        List<String> keys = Arrays.asList(
                "installUnknownSources", "uninstallApps", "usbDataSignaling", "keyguard");
        DesiredConfig baseline = build(policiesConfig(), Collections.<Application>emptyList());
        for (String key : keys) {
            assertFalse("unmanaged " + key + " must be omitted", baseline.getPolicies().containsKey(key));
        }

        Configuration empty = policiesConfig();
        empty.setPolicies(mapper.createObjectNode());
        DesiredConfig emptyDoc = build(empty, Collections.<Application>emptyList());
        assertEquals("empty {} policies keeps revision byte-identical", baseline.getRevision(), emptyDoc.getRevision());

        Configuration blocked = policiesConfig();
        ObjectNode blockedPolicies = mapper.createObjectNode();
        for (String key : keys) {
            blockedPolicies.put(key, false);
        }
        blocked.setPolicies(blockedPolicies);
        DesiredConfig blockedDoc = build(blocked, Collections.<Application>emptyList());
        for (String key : keys) {
            assertEquals(key, Boolean.FALSE, blockedDoc.getPolicies().get(key));
        }
        assertNotEquals(baseline.getRevision(), blockedDoc.getRevision());

        Configuration allowed = policiesConfig();
        ObjectNode allowedPolicies = mapper.createObjectNode();
        for (String key : keys) {
            allowedPolicies.put(key, true);
        }
        allowed.setPolicies(allowedPolicies);
        DesiredConfig allowedDoc = build(allowed, Collections.<Application>emptyList());
        for (String key : keys) {
            assertEquals(key, Boolean.TRUE, allowedDoc.getPolicies().get(key));
        }
        assertNotEquals(blockedDoc.getRevision(), allowedDoc.getRevision());
        assertNotEquals(baseline.getRevision(), allowedDoc.getRevision());
    }

    @Test
    public void dateTime_and_system_project_only_from_policies_with_zero_drift_when_absent_or_empty() {
        ObjectMapper mapper = new ObjectMapper();

        // Legacy Headwind display/system columns must NEVER emit system or drift revision.
        Configuration legacyOnly = policiesConfig();
        legacyOnly.setAutoBrightness(true);
        legacyOnly.setBrightness(180);
        legacyOnly.setManageTimeout(true);
        legacyOnly.setTimeout(90);
        legacyOnly.setTimeZone("America/New_York");
        legacyOnly.setKioskScreenOn(true);
        ObjectNode emptySystem = mapper.createObjectNode();
        emptySystem.putObject("system");
        legacyOnly.setPolicies(emptySystem);

        DesiredConfig dLegacy = build(legacyOnly, Collections.<Application>emptyList());
        assertNull(dLegacy.getSystem());
        assertFalse(dLegacy.getPolicies().containsKey("dateTime"));
        assertEquals(resource("desired-config-policies.json"), DesiredConfigBuilder.canonicalJson(dLegacy));
        assertEquals(resource("desired-config-policies.sha256"), dLegacy.getRevision());

        // Structured policies.system + policies.dateTime project cleanly.
        Configuration managed = policiesConfig();
        ObjectNode policies = mapper.createObjectNode();
        policies.put("dateTime", false);
        ObjectNode sys = policies.putObject("system");
        sys.put("screenTimeout", 300);
        sys.put("timeZone", "UTC");
        sys.put("autoTime", true);
        sys.put("autoBrightness", false);
        sys.put("brightness", 80);
        sys.put("keepScreenOn", true);
        managed.setPolicies(policies);

        DesiredConfig dManaged = build(managed, Collections.<Application>emptyList());
        assertEquals(Boolean.FALSE, dManaged.getPolicies().get("dateTime"));
        assertNotNull(dManaged.getSystem());
        assertEquals(Integer.valueOf(300), dManaged.getSystem().getScreenTimeout());
        assertEquals("UTC", dManaged.getSystem().getTimeZone());
        assertEquals(Boolean.TRUE, dManaged.getSystem().getAutoTime());
        assertEquals(Boolean.FALSE, dManaged.getSystem().getAutoBrightness());
        assertEquals(Integer.valueOf(80), dManaged.getSystem().getBrightness());
        assertEquals(Boolean.TRUE, dManaged.getSystem().getKeepScreenOn());
        assertNotEquals(resource("desired-config-policies.sha256"), dManaged.getRevision());
    }

    @Test
    public void password_policy_and_private_dns_project_with_zero_drift_when_absent_or_empty() {
        ObjectMapper mapper = new ObjectMapper();
        DesiredConfig baseline = build(policiesConfig(), Collections.<Application>emptyList());
        assertNull(baseline.getPasswordPolicy());
        assertNull(baseline.getPrivateDns());
        assertEquals(resource("desired-config-policies.sha256"), baseline.getRevision());

        Configuration emptySections = policiesConfig();
        ObjectNode emptyPolicies = mapper.createObjectNode();
        emptyPolicies.putObject("passwordPolicy");
        emptyPolicies.putObject("privateDns");
        emptySections.setPolicies(emptyPolicies);
        DesiredConfig emptyDoc = build(emptySections, Collections.<Application>emptyList());
        assertNull(emptyDoc.getPasswordPolicy());
        assertNull(emptyDoc.getPrivateDns());
        assertEquals("empty {} passwordPolicy/privateDns keep revision byte-identical",
                baseline.getRevision(), emptyDoc.getRevision());

        Configuration configured = policiesConfig();
        ObjectNode policies = mapper.createObjectNode();
        policies.putObject("passwordPolicy").put("complexity", "high").put("maxTimeToLockSec", 180);
        policies.putObject("privateDns").put("mode", "hostname").put("host", "DNS.Google").put("lock", true);
        configured.setPolicies(policies);

        DesiredConfig doc = build(configured, Collections.<Application>emptyList());
        assertNotNull(doc.getPasswordPolicy());
        assertEquals("high", doc.getPasswordPolicy().getComplexity());
        assertEquals(Integer.valueOf(180), doc.getPasswordPolicy().getMaxTimeToLockSec());
        assertNotNull(doc.getPrivateDns());
        assertEquals("hostname", doc.getPrivateDns().getMode());
        assertEquals("dns.google", doc.getPrivateDns().getHost());
        assertEquals(Boolean.TRUE, doc.getPrivateDns().getLock());
        assertNotEquals(baseline.getRevision(), doc.getRevision());
    }
}
