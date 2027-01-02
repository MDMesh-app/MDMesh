/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */

package com.hmdm.rest.resource;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.inject.Guice;
import com.hmdm.event.EventService;
import com.hmdm.notification.PushService;
import com.hmdm.persistence.ApplicationDAO;
import com.hmdm.persistence.ApplicationSettingDAO;
import com.hmdm.persistence.ApplicationVersionPackageMismatchException;
import com.hmdm.persistence.CommonDAO;
import com.hmdm.persistence.ConfigurationDAO;
import com.hmdm.persistence.ConfigurationFileDAO;
import com.hmdm.persistence.CustomerDAO;
import com.hmdm.persistence.DeviceDAO;
import com.hmdm.persistence.DuplicateApplicationException;
import com.hmdm.persistence.GroupDAO;
import com.hmdm.persistence.IconDAO;
import com.hmdm.persistence.RolloutDAO;
import com.hmdm.persistence.UnsecureDAO;
import com.hmdm.persistence.UploadedFileDAO;
import com.hmdm.persistence.UserDAO;
import com.hmdm.persistence.ValidationException;
import com.hmdm.persistence.domain.Application;
import com.hmdm.persistence.domain.ApplicationType;
import com.hmdm.persistence.domain.ApplicationVersion;
import com.hmdm.persistence.domain.Configuration;
import com.hmdm.persistence.domain.Customer;
import com.hmdm.persistence.domain.Group;
import com.hmdm.persistence.domain.Icon;
import com.hmdm.persistence.domain.Settings;
import com.hmdm.persistence.domain.UploadedFile;
import com.hmdm.persistence.domain.User;
import com.hmdm.persistence.domain.UserRole;
import com.hmdm.persistence.mapper.ApplicationMapper;
import com.hmdm.persistence.mapper.ConfigurationMapper;
import com.hmdm.persistence.mapper.DeviceMapper;
import com.hmdm.persistence.mapper.IconMapper;
import com.hmdm.persistence.mapper.UserMapper;
import com.hmdm.rest.json.APKFileDetails;
import com.hmdm.rest.json.Response;
import com.hmdm.rest.resource.support.KioskBackgroundImageAssets;
import com.hmdm.security.LoginThrottle;
import com.hmdm.security.SecurityContext;
import com.hmdm.testsupport.Fakes;
import com.hmdm.testsupport.Fakes.FakeMapper;
import com.hmdm.util.APKFileAnalyzer;
import com.hmdm.util.FileUtil;
import com.hmdm.util.InstallIntegrity;
import com.hmdm.util.PasswordUtil;
import org.junit.After;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Verifies RC2 Slice 2 write-boundary validation at the DAO and REST resource layers:
 * applications, web apps, configurations (including image rollback), users, groups, icons, and rollouts.
 */
public class WriteBoundaryValidationTest {

    private static final String HEX_64 = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @After
    public void tearDown() {
        SecurityContext.release();
    }

    private static String repeat(char c, int count) {
        StringBuilder sb = new StringBuilder(count);
        for (int i = 0; i < count; i++) {
            sb.append(c);
        }
        return sb.toString();
    }

    // ---- ApplicationDAO & ApplicationResource ------------------------------------------------------------------

    @Test
    public void insertApplicationKeepsBlankVersionFallbackAndRejectsInvalidFields() {
        SecurityContext.init(Fakes.user(5, 1, "edit_applications", "edit_application_versions"));
        FakeMapper<ApplicationMapper> mapper = new FakeMapper<>(ApplicationMapper.class)
                .answer("findByPackageId", a -> Collections.emptyList())
                .answer("insertApplication", a -> {
                    ((Application) a[0]).setId(10);
                    return 1;
                });
        ApplicationDAO dao = new ApplicationDAO(mapper.mapper, null, "files", "https://mdm.example.com", "", null);
        ApplicationResource resource = new ApplicationResource(dao, null, null, null, tmp.getRoot().getAbsolutePath());

        // Blank version falls back to String.valueOf(versionCode) ("Use a link" flow).
        Application linkApp = new Application();
        linkApp.setName("Link App");
        linkApp.setPkg("com.example.link");
        linkApp.setVersion("");
        linkApp.setVersionCode(42);
        linkApp.setUrl("https://cdn.example.com/app.apk");
        assertEquals(Response.ResponseStatus.OK, resource.updateApplication(linkApp).getStatus());
        assertEquals("42", linkApp.getVersion());
        assertEquals(ApplicationType.app, linkApp.getType());

        // System app allows single-segment "android" framework package.
        Application sys = new Application();
        sys.setName("Android System");
        sys.setPkg("android");
        sys.setSystem(true);
        sys.setVersion("14");
        assertEquals(Response.ResponseStatus.OK, resource.updateApplication(sys).getStatus());

        // Non-system "android" is refused.
        Application nonSys = new Application();
        nonSys.setName("Bad");
        nonSys.setPkg("android");
        nonSys.setSystem(false);
        assertEquals("error.application.pkg.invalid", resource.updateApplication(nonSys).getMessage());

        // Dangerous URL scheme is refused.
        Application xss = new Application();
        xss.setName("Bad URL");
        xss.setPkg("com.example.xss");
        xss.setUrl("javascript:alert(1)");
        assertEquals("error.application.url.invalid", resource.updateApplication(xss).getMessage());

        // Over-long version (> 50) and control chars in version are refused.
        Application longVer = new Application();
        longVer.setName("Long Ver");
        longVer.setPkg("com.example.longver");
        longVer.setVersion(repeat('1', 51));
        assertEquals("error.application.version.tooLong", resource.updateApplication(longVer).getMessage());

        Application ctrlVer = new Application();
        ctrlVer.setName("Ctrl Ver");
        ctrlVer.setPkg("com.example.ctrlver");
        ctrlVer.setVersion("1.0\n2.0");
        assertEquals("error.application.version.invalid", resource.updateApplication(ctrlVer).getMessage());
    }

    @Test
    public void insertApplicationRunsValidationAfterApkAnalysis() throws Exception {
        SecurityContext.init(Fakes.user(5, 1, "edit_applications"));
        File filesRoot = tmp.newFolder("files");
        Customer customer = new Customer();
        customer.setId(1);
        customer.setFilesDir("cust1");
        File tmpApk = FileUtil.createUploadFile(customer, "upload.apk");
        Files.write(tmpApk.toPath(), new byte[]{1, 2, 3});

        CustomerDAO customerDAO = new CustomerDAO(null, null, null, null, null, null, null, "unused", 0, null) {
            @Override public Customer findById(int id) {
                return customer;
            }
        };
        APKFileAnalyzer analyzer = new APKFileAnalyzer("unused") {
            @Override public APKFileDetails analyzeFile(String filePath) {
                APKFileDetails d = new APKFileDetails();
                d.setPkg("com.analyzed.apk");
                d.setVersion("2.0.1");
                return d;
            }
        };
        FakeMapper<ApplicationMapper> mapper = new FakeMapper<>(ApplicationMapper.class)
                .answer("findByPackageId", a -> Collections.emptyList())
                .answer("insertApplication", a -> {
                    ((Application) a[0]).setId(77);
                    return 1;
                });
        ApplicationDAO dao = new ApplicationDAO(
                mapper.mapper, customerDAO, filesRoot.getAbsolutePath(), "https://mdm.example.com", "", analyzer);

        try {
            // Request leaves pkg and version null — APK analysis populates them BEFORE validation runs.
            Application app = new Application();
            app.setName("Uploaded App");
            app.setFilePath(tmpApk.getAbsolutePath());
            int id = dao.insertApplication(app);
            assertEquals(77, id);
            assertEquals("com.analyzed.apk", app.getPkg());
            assertEquals("2.0.1", app.getVersion());
        } finally {
            tmpApk.delete();
        }
    }

    @Test
    public void duplicateAppGuardIsTenantScopedAndAllowsMasterOverride() {
        SecurityContext.init(Fakes.user(5, 2, "edit_applications"));
        Application masterApp = new Application();
        masterApp.setId(1);
        masterApp.setCustomerId(1);
        masterApp.setPkg("com.example.shared");

        Application ownApp = new Application();
        ownApp.setId(2);
        ownApp.setCustomerId(2);
        ownApp.setPkg("com.example.own");

        FakeMapper<ApplicationMapper> mapper = new FakeMapper<>(ApplicationMapper.class)
                .answer("findByPackageId", a -> {
                    String pkg = (String) a[1];
                    if ("com.example.shared".equals(pkg)) return Collections.singletonList(masterApp);
                    if ("com.example.own".equals(pkg)) return Collections.singletonList(ownApp);
                    return Collections.emptyList();
                })
                .answer("insertApplication", a -> {
                    ((Application) a[0]).setId(50);
                    return 1;
                });
        ApplicationDAO dao = new ApplicationDAO(mapper.mapper, null, "files", "https://mdm.example.com", "", null);

        // Tenant 2 may override master (customer 1) app with the same pkg.
        Application override = new Application();
        override.setName("Tenant Override");
        override.setPkg("com.example.shared");
        override.setVersion("1.0");
        assertEquals(50, dao.insertApplication(override));

        // Tenant 2 cannot insert a second app with its own existing pkg.
        Application dup = new Application();
        dup.setName("Duplicate");
        dup.setPkg("com.example.own");
        dup.setVersion("1.0");
        try {
            dao.insertApplication(dup);
            fail("expected DuplicateApplicationException");
        } catch (DuplicateApplicationException expected) {
            // ok
        }
    }

    @Test
    public void webApplicationSetsTypeAndValidatesNameAndUrl() {
        SecurityContext.init(Fakes.user(5, 1, "edit_applications"));
        FakeMapper<ApplicationMapper> mapper = new FakeMapper<>(ApplicationMapper.class)
                .answer("countByPackageId", a -> 0L)
                .answer("insertApplication", a -> {
                    ((Application) a[0]).setId(20);
                    return 1;
                })
                .answer("findById", a -> {
                    Application existing = new Application();
                    existing.setId((Integer) a[0]);
                    existing.setCustomerId(1);
                    existing.setPkg("abc123sha1");
                    existing.setType(ApplicationType.web);
                    return existing;
                });
        ApplicationDAO dao = new ApplicationDAO(mapper.mapper, null, "files", "https://mdm.example.com", "", null);
        ApplicationResource resource = new ApplicationResource(dao, null, null, null, tmp.getRoot().getAbsolutePath());

        Application valid = new Application();
        valid.setName("Portal");
        valid.setUrl("https://portal.example.com");
        assertEquals(Response.ResponseStatus.OK, resource.updateWebApplication(valid).getStatus());
        assertEquals(ApplicationType.web, valid.getType());

        Application blankName = new Application();
        blankName.setName("   ");
        blankName.setUrl("https://portal.example.com");
        assertEquals("error.application.name.empty", resource.updateWebApplication(blankName).getMessage());

        Application badUrl = new Application();
        badUrl.setName("Bad");
        badUrl.setUrl("javascript:alert(1)");
        assertEquals("error.application.url.invalid", resource.updateWebApplication(badUrl).getMessage());

        Application editBadUrl = new Application();
        editBadUrl.setId(20);
        editBadUrl.setName("Portal");
        editBadUrl.setUrl("ftp://portal.example.com");
        assertEquals("error.application.url.invalid", resource.updateWebApplication(editBadUrl).getMessage());
    }

    @Test
    public void updateApplicationPreservesUnchangedLegacyPkgAndValidatesChangedPkg() {
        SecurityContext.init(Fakes.user(5, 1, "edit_applications"));
        Application stored = new Application();
        stored.setId(100);
        stored.setCustomerId(1);
        stored.setPkg("legacy_single_segment");
        stored.setName("Legacy");
        stored.setType(ApplicationType.app);

        FakeMapper<ApplicationMapper> mapper = new FakeMapper<>(ApplicationMapper.class)
                .answer("findById", a -> stored);
        ApplicationDAO dao = new ApplicationDAO(mapper.mapper, null, "files", "https://mdm.example.com", "", null);

        Application samePkg = new Application();
        samePkg.setId(100);
        samePkg.setName("Legacy Renamed");
        samePkg.setPkg("legacy_single_segment");
        dao.updateApplication(samePkg);
        assertEquals(1, mapper.callsTo("updateApplication").size());

        Application changedBadPkg = new Application();
        changedBadPkg.setId(100);
        changedBadPkg.setName("Legacy");
        changedBadPkg.setPkg("still_invalid");
        try {
            dao.updateApplication(changedBadPkg);
            fail("expected ValidationException");
        } catch (ValidationException e) {
            assertEquals("error.application.pkg.invalid", e.getErrorKey());
        }
    }

    @Test
    public void applicationVersionRejectsInvalidUrlAndVersion() {
        SecurityContext.init(Fakes.user(5, 1, "edit_application_versions"));
        Application storedApp = new Application();
        storedApp.setId(10);
        storedApp.setCustomerId(1);
        storedApp.setPkg("com.example.app");
        storedApp.setLatestVersion(100);

        ApplicationVersion storedVer = new ApplicationVersion();
        storedVer.setId(100);
        storedVer.setApplicationId(10);
        storedVer.setVersion("1.0");

        FakeMapper<ApplicationMapper> mapper = new FakeMapper<>(ApplicationMapper.class)
                .answer("findById", a -> storedApp)
                .answer("findVersionById", a -> storedVer);
        ApplicationDAO dao = new ApplicationDAO(mapper.mapper, null, "files", "https://mdm.example.com", "", null);
        ApplicationResource resource = new ApplicationResource(dao, null, null, null, tmp.getRoot().getAbsolutePath());

        ApplicationVersion badUrl = new ApplicationVersion();
        badUrl.setApplicationId(10);
        badUrl.setVersion("2.0");
        badUrl.setUrl("javascript:alert(1)");
        assertEquals("error.application.url.invalid", resource.updateApplicationVersion(badUrl).getMessage());

        ApplicationVersion badEditVer = new ApplicationVersion();
        badEditVer.setId(100);
        badEditVer.setApplicationId(10);
        badEditVer.setVersion(repeat('9', 51));
        assertEquals("error.application.version.tooLong", resource.updateApplicationVersion(badEditVer).getMessage());
        assertTrue(mapper.callsStartingWith("insert", "update").isEmpty());
    }

    @Test
    public void applicationVersionPersistsSha256AndPartsAndRefusesInvalidAtDaoBoundary() {
        SecurityContext.init(Fakes.user(5, 1, "edit_application_versions"));
        Application storedApp = new Application();
        storedApp.setId(10);
        storedApp.setCustomerId(1);
        storedApp.setPkg("com.example.app");
        storedApp.setLatestVersion(100);

        ApplicationVersion storedVer = new ApplicationVersion();
        storedVer.setId(100);
        storedVer.setApplicationId(10);
        storedVer.setVersion("1.0");
        storedVer.setUrl("https://cdn.example.com/v1.apk");
        storedVer.setApkHash(InstallIntegrity.toApkHash(HEX_64));

        List<ApplicationVersion> inserted = new ArrayList<>();
        List<ApplicationVersion> updated = new ArrayList<>();
        FakeMapper<ApplicationMapper> mapper = new FakeMapper<>(ApplicationMapper.class)
                .answer("findById", a -> storedApp)
                .answer("findVersionById", a -> Integer.valueOf(100).equals(a[0]) ? storedVer
                        : (inserted.isEmpty() ? null : inserted.get(inserted.size() - 1)))
                .answer("insertApplicationVersion", a -> {
                    ApplicationVersion v = (ApplicationVersion) a[0];
                    v.setId(101);
                    inserted.add(v);
                    return 101;
                })
                .answer("updateApplicationVersion", a -> {
                    updated.add((ApplicationVersion) a[0]);
                    return null;
                });
        ApplicationDAO dao = new ApplicationDAO(mapper.mapper, null, "files", "https://mdm.example.com", "", null);
        ApplicationResource resource = new ApplicationResource(dao, null, null, null, tmp.getRoot().getAbsolutePath());

        // Null body refused at both resource and DAO boundaries.
        assertEquals("error.params.invalid", resource.updateApplicationVersion(null).getMessage());
        try {
            dao.insertApplicationVersion(null);
            fail("expected ValidationException");
        } catch (ValidationException e) {
            assertEquals("error.params.invalid", e.getErrorKey());
        }
        try {
            dao.updateApplicationVersion(null);
            fail("expected ValidationException");
        } catch (ValidationException e) {
            assertEquals("error.params.invalid", e.getErrorKey());
        }

        // Invalid sha256 (43-char truncated hex) refused at DAO boundary on insert & update.
        ApplicationVersion badShaCreate = new ApplicationVersion();
        badShaCreate.setApplicationId(10);
        badShaCreate.setVersion("2.0");
        badShaCreate.setUrl("https://cdn.example.com/v2.apk");
        badShaCreate.setSha256(HEX_64.substring(0, 43));
        try {
            dao.insertApplicationVersion(badShaCreate);
            fail("expected ValidationException");
        } catch (ValidationException e) {
            assertEquals("error.application.sha256.invalid", e.getErrorKey());
        }
        assertEquals("error.application.sha256.invalid", resource.updateApplicationVersion(badShaCreate).getMessage());

        ApplicationVersion badShaEdit = new ApplicationVersion();
        badShaEdit.setId(100);
        badShaEdit.setApplicationId(10);
        badShaEdit.setVersion("1.0");
        badShaEdit.setSha256("not-a-sha256");
        try {
            dao.updateApplicationVersion(badShaEdit);
            fail("expected ValidationException");
        } catch (ValidationException e) {
            assertEquals("error.application.sha256.invalid", e.getErrorKey());
        }

        // Invalid parts JSON / URL / part sha256 refused at DAO boundary.
        ApplicationVersion badPartsJson = new ApplicationVersion();
        badPartsJson.setApplicationId(10);
        badPartsJson.setVersion("2.0");
        badPartsJson.setParts("not-json");
        assertEquals("error.params.invalid", resource.updateApplicationVersion(badPartsJson).getMessage());

        ApplicationVersion badPartsUrl = new ApplicationVersion();
        badPartsUrl.setApplicationId(10);
        badPartsUrl.setVersion("2.0");
        badPartsUrl.setParts("[{\"url\":\"javascript:alert(1)\"}]");
        assertEquals("error.application.url.invalid", resource.updateApplicationVersion(badPartsUrl).getMessage());

        ApplicationVersion badPartsSha = new ApplicationVersion();
        badPartsSha.setId(100);
        badPartsSha.setApplicationId(10);
        badPartsSha.setVersion("1.0");
        badPartsSha.setParts("[{\"url\":\"https://cdn.example.com/base.apk\",\"sha256\":\"short\"}]");
        assertEquals("error.application.sha256.invalid", resource.updateApplicationVersion(badPartsSha).getMessage());
        assertTrue(inserted.isEmpty());
        assertTrue(updated.isEmpty());

        // Valid create with sha256 + parts persists converted apkHash and parts.
        String validParts = "[{\"url\":\"https://cdn.example.com/base.apk\",\"sha256\":\"" + HEX_64 + "\",\"name\":\"base.apk\"}]";
        ApplicationVersion create = new ApplicationVersion();
        create.setApplicationId(10);
        create.setVersion("2.0");
        create.setUrl("https://cdn.example.com/v2.apk");
        create.setSha256(HEX_64);
        create.setParts(validParts);
        assertEquals(Response.ResponseStatus.OK, resource.updateApplicationVersion(create).getStatus());
        assertEquals(1, inserted.size());
        assertEquals(InstallIntegrity.toApkHash(HEX_64), inserted.get(0).getApkHash());
        assertEquals(validParts, inserted.get(0).getParts());

        // Valid update changing URL + providing new sha256 + updated parts persists both.
        String otherHex = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
        String updatedParts = "[{\"url\":\"https://cdn.example.com/base-v2.apk\",\"sha256\":\"" + otherHex + "\"}]";
        ApplicationVersion editWithSha = new ApplicationVersion();
        editWithSha.setId(100);
        editWithSha.setApplicationId(10);
        editWithSha.setVersion("1.1");
        editWithSha.setUrl("https://cdn.example.com/v1.1.apk");
        editWithSha.setSha256(otherHex);
        editWithSha.setParts(updatedParts);
        assertEquals(Response.ResponseStatus.OK, resource.updateApplicationVersion(editWithSha).getStatus());
        assertEquals(1, updated.size());
        assertEquals(InstallIntegrity.toApkHash(otherHex), updated.get(0).getApkHash());
        assertEquals(updatedParts, updated.get(0).getParts());

        // Valid update changing URL without sha256 clears stale apkHash.
        ApplicationVersion editUrlOnly = new ApplicationVersion();
        editUrlOnly.setId(100);
        editUrlOnly.setApplicationId(10);
        editUrlOnly.setVersion("1.2");
        editUrlOnly.setUrl("https://cdn.example.com/v1.2.apk");
        assertEquals(Response.ResponseStatus.OK, resource.updateApplicationVersion(editUrlOnly).getStatus());
        assertEquals(2, updated.size());
        assertNull(updated.get(1).getApkHash());
    }

    @Test
    public void updateApplicationVersionPreservesPartsWhenOmittedAndClearsWhenExplicit() throws Exception {
        SecurityContext.init(Fakes.user(5, 1, "edit_application_versions"));
        ObjectMapper json = new ObjectMapper();
        String existingParts = "[{\"url\":\"https://cdn.example.com/base.apk\",\"sha256\":\"" + HEX_64 + "\"}]";

        Application storedApp = new Application();
        storedApp.setId(10);
        storedApp.setCustomerId(1);
        storedApp.setPkg("com.example.split");
        storedApp.setLatestVersion(100);

        ApplicationVersion storedVer = new ApplicationVersion();
        storedVer.setId(100);
        storedVer.setApplicationId(10);
        storedVer.setVersion("1.0");
        storedVer.setUrl("https://cdn.example.com/base.apk");
        storedVer.setParts(existingParts);

        List<ApplicationVersion> updated = new ArrayList<>();
        FakeMapper<ApplicationMapper> mapper = new FakeMapper<>(ApplicationMapper.class)
                .answer("findById", a -> storedApp)
                .answer("findVersionById", a -> storedVer)
                .answer("updateApplicationVersion", a -> { updated.add((ApplicationVersion) a[0]); return null; });
        ApplicationDAO dao = new ApplicationDAO(mapper.mapper, null, "unused", "https://mdm.example.com", "", null);
        ApplicationResource resource = new ApplicationResource(dao, null, null, null, tmp.getRoot().getAbsolutePath());

        // Omitting parts in JSON preserves stored split-bundle parts.
        ApplicationVersion omitted = json.readValue(
                "{\"id\":100,\"applicationId\":10,\"version\":\"1.1\",\"url\":\"https://cdn.example.com/base.apk\"}",
                ApplicationVersion.class);
        assertEquals(Response.ResponseStatus.OK, resource.updateApplicationVersion(omitted).getStatus());
        assertEquals(1, updated.size());
        assertEquals(existingParts, updated.get(0).getParts());

        // Explicit null clears stored parts.
        ApplicationVersion clearedNull = json.readValue(
                "{\"id\":100,\"applicationId\":10,\"version\":\"1.2\",\"url\":\"https://cdn.example.com/base.apk\",\"parts\":null}",
                ApplicationVersion.class);
        assertEquals(Response.ResponseStatus.OK, resource.updateApplicationVersion(clearedNull).getStatus());
        assertEquals(2, updated.size());
        assertNull(updated.get(1).getParts());

        // Explicit blank string clears stored parts to null.
        ApplicationVersion clearedEmpty = json.readValue(
                "{\"id\":100,\"applicationId\":10,\"version\":\"1.3\",\"url\":\"https://cdn.example.com/base.apk\",\"parts\":\"\"}",
                ApplicationVersion.class);
        assertEquals(Response.ResponseStatus.OK, resource.updateApplicationVersion(clearedEmpty).getStatus());
        assertEquals(3, updated.size());
        assertNull(updated.get(2).getParts());
    }

    @Test
    public void insertApplicationRejectsInvalidPartsBeforeMovingOrDeletingFiles() throws Exception {
        SecurityContext.init(Fakes.user(5, 1, "edit_applications"));
        File filesRoot = tmp.newFolder("app-parts-files");
        Customer customer = new Customer();
        customer.setId(1);
        customer.setFilesDir("cust1");
        CustomerDAO customerDAO = new CustomerDAO(null, null, null, null, null, null, null, "unused", 0, null) {
            @Override public Customer findById(int id) {
                return customer;
            }
        };

        File servedDir = new File(filesRoot, "cust1");
        assertTrue(servedDir.mkdirs());
        File existingServed = new File(servedDir, "bundle.apk");
        byte[] originalServedBytes = new byte[]{9, 8, 7};
        Files.write(existingServed.toPath(), originalServedBytes);

        File uploadedTemp = FileUtil.createUploadFile(customer, "bundle.apk");
        Files.write(uploadedTemp.toPath(), new byte[]{1, 2, 3});

        FakeMapper<ApplicationMapper> mapper = new FakeMapper<>(ApplicationMapper.class);
        ApplicationDAO dao = new ApplicationDAO(
                mapper.mapper, customerDAO, filesRoot.getAbsolutePath(), "https://mdm.example.com", "", null);

        try {
            Application app = new Application();
            app.setName("Split App");
            app.setPkg("com.example.split");
            app.setVersion("1.0");
            app.setFilePath(uploadedTemp.getAbsolutePath());
            app.setParts("not-valid-json");

            try {
                dao.insertApplication(app);
                fail("expected ValidationException for invalid parts");
            } catch (ValidationException e) {
                assertEquals("error.params.invalid", e.getErrorKey());
            }

            assertTrue("temp upload must remain untouched when parts validation fails", uploadedTemp.exists());
            assertTrue("colliding served file must not be deleted", existingServed.exists());
            assertEquals(3, Files.readAllBytes(existingServed.toPath()).length);
            assertEquals(9, Files.readAllBytes(existingServed.toPath())[0]);
            assertTrue("application must not be inserted", mapper.callsTo("insertApplication").isEmpty());
        } finally {
            uploadedTemp.delete();
        }
    }

    @Test
    public void insertApplicationVersionRefusesApkPackageMismatchAndPropagatesVersionCode() throws Exception {
        SecurityContext.init(Fakes.user(5, 1, "edit_application_versions"));
        File filesRoot = tmp.newFolder("ver-files");
        Customer customer = new Customer();
        customer.setId(1);
        customer.setFilesDir("cust1");
        CustomerDAO customerDAO = new CustomerDAO(null, null, null, null, null, null, null, "unused", 0, null) {
            @Override public Customer findById(int id) {
                return customer;
            }
        };

        Application storedApp = new Application();
        storedApp.setId(10);
        storedApp.setCustomerId(1);
        storedApp.setPkg("com.example.expected");
        storedApp.setLatestVersion(100);

        List<ApplicationVersion> inserted = new ArrayList<>();
        FakeMapper<ApplicationMapper> mapper = new FakeMapper<>(ApplicationMapper.class)
                .answer("findById", a -> storedApp)
                .answer("findVersionById", a -> inserted.isEmpty() ? null : inserted.get(inserted.size() - 1))
                .answer("insertApplicationVersion", a -> {
                    ApplicationVersion v = (ApplicationVersion) a[0];
                    v.setId(201);
                    inserted.add(v);
                    return 201;
                });

        File mismatchApk = FileUtil.createUploadFile(customer, "wrong.apk");
        File matchingApk = FileUtil.createUploadFile(customer, "right.apk");
        Files.write(mismatchApk.toPath(), new byte[]{1, 2, 3});
        Files.write(matchingApk.toPath(), new byte[]{4, 5, 6});

        APKFileAnalyzer analyzer = new APKFileAnalyzer("unused") {
            @Override public APKFileDetails analyzeFile(String filePath) {
                APKFileDetails d = new APKFileDetails();
                if (filePath.equals(mismatchApk.getAbsolutePath())) {
                    d.setPkg("com.example.other");
                    d.setVersion("2.0");
                    d.setVersionCode(20);
                } else {
                    d.setPkg("com.example.expected");
                    d.setVersion("2.1");
                    d.setVersionCode(21);
                }
                return d;
            }
        };
        ApplicationDAO dao = new ApplicationDAO(
                mapper.mapper, customerDAO, filesRoot.getAbsolutePath(), "https://mdm.example.com", "", analyzer);
        ApplicationResource resource = new ApplicationResource(dao, null, null, null, tmp.getRoot().getAbsolutePath());

        try {
            // Mismatched APK is refused at DAO boundary AND mapped to error.application.version.pkg.mismatch;
            // no file is moved into filesRoot.
            ApplicationVersion wrong = new ApplicationVersion();
            wrong.setApplicationId(10);
            wrong.setFilePath(mismatchApk.getAbsolutePath());
            try {
                dao.insertApplicationVersion(wrong);
                fail("expected ApplicationVersionPackageMismatchException");
            } catch (ApplicationVersionPackageMismatchException e) {
                assertEquals("com.example.other", e.getActualPackageName());
                assertEquals("com.example.expected", e.getExpectedPackageName());
            }
            Response badRes = resource.updateApplicationVersion(wrong);
            assertEquals(Response.ResponseStatus.ERROR, badRes.getStatus());
            assertEquals("error.application.version.pkg.mismatch", badRes.getMessage());
            assertTrue(inserted.isEmpty());
            assertFalse("mismatched APK must not be moved into served files",
                    new File(new File(filesRoot, "cust1"), "wrong.apk").exists());

            // Matching APK succeeds and propagates versionCode when omitted (<= 0).
            ApplicationVersion right = new ApplicationVersion();
            right.setApplicationId(10);
            right.setFilePath(matchingApk.getAbsolutePath());
            Response okRes = resource.updateApplicationVersion(right);
            assertEquals(Response.ResponseStatus.OK, okRes.getStatus());
            assertEquals(1, inserted.size());
            assertEquals("2.1", inserted.get(0).getVersion());
            assertEquals(21, inserted.get(0).getVersionCode());
        } finally {
            mismatchApk.delete();
            matchingApk.delete();
        }
    }

    // ---- ConfigurationDAO & ConfigurationResource --------------------------------------------------------------

    @Test
    public void configurationValidationNormalizesQrPreservesLegacyQrAndRollsBackImageOnFailure() throws Exception {
        User cfgAdmin = Fakes.user(5, 1, "configurations", "add_config");
        cfgAdmin.setAllConfigAvailable(true);
        SecurityContext.init(cfgAdmin);

        File filesRoot = tmp.newFolder("cfg-files");
        File acctDir = new File(filesRoot, "acme");
        acctDir.mkdirs();
        byte[] png = Base64.getDecoder().decode(
                "iVBORw0KGgoAAAANSUhEUgAAAAIAAAACCAIAAAD91JpzAAAAEElEQVR4nGMQUDAAIgYIBQAKDgGBVjPu8wAAAABJRU5ErkJggg==");
        File sourceImg = new File(acctDir, "source.png");
        Files.write(sourceImg.toPath(), png);

        UploadedFile uploaded = new UploadedFile();
        uploaded.setId(42);
        uploaded.setCustomerId(1);
        uploaded.setFilePath("source.png");
        uploaded.setExternal(false);

        UploadedFileDAO uploadedFileDAO = new UploadedFileDAO(null, null, null, "unused") {
            @Override public UploadedFile getById(Integer id) { return Integer.valueOf(42).equals(id) ? uploaded : null; }
            @Override public UploadedFile insert(UploadedFile f) { f.setId(99); return f; }
        };
        CustomerDAO customerDAO = new CustomerDAO(null, null, null, null, null, null, null, "unused", 0, null) {
            @Override public Customer findById(int id) {
                Customer c = new Customer();
                c.setId(id);
                c.setFilesDir("acme");
                return c;
            }
        };
        KioskBackgroundImageAssets assets = new KioskBackgroundImageAssets(
                uploadedFileDAO, customerDAO, "https://mdm.example.com", filesRoot.getAbsolutePath());

        Map<Integer, Configuration> storedConfigs = new HashMap<>();
        Configuration legacy = new Configuration();
        legacy.setId(7);
        legacy.setCustomerId(1);
        legacy.setName("Legacy");
        legacy.setQrParameters("not-valid-json-legacy");
        storedConfigs.put(7, legacy);

        FakeMapper<ConfigurationMapper> cfgMapper = new FakeMapper<>(ConfigurationMapper.class)
                .answer("getConfigurationById", a -> storedConfigs.get((Integer) a[0]))
                .answer("getConfigurationByIdFull", a -> storedConfigs.get((Integer) a[0]))
                .answer("checkConfigurationAccess", a -> storedConfigs.get((Integer) a[2]))
                .answer("insertConfiguration", a -> {
                    Configuration c = (Configuration) a[0];
                    c.setId(8);
                    storedConfigs.put(8, c);
                    return 1;
                })
                .answer("updateConfiguration", a -> 1)
                .answer("getPlainConfigurationAppsOptimized", a -> Collections.emptyList());
        FakeMapper<ApplicationMapper> appMapper = new FakeMapper<>(ApplicationMapper.class);
        ApplicationSettingDAO appSettingDAO = new ApplicationSettingDAO(null) {
            @Override public List<com.hmdm.persistence.domain.ApplicationSetting> getApplicationSettingsByConfigurationId(int id) {
                return Collections.emptyList();
            }
        };
        ConfigurationFileDAO cfgFileDAO = new ConfigurationFileDAO(null, null, null) {
            @Override public List<com.hmdm.persistence.domain.ConfigurationFile> getConfigurationFiles(Integer id) {
                return Collections.emptyList();
            }
        };
        EventService events = new EventService(null) {
            @Override public void fireEvent(com.hmdm.event.Event event) { }
        };
        ConfigurationDAO dao = new ConfigurationDAO(
                cfgMapper.mapper, appMapper.mapper, appSettingDAO, cfgFileDAO,
                "https://mdm.example.com", filesRoot.getAbsolutePath(), events);
        ConfigurationResource resource = new ConfigurationResource(
                dao, null, new PushService(null, null, null, null, false), null, null,
                "https://mdm.example.com",
                Fakes.extensionPoints(Collections.emptySet(), Collections.emptySet()), assets);

        // 1. Invalid qrParameters returns error.configuration.qr.invalid AND undoes staged background image file.
        Configuration badQr = new Configuration();
        badQr.setName("With Image");
        badQr.setQrParameters("{{{broken");
        badQr.setBackgroundImageAction("replace");
        badQr.setBackgroundImageFileId(42);
        Response badQrResp = resource.updateConfiguration(badQr);
        assertEquals(Response.ResponseStatus.ERROR, badQrResp.getStatus());
        assertEquals("error.configuration.qr.invalid", badQrResp.getMessage());
        // Only source.png remains; staged kiosk-* copy was undone.
        String[] remaining = acctDir.list();
        assertNotNull(remaining);
        assertEquals(1, remaining.length);
        assertEquals("source.png", remaining[0]);

        // 2. Invalid wifiSecurityType and update windows return named keys.
        Configuration badWifi = new Configuration();
        badWifi.setName("Bad Wifi");
        badWifi.setWifiSecurityType("OPEN");
        assertEquals("error.configuration.wifi.security.invalid", resource.updateConfiguration(badWifi).getMessage());

        Configuration badTime = new Configuration();
        badTime.setName("Bad Time");
        badTime.setSystemUpdateFrom("25:00");
        assertEquals("error.configuration.updateTime.invalid", resource.updateConfiguration(badTime).getMessage());

        Configuration badAppTime = new Configuration();
        badAppTime.setName("Bad App Time");
        badAppTime.setAppUpdateTo("9:30");
        assertEquals("error.configuration.updateTime.invalid", resource.updateConfiguration(badAppTime).getMessage());

        // 3. Valid brace-less qrParameters, valid wifiSecurityType and HH:MM save cleanly and normalize qrParameters.
        Configuration ok = new Configuration();
        ok.setName("Valid");
        ok.setQrParameters("\"android.app.extra.PROVISIONING_SKIP_ENCRYPTION\": true,");
        ok.setWifiSecurityType("WPA");
        ok.setSystemUpdateFrom("02:00");
        ok.setSystemUpdateTo("04:30");
        ok.setAppUpdateFrom("01:00");
        ok.setAppUpdateTo("05:00");
        assertEquals(Response.ResponseStatus.OK, resource.updateConfiguration(ok).getStatus());
        assertEquals("{\"android.app.extra.PROVISIONING_SKIP_ENCRYPTION\":true}", ok.getQrParameters());

        // 4. Unchanged malformed legacy qrParameters on update is preserved.
        Configuration editLegacy = new Configuration();
        editLegacy.setId(7);
        editLegacy.setName("Legacy");
        editLegacy.setQrParameters("not-valid-json-legacy");
        assertEquals(Response.ResponseStatus.OK, resource.updateConfiguration(editLegacy).getStatus());
        assertEquals("not-valid-json-legacy", editLegacy.getQrParameters());
    }

    // ---- UserDAO & UserResource --------------------------------------------------------------------------------

    @Test
    public void userValidationEnforcesLengthsAndEmailWhilePreservingLegacyEmail() {
        UserRole orgAdminRole = new UserRole();
        orgAdminRole.setId(2);
        orgAdminRole.setSuperAdmin(false);
        UserRole userRole = new UserRole();
        userRole.setId(3);
        userRole.setSuperAdmin(false);

        String passwordMd5 = "5F4DCC3B5AA765D61D8327DEB882CF99";
        User admin = Fakes.user(10, 1, "users");
        orgAdminRole.setPermissions(admin.getUserRole().getPermissions());
        admin.setUserRole(orgAdminRole);
        admin.setPassword(PasswordUtil.getHashFromMd5(passwordMd5));
        admin.setAllDevicesAvailable(true);
        admin.setAllConfigAvailable(true);
        User existing = Fakes.user(11, 1);
        existing.setLogin("legacyop");
        existing.setName("Legacy Op");
        existing.setEmail("legacy-bad-email");
        existing.setUserRole(userRole);
        existing.setAllDevicesAvailable(true);
        existing.setAllConfigAvailable(true);

        Map<Integer, User> users = new HashMap<>();
        users.put(10, admin);
        users.put(11, existing);

        FakeMapper<UserMapper> userMapper = new FakeMapper<>(UserMapper.class)
                .answer("findById", a -> users.get((Integer) a[0]))
                .answer("findByIdForUpdate", a -> users.get((Integer) a[0]))
                .answer("findByLogin", a -> users.values().stream()
                        .filter(x -> a[0].equals(x.getLogin())).findFirst().orElse(null))
                .answer("findByEmail", a -> null)
                .answer("findAllUserRoles", a -> Arrays.asList(orgAdminRole, userRole))
                .answer("findRoleById", a -> Integer.valueOf(2).equals(a[0]) ? orgAdminRole : userRole);
        UserDAO userDAO = new UserDAO(userMapper.mapper, 2);
        UnsecureDAO unsecureDAO = new UnsecureDAO(null, userMapper.mapper, null, null, null, null, null, null,
                null, null, null, null, null, null, ".", 2, "com.hmdm.launcher");
        CommonDAO settingsDAO = new CommonDAO(null, null, null) {
            @Override public Settings getSettings() { return new Settings(); }
        };
        LoginThrottle throttle = new LoginThrottle("", false, "0123456789abcdef0123456789abcdef0123456789abcdef", "");
        UserResource resource = new UserResource(userDAO, settingsDAO, unsecureDAO, throttle);

        SecurityContext.init(admin);

        // Login > 30 rejected before insert.
        User longLogin = new User();
        longLogin.setLogin(repeat('a', 31));
        longLogin.setName("Valid");
        longLogin.setUserRole(userRole);
        longLogin.setNewPassword(passwordMd5);
        assertEquals("error.user.login.tooLong", resource.updateUser(longLogin, null).getMessage());

        // Name > 50 rejected.
        User longName = new User();
        longName.setLogin("validlogin");
        longName.setName(repeat('n', 51));
        longName.setUserRole(userRole);
        longName.setNewPassword(passwordMd5);
        assertEquals("error.user.name.tooLong", resource.updateUser(longName, null).getMessage());

        // Invalid email rejected on PUT /users and PUT /users/details.
        User badEmail = new User();
        badEmail.setLogin("validlogin");
        badEmail.setName("Valid");
        badEmail.setEmail("not-an-email");
        badEmail.setUserRole(userRole);
        badEmail.setNewPassword(passwordMd5);
        assertEquals("error.user.email.invalid", resource.updateUser(badEmail, null).getMessage());

        User badDetails = new User();
        badDetails.setId(11);
        badDetails.setName("Valid");
        badDetails.setEmail("bad-email");
        assertEquals("error.user.email.invalid", resource.updateUserDetails(badDetails, null).getMessage());

        // admin@localhost is accepted on create.
        User localEmail = new User();
        localEmail.setLogin("localadmin");
        localEmail.setName("Local");
        localEmail.setEmail("admin@localhost");
        localEmail.setUserRole(userRole);
        localEmail.setNewPassword(passwordMd5);
        localEmail.setOldPassword(passwordMd5);
        localEmail.setAllDevicesAvailable(true);
        localEmail.setAllConfigAvailable(true);
        assertEquals(Response.ResponseStatus.OK, resource.updateUser(localEmail, null).getStatus());

        // Unchanged legacy invalid email is preserved when editing name.
        User keepLegacy = new User();
        keepLegacy.setId(11);
        keepLegacy.setLogin("legacyop");
        keepLegacy.setName("Renamed");
        keepLegacy.setEmail("legacy-bad-email");
        keepLegacy.setUserRole(userRole);
        keepLegacy.setAllDevicesAvailable(true);
        keepLegacy.setAllConfigAvailable(true);
        assertEquals(Response.ResponseStatus.OK, resource.updateUser(keepLegacy, null).getStatus());
    }

    // ---- GroupDAO & GroupResource ------------------------------------------------------------------------------

    @Test
    public void groupValidationRejectsBlankAndOverlongNames() {
        SecurityContext.init(Fakes.user(10, 1, "settings"));
        FakeMapper<DeviceMapper> devices = new FakeMapper<>(DeviceMapper.class);
        FakeMapper<UserMapper> users = new FakeMapper<>(UserMapper.class);
        GroupResource resource = new GroupResource(new GroupDAO(devices.mapper), new UserDAO(users.mapper, 2));

        Group blank = new Group();
        blank.setName("   ");
        assertEquals("error.group.name.empty", resource.updateGroup(blank).getMessage());

        Group tooLong = new Group();
        tooLong.setName(repeat('g', 101));
        assertEquals("error.group.name.tooLong", resource.updateGroup(tooLong).getMessage());
        assertTrue(devices.callsStartingWith("insert", "update").isEmpty());
    }

    // ---- IconDAO & IconResource --------------------------------------------------------------------------------

    @Test
    public void iconResourceRequiresSettingsPermissionAndValidatesName() {
        FakeMapper<IconMapper> icons = new FakeMapper<>(IconMapper.class)
                .answer("insertIcon", a -> {
                    ((Icon) a[0]).setId(33);
                    return 1;
                })
                .answer("getIconById", a -> {
                    Icon i = new Icon();
                    i.setId((Integer) a[0]);
                    i.setCustomerId(1);
                    i.setName("Valid Icon");
                    return i;
                });
        IconResource resource = new IconResource(new IconDAO(icons.mapper));

        // User without "settings" permission is denied.
        SecurityContext.init(Fakes.user(5, 1, "devices"));
        Icon valid = new Icon();
        valid.setName("Valid Icon");
        Response denied = resource.createIcon(valid);
        assertEquals(Response.ResponseStatus.ERROR, denied.getStatus());
        assertEquals("error.permission.denied", denied.getMessage());
        assertTrue(icons.calls.isEmpty());

        // User with "settings" permission gets validation errors on blank / >64 name, and succeeds on valid name.
        SecurityContext.release();
        SecurityContext.init(Fakes.user(5, 1, "settings"));

        Icon blank = new Icon();
        blank.setName("  ");
        assertEquals("error.icon.name.empty", resource.createIcon(blank).getMessage());

        Icon tooLong = new Icon();
        tooLong.setName(repeat('i', 65));
        assertEquals("error.icon.name.tooLong", resource.createIcon(tooLong).getMessage());
        assertTrue(icons.callsStartingWith("insert", "update").isEmpty());

        Response created = resource.createIcon(valid);
        assertEquals(Response.ResponseStatus.OK, created.getStatus());
        assertEquals(1, icons.callsTo("insertIcon").size());
    }

    // ---- RolloutResource ---------------------------------------------------------------------------------------

    @Test
    public void rolloutCreateValidatesTargetVersionPackageNameAndVersionCode() {
        User u = Fakes.user(9, 1, "edit_devices", "devices");
        u.setAllDevicesAvailable(true);
        SecurityContext.init(u);

        RolloutDAO rolloutDAO = new RolloutDAO(null);
        DeviceDAO deviceDAO = new DeviceDAO(new FakeMapper<>(DeviceMapper.class).mapper, null, Guice.createInjector(), null, 3);
        RolloutResource rollouts = new RolloutResource(rolloutDAO, deviceDAO, null, null, "https://mdm.example.com");

        RolloutResource.CreateRolloutRequest req = new RolloutResource.CreateRolloutRequest();
        req.setTargetVersion("");
        req.setPackageName("com.mdmesh.agent");
        req.setApkVersionCode(10);
        req.setApkSha256(HEX_64);
        req.setCanaryDeviceNumbers(Collections.singletonList("DEV-1"));
        assertEquals("error.rollout.version.empty", rollouts.create(req).getMessage());

        req.setTargetVersion(repeat('1', 65));
        assertEquals("error.rollout.version.tooLong", rollouts.create(req).getMessage());

        req.setTargetVersion("1.2.3");
        req.setPackageName("bad pkg; --");
        assertEquals("error.rollout.package.invalid", rollouts.create(req).getMessage());

        req.setPackageName("android");
        assertEquals("error.rollout.package.invalid", rollouts.create(req).getMessage());

        req.setPackageName("com.mdmesh.agent");
        req.setApkVersionCode(0);
        assertEquals("error.rollout.versionCode.invalid", rollouts.create(req).getMessage());

        req.setApkVersionCode(-1);
        assertEquals("error.rollout.versionCode.invalid", rollouts.create(req).getMessage());
    }
}
