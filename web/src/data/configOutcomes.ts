// config.apply outcomes (the agent's per-key result in a command's `detail`): labels, classification and the one-line
// summary. Shared by the device page's configuration panel and the command history wording (deviceActivity.ts).
import { createIntl, createIntlCache, defineMessages, type IntlShape, type NoMessageValues } from 'react-intl';
import { SOURCE_LOCALE } from '../i18n/locales';
import { CONFIG_FIELDS } from './configFields';

const outcomeMessages = defineMessages<{
  systemUpdateLabel: NoMessageValues;
  organizationLabel: NoMessageValues;
  organizationNameLabel: NoMessageValues;
  organizationLockScreenInfoLabel: NoMessageValues;
  organizationShortSupportLabel: NoMessageValues;
  organizationLongSupportLabel: NoMessageValues;
  systemLabel: NoMessageValues;
  systemScreenTimeoutLabel: NoMessageValues;
  systemTimeZoneLabel: NoMessageValues;
  systemAutoTimeLabel: NoMessageValues;
  systemAutoBrightnessLabel: NoMessageValues;
  systemBrightnessLabel: NoMessageValues;
  systemKeepScreenOnLabel: NoMessageValues;
  passwordPolicyLabel: NoMessageValues;
  privateDnsLabel: NoMessageValues;
  checkInScheduleLabel: NoMessageValues;
  deviceOwnerRequired: NoMessageValues;
  usbDebuggingAgent: NoMessageValues;
  organizationAgent: NoMessageValues;
  organizationNameAndroid8: { sdkInt: number };
  agent070Required: NoMessageValues;
  usbDataSignalingHalOrAgent: NoMessageValues;
  usbDataSignalingApi: { sdk: number };
  passwordPolicyApi: { sdk: number };
  privateDnsApi: { sdk: number };
  privateDnsHostNotServing: NoMessageValues;
  systemUpdateFreezeAndroid9: { sdkInt: number };
  systemUpdateAgent: NoMessageValues;
  systemSettingsAgent: NoMessageValues;
  keyguardDeviceSecure: NoMessageValues;
  installUnknownSourcesInKiosk: NoMessageValues;
  uninstallAppsInProgress: NoMessageValues;
}>({
  systemUpdateLabel: { id: 'configOutcomes.systemUpdate', defaultMessage: 'OS updates' },
  organizationLabel: { id: 'configOutcomes.organization', defaultMessage: 'Organization' },
  organizationNameLabel: { id: 'configOutcomes.organization.name', defaultMessage: 'Organization name' },
  organizationLockScreenInfoLabel: {
    id: 'configOutcomes.organization.lockScreenInfo',
    defaultMessage: 'Lock-screen text',
  },
  organizationShortSupportLabel: {
    id: 'configOutcomes.organization.shortSupportMessage',
    defaultMessage: 'Short support message',
  },
  organizationLongSupportLabel: {
    id: 'configOutcomes.organization.longSupportMessage',
    defaultMessage: 'Long support message',
  },
  systemLabel: { id: 'configOutcomes.system', defaultMessage: 'System and display' },
  systemScreenTimeoutLabel: { id: 'configOutcomes.system.screenTimeout', defaultMessage: 'Screen timeout' },
  systemTimeZoneLabel: { id: 'configOutcomes.system.timeZone', defaultMessage: 'Time zone' },
  systemAutoTimeLabel: { id: 'configOutcomes.system.autoTime', defaultMessage: 'Automatic time' },
  systemAutoBrightnessLabel: { id: 'configOutcomes.system.autoBrightness', defaultMessage: 'Adaptive brightness' },
  systemBrightnessLabel: { id: 'configOutcomes.system.brightness', defaultMessage: 'Screen brightness' },
  systemKeepScreenOnLabel: { id: 'configOutcomes.system.keepScreenOn', defaultMessage: 'Keep screen on' },
  passwordPolicyLabel: { id: 'configOutcomes.passwordPolicy', defaultMessage: 'Password policy' },
  privateDnsLabel: { id: 'configOutcomes.privateDns', defaultMessage: 'Private DNS' },
  checkInScheduleLabel: { id: 'configOutcomes.checkInSchedule', defaultMessage: 'Connectivity schedule' },
  deviceOwnerRequired: {
    id: 'device.config.unsupported.deviceOwnerRequired',
    defaultMessage: 'Requires Device Owner mode.',
  },
  usbDebuggingAgent: {
    id: 'device.config.unsupported.usbDebuggingAgent',
    defaultMessage: 'Requires agent 0.7.0 or later.',
  },
  organizationAgent: {
    id: 'configOutcomes.unsupported.organizationAgent',
    defaultMessage: 'Requires agent 0.7.0 or later.',
  },
  organizationNameAndroid8: {
    id: 'configOutcomes.unsupported.organizationNameAndroid8',
    defaultMessage: 'Requires Android 8.0 or later (this device is API {sdkInt}).',
  },
  agent070Required: {
    id: 'device.config.unsupported.agent070Required',
    defaultMessage: 'Requires agent 0.7.0 or later.',
  },
  usbDataSignalingHalOrAgent: {
    id: 'device.config.unsupported.usbDataSignalingHalOrAgent',
    defaultMessage: 'Requires Android 12 with USB HAL 1.3 and agent 0.7.0 or later.',
  },
  usbDataSignalingApi: {
    id: 'device.config.unsupported.usbDataSignalingApi',
    defaultMessage: 'Requires Android 12 or later (this device is API {sdk}).',
  },
  passwordPolicyApi: {
    id: 'device.config.unsupported.passwordPolicyApi',
    defaultMessage: 'Passcode complexity requires Android 12 or later (this device is API {sdk}).',
  },
  privateDnsApi: {
    id: 'device.config.unsupported.privateDnsApi',
    defaultMessage: 'Requires Android 10 or later (this device is API {sdk}).',
  },
  privateDnsHostNotServing: {
    id: 'device.config.deferred.privateDnsHostNotServing',
    defaultMessage: 'DNS-over-TLS host could not be reached. The agent retries automatically every 30 minutes.',
  },
  systemUpdateFreezeAndroid9: {
    id: 'configOutcomes.unsupported.systemUpdateFreezeAndroid9',
    defaultMessage: 'Freeze periods require Android 9 or later (this device is API {sdkInt}).',
  },
  systemUpdateAgent: {
    id: 'configOutcomes.unsupported.systemUpdateAgent',
    defaultMessage: 'Requires an agent that supports OS update policies.',
  },
  systemSettingsAgent: {
    id: 'configOutcomes.unsupported.systemSettingsAgent',
    defaultMessage: 'Requires agent 0.7.0 or later.',
  },
  keyguardDeviceSecure: {
    id: 'device.config.deferred.keyguardDeviceSecure',
    defaultMessage: 'Lock screen stays enabled while a PIN, pattern, or password is set.',
  },
  installUnknownSourcesInKiosk: {
    id: 'device.config.deferred.installUnknownSourcesInKiosk',
    defaultMessage: 'Unknown sources stay blocked while the device is in kiosk mode.',
  },
  uninstallAppsInProgress: {
    id: 'device.config.deferred.uninstallAppsInProgress',
    defaultMessage: 'Deferred while a managed app uninstall is under way.',
  },
});

const defaultIntl = createIntl({ locale: SOURCE_LOCALE, defaultLocale: SOURCE_LOCALE }, createIntlCache());
/** A field's label by the key its outcome carries. */
const FIELD_LABEL = new Map(CONFIG_FIELDS.map((f) => [f.wire ?? f.policyKey ?? f.key, f.label]));

/** A server plugin's policy key, `x.<plugin id>.<key>` (DesiredConfigContributor), as its plugin and its key. */
const PLUGIN_KEY = /^x\.([a-z][a-z0-9-]*)\.([A-Za-z][A-Za-z0-9]*)$/;

/** Mixed-case words a key may hold, as a label spells them (a whole word only: not followed by a lowercase letter). */
const KNOWN_WORDS: Readonly<Record<string, string>> = { IPv4: 'IPv4', IPv6: 'IPv6', WiFi: 'Wi-Fi', '2FA': '2FA' };
const KNOWN_WORD = new RegExp(`(${Object.keys(KNOWN_WORDS).join('|')})(?![a-z])`);

/** camelCase in words, lowercase but for its acronyms. */
function humps(part: string): string[] {
  return part
    .replace(/([a-z0-9])([A-Z])/g, '$1 $2')
    .replace(/([A-Z]+)([A-Z][a-z])/g, '$1 $2')
    .split(' ')
    .filter(Boolean)
    .map((w) => (/^[A-Z][A-Z0-9]+$/.test(w) ? w : w.toLowerCase()));
}

/**
 * A camelCase key in words, lowercase but for its acronyms and the mixed-case words it knows: `blockTethering` →
 * "block tethering", `enableUSB` → "enable USB", `USBMode` → "USB mode", `enableIPv6` → "enable IPv6", `allowWiFi` →
 * "allow Wi-Fi".
 */
function words(key: string): string {
  // split() with a capturing group puts each known word at an odd index.
  return key
    .split(KNOWN_WORD)
    .flatMap((part, i) => (i % 2 ? [KNOWN_WORDS[part]] : humps(part)))
    .join(' ');
}

/**
 * config.apply outcome key → label: `policies.usbStorage` → "USB storage", `kiosk` → "Kiosk mode", `kiosk.guard` →
 * "Kiosk protection", a server plugin's `policies.x.netaccess.blockTethering` → "netaccess: block tethering".
 */
export function outcomeKeyLabel(key: string): string {
  if (key.startsWith('appPermissions.')) {
    const rest = key.slice('appPermissions.'.length);
    const split = rest.indexOf('.android.permission.');
    if (split > 0) return `${rest.slice(0, split)}: ${words(rest.slice(split + '.android.permission.'.length)).toLowerCase()}`;
    return `App permission: ${rest}`;
  }
  const k = key.startsWith('policies.') ? key.slice('policies.'.length) : key;
  if (k === 'kiosk.guard') return 'Kiosk protection';
  if (k === 'apps' || k === 'applications') return 'Apps';
  if (k === 'systemUpdate') return defaultIntl.formatMessage(outcomeMessages.systemUpdateLabel);
  if (k === 'organization') return defaultIntl.formatMessage(outcomeMessages.organizationLabel);
  if (k === 'organization.name') return defaultIntl.formatMessage(outcomeMessages.organizationNameLabel);
  if (k === 'organization.lockScreenInfo') return defaultIntl.formatMessage(outcomeMessages.organizationLockScreenInfoLabel);
  if (k === 'organization.shortSupportMessage') return defaultIntl.formatMessage(outcomeMessages.organizationShortSupportLabel);
  if (k === 'organization.longSupportMessage') return defaultIntl.formatMessage(outcomeMessages.organizationLongSupportLabel);
  if (k === 'system') return defaultIntl.formatMessage(outcomeMessages.systemLabel);
  if (k === 'system.screenTimeout') return defaultIntl.formatMessage(outcomeMessages.systemScreenTimeoutLabel);
  if (k === 'system.timeZone') return defaultIntl.formatMessage(outcomeMessages.systemTimeZoneLabel);
  if (k === 'system.autoTime') return defaultIntl.formatMessage(outcomeMessages.systemAutoTimeLabel);
  if (k === 'system.autoBrightness') return defaultIntl.formatMessage(outcomeMessages.systemAutoBrightnessLabel);
  if (k === 'system.brightness') return defaultIntl.formatMessage(outcomeMessages.systemBrightnessLabel);
  if (k === 'system.keepScreenOn') return defaultIntl.formatMessage(outcomeMessages.systemKeepScreenOnLabel);
  if (k === 'passwordPolicy') return defaultIntl.formatMessage(outcomeMessages.passwordPolicyLabel);
  if (k === 'privateDns') return defaultIntl.formatMessage(outcomeMessages.privateDnsLabel);
  if (k === 'checkInSchedule') return defaultIntl.formatMessage(outcomeMessages.checkInScheduleLabel);
  const plugin = key.startsWith('policies.') ? PLUGIN_KEY.exec(k) : null;
  if (plugin) return `${plugin[1]}: ${words(plugin[2])}`;
  return FIELD_LABEL.get(k) ?? key;
}

export type OutcomeKind = 'applied' | 'failed' | 'unsupported' | 'deferred';

export interface Outcome {
  key: string;
  label: string;
  kind: OutcomeKind;
  /** The value column ("Applied", "Failed", "Not supported", "Deferred"). */
  text: string;
  /** The reason after "failed: " / "deferred: ". */
  reason?: string;
}

/** Context the console already knows when it explains a device-specific unsupported outcome. */
export interface OutcomeDeviceContext {
  androidSdkInt?: number;
  isDeviceOwner?: boolean;
}

/** Minimum Android API level and release name for version-gated core policy outcomes. */
const VERSION_GATED_POLICY: Readonly<Record<string, { minApi: number; android: string }>> = {
  'policies.locationServices': { minApi: 30, android: '11' },
  'policies.airplaneMode': { minApi: 28, android: '9' },
  'policies.bluetoothSharing': { minApi: 26, android: '8.0' },
  'policies.dateTime': { minApi: 28, android: '9' },
  'system.screenTimeout': { minApi: 28, android: '9' },
  'system.timeZone': { minApi: 28, android: '9' },
  'system.autoBrightness': { minApi: 28, android: '9' },
  'system.brightness': { minApi: 28, android: '9' },
};

/**
 * An older agent and an older Android release both return the wire-level `unsupported` outcome. Give version-gated
 * core policies a useful, truthful distinction without inventing a new protocol result reason.
 */
export function unsupportedOutcomeReason(
  key: string,
  context: OutcomeDeviceContext,
  intl?: IntlShape,
): string | undefined {
  const fmt = intl ?? defaultIntl;
  if (key === 'policies.usbDebugging') {
    if (context.isDeviceOwner === false) return fmt.formatMessage(outcomeMessages.deviceOwnerRequired);
    return fmt.formatMessage(outcomeMessages.usbDebuggingAgent);
  }
  if (key === 'organization' || key.startsWith('organization.')) {
    if (context.isDeviceOwner === false) return fmt.formatMessage(outcomeMessages.deviceOwnerRequired);
    if (key === 'organization.name' && context.androidSdkInt != null && context.androidSdkInt < 26) {
      return fmt.formatMessage(outcomeMessages.organizationNameAndroid8, { sdkInt: context.androidSdkInt });
    }
    return fmt.formatMessage(outcomeMessages.organizationAgent);
  }
  if (key === 'systemUpdate') {
    if (context.isDeviceOwner === false) return fmt.formatMessage(outcomeMessages.deviceOwnerRequired);
    if (context.androidSdkInt != null && context.androidSdkInt < 28) {
      return fmt.formatMessage(outcomeMessages.systemUpdateFreezeAndroid9, {
        sdkInt: context.androidSdkInt,
      });
    }
    return fmt.formatMessage(outcomeMessages.systemUpdateAgent);
  }
  if (key === 'system' || key === 'system.autoTime' || key === 'system.keepScreenOn') {
    if (context.isDeviceOwner === false) return fmt.formatMessage(outcomeMessages.deviceOwnerRequired);
    return fmt.formatMessage(outcomeMessages.systemSettingsAgent);
  }
  if (key === 'policies.usbDataSignaling') {
    if (context.isDeviceOwner === false) return fmt.formatMessage(outcomeMessages.deviceOwnerRequired);
    if (context.androidSdkInt != null && context.androidSdkInt < 31) {
      return fmt.formatMessage(outcomeMessages.usbDataSignalingApi, { sdk: context.androidSdkInt });
    }
    return fmt.formatMessage(outcomeMessages.usbDataSignalingHalOrAgent);
  }
  if (key === 'passwordPolicy') {
    if (context.isDeviceOwner === false) return fmt.formatMessage(outcomeMessages.deviceOwnerRequired);
    if (context.androidSdkInt != null && context.androidSdkInt < 31) {
      return fmt.formatMessage(outcomeMessages.passwordPolicyApi, { sdk: context.androidSdkInt });
    }
    return fmt.formatMessage(outcomeMessages.agent070Required);
  }
  if (key === 'privateDns') {
    if (context.isDeviceOwner === false) return fmt.formatMessage(outcomeMessages.deviceOwnerRequired);
    if (context.androidSdkInt != null && context.androidSdkInt < 29) {
      return fmt.formatMessage(outcomeMessages.privateDnsApi, { sdk: context.androidSdkInt });
    }
    return fmt.formatMessage(outcomeMessages.agent070Required);
  }
  if (
    key === 'policies.installUnknownSources' ||
    key === 'policies.uninstallApps' ||
    key === 'policies.keyguard'
  ) {
    if (context.isDeviceOwner === false) return fmt.formatMessage(outcomeMessages.deviceOwnerRequired);
    return fmt.formatMessage(outcomeMessages.agent070Required);
  }
  const gate = VERSION_GATED_POLICY[key];
  if (!gate) return undefined;
  if (context.isDeviceOwner === false) return fmt.formatMessage(outcomeMessages.deviceOwnerRequired);
  if (context.androidSdkInt != null && context.androidSdkInt < gate.minApi) {
    return `Requires Android ${gate.android} or later (this device is API ${context.androidSdkInt}).`;
  }
  return `Requires an agent that supports ${outcomeKeyLabel(key)}.`;
}

/** Localizes well-known agent deferral reasons for core policies while preserving unknown wire reasons verbatim. */
export function deferredOutcomeReason(
  key: string,
  reason: string | undefined,
  intl?: IntlShape,
): string | undefined {
  const fmt = intl ?? defaultIntl;
  if (key === 'policies.keyguard' && reason && /pin, pattern, or password|secure/i.test(reason)) {
    return fmt.formatMessage(outcomeMessages.keyguardDeviceSecure);
  }
  if (key === 'policies.installUnknownSources' && reason && /kiosk/i.test(reason)) {
    return fmt.formatMessage(outcomeMessages.installUnknownSourcesInKiosk);
  }
  if (key === 'policies.uninstallApps' && reason && /uninstall/i.test(reason)) {
    return fmt.formatMessage(outcomeMessages.uninstallAppsInProgress);
  }
  if (key === 'privateDns' && reason && /host_not_serving/i.test(reason)) {
    return fmt.formatMessage(outcomeMessages.privateDnsHostNotServing);
  }
  return reason;
}

/** Classify one outcome string from `lastCommand.detail` (proto config-apply-result). */
export function classifyOutcome(key: string, raw: string): Outcome {
  const label = outcomeKeyLabel(key);
  const reasonOf = (p: string) => {
    const r = raw.slice(p.length).replace(/^[:\s]+/, '').trim();
    return r || undefined;
  };
  if (raw === 'applied') return { key, label, kind: 'applied', text: 'Applied' };
  if (raw === 'unsupported') return { key, label, kind: 'unsupported', text: 'Not supported' };
  if (raw === 'not-requested') return { key, label, kind: 'unsupported', text: 'Not requested by this app' };
  if (raw.startsWith('deferred')) return { key, label, kind: 'deferred', text: 'Deferred', reason: reasonOf('deferred') };
  if (raw.startsWith('failed')) return { key, label, kind: 'failed', text: 'Failed', reason: reasonOf('failed') };
  return { key, label, kind: 'failed', text: raw };
}

/** "4 settings applied, 1 failed, 1 not supported on this device." */
export function outcomeSummary(list: Outcome[]): string {
  const n = (k: OutcomeKind) => list.filter((o) => o.kind === k).length;
  const parts: string[] = [];
  const applied = n('applied');
  parts.push(`${applied} setting${applied === 1 ? '' : 's'} applied`);
  if (n('failed')) parts.push(`${n('failed')} failed`);
  if (n('deferred')) parts.push(`${n('deferred')} deferred`);
  if (n('unsupported')) parts.push(`${n('unsupported')} not supported on this device`);
  return `${parts.join(', ')}.`;
}

