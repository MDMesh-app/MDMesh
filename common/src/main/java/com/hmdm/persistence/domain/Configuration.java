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

package com.hmdm.persistence.domain;

import java.io.Serializable;
import java.util.List;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.swagger.annotations.ApiModel;
import io.swagger.annotations.ApiModelProperty;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;

import static com.hmdm.persistence.domain.DesktopHeader.NO_HEADER;
import static com.hmdm.persistence.domain.IconSize.SMALL;

@ApiModel(description = "An MDM configuration used on mobile device")
@JsonIgnoreProperties(ignoreUnknown = true)
public class Configuration implements CustomerData, Serializable {

    private static final long serialVersionUID = -7028146375054564719L;
    
    // This group of settings corresponds to common settings
    @ApiModelProperty("A configuration ID")
    private Integer id;
    @ApiModelProperty("A unique name of configuration")
    private String name;
    @ApiModelProperty("A description of configuration")
    private String description;
    @ApiModelProperty("The kiosk exit PIN the device asks for before leaving kiosk mode (stored as entered)")
    private String password;
    @ApiModelProperty(hidden = true)
    private int type;
    @ApiModelProperty("The configuration's applications. Answers carry null (GET /configurations/applications/{id} has "
            + "them); an update without them, or with null, keeps the stored ones")
    private List<Application> applications;
    @ApiModelProperty(hidden = true)
    private int customerId;
    @ApiModelProperty(value = "A flag indicating if application versions update is enabled", hidden = true)
    private final boolean autoUpdate = false;
    @ApiModelProperty("A flag indicating if status bar is locked")
    private boolean blockStatusBar;
    @ApiModelProperty(value = "A system update type. 0-Default, 1-Immediately, 2-Scheduled, 3-Postponed", allowableValues = "0,1,2,3")
    private int systemUpdateType;
    @ApiModelProperty(value = "A start time for system update period formatted as HH:MM. (If system update time is 2)")
    private String systemUpdateFrom;
    @ApiModelProperty(value = "An end time for system update period formatted as HH:MM. (If system update time is 2)")
    private String systemUpdateTo;
    @ApiModelProperty("A flag indicating if the application update must be scheduled")
    private boolean scheduleAppUpdate;
    @ApiModelProperty(value = "A start time for app update period formatted as HH:MM.")
    private String appUpdateFrom;
    @ApiModelProperty(value = "An end time for system update period formatted as HH:MM.")
    private String appUpdateTo;
    @ApiModelProperty("Limits downloading updates")
    private DownloadUpdatesType downloadUpdates = DownloadUpdatesType.UNLIMITED;

    @ApiModelProperty("A flag indicating if GPS is enabled on device")
    private Boolean gps;
    @ApiModelProperty("A flag indicating if Bluetooth is enabled on device")
    private Boolean bluetooth;
    @ApiModelProperty("Camera access: null = not managed, true = allow, false = block (sent as policies.camera)")
    private Boolean camera;
    @ApiModelProperty("Adding and removing accounts: null = not managed, true = allow, false = block (sent as policies.modifyAccounts)")
    private Boolean modifyAccounts;
    @ApiModelProperty("A flag indicating if Wi-Fi is enabled on device")
    private Boolean wifi;
    @ApiModelProperty("A flag indicating if Mobile Data is enabled on device")
    private Boolean mobileData;
    @ApiModelProperty("A flag indicating if USB storage is enabled on device")
    private Boolean usbStorage;
    @ApiModelProperty("A type of location tracking")
    private RequestUpdatesType requestUpdates = RequestUpdatesType.DONOTTRACK;
    @ApiModelProperty("A flag indicating if location permission shouldn't be granted")
    private Boolean disableLocation;
    @ApiModelProperty("Strategy of app permission auto-granting")
    private AppPermissionsType appPermissions = AppPermissionsType.GRANTALL;
    @ApiModelProperty("Push notification options")
    private String pushOptions;
    @ApiModelProperty("Keep-Alive time for MQTT connection")
    private Integer keepaliveTime;
    @ApiModelProperty("Brightness management flag. null: not managed, false: manual, true: auto")
    private Boolean autoBrightness;
    @ApiModelProperty("Brightness value (if manual), 0-255")
    private Integer brightness;
    @ApiModelProperty("A flag indicating if screen timeout is managed on device")
    private Boolean manageTimeout;
    @ApiModelProperty("Timeout value (in seconds)")
    private Integer timeout;
    @ApiModelProperty("A flag indicating if volume is locked on device")
    private Boolean lockVolume;
    @ApiModelProperty("A flag indicating if volume must be adjusted on device")
    private Boolean manageVolume;
    @ApiModelProperty("Volume value (in percents)")
    private Integer volume;
    @ApiModelProperty("Password requirements for the mobile device")
    private String passwordMode;
    @ApiModelProperty("Orientation lock: 0 - none, 1 - portrait, 2 - landscape")
    private Integer orientation;
    @ApiModelProperty("Flag enabling usage with default launcher")
    private Boolean runDefaultLauncher;
    @ApiModelProperty("Flag indicating if screenshots are disabled on the device")
    private Boolean disableScreenshots;
    @ApiModelProperty("Flag indicating if factory reset is disabled on the device")
    private Boolean disableFactoryReset;
    @ApiModelProperty("Flag indicating if rebooting into Safe Mode is disabled on the device")
    private Boolean disableSafeBoot;
    @ApiModelProperty("Block volume changes while in kiosk (Android mutes the device meanwhile); sent as kiosk.features.lockVolume")
    private Boolean kioskLockVolume;
    @ApiModelProperty("Wi-Fi radio: null = not managed, true = turn on, false = turn off (sent as policies.wifiRadio)")
    private Boolean wifiRadio;
    @ApiModelProperty("Location services: null = not managed, true = turn on, false = turn off (sent as policies.locationServices)")
    private Boolean locationServices;
    /**
     * Console-only instruction for changing Location-services management. Not persisted: omitted saves keep the
     * stored policy so an older client cannot accidentally release it.
     */
    @ApiModelProperty(value = "How to update Location services: keep, on, off, or notManaged",
            allowableValues = "keep,on,off,notManaged")
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private String locationServicesAction;
    @ApiModelProperty("Agent connectivity: null = not managed, adaptive = battery-saver, alwaysOn = always connected (connectivity.mode)")
    private String connectivityMode;
    @ApiModelProperty("Organization name shown on the device (Settings, quick settings footer): null or blank = not managed, at most 100 characters (organization.name)")
    private String organizationName;
    @ApiModelProperty("Short support message shown when a blocked setting is tapped: null or blank = not managed, at most 200 characters (organization.supportMessage)")
    private String organizationSupportMessage;
    @ApiModelProperty("Text on the lock screen: null or blank = not managed, at most 200 characters (organization.lockScreenInfo)")
    private String organizationLockScreenInfo;
    @ApiModelProperty("Server plugins' and console extensions' data, by namespace (an extension id, or <id>.<name>), each "
            + "a JSON object (com.hmdm.extension.ConfigurationExtensions). A save without it, or with null, keeps what is "
            + "stored; with it, replaces it whole. Only one configuration's GET returns it: the lists leave it out")
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private ObjectNode extensions;
    @ApiModelProperty("Flag indicating if auto-started apps should be kept in the foreground")
    private Boolean autostartForeground;
    @ApiModelProperty("Time zone settings: null for using default settings, auto for automatic time zone, or Olson time zone string")
    private String timeZone;
    @ApiModelProperty("Allowed classes, separated by comma")
    private String allowedClasses;
    @ApiModelProperty("New server URL used to migrate to another server")
    private String newServerUrl;
    @ApiModelProperty("Flag disabling safe settings")
    private Boolean lockSafeSettings;
    @ApiModelProperty("Flag enabling permissive mode")
    private Boolean permissive;
    @ApiModelProperty("Flag enabling the kiosk exit button")
    private Boolean kioskExit;
    @ApiModelProperty("Show WiFi settings if there's a connection error, also in Kiosk mode")
    private Boolean showWifi;

    // This group of settings corresponds to MDM settings
    @ApiModelProperty("A package ID for main application")
    private Integer mainAppId;
    @ApiModelProperty("A package ID for event receiving component")
    private String eventReceivingComponent;
    @ApiModelProperty("A flag indicating if MDM is operating in kiosk mode")
    private boolean kioskMode;
    @ApiModelProperty("A package ID for content application")
    private Integer contentAppId;
    @ApiModelProperty("WiFi SSID for provisioning")
    private String wifiSSID;
    @ApiModelProperty("WiFi password for provisioning")
    private String wifiPassword;
    @ApiModelProperty("WiFi security type for provisioning: NONE/WPA/WEP/EAP")
    private String wifiSecurityType;
    @ApiModelProperty("Device encryption")
    private boolean encryptDevice;
    @ApiModelProperty("Additional QR code parameters")
    private String qrParameters;
    @ApiModelProperty("Admin extras in QR code")
    private String adminExtras;
    @ApiModelProperty("Prefer mobile data for provisioning")
    private boolean mobileEnrollment;
    @ApiModelProperty("Flag enabling Home button in kiosk mode")
    private Boolean kioskHome;
    @ApiModelProperty("Flag enabling Recents button in kiosk mode")
    private Boolean kioskRecents;
    @ApiModelProperty("Flag enabling notifications in kiosk mode")
    private Boolean kioskNotifications;
    @ApiModelProperty("Flag enabling system info in kiosk mode")
    private Boolean kioskSystemInfo;
    @ApiModelProperty("Flag enabling lock screen in kiosk mode")
    private Boolean kioskKeyguard;
    @ApiModelProperty("Flag locking power button in kiosk mode")
    private Boolean kioskLockButtons;
    @ApiModelProperty("Flag forcing screen to be on in kiosk mode")
    private Boolean kioskScreenOn;
    @ApiModelProperty("Overridden launcher URL")
    private String launcherUrl;
    @ApiModelProperty("Additional comma separated restrictions in MDM mode")
    private String restrictions;

    // This group of settings corresponds to Design settings
    private boolean useDefaultDesignSettings;
    @ApiModelProperty("A background color to use when running MDM application")
    private String backgroundColor;
    @ApiModelProperty("A text color to use when running MDM application")
    private String textColor;
    @ApiModelProperty("The legacy launcher wallpaper URL; with a kiosk background image, the URL the server set "
            + "for its uploaded file. Another URL drops that image (see backgroundImageAction)")
    private String backgroundImageUrl;
    @ApiModelProperty("Uploaded file used as the kiosk background image (PNG, JPEG or WebP, at most 10 MB and "
            + "16 megapixels; needs agent 0.5.0)")
    private Integer backgroundImageFileId;
    @ApiModelProperty(hidden = true)
    private String backgroundImageSha256;
    @ApiModelProperty("How the kiosk background image fills the screen: fill (cropped, the default; null) or fit (whole, letterboxed)")
    private String backgroundImageFit;
    @ApiModelProperty("Focal point of the kiosk background image, 0..1 across the image (null: the centre, 0.5); fill only")
    private Double backgroundImageFocalX;
    @ApiModelProperty("Focal point of the kiosk background image, 0..1 down the image (null: the centre, 0.5); fill only")
    private Double backgroundImageFocalY;
    /**
     * Console-only instruction for saving a managed kiosk background image. This is deliberately not persisted:
     * omitted means keep the stored image, while replace and remove are explicit user actions.
     */
    @ApiModelProperty(value = "How to update the managed kiosk background image: keep, replace, or remove",
            allowableValues = "keep,replace,remove")
    private String backgroundImageAction;
    @ApiModelProperty("A size of the icons to use when running MDM application")
    private IconSize iconSize = SMALL;
    @ApiModelProperty("A type of desktop header to use when running MDM application")
    private DesktopHeader desktopHeader = NO_HEADER;
    @ApiModelProperty("Desktop header template")
    private String desktopHeaderTemplate;
    @ApiModelProperty("If checked, the data of the device status bar (time, battery, etc) are displayed by the legacy launcher")
    private boolean displayStatus;

    // An unique key used for retrieving the QR code for configuration
    @ApiModelProperty(hidden = true)
    private String qrCodeKey;

    @ApiModelProperty("A list of settings for applications set for configuration")
    private List<ApplicationSetting> applicationSettings;

    /** Explicit managed runtime permissions. Null on an update preserves rules for older console clients. */
    private List<ManagedAppPermission> managedAppPermissions;

    @ApiModelProperty("A list of files to be used on devices")
    private List<ConfigurationFile> files;

    @ApiModelProperty("The parameters for using applications set for configuration")
    private List<ConfigurationApplicationParameters> applicationUsageParameters;

    @ApiModelProperty(hidden = true)
    private boolean selected;
    @ApiModelProperty(hidden = true)
    private String baseUrl;
    @ApiModelProperty(hidden = true)
    private List<Integer> filesToRemove;

    @ApiModelProperty(hidden = true)
    private String defaultFilePath;

    public Configuration() {
    }

    public Integer getId() {
        return this.id;
    }

    public void setId(Integer id) {
        this.id = id;
    }

    public String getName() {
        return this.name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getDescription() {
        return this.description;
    }

    public void setDescription(String description) {
        this.description = description;
    }

    public List<Application> getApplications() {
        return this.applications;
    }

    public void setApplications(List<Application> applications) {
        this.applications = applications;
    }

    public int getType() {
        return this.type;
    }

    public void setType(int type) {
        this.type = type;
    }

    public String getPassword() {
        return this.password;
    }

    public void setPassword(String password) {
        this.password = password;
    }

    /** The kiosk exit PIN older installs seeded into every configuration (and copies of them inherited). */
    public static final String DEFAULT_KIOSK_PIN = "12345678";

    /**
     * True while the kiosk exit PIN ({@link #getPassword()}) is still {@link #DEFAULT_KIOSK_PIN}, so the console can
     * ask for a new one. Derived and read-only: a value sent back on save is ignored.
     */
    @ApiModelProperty(value = "Whether the kiosk exit PIN is still the old default 12345678", readOnly = true)
    public boolean isDefaultKioskPin() {
        return DEFAULT_KIOSK_PIN.equals(this.password);
    }

    /**
     * True when the kiosk exit PIN was saved before the 6-to-12-digit rule and doesn't follow it
     * ({@link com.hmdm.util.KioskExitPin#legacy}). Devices keep taking it; the console asks for a new one. Derived and
     * read-only, like {@link #isDefaultKioskPin()}.
     */
    @ApiModelProperty(value = "Whether the kiosk exit PIN doesn't follow the 6-to-12-digit rule (saved before it)",
            readOnly = true)
    public boolean isLegacyKioskPin() {
        return com.hmdm.util.KioskExitPin.legacy(this.password);
    }

    public boolean isSelected() {
        return selected;
    }

    public void setSelected(boolean selected) {
        this.selected = selected;
    }

    public String getBackgroundColor() {
        return backgroundColor;
    }

    public void setBackgroundColor(String backgroundColor) {
        this.backgroundColor = backgroundColor;
    }

    public String getTextColor() {
        return textColor;
    }

    public void setTextColor(String textColor) {
        this.textColor = textColor;
    }

    public String getBackgroundImageUrl() {
        return backgroundImageUrl;
    }

    public void setBackgroundImageUrl(String backgroundImageUrl) {
        this.backgroundImageUrl = backgroundImageUrl;
    }

    public Integer getBackgroundImageFileId() {
        return backgroundImageFileId;
    }

    public void setBackgroundImageFileId(Integer backgroundImageFileId) {
        this.backgroundImageFileId = backgroundImageFileId;
    }

    public String getBackgroundImageFit() {
        return backgroundImageFit;
    }

    public void setBackgroundImageFit(String backgroundImageFit) {
        this.backgroundImageFit = backgroundImageFit;
    }

    public Double getBackgroundImageFocalX() {
        return backgroundImageFocalX;
    }

    public void setBackgroundImageFocalX(Double backgroundImageFocalX) {
        this.backgroundImageFocalX = backgroundImageFocalX;
    }

    public Double getBackgroundImageFocalY() {
        return backgroundImageFocalY;
    }

    public void setBackgroundImageFocalY(Double backgroundImageFocalY) {
        this.backgroundImageFocalY = backgroundImageFocalY;
    }

    public String getBackgroundImageSha256() {
        return backgroundImageSha256;
    }

    public void setBackgroundImageSha256(String backgroundImageSha256) {
        this.backgroundImageSha256 = backgroundImageSha256;
    }

    public String getBackgroundImageAction() {
        return backgroundImageAction;
    }

    public void setBackgroundImageAction(String backgroundImageAction) {
        this.backgroundImageAction = backgroundImageAction;
    }

    public IconSize getIconSize() {
        return iconSize;
    }

    public void setIconSize(IconSize iconSize) {
        this.iconSize = iconSize;
    }

    public DesktopHeader getDesktopHeader() {
        return desktopHeader;
    }

    public void setDesktopHeader(DesktopHeader desktopHeader) {
        this.desktopHeader = desktopHeader;
    }

    public String getDesktopHeaderTemplate() {
        return desktopHeaderTemplate;
    }

    public void setDesktopHeaderTemplate(String desktopHeaderTemplate) {
        this.desktopHeaderTemplate = desktopHeaderTemplate;
    }

    public boolean isDisplayStatus() {
        return displayStatus;
    }

    public void setDisplayStatus(boolean displayStatus) {
        this.displayStatus = displayStatus;
    }

    public boolean isUseDefaultDesignSettings() {
        return useDefaultDesignSettings;
    }

    @Override
    public int getCustomerId() {
        return customerId;
    }

    @Override
    public void setCustomerId(int customerId) {
        this.customerId = customerId;
    }

    public Boolean getGps() {
        return gps;
    }

    public void setGps(Boolean gps) {
        this.gps = gps;
    }

    public Boolean getBluetooth() {
        return bluetooth;
    }

    public void setBluetooth(Boolean bluetooth) {
        this.bluetooth = bluetooth;
    }

    public Boolean getCamera() {
        return camera;
    }

    public void setCamera(Boolean camera) {
        this.camera = camera;
    }

    public Boolean getModifyAccounts() {
        return modifyAccounts;
    }

    public void setModifyAccounts(Boolean modifyAccounts) {
        this.modifyAccounts = modifyAccounts;
    }

    public Boolean getWifi() {
        return wifi;
    }

    public void setWifi(Boolean wifi) {
        this.wifi = wifi;
    }

    public Boolean getMobileData() {
        return mobileData;
    }

    public void setMobileData(Boolean mobileData) {
        this.mobileData = mobileData;
    }

    public void setUseDefaultDesignSettings(boolean useDefaultDesignSettings) {
        this.useDefaultDesignSettings = useDefaultDesignSettings;
    }

    public Integer getMainAppId() {
        return mainAppId;
    }

    public void setMainAppId(Integer mainAppId) {
        this.mainAppId = mainAppId;
    }

    public Integer getContentAppId() {
        return contentAppId;
    }

    public void setContentAppId(Integer contentAppId) {
        this.contentAppId = contentAppId;
    }

    public String getEventReceivingComponent() {
        return eventReceivingComponent;
    }

    public void setEventReceivingComponent(String eventReceivingComponent) {
        this.eventReceivingComponent = eventReceivingComponent;
    }

    public boolean isKioskMode() {
        return kioskMode;
    }

    public void setKioskMode(boolean kioskMode) {
        this.kioskMode = kioskMode;
    }

    public String getQrCodeKey() {
        return qrCodeKey;
    }

    public void setQrCodeKey(String qrCodeKey) {
        this.qrCodeKey = qrCodeKey;
    }

    public String getWifiSSID() {
        return wifiSSID;
    }

    public void setWifiSSID(String wifiSSID) {
        this.wifiSSID = wifiSSID;
    }

    public String getWifiPassword() {
        return wifiPassword;
    }

    public void setWifiPassword(String wifiPassword) {
        this.wifiPassword = wifiPassword;
    }

    public String getWifiSecurityType() {
        return wifiSecurityType;
    }

    public void setWifiSecurityType(String wifiSecurityType) {
        this.wifiSecurityType = wifiSecurityType;
    }

    public boolean isEncryptDevice() {
        return encryptDevice;
    }

    public void setEncryptDevice(boolean encryptDevice) {
        this.encryptDevice = encryptDevice;
    }

    public String getQrParameters() {
        return qrParameters;
    }

    public void setQrParameters(String qrParameters) {
        this.qrParameters = qrParameters;
    }

    public String getAdminExtras() {
        return adminExtras;
    }

    public void setAdminExtras(String adminExtras) {
        this.adminExtras = adminExtras;
    }

    public boolean isMobileEnrollment() {
        return mobileEnrollment;
    }

    public void setMobileEnrollment(boolean mobileEnrollment) {
        this.mobileEnrollment = mobileEnrollment;
    }

    public Boolean getKioskHome() {
        return kioskHome;
    }

    public void setKioskHome(Boolean kioskHome) {
        this.kioskHome = kioskHome;
    }

    public Boolean getKioskRecents() {
        return kioskRecents;
    }

    public void setKioskRecents(Boolean kioskRecents) {
        this.kioskRecents = kioskRecents;
    }

    public Boolean getKioskNotifications() {
        return kioskNotifications;
    }

    public void setKioskNotifications(Boolean kioskNotifications) {
        this.kioskNotifications = kioskNotifications;
    }

    public Boolean getKioskSystemInfo() {
        return kioskSystemInfo;
    }

    public void setKioskSystemInfo(Boolean kioskSystemInfo) {
        this.kioskSystemInfo = kioskSystemInfo;
    }

    public Boolean getKioskKeyguard() {
        return kioskKeyguard;
    }

    public void setKioskKeyguard(Boolean kioskKeyguard) {
        this.kioskKeyguard = kioskKeyguard;
    }

    public Boolean getKioskLockButtons() {
        return kioskLockButtons;
    }

    public void setKioskLockButtons(Boolean kioskLockButtons) {
        this.kioskLockButtons = kioskLockButtons;
    }

    public Boolean getKioskScreenOn() {
        return kioskScreenOn;
    }

    public void setKioskScreenOn(Boolean kioskScreenOn) {
        this.kioskScreenOn = kioskScreenOn;
    }

    public String getLauncherUrl() {
        return launcherUrl;
    }

    public void setLauncherUrl(String launcherUrl) {
        this.launcherUrl = launcherUrl;
    }

    public String getRestrictions() {
        return restrictions;
    }

    public void setRestrictions(String restrictions) {
        this.restrictions = restrictions;
    }

    public String getBaseUrl() {
        return baseUrl;
    }

    public void setBaseUrl(String baseUrl) {
        this.baseUrl = baseUrl;
    }

    public boolean isAutoUpdate() {
        return autoUpdate;
    }

//    public void setAutoUpdate(boolean autoUpdate) {
//        this.autoUpdate = autoUpdate;
//    }

    public boolean isBlockStatusBar() {
        return blockStatusBar;
    }

    public void setBlockStatusBar(boolean blockStatusBar) {
        this.blockStatusBar = blockStatusBar;
    }

    public int getSystemUpdateType() {
        return systemUpdateType;
    }

    public void setSystemUpdateType(int systemUpdateType) {
        this.systemUpdateType = systemUpdateType;
    }

    public String getSystemUpdateFrom() {
        return systemUpdateFrom;
    }

    public void setSystemUpdateFrom(String systemUpdateFrom) {
        this.systemUpdateFrom = systemUpdateFrom;
    }

    public String getSystemUpdateTo() {
        return systemUpdateTo;
    }

    public void setSystemUpdateTo(String systemUpdateTo) {
        this.systemUpdateTo = systemUpdateTo;
    }

    public boolean isScheduleAppUpdate() {
        return scheduleAppUpdate;
    }

    public void setScheduleAppUpdate(boolean scheduleAppUpdate) {
        this.scheduleAppUpdate = scheduleAppUpdate;
    }

    public String getAppUpdateFrom() {
        return appUpdateFrom;
    }

    public void setAppUpdateFrom(String appUpdateFrom) {
        this.appUpdateFrom = appUpdateFrom;
    }

    public String getAppUpdateTo() {
        return appUpdateTo;
    }

    public void setAppUpdateTo(String appUpdateTo) {
        this.appUpdateTo = appUpdateTo;
    }

    public DownloadUpdatesType getDownloadUpdates() {
        return downloadUpdates;
    }

    public void setDownloadUpdates(DownloadUpdatesType downloadUpdates) {
        this.downloadUpdates = downloadUpdates;
    }

    public List<ApplicationSetting> getApplicationSettings() {
        return applicationSettings;
    }

    public void setApplicationSettings(List<ApplicationSetting> applicationSettings) {
        this.applicationSettings = applicationSettings;
    }

    public List<ManagedAppPermission> getManagedAppPermissions() { return managedAppPermissions; }
    public void setManagedAppPermissions(List<ManagedAppPermission> managedAppPermissions) { this.managedAppPermissions = managedAppPermissions; }

    public List<ConfigurationApplicationParameters> getApplicationUsageParameters() {
        return applicationUsageParameters;
    }

    public void setApplicationUsageParameters(List<ConfigurationApplicationParameters> applicationUsageParameters) {
        this.applicationUsageParameters = applicationUsageParameters;
    }

    public Boolean getUsbStorage() {
        return usbStorage;
    }

    public void setUsbStorage(Boolean usbStorage) {
        this.usbStorage = usbStorage;
    }

    public RequestUpdatesType getRequestUpdates() {
        return requestUpdates;
    }

    public void setRequestUpdates(RequestUpdatesType requestUpdates) {
        this.requestUpdates = requestUpdates;
    }

    public Boolean getDisableLocation() {
        return disableLocation;
    }

    public void setDisableLocation(Boolean disableLocation) {
        this.disableLocation = disableLocation;
    }

    public AppPermissionsType getAppPermissions() {
        return appPermissions;
    }

    public void setAppPermissions(AppPermissionsType appPermissions) {
        this.appPermissions = appPermissions;
    }

    public String getPushOptions() {
        return pushOptions;
    }

    public void setPushOptions(String pushOptions) {
        this.pushOptions = pushOptions;
    }

    public Integer getKeepaliveTime() {
        return keepaliveTime;
    }

    public void setKeepaliveTime(Integer keepaliveTime) {
        this.keepaliveTime = keepaliveTime;
    }

    public Boolean getAutoBrightness() {
        return autoBrightness;
    }

    public void setAutoBrightness(Boolean autoBrightness) {
        this.autoBrightness = autoBrightness;
    }

    public Integer getBrightness() {
        return brightness;
    }

    public void setBrightness(Integer brightness) {
        this.brightness = brightness;
    }

    public Boolean getManageTimeout() {
        return manageTimeout;
    }

    public void setManageTimeout(Boolean manageTimeout) {
        this.manageTimeout = manageTimeout;
    }

    public Integer getTimeout() {
        return timeout;
    }

    public void setTimeout(Integer timeout) {
        this.timeout = timeout;
    }

    public Boolean getLockVolume() {
        return lockVolume;
    }

    public void setLockVolume(Boolean lockVolume) {
        this.lockVolume = lockVolume;
    }

    public Boolean getManageVolume() {
        return manageVolume;
    }

    public void setManageVolume(Boolean manageVolume) {
        this.manageVolume = manageVolume;
    }

    public Integer getVolume() {
        return volume;
    }

    public void setVolume(Integer volume) {
        this.volume = volume;
    }

    public String getPasswordMode() {
        return passwordMode;
    }

    public void setPasswordMode(String passwordMode) {
        this.passwordMode = passwordMode;
    }

    public Integer getOrientation() {
        return orientation;
    }

    public void setOrientation(Integer orientation) {
        this.orientation = orientation;
    }

    public Boolean getRunDefaultLauncher() {
        return runDefaultLauncher;
    }

    public void setRunDefaultLauncher(Boolean runDefaultLauncher) {
        this.runDefaultLauncher = runDefaultLauncher;
    }

    public Boolean getDisableScreenshots() {
        return disableScreenshots;
    }

    public void setDisableScreenshots(Boolean disableScreenshots) {
        this.disableScreenshots = disableScreenshots;
    }

    public Boolean getAutostartForeground() {
        return autostartForeground;
    }

    public void setAutostartForeground(Boolean autostartForeground) {
        this.autostartForeground = autostartForeground;
    }

    public String getTimeZone() {
        return timeZone;
    }

    public void setTimeZone(String timeZone) {
        this.timeZone = timeZone;
    }

    public String getAllowedClasses() {
        return allowedClasses;
    }

    public void setAllowedClasses(String allowedClasses) {
        this.allowedClasses = allowedClasses;
    }

    public String getNewServerUrl() {
        return newServerUrl;
    }

    public void setNewServerUrl(String newServerUrl) {
        this.newServerUrl = newServerUrl;
    }

    public Boolean getLockSafeSettings() {
        return lockSafeSettings;
    }

    public void setLockSafeSettings(Boolean lockSafeSettings) {
        this.lockSafeSettings = lockSafeSettings;
    }

    public Boolean getPermissive() {
        return permissive;
    }

    public void setPermissive(Boolean permissive) {
        this.permissive = permissive;
    }

    public Boolean getKioskExit() {
        return kioskExit;
    }

    public void setKioskExit(Boolean kioskExit) {
        this.kioskExit = kioskExit;
    }

    public Boolean getShowWifi() {
        return showWifi;
    }

    public void setShowWifi(Boolean showWifi) {
        this.showWifi = showWifi;
    }

    public List<ConfigurationFile> getFiles() {
        return files;
    }

    public void setFiles(List<ConfigurationFile> files) {
        this.files = files;
    }

    public List<Integer> getFilesToRemove() {
        return filesToRemove;
    }

    public void setFilesToRemove(List<Integer> filesToRemove) {
        this.filesToRemove = filesToRemove;
    }

    public String getDefaultFilePath() {
        return defaultFilePath;
    }

    public void setDefaultFilePath(String defaultFilePath) {
        this.defaultFilePath = defaultFilePath;
    }
    public Boolean getDisableFactoryReset() {
        return disableFactoryReset;
    }

    public void setDisableFactoryReset(Boolean disableFactoryReset) {
        this.disableFactoryReset = disableFactoryReset;
    }

    public Boolean getDisableSafeBoot() {
        return disableSafeBoot;
    }

    public void setDisableSafeBoot(Boolean disableSafeBoot) {
        this.disableSafeBoot = disableSafeBoot;
    }

    public Boolean getKioskLockVolume() {
        return kioskLockVolume;
    }

    public void setKioskLockVolume(Boolean kioskLockVolume) {
        this.kioskLockVolume = kioskLockVolume;
    }

    public Boolean getWifiRadio() {
        return wifiRadio;
    }

    public void setWifiRadio(Boolean wifiRadio) {
        this.wifiRadio = wifiRadio;
    }

    public Boolean getLocationServices() {
        return locationServices;
    }

    public void setLocationServices(Boolean locationServices) {
        this.locationServices = locationServices;
    }

    public String getLocationServicesAction() {
        return locationServicesAction;
    }

    public void setLocationServicesAction(String locationServicesAction) {
        this.locationServicesAction = locationServicesAction;
    }

    public String getConnectivityMode() {
        return connectivityMode;
    }

    public void setConnectivityMode(String connectivityMode) {
        this.connectivityMode = connectivityMode;
    }

    public String getOrganizationName() {
        return organizationName;
    }

    public void setOrganizationName(String organizationName) {
        this.organizationName = organizationName;
    }

    public String getOrganizationSupportMessage() {
        return organizationSupportMessage;
    }

    public void setOrganizationSupportMessage(String organizationSupportMessage) {
        this.organizationSupportMessage = organizationSupportMessage;
    }

    public String getOrganizationLockScreenInfo() {
        return organizationLockScreenInfo;
    }

    public void setOrganizationLockScreenInfo(String organizationLockScreenInfo) {
        this.organizationLockScreenInfo = organizationLockScreenInfo;
    }

    public ObjectNode getExtensions() {
        return extensions;
    }

    public void setExtensions(ObjectNode extensions) {
        this.extensions = extensions;
    }

    public Configuration newCopy() {
        Configuration copy = new Configuration();

        copy.setDescription(getDescription());
        copy.setName(getName());
        copy.setApplications(getApplications());
        copy.setApplicationSettings(getApplicationSettings());
        // Same applications, so the same app ids: a copy keeps the app permission rules.
        copy.setManagedAppPermissions(getManagedAppPermissions() == null ? null
                : new java.util.ArrayList<ManagedAppPermission>(getManagedAppPermissions()));
        copy.setApplicationUsageParameters(getApplicationUsageParameters());
        copy.setFiles(getFiles());
        copy.setPassword(getPassword());
        copy.setType(getType());
        copy.setCustomerId(getCustomerId());
//        copy.setAutoUpdate(isAutoUpdate());
        copy.setBlockStatusBar(isBlockStatusBar());
        copy.setSystemUpdateType(getSystemUpdateType());
        copy.setSystemUpdateFrom(getSystemUpdateFrom());
        copy.setSystemUpdateTo(getSystemUpdateTo());
        copy.setScheduleAppUpdate(isScheduleAppUpdate());
        copy.setAppUpdateFrom(getAppUpdateFrom());
        copy.setAppUpdateTo(getAppUpdateTo());
        copy.setDownloadUpdates(getDownloadUpdates());

        copy.setMainAppId(getMainAppId());
        copy.setContentAppId(getContentAppId());
        copy.setEventReceivingComponent(getEventReceivingComponent());
        copy.setKioskMode(isKioskMode());
        copy.setWifiSSID(getWifiSSID());
        copy.setWifiPassword(getWifiPassword());
        copy.setWifiSecurityType(getWifiSecurityType());
        copy.setEncryptDevice(isEncryptDevice());
        copy.setQrParameters(getQrParameters());
        copy.setAdminExtras(getAdminExtras());
        copy.setMobileEnrollment(isMobileEnrollment());
        copy.setKioskHome(getKioskHome());
        copy.setKioskRecents(getKioskRecents());
        copy.setKioskScreenOn(getKioskScreenOn());
        copy.setLauncherUrl(getLauncherUrl());
        copy.setKioskNotifications(getKioskNotifications());
        copy.setKioskSystemInfo(getKioskSystemInfo());
        copy.setKioskKeyguard(getKioskKeyguard());
        copy.setKioskLockButtons(getKioskLockButtons());
        copy.setRestrictions(getRestrictions());

        copy.setGps(getGps());
        copy.setBluetooth(getBluetooth());
        copy.setCamera(getCamera());
        copy.setModifyAccounts(getModifyAccounts());
        copy.setWifi(getWifi());
        copy.setMobileData(getMobileData());
        copy.setUsbStorage(getUsbStorage());
        copy.setRequestUpdates(getRequestUpdates());
        copy.setDisableLocation(getDisableLocation());
        copy.setAppPermissions(getAppPermissions());
        copy.setPushOptions(getPushOptions());
        copy.setKeepaliveTime(getKeepaliveTime());
        copy.setAutoBrightness(getAutoBrightness());
        copy.setBrightness(getBrightness());
        copy.setManageTimeout(getManageTimeout());
        copy.setTimeout(getTimeout());
        copy.setLockVolume(getLockVolume());
        copy.setManageVolume(getManageVolume());
        copy.setVolume(getVolume());
        copy.setPasswordMode(getPasswordMode());
        copy.setOrientation(getOrientation());
        copy.setRunDefaultLauncher(getRunDefaultLauncher());
        copy.setDisableScreenshots(getDisableScreenshots());
        copy.setAutostartForeground(getAutostartForeground());
        copy.setTimeZone(getTimeZone());
        copy.setAllowedClasses(getAllowedClasses());
        copy.setNewServerUrl(getNewServerUrl());
        copy.setLockSafeSettings(getLockSafeSettings());
        copy.setPermissive(getPermissive());
        copy.setKioskExit(getKioskExit());
        copy.setShowWifi(getShowWifi());

        copy.setUseDefaultDesignSettings(isUseDefaultDesignSettings());
        copy.setBackgroundColor(getBackgroundColor());
        copy.setTextColor(getTextColor());
        copy.setBackgroundImageUrl(getBackgroundImageUrl());
        copy.setBackgroundImageFileId(getBackgroundImageFileId());
        copy.setBackgroundImageSha256(getBackgroundImageSha256());
        copy.setBackgroundImageFit(getBackgroundImageFit());
        copy.setBackgroundImageFocalX(getBackgroundImageFocalX());
        copy.setBackgroundImageFocalY(getBackgroundImageFocalY());
        copy.setIconSize(getIconSize());
        copy.setDesktopHeader(getDesktopHeader());
        copy.setDesktopHeaderTemplate(getDesktopHeaderTemplate());
        copy.setDisplayStatus(isDisplayStatus());

        copy.setDefaultFilePath(getDefaultFilePath());
        copy.setDisableFactoryReset(getDisableFactoryReset());
        copy.setDisableSafeBoot(getDisableSafeBoot());
        copy.setKioskLockVolume(getKioskLockVolume());
        copy.setWifiRadio(getWifiRadio());
        copy.setLocationServices(getLocationServices());
        copy.setConnectivityMode(getConnectivityMode());
        copy.setOrganizationName(getOrganizationName());
        copy.setOrganizationSupportMessage(getOrganizationSupportMessage());
        copy.setOrganizationLockScreenInfo(getOrganizationLockScreenInfo());
        copy.setExtensions(getExtensions() == null ? null : getExtensions().deepCopy());

        return copy;
    }
}
