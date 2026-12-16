import { createIntl } from 'react-intl';
import { describe, expect, it } from 'vitest';
import { classifyOutcome, outcomeKeyLabel, unsupportedOutcomeReason } from './configOutcomes';

const intl = createIntl({ locale: 'en' });

describe('outcomeKeyLabel', () => {
  it('names core’s keys after their configuration fields', () => {
    expect(outcomeKeyLabel(intl, 'policies.usbStorage')).toBe('USB storage');
    expect(outcomeKeyLabel(intl, 'kiosk')).toBe('Kiosk mode');
    expect(outcomeKeyLabel(intl, 'kiosk.guard')).toBe('Kiosk protection');
    expect(outcomeKeyLabel(intl, 'location')).toBe('Location reporting');
    expect(outcomeKeyLabel(intl, 'connectivity')).toBe('Connectivity');
  });

  it('names an inverted policy by its field, though its key is not the field’s', () => {
    expect(outcomeKeyLabel(intl, 'policies.screenshots')).toBe('Screenshots');
    expect(outcomeKeyLabel(intl, 'policies.factoryReset')).toBe('Factory reset');
    expect(outcomeKeyLabel(intl, 'policies.safeBoot')).toBe('Safe Mode');
  });

  it('names a server plugin’s key (policies.x.<plugin>.<key>) by its plugin and its key in words', () => {
    expect(outcomeKeyLabel(intl, 'policies.x.netaccess.vpn')).toBe('netaccess: vpn');
    expect(outcomeKeyLabel(intl, 'policies.x.net-access.blockTethering')).toBe('net-access: block tethering');
    expect(classifyOutcome(intl, 'policies.x.netaccess.vpn', 'unsupported')).toMatchObject({ label: 'netaccess: vpn', text: 'Not supported' });
  });

  it('keeps acronyms in a server plugin’s key as they are', () => {
    expect(outcomeKeyLabel(intl, 'policies.x.netaccess.enableUSB')).toBe('netaccess: enable USB');
    expect(outcomeKeyLabel(intl, 'policies.x.netaccess.USBMode')).toBe('netaccess: USB mode');
    expect(outcomeKeyLabel(intl, 'policies.x.netaccess.blockUSBTethering')).toBe('netaccess: block USB tethering');
    expect(outcomeKeyLabel(intl, 'policies.x.netaccess.usbStorage')).toBe('netaccess: usb storage');
  });

  it('writes the mixed-case words it knows as they are spelt: IPv4, IPv6, Wi-Fi, 2FA', () => {
    expect(outcomeKeyLabel(intl, 'policies.x.netaccess.enableIPv6')).toBe('netaccess: enable IPv6');
    expect(outcomeKeyLabel(intl, 'policies.x.netaccess.IPv4Only')).toBe('netaccess: IPv4 only');
    expect(outcomeKeyLabel(intl, 'policies.x.netaccess.allowWiFi')).toBe('netaccess: allow Wi-Fi');
    expect(outcomeKeyLabel(intl, 'policies.x.netaccess.blockWiFiDirect')).toBe('netaccess: block Wi-Fi direct');
    expect(outcomeKeyLabel(intl, 'policies.x.netaccess.enable2FA')).toBe('netaccess: enable 2FA');
    expect(outcomeKeyLabel(intl, 'policies.x.netaccess.preferIPv6OverWiFi')).toBe('netaccess: prefer IPv6 over Wi-Fi');
    // Only as a whole word: "WiFix" is not Wi-Fi.
    expect(outcomeKeyLabel(intl, 'policies.x.netaccess.useWiFix')).toBe('netaccess: use wi fix');
  });

  it('shows any other unknown key as it is', () => {
    expect(outcomeKeyLabel(intl, 'policies.somethingNew')).toBe('policies.somethingNew');
    expect(outcomeKeyLabel(intl, 'policies.x.netaccess')).toBe('policies.x.netaccess');
  });

  it('labels a managed app permission and reports an app that does not request it', () => {
    expect(classifyOutcome(intl, 'appPermissions.org.example.maps.android.permission.CAMERA', 'not-requested'))
      .toMatchObject({ label: 'org.example.maps: camera', text: 'Not requested by this app', kind: 'unsupported' });
  });

  it('labels an app access rule by its package', () => {
    expect(outcomeKeyLabel(intl, 'appAccess.com.android.chrome')).toBe('App access: com.android.chrome');
  });

  it('reports an app that is not installed as unsupported, not as a failure', () => {
    expect(classifyOutcome(intl, 'appAccess.com.example.missing', 'not-installed')).toEqual({
      key: 'appAccess.com.example.missing',
      label: 'App access: com.example.missing',
      kind: 'unsupported',
      text: 'Not installed',
    });
  });

  it('reports a refusal by Android as unsupported, with its reason', () => {
    expect(classifyOutcome(intl, 'appAccess.com.android.vending', 'refused: Android doesn’t allow suspending this app'))
      .toMatchObject({
        label: 'App access: com.android.vending',
        kind: 'unsupported',
        text: 'Refused by Android',
        reason: 'Android doesn’t allow suspending this app',
      });
    expect(classifyOutcome(intl, 'appAccess.com.example.a', 'refused: Android doesn\'t allow hiding this app (it is no longer restricted)'))
      .toMatchObject({ kind: 'unsupported', reason: 'Android doesn\'t allow hiding this app (it is no longer restricted)' });
    expect(classifyOutcome(intl, 'appAccess.com.example.a', 'refused')).toMatchObject({ kind: 'unsupported', reason: undefined });
  });

  it('keeps a kept app deferred and a failed rule failed, and an outcome it doesn’t know a failure', () => {
    expect(classifyOutcome(intl, 'appAccess.com.google.android.gms', 'deferred: kept: Google Play services'))
      .toMatchObject({ kind: 'deferred', text: 'Deferred', reason: 'kept: Google Play services' });
    expect(classifyOutcome(intl, 'appAccess.com.example.a', 'failed: couldn\'t save the app access record'))
      .toMatchObject({ kind: 'failed', reason: 'couldn\'t save the app access record' });
    expect(classifyOutcome(intl, 'appAccess.com.example.a', 'something-new')).toMatchObject({ kind: 'failed', text: 'something-new' });
  });

  it('distinguishes an old Android release from an agent that lacks Location-services support', () => {
    expect(unsupportedOutcomeReason('policies.locationServices', { androidSdkInt: 28, isDeviceOwner: true }))
      .toBe('Requires Android 11 or later (this device is API 28).');
    expect(unsupportedOutcomeReason('policies.locationServices', { androidSdkInt: 34, isDeviceOwner: true }))
      .toBe('Requires an agent that supports Location services.');
    expect(unsupportedOutcomeReason('policies.locationServices', { androidSdkInt: 34, isDeviceOwner: false }))
      .toBe('Requires Device Owner mode.');
  });
});
