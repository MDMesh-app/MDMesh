import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { describe, expect, it } from 'vitest';
import { configSectionMessages } from './DeviceDetailControl';

const LEDGER = JSON.parse(
  readFileSync(resolve(import.meta.dirname, '../../../proto/config-sections.json'), 'utf8'),
) as { sections: Array<{ name: string; label: string }> };

describe('configSectionMessages vs proto/config-sections.json', () => {
  it('maps every section in proto/config-sections.json to its exact label message id', () => {
    const expected = Object.fromEntries(LEDGER.sections.map((s) => [s.name, s.label]));
    const actual = Object.fromEntries(
      Object.entries(configSectionMessages).map(([name, msg]) => [name, msg.id]),
    );
    expect(actual).toEqual(expected);
  });
});
