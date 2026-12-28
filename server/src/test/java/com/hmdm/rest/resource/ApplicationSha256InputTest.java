package com.hmdm.rest.resource;

import com.hmdm.persistence.ApplicationDAO;
import com.hmdm.persistence.domain.Application;
import com.hmdm.persistence.mapper.ApplicationMapper;
import com.hmdm.rest.json.Response;
import com.hmdm.security.SecurityContext;
import com.hmdm.testsupport.Fakes;
import com.hmdm.testsupport.Fakes.FakeMapper;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * The APK SHA-256 an admin types (Library "SHA-256…" and the external-URL app form) is taken only as 64 hex
 * characters. A truncated hex hash would otherwise also read as base64 and be stored as a different digest.
 */
public class ApplicationSha256InputTest {

    private static final String HEX = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private final List<String> writes = new ArrayList<>();
    private FakeMapper<ApplicationMapper> mapper;
    private ApplicationResource resource;

    @Before
    public void setUp() throws Exception {
        mapper = new FakeMapper<>(ApplicationMapper.class)
                .answer("findByPackageId", a -> Collections.emptyList())
                .answer("findById", a -> {
                    Application existing = new Application();
                    existing.setId((Integer) a[0]);
                    existing.setCustomerId(1);
                    existing.setPkg("com.example.app");
                    existing.setName("Example");
                    return existing;
                });
        ApplicationDAO dao = new ApplicationDAO(mapper.mapper, null, "files", "https://mdm.example.com", "", null) {
            @Override public boolean saveApkHash(Integer versionId, String apkHash) {
                writes.add("hash " + versionId);
                return true;
            }
        };
        resource = new ApplicationResource(dao, null, null, null, tmp.getRoot().getAbsolutePath());
        SecurityContext.init(Fakes.user(1, 1, "edit_applications", "edit_application_versions"));
    }

    @After
    public void tearDown() {
        SecurityContext.release();
    }

    @Test
    public void aVersionHashMustBe64Hex() {
        String truncated = HEX.substring(0, 43);
        Response bad = resource.setApplicationVersionSha256(5, Collections.singletonMap("sha256", truncated));
        assertEquals(Response.ResponseStatus.ERROR, bad.getStatus());
        assertEquals("error.application.sha256.invalid", bad.getMessage());
        assertTrue(writes.toString(), writes.isEmpty());
        assertEquals(Response.ResponseStatus.OK,
                resource.setApplicationVersionSha256(5, Collections.singletonMap("sha256", HEX)).getStatus());
        assertEquals(Collections.singletonList("hash 5"), writes);
    }

    @Test
    public void anAppHashMustBe64Hex() {
        Application create = new Application();
        create.setName("Example");
        create.setPkg("com.example.app");
        create.setSha256(HEX.substring(0, 43));
        Response badCreate = resource.updateApplication(create);
        assertEquals(Response.ResponseStatus.ERROR, badCreate.getStatus());
        assertEquals("error.application.sha256.invalid", badCreate.getMessage());
        assertTrue(mapper.callsStartingWith("insert", "update").isEmpty());

        Application edit = new Application();
        edit.setId(7);
        edit.setName("Example");
        edit.setPkg("com.example.app");
        edit.setSha256(HEX.substring(0, 43));
        Response badEdit = resource.updateApplication(edit);
        assertEquals(Response.ResponseStatus.ERROR, badEdit.getStatus());
        assertEquals("error.application.sha256.invalid", badEdit.getMessage());
        assertTrue(mapper.callsStartingWith("insert", "update").isEmpty());
    }

    @Test
    public void aVersionHashForAnUnknownVersionReturnsNotFoundKey() {
        ApplicationDAO missingDao = new ApplicationDAO(null, null, "files", "https://mdm.example.com", "", null) {
            @Override public boolean saveApkHash(Integer versionId, String apkHash) {
                return false;
            }
        };
        ApplicationResource missingResource =
                new ApplicationResource(missingDao, null, null, null, tmp.getRoot().getAbsolutePath());
        Response r = missingResource.setApplicationVersionSha256(99, Collections.singletonMap("sha256", HEX));
        assertEquals(Response.ResponseStatus.ERROR, r.getStatus());
        assertEquals("error.application.version.not.found", r.getMessage());
    }
}
