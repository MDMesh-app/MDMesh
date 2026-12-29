import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { describe, expect, it } from 'vitest';
import {
  CONFIG_FIELDS,
  deepEqual,
  KIOSK_AFFECTING_KEYS,
  LEGACY_FIELDS,
  PRIMARY_FIELDS,
  readConfigField,
  writeConfigField,
} from './configFields';
import { CORE_CONFIG } from '../ext/core/config';
import type { Configuration } from '../api/configurations';

describe('Factory reset field', () => {
  const field = CONFIG_FIELDS.find((f) => f.key === 'disableFactoryReset');

  it('says the console wipe lifts the block', () => {
    expect(field?.help).toContain('lifts the block first');
  });

  // #222: older agents wipe with the block on, and some vendor recoveries then stop mid-wipe.
  it('tells admins of agents before 0.5.1 to allow and sync before wiping', () => {
    expect(field?.more).toContain('Agents before 0.5.1');
    expect(field?.more).toContain('set this to Allow');
  });
});

describe('Accounts field', () => {
  const field = CONFIG_FIELDS.find((f) => f.key === 'modifyAccounts');

  // Saved as is, and sent as policies.modifyAccounts (true = allowed): Block must save false, Not managed null.
  it('saves Not managed, Allow and Block as null, true and false', () => {
    expect(field?.type).toBe('tri');
    expect(field?.wire).toBeUndefined();
    expect(field?.segments?.map((s) => [s.label, s.value])).toEqual([
      ['Not managed', null],
      ['Allow', true],
      ['Block', false],
    ]);
  });

  it('needs agent 0.7.0', () => {
    expect(field?.agent).toBe('0.7.0');
  });
});

describe('Cellular and connectivity policy fields', () => {
  const specs: Array<{ key: string; label: string; minApi?: number }> = [
    { key: 'mobileNetworks', label: 'Mobile network settings' },
    { key: 'dataRoaming', label: 'Data roaming' },
    { key: 'airplaneMode', label: 'Airplane mode', minApi: 28 },
    { key: 'tethering', label: 'Tethering and hotspot' },
    { key: 'outgoingCalls', label: 'Outgoing calls' },
    { key: 'sms', label: 'SMS' },
    { key: 'networkReset', label: 'Network reset' },
    { key: 'bluetoothSharing', label: 'Bluetooth sharing', minApi: 26 },
  ];

  it('stores all 8 toggles in configurations.policies with Allow/Block semantics, agent 0.7.0, and minApi where gated', () => {
    for (const spec of specs) {
      const field = CONFIG_FIELDS.find((f) => f.key === spec.key);
      expect(field, spec.key).toBeDefined();
      expect(field?.storage).toBe('policies');
      expect(field?.group).toBe('Network');
      expect(field?.type).toBe('tri');
      expect(field?.use).toBe('agent');
      expect(field?.agent).toBe('0.7.0');
      expect(field?.minApi).toBe(spec.minApi);
      expect(field?.label).toBe(spec.label);
      expect(field?.help.length).toBeLessThanOrEqual(80);
      expect(field?.labelMessage?.id).toBe(`configEditor.network.${spec.key}.label`);
      expect(field?.helpMessage?.id).toBe(`configEditor.network.${spec.key}.help`);
      expect(field?.moreMessage?.id).toBe(`configEditor.network.${spec.key}.more`);
      expect(field?.segments?.map((s) => [s.label, s.value])).toEqual([
        ['Not managed', null],
        ['Allow', true],
        ['Block', false],
      ]);
    }
  });
});

describe('USB debugging field', () => {
  const field = CONFIG_FIELDS.find((f) => f.key === 'usbDebugging');

  it('stores in configurations.policies with adb hazard, Not managed / Block / On choices, and concise help', () => {
    expect(field).toBeDefined();
    expect(field?.storage).toBe('policies');
    expect(field?.hazard).toBe('adb');
    expect(field?.group).toBe('Restrictions');
    expect(field?.type).toBe('tri');
    expect(field?.use).toBe('agent');
    expect(field?.agent).toBe('0.7.0');
    expect(field?.label).toBe('USB debugging');
    expect(field?.help.length).toBeLessThanOrEqual(80);
    expect(field?.help).toContain('On is for test devices');
    expect(field?.segments?.map((s) => [s.label, s.value])).toEqual([
      ['Not managed', null],
      ['Block', false],
      ['On', true],
    ]);
    expect(field?.labelMessage?.id).toBe('configEditor.restrictions.usbDebugging.label');
    expect(field?.helpMessage?.id).toBe('configEditor.restrictions.usbDebugging.help');
    expect(field?.moreMessage?.id).toBe('configEditor.restrictions.usbDebugging.more');
  });
});

describe('App and hardware lockdown policy fields', () => {
  const specs: Array<{ key: string; label: string; minApi?: number; hazard?: 'usb' }> = [
    { key: 'installUnknownSources', label: 'Install unknown apps' },
    { key: 'uninstallApps', label: 'App uninstalls' },
    { key: 'usbDataSignaling', label: 'USB data signaling', minApi: 31, hazard: 'usb' },
    { key: 'keyguard', label: 'Device lock screen' },
  ];

  it('stores all 4 toggles in configurations.policies with Allow/Block semantics, agent 0.7.0, and minApi/hazard where set', () => {
    for (const spec of specs) {
      const field = CONFIG_FIELDS.find((f) => f.key === spec.key);
      expect(field, spec.key).toBeDefined();
      expect(field?.storage).toBe('policies');
      expect(field?.group).toBe('Restrictions');
      expect(field?.type).toBe('tri');
      expect(field?.use).toBe('agent');
      expect(field?.agent).toBe('0.7.0');
      expect(field?.minApi).toBe(spec.minApi);
      expect(field?.hazard).toBe(spec.hazard);
      expect(field?.label).toBe(spec.label);
      expect(field?.help.length).toBeLessThanOrEqual(80);
      expect(field?.labelMessage?.id).toBe(`configEditor.restrictions.${spec.key}.label`);
      expect(field?.helpMessage?.id).toBe(`configEditor.restrictions.${spec.key}.help`);
      expect(field?.moreMessage?.id).toBe(`configEditor.restrictions.${spec.key}.more`);
      expect(field?.segments?.map((s) => [s.label, s.value])).toEqual([
        ['Not managed', null],
        ['Allow', true],
        ['Block', false],
      ]);
    }
  });
});

describe('Follow latest app versions field', () => {
  const field = CONFIG_FIELDS.find((f) => f.key === 'autoUpdate');

  it('is a meta non-kiosk switch in Apps with short help and Learn more text', () => {
    expect(field).toBeDefined();
    expect(field?.group).toBe('Apps');
    expect(field?.type).toBe('switch');
    expect(field?.use).toBe('meta');
    expect(field?.kioskOnly).toBeUndefined();
    expect(field?.label).toBe('Follow latest app versions');
    expect(field?.help.length).toBeLessThanOrEqual(80);
    expect(field?.more).toContain('Existing pinned versions also move to the latest version');
    expect(field?.labelMessage?.id).toBe('configEditor.apps.autoUpdate.label');
    expect(field?.helpMessage?.id).toBe('configEditor.apps.autoUpdate.help');
    expect(field?.moreMessage?.id).toBe('configEditor.apps.autoUpdate.more');
  });
});

describe('Content app field', () => {
  const field = CONFIG_FIELDS.find((f) => f.key === 'contentAppId');
  const mainApp = CONFIG_FIELDS.find((f) => f.key === 'mainAppId');

  // The legacy launcher's kiosk app was Content app. In MDMesh the kiosk app is Main app, so the help sends people there.
  it('names the Main app field', () => {
    expect(mainApp?.label).toBe('Main app');
    expect(field?.help).toContain(mainApp?.label);
  });
});

describe('wire keys', () => {
  const schema = JSON.parse(readFileSync(resolve(import.meta.dirname, '../../../proto/payloads/config-apply.schema.json'), 'utf8')) as {
    properties: Record<string, { properties?: Record<string, unknown> }>;
  };
  const sent = new Set([...Object.keys(schema.properties), ...Object.keys(schema.properties.policies.properties ?? {})]);

  it('include the policy keys of fields saved under their own name', () => {
    expect(sent).toContain('modifyAccounts');
    expect(sent).toContain('usbDebugging');
    for (const key of [
      'mobileNetworks',
      'dataRoaming',
      'airplaneMode',
      'tethering',
      'outgoingCalls',
      'sms',
      'networkReset',
      'bluetoothSharing',
      'installUnknownSources',
      'uninstallApps',
      'usbDataSignaling',
      'keyguard',
    ]) {
      expect(sent, key).toContain(key);
    }
  });

  it('are keys config.apply sends', () => {
    const wires = CONFIG_FIELDS.flatMap((f) => (f.wire ? [f.wire] : []));
    expect(wires.length).toBeGreaterThan(0);
    for (const w of wires) expect(sent, w).toContain(w);
  });
});

describe('readConfigField and writeConfigField', () => {
  it('reads and writes top-level columns by default without mutating the original object', () => {
    const original: Configuration = { name: 'Warehouse', camera: true };
    const field = { key: 'camera' };

    expect(readConfigField(original, field)).toBe(true);
    const updated = writeConfigField(original, field, false);
    expect(updated.camera).toBe(false);
    expect(original.camera).toBe(true);

    const cleared = writeConfigField(updated, field, null);
    expect(cleared.camera).toBeNull();
    expect(cleared.policies).toBeUndefined();
  });

  it('reads and writes storage: policies using policyKey fallback and omits null/undefined keys', () => {
    const original: Configuration = {
      name: 'Warehouse',
      policies: { debugging: false, tethering: true },
    };
    const field = { key: 'debugging', storage: 'policies' as const };
    const aliased = { key: 'usbSignaling', storage: 'policies' as const, policyKey: 'usbDataSignaling' };

    expect(readConfigField(original, field)).toBe(false);
    expect(readConfigField(original, aliased)).toBeUndefined();

    // Setting a policy clones policies and leaves original untouched.
    const withAlias = writeConfigField(original, aliased, false);
    expect(withAlias.policies).toEqual({ debugging: false, tethering: true, usbDataSignaling: false });
    expect(original.policies).toEqual({ debugging: false, tethering: true });
    expect(readConfigField(withAlias, aliased)).toBe(false);

    // Clearing with null deletes the key instead of writing a spurious null entry.
    const clearedNull = writeConfigField(withAlias, field, null);
    expect(clearedNull.policies).toEqual({ tethering: true, usbDataSignaling: false });
    expect('debugging' in (clearedNull.policies ?? {})).toBe(false);

    // Clearing with undefined also deletes the key.
    const clearedUndef = writeConfigField(clearedNull, aliased, undefined);
    expect(clearedUndef.policies).toEqual({ tethering: true });
    expect('usbDataSignaling' in (clearedUndef.policies ?? {})).toBe(false);

    // Clearing the final key yields an empty object (not undefined/null) so updates clear stored policies.
    const empty = writeConfigField(clearedUndef, { key: 'tethering', storage: 'policies' as const }, null);
    expect(empty.policies).toEqual({});
  });

  it('handles absent or null policies cleanly on read and write', () => {
    const empty: Configuration = { name: 'Blank', policies: null };
    const field = { key: 'debugging', storage: 'policies' as const };

    expect(readConfigField(empty, field)).toBeUndefined();
    const written = writeConfigField(empty, field, false);
    expect(written.policies).toEqual({ debugging: false });
  });
});

describe('deepEqual', () => {
  it('treats reordered object keys as equal so JSONB key ordering does not leave forms dirty', () => {
    expect(
      deepEqual(
        { days: [1, 2], endMinute: 1020, startMinute: 480 },
        { startMinute: 480, endMinute: 1020, days: [1, 2] },
      ),
    ).toBe(true);
    expect(
      deepEqual(
        { startMinute: 480, endMinute: 1020, days: undefined },
        { endMinute: 1020, startMinute: 480 },
      ),
    ).toBe(true);
  });

  it('preserves array order and detects value or nested differences', () => {
    expect(deepEqual({ days: [1, 2] }, { days: [2, 1] })).toBe(false);
    expect(deepEqual({ startMinute: 480, endMinute: 1020 }, { startMinute: 480, endMinute: 1080 })).toBe(false);
    expect(deepEqual({ a: { x: 1, y: 2 } }, { a: { y: 2, x: 1 } })).toBe(true);
    expect(deepEqual([1, 2], { 0: 1, 1: 2 })).toBe(false);
  });
});

describe('field-use manifest agreement and legacy hygiene', () => {
  const manifest = JSON.parse(
    readFileSync(resolve(import.meta.dirname, '../../../common/src/test/resources/config-field-use.json'), 'utf8'),
  ) as {
    fields: Record<string, { use: 'agent' | 'enroll' | 'meta' | 'legacy' | 'unread' | 'other' }>;
  };

  it('matches common/src/test/resources/config-field-use.json for every non-policies row', () => {
    for (const field of CONFIG_FIELDS) {
      if (field.storage === 'policies') {
        expect(field.use, field.key).toBe('agent');
        continue;
      }
      const entry = manifest.fields[field.key];
      expect(entry, `${field.key} must exist in config-field-use.json`).toBeDefined();
      expect(field.use, `${field.key} use`).toBe(entry.use);
    }
  });

  it('has no UI row for any unread column', () => {
    const unreadKeys = Object.entries(manifest.fields)
      .filter(([, entry]) => entry.use === 'unread')
      .map(([key]) => key);
    expect(unreadKeys.length).toBeGreaterThan(0);
    const uiKeys = new Set(CONFIG_FIELDS.map((f) => f.key));
    for (const key of unreadKeys) {
      expect(uiKeys.has(key), `unread column ${key} must not appear in CONFIG_FIELDS`).toBe(false);
    }
  });

  it('derives PRIMARY_FIELDS and LEGACY_FIELDS cleanly from use', () => {
    expect(PRIMARY_FIELDS.every((f) => f.use !== 'legacy')).toBe(true);
    expect(LEGACY_FIELDS.every((f) => f.use === 'legacy')).toBe(true);
    expect(PRIMARY_FIELDS.length + LEGACY_FIELDS.length).toBe(CONFIG_FIELDS.length);
  });

  it('keeps backgroundImageUrl in Kiosk appearance as an agent field affecting kiosk', () => {
    const field = CONFIG_FIELDS.find((f) => f.key === 'backgroundImageUrl');
    expect(field?.use).toBe('agent');
    expect(field?.group).toBe('Kiosk appearance');
    expect(field?.kioskOnly).toBe(true);
    expect(field?.label).toBe('Image address');
    expect(KIOSK_AFFECTING_KEYS.has('backgroundImageUrl')).toBe(true);
  });

  it('resolves every replacedBy target to a PRIMARY_FIELDS key, custom primary row, or non-legacy section id matching section', () => {
    const primaryByKey = new Map(PRIMARY_FIELDS.map((f) => [f.key, f]));
    const legacyKeys = new Set(LEGACY_FIELDS.map((f) => f.key));
    const nonLegacySectionIds = new Set<string>(
      Object.values(CORE_CONFIG).filter((s) => s !== CORE_CONFIG.headwind),
    );
    const groupToSection: Record<string, string> = {
      Identity: CORE_CONFIG.identity,
      Apps: CORE_CONFIG.apps,
      Kiosk: CORE_CONFIG.kiosk,
      'Kiosk appearance': CORE_CONFIG.kiosk,
      Network: CORE_CONFIG.network,
      Restrictions: CORE_CONFIG.security,
      Security: CORE_CONFIG.security,
      Enrollment: CORE_CONFIG.enrollment,
    };
    const customPrimaryRows: Record<string, string> = {
      kioskTitle: CORE_CONFIG.kiosk,
    };
    const editorSrc = readFileSync(resolve(import.meta.dirname, '../pages/ConfigEditorPage.tsx'), 'utf8');
    const withReplacement = CONFIG_FIELDS.filter((f) => f.replacedBy != null);
    expect(withReplacement.length).toBeGreaterThan(0);
    for (const field of withReplacement) {
      const { target, section } = field.replacedBy!;
      expect(legacyKeys.has(target), `${field.key}.replacedBy.target (${target}) must not target a legacy field`).toBe(false);
      expect(
        nonLegacySectionIds.has(section),
        `${field.key}.replacedBy.section (${section}) must be a non-legacy core section id`,
      ).toBe(true);
      const primaryField = primaryByKey.get(target);
      if (primaryField) {
        expect(
          groupToSection[primaryField.group],
          `${field.key}.replacedBy.target (${target}) must belong to section ${section}`,
        ).toBe(section);
      } else if (target in customPrimaryRows) {
        expect(customPrimaryRows[target], `${field.key}.replacedBy.target (${target}) section`).toBe(section);
        expect(editorSrc, `ConfigEditorPage.tsx must render row id for ${target}`).toContain(
          `id={\`\${ids}-${target}\`}`,
        );
      } else {
        expect(
          nonLegacySectionIds.has(target),
          `${field.key}.replacedBy.target (${target}) must resolve to a primary field or non-legacy section id`,
        ).toBe(true);
        expect(target, `${field.key}.replacedBy section target must match section`).toBe(section);
      }
    }
  });

  it('documents every agent Configuration column row in docs/agent-architecture.md', () => {
    const archDoc = readFileSync(resolve(import.meta.dirname, '../../../docs/agent-architecture.md'), 'utf8');
    const agentColumns = CONFIG_FIELDS.filter((f) => f.use === 'agent' && f.storage !== 'policies');
    expect(agentColumns.length).toBeGreaterThan(0);
    for (const field of agentColumns) {
      expect(archDoc, `docs/agent-architecture.md must mention agent column ${field.key}`).toContain(field.key);
    }
  });
});
