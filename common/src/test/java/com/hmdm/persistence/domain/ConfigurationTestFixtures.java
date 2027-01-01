/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */

package com.hmdm.persistence.domain;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** Shared test fixtures and non-default field samples for {@link Configuration} tests. */
public final class ConfigurationTestFixtures {

    private ConfigurationTestFixtures() {}

    /** A non-default value for any declared {@link Configuration} field type. */
    public static Object sample(Class<?> type) {
        if (type == boolean.class || type == Boolean.class) return true;
        if (type == int.class || type == Integer.class) return 7;
        if (type == Double.class) return 0.5;
        if (type == String.class) return "x";
        if (type == List.class) return Collections.singletonList(null);
        if (type.isEnum()) return type.getEnumConstants()[type.getEnumConstants().length - 1];
        return JsonNodeFactory.instance.objectNode().put("a", 1);
    }

    /** Two installable kiosk apps matching {@link #richConfiguration()}'s main app and grant rule. */
    public static List<Application> richApps() {
        Application main = new Application();
        main.setId(5);
        main.setUsedVersionId(505);
        main.setPkg("com.acme.pos");
        main.setAction(1);
        main.setShowIcon(true);

        Application second = new Application();
        second.setId(6);
        second.setUsedVersionId(606);
        second.setPkg("com.acme.scanner");
        second.setAction(1);
        second.setShowIcon(true);

        return Arrays.asList(main, second);
    }

    /**
     * A configuration with every core {@code DesiredConfigBuilder} branch active: kiosk on with Home on,
     * managed background image with fit unset and non-default focal point, per-app permission grant,
     * all tri-state toggles managed, connectivity, location reporting, and JSONB {@code policies}.
     */
    public static Configuration richConfiguration() {
        Configuration c = new Configuration();
        c.setId(12);
        c.setName("Base");
        c.setDescription("Base description");
        c.setAutoUpdate(false);

        c.setKioskMode(true);
        c.setMainAppId(505);
        c.setKioskExit(true);
        c.setPassword("482139");
        c.setKioskHome(true);
        c.setKioskRecents(true);
        c.setKioskNotifications(true);
        c.setKioskSystemInfo(true);
        c.setKioskKeyguard(true);
        c.setKioskLockButtons(true);
        c.setKioskLockVolume(true);

        c.setBackgroundColor("#112233");
        c.setTextColor("#ffffff");
        c.setIconSize(IconSize.MEDIUM);
        c.setBackgroundImageFileId(42);
        c.setBackgroundImageUrl("https://mdm.example/files/kiosk-bg.png");
        c.setBackgroundImageSha256("0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef");
        c.setBackgroundImageFit(null);
        c.setBackgroundImageFocalX(0.2);
        c.setBackgroundImageFocalY(0.8);

        c.setWifi(true);
        c.setWifiRadio(true);
        c.setLocationServices(true);
        c.setBluetooth(true);
        c.setCamera(true);
        c.setModifyAccounts(true);
        c.setUsbStorage(true);
        c.setDisableScreenshots(true);
        c.setDisableFactoryReset(true);
        c.setDisableSafeBoot(true);

        c.setRequestUpdates(RequestUpdatesType.GPS);
        c.setConnectivityMode("adaptive");

        ManagedAppPermission rule = new ManagedAppPermission();
        rule.setApplicationId(5);
        rule.setPermission("android.permission.CAMERA");
        rule.setState("grant");
        c.setManagedAppPermissions(Collections.singletonList(rule));

        ObjectNode policies = JsonNodeFactory.instance.objectNode();
        policies.put("tethering", true);
        policies.set("systemUpdate", JsonNodeFactory.instance.objectNode().put("policy", "automatic"));
        c.setPolicies(policies);

        return c;
    }
}
