/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */
package com.hmdm.util;

import com.hmdm.rest.json.APKFileDetails;
import net.dongliu.apk.parser.bean.ApkMeta;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class APKFileAnalyzerTest {

    private static ApkMeta.Builder manifest() {
        return ApkMeta.newBuilder().setPackageName("org.example.app").setLabel("Example App")
                .setVersionName("1.0").setVersionCode(1L);
    }

    @Test
    public void testApkWithoutSplitNameIsBase() {
        assertTrue(APKFileAnalyzer.fromApkMeta(manifest().build()).isBaseApk());
        assertTrue(APKFileAnalyzer.fromApkMeta(manifest().setSplit(" ").build()).isBaseApk());
    }

    @Test
    public void testApkWithSplitNameIsNotBase() {
        assertFalse(APKFileAnalyzer.fromApkMeta(manifest().setSplit("config.arm64_v8a").build()).isBaseApk());
    }

    @Test
    public void testUnresolvedLabelCountsAsMissing() {
        APKFileDetails details = APKFileAnalyzer.fromApkMeta(manifest().setLabel("resourceId:0x7f0f001c").build());

        assertEquals("", details.getName());
    }
}
