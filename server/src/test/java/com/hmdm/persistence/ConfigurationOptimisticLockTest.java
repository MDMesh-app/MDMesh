/*
 * Copyright (C) 2026 the MDMesh contributors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *       http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.hmdm.persistence;

import com.hmdm.event.Event;
import com.hmdm.event.EventService;
import com.hmdm.notification.PushService;
import com.hmdm.persistence.domain.Application;
import com.hmdm.persistence.domain.ApplicationSetting;
import com.hmdm.persistence.domain.Configuration;
import com.hmdm.persistence.domain.ConfigurationFile;
import com.hmdm.persistence.domain.Customer;
import com.hmdm.persistence.domain.ManagedAppPermission;
import com.hmdm.persistence.domain.UploadedFile;
import com.hmdm.persistence.mapper.ApplicationMapper;
import com.hmdm.persistence.mapper.ConfigurationMapper;
import com.hmdm.rest.json.Response;
import com.hmdm.rest.resource.ConfigurationResource;
import com.hmdm.rest.resource.support.KioskBackgroundImageAssets;
import com.hmdm.security.SecurityContext;
import com.hmdm.testsupport.Fakes;
import com.hmdm.testsupport.Fakes.FakeMapper;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import javax.imageio.ImageIO;
import javax.ws.rs.WebApplicationException;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Optimistic concurrency on {@code configurations}: conditional versioned UPDATE before child-table mutations,
 * {@link ConfigurationConflictException} mapped to HTTP 409 with background-image undo, and version bumps on
 * out-of-band application upgrades.
 */
public class ConfigurationOptimisticLockTest {

    private static final int CUSTOMER = 1;

    private FakeMapper<ConfigurationMapper> configs;
    private FakeMapper<ApplicationMapper> apps;
    private List<Event> firedEvents;
    private ConfigurationDAO dao;

    @Before
    public void setUp() throws Exception {
        firedEvents = new ArrayList<>();
        configs = new FakeMapper<>(ConfigurationMapper.class)
                .answer("getConfigurationById", a -> {
                    Configuration c = new Configuration();
                    c.setId((Integer) a[0]);
                    c.setCustomerId(CUSTOMER);
                    c.setVersion(4);
                    return c;
                });
        apps = new FakeMapper<>(ApplicationMapper.class);
        ConfigurationFileDAO files = new ConfigurationFileDAO(null, null, null) {
            @Override public List<ConfigurationFile> getConfigurationFiles(Integer id) { return new ArrayList<>(); }
        };
        EventService events = new EventService(null) {
            @Override public void fireEvent(Event event) { firedEvents.add(event); }
        };
        dao = new ConfigurationDAO(configs.mapper, apps.mapper, null, files,
                "https://mdm.example.com", Files.createTempDirectory("files").toString(), events);
        SecurityContext.init(Fakes.user(5, CUSTOMER, "configurations"));
    }

    @After
    public void tearDown() {
        SecurityContext.release();
    }

    private static Configuration populatedConfig(Integer version) {
        Configuration c = new Configuration();
        c.setId(3);
        c.setName("warehouse");
        c.setVersion(version);
        Application a = new Application();
        a.setId(1);
        a.setAction(1);
        c.setApplications(new ArrayList<>(Collections.singletonList(a)));
        ApplicationSetting s = new ApplicationSetting();
        s.setApplicationId(1);
        s.setName("k");
        s.setValue("v");
        c.setApplicationSettings(new ArrayList<>(Collections.singletonList(s)));
        ManagedAppPermission p = new ManagedAppPermission();
        p.setApplicationId(1);
        p.setPermission("android.permission.CAMERA");
        p.setState("grant");
        c.setManagedAppPermissions(new ArrayList<>(Collections.singletonList(p)));
        ConfigurationFile f = new ConfigurationFile();
        f.setId(10);
        f.setFileId(7);
        c.setFiles(new ArrayList<>(Collections.singletonList(f)));
        return c;
    }

    @Test
    public void updateSqlChecksOptionalVersionAndIncrementsIt() {
        String sql = Fakes.sqlOf(ConfigurationMapper.class, "updateConfiguration").replaceAll("\\s+", " ");
        assertTrue(sql, sql.contains("version=version+1"));
        assertTrue(sql, sql.contains("WHERE id=#{id} AND (#{version}::int IS NULL OR version=#{version})"));
        assertTrue(Fakes.isTransactional(ConfigurationDAO.class, "updateConfiguration", Configuration.class));
    }

    @Test
    public void conflictThrowsBeforeMutatingChildTablesOrFiringEvent() {
        configs.answer("updateConfiguration", a -> 0);
        try {
            dao.updateConfiguration(populatedConfig(3));
            fail("expected ConfigurationConflictException");
        } catch (ConfigurationConflictException e) {
            assertEquals(Integer.valueOf(3), e.getConfigurationId());
        }
        assertEquals(1, configs.callsTo("updateConfiguration").size());
        assertEquals(0, configs.callsTo("removeConfigurationApplicationsById").size());
        assertEquals(0, configs.callsTo("insertConfigurationApplications").size());
        assertEquals(0, configs.callsTo("removeConfigurationApplicationSettingsById").size());
        assertEquals(0, configs.callsTo("insertConfigurationApplicationSettings").size());
        assertEquals(0, configs.callsTo("removeManagedAppPermissions").size());
        assertEquals(0, configs.callsTo("insertManagedAppPermissions").size());
        assertEquals(0, configs.callsTo("removeConfigurationFilesById").size());
        assertEquals(0, configs.callsTo("insertConfigurationFiles").size());
        assertEquals(0, apps.callsTo("recheckConfigurationMainApplication").size());
        assertTrue(firedEvents.isEmpty());
    }

    @Test
    public void matchingVersionUpdatesAndIncrementsReturnedDtoVersion() {
        configs.answer("updateConfiguration", a -> 1);
        Configuration c = populatedConfig(4);
        dao.updateConfiguration(c);
        assertEquals(Integer.valueOf(5), c.getVersion());
        assertEquals(1, firedEvents.size());
    }

    @Test
    public void omittedVersionStaysBackwardsCompatibleAndIncrementsFromStoredVersion() {
        configs.answer("updateConfiguration", a -> 1);
        Configuration c = populatedConfig(null);
        dao.updateConfiguration(c);
        assertEquals(Integer.valueOf(5), c.getVersion());
    }

    @Test
    public void upgradeConfigurationApplicationBumpsConfigurationVersion() {
        dao.upgradeConfigurationApplication(3, 12);
        assertEquals(1, configs.callsTo("upgradeConfigurationApplication").size());
        assertEquals(1, configs.callsTo("bumpVersion").size());
        assertEquals(Integer.valueOf(3), configs.callsTo("bumpVersion").get(0).args[0]);
    }

    @Test
    public void newCopyDoesNotCarrySourceVersion() {
        Configuration source = populatedConfig(9);
        Configuration copy = source.newCopy();
        assertNull(copy.getVersion());
    }

    @Test
    public void resourceMapsConflictToHttp409AndUndoesBackgroundImage() throws Exception {
        Path filesDir = Files.createTempDirectory("conflict-kbg");
        Path customerDir = filesDir.resolve("acme");
        Files.createDirectories(customerDir);
        // Embed a JPEG COM metadata segment so KioskBackgroundImageAssets strips it into a newly hosted copy.
        ByteArrayOutputStream rawJpg = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(16, 16, BufferedImage.TYPE_INT_RGB), "jpg", rawJpg);
        byte[] jpg = rawJpg.toByteArray();
        ByteArrayOutputStream dirtyJpg = new ByteArrayOutputStream();
        dirtyJpg.write(jpg, 0, 2); // SOI (FF D8)
        dirtyJpg.write(new byte[]{(byte) 0xFF, (byte) 0xFE, 0x00, 0x06, 't', 'e', 's', 't'});
        dirtyJpg.write(jpg, 2, jpg.length - 2);
        Files.write(customerDir.resolve("wall.jpg"), dirtyJpg.toByteArray());

        UploadedFile uploaded = new UploadedFile();
        uploaded.setId(42);
        uploaded.setCustomerId(CUSTOMER);
        uploaded.setFilePath("wall.jpg");

        List<UploadedFile> insertedFiles = new ArrayList<>();
        List<Integer> removedFileIds = new ArrayList<>();
        UploadedFileDAO uploadedFileDAO = new UploadedFileDAO(null, null, null, filesDir.toString()) {
            private int nextId = 100;
            @Override public UploadedFile getById(Integer id) {
                if (Integer.valueOf(42).equals(id)) return uploaded;
                return insertedFiles.stream().filter(f -> id.equals(f.getId())).findFirst().orElse(null);
            }
            @Override public UploadedFile getByPath(Integer customerId, String filePath) {
                return insertedFiles.stream().filter(f -> filePath.equals(f.getFilePath())).findFirst().orElse(null);
            }
            @Override public UploadedFile insert(UploadedFile f) {
                f.setId(nextId++);
                insertedFiles.add(f);
                return f;
            }
            @Override public void remove(int id) {
                removedFileIds.add(id);
            }
        };
        CustomerDAO customerDAO = new CustomerDAO(null, null, null, null, null, null, null, "unused", 0, null) {
            @Override public Customer findById(int id) {
                Customer customer = new Customer();
                customer.setId(id);
                customer.setFilesDir("acme");
                return customer;
            }
        };
        KioskBackgroundImageAssets assets = new KioskBackgroundImageAssets(
                uploadedFileDAO, customerDAO, "https://mdm.example.com", filesDir.toString());

        AtomicInteger pushed = new AtomicInteger();
        PushService pushService = new PushService(null, null, null, null, false) {
            @Override public void notifyDevicesOnUpdate(Integer configurationId) {
                pushed.incrementAndGet();
            }
        };

        Configuration stored = new Configuration();
        stored.setId(3);
        stored.setCustomerId(CUSTOMER);
        stored.setName("Warehouse");
        stored.setVersion(5);

        ConfigurationDAO conflictingDao = new ConfigurationDAO(null, null, null, null,
                "https://mdm.example.com", filesDir.toString(), null) {
            @Override public Configuration getConfigurationByName(String name) { return null; }
            @Override public boolean hasConfigurationAccess(int id) { return true; }
            @Override public Configuration getConfigurationById(Integer id) { return stored; }
            @Override public void updateConfiguration(Configuration c) {
                throw new ConfigurationConflictException(c.getId());
            }
            @Override public boolean isBackgroundImageFileUsed(int fileId) { return false; }
        };

        ConfigurationResource resource = new ConfigurationResource(
                conflictingDao, null, pushService, customerDAO, null,
                "https://mdm.example.com", Fakes.noExtensionPoints(), assets);

        Configuration incoming = new Configuration();
        incoming.setId(3);
        incoming.setName("Warehouse");
        incoming.setVersion(4);
        incoming.setBackgroundImageAction("replace");
        incoming.setBackgroundImageFileId(42);

        try {
            resource.updateConfiguration(incoming);
            fail("expected HTTP 409 conflict");
        } catch (WebApplicationException e) {
            assertEquals(409, e.getResponse().getStatus());
            Object entity = e.getResponse().getEntity();
            assertTrue(entity instanceof Response);
            Response body = (Response) entity;
            assertEquals(Response.ResponseStatus.ERROR, body.getStatus());
            assertEquals("error.configuration.conflict", body.getMessage());
        }

        assertEquals("conflict must not notify devices", 0, pushed.get());
        assertFalse("background image copy should have been created before DAO save", insertedFiles.isEmpty());
        assertEquals("conflict must undo the newly hosted background image copy",
                Collections.singletonList(insertedFiles.get(0).getId()), removedFileIds);
    }
}
