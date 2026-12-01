import { describe, expect, it } from 'vitest';
import {
  buildProvisioningPayload,
  extrasInCode,
  extrasLeftOut,
  extrasUnchecked,
  parseExtraQrParameters,
  qrParametersLeftOut,
  storedQrParameters,
  summarizeQrExtras,
} from './provisioning';

const P = 'android.app.extra.';
const LOCALE = `${P}PROVISIONING_LOCALE`;
const TZ = `${P}PROVISIONING_TIME_ZONE`;
const SKIP = `${P}PROVISIONING_SKIP_EDUCATION_SCREENS`;
const COMPONENT = `${P}PROVISIONING_DEVICE_ADMIN_COMPONENT_NAME`;
const EXTRAS = `${P}PROVISIONING_ADMIN_EXTRAS_BUNDLE`;
const W = `${P}PROVISIONING_WIFI_`;

describe('parseExtraQrParameters', () => {
  it('adds nothing for empty text', () => {
    expect(parseExtraQrParameters(null)).toEqual({ entries: {}, ignored: [], error: false });
    expect(parseExtraQrParameters('  \n ')).toEqual({ entries: {}, ignored: [], error: false });
  });

  it('reads one JSON object, the stored form', () => {
    expect(parseExtraQrParameters(`{ "${LOCALE}": "de_DE", }`).entries).toEqual({ [LOCALE]: 'de_DE' });
  });

  it("reads the legacy launcher's members-without-braces form, trailing comma included", () => {
    const r = parseExtraQrParameters(`"${LOCALE}": "fr_FR",\n"${TZ}": "Europe/Paris",\n"${SKIP}": true,\n`);
    expect(r.error).toBe(false);
    expect(r.entries).toEqual({ [LOCALE]: 'fr_FR', [TZ]: 'Europe/Paris', [SKIP]: true });
  });

  it('adds nothing from text it cannot read, and says so', () => {
    for (const text of [`"${LOCALE}": fr_FR`, '[1, 2]', '"x"', `{"${LOCALE}": "fr_FR"} trailing`, `{"${P}A": 1e400}`, `"${P}A": 12345678901234567890`]) {
      expect(parseExtraQrParameters(text)).toEqual({ entries: {}, ignored: [], error: true });
    }
  });

  it('leaves out the protected entries', () => {
    const r = parseExtraQrParameters(`"${COMPONENT}": "evil/.Admin", "${LOCALE}": "fr_FR"`);
    expect(r.entries).toEqual({ [LOCALE]: 'fr_FR' });
    expect(r.ignored).toEqual([COMPONENT]);
  });
});

describe('storedQrParameters', () => {
  it('writes one JSON object, an entry per line, from either form', () => {
    const object = `{\n  "${LOCALE}": "fr_FR",\n  "${SKIP}": true\n}`;
    expect(storedQrParameters(`"${LOCALE}": "fr_FR",\n"${SKIP}": true,`)).toBe(object);
    expect(storedQrParameters(`{"${LOCALE}":"fr_FR","${SKIP}":true}`)).toBe(object);
    expect(storedQrParameters(object)).toBe(object);
  });

  it('is empty without entries, and null while the text cannot be read', () => {
    expect(storedQrParameters(null)).toBe('');
    expect(storedQrParameters(' {} ')).toBe('');
    expect(storedQrParameters('"x": tru')).toBeNull();
  });

  it('never stores a number as another value than the one typed', () => {
    expect(storedQrParameters(`{"${P}A": 1e400}`)).toBeNull();
    expect(storedQrParameters(`{"${P}A": 9007199254740993}`)).toBeNull();
    expect(storedQrParameters(`{"${P}A": 9007199254740991, "${P}B": -1.5}`)).toBe(`{\n  "${P}A": 9007199254740991,\n  "${P}B": -1.5\n}`);
  });

  it('keeps every entry, the ones the code leaves out included', () => {
    const text = storedQrParameters(`"${COMPONENT}": "x", "x.y": 1, "__proto__": 2`);
    expect(Object.keys(JSON.parse(text as string))).toEqual([COMPONENT, 'x.y', '__proto__']);
  });
});

describe('buildProvisioningPayload with extras', () => {
  it('adds the extras and keeps the token, the agent and the page Wi-Fi', () => {
    const p = JSON.parse(
      buildProvisioningPayload('tok-1', { ssid: 'club', password: 'correct horse', security: 'WPA' }, {
        [LOCALE]: 'fr_FR',
        [COMPONENT]: 'evil/.Admin',
        [`${W}SSID`]: 'other',
      }),
    );
    expect(p[LOCALE]).toBe('fr_FR');
    expect(p[COMPONENT]).not.toBe('evil/.Admin');
    expect(p[EXTRAS]['com.mdmesh.ENROLL_TOKEN']).toBe('tok-1');
    expect(p[`${W}SSID`]).toBe('club');
  });

  it('never lets a configuration replace the enrollment bundle: its token and its server', () => {
    const p = JSON.parse(buildProvisioningPayload('tok-1', undefined, { [EXTRAS]: { 'com.mdmesh.ENROLL_TOKEN': 'other' } }));
    expect(p[EXTRAS]['com.mdmesh.ENROLL_TOKEN']).toBe('tok-1');
    expect(p[EXTRAS]['com.mdmesh.SERVER_URL']).toBe(window.location.origin);
    expect(parseExtraQrParameters(JSON.stringify({ [EXTRAS]: {} })).ignored).toEqual([EXTRAS]);
  });

  it("never lets an extra change MDMesh's defaults (system apps stay enabled, no encryption step)", () => {
    const p = JSON.parse(
      buildProvisioningPayload('t', undefined, {
        [`${P}PROVISIONING_LEAVE_ALL_SYSTEM_APPS_ENABLED`]: false,
        [`${P}PROVISIONING_SKIP_ENCRYPTION`]: false,
      }),
    );
    expect(p[`${P}PROVISIONING_LEAVE_ALL_SYSTEM_APPS_ENABLED`]).toBe(true);
    expect(p[`${P}PROVISIONING_SKIP_ENCRYPTION`]).toBe(true);
  });
});

describe("Wi-Fi is the Enroll page's choice", () => {
  const extras = { [`${W}SSID`]: 'other', [`${W}PASSWORD`]: 'secret', [`${W}HIDDEN`]: true, [LOCALE]: 'fr_FR' };

  it('leaves every Wi-Fi entry out when the page puts no network in the code', () => {
    const p = JSON.parse(buildProvisioningPayload('t', undefined, extras));
    expect(p[`${W}SSID`]).toBeUndefined();
    expect(p[`${W}PASSWORD`]).toBeUndefined();
    expect(p[`${W}HIDDEN`]).toBeUndefined();
    expect(p[LOCALE]).toBe('fr_FR');
  });

  it("keeps the page's network, with a hidden-network entry, never another network or password", () => {
    const p = JSON.parse(buildProvisioningPayload('t', { ssid: 'club', password: 'longenough', security: 'WPA' }, extras));
    expect(p[`${W}SSID`]).toBe('club');
    expect(p[`${W}PASSWORD`]).toBe('longenough');
    expect(p[`${W}HIDDEN`]).toBe(true);
  });

  it('drops a stored password with an open page network', () => {
    const p = JSON.parse(buildProvisioningPayload('t', { ssid: 'club', security: 'NONE' }, { [`${W}PASSWORD`]: 'secret' }));
    expect(p[`${W}SSID`]).toBe('club');
    expect(p[`${W}PASSWORD`]).toBeUndefined();
  });

  it('leaves out a page network that cannot be joined, and the Wi-Fi entries with it', () => {
    const p = JSON.parse(buildProvisioningPayload('t', { ssid: 'club', security: 'WPA' }, extras));
    expect(p[`${W}SSID`]).toBeUndefined();
    expect(p[`${W}PASSWORD`]).toBeUndefined();
    expect(p[`${W}HIDDEN`]).toBeUndefined();
  });

  it('keeps only a hidden network, with the page network, and lists what it leaves out (a proxy too)', () => {
    const wifi = { [`${W}HIDDEN`]: true, [`${W}PROXY_HOST`]: 'p', [`${W}PAC_URL`]: 'u', [`${W}EAP_METHOD`]: 'PEAP' };
    expect(Object.keys(extrasInCode(wifi, true))).toEqual([`${W}HIDDEN`]);
    expect(extrasLeftOut(wifi, true).wifi.sort()).toEqual([`${W}EAP_METHOD`, `${W}PAC_URL`, `${W}PROXY_HOST`]);
    expect(extrasLeftOut(wifi, false).wifi).toHaveLength(4);
  });
});

describe('known entries are checked, other provisioning entries go in as typed', () => {
  it('passes on known entries with a valid value and unknown ones with a plain value, and leaves out the rest by reason', () => {
    const extras = {
      [`${P}PROVISIONING_SENSORS_PERMISSION_GRANT_OPT_OUT`]: true,
      [`${P}PROVISIONING_LOCAL_TIME`]: 1767225600000,
      [`${P}PROVISIONING_ORGANIZATION_NAME`]: 'Club',
      [`${P}PROVISIONING_SUPPORT_URL`]: 'https://example.org/help',
      [`${P}PROVISIONING_DISCLAIMERS`]: [],
      'x.y': 1,
      [SKIP]: 'true',
      [LOCALE]: 'fr_FR; drop',
      [`${P}PROVISIONING_FUTURE`]: 'x',
    };
    expect(Object.keys(extrasInCode(extras, false)).sort()).toEqual([
      `${P}PROVISIONING_FUTURE`,
      `${P}PROVISIONING_LOCAL_TIME`,
      `${P}PROVISIONING_ORGANIZATION_NAME`,
      `${P}PROVISIONING_SENSORS_PERMISSION_GRANT_OPT_OUT`,
      `${P}PROVISIONING_SUPPORT_URL`,
    ]);
    expect(extrasUnchecked(extras, false)).toEqual([`${P}PROVISIONING_FUTURE`]);
    const out = extrasLeftOut(extras, false);
    expect(out.invalid.sort()).toEqual([`${P}PROVISIONING_DISCLAIMERS`, LOCALE, SKIP]);
    expect(out.unsupported).toEqual(['x.y']);
    const p = JSON.parse(buildProvisioningPayload('t', undefined, extras));
    expect(p['x.y']).toBeUndefined();
    expect(p[`${P}PROVISIONING_DISCLAIMERS`]).toBeUndefined();
    expect(p[SKIP]).toBeUndefined();
  });

  it('takes offline provisioning as a known true/false entry', () => {
    const key = `${P}PROVISIONING_ALLOW_OFFLINE`;
    expect(JSON.parse(buildProvisioningPayload('t', undefined, { [key]: true }))[key]).toBe(true);
    expect(extrasUnchecked({ [key]: true }, false)).toEqual([]);
    expect(extrasLeftOut({ [key]: 'true' }, false).invalid).toEqual([key]);
  });

  it('never passes on an entry about the agent package or a role holder package, known by name or not', () => {
    const text = JSON.stringify({
      [`${P}PROVISIONING_DEVICE_ADMIN_PACKAGE_DOWNLOAD_COOKIE_HEADER`]: 'a=b',
      [`${P}PROVISIONING_DEVICE_ADMIN_MINIMUM_VERSION_CODE`]: 1,
      [`${P}PROVISIONING_ROLE_HOLDER_PACKAGE_DOWNLOAD_LOCATION`]: 'https://example.org/x.apk',
    });
    const read = parseExtraQrParameters(text);
    expect(read.entries).toEqual({});
    expect(read.ignored).toHaveLength(3);
    expect(qrParametersLeftOut(text).protected).toHaveLength(3);
    expect(extrasInCode({ [`${P}PROVISIONING_ROLE_HOLDER_EXTRAS_BUNDLE`]: 'x' }, false)).toEqual({});
  });

  it.each([
    [LOCALE, 'fr-FR'],
    [LOCALE, 'FR_fr'],
    [LOCALE, 'fr_FR; drop'],
    [TZ, 'Europe/Pariss'],
    [TZ, 'europe/paris'],
    [TZ, 'Europe/paris'],
    [TZ, 'us/eastern'],
    [TZ, 'US/eastern'],
    [TZ, 'gmt'],
    [TZ, 'etc/utc'],
    [TZ, 'asia/kolkata'],
    [TZ, '+01'],
    [TZ, '+0100'],
    [TZ, 'GMT+1'],
    [SKIP, 'true'],
    [`${P}PROVISIONING_USE_MOBILE_DATA`, 'true'],
    [`${P}PROVISIONING_ALLOW_OFFLINE`, 1],
    [`${W}HIDDEN`, 'true'],
    [`${P}PROVISIONING_SENSORS_PERMISSION_GRANT_OPT_OUT`, 1],
    [`${P}PROVISIONING_LOCAL_TIME`, -1],
    [`${P}PROVISIONING_LOCAL_TIME`, 1.5],
    [`${P}PROVISIONING_LOCAL_TIME`, '1767225600000'],
    [`${P}PROVISIONING_ORGANIZATION_NAME`, ''],
    [`${P}PROVISIONING_ORGANIZATION_NAME`, 'x'.repeat(101)],
    [`${P}PROVISIONING_SUPPORT_URL`, 'http://example.org'],
    [`${P}PROVISIONING_SUPPORT_URL`, `https://example.org/${'x'.repeat(200)}`],
  ])('leaves out a value a known entry does not take: %s = %j', (key, value) => {
    expect(extrasInCode({ [key]: value }, true)).toEqual({});
    expect(extrasLeftOut({ [key]: value }, true).invalid).toEqual([key]);
  });

  it.each([
    [LOCALE, 'fr'],
    [LOCALE, 'fr_FR'],
    [LOCALE, 'es_419'],
    [LOCALE, 'zh_Hans_CN'],
    [TZ, 'Europe/Paris'],
    [TZ, 'UTC'],
    [TZ, 'Etc/GMT+1'],
    [TZ, 'US/Eastern'],
    [TZ, 'GMT'],
    [TZ, 'Asia/Kolkata'],
    [TZ, 'Asia/Calcutta'],
    [TZ, 'America/Port-au-Prince'],
    [TZ, 'America/Argentina/Buenos_Aires'],
    [`${P}PROVISIONING_ORGANIZATION_NAME`, 'x'.repeat(100)],
    [`${P}PROVISIONING_LOCAL_TIME`, 0],
    [`${W}HIDDEN`, false],
  ])('passes on a value a known entry takes: %s = %j', (key, value) => {
    expect(extrasInCode({ [key]: value }, true)).toEqual({ [key]: value });
    expect(extrasUnchecked({ [key]: value }, true)).toEqual([]);
  });

  it('leaves out a number an unknown entry could not keep as typed', () => {
    const extras = { [`${P}A`]: 2 ** 53 + 2, [`${P}B`]: Infinity, [`${P}C`]: 1.5, [`${P}D`]: 2 ** 53 - 1 };
    expect(Object.keys(extrasInCode(extras, false))).toEqual([`${P}C`, `${P}D`]);
    expect(extrasLeftOut(extras, false).invalid).toEqual([`${P}A`, `${P}B`]);
  });

  it('takes only names an Android entry can have: the prefix, then capitals', () => {
    const slips = [P, `${P}PROVISIONING_LOCALE `, `${P}provisioning_locale`, `${P}Provisioning_Locale`, ` ${LOCALE}`, 'PROVISIONING_LOCALE'];
    const extras = Object.fromEntries(slips.map((k) => [k, 'fr_FR']));
    expect(extrasInCode(extras, false)).toEqual({});
    expect(extrasLeftOut(extras, false).unsupported).toEqual(slips);
    expect(extrasUnchecked(extras, false)).toEqual([]);
  });
});

describe('qrParametersLeftOut, for the editor', () => {
  it('names the entries that never go in the code, by reason, without their prefix', () => {
    const text = JSON.stringify({
      [`${W}SSID`]: 'other',
      [`${W}PROXY_HOST`]: 'p',
      [`${W}HIDDEN`]: true,
      [`${P}PROVISIONING_LEAVE_ALL_SYSTEM_APPS_ENABLED`]: false,
      'x.y': 1,
      PROVISIONING_LOCALE: 'fr_FR',
      [`${P}provisioning_locale`]: 'fr_FR',
      [SKIP]: 'yes',
    });
    expect(qrParametersLeftOut(text)).toEqual({
      wifi: ['PROVISIONING_WIFI_SSID', 'PROVISIONING_WIFI_PROXY_HOST'],
      protected: ['PROVISIONING_LEAVE_ALL_SYSTEM_APPS_ENABLED'],
      unsupported: ['x.y', 'PROVISIONING_LOCALE', `${P}provisioning_locale`],
      invalid: ['PROVISIONING_SKIP_EDUCATION_SCREENS'],
    });
    expect(qrParametersLeftOut('"x": tru')).toEqual({ wifi: [], protected: [], unsupported: [], invalid: [] });
  });
});

describe('keys named like JavaScript object members', () => {
  const names = ['constructor', '__proto__', 'toString', 'hasOwnProperty', 'valueOf', 'isPrototypeOf', 'toLocaleString'];

  it('never reach the code, with the prefix or without, never throw, and are pointed out', () => {
    for (const name of names) {
      const text = `"x.y": 1,\n"${P}${name}": "yyy",\n"${name}": "x"`;
      const entries = parseExtraQrParameters(text).entries;
      const payload = JSON.parse(buildProvisioningPayload('t', undefined, entries));
      expect(Object.keys(payload).some((k) => k.endsWith(name))).toBe(false);
      expect(qrParametersLeftOut(text).unsupported).toEqual(['x.y', `${P}${name}`, name]);
      expect(() => extrasLeftOut(entries, true)).not.toThrow();
      expect(storedQrParameters(text)).toBe(`{\n  "x.y": 1,\n  "${P}${name}": "yyy",\n  "${name}": "x"\n}`);
    }
  });
});

describe('summarizeQrExtras', () => {
  it('words the entries it knows and counts the rest', () => {
    const s = summarizeQrExtras({
      [LOCALE]: 'fr_FR',
      [TZ]: 'Europe/Paris',
      [SKIP]: true,
      [`${P}PROVISIONING_USE_MOBILE_DATA`]: true,
      [`${W}HIDDEN`]: false,
      [`${P}PROVISIONING_SENSORS_PERMISSION_GRANT_OPT_OUT`]: true,
    });
    // HIDDEN false still goes in the code, so it is counted with the other entries.
    // SKIP_EDUCATION_SCREENS is counted, not worded: in a QR code Android's own setup ignores it.
    expect(s).toEqual({ locale: 'fr_FR', timeZone: 'Europe/Paris', mobileData: true, hiddenWifi: false, others: 3 });
  });

  it('counts every entry it cannot word, a default value included, since it goes in the code', () => {
    const s = summarizeQrExtras({ [`${W}HIDDEN`]: 'true', [`${P}PROVISIONING_USE_MOBILE_DATA`]: false });
    expect(s.hiddenWifi).toBe(false);
    expect(s.mobileData).toBe(false);
    expect(s.others).toBe(2);
    expect(summarizeQrExtras({ [LOCALE]: true }).others).toBe(1);
  });
});
