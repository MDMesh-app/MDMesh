/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */
package com.hmdm.persistence;

import liquibase.change.CheckSum;
import liquibase.changelog.ChangeLogParameters;
import liquibase.changelog.ChangeSet;
import liquibase.changelog.DatabaseChangeLog;
import liquibase.parser.ChangeLogParserFactory;
import liquibase.resource.ClassLoaderResourceAccessor;
import liquibase.resource.ResourceAccessor;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * The changelog as Liquibase itself reads it at startup (schema-validated, element order included), and the checksums
 * a database that ran an earlier build of a changeSet may have recorded.
 */
public class LiquibaseChangelogParseTest {

    private static DatabaseChangeLog parse() throws Exception {
        ResourceAccessor accessor = new ClassLoaderResourceAccessor(LiquibaseChangelogParseTest.class.getClassLoader());
        return ChangeLogParserFactory.getInstance().getParser("liquibase/db.changelog.xml", accessor)
                .parse("liquibase/db.changelog.xml", new ChangeLogParameters(), accessor);
    }

    @Test
    public void liquibaseParsesTheChangelog() throws Exception {
        assertTrue(parse().getChangeSets().size() > 100);
    }

    /**
     * Builds 2f60d172 to ba627ad1 recorded the fit/focal changeSet with its SQL before IF NOT EXISTS; their databases
     * must still start (Liquibase validates recorded checksums), so that checksum stays valid.
     */
    @Test
    public void theFitFocalChangeSetAcceptsTheEarlierBuildsChecksum() throws Exception {
        ChangeSet fitFocal = changeSet("26.11.11-configurations-backgroundImageFitFocal");
        assertTrue(fitFocal.isCheckSumValid(CheckSum.parse("9:cb0e74fa797947549547ac1d31d0a37f")));
        // And the current one, of course.
        assertTrue(fitFocal.isCheckSumValid(fitFocal.generateCheckSum(liquibase.ChecksumVersion.latest())));
    }

    /**
     * 0.6.5 and 0.7.0 ship this changeSet from two branches, and a database records its checksum once: a copy that
     * differs by a character on either one stops every database that ran the other from starting.
     */
    @Test
    public void theDefaultAdminChangeSetKeepsItsChecksumOnEveryBranch() throws Exception {
        ChangeSet unset = changeSet("26.12.17-users-default-admin-unset");
        assertEquals("9:087fd5387f50869e90fffaf675e69868",
                unset.generateCheckSum(liquibase.ChecksumVersion.latest()).toString());
    }

    private static ChangeSet changeSet(String id) throws Exception {
        ChangeSet found = null;
        for (ChangeSet cs : parse().getChangeSets()) {
            if (id.equals(cs.getId())) found = cs;
        }
        assertNotNull(id, found);
        return found;
    }
}
