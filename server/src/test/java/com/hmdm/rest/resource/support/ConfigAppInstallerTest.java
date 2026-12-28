package com.hmdm.rest.resource.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hmdm.notification.AgentWakeHub;
import com.hmdm.persistence.AgentCommandDAO;
import com.hmdm.persistence.UnsecureDAO;
import com.hmdm.persistence.domain.AgentCommand;
import com.hmdm.persistence.domain.Application;
import com.hmdm.persistence.domain.ApplicationVersion;
import com.hmdm.persistence.domain.Device;
import com.hmdm.persistence.domain.DeviceState;
import com.hmdm.util.InstallIntegrity;
import org.junit.Before;
import org.junit.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** Configuration apps queued as app.install: real URLs only, and always with the APK's SHA-256. */
public class ConfigAppInstallerTest {

    private static final ObjectMapper M = new ObjectMapper();
    /** sha256("abc") as hex and in the base64url form applicationVersions.apkHash stores. */
    private static final String HEX = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";
    private static final String APK_HASH = "ungWv48Bz-pBQUDeXa4iI7ADYaOWF3qctBD_YfIAFa0=";
    private static final String OTHER_HEX = "cd".repeat(32);

    private static Application app(String url) {
        Application a = new Application();
        a.setUrl(url);
        return a;
    }

    @Test
    public void skipsHeadwindSeedUrls() {
        assertNull(ConfigAppInstaller.firstUsableUrl(app("https://h-mdm.com/files/_HMDM_APK_")));
        assertNull(ConfigAppInstaller.firstUsableUrl(app("https://h-mdm.com/files/pager-1.02.apk")));
        assertNull(ConfigAppInstaller.firstUsableUrl(app("http://www.h-mdm.com/files/LauncherRestarter-1.04.apk")));
    }

    @Test
    public void keepsRealUrls() {
        assertEquals("https://mdm.example.com/files/app.apk",
                ConfigAppInstaller.firstUsableUrl(app(" https://mdm.example.com/files/app.apk ")));
        assertEquals("https://f-droid.org/repo/org.fdroid.fdroid_1.apk",
                ConfigAppInstaller.firstUsableUrl(app("https://f-droid.org/repo/org.fdroid.fdroid_1.apk")));
        assertNull(ConfigAppInstaller.firstUsableUrl(app("ftp://x/app.apk")));
    }

    // --- integrity ---------------------------------------------------------------------------------------------

    private static final class FakeUnsecureDAO extends UnsecureDAO {
        final List<Application> apps = new ArrayList<>();
        final Map<Integer, ApplicationVersion> versions = new HashMap<>();
        final Map<Integer, String> savedHashes = new HashMap<>();
        /** A version whose lookup fails, as when the database does. */
        Integer failingVersion;

        FakeUnsecureDAO() {
            super(null, null, null, null, null, null, null, null, null, null, null, null, null, null,
                    "/nonexistent", 0, "com.mdmesh.agent");
        }

        @Override public List<Application> getPlainConfigurationApplications(Integer customerId, Integer id) { return apps; }
        @Override public ApplicationVersion findApplicationVersionById(Integer id) {
            if (id.equals(failingVersion)) throw new IllegalStateException("connection lost");
            return versions.get(id);
        }
        @Override public void saveApkFileHash(Integer appVersionId, String hashValue) { savedHashes.put(appVersionId, hashValue); }
    }

    private static final class FakeCommandDAO extends AgentCommandDAO {
        final List<AgentCommand> inserted = new ArrayList<>();
        /** The ones queued as the device's newest install of their app. */
        final List<AgentCommand> newest = new ArrayList<>();
        /** The device's stored telemetry; null as for a device that never reported any. */
        String telemetry;
        FakeCommandDAO() { super(null, null, null, null); }
        @Override public DeviceState getState(String deviceNumber) {
            DeviceState s = new DeviceState();
            s.setDeviceNumber(deviceNumber);
            s.setTelemetry(telemetry);
            return s;
        }
        @Override public void insert(AgentCommand command) { inserted.add(command); }
        @Override public boolean insertNewestInstall(AgentCommand command) {
            inserted.add(command);
            newest.add(command);
            return true;
        }
    }

    private static final class FakeWakeHub extends AgentWakeHub {
        int wakes;
        FakeWakeHub() { super(null); }
        @Override public boolean wake(String deviceNumber, String wakeKind) { wakes++; return true; }
    }

    /** Like the real resolver, hashes only this server's files (to HEX) and refuses anything else; records calls. */
    private static final class FakeResolver extends ApkHashResolver {
        final List<String> asked = new ArrayList<>();
        FakeResolver() { super("/nonexistent", "http://mdm.lan:8080"); }
        @Override public String sha256Hex(String url) throws IOException {
            asked.add(url);
            if (!url.startsWith("http://mdm.lan:8080/files/")) throw new IOException(NOT_HOSTED);
            return HEX;
        }
    }

    private FakeUnsecureDAO dao;
    private FakeCommandDAO commands;
    private FakeResolver resolver;
    private ConfigAppInstaller installer;
    private Device device;

    @Before
    public void setUp() {
        dao = new FakeUnsecureDAO();
        commands = new FakeCommandDAO();
        resolver = new FakeResolver();
        installer = new ConfigAppInstaller(dao, commands, new FakeWakeHub(), resolver);
        device = new Device();
        device.setNumber("d1");
        device.setCustomerId(1);
        device.setConfigurationId(5);
    }

    private Application configApp(int versionId, String pkg, String url, String apkHash) {
        Application a = app(url);
        a.setPkg(pkg);
        a.setAction(1);
        a.setUsedVersionId(versionId);
        ApplicationVersion v = new ApplicationVersion();
        v.setId(versionId);
        v.setUrl(url);
        v.setApkHash(apkHash);
        dao.versions.put(versionId, v);
        dao.apps.add(a);
        return a;
    }

    private JsonNode payload(int i) throws Exception {
        return M.readTree(commands.inserted.get(i).getPayload());
    }

    @Test
    public void hostedApkIsHashedLiveEvenWithAStoredHash() throws Exception {
        // The stored hash is stale (the hosted file was replaced at the same URL): the file decides.
        configApp(10, "com.a", "http://mdm.lan:8080/files/a.apk", InstallIntegrityStale.APK_HASH);
        assertEquals(1, installer.enqueueConfigApps(device).getQueued());
        assertEquals(HEX, payload(0).get("sha256").asText());
        assertEquals(1, resolver.asked.size());
    }

    @Test
    public void legacyHostedRowWithoutHashIsHashedFromTheFile() throws Exception {
        configApp(11, "com.b", "http://mdm.lan:8080/files/b.apk", null);
        assertEquals(1, installer.enqueueConfigApps(device).getQueued());
        assertEquals(HEX, payload(0).get("sha256").asText());
        assertTrue(dao.savedHashes.isEmpty());
    }

    /** A valid but wrong apkHash (sha256 of nothing). */
    private static final class InstallIntegrityStale {
        static final String APK_HASH = "47DEQpj8HBSa-_TImW-5JCeuQeRkm5NMpJWZG3hSuFU=";
    }

    @Test
    public void externalAppWithAStoredHashIsQueued() throws Exception {
        configApp(13, "com.d", "https://f-droid.org/repo/d.apk", APK_HASH);
        assertEquals(1, installer.enqueueConfigApps(device).getQueued());
        assertEquals("pending", commands.inserted.get(0).getStatus());
        assertEquals(HEX, payload(0).get("sha256").asText());
        assertEquals(1, resolver.asked.size()); // not hosted here, so the stored hash answers
    }

    @Test
    public void externalAppWithoutAHashIsRecordedAsFailedNotSent() throws Exception {
        configApp(12, "com.c", "http://apks.lan/c.apk", null);
        assertEquals(0, installer.enqueueConfigApps(device).getQueued());
        assertEquals(1, commands.inserted.size());
        AgentCommand c = commands.inserted.get(0);
        assertEquals("failed", c.getStatus());
        assertTrue(c.getDetail(), c.getDetail().contains("no sha256 for http://apks.lan/c.apk"));
        assertTrue(c.getDetail(), c.getDetail().contains(InstallIntegrity.ADD_HASH));
        assertEquals(c.getCreatedAt(), c.getCompletedAt());
        assertTrue(dao.savedHashes.isEmpty());
    }

    @Test
    public void bundlePartsKeepTheirHashesAndMissingOnesAreFilled() throws Exception {
        Application a = configApp(14, "com.e", null, null);
        a.setParts("[{\"url\":\"http://mdm.lan:8080/files/base.apk\",\"sha256\":\"" + OTHER_HEX + "\"},"
                + "{\"url\":\"http://mdm.lan:8080/files/split.apk\"}]");
        assertEquals(1, installer.enqueueConfigApps(device).getQueued());
        JsonNode parts = payload(0).get("parts");
        assertEquals(OTHER_HEX, parts.get(0).get("sha256").asText());
        assertEquals(HEX, parts.get(1).get("sha256").asText());
        assertEquals(1, resolver.asked.size());
        assertTrue(dao.savedHashes.isEmpty());
    }

    // --- an APK per CPU ------------------------------------------------------------------------------------------

    private static final String ARM64 = "http://mdm.lan:8080/files/p-arm64.apk";
    private static final String ARMEABI = "http://mdm.lan:8080/files/p-armeabi.apk";
    private static final String UNIVERSAL = "http://mdm.lan:8080/files/p.apk";

    /** A version with a universal APK (or none) and the given per-CPU APKs, on a device reporting these ABIs. */
    private void perCpuApp(String universal, String arm64, String armeabi, String... abis) throws Exception {
        Application a = configApp(30, "com.p", universal, null);
        a.setSplit(true);
        a.setUrlArm64(arm64);
        a.setUrlArmeabi(armeabi);
        commands.telemetry = abis.length == 0 ? null
                : "{\"hardware\":{\"abis\":" + M.writeValueAsString(abis) + "}}";
    }

    private String sentUrl() throws Exception {
        assertEquals(1, installer.enqueueConfigApps(device).getQueued());
        return payload(0).get("url").asText();
    }

    @Test
    public void aThirtyTwoBitPhoneGetsTheArmeabiApk() throws Exception {
        perCpuApp(null, ARM64, ARMEABI, "armeabi-v7a", "armeabi");
        assertEquals(ARMEABI, sentUrl());
    }

    @Test
    public void aSixtyFourBitPhoneGetsTheArm64Apk() throws Exception {
        perCpuApp(null, ARM64, ARMEABI, "arm64-v8a", "armeabi-v7a", "armeabi");
        assertEquals(ARM64, sentUrl());
    }

    /** The device's first ABI with an APK wins: a 64-bit phone runs the 32-bit APK when that is the only one. */
    @Test
    public void theFirstOfTheDevicesAbisWithAnApkIsSent() throws Exception {
        perCpuApp(null, null, ARMEABI, "arm64-v8a", "armeabi-v7a", "armeabi");
        assertEquals(ARMEABI, sentUrl());
    }

    @Test
    public void theApkForTheCpuIsSentOverTheUniversalApk() throws Exception {
        perCpuApp(UNIVERSAL, ARM64, ARMEABI, "armeabi-v7a", "armeabi");
        assertEquals(ARMEABI, sentUrl());
    }

    /** A bundle installs its parts, whatever per-CPU APKs its row also names. */
    @Test
    public void aBundleSendsItsPartsNotAPerCpuApk() throws Exception {
        perCpuApp(null, ARM64, null, "armeabi-v7a", "armeabi");
        dao.apps.get(0).setParts("[{\"url\":\"http://mdm.lan:8080/files/base.apk\"}]");
        assertEquals(1, installer.enqueueConfigApps(device).getQueued());
        assertEquals("http://mdm.lan:8080/files/base.apk", payload(0).get("parts").get(0).get("url").asText());
        assertNull(payload(0).get("url"));
    }

    @Test
    public void withNoApkForTheCpuTheUniversalApkIsSent() throws Exception {
        perCpuApp(UNIVERSAL, ARM64, null, "armeabi-v7a", "armeabi");
        assertEquals(UNIVERSAL, sentUrl());
    }

    /** A per-CPU APK hosted elsewhere has no SHA-256 to check, so the universal APK, with a stored one, is sent. */
    @Test
    public void anUnverifiablePerCpuApkFallsBackToTheUniversalApk() throws Exception {
        perCpuApp("https://cdn.example/p.apk", "https://cdn.example/p-arm64.apk", null, "arm64-v8a", "armeabi-v7a");
        dao.versions.get(30).setApkHash(APK_HASH);
        assertEquals("https://cdn.example/p.apk", sentUrl());
        assertEquals(HEX, payload(0).get("sha256").asText());
    }

    @Test
    public void withTheCpuUnknownTheUniversalApkIsSent() throws Exception {
        perCpuApp(UNIVERSAL, ARM64, ARMEABI);
        assertEquals(UNIVERSAL, sentUrl());
    }

    @Test
    public void withNoApkForTheCpuAndNoUniversalApkTheInstallFails() throws Exception {
        perCpuApp(null, ARM64, null, "armeabi-v7a", "armeabi");
        assertNotSent("upload a universal APK or one for armeabi-v7a");
    }

    /** Only ARM CPUs can have an APK of their own, so another CPU is told to upload a universal APK only. */
    @Test
    public void anotherCpuIsToldToUploadAUniversalApk() throws Exception {
        perCpuApp(null, ARM64, ARMEABI, "x86_64", "x86");
        assertNotSent(
                "no APK for the device's CPU (x86_64): upload a universal APK, then run Install configuration apps");
    }

    @Test
    public void withTheCpuUnknownAndNoUniversalApkTheInstallFails() throws Exception {
        perCpuApp(null, ARM64, ARMEABI);
        assertNotSent("the device hasn't reported its CPU yet: upload a universal APK");
    }

    private void assertNotSent(String detail) throws Exception {
        ConfigAppInstaller.Queued result = installer.enqueueConfigApps(device);
        assertEquals(0, result.getQueued());
        assertEquals(1, result.getFailed());
        AgentCommand c = commands.inserted.get(0);
        assertEquals("failed", c.getStatus());
        assertTrue(c.getDetail(), c.getDetail().contains(detail));
        assertEquals("com.p", payload(0).get("packageName").asText());
        assertTrue(resolver.asked.isEmpty());
    }

    /** One app that can't be queued doesn't stop the rest, and the answer says how many weren't. */
    @Test
    public void anAppThatFailsToQueueIsCountedAndTheRestAreQueued() throws Exception {
        configApp(20, "com.f", "http://mdm.lan:8080/files/f.apk", null);
        configApp(21, "com.g", "http://mdm.lan:8080/files/g.apk", null);
        configApp(22, "com.h", "http://mdm.lan:8080/files/h.apk", null);
        dao.failingVersion = 21;
        ConfigAppInstaller.Queued result = installer.enqueueConfigApps(device);
        assertEquals(2, result.getQueued());
        assertEquals(1, result.getFailed());
        assertEquals(2, commands.inserted.size());
        assertEquals("com.h", payload(1).get("packageName").asText());
    }

    /** An app recorded as failed (no SHA-256) is not queued either: it counts with the failed ones. */
    @Test
    public void anAppRecordedAsFailedCountsAsNotQueued() throws Exception {
        configApp(23, "com.i", "http://apks.lan/i.apk", null);
        configApp(24, "com.j", "http://mdm.lan:8080/files/j.apk", null);
        ConfigAppInstaller.Queued result = installer.enqueueConfigApps(device);
        assertEquals(1, result.getQueued());
        assertEquals(1, result.getFailed());
    }

    /** A queued app replaces an install of it still open on the device; one recorded as failed is a row beside it. */
    @Test
    public void aQueuedAppReplacesTheOpenInstallOfIt() throws Exception {
        configApp(25, "com.k", "http://apks.lan/k.apk", null);
        configApp(26, "com.l", "http://mdm.lan:8080/files/l.apk", null);
        installer.enqueueConfigApps(device);
        assertEquals(2, commands.inserted.size());
        assertEquals(1, commands.newest.size());
        assertEquals("pending", commands.newest.get(0).getStatus());
        assertEquals("com.l", M.readTree(commands.newest.get(0).getPayload()).get("packageName").asText());
    }
}
