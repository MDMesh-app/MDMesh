package com.hmdm.util;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.hmdm.extension.ConfigurationExtensions;
import com.hmdm.extension.DesiredConfigContributor;
import com.hmdm.policy.ConnectivitySchedulePolicies;
import com.hmdm.policy.CorePolicies;
import com.hmdm.policy.OrganizationPolicies;
import com.hmdm.policy.PasswordPolicies;
import com.hmdm.policy.PrivateDnsPolicies;
import com.hmdm.policy.SystemPolicies;
import com.hmdm.policy.UpdatePolicies;
import com.hmdm.persistence.domain.Application;
import com.hmdm.persistence.domain.Configuration;
import com.hmdm.persistence.domain.RequestUpdatesType;
import com.hmdm.rest.json.agent.DesiredCheckInSchedule;
import com.hmdm.rest.json.agent.DesiredConfig;
import com.hmdm.rest.json.agent.DesiredConnectivity;
import com.hmdm.rest.json.agent.DesiredKiosk;
import com.hmdm.rest.json.agent.DesiredKioskBackgroundImage;
import com.hmdm.rest.json.agent.DesiredKioskFeatures;
import com.hmdm.rest.json.agent.DesiredKioskTheme;
import com.hmdm.rest.json.agent.DesiredLocation;
import com.hmdm.rest.json.agent.DesiredAppPermissions;
import com.hmdm.rest.json.agent.DesiredOrganization;
import com.hmdm.rest.json.agent.DesiredPasswordPolicy;
import com.hmdm.rest.json.agent.DesiredPrivateDns;
import com.hmdm.rest.json.agent.DesiredSystemSettings;
import com.hmdm.rest.json.agent.DesiredSystemUpdate;
import com.hmdm.persistence.domain.ManagedAppPermission;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.AbstractMap;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * The ONLY place a {@link Configuration} row becomes a {@code config.apply} desired-state document.
 * Pure and deterministic: same inputs -&gt; same canonical JSON -&gt; same revision, on every server node,
 * so a device's reported {@code appliedConfigRevision} can be compared without storing anything.
 *
 * <p>Note: {@link Configuration#getMainAppId()} is an {@code applicationVersions.id}, NOT an
 * {@code applications.id} (Liquibase remapped the column; {@code recheckConfigurationMainApplication}
 * sets it from {@code configurationApplications.applicationVersionId}). The main app is therefore the
 * configuration app whose {@link Application#getUsedVersionId()} equals it.</p>
 */
public final class DesiredConfigBuilder {
    public static final String COMMAND_TYPE = "config.apply";
    public static final String CAPABILITY = "device.configApply";
    /** Agent support token for the optional per-app runtime permission document section. */
    public static final String APP_PERMISSIONS_CAPABILITY = "app.runtimePermissions";
    /** Agent support token for the optional Android OS system update document section. */
    public static final String SYSTEM_UPDATE_CAPABILITY = "policy.systemUpdatePolicy";
    /** Agent support token for the optional organization identity and lock-screen text section. */
    public static final String ORGANIZATION_CAPABILITY = "device.organization";
    /** Agent support token for the optional device system and display settings document section. */
    public static final String SYSTEM_SETTINGS_CAPABILITY = "policy.systemSettings";
    /** Agent support token for the optional screen-lock password policy document section. */
    public static final String PASSWORD_POLICY_CAPABILITY = "policy.password";
    /** Agent support token for the optional global Private DNS document section. */
    public static final String PRIVATE_DNS_CAPABILITY = "network.privateDns";
    /** Agent support token for the optional connectivity schedule document section. */
    public static final String CONNECTIVITY_SCHEDULE_CAPABILITY = "device.connectivitySchedule";
    public static final String POLICY_PREFIX = "policies.";
    public static final String KEY_KIOSK = "kiosk";
    public static final String KEY_LOCATION = "location";
    public static final String KEY_SYSTEM_UPDATE = "systemUpdate";
    public static final String KEY_ORGANIZATION = "organization";
    public static final String KEY_SYSTEM = "system";
    public static final String KEY_PASSWORD_POLICY = "passwordPolicy";
    public static final String KEY_PRIVATE_DNS = "privateDns";
    public static final String KEY_CHECK_IN_SCHEDULE = "checkInSchedule";
    public static final String CONNECTIVITY_ADAPTIVE = "adaptive";
    public static final String CONNECTIVITY_ALWAYS_ON = "alwaysOn";
    /** {@code configurationApplications.action} meaning "install this app". */
    public static final int ACTION_INSTALL = 1;

    /** A server plugin's policy keys: {@code x.<pluginId>.<key>} ({@link DesiredConfigContributor}). */
    public static final String CONTRIBUTED_PREFIX = "x.";
    private static final Pattern CONTRIBUTED_KEY = Pattern.compile("[a-z][A-Za-z0-9]{0,63}");

    private static final ObjectMapper PLAIN = new ObjectMapper();

    private DesiredConfigBuilder() {}

    /**
     * @param contributors server plugins' policy keys ({@link DesiredConfigContributor}), sent as
     *                     {@code x.<pluginId>.<key>}. None, or only null values, gives the same document and revision
     *                     as without them.
     */
    public static DesiredConfig build(Configuration cfg, List<Application> apps,
                                      Collection<DesiredConfigContributor> contributors) {
        DesiredConfig d = new DesiredConfig();
        d.setConfigurationId(cfg.getId());
        List<Application> appList = apps == null ? Collections.<Application>emptyList() : apps;
        Map<String, Boolean> policies = policies(cfg);
        d.setPolicies(policies);
        d.setKiosk(cfg.isKioskMode() ? kiosk(cfg, appList) : null);
        DesiredLocation loc = new DesiredLocation();
        loc.setMode(locationMode(cfg.getRequestUpdates()));
        d.setLocation(loc);
        String connectivity = connectivityMode(cfg.getConnectivityMode());
        if (connectivity != null) {
            DesiredConnectivity c = new DesiredConnectivity();
            c.setMode(connectivity);
            d.setConnectivity(c);
        }
        d.setAppPermissions(appPermissions(cfg, appList));
        d.setSystemUpdate(systemUpdate(cfg));
        d.setOrganization(organization(cfg));
        d.setSystem(system(cfg));
        d.setPasswordPolicy(passwordPolicy(cfg));
        d.setPrivateDns(privateDns(cfg));
        d.setCheckInSchedule(checkInSchedule(cfg));
        // Last, once core's sections are built from cfg, so a contributor can't change them.
        contribute(policies, cfg, Collections.unmodifiableList(appList), contributors);
        d.setRevision(revision(d));
        return d;
    }

    private static List<DesiredAppPermissions> appPermissions(Configuration cfg, List<Application> apps) {
        if (cfg.getManagedAppPermissions() == null) return null;
        Map<Integer, Application> installed = new TreeMap<Integer, Application>();
        for (Application app : apps) if (app != null && app.getId() != null && app.getAction() == ACTION_INSTALL
                && app.getPkg() != null && !app.getPkg().trim().isEmpty()) installed.put(app.getId(), app);
        Map<String, Map<String, String>> byPackage = new TreeMap<String, Map<String, String>>();
        for (ManagedAppPermission rule : cfg.getManagedAppPermissions()) {
            if (rule == null || !("grant".equals(rule.getState()) || "deny".equals(rule.getState()))
                    || rule.getPermission() == null || !rule.getPermission().startsWith("android.permission.")) continue;
            Application app = installed.get(rule.getApplicationId());
            if (app != null) byPackage.computeIfAbsent(app.getPkg().trim(), k -> new TreeMap<String, String>())
                    .put(rule.getPermission(), rule.getState());
        }
        List<DesiredAppPermissions> result = new ArrayList<DesiredAppPermissions>();
        for (Map.Entry<String, Map<String, String>> entry : byPackage.entrySet()) {
            DesiredAppPermissions value = new DesiredAppPermissions();
            value.setPackageName(entry.getKey()); value.setPermissions(entry.getValue()); result.add(value);
        }
        return result;
    }

    /**
     * Projects {@code configurations.policies["systemUpdate"]} only. Never reads legacy Headwind
     * {@code systemUpdateType}/{@code systemUpdateFrom}/{@code systemUpdateTo} columns so existing
     * configurations keep zero revision drift.
     */
    private static DesiredSystemUpdate systemUpdate(Configuration cfg) {
        ObjectNode policies = cfg.getPolicies();
        if (policies == null) {
            return null;
        }
        return UpdatePolicies.toDesired(policies.get(CorePolicies.KEY_SYSTEM_UPDATE));
    }

    /**
     * Projects {@code configurations.policies["organization"]}. Returns null when absent or empty
     * so existing configurations keep zero revision drift.
     */
    private static DesiredOrganization organization(Configuration cfg) {
        ObjectNode policies = cfg.getPolicies();
        if (policies == null) {
            return null;
        }
        return OrganizationPolicies.toDesired(policies.get(CorePolicies.KEY_ORGANIZATION));
    }

    /**
     * Projects {@code configurations.policies["system"]} only. Never reads legacy Headwind
     * {@code autoBrightness}/{@code brightness}/{@code manageTimeout}/{@code timeout}/{@code timeZone}/
     * {@code kioskScreenOn} columns so existing configurations keep zero revision drift.
     */
    private static DesiredSystemSettings system(Configuration cfg) {
        ObjectNode policies = cfg.getPolicies();
        if (policies == null) {
            return null;
        }
        return SystemPolicies.toDesired(policies.get(CorePolicies.KEY_SYSTEM));
    }

    private static String kioskTitle(Configuration cfg) {
        ObjectNode policies = cfg.getPolicies();
        if (policies == null) {
            return null;
        }
        return OrganizationPolicies.toDesiredKioskTitle(policies.get(CorePolicies.KEY_KIOSK_TITLE));
    }

    /**
     * Projects {@code configurations.policies["passwordPolicy"]} only. Never reads legacy
     * {@code passwordMode} columns so existing configurations keep zero revision drift.
     */
    private static DesiredPasswordPolicy passwordPolicy(Configuration cfg) {
        ObjectNode policies = cfg.getPolicies();
        if (policies == null) {
            return null;
        }
        return PasswordPolicies.toDesired(policies.get(CorePolicies.KEY_PASSWORD_POLICY));
    }

    /** Projects {@code configurations.policies["privateDns"]}. */
    private static DesiredPrivateDns privateDns(Configuration cfg) {
        ObjectNode policies = cfg.getPolicies();
        if (policies == null) {
            return null;
        }
        return PrivateDnsPolicies.toDesired(policies.get(CorePolicies.KEY_PRIVATE_DNS));
    }

    /**
     * Projects {@code configurations.policies["checkInSchedule"]}. Returns {@code null} when absent
     * so existing configurations keep zero revision drift.
     */
    private static DesiredCheckInSchedule checkInSchedule(Configuration cfg) {
        ObjectNode policies = cfg.getPolicies();
        if (policies == null) {
            return null;
        }
        return ConnectivitySchedulePolicies.toDesired(policies.get(CorePolicies.KEY_CHECK_IN_SCHEDULE));
    }

    /**
     * The configuration's connectivity mode (protocol 1.5), or null when it is not managed: NULL, or a value this
     * server doesn't know. Null omits the section, so the document (and its revision) is what it was before 1.5.
     */
    public static String connectivityMode(String mode) {
        if (CONNECTIVITY_ADAPTIVE.equals(mode) || CONNECTIVITY_ALWAYS_ON.equals(mode)) return mode;
        return null;
    }

    /**
     * GPS = a fresh fix each check-in; WIFI (console "Last known (passive)", formerly "Network") = the OS's last-known fix; DONOTTRACK (the column default,
     * also used for null) = read nothing. {@code off} is protocol 1.4: an older agent treats it as passive, which is
     * why {@link #isDoNotTrack} also makes the server drop any location such a device still reports.
     */
    static String locationMode(RequestUpdatesType t) {
        if (t == RequestUpdatesType.GPS) return "active";
        if (t == RequestUpdatesType.WIFI) return "passive";
        return "off";
    }

    /** True when the configuration says "Do not track": the server then stores no location for its devices. */
    public static boolean isDoNotTrack(Configuration cfg) {
        return cfg != null && "off".equals(locationMode(cfg.getRequestUpdates()));
    }

    private static Map<String, Boolean> policies(Configuration cfg) {
        Map<String, Boolean> p = new TreeMap<String, Boolean>();
        // wifi = lock/allow the Wi-Fi settings only; wifiRadio (1.4) switches the radio itself.
        putIfManaged(p, "wifi", cfg.getWifi());
        putIfManaged(p, "wifiRadio", cfg.getWifiRadio());
        putIfManaged(p, "locationServices", cfg.getLocationServices());
        putIfManaged(p, "bluetooth", cfg.getBluetooth());
        putIfManaged(p, "camera", cfg.getCamera());
        putIfManaged(p, "modifyAccounts", cfg.getModifyAccounts());
        putIfManaged(p, "usbStorage", cfg.getUsbStorage());
        putIfManaged(p, "screenshots", cfg.getDisableScreenshots() == null ? null : !cfg.getDisableScreenshots());
        putIfManaged(p, "factoryReset", cfg.getDisableFactoryReset() == null ? null : !cfg.getDisableFactoryReset());
        putIfManaged(p, "safeBoot", safeBootAllowed(cfg));
        ObjectNode extra = cfg.getPolicies();
        if (extra != null && !CorePolicies.BOOLEAN_KEYS.isEmpty()) {
            for (String key : CorePolicies.BOOLEAN_KEYS) {
                JsonNode v = extra.get(key);
                if (v != null && v.isBoolean()) {
                    putIfManaged(p, key, v.booleanValue());
                }
            }
        }
        return p;
    }

    /**
     * Safe Mode starts the phone's own launcher and gets around kiosk, so a kiosk configuration that leaves it
     * unmanaged blocks it. An explicit setting wins either way. This is for agents before 0.3.7, which don't block Safe
     * Mode in kiosk themselves; they also can't lift a block when the key stops being sent, so a device that leaves
     * kiosk on such an agent keeps Safe Mode blocked until the setting is Allow. Agent 0.3.7 blocks Safe Mode in every
     * kiosk itself (however it was entered); for it this default only makes the kiosk configuration's block explicit,
     * so leaving kiosk with the PIN or Exit kiosk keeps Safe Mode blocked until kiosk is turned off on the
     * configuration (the key then stops being sent and the agent lifts the block).
     */
    private static Boolean safeBootAllowed(Configuration cfg) {
        if (cfg.getDisableSafeBoot() != null) return !cfg.getDisableSafeBoot();
        return cfg.isKioskMode() ? Boolean.FALSE : null;
    }

    /**
     * Adds each contributor's keys under its own {@code x.<pluginId>.} prefix: core's keys have no dot, so a plugin can
     * never set one of them, nor another plugin's. A key that breaks the rules, a value that isn't a Boolean (a raw-typed
     * map gets one past the compiler, and the agent would refuse the whole document), or anything the contributor
     * throws, while it answers or while its map is read (a lazy view), is a plugin bug: IllegalStateException, naming
     * the plugin. That includes an Error (NoClassDefFoundError, Kotlin's NotImplementedError, an AssertionError) and an
     * undeclared checked exception, and a StackOverflowError. Only the JVM's other failures (VirtualMachineError, such
     * as OutOfMemoryError) pass through as they are.
     */
    private static void contribute(Map<String, Boolean> p, Configuration cfg, List<Application> apps,
                                   Collection<DesiredConfigContributor> contributors) {
        if (contributors == null) return;
        for (DesiredConfigContributor c : contributors) {
            String id = checkedPluginId(c);
            List<Map.Entry<?, ?>> keys = new ArrayList<Map.Entry<?, ?>>();
            try {
                Map<?, ?> returned = c.policies(cfg, apps);
                if (returned == null) continue;
                // Read here, inside the try: a lazy view computes its values only now.
                for (Map.Entry<?, ?> e : returned.entrySet()) {
                    keys.add(new AbstractMap.SimpleImmutableEntry<Object, Object>(e.getKey(), e.getValue()));
                }
            } catch (Throwable e) {
                // A plugin that recurses (StackOverflowError) is its own bug; the JVM's other failures are not.
                if (e instanceof VirtualMachineError && !(e instanceof StackOverflowError)) throw (VirtualMachineError) e;
                throw new IllegalStateException("DesiredConfigContributor " + id + " failed", e);
            }
            for (Map.Entry<?, ?> e : keys) {
                Object name = e.getKey();
                if (!(name instanceof String) || !CONTRIBUTED_KEY.matcher((String) name).matches()) {
                    throw new IllegalStateException("DesiredConfigContributor " + id + ": key \"" + name
                            + "\" must be letters and digits starting with a lowercase letter, at most 64 characters");
                }
                Object value = e.getValue();
                if (value == null) continue;
                String key = CONTRIBUTED_PREFIX + id + "." + name;
                if (!(value instanceof Boolean)) {
                    throw new IllegalStateException("DesiredConfigContributor " + id + ": " + key + " is a "
                            + value.getClass().getName() + ", not a Boolean");
                }
                if (p.containsKey(key)) {
                    throw new IllegalStateException("DesiredConfigContributor " + id + ": " + key + " is contributed twice");
                }
                p.put(key, (Boolean) value);
            }
        }
    }

    /** The contributor's pluginId, or IllegalStateException when it is not lowercase kebab-case. */
    public static String checkedPluginId(DesiredConfigContributor c) {
        String id = c.pluginId();
        if (!ConfigurationExtensions.isId(id)) {
            throw new IllegalStateException("DesiredConfigContributor " + c.getClass().getName()
                    + ": pluginId \"" + id + "\" is not lowercase kebab-case of at most 32 characters");
        }
        return id;
    }

    private static void putIfManaged(Map<String, Boolean> p, String key, Boolean v) {
        if (v != null) p.put(key, v);
    }

    /**
     * Builds the kiosk block. The main (pinned) app is matched by application VERSION id:
     * {@code cfg.mainAppId == app.usedVersionId}, never by {@code app.id}.
     */
    public static DesiredKiosk kiosk(Configuration cfg, List<Application> apps) {
        String mainPkg = null;
        for (Application a : apps) {
            if (a == null || a.getPkg() == null || a.getPkg().trim().isEmpty()
                    || a.getAction() != ACTION_INSTALL || !a.getShowIcon()) continue;
            if (cfg.getMainAppId() != null && cfg.getMainAppId().equals(a.getUsedVersionId())) mainPkg = a.getPkg().trim();
        }
        // Dedupe by package name (not row id): another Application row can carry the same pkg as
        // the main app under a different id, and must not appear twice in allowedPackages or
        // spuriously flip mode from "single" to "launcher".
        Set<String> distinctOthers = new TreeSet<String>();
        for (Application a : apps) {
            if (a == null || a.getPkg() == null || a.getPkg().trim().isEmpty()
                    || a.getAction() != ACTION_INSTALL || !a.getShowIcon()) continue;
            String pkg = a.getPkg().trim();
            if (mainPkg != null && mainPkg.equals(pkg)) continue;
            distinctOthers.add(pkg);
        }
        List<String> allowed = new ArrayList<String>(distinctOthers);
        if (mainPkg != null) allowed.add(0, mainPkg);

        DesiredKiosk k = new DesiredKiosk();
        k.setMode(mainPkg != null && allowed.size() == 1 ? "single" : "launcher");
        k.setAllowedPackages(allowed);
        k.setPinPackage(mainPkg);
        DesiredKioskFeatures f = new DesiredKioskFeatures();
        // Android refuses Recents or Notifications in kiosk without Home, and the agent's whole kiosk entry fails (older
        // agents then never enter kiosk). Without Home they are dropped, never Home turned on. Only a true is dropped,
        // so other configurations keep their revision.
        boolean home = Boolean.TRUE.equals(cfg.getKioskHome());
        f.setHome(cfg.getKioskHome());
        f.setRecents(home || !Boolean.TRUE.equals(cfg.getKioskRecents()) ? cfg.getKioskRecents() : null);
        f.setNotifications(home || !Boolean.TRUE.equals(cfg.getKioskNotifications()) ? cfg.getKioskNotifications() : null);
        f.setSystemInfo(cfg.getKioskSystemInfo()); f.setKeyguard(cfg.getKioskKeyguard()); f.setLockButtons(cfg.getKioskLockButtons());
        // Its own column, not lockButtons: DISALLOW_ADJUST_VOLUME mutes the device, so existing lockButtons=true
        // kiosks must not start muting on upgrade. Null (all existing rows) is dropped from the canonical JSON.
        f.setLockVolume(cfg.getKioskLockVolume());
        k.setFeatures(f);
        k.setExitMode(Boolean.TRUE.equals(cfg.getKioskExit()) ? "visible" : "gesture");
        k.setPassword(cfg.getPassword());
        DesiredKioskTheme t = new DesiredKioskTheme();
        t.setBackgroundColor(cfg.getBackgroundColor()); t.setTextColor(cfg.getTextColor());
        t.setIconSize(cfg.getIconSize() == null ? null : cfg.getIconSize().name());
        t.setTitle(kioskTitle(cfg));
        // A legacy raw backgroundImageUrl is intentionally not emitted. Only a managed uploaded file,
        // whose checksum was computed by the server, can become agent desired state.
        if (cfg.getBackgroundImageFileId() != null && cfg.getBackgroundImageUrl() != null
                && cfg.getBackgroundImageSha256() != null) {
            DesiredKioskBackgroundImage image = new DesiredKioskBackgroundImage();
            image.setUrl(cfg.getBackgroundImageUrl());
            image.setSha256(cfg.getBackgroundImageSha256());
            // 1.10, sent only when not the default, so existing documents and revisions don't move.
            if ("fit".equals(cfg.getBackgroundImageFit())) {
                image.setFit("fit");
            } else {
                double fx = cfg.getBackgroundImageFocalX() == null ? 0.5 : cfg.getBackgroundImageFocalX();
                double fy = cfg.getBackgroundImageFocalY() == null ? 0.5 : cfg.getBackgroundImageFocalY();
                if (fx != 0.5 || fy != 0.5) {
                    image.setFocalX(fx);
                    image.setFocalY(fy);
                }
            }
            t.setBackgroundImage(image);
        }
        k.setTheme(t);
        return k;
    }

    /** Recursively sorts map keys and drops null values so nested objects canonicalise too. */
    private static Object sorted(Object v) {
        if (v instanceof Map) {
            TreeMap<String, Object> m = new TreeMap<String, Object>();
            for (Map.Entry<?, ?> e : ((Map<?, ?>) v).entrySet()) {
                if (e.getValue() != null) m.put(String.valueOf(e.getKey()), sorted(e.getValue()));
            }
            return m;
        }
        if (v instanceof List) {
            List<Object> l = new ArrayList<Object>();
            for (Object o : (List<?>) v) l.add(sorted(o));
            return l;
        }
        return v;
    }

    /** Canonical JSON of the document WITHOUT the revision field. */
    public static String canonicalJson(DesiredConfig doc) {
        try {
            Map<?, ?> asMap = PLAIN.convertValue(doc, Map.class);
            asMap.remove("revision");
            return PLAIN.writeValueAsString(sorted(asMap));
        } catch (Exception e) {
            throw new IllegalStateException("cannot canonicalise desired config", e);
        }
    }

    public static String revision(DesiredConfig doc) {
        try {
            byte[] h = MessageDigest.getInstance("SHA-256").digest(canonicalJson(doc).getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(64);
            for (byte b : h) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** Full JSON (with revision) - the {@code agentCommand.payload} string; or a section alone, such as the kiosk. */
    public static String toPayloadJson(Object doc) {
        try { return PLAIN.writeValueAsString(doc); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }
}
