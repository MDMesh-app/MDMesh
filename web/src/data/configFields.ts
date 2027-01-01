import { defineMessages, type MessageDescriptor } from 'react-intl';
import type { Configuration } from '../api/configurations';

// Field schema for the configuration editor. The main editor shows what the MDMesh agent applies
// (plus the provisioning Wi-Fi and extra parameters the enrollment QR reads, and template metadata);
// every other field sits in one collapsed "Legacy launcher settings" section. Field keys are the
// exact Configuration JSON properties (see com.hmdm.persistence.domain.Configuration) or keys inside
// `config.policies` when `storage === 'policies'`. The editor round-trips the whole object on save,
// so a field that is hidden, or not listed here at all, keeps its stored value.
//
// type:
//   text/textarea/password/color/time → string input
//   int    → number
//   enum   → <select> from options
//   switch → plain boolean (Java primitive; false default)
//   tri    → nullable Boolean with three segments (see `segments`)
//   flag   → nullable Boolean where null means the same as false on the device: a checkbox, or two
//            segments when `flagLabels` is set. Turning it off restores a stored null, so opening and
//            saving never turns null into false (that would change the config revision).
//   app    → application version id selector (mainAppId / contentAppId)

export type FieldType =
  | 'text' | 'textarea' | 'password' | 'int' | 'enum'
  | 'switch' | 'tri' | 'flag' | 'time' | 'color' | 'app';

export type FieldGroup =
  | 'Identity' | 'Apps' | 'Kiosk' | 'Kiosk appearance' | 'Network' | 'Restrictions' | 'Enrollment'
  | 'Security' | 'Display' | 'Updates' | 'Advanced';

/** Where a configuration field is read; matches `common/src/test/resources/config-field-use.json`. */
export type FieldUse = 'agent' | 'enroll' | 'meta' | 'legacy';

export type ConfigSectionAnchor = 'identity' | 'apps' | 'updates' | 'kiosk' | 'network' | 'security' | 'enrollment';

/** Points a legacy launcher row to the shipped MDMesh setting or section that replaces it. */
export interface FieldReplacement {
  /** Real `CONFIG_FIELDS` key or core configuration section id (`CORE_CONFIG`). */
  target: string;
  /** Core configuration section anchor to navigate to. */
  section: ConfigSectionAnchor;
  /** Plain-English name of the replacement feature. */
  label: string;
  /** Translatable label descriptor formatted via react-intl. */
  labelMessage: MessageDescriptor;
}

export interface FieldOption {
  value: string | number;
  label: string;
}

export interface TriSegment {
  value: boolean | null;
  label: string;
  /** Translatable segment label descriptor; when set, the editor formats this via react-intl. */
  labelMessage?: MessageDescriptor;
}

export type FieldStorage = 'column' | 'policies';

export type PolicyHazard = 'adb' | 'usb' | 'lockout' | 'clock';

export interface FieldDef {
  key: string;
  /** Where the field is read: MDMesh agent (`agent`), enrollment QR (`enroll`), metadata (`meta`), or legacy launcher (`legacy`). */
  use: FieldUse;
  /** Where the field is stored on Configuration: top-level column (default) or inside `config.policies`. */
  storage?: FieldStorage;
  /** Key inside `config.policies` when `storage === 'policies'` and it differs from `key`. */
  policyKey?: string;
  /** Operational hazard warning shown under the row when set. */
  hazard?: PolicyHazard;
  /** The policy key config.apply sends for it, when not `key`: the inverted `disable*` fields (`screenshots`). */
  wire?: string;
  label: string;
  /** Translatable label descriptor; when set, the editor formats this via react-intl. */
  labelMessage?: MessageDescriptor;
  type: FieldType;
  group: FieldGroup;
  /** One line, at most 80 characters. */
  help: string;
  /** Translatable one-line help descriptor; when set, the editor formats this via react-intl. */
  helpMessage?: MessageDescriptor;
  /** The longer explanation, behind "Learn more". */
  more?: string;
  /** Translatable longer explanation descriptor; when set, the editor formats this via react-intl. */
  moreMessage?: MessageDescriptor;
  /** The agent version a setting needs, shown as a tag ("Agent 0.3.4+"); older agents ignore it. */
  agent?: string;
  /** Minimum Android API level required for this setting (e.g. 28 for Android 9, 26 for Android 8.0). */
  minApi?: number;
  /** Takes effect only while kiosk mode is on. */
  kioskOnly?: boolean;
  /** Shipped MDMesh replacement for a legacy launcher row. */
  replacedBy?: FieldReplacement;
  options?: FieldOption[];
  /** enum: the option an unset value acts as. The empty choice is named after it, "WPA/WPA2 (default)", not "—". */
  unsetAs?: string | number;
  /** tri: the segments in display order. Default: Not managed / On / Off. */
  segments?: TriSegment[];
  /** flag: [label for off/null, label for true]; renders two segments instead of a checkbox. */
  flagLabels?: [string, string];
  min?: number;
  max?: number;
}

/** Policy where true = allowed, false = blocked. */
const ALLOW_BLOCK: TriSegment[] = [
  { value: null, label: 'Not managed' }, { value: true, label: 'Allow' }, { value: false, label: 'Block' },
];
/** Policy stored as "disableX": true = blocked, false = allowed. */
const ALLOW_BLOCK_INVERTED: TriSegment[] = [
  { value: null, label: 'Not managed' }, { value: false, label: 'Allow' }, { value: true, label: 'Block' },
];
export const DEFAULT_SEGMENTS: TriSegment[] = [
  { value: null, label: 'Not managed' }, { value: true, label: 'On' }, { value: false, label: 'Off' },
];

// Behaviour that depends on the agent version (agent 0.3.4 / protocol 1.4): `help` is one line, `more` the detail.
const WIFI_RADIO_MORE = 'Off is skipped (shown as deferred) while Wi-Fi is the only network, so the device stays reachable, and is tried again at the next configuration change, reboot or agent update. Phones that switch mobile data off while on Wi-Fi cannot apply it. If the device cannot reach the server for about 30 minutes after Wi-Fi was turned off (SIM removed, server only reachable on the Wi-Fi network), the agent turns Wi-Fi back on and keeps it on until the configuration is changed; Off then shows as deferred. A longer server outage, or a user cutting the device off (airplane mode, pulling the SIM), does the same. Any change to the configuration applies Off again. Not managed lifts the lock and leaves the radio as it is.';
const CONNECTIVITY_MORE = 'Older agents ignore it. Battery-saver holds the live connection only while the screen is on or the device is charging, so a command sent to a locked phone on battery waits for the next heartbeat (about 10 minutes, longer in deep Doze) or for the screen to come on. Always-on keeps the connection up outside scheduled quiet hours, so commands such as Lock, Ring or Wipe reach a locked phone without waiting for the heartbeat, at a battery cost. The mode set here is applied again when the configuration changes, the device restarts or the agent updates, so a mode set on a device page lasts only until then. To keep a lost device on Always-on, set its configuration to Always-on (or move the device to one that is). To switch devices back, choose Battery-saver; — (not managed) leaves each device as it is.';
const NOT_MANAGED_LIFTS_MORE = 'On agent 0.7.0 or later, Not managed lifts a block this configuration set. A block an older agent left in place stays until you choose Allow.';
const LOCATION_MORE = 'Do not track collects no location with agent 0.3.4 or later, and the server drops any location an older agent still reports. Last known (passive) reports the location the device already has at each check-in; GPS (fresh fix) asks for a new fix each time (more accurate, more battery).';
const LOCATION_SERVICES_MORE = 'Needs a Device Owner device on Android 11 or later; older agents report it unsupported. While managed, the user cannot change the setting. Not managed restores the user setting control but leaves Location services in their current state. This is separate from Location reporting, which controls what MDMesh collects.';

export const GROUP_ORDER: FieldGroup[] = [
  'Identity', 'Apps', 'Kiosk', 'Kiosk appearance', 'Network', 'Restrictions', 'Enrollment',
  'Security', 'Display', 'Updates', 'Advanced',
];

/** One-line notes under a section heading of the main editor. */
export const GROUP_NOTES: Partial<Record<FieldGroup, string>> = {
  Kiosk: 'Everything below kiosk mode applies only while kiosk mode is on.',
  'Kiosk appearance': 'The look of the MDMesh kiosk launcher, while kiosk mode is on.',
  Network:
    'Not managed leaves a setting as it is, except Wi-Fi radio and Location services (it lifts their lock) and Wi-Fi settings, Bluetooth and the cellular and connectivity toggles (agent 0.7.0+: switching from Block lifts the block).',
  Restrictions:
    'Not managed leaves a setting as it is, except Camera (agent 0.5.0+), and USB storage, Screenshots, Factory reset, Accounts, Install unknown apps, App uninstalls, USB data signaling and Device lock screen (agent 0.7.0+), where switching from Block lifts the block, and Safe Mode and USB debugging (see their settings).',
  Enrollment: 'Not sent to devices: the Enroll page puts these in the enrollment QR.',
};

const autoUpdateMessages = defineMessages({
  label: { id: 'configEditor.apps.autoUpdate.label', defaultMessage: 'Follow latest app versions' },
  help: {
    id: 'configEditor.apps.autoUpdate.help',
    defaultMessage: 'Move assigned apps to new versions automatically when uploaded.',
  },
  more: {
    id: 'configEditor.apps.autoUpdate.more',
    defaultMessage:
      'When a new version of an assigned app is uploaded in Apps or added via the API, this configuration moves to it and wakes its devices. Existing pinned versions also move to the latest version when turned on.',
  },
});

const imageAddressMessages = defineMessages({
  label: { id: 'configEditor.kiosk.backgroundImageUrl.label', defaultMessage: 'Image address' },
  help: {
    id: 'configEditor.kiosk.backgroundImageUrl.help',
    defaultMessage:
      'Legacy launcher wallpaper address. Changing it removes the kiosk background image; upload or choose an image above to replace it.',
  },
  more: {
    id: 'configEditor.kiosk.backgroundImageUrl.more',
    defaultMessage:
      'With a kiosk background image, this shows its hosted address. MDMesh agents do not fetch arbitrary URLs.',
  },
});

const legacyFieldMessages = defineMessages({
  appPermissionsLabel: { id: 'configEditor.legacy.appPermissions.label', defaultMessage: 'Legacy permission mode' },
  systemUpdateTypeLabel: { id: 'configEditor.legacy.systemUpdateType.label', defaultMessage: 'Legacy system update mode' },
  brightnessHelp: {
    id: 'configEditor.legacy.brightness.help',
    defaultMessage: 'Manual brightness 0–255 for the legacy launcher (when auto brightness is off).',
  },
  timeoutHelp: {
    id: 'configEditor.legacy.timeout.help',
    defaultMessage: 'Legacy launcher screen-off timeout in seconds (when managed).',
  },
  volumeHelp: {
    id: 'configEditor.legacy.volume.help',
    defaultMessage: 'Legacy launcher system volume 0–100% (when managed).',
  },
  desktopHeaderTemplateHelp: {
    id: 'configEditor.legacy.desktopHeaderTemplate.help',
    defaultMessage: 'Custom header text for the legacy launcher (when header = Template).',
  },
  systemUpdateFromHelp: {
    id: 'configEditor.legacy.systemUpdateFrom.help',
    defaultMessage: 'Start of the legacy launcher’s system-update window (HH:MM, when Scheduled).',
  },
  systemUpdateToHelp: {
    id: 'configEditor.legacy.systemUpdateTo.help',
    defaultMessage: 'End of the legacy launcher’s system-update window (HH:MM, when Scheduled).',
  },
  appUpdateFromHelp: {
    id: 'configEditor.legacy.appUpdateFrom.help',
    defaultMessage: 'Start of the legacy launcher’s app-update window (HH:MM).',
  },
  appUpdateToHelp: {
    id: 'configEditor.legacy.appUpdateTo.help',
    defaultMessage: 'End of the legacy launcher’s app-update window (HH:MM).',
  },
  eventReceivingComponentHelp: {
    id: 'configEditor.legacy.eventReceivingComponent.help',
    defaultMessage:
      'Admin component class in the legacy launcher’s server QR, after the Main app package. The MDMesh enrollment QR names its own.',
  },
});

const replacedByMessages = defineMessages({
  mainApp: { id: 'configEditor.legacy.replacedBy.mainApp', defaultMessage: 'Main app' },
  locationServices: { id: 'configEditor.legacy.replacedBy.locationServices', defaultMessage: 'Location services' },
  kioskNotifications: { id: 'configEditor.legacy.replacedBy.kioskNotifications', defaultMessage: 'Kiosk notifications' },
  kioskLockVolume: { id: 'configEditor.legacy.replacedBy.kioskLockVolume', defaultMessage: 'Kiosk lock volume' },
  appPermissions: { id: 'configEditor.legacy.replacedBy.appPermissions', defaultMessage: 'per-app Permissions' },
  kioskAppearance: { id: 'configEditor.legacy.replacedBy.kioskAppearance', defaultMessage: 'Kiosk appearance' },
  mobileNetworks: { id: 'configEditor.legacy.replacedBy.mobileNetworks', defaultMessage: 'Mobile network settings' },
  passwordPolicy: { id: 'configEditor.legacy.replacedBy.passwordPolicy', defaultMessage: 'Passcode policy' },
  systemDisplay: { id: 'configEditor.legacy.replacedBy.systemDisplay', defaultMessage: 'System & display' },
  systemUpdate: { id: 'configEditor.legacy.replacedBy.systemUpdate', defaultMessage: 'OS system updates' },
  kioskTitle: { id: 'configEditor.legacy.replacedBy.kioskTitle', defaultMessage: 'Kiosk title' },
});

const REPLACED_BY = {
  mainApp: {
    target: 'mainAppId',
    section: 'apps',
    label: String(replacedByMessages.mainApp.defaultMessage),
    labelMessage: replacedByMessages.mainApp,
  },
  locationServices: {
    target: 'locationServices',
    section: 'network',
    label: String(replacedByMessages.locationServices.defaultMessage),
    labelMessage: replacedByMessages.locationServices,
  },
  kioskNotifications: {
    target: 'kioskNotifications',
    section: 'kiosk',
    label: String(replacedByMessages.kioskNotifications.defaultMessage),
    labelMessage: replacedByMessages.kioskNotifications,
  },
  kioskLockVolume: {
    target: 'kioskLockVolume',
    section: 'kiosk',
    label: String(replacedByMessages.kioskLockVolume.defaultMessage),
    labelMessage: replacedByMessages.kioskLockVolume,
  },
  appPermissions: {
    target: 'apps',
    section: 'apps',
    label: String(replacedByMessages.appPermissions.defaultMessage),
    labelMessage: replacedByMessages.appPermissions,
  },
  kioskAppearance: {
    target: 'kiosk',
    section: 'kiosk',
    label: String(replacedByMessages.kioskAppearance.defaultMessage),
    labelMessage: replacedByMessages.kioskAppearance,
  },
  mobileNetworks: {
    target: 'mobileNetworks',
    section: 'network',
    label: String(replacedByMessages.mobileNetworks.defaultMessage),
    labelMessage: replacedByMessages.mobileNetworks,
  },
  passwordPolicy: {
    target: 'security',
    section: 'security',
    label: String(replacedByMessages.passwordPolicy.defaultMessage),
    labelMessage: replacedByMessages.passwordPolicy,
  },
  systemDisplay: {
    target: 'security',
    section: 'security',
    label: String(replacedByMessages.systemDisplay.defaultMessage),
    labelMessage: replacedByMessages.systemDisplay,
  },
  systemUpdate: {
    target: 'updates',
    section: 'updates',
    label: String(replacedByMessages.systemUpdate.defaultMessage),
    labelMessage: replacedByMessages.systemUpdate,
  },
  kioskTitle: {
    target: 'kioskTitle',
    section: 'kiosk',
    label: String(replacedByMessages.kioskTitle.defaultMessage),
    labelMessage: replacedByMessages.kioskTitle,
  },
} satisfies Record<string, FieldReplacement>;

const cellularPolicyMessages = defineMessages({
  mobileNetworksLabel: { id: 'configEditor.network.mobileNetworks.label', defaultMessage: 'Mobile network settings' },
  mobileNetworksHelp: {
    id: 'configEditor.network.mobileNetworks.help',
    defaultMessage: 'Block locks cellular and APN settings so users can’t change them.',
  },
  mobileNetworksMore: {
    id: 'configEditor.network.mobileNetworks.more',
    defaultMessage: 'Not managed lifts a block this configuration set. Device Owner only.',
  },
  dataRoamingLabel: { id: 'configEditor.network.dataRoaming.label', defaultMessage: 'Data roaming' },
  dataRoamingHelp: {
    id: 'configEditor.network.dataRoaming.help',
    defaultMessage: 'Block prevents cellular data roaming on other carriers.',
  },
  dataRoamingMore: {
    id: 'configEditor.network.dataRoaming.more',
    defaultMessage: 'Not managed lifts a block this configuration set. Device Owner only.',
  },
  airplaneModeLabel: { id: 'configEditor.network.airplaneMode.label', defaultMessage: 'Airplane mode' },
  airplaneModeHelp: {
    id: 'configEditor.network.airplaneMode.help',
    defaultMessage: 'Block prevents turning on airplane mode. Requires Android 9 or later.',
  },
  airplaneModeMore: {
    id: 'configEditor.network.airplaneMode.more',
    defaultMessage:
      'Needs a Device Owner device on Android 9 (API 28) or later; older devices report it unsupported. Not managed lifts a block this configuration set.',
  },
  tetheringLabel: { id: 'configEditor.network.tethering.label', defaultMessage: 'Tethering and hotspot' },
  tetheringHelp: {
    id: 'configEditor.network.tethering.help',
    defaultMessage: 'Block disables portable hotspots and USB or Bluetooth tethering.',
  },
  tetheringMore: {
    id: 'configEditor.network.tethering.more',
    defaultMessage: 'Not managed lifts a block this configuration set. Device Owner only.',
  },
  outgoingCallsLabel: { id: 'configEditor.network.outgoingCalls.label', defaultMessage: 'Outgoing calls' },
  outgoingCallsHelp: {
    id: 'configEditor.network.outgoingCalls.help',
    defaultMessage: 'Block stops outgoing phone calls; emergency calls remain allowed.',
  },
  outgoingCallsMore: {
    id: 'configEditor.network.outgoingCalls.more',
    defaultMessage: 'Not managed lifts a block this configuration set. Device Owner only.',
  },
  smsLabel: { id: 'configEditor.network.sms.label', defaultMessage: 'SMS' },
  smsHelp: {
    id: 'configEditor.network.sms.help',
    defaultMessage: 'Block prevents sending and receiving SMS messages.',
  },
  smsMore: {
    id: 'configEditor.network.sms.more',
    defaultMessage: 'Not managed lifts a block this configuration set. Device Owner only.',
  },
  networkResetLabel: { id: 'configEditor.network.networkReset.label', defaultMessage: 'Network reset' },
  networkResetHelp: {
    id: 'configEditor.network.networkReset.help',
    defaultMessage: 'Block prevents resetting Wi-Fi, mobile and Bluetooth settings.',
  },
  networkResetMore: {
    id: 'configEditor.network.networkReset.more',
    defaultMessage: 'Not managed lifts a block this configuration set. Device Owner only.',
  },
  bluetoothSharingLabel: { id: 'configEditor.network.bluetoothSharing.label', defaultMessage: 'Bluetooth sharing' },
  bluetoothSharingHelp: {
    id: 'configEditor.network.bluetoothSharing.help',
    defaultMessage: 'Block stops sending files over Bluetooth. Requires Android 8.0 or later.',
  },
  bluetoothSharingMore: {
    id: 'configEditor.network.bluetoothSharing.more',
    defaultMessage:
      'Needs a Device Owner device on Android 8.0 (API 26) or later; older devices report it unsupported. Bluetooth audio and peripherals still work while Bluetooth is allowed. Not managed lifts a block this configuration set.',
  },
});

const usbDebuggingMessages = defineMessages({
  label: { id: 'configEditor.restrictions.usbDebugging.label', defaultMessage: 'USB debugging' },
  help: {
    id: 'configEditor.restrictions.usbDebugging.help',
    defaultMessage: 'On is for test devices: any computer this device has trusted gets a shell.',
  },
  more: {
    id: 'configEditor.restrictions.usbDebugging.more',
    defaultMessage:
      'Block disables USB and wireless debugging and ends active ADB sessions. Block also makes Developer options unusable, though the device may still report them switched on. Switching back to Not managed lifts the block and turns USB and wireless debugging off. Device Owner only.',
  },
  notManaged: { id: 'configEditor.restrictions.usbDebugging.notManaged', defaultMessage: 'Not managed' },
  block: { id: 'configEditor.restrictions.usbDebugging.block', defaultMessage: 'Block' },
  on: { id: 'configEditor.restrictions.usbDebugging.on', defaultMessage: 'On' },
});

const dateTimeMessages = defineMessages({
  label: { id: 'configEditor.restrictions.dateTime.label', defaultMessage: 'Date and time settings' },
  help: {
    id: 'configEditor.restrictions.dateTime.help',
    defaultMessage: 'Block prevents users from changing the device clock or time zone. Requires Android 9 or later.',
  },
  more: {
    id: 'configEditor.restrictions.dateTime.more',
    defaultMessage:
      'Needs a Device Owner device on Android 9 (API 28) or later; older devices report it unsupported. Keep Automatic time enabled or ensure NTP works so the clock does not drift and break TLS connections. Not managed lifts a block this configuration set.',
  },
});

const USB_DEBUGGING_SEGMENTS: TriSegment[] = [
  { value: null, label: String(usbDebuggingMessages.notManaged.defaultMessage), labelMessage: usbDebuggingMessages.notManaged },
  { value: false, label: String(usbDebuggingMessages.block.defaultMessage), labelMessage: usbDebuggingMessages.block },
  { value: true, label: String(usbDebuggingMessages.on.defaultMessage), labelMessage: usbDebuggingMessages.on },
];

const appHardwareLockdownMessages = defineMessages({
  installUnknownSourcesLabel: {
    id: 'configEditor.restrictions.installUnknownSources.label',
    defaultMessage: 'Install unknown apps',
  },
  installUnknownSourcesHelp: {
    id: 'configEditor.restrictions.installUnknownSources.help',
    defaultMessage: 'Block stops users sideloading APKs. Managed installs from MDMesh still work.',
  },
  installUnknownSourcesMore: {
    id: 'configEditor.restrictions.installUnknownSources.more',
    defaultMessage:
      'Uses Android’s global unknown-sources restriction on Android 10 or later (per-user on Android 7–9). While the device is in kiosk mode, unknown sources stay blocked and Allow is deferred until kiosk ends. Not managed lifts a block this configuration set. Device Owner only.',
  },
  uninstallAppsLabel: {
    id: 'configEditor.restrictions.uninstallApps.label',
    defaultMessage: 'App uninstalls',
  },
  uninstallAppsHelp: {
    id: 'configEditor.restrictions.uninstallApps.help',
    defaultMessage: 'Block stops users uninstalling apps. Uninstalls from MDMesh still succeed.',
  },
  uninstallAppsMore: {
    id: 'configEditor.restrictions.uninstallApps.more',
    defaultMessage:
      'Prevents users from removing apps on the device. When you uninstall an app from MDMesh, the agent temporarily lifts the block for that uninstall and restores it afterward. Not managed lifts a block this configuration set. Device Owner only.',
  },
  usbDataSignalingLabel: {
    id: 'configEditor.restrictions.usbDataSignaling.label',
    defaultMessage: 'USB data signaling',
  },
  usbDataSignalingHelp: {
    id: 'configEditor.restrictions.usbDataSignaling.help',
    defaultMessage: 'Block disables wired USB data, ADB and peripherals; charging continues.',
  },
  usbDataSignalingMore: {
    id: 'configEditor.restrictions.usbDataSignaling.more',
    defaultMessage:
      'Requires Android 12 (API 31) or later with USB HAL 1.3 hardware support; devices without it report Not supported. Charging continues over USB while data signaling is disabled. Not managed re-enables USB data signaling. Device Owner only.',
  },
  keyguardLabel: {
    id: 'configEditor.restrictions.keyguard.label',
    defaultMessage: 'Device lock screen',
  },
  keyguardHelp: {
    id: 'configEditor.restrictions.keyguard.help',
    defaultMessage: 'Block disables the swipe lock screen when no PIN, pattern or password is set.',
  },
  keyguardMore: {
    id: 'configEditor.restrictions.keyguard.more',
    defaultMessage:
      'Android does not allow disabling the lock screen while a PIN, pattern or password is active; on secured devices Block is reported as Deferred until the screen lock is removed. Allow or Not managed re-enables the lock screen. Device Owner only.',
  },
});

export const CONFIG_FIELDS: FieldDef[] = [
  // ── Identity ──────────────────────────────────────────────────────────────
  { key: 'name', use: 'meta', label: 'Name', type: 'text', group: 'Identity', help: 'Unique name for this configuration template.' },
  { key: 'description', use: 'meta', label: 'Description', type: 'textarea', group: 'Identity', help: 'Optional notes about what this template is for.' },

  // ── Apps ──────────────────────────────────────────────────────────────────
  {
    key: 'autoUpdate',
    use: 'meta',
    label: String(autoUpdateMessages.label.defaultMessage),
    labelMessage: autoUpdateMessages.label,
    type: 'switch',
    group: 'Apps',
    help: String(autoUpdateMessages.help.defaultMessage),
    helpMessage: autoUpdateMessages.help,
    more: String(autoUpdateMessages.more.defaultMessage),
    moreMessage: autoUpdateMessages.more,
  },
  { key: 'mainAppId', use: 'agent', label: 'Main app', type: 'app', group: 'Apps', kioskOnly: true, help: 'The app the kiosk opens, pinned full-screen when it is the only kiosk app. The legacy launcher used Content app for this.' },
  { key: 'contentAppId', use: 'legacy', label: 'Content app', type: 'app', group: 'Apps', replacedBy: REPLACED_BY.mainApp, help: 'The legacy launcher\'s kiosk app, kept only for it. In MDMesh, set the kiosk app as Main app.' },
  { key: 'autostartForeground', use: 'legacy', label: 'Keep apps foreground', type: 'tri', group: 'Apps', help: 'Legacy launcher kept auto-started apps in the foreground.' },

  // ── Kiosk ─────────────────────────────────────────────────────────────────
  { key: 'kioskMode', use: 'agent', wire: 'kiosk', label: 'Kiosk mode', type: 'switch', group: 'Kiosk', help: 'Lock the device to the main app, or to the apps shown in kiosk.' },
  { key: 'kioskExit', use: 'agent', label: 'Kiosk exit', type: 'flag', group: 'Kiosk', kioskOnly: true, flagLabels: ['Hidden gesture', 'Visible button'], help: 'How to reach the exit PIN prompt: a visible button, or 7 taps top-right.' },
  { key: 'password', use: 'agent', label: 'Kiosk exit PIN', type: 'password', group: 'Kiosk', kioskOnly: true, help: '6 to 12 digits, asked for when someone leaves kiosk on the device.', more: 'Leave it empty and the device has no exit (end kiosk from the console; agents before 0.3.6 let anyone leave). With agent 0.5.0, 5 wrong PINs lock the exit for 1 minute, each further 3 for longer up to 1 hour, then every wrong PIN for another hour; Clear PIN lockout on the device page ends a lockout, and so does a new PIN. Administrators get an email if the server can send email (SMTP).' },
  { key: 'kioskHome', use: 'agent', label: 'Home button', type: 'flag', group: 'Kiosk', kioskOnly: true, help: 'Allow the Home button in kiosk.' },
  { key: 'kioskRecents', use: 'agent', label: 'Recents button', type: 'flag', group: 'Kiosk', kioskOnly: true, help: 'Allow the Recent-apps button in kiosk. Needs Home button on.' },
  { key: 'kioskNotifications', use: 'agent', label: 'Notifications', type: 'flag', group: 'Kiosk', kioskOnly: true, help: 'Allow the notification shade in kiosk. Needs Home button on.' },
  { key: 'kioskSystemInfo', use: 'agent', label: 'System info', type: 'flag', group: 'Kiosk', kioskOnly: true, help: 'Show the status bar (time, battery, signal) in kiosk.' },
  { key: 'kioskKeyguard', use: 'agent', label: 'Lock screen', type: 'flag', group: 'Kiosk', kioskOnly: true, help: 'Allow the lock screen in kiosk.' },
  { key: 'kioskLockButtons', use: 'agent', label: 'Lock hardware buttons', type: 'flag', group: 'Kiosk', kioskOnly: true, help: 'Block the power menu in kiosk. Volume buttons have their own setting.' },
  { key: 'kioskLockVolume', use: 'agent', label: 'Lock volume buttons (kiosk)', type: 'flag', group: 'Kiosk', kioskOnly: true, help: 'Blocks volume changes in kiosk. Android mutes the device while locked.', more: 'Ring is silent while volume is locked; the lock is lifted when kiosk ends.', agent: '0.3.4' },
  { key: 'runDefaultLauncher', use: 'legacy', label: 'Allow stock launcher', type: 'tri', group: 'Kiosk', help: 'Legacy launcher did not make itself Home. MDMesh takes Home in kiosk only.' },
  { key: 'kioskScreenOn', use: 'legacy', label: 'Keep screen on', type: 'tri', group: 'Kiosk', replacedBy: REPLACED_BY.systemDisplay, help: 'Legacy launcher kept the screen awake in kiosk.' },
  { key: 'showWifi', use: 'legacy', label: 'Show Wi-Fi on error', type: 'tri', group: 'Kiosk', help: 'Legacy launcher showed Wi-Fi settings when it could not reach the server.' },

  // ── Kiosk appearance ──────────────────────────────────────────────────────
  { key: 'backgroundColor', use: 'agent', label: 'Background color', type: 'color', group: 'Kiosk appearance', kioskOnly: true, help: 'Kiosk launcher background. Always solid: transparency is ignored.' },
  { key: 'textColor', use: 'agent', label: 'Text color', type: 'color', group: 'Kiosk appearance', kioskOnly: true, help: 'Kiosk launcher text. Needs 4.5:1 contrast with the background color.', more: 'With less, the device uses a readable color instead.' },
  { key: 'iconSize', use: 'agent', label: 'Icon size', type: 'enum', group: 'Kiosk appearance', kioskOnly: true, help: 'App icon size in the kiosk launcher.', options: [
    { value: 'SMALL', label: 'Small' }, { value: 'MEDIUM', label: 'Medium' }, { value: 'LARGE', label: 'Large' },
  ] },
  {
    key: 'backgroundImageUrl',
    use: 'agent',
    label: String(imageAddressMessages.label.defaultMessage),
    labelMessage: imageAddressMessages.label,
    type: 'text',
    group: 'Kiosk appearance',
    kioskOnly: true,
    help: String(imageAddressMessages.help.defaultMessage),
    helpMessage: imageAddressMessages.help,
    more: String(imageAddressMessages.more.defaultMessage),
    moreMessage: imageAddressMessages.more,
  },

  // ── Network ───────────────────────────────────────────────────────────────
  { key: 'wifi', use: 'agent', label: 'Wi-Fi settings', type: 'tri', group: 'Network', segments: ALLOW_BLOCK, help: 'Block locks the Wi-Fi settings so users can’t change networks.', more: `It does not turn Wi-Fi off: that is Wi-Fi radio. Allow lifts the lock. ${NOT_MANAGED_LIFTS_MORE}` },
  { key: 'wifiRadio', use: 'agent', label: 'Wi-Fi radio', type: 'tri', group: 'Network', segments: DEFAULT_SEGMENTS, help: 'Turns Wi-Fi on or off. On Android 13 or later, Off also stops users turning it on.', more: WIFI_RADIO_MORE, agent: '0.3.4' },
  { key: 'locationServices', use: 'agent', label: 'Location services', type: 'tri', group: 'Network', segments: DEFAULT_SEGMENTS, help: 'Turns Android Location services on or off, and locks the setting.', more: LOCATION_SERVICES_MORE, agent: '0.5.0' },
  { key: 'bluetooth', use: 'agent', label: 'Bluetooth', type: 'tri', group: 'Network', segments: ALLOW_BLOCK, help: 'Block turns Bluetooth off and stops users turning it on. Allow lifts the block but does not turn Bluetooth on.', more: NOT_MANAGED_LIFTS_MORE },
  {
    key: 'bluetoothSharing',
    use: 'agent',
    storage: 'policies',
    label: String(cellularPolicyMessages.bluetoothSharingLabel.defaultMessage),
    labelMessage: cellularPolicyMessages.bluetoothSharingLabel,
    type: 'tri',
    group: 'Network',
    segments: ALLOW_BLOCK,
    help: String(cellularPolicyMessages.bluetoothSharingHelp.defaultMessage),
    helpMessage: cellularPolicyMessages.bluetoothSharingHelp,
    more: String(cellularPolicyMessages.bluetoothSharingMore.defaultMessage),
    moreMessage: cellularPolicyMessages.bluetoothSharingMore,
    agent: '0.7.0',
    minApi: 26,
  },
  {
    key: 'mobileNetworks',
    use: 'agent',
    storage: 'policies',
    label: String(cellularPolicyMessages.mobileNetworksLabel.defaultMessage),
    labelMessage: cellularPolicyMessages.mobileNetworksLabel,
    type: 'tri',
    group: 'Network',
    segments: ALLOW_BLOCK,
    help: String(cellularPolicyMessages.mobileNetworksHelp.defaultMessage),
    helpMessage: cellularPolicyMessages.mobileNetworksHelp,
    more: String(cellularPolicyMessages.mobileNetworksMore.defaultMessage),
    moreMessage: cellularPolicyMessages.mobileNetworksMore,
    agent: '0.7.0',
  },
  {
    key: 'dataRoaming',
    use: 'agent',
    storage: 'policies',
    label: String(cellularPolicyMessages.dataRoamingLabel.defaultMessage),
    labelMessage: cellularPolicyMessages.dataRoamingLabel,
    type: 'tri',
    group: 'Network',
    segments: ALLOW_BLOCK,
    help: String(cellularPolicyMessages.dataRoamingHelp.defaultMessage),
    helpMessage: cellularPolicyMessages.dataRoamingHelp,
    more: String(cellularPolicyMessages.dataRoamingMore.defaultMessage),
    moreMessage: cellularPolicyMessages.dataRoamingMore,
    agent: '0.7.0',
  },
  {
    key: 'airplaneMode',
    use: 'agent',
    storage: 'policies',
    label: String(cellularPolicyMessages.airplaneModeLabel.defaultMessage),
    labelMessage: cellularPolicyMessages.airplaneModeLabel,
    type: 'tri',
    group: 'Network',
    segments: ALLOW_BLOCK,
    help: String(cellularPolicyMessages.airplaneModeHelp.defaultMessage),
    helpMessage: cellularPolicyMessages.airplaneModeHelp,
    more: String(cellularPolicyMessages.airplaneModeMore.defaultMessage),
    moreMessage: cellularPolicyMessages.airplaneModeMore,
    agent: '0.7.0',
    minApi: 28,
  },
  {
    key: 'tethering',
    use: 'agent',
    storage: 'policies',
    label: String(cellularPolicyMessages.tetheringLabel.defaultMessage),
    labelMessage: cellularPolicyMessages.tetheringLabel,
    type: 'tri',
    group: 'Network',
    segments: ALLOW_BLOCK,
    help: String(cellularPolicyMessages.tetheringHelp.defaultMessage),
    helpMessage: cellularPolicyMessages.tetheringHelp,
    more: String(cellularPolicyMessages.tetheringMore.defaultMessage),
    moreMessage: cellularPolicyMessages.tetheringMore,
    agent: '0.7.0',
  },
  {
    key: 'outgoingCalls',
    use: 'agent',
    storage: 'policies',
    label: String(cellularPolicyMessages.outgoingCallsLabel.defaultMessage),
    labelMessage: cellularPolicyMessages.outgoingCallsLabel,
    type: 'tri',
    group: 'Network',
    segments: ALLOW_BLOCK,
    help: String(cellularPolicyMessages.outgoingCallsHelp.defaultMessage),
    helpMessage: cellularPolicyMessages.outgoingCallsHelp,
    more: String(cellularPolicyMessages.outgoingCallsMore.defaultMessage),
    moreMessage: cellularPolicyMessages.outgoingCallsMore,
    agent: '0.7.0',
  },
  {
    key: 'sms',
    use: 'agent',
    storage: 'policies',
    label: String(cellularPolicyMessages.smsLabel.defaultMessage),
    labelMessage: cellularPolicyMessages.smsLabel,
    type: 'tri',
    group: 'Network',
    segments: ALLOW_BLOCK,
    help: String(cellularPolicyMessages.smsHelp.defaultMessage),
    helpMessage: cellularPolicyMessages.smsHelp,
    more: String(cellularPolicyMessages.smsMore.defaultMessage),
    moreMessage: cellularPolicyMessages.smsMore,
    agent: '0.7.0',
  },
  {
    key: 'networkReset',
    use: 'agent',
    storage: 'policies',
    label: String(cellularPolicyMessages.networkResetLabel.defaultMessage),
    labelMessage: cellularPolicyMessages.networkResetLabel,
    type: 'tri',
    group: 'Network',
    segments: ALLOW_BLOCK,
    help: String(cellularPolicyMessages.networkResetHelp.defaultMessage),
    helpMessage: cellularPolicyMessages.networkResetHelp,
    more: String(cellularPolicyMessages.networkResetMore.defaultMessage),
    moreMessage: cellularPolicyMessages.networkResetMore,
    agent: '0.7.0',
  },
  { key: 'requestUpdates', use: 'agent', wire: 'location', label: 'Location reporting', type: 'enum', group: 'Network', help: 'Which location the device reports at each check-in.', more: LOCATION_MORE, options: [
    { value: 'DONOTTRACK', label: 'Do not track' }, { value: 'WIFI', label: 'Last known (passive)' }, { value: 'GPS', label: 'GPS (fresh fix)' },
  ] },
  { key: 'connectivityMode', use: 'agent', wire: 'connectivity', label: 'Connectivity', type: 'enum', group: 'Network', help: 'How quickly commands reach a locked phone on battery.', more: CONNECTIVITY_MORE, agent: '0.4.0', options: [
    { value: 'adaptive', label: 'Battery-saver' }, { value: 'alwaysOn', label: 'Always-on' },
  ] },
  { key: 'mobileData', use: 'legacy', label: 'Mobile data', type: 'tri', group: 'Network', replacedBy: REPLACED_BY.mobileNetworks, help: 'Kept only for the legacy launcher, which asked the user to turn mobile data on or off. MDMesh can\'t switch it.' },
  { key: 'gps', use: 'legacy', label: 'GPS / location', type: 'tri', group: 'Network', replacedBy: REPLACED_BY.locationServices, help: 'Kept only for the legacy launcher, which asked the user to turn location on or off. Use Location services.' },
  { key: 'mobileEnrollment', use: 'legacy', label: 'Enroll over mobile data', type: 'switch', group: 'Network', help: "Read only by the legacy launcher's server QR. The MDMesh enrollment QR ignores it." },

  // ── Restrictions ──────────────────────────────────────────────────────────
  { key: 'disableSafeBoot', use: 'agent', wire: 'safeBoot', label: 'Safe Mode', type: 'tri', group: 'Restrictions', segments: ALLOW_BLOCK_INVERTED, help: 'Block prevents rebooting into Safe Mode, which would bypass the kiosk.', more: 'Not managed blocks it on a configuration with kiosk on, and on any device in kiosk (agent 0.3.7 or later); otherwise it is allowed, and agent 0.3.7 lifts a block nothing asks for. Older agents keep a block until this is set to Allow. Allow permits it, even in kiosk.' },
  { key: 'disableFactoryReset', use: 'agent', wire: 'factoryReset', label: 'Factory reset', type: 'tri', group: 'Restrictions', segments: ALLOW_BLOCK_INVERTED, help: 'Block prevents a factory reset from Settings. A factory reset sent from the console lifts the block first.', more: `${NOT_MANAGED_LIFTS_MORE} A device in kiosk (agent 0.6.0 or later) stays blocked until kiosk ends; the result shown for Allow refreshes with the next configuration change. Agents before 0.5.1 wipe without lifting it, and some devices then stop in recovery. Before wiping one of those, set this to Allow and sync.` },
  { key: 'disableScreenshots', use: 'agent', wire: 'screenshots', label: 'Screenshots', type: 'tri', group: 'Restrictions', segments: ALLOW_BLOCK_INVERTED, help: 'Block prevents screenshots and screen recording.', more: NOT_MANAGED_LIFTS_MORE },
  { key: 'usbStorage', use: 'agent', label: 'USB storage', type: 'tri', group: 'Restrictions', segments: ALLOW_BLOCK, help: 'Block stops USB file transfer and mounting external storage.', more: NOT_MANAGED_LIFTS_MORE },
  {
    key: 'usbDebugging',
    use: 'agent',
    storage: 'policies',
    hazard: 'adb',
    label: String(usbDebuggingMessages.label.defaultMessage),
    labelMessage: usbDebuggingMessages.label,
    type: 'tri',
    group: 'Restrictions',
    segments: USB_DEBUGGING_SEGMENTS,
    help: String(usbDebuggingMessages.help.defaultMessage),
    helpMessage: usbDebuggingMessages.help,
    more: String(usbDebuggingMessages.more.defaultMessage),
    moreMessage: usbDebuggingMessages.more,
    agent: '0.7.0',
  },
  {
    key: 'installUnknownSources',
    use: 'agent',
    storage: 'policies',
    label: String(appHardwareLockdownMessages.installUnknownSourcesLabel.defaultMessage),
    labelMessage: appHardwareLockdownMessages.installUnknownSourcesLabel,
    type: 'tri',
    group: 'Restrictions',
    segments: ALLOW_BLOCK,
    help: String(appHardwareLockdownMessages.installUnknownSourcesHelp.defaultMessage),
    helpMessage: appHardwareLockdownMessages.installUnknownSourcesHelp,
    more: String(appHardwareLockdownMessages.installUnknownSourcesMore.defaultMessage),
    moreMessage: appHardwareLockdownMessages.installUnknownSourcesMore,
    agent: '0.7.0',
  },
  {
    key: 'uninstallApps',
    use: 'agent',
    storage: 'policies',
    label: String(appHardwareLockdownMessages.uninstallAppsLabel.defaultMessage),
    labelMessage: appHardwareLockdownMessages.uninstallAppsLabel,
    type: 'tri',
    group: 'Restrictions',
    segments: ALLOW_BLOCK,
    help: String(appHardwareLockdownMessages.uninstallAppsHelp.defaultMessage),
    helpMessage: appHardwareLockdownMessages.uninstallAppsHelp,
    more: String(appHardwareLockdownMessages.uninstallAppsMore.defaultMessage),
    moreMessage: appHardwareLockdownMessages.uninstallAppsMore,
    agent: '0.7.0',
  },
  {
    key: 'usbDataSignaling',
    use: 'agent',
    storage: 'policies',
    hazard: 'usb',
    label: String(appHardwareLockdownMessages.usbDataSignalingLabel.defaultMessage),
    labelMessage: appHardwareLockdownMessages.usbDataSignalingLabel,
    type: 'tri',
    group: 'Restrictions',
    segments: ALLOW_BLOCK,
    help: String(appHardwareLockdownMessages.usbDataSignalingHelp.defaultMessage),
    helpMessage: appHardwareLockdownMessages.usbDataSignalingHelp,
    more: String(appHardwareLockdownMessages.usbDataSignalingMore.defaultMessage),
    moreMessage: appHardwareLockdownMessages.usbDataSignalingMore,
    agent: '0.7.0',
    minApi: 31,
  },
  {
    key: 'keyguard',
    use: 'agent',
    storage: 'policies',
    label: String(appHardwareLockdownMessages.keyguardLabel.defaultMessage),
    labelMessage: appHardwareLockdownMessages.keyguardLabel,
    type: 'tri',
    group: 'Restrictions',
    segments: ALLOW_BLOCK,
    help: String(appHardwareLockdownMessages.keyguardHelp.defaultMessage),
    helpMessage: appHardwareLockdownMessages.keyguardHelp,
    more: String(appHardwareLockdownMessages.keyguardMore.defaultMessage),
    moreMessage: appHardwareLockdownMessages.keyguardMore,
    agent: '0.7.0',
  },
  { key: 'camera', use: 'agent', label: 'Camera', type: 'tri', group: 'Restrictions', segments: ALLOW_BLOCK, help: 'Block stops every app using the camera hardware.', more: 'It does not hide camera apps, install one, or remove photos. On agent 0.5.0 or later, Not managed restores access after MDMesh blocked it. On older agents, choose Allow to lift a block.' },
  { key: 'modifyAccounts', use: 'agent', label: 'Accounts', type: 'tri', group: 'Restrictions', segments: ALLOW_BLOCK, help: 'Block stops adding and removing accounts, a second Google account included.', more: 'Accounts already on the device stay, and their apps keep working. Block also stops signing in to a new account in apps such as the Play Store. An app that manages its own accounts can still add them itself. Not managed lifts a block this configuration set. Device Owner only.', agent: '0.7.0' },
  {
    key: 'dateTime',
    use: 'agent',
    storage: 'policies',
    hazard: 'clock',
    label: String(dateTimeMessages.label.defaultMessage),
    labelMessage: dateTimeMessages.label,
    type: 'tri',
    group: 'Restrictions',
    segments: ALLOW_BLOCK,
    help: String(dateTimeMessages.help.defaultMessage),
    helpMessage: dateTimeMessages.help,
    more: String(dateTimeMessages.more.defaultMessage),
    moreMessage: dateTimeMessages.more,
    agent: '0.7.0',
    minApi: 28,
  },
  { key: 'blockStatusBar', use: 'legacy', label: 'Lock status bar', type: 'switch', group: 'Restrictions', replacedBy: REPLACED_BY.kioskNotifications, help: 'Kept only for the legacy launcher. In kiosk, Notifications set to Block keeps the notification shade closed.' },
  { key: 'lockVolume', use: 'legacy', label: 'Lock volume (legacy)', type: 'tri', group: 'Restrictions', replacedBy: REPLACED_BY.kioskLockVolume, help: 'Legacy launcher blocked volume changes.' },
  { key: 'allowedClasses', use: 'legacy', label: 'Allowed app classes', type: 'text', group: 'Restrictions', help: 'Legacy launcher allowlist of settings screens.' },
  { key: 'restrictions', use: 'legacy', label: 'Android restrictions', type: 'textarea', group: 'Restrictions', help: 'Comma-separated Android user restrictions the legacy launcher applied.' },

  // ── Enrollment (provisioning Wi-Fi for the console's QR) ───────────────────
  { key: 'wifiSSID', use: 'enroll', label: 'Setup Wi-Fi name (SSID)', type: 'text', group: 'Enrollment', help: 'Wi-Fi network a new device joins during setup.' },
  { key: 'wifiPassword', use: 'enroll', label: 'Setup Wi-Fi password', type: 'password', group: 'Enrollment', help: 'Embedded in the enrollment QR in plain text.' },
  // Unset, both enrollment QRs say WPA (EnrollPage, QRCodeResource).
  { key: 'wifiSecurityType', use: 'enroll', label: 'Setup Wi-Fi security', type: 'enum', group: 'Enrollment', help: 'Security type of the setup Wi-Fi network.', unsetAs: 'WPA', options: [
    { value: 'NONE', label: 'Open' }, { value: 'WPA', label: 'WPA/WPA2' }, { value: 'WEP', label: 'WEP' }, { value: 'EAP', label: 'Enterprise (EAP)' },
  ] },

  // ── Security ──────────────────────────────────────────────────────────────
  {
    key: 'appPermissions',
    use: 'legacy',
    label: String(legacyFieldMessages.appPermissionsLabel.defaultMessage),
    labelMessage: legacyFieldMessages.appPermissionsLabel,
    type: 'enum',
    group: 'Security',
    replacedBy: REPLACED_BY.appPermissions,
    help: 'How the legacy launcher handled runtime permissions for managed apps.',
    options: [
      { value: 'GRANTALL', label: 'Grant all automatically' }, { value: 'ASKLOCATION', label: 'Ask for location only' },
      { value: 'DENYLOCATION', label: 'Deny location' }, { value: 'ASKALL', label: 'Ask for everything' },
    ],
  },
  { key: 'passwordMode', use: 'legacy', label: 'Passcode quality', type: 'text', group: 'Security', replacedBy: REPLACED_BY.passwordPolicy, help: 'Legacy launcher passcode rule: present, easy, moderate or strong.' },
  { key: 'encryptDevice', use: 'legacy', label: 'Require encryption', type: 'switch', group: 'Security', help: 'Read only by the legacy launcher\'s server QR. The MDMesh enrollment QR skips the setup encryption step; devices that shipped with Android 10 or later are always encrypted.' },
  { key: 'permissive', use: 'legacy', label: 'Permissive mode', type: 'tri', group: 'Security', help: 'Legacy launcher mode that locked nothing down.' },

  // ── Display ───────────────────────────────────────────────────────────────
  { key: 'autoBrightness', use: 'legacy', label: 'Auto brightness', type: 'tri', group: 'Display', replacedBy: REPLACED_BY.systemDisplay, help: 'Legacy launcher brightness mode.' },
  {
    key: 'brightness',
    use: 'legacy',
    label: 'Brightness',
    type: 'int',
    group: 'Display',
    min: 0,
    max: 255,
    replacedBy: REPLACED_BY.systemDisplay,
    help: String(legacyFieldMessages.brightnessHelp.defaultMessage),
    helpMessage: legacyFieldMessages.brightnessHelp,
  },
  { key: 'manageTimeout', use: 'legacy', label: 'Manage screen timeout', type: 'tri', group: 'Display', replacedBy: REPLACED_BY.systemDisplay, help: 'Legacy launcher set the screen-off timeout.' },
  {
    key: 'timeout',
    use: 'legacy',
    label: 'Screen timeout (s)',
    type: 'int',
    group: 'Display',
    min: 0,
    replacedBy: REPLACED_BY.systemDisplay,
    help: String(legacyFieldMessages.timeoutHelp.defaultMessage),
    helpMessage: legacyFieldMessages.timeoutHelp,
  },
  { key: 'manageVolume', use: 'legacy', label: 'Manage volume', type: 'tri', group: 'Display', help: 'Legacy launcher set the system volume.' },
  {
    key: 'volume',
    use: 'legacy',
    label: 'Volume (%)',
    type: 'int',
    group: 'Display',
    min: 0,
    max: 100,
    help: String(legacyFieldMessages.volumeHelp.defaultMessage),
    helpMessage: legacyFieldMessages.volumeHelp,
  },
  { key: 'orientation', use: 'legacy', label: 'Screen orientation', type: 'enum', group: 'Display', help: 'Legacy launcher locked its own screen orientation.', options: [
    { value: 0, label: 'No lock (auto)' }, { value: 1, label: 'Portrait' }, { value: 2, label: 'Landscape' },
  ] },
  { key: 'useDefaultDesignSettings', use: 'legacy', label: 'Default launcher design', type: 'switch', group: 'Display', replacedBy: REPLACED_BY.kioskAppearance, help: 'Legacy launcher ignored its custom colors. MDMesh uses Kiosk appearance.' },
  { key: 'desktopHeader', use: 'legacy', label: 'Launcher header', type: 'enum', group: 'Display', replacedBy: REPLACED_BY.kioskTitle, help: 'Header line above the legacy launcher.', options: [
    { value: 'NO_HEADER', label: 'None' }, { value: 'DEVICE_ID', label: 'Device ID' }, { value: 'DESCRIPTION', label: 'Description' },
    { value: 'CUSTOM1', label: 'Custom 1' }, { value: 'CUSTOM2', label: 'Custom 2' }, { value: 'CUSTOM3', label: 'Custom 3' }, { value: 'TEMPLATE', label: 'Template' },
  ] },
  {
    key: 'desktopHeaderTemplate',
    use: 'legacy',
    label: 'Header template',
    type: 'text',
    group: 'Display',
    replacedBy: REPLACED_BY.kioskTitle,
    help: String(legacyFieldMessages.desktopHeaderTemplateHelp.defaultMessage),
    helpMessage: legacyFieldMessages.desktopHeaderTemplateHelp,
  },
  { key: 'displayStatus', use: 'legacy', label: 'Show status bar', type: 'switch', group: 'Display', help: 'Legacy launcher status strip (battery, time).' },

  // ── Updates ───────────────────────────────────────────────────────────────
  {
    key: 'systemUpdateType',
    use: 'legacy',
    label: String(legacyFieldMessages.systemUpdateTypeLabel.defaultMessage),
    labelMessage: legacyFieldMessages.systemUpdateTypeLabel,
    type: 'enum',
    group: 'Updates',
    replacedBy: REPLACED_BY.systemUpdate,
    help: 'When the legacy launcher let Android OS updates install.',
    options: [
      { value: 0, label: 'Default' }, { value: 1, label: 'Immediately' }, { value: 2, label: 'Scheduled' }, { value: 3, label: 'Postponed' },
    ],
  },
  {
    key: 'systemUpdateFrom',
    use: 'legacy',
    label: 'System update from',
    type: 'time',
    group: 'Updates',
    replacedBy: REPLACED_BY.systemUpdate,
    help: String(legacyFieldMessages.systemUpdateFromHelp.defaultMessage),
    helpMessage: legacyFieldMessages.systemUpdateFromHelp,
  },
  {
    key: 'systemUpdateTo',
    use: 'legacy',
    label: 'System update to',
    type: 'time',
    group: 'Updates',
    replacedBy: REPLACED_BY.systemUpdate,
    help: String(legacyFieldMessages.systemUpdateToHelp.defaultMessage),
    helpMessage: legacyFieldMessages.systemUpdateToHelp,
  },
  { key: 'scheduleAppUpdate', use: 'legacy', label: 'Schedule app updates', type: 'switch', group: 'Updates', help: 'Legacy launcher installed app updates only within a time window.' },
  {
    key: 'appUpdateFrom',
    use: 'legacy',
    label: 'App update from',
    type: 'time',
    group: 'Updates',
    help: String(legacyFieldMessages.appUpdateFromHelp.defaultMessage),
    helpMessage: legacyFieldMessages.appUpdateFromHelp,
  },
  {
    key: 'appUpdateTo',
    use: 'legacy',
    label: 'App update to',
    type: 'time',
    group: 'Updates',
    help: String(legacyFieldMessages.appUpdateToHelp.defaultMessage),
    helpMessage: legacyFieldMessages.appUpdateToHelp,
  },
  { key: 'downloadUpdates', use: 'legacy', label: 'Download updates over', type: 'enum', group: 'Updates', help: 'Which connection the legacy launcher could download over.', options: [
    { value: 'UNLIMITED', label: 'Any connection' }, { value: 'LIMITED', label: 'Limited data OK' }, { value: 'WIFI', label: 'Wi-Fi only' },
  ] },

  // ── Advanced ──────────────────────────────────────────────────────────────
  { key: 'timeZone', use: 'legacy', label: 'Time zone', type: 'text', group: 'Advanced', replacedBy: REPLACED_BY.systemDisplay, help: "Olson time zone (e.g. America/New_York) or 'auto', set by the legacy launcher." },
  { key: 'newServerUrl', use: 'legacy', label: 'Migrate to server URL', type: 'text', group: 'Advanced', help: 'Legacy launcher moved itself to this server.' },
  {
    key: 'eventReceivingComponent',
    use: 'legacy',
    label: 'Event receiver',
    type: 'text',
    group: 'Advanced',
    help: String(legacyFieldMessages.eventReceivingComponentHelp.defaultMessage),
    helpMessage: legacyFieldMessages.eventReceivingComponentHelp,
  },
  { key: 'qrParameters', use: 'enroll', label: 'Extra QR parameters', type: 'textarea', group: 'Enrollment', help: 'Other Android provisioning entries for the enrollment QR, as one JSON object, for example {"android.app.extra.PROVISIONING_LOCALE": "fr_FR"}. The legacy launcher\'s server QR reads them too.' },
  { key: 'adminExtras', use: 'legacy', label: 'QR admin extras', type: 'textarea', group: 'Advanced', help: 'Extra admin-extras entries for the legacy launcher\'s server QR. MDMesh\'s QR ignores them.' },
];

/** Always-visible editor fields: metadata, agent-applied settings, and enrollment-QR parameters. */
export const PRIMARY_FIELDS = CONFIG_FIELDS.filter((f) => f.use !== 'legacy');
/** Fields only the legacy launcher read: stored and round-tripped, shown in the collapsed section. */
export const LEGACY_FIELDS = CONFIG_FIELDS.filter((f) => f.use === 'legacy');
/** Changing any of these re-enters/exits kiosk on every device of the configuration. */
export const KIOSK_AFFECTING_KEYS: ReadonlySet<string> = new Set([
  'kioskMode', 'mainAppId', 'kioskExit', 'kioskHome', 'kioskRecents', 'kioskNotifications', 'kioskSystemInfo',
  'kioskKeyguard', 'kioskLockButtons', 'kioskLockVolume', 'password', 'backgroundColor', 'backgroundImageFileId',
  'backgroundImageUrl', 'textColor', 'iconSize', 'applications',
]);

/**
 * The value a `flag` field gets when it is switched off: a stored null stays null (the agent treats null and
 * false alike, but the config revision does not), anything else becomes false. Pure.
 */
export function flagOffValue(stored: unknown): boolean | null {
  return stored == null ? null : false;
}

type ConfigLike = Pick<Configuration, 'policies'> & Record<string, unknown>;
type FieldStorageRef = Pick<FieldDef, 'key' | 'storage' | 'policyKey'>;

/** Reads a field's value from either a top-level Configuration column or `config.policies`. Pure. */
export function readConfigField(config: ConfigLike, field: FieldStorageRef): unknown {
  if (field.storage === 'policies') {
    const policies = config.policies;
    if (!policies || typeof policies !== 'object') return undefined;
    return policies[field.policyKey ?? field.key];
  }
  return config[field.key];
}

/**
 * Returns a shallow copy of `config` with `field` updated in its column or `config.policies`.
 * For `storage: 'policies'`, clearing a field (`null` or `undefined`) deletes the key from a cloned
 * `policies` map rather than writing a spurious `null` entry. Pure.
 */
export function writeConfigField<T extends ConfigLike>(
  config: T,
  field: FieldStorageRef,
  value: unknown,
): T {
  if (field.storage === 'policies') {
    const policyKey = field.policyKey ?? field.key;
    const nextPolicies: Record<string, unknown> = { ...(config.policies ?? {}) };
    if (value === undefined || value === null) {
      delete nextPolicies[policyKey];
    } else {
      nextPolicies[policyKey] = value;
    }
    return { ...config, policies: nextPolicies };
  }
  return { ...config, [field.key]: value };
}

/**
 * Recursive structural equality for JSON-like configuration values: arrays preserve order, plain
 * objects compare own keys ignoring key order (JSONB returns keys sorted by length then name),
 * and `undefined` properties are treated as absent. Pure.
 */
export function deepEqual(a: unknown, b: unknown): boolean {
  if (a === b) return true;
  if (a == null || b == null || typeof a !== 'object' || typeof b !== 'object') return false;
  if (Array.isArray(a) || Array.isArray(b)) {
    if (!Array.isArray(a) || !Array.isArray(b) || a.length !== b.length) return false;
    return a.every((item, i) => deepEqual(item, b[i]));
  }
  const objA = a as Record<string, unknown>;
  const objB = b as Record<string, unknown>;
  const keysA = Object.keys(objA).filter((k) => objA[k] !== undefined);
  const keysB = Object.keys(objB).filter((k) => objB[k] !== undefined);
  if (keysA.length !== keysB.length) return false;
  for (const k of keysA) {
    if (!Object.prototype.hasOwnProperty.call(objB, k) || objB[k] === undefined) return false;
    if (!deepEqual(objA[k], objB[k])) return false;
  }
  return true;
}
