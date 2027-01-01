import { describe, expect, it } from 'vitest';
import { classifyOutcome, deferredOutcomeReason, outcomeKeyLabel, unsupportedOutcomeReason } from './configOutcomes';

describe('outcomeKeyLabel', () => {
  it('names core’s keys after their configuration fields', () => {
    expect(outcomeKeyLabel('policies.usbStorage')).toBe('USB storage');
    expect(outcomeKeyLabel('policies.usbDebugging')).toBe('USB debugging');
    expect(outcomeKeyLabel('kiosk')).toBe('Kiosk mode');
    expect(outcomeKeyLabel('kiosk.guard')).toBe('Kiosk protection');
    expect(outcomeKeyLabel('location')).toBe('Location reporting');
    expect(outcomeKeyLabel('connectivity')).toBe('Connectivity');
    expect(classifyOutcome('policies.usbDebugging', 'failed: adb_enabled stayed 1')).toMatchObject({
      label: 'USB debugging',
      kind: 'failed',
      text: 'Failed',
      reason: 'adb_enabled stayed 1',
    });
  });

  it('names an inverted policy by its field, though its key is not the field’s', () => {
    expect(outcomeKeyLabel('policies.screenshots')).toBe('Screenshots');
    expect(outcomeKeyLabel('policies.factoryReset')).toBe('Factory reset');
    expect(outcomeKeyLabel('policies.safeBoot')).toBe('Safe Mode');
  });

  it('names a server plugin’s key (policies.x.<plugin>.<key>) by its plugin and its key in words', () => {
    expect(outcomeKeyLabel('policies.x.netaccess.vpn')).toBe('netaccess: vpn');
    expect(outcomeKeyLabel('policies.x.net-access.blockTethering')).toBe('net-access: block tethering');
    expect(classifyOutcome('policies.x.netaccess.vpn', 'unsupported')).toMatchObject({ label: 'netaccess: vpn', text: 'Not supported' });
  });

  it('keeps acronyms in a server plugin’s key as they are', () => {
    expect(outcomeKeyLabel('policies.x.netaccess.enableUSB')).toBe('netaccess: enable USB');
    expect(outcomeKeyLabel('policies.x.netaccess.USBMode')).toBe('netaccess: USB mode');
    expect(outcomeKeyLabel('policies.x.netaccess.blockUSBTethering')).toBe('netaccess: block USB tethering');
    expect(outcomeKeyLabel('policies.x.netaccess.usbStorage')).toBe('netaccess: usb storage');
  });

  it('writes the mixed-case words it knows as they are spelt: IPv4, IPv6, Wi-Fi, 2FA', () => {
    expect(outcomeKeyLabel('policies.x.netaccess.enableIPv6')).toBe('netaccess: enable IPv6');
    expect(outcomeKeyLabel('policies.x.netaccess.IPv4Only')).toBe('netaccess: IPv4 only');
    expect(outcomeKeyLabel('policies.x.netaccess.allowWiFi')).toBe('netaccess: allow Wi-Fi');
    expect(outcomeKeyLabel('policies.x.netaccess.blockWiFiDirect')).toBe('netaccess: block Wi-Fi direct');
    expect(outcomeKeyLabel('policies.x.netaccess.enable2FA')).toBe('netaccess: enable 2FA');
    expect(outcomeKeyLabel('policies.x.netaccess.preferIPv6OverWiFi')).toBe('netaccess: prefer IPv6 over Wi-Fi');
    // Only as a whole word: "WiFix" is not Wi-Fi.
    expect(outcomeKeyLabel('policies.x.netaccess.useWiFix')).toBe('netaccess: use wi fix');
  });

  it('shows any other unknown key as it is', () => {
    expect(outcomeKeyLabel('policies.somethingNew')).toBe('policies.somethingNew');
    expect(outcomeKeyLabel('policies.x.netaccess')).toBe('policies.x.netaccess');
  });

  it('labels a managed app permission and reports an app that does not request it', () => {
    expect(classifyOutcome('appPermissions.org.example.maps.android.permission.CAMERA', 'not-requested'))
      .toMatchObject({ label: 'org.example.maps: camera', text: 'Not requested by this app', kind: 'unsupported' });
  });

  it('names the 8 cellular and connectivity policy outcomes', () => {
    expect(outcomeKeyLabel('policies.mobileNetworks')).toBe('Mobile network settings');
    expect(outcomeKeyLabel('policies.dataRoaming')).toBe('Data roaming');
    expect(outcomeKeyLabel('policies.airplaneMode')).toBe('Airplane mode');
    expect(outcomeKeyLabel('policies.tethering')).toBe('Tethering and hotspot');
    expect(outcomeKeyLabel('policies.outgoingCalls')).toBe('Outgoing calls');
    expect(outcomeKeyLabel('policies.sms')).toBe('SMS');
    expect(outcomeKeyLabel('policies.networkReset')).toBe('Network reset');
    expect(outcomeKeyLabel('policies.bluetoothSharing')).toBe('Bluetooth sharing');
  });

  it('distinguishes an old Android release from an agent that lacks version-gated policy support', () => {
    expect(unsupportedOutcomeReason('policies.locationServices', { androidSdkInt: 28, isDeviceOwner: true }))
      .toBe('Requires Android 11 or later (this device is API 28).');
    expect(unsupportedOutcomeReason('policies.locationServices', { androidSdkInt: 34, isDeviceOwner: true }))
      .toBe('Requires an agent that supports Location services.');
    expect(unsupportedOutcomeReason('policies.locationServices', { androidSdkInt: 34, isDeviceOwner: false }))
      .toBe('Requires Device Owner mode.');

    expect(unsupportedOutcomeReason('policies.airplaneMode', { androidSdkInt: 27, isDeviceOwner: true }))
      .toBe('Requires Android 9 or later (this device is API 27).');
    expect(unsupportedOutcomeReason('policies.airplaneMode', { androidSdkInt: 28, isDeviceOwner: true }))
      .toBe('Requires an agent that supports Airplane mode.');
    expect(unsupportedOutcomeReason('policies.bluetoothSharing', { androidSdkInt: 25, isDeviceOwner: true }))
      .toBe('Requires Android 8.0 or later (this device is API 25).');
    expect(unsupportedOutcomeReason('policies.bluetoothSharing', { androidSdkInt: 26, isDeviceOwner: false }))
      .toBe('Requires Device Owner mode.');
  });

  it('labels systemUpdate as OS updates and explains unsupported outcomes', () => {
    expect(outcomeKeyLabel('systemUpdate')).toBe('OS updates');
    expect(classifyOutcome('systemUpdate', 'applied')).toMatchObject({ label: 'OS updates', kind: 'applied' });
    expect(unsupportedOutcomeReason('systemUpdate', { androidSdkInt: 27, isDeviceOwner: true }))
      .toBe('Freeze periods require Android 9 or later (this device is API 27).');
    expect(unsupportedOutcomeReason('systemUpdate', { androidSdkInt: 34, isDeviceOwner: false }))
      .toBe('Requires Device Owner mode.');
    expect(unsupportedOutcomeReason('systemUpdate', { androidSdkInt: 34, isDeviceOwner: true }))
      .toBe('Requires an agent that supports OS update policies.');
  });

  it('distinguishes non-DO mode from an older agent for USB debugging', () => {
    expect(unsupportedOutcomeReason('policies.usbDebugging', { androidSdkInt: 34, isDeviceOwner: false }))
      .toBe('Requires Device Owner mode.');
    expect(unsupportedOutcomeReason('policies.usbDebugging', { androidSdkInt: 34, isDeviceOwner: true }))
      .toBe('Requires agent 0.7.0 or later.');
    expect(unsupportedOutcomeReason('policies.usbDebugging', {}))
      .toBe('Requires agent 0.7.0 or later.');
  });

  it('labels organization outcomes and explains unsupported reasons', () => {
    expect(outcomeKeyLabel('organization')).toBe('Organization');
    expect(outcomeKeyLabel('organization.name')).toBe('Organization name');
    expect(outcomeKeyLabel('organization.lockScreenInfo')).toBe('Lock-screen text');
    expect(outcomeKeyLabel('organization.shortSupportMessage')).toBe('Short support message');
    expect(outcomeKeyLabel('organization.longSupportMessage')).toBe('Long support message');
    expect(classifyOutcome('organization.lockScreenInfo', 'applied')).toMatchObject({
      label: 'Lock-screen text',
      kind: 'applied',
    });
    expect(unsupportedOutcomeReason('organization', { androidSdkInt: 34, isDeviceOwner: false }))
      .toBe('Requires Device Owner mode.');
    expect(unsupportedOutcomeReason('organization.name', { androidSdkInt: 34, isDeviceOwner: false }))
      .toBe('Requires Device Owner mode.');
    expect(unsupportedOutcomeReason('organization.name', { androidSdkInt: 25, isDeviceOwner: true }))
      .toBe('Requires Android 8.0 or later (this device is API 25).');
    expect(unsupportedOutcomeReason('organization.name', { androidSdkInt: 26, isDeviceOwner: true }))
      .toBe('Requires agent 0.7.0 or later.');
    expect(unsupportedOutcomeReason('organization.lockScreenInfo', { androidSdkInt: 25, isDeviceOwner: true }))
      .toBe('Requires agent 0.7.0 or later.');
  });

  it('names and explains unsupported and deferred outcomes for the 4 app and hardware lockdown policies', () => {
    expect(outcomeKeyLabel('policies.installUnknownSources')).toBe('Install unknown apps');
    expect(outcomeKeyLabel('policies.uninstallApps')).toBe('App uninstalls');
    expect(outcomeKeyLabel('policies.usbDataSignaling')).toBe('USB data signaling');
    expect(outcomeKeyLabel('policies.keyguard')).toBe('Device lock screen');

    expect(unsupportedOutcomeReason('policies.usbDataSignaling', { androidSdkInt: 30, isDeviceOwner: true }))
      .toBe('Requires Android 12 or later (this device is API 30).');
    expect(unsupportedOutcomeReason('policies.usbDataSignaling', { androidSdkInt: 31, isDeviceOwner: true }))
      .toBe('Requires Android 12 with USB HAL 1.3 and agent 0.7.0 or later.');
    expect(unsupportedOutcomeReason('policies.usbDataSignaling', { androidSdkInt: 34, isDeviceOwner: false }))
      .toBe('Requires Device Owner mode.');

    for (const key of ['policies.installUnknownSources', 'policies.uninstallApps', 'policies.keyguard']) {
      expect(unsupportedOutcomeReason(key, { androidSdkInt: 34, isDeviceOwner: false }))
        .toBe('Requires Device Owner mode.');
      expect(unsupportedOutcomeReason(key, { androidSdkInt: 34, isDeviceOwner: true }))
        .toBe('Requires agent 0.7.0 or later.');
    }

    expect(
      deferredOutcomeReason(
        'policies.keyguard',
        'Lock screen stays enabled while a PIN, pattern, or password is set.',
      ),
    ).toBe('Lock screen stays enabled while a PIN, pattern, or password is set.');
    expect(
      deferredOutcomeReason(
        'policies.installUnknownSources',
        'Unknown sources stay blocked while the device is in kiosk mode.',
      ),
    ).toBe('Unknown sources stay blocked while the device is in kiosk mode.');
    expect(
      deferredOutcomeReason(
        'policies.uninstallApps',
        'A managed app uninstall is under way.',
      ),
    ).toBe('Deferred while a managed app uninstall is under way.');
  });

  it('labels dateTime and system sub-key outcomes and explains unsupported reasons', () => {
    expect(outcomeKeyLabel('policies.dateTime')).toBe('Date and time settings');
    expect(outcomeKeyLabel('system')).toBe('System and display');
    expect(outcomeKeyLabel('system.screenTimeout')).toBe('Screen timeout');
    expect(outcomeKeyLabel('system.timeZone')).toBe('Time zone');
    expect(outcomeKeyLabel('system.autoTime')).toBe('Automatic time');
    expect(outcomeKeyLabel('system.autoBrightness')).toBe('Adaptive brightness');
    expect(outcomeKeyLabel('system.brightness')).toBe('Screen brightness');
    expect(outcomeKeyLabel('system.keepScreenOn')).toBe('Keep screen on');

    expect(unsupportedOutcomeReason('policies.dateTime', { androidSdkInt: 27, isDeviceOwner: true }))
      .toBe('Requires Android 9 or later (this device is API 27).');
    expect(unsupportedOutcomeReason('system.screenTimeout', { androidSdkInt: 27, isDeviceOwner: true }))
      .toBe('Requires Android 9 or later (this device is API 27).');
    expect(unsupportedOutcomeReason('system.timeZone', { androidSdkInt: 27, isDeviceOwner: true }))
      .toBe('Requires Android 9 or later (this device is API 27).');
    expect(unsupportedOutcomeReason('system.autoBrightness', { androidSdkInt: 27, isDeviceOwner: true }))
      .toBe('Requires Android 9 or later (this device is API 27).');
    expect(unsupportedOutcomeReason('system.brightness', { androidSdkInt: 27, isDeviceOwner: true }))
      .toBe('Requires Android 9 or later (this device is API 27).');
    expect(unsupportedOutcomeReason('system.autoTime', { androidSdkInt: 27, isDeviceOwner: false }))
      .toBe('Requires Device Owner mode.');
    expect(unsupportedOutcomeReason('system.keepScreenOn', { androidSdkInt: 27, isDeviceOwner: true }))
      .toBe('Requires agent 0.7.0 or later.');
  });

  it('labels passwordPolicy and privateDns and explains unsupported and host_not_serving outcomes', () => {
    expect(outcomeKeyLabel('passwordPolicy')).toBe('Password policy');
    expect(outcomeKeyLabel('privateDns')).toBe('Private DNS');
    expect(classifyOutcome('passwordPolicy', 'applied')).toMatchObject({ label: 'Password policy', kind: 'applied' });
    expect(classifyOutcome('privateDns', 'deferred: host_not_serving')).toMatchObject({
      label: 'Private DNS',
      kind: 'deferred',
      reason: 'host_not_serving',
    });

    expect(unsupportedOutcomeReason('passwordPolicy', { androidSdkInt: 30, isDeviceOwner: true }))
      .toBe('Passcode complexity requires Android 12 or later (this device is API 30).');
    expect(unsupportedOutcomeReason('passwordPolicy', { androidSdkInt: 34, isDeviceOwner: true }))
      .toBe('Requires agent 0.7.0 or later.');
    expect(unsupportedOutcomeReason('passwordPolicy', { androidSdkInt: 34, isDeviceOwner: false }))
      .toBe('Requires Device Owner mode.');

    expect(unsupportedOutcomeReason('privateDns', { androidSdkInt: 28, isDeviceOwner: true }))
      .toBe('Requires Android 10 or later (this device is API 28).');
    expect(unsupportedOutcomeReason('privateDns', { androidSdkInt: 34, isDeviceOwner: true }))
      .toBe('Requires agent 0.7.0 or later.');
    expect(unsupportedOutcomeReason('privateDns', { androidSdkInt: 34, isDeviceOwner: false }))
      .toBe('Requires Device Owner mode.');

    expect(deferredOutcomeReason('privateDns', 'host_not_serving'))
      .toBe('DNS-over-TLS host could not be reached. The agent retries automatically every 30 minutes.');
  });

  it('labels checkInSchedule as Connectivity schedule', () => {
    expect(outcomeKeyLabel('checkInSchedule')).toBe('Connectivity schedule');
    expect(classifyOutcome('checkInSchedule', 'unsupported')).toMatchObject({
      key: 'checkInSchedule',
      label: 'Connectivity schedule',
      kind: 'unsupported',
      text: 'Not supported',
    });
  });
});
