/*
 *
 * Headwind MDM: Open Source Android MDM Software
 * https://h-mdm.com
 *
 * Copyright (C) 2019 Headwind Solutions LLC (http://h-sms.com)
 * Modified by the MDMesh contributors.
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
 *
 */

package com.hmdm.persistence.mapper;

import java.util.List;

import com.hmdm.persistence.domain.ApplicationSetting;
import com.hmdm.persistence.domain.ConfigurationApplicationParameters;
import com.hmdm.persistence.domain.ConfigurationFile;
import com.hmdm.persistence.domain.ConfigurationUsage;
import com.hmdm.persistence.domain.ManagedAppPermission;
import com.hmdm.persistence.domain.WifiNetwork;
import org.apache.ibatis.annotations.*;
import com.hmdm.persistence.domain.Application;
import com.hmdm.persistence.domain.Configuration;

public interface ConfigurationMapper {
    @Select({"SELECT configurations.* " +
            "FROM configurations " +
            "INNER JOIN users ON users.id = #{userId} " +
            "LEFT JOIN userConfigurationAccess access ON configurations.id = access.configurationId AND access.userId = users.id " +
            "WHERE configurations.customerId=#{customerId} " +
            "AND (users.allConfigAvailable = TRUE OR NOT access.id IS NULL) " +
            "ORDER BY configurations.name"})
    List<Configuration> getAllConfigurations(@Param("customerId") int customerId, @Param("userId") int userId);

    @Select({"SELECT configurations.* " +
            "FROM configurations " +
            "INNER JOIN users ON users.id = #{userId} " +
            "LEFT JOIN userConfigurationAccess access ON configurations.id = access.configurationId AND access.userId = users.id " +
            "WHERE configurations.customerId=#{customerId} " +
            "AND (users.allConfigAvailable = TRUE OR NOT access.id IS NULL) " +
            "AND (configurations.name ILIKE #{value} OR configurations.description ILIKE #{value}) " +
            "ORDER BY configurations.name"})
    List<Configuration> getAllConfigurationsByValue(@Param("customerId") int customerId,
                                                    @Param("value") String value,
                                                    @Param("userId") int userId);

    @Select({"SELECT configurations.* " +
            "FROM configurations " +
            "INNER JOIN users ON users.id = #{userId} " +
            "LEFT JOIN userConfigurationAccess access ON configurations.id = access.configurationId AND access.userId = users.id " +
            "WHERE configurations.customerId=#{customerId} " +
            "AND (users.allConfigAvailable = TRUE OR NOT access.id IS NULL) " +
            "AND configurations.id=#{configurationId} " +
            "LIMIT 1 "})
    Configuration checkConfigurationAccess(@Param("customerId") int customerId,
                                           @Param("userId") int userId,
                                           @Param("configurationId") int configurationId);

    @SelectKey( statement = "SELECT currval('configurations_id_seq')", keyColumn = "id", keyProperty = "id", before = false, resultType = int.class )
    void insertConfiguration(Configuration configuration);

    @Update({"UPDATE configurations SET " +
            "name=#{name}, " +
            "description=#{description}, " +
            "password=#{password}, " +
            "backgroundColor=#{backgroundColor}, " +
            "textColor=#{textColor}, " +
            "backgroundImageUrl=#{backgroundImageUrl}, " +
            "iconSize=#{iconSize}, " +
            "desktopHeader=#{desktopHeader}, " +
            "desktopHeaderTemplate=#{desktopHeaderTemplate}, " +
            "displayStatus=#{displayStatus}, " +
            "requestUpdates=#{requestUpdates}, " +
            "disableLocation=#{disableLocation}, " +
            "appPermissions=#{appPermissions}, " +
            "pushOptions=#{pushOptions}, " +
            "keepaliveTime=#{keepaliveTime}, " +
            "autoBrightness=#{autoBrightness}, " +
            "brightness=#{brightness}, " +
            "manageTimeout=#{manageTimeout}, " +
            "timeout=#{timeout}, " +
            "lockVolume=#{lockVolume}, " +
            "manageVolume=#{manageVolume}, " +
            "volume=#{volume}, " +
            "passwordMode=#{passwordMode}, " +
            "orientation=#{orientation}, " +
            "runDefaultLauncher=#{runDefaultLauncher}, " +
            "disableScreenshots=#{disableScreenshots}, " +
            "autostartForeground=#{autostartForeground}, " +
            "useDefaultDesignSettings=#{useDefaultDesignSettings}, " +
            "timeZone=#{timeZone}, " +
            "allowedClasses=#{allowedClasses}, " +
            "newServerUrl=#{newServerUrl}, " +
            "lockSafeSettings=#{lockSafeSettings}, " +
            "permissive=#{permissive}, " +
            "kioskExit=#{kioskExit}, " +
            "showWifi=#{showWifi}, " +
            "gps=#{gps}, " +
            "bluetooth=#{bluetooth}, " +
            "camera=#{camera}, " +
            "modifyAccounts=#{modifyAccounts}, " +
            "wifi=#{wifi}, " +
            "mobileData=#{mobileData}, " +
            "usbStorage=#{usbStorage}, " +
            "mainAppId=#{mainAppId}, " +
            "contentAppId=#{contentAppId}, " +
            "eventReceivingComponent=#{eventReceivingComponent}, " +
            "kioskMode=#{kioskMode}, " +
            "wifiSSID=#{wifiSSID}, " +
            "wifiPassword=#{wifiPassword}, " +
            "wifiSecurityType=#{wifiSecurityType}, " +
            "encryptDevice=#{encryptDevice}, " +
            "qrParameters=#{qrParameters}, " +
            "adminExtras=#{adminExtras}, " +
            "mobileEnrollment=#{mobileEnrollment}, " +
            "kioskHome=#{kioskHome}, " +
            "kioskRecents=#{kioskRecents}, " +
            "kioskNotifications=#{kioskNotifications}, " +
            "kioskSystemInfo=#{kioskSystemInfo}, " +
            "kioskKeyguard=#{kioskKeyguard}, " +
            "kioskLockButtons=#{kioskLockButtons}, " +
            "kioskScreenOn=#{kioskScreenOn}, " +
            "launcherUrl=#{launcherUrl}, " +
            "restrictions=#{restrictions}, " +
            "autoUpdate=#{autoUpdate}, " +
            "blockStatusBar=#{blockStatusBar}, " +
            "systemUpdateType=#{systemUpdateType}, " +
            "systemUpdateFrom=#{systemUpdateFrom}, " +
            "systemUpdateTo=#{systemUpdateTo}, " +
            "scheduleAppUpdate=#{scheduleAppUpdate}, " +
            "appUpdateFrom=#{appUpdateFrom}, " +
            "appUpdateTo=#{appUpdateTo}, " +
            "downloadUpdates=#{downloadUpdates}, " +
            "defaultFilePath=#{defaultFilePath}, " +
            "disableFactoryReset=#{disableFactoryReset}, " +
            "disableSafeBoot=#{disableSafeBoot}, " +
            "wifiRadio=#{wifiRadio}, " +
            "locationServices=#{locationServices}, " +
            "kioskLockVolume=#{kioskLockVolume}, " +
            "connectivityMode=#{connectivityMode}, " +
            "backgroundImageFileId=#{backgroundImageFileId}, " +
            "backgroundImageSha256=#{backgroundImageSha256}, " +
            "backgroundImageFit=#{backgroundImageFit}, " +
            "backgroundImageFocalX=#{backgroundImageFocalX}, " +
            "backgroundImageFocalY=#{backgroundImageFocalY}, " +
            // Left out (null), the stored extensions stay: a client that doesn't know them can't wipe them.
            "extensions=COALESCE(CAST(#{extensions} AS jsonb), extensions) " +
            "WHERE id=#{id}"})
    void updateConfiguration(Configuration configuration);

    @Delete({"DELETE FROM configurations WHERE id=#{id}"})
    void removeConfigurationById(@Param("id") Integer id);

    @Select("SELECT id, name, backgroundImageFileId FROM configurations " +
            "WHERE customerId = #{customerId} AND backgroundImageFileId IS NOT NULL ORDER BY name")
    List<Configuration> getBackgroundImageUses(@Param("customerId") int customerId);

    /** Of getBackgroundImageUses, the configurations the user may open (the access rule of checkConfigurationAccess). */
    @Select("SELECT configurations.id, configurations.name, configurations.backgroundImageFileId FROM configurations " +
            "INNER JOIN users ON users.id = #{userId} " +
            "LEFT JOIN userConfigurationAccess access ON configurations.id = access.configurationId AND access.userId = users.id " +
            "WHERE configurations.customerId = #{customerId} AND configurations.backgroundImageFileId IS NOT NULL " +
            "AND (users.allConfigAvailable = TRUE OR NOT access.id IS NULL) ORDER BY configurations.name")
    List<Configuration> getAccessibleBackgroundImageUses(@Param("customerId") int customerId, @Param("userId") int userId);

    @Select("SELECT COUNT(*) FROM configurations WHERE backgroundImageFileId = #{fileId}")
    long countBackgroundImageFileReferences(@Param("fileId") int fileId);

    /** The customer's configurations whose managed kiosk background image has these bytes (lowercase hex SHA-256). */
    @Select("SELECT id, customerId, backgroundImageFileId, backgroundImageUrl, backgroundImageSha256 FROM configurations " +
            "WHERE customerId = #{customerId} AND backgroundImageSha256 = #{sha256} " +
            "AND backgroundImageFileId IS NOT NULL ORDER BY id")
    List<Configuration> getManagedBackgroundImageConfigurations(@Param("customerId") int customerId,
                                                                @Param("sha256") String sha256);

    /** By the rule of the unique index configurations_customer_name_key: case and spaces at either end ignored. */
    @Select({"SELECT * " +
            "FROM configurations " +
            "WHERE customerId=#{customerId} " +
            "AND lower(btrim(name))=lower(btrim(#{name})) LIMIT 1"})
    Configuration getConfigurationByName(@Param("customerId") int customerId, @Param("name") String name);

    void insertConfigurationApplications(@Param("id") Integer id, @Param("apps") List<Application> applications);

    void insertConfigurationApplicationSettings(@Param("id") Integer id,
                                                @Param("appSettings") List<ApplicationSetting> applicationSettings);

    void saveConfigurationApplicationUsageParameters(
            @Param("id") Integer configurationId,
            @Param("appUsageParameters") List<ConfigurationApplicationParameters> applicationUsageParameters
    );

    @Delete({"DELETE FROM configurationApplications WHERE configurationId=#{id}"})
    void removeConfigurationApplicationsById(@Param("id") Integer id);

    @Delete({"DELETE FROM configurationApplicationSettings WHERE extRefId = #{id}"})
    void removeConfigurationApplicationSettingsById(@Param("id") Integer id);

    @Select("SELECT applicationId, permission, state FROM configurationAppPermissions WHERE configurationId=#{id} ORDER BY applicationId, permission")
    List<ManagedAppPermission> getManagedAppPermissions(@Param("id") Integer id);

    @Insert({"<script>INSERT INTO configurationAppPermissions(configurationId, applicationId, permission, state) VALUES ",
            "<foreach item='item' collection='rules' separator=','>(#{id}, #{item.applicationId}, #{item.permission}, #{item.state})</foreach></script>"})
    void insertManagedAppPermissions(@Param("id") Integer id, @Param("rules") List<ManagedAppPermission> rules);

    @Delete("DELETE FROM configurationAppPermissions WHERE configurationId=#{id}")
    void removeManagedAppPermissions(@Param("id") Integer id);

    @Select("SELECT ssid, security, password, hidden FROM configurationWifiNetworks WHERE configurationId=#{id} ORDER BY ssid")
    List<WifiNetwork> getWifiNetworks(@Param("id") Integer id);

    @Insert({"<script>INSERT INTO configurationWifiNetworks(configurationId, ssid, security, password, hidden) VALUES ",
            "<foreach item='item' collection='networks' separator=','>",
            "(#{id}, #{item.ssid}, #{item.security}, #{item.password}, #{item.hidden})</foreach></script>"})
    void insertWifiNetworks(@Param("id") Integer id, @Param("networks") List<WifiNetwork> networks);

    @Delete("DELETE FROM configurationWifiNetworks WHERE configurationId=#{id}")
    void removeWifiNetworks(@Param("id") Integer id);

    @Update("UPDATE configurations SET wifiNetworksManaged=#{managed} WHERE id=#{id}")
    void setWifiNetworksManaged(@Param("id") Integer id, @Param("managed") boolean managed);

    /**
     * <p>Gets the list of all existing applications in context of applications usage by specified configuration.</p>
     *
     * @param customerId an ID of a customer account set for current user.
     * @param id an ID of a configuration.
     * @return a list of all existing applications with set parameters of usage by specified configuration.
     */
    List<Application> getConfigurationApplications(@Param("customerId") Integer customerId, @Param("id") Integer id,
                                                   @Param("tempTable") String tempTable);

    /**
     * <p>Gets the list of applications used by specified configuration.</p>
     *
     * @param customerId an ID of a customer account set for current user.
     * @param id an ID of a configuration.
     * @return a list of all existing applications with set parameters of usage by specified configuration.
     */
    List<Application> getPlainConfigurationApplications(@Param("customerId") Integer customerId, @Param("caTableName") String caTableName, @Param("id") Integer id);

    @Insert("CREATE TEMP TABLE ${tableName} ON COMMIT DROP AS SELECT * FROM configurationApplications WHERE configurationId=${configurationId};"
    )
    void createTempConfigAppTable(@Param("tableName") String tableName, @Param("configurationId") Integer configurationId);


    /**
     * <p>Gets the list of applications used by specified configuration. This method is optimized
     * because it is used to recalculated the device statuses when a new info is coming, so is
     * expected to be called regularly. Some fields of the Application objects will be null.</p>
     *
     * @param id an ID of a configuration.
     * @return a list of all existing applications with set parameters of usage by specified configuration.
     */
    List<Application> getPlainConfigurationAppsOptimized(@Param("id") Integer id);

    /** The application version ids the configuration marks Install (action 1): its install set, one plain select. */
    @Select("SELECT applicationVersionId FROM configurationApplications WHERE configurationId = #{id} AND action = 1 " +
            "AND applicationVersionId IS NOT NULL")
    List<Integer> getInstallVersionIds(@Param("id") Integer id);

    @Select("SELECT EXISTS( " +
            "SELECT * FROM configurationApplications ca " +
            "LEFT JOIN applications a ON ca.applicationId=a.id " +
            "WHERE a.pkg=#{pkg} AND ca.configurationId=#{configurationId} " +
            ")")
    boolean isAppInstalledInConfiguration(@Param("pkg") String pkg, @Param("configurationId") Integer configurationId);

    @Select("SELECT * FROM configurationApplicationParameters WHERE configurationId = #{id}")
    List<ConfigurationApplicationParameters> getApplicationParameters(@Param("id") Integer configurationId);

    @Select({"SELECT * FROM configurations WHERE id=#{id}"})
    Configuration getConfigurationById(@Param("id") Integer id);

    @Select({"SELECT * FROM configurations WHERE qrCodeKey=#{key}"})
    Configuration getConfigurationByQRCodeKey(@Param("key") String key);

    /**
     * <p>Upgrades the version of specified application used in specified configuration to most recent one.</p>
     *
     * @param configurationId an ID of a configuration to upgrade application version for.
     * @param applicationId an ID of an application to upgrade to most recent version.
     */
    @Update("SELECT mdm_config_app_upgrade(#{configId}, #{appId})")
    void upgradeConfigurationApplication(@Param("configId") Integer configurationId,
                                         @Param("appId") Integer applicationId);

    /** What uses the configuration ({@link ConfigurationUsage}); codes count when they still work at {@code now}. */
    @Select({"SELECT (SELECT count(*) FROM devices WHERE configurationId = #{id}) AS devices, " +
            "(SELECT count(*) FROM devices WHERE configurationId = #{id} AND wipedAt IS NOT NULL) AS wiped, " +
            "EXISTS (SELECT 1 FROM settings WHERE newDeviceConfigurationId = #{id} AND createNewDevices) AS newDevices, " +
            "count(*) AS codes, max(expiresAt) AS codesUntil " +
            "FROM agentEnrollmentToken WHERE configurationId = #{id} AND " + AgentEnrollmentTokenMapper.LIVE})
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    ConfigurationUsage getUsage(@Param("id") int id, @Param("now") long now);

    /** Locks the enrollment codes that name the configuration, in id order (as enrollment locks its code first). */
    @Select({"SELECT id FROM agentEnrollmentToken WHERE configurationId = #{id} ORDER BY id FOR UPDATE"})
    List<Integer> lockEnrollmentTokens(@Param("id") int id);

    /** Stops the enrollment codes that name the configuration and still work at {@code now}. */
    @Update({"UPDATE agentEnrollmentToken SET revokedAt = #{now} WHERE configurationId = #{id} AND " +
            AgentEnrollmentTokenMapper.LIVE})
    int stopEnrollmentTokens(@Param("id") int id, @Param("now") long now);

    @Select({"SELECT id FROM configurations WHERE id = #{id} FOR UPDATE"})
    Integer lockConfiguration(@Param("id") int id);

    /** Clears it where it is set for new devices with creating new devices off, so unused (as /misc can leave it). */
    @Update({"UPDATE settings SET newDeviceConfigurationId = NULL WHERE newDeviceConfigurationId = #{id} AND " +
            "NOT createNewDevices"})
    int clearUnusedNewDeviceConfiguration(@Param("id") int id);

    void insertConfigurationFiles(@Param("id") Integer configurationId,
                                  @Param("files") List<ConfigurationFile> files);

    @Delete({"DELETE FROM configurationFiles WHERE configurationId = #{id}"})
    void removeConfigurationFilesById(@Param("id") Integer configurationId);
}
