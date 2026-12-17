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

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import com.hmdm.persistence.domain.Settings;
import org.apache.ibatis.annotations.SelectProvider;
import org.apache.ibatis.annotations.Update;

public interface CommonMapper {
    @Select({"SELECT * " +
            "FROM settings " +
            "WHERE customerId = #{customerId} " +
            "LIMIT 1"})
    Settings getSettings(@Param("customerId") int customerId);

//    @Select({"SELECT * " +
//            "FROM settings " +
//            "WHERE EXISTS (SELECT 1 " +
//            "              FROM devices " +
//            "              WHERE devices.number = #{deviceId} " +
//            "              AND devices.customerId = settings.customerId)"})
//    Settings getSettingsByDeviceId(@Param("deviceId") String deviceId);

    @Insert({
            "INSERT INTO settings (" +
                    "backgroundColor, " +
                    "textColor, " +
                    "backgroundImageUrl, " +
                    "iconSize, " +
                    "desktopHeader, " +
                    "desktopHeaderTemplate, " +
                    "customerId" +
                    ") VALUES (" +
                    "#{backgroundColor}, " +
                    "#{textColor}, " +
                    "#{backgroundImageUrl}, " +
                    "#{iconSize}, " +
                    "#{desktopHeader}, " +
                    "#{desktopHeaderTemplate}, " +
                    "#{customerId}" +
                    ") " +
                    "ON CONFLICT ON CONSTRAINT settings_customer_unique DO " +
                    "UPDATE SET " +
                    "backgroundColor = EXCLUDED.backgroundColor, " +
                    "textColor = EXCLUDED.textColor, " +
                    "backgroundImageUrl = EXCLUDED.backgroundImageUrl, " +
                    "iconSize = EXCLUDED.iconSize, " +
                    "desktopHeader = EXCLUDED.desktopHeader, " +
                    "desktopHeaderTemplate = EXCLUDED.desktopHeaderTemplate"
    })
    void saveDefaultDesignSettings(Settings settings);

    @Insert({
            "INSERT INTO settings (" +
                    "useDefaultLanguage, " +
                    "language, " +
                    "customerId" +
                    ") VALUES (" +
                    "#{useDefaultLanguage}, " +
                    "#{language}, " +
                    "#{customerId}" +
                    ") " +
                    "ON CONFLICT ON CONSTRAINT settings_customer_unique DO " +
                    "UPDATE SET " +
                    "useDefaultLanguage = EXCLUDED.useDefaultLanguage, " +
                    "language = EXCLUDED.language"
    })
    void saveLanguageSettings(Settings settings);

    @Insert({
            "INSERT INTO settings (" +
                    "createNewDevices, " +
                    "newDeviceGroupId, " +
                    "newDeviceConfigurationId, " +
                    "phoneNumberFormat, " +
                    "customPropertyName1, " +
                    "customPropertyName2, " +
                    "customPropertyName3, " +
                    "customMultiline1, " +
                    "customMultiline2, " +
                    "customMultiline3, " +
                    "customSend1, " +
                    "customSend2, " +
                    "customSend3, " +
                    "sendDescription, " +
                    "passwordReset, " +
                    "passwordLength, " +
                    "passwordStrength, " +
                    "idleLogout, " +
                    "customerId" +
                    ") VALUES (" +
                    "#{createNewDevices}, " +
                    "#{newDeviceGroupId}, " +
                    "#{newDeviceConfigurationId}, " +
                    "#{phoneNumberFormat}, " +
                    "#{customPropertyName1}, " +
                    "#{customPropertyName2}, " +
                    "#{customPropertyName3}, " +
                    "#{customMultiline1}, " +
                    "#{customMultiline2}, " +
                    "#{customMultiline3}, " +
                    "#{customSend1}, " +
                    "#{customSend2}, " +
                    "#{customSend3}, " +
                    "#{sendDescription}, " +
                    "#{passwordReset}, " +
                    "#{passwordLength}, " +
                    "#{passwordStrength}, " +
                    "#{idleLogout}, " +
                    "#{customerId}" +
                    ") " +
                    "ON CONFLICT ON CONSTRAINT settings_customer_unique DO " +
                    "UPDATE SET " +
                    "createNewDevices = EXCLUDED.createNewDevices, " +
                    "newDeviceGroupId = EXCLUDED.newDeviceGroupId, " +
                    "newDeviceConfigurationId = EXCLUDED.newDeviceConfigurationId, " +
                    "phoneNumberFormat = EXCLUDED.phoneNumberFormat, " +
                    "customPropertyName1 = EXCLUDED.customPropertyName1, " +
                    "customPropertyName2 = EXCLUDED.customPropertyName2, " +
                    "customPropertyName3 = EXCLUDED.customPropertyName3, " +
                    "customMultiline1 = EXCLUDED.customMultiline1, " +
                    "customMultiline2 = EXCLUDED.customMultiline2, " +
                    "customMultiline3 = EXCLUDED.customMultiline3, " +
                    "customSend1 = EXCLUDED.customSend1, " +
                    "customSend2 = EXCLUDED.customSend2, " +
                    "customSend3 = EXCLUDED.customSend3, " +
                    "sendDescription = EXCLUDED.sendDescription, " +
                    "passwordReset = EXCLUDED.passwordReset, " +
                    "passwordLength = EXCLUDED.passwordLength, " +
                    "passwordStrength = EXCLUDED.passwordStrength, " +
                    "idleLogout = EXCLUDED.idleLogout "
    })
    void saveMiscSettings(Settings settings);

    /** Saves the configuration for new devices and whether new devices are created, and no other setting. */
    @Insert({"INSERT INTO settings (createNewDevices, newDeviceConfigurationId, customerId) " +
            "VALUES (#{createNewDevices}, #{newDeviceConfigurationId}, #{customerId}) " +
            "ON CONFLICT ON CONSTRAINT settings_customer_unique DO UPDATE SET " +
            "createNewDevices = EXCLUDED.createNewDevices, newDeviceConfigurationId = EXCLUDED.newDeviceConfigurationId"})
    void saveNewDeviceSettings(Settings settings);

    /** Locks the customer's settings, which a code made without a configuration reads under a share lock. */
    @Select({"SELECT customerId FROM settings WHERE customerId = #{customerId} FOR UPDATE"})
    Integer lockSettings(@Param("customerId") int customerId);

    /**
     * Locks the customer's settings, as {@link #lockSettings}, and reads the configuration for new devices that codes
     * naming none use now: AgentEnrollmentTokenMapper.lockNewDeviceConfiguration's rule. Null when there is none.
     */
    @Select({"SELECT CASE WHEN s.createNewDevices THEN c.id END FROM settings s LEFT JOIN configurations c " +
            "ON c.id = s.newDeviceConfigurationId AND c.customerId = s.customerId " +
            "WHERE s.customerId = #{customerId} FOR UPDATE OF s"})
    Integer lockUsableNewDeviceConfiguration(@Param("customerId") int customerId);

    /** The customer's codes that name no configuration (so use the one for new devices) and still work at now. */
    String DEFAULT_CODES = "customerId = #{customerId} AND configurationId IS NULL AND " + AgentEnrollmentTokenMapper.LIVE;

    @Select({"SELECT count(*) FROM agentEnrollmentToken WHERE " + DEFAULT_CODES})
    int countDefaultCodes(@Param("customerId") int customerId, @Param("now") long now);

    @Update({"UPDATE agentEnrollmentToken SET revokedAt = #{now} WHERE " + DEFAULT_CODES})
    int stopDefaultCodes(@Param("customerId") int customerId, @Param("now") long now);

    @Select({"SELECT COUNT(*) FROM settings"})
    int getSettingsCount();

    @Insert({"${query}"})
    void executeRawQuery(String query);

    /**
     * Makes the current transaction one read-only snapshot: every later statement in it sees the data committed when
     * the first one ran. Must come first in the transaction, and lasts only for it.
     */
    @Update({"SET TRANSACTION ISOLATION LEVEL REPEATABLE READ, READ ONLY"})
    void snapshotTransaction();
}