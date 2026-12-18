import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { describe, expect, it } from 'vitest';
import { CONFIG_FIELDS } from './configFields';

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

describe('Keyguard field', () => {
  const field = CONFIG_FIELDS.find((f) => f.key === 'keyguard');

  // Saved as is, and sent as policies.keyguard (true = lock screen allowed): Block must save false, Not managed null.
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

describe('wire keys', () => {
  const schema = JSON.parse(readFileSync(resolve(import.meta.dirname, '../../../proto/payloads/config-apply.schema.json'), 'utf8')) as {
    properties: Record<string, { properties?: Record<string, unknown> }>;
  };
  const sent = new Set([...Object.keys(schema.properties), ...Object.keys(schema.properties.policies.properties ?? {})]);

  it('include the policy keys of fields saved under their own name', () => {
    expect(sent).toContain('modifyAccounts');
    expect(sent).toContain('keyguard');
  });

  it('are keys config.apply sends', () => {
    const wires = CONFIG_FIELDS.flatMap((f) => (f.wire ? [f.wire] : []));
    expect(wires.length).toBeGreaterThan(0);
    for (const w of wires) expect(sent, w).toContain(w);
  });
});
