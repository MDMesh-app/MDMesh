import { describe, expect, it } from 'vitest';
import { AGENT_VERSION_NONE } from '../api/devices';
import {
  buildFilterSuggestions,
  EMPTY_DEVICE_FILTERS,
  extractFilterTokens,
  hasActiveServerFilters,
  readFiltersFromParams,
  stripFilterTokensFor,
  tokenizeQuery,
  toServerFilters,
  writeFiltersToParams,
  type FilterLookups,
} from './deviceFilters';

const LOOKUPS: FilterLookups = {
  configs: [
    { id: '3', name: 'Field Ops' },
    { id: '4', name: 'Warehouse' },
  ],
  groups: [
    { id: '10', name: 'North Dock' },
    { id: '11', name: 'Retail' },
  ],
  androidVersions: ['14', '13', '12'],
  agentVersions: ['0.7.0', '0.6.5'],
  types: ['kiosk', 'phone', 'tablet', 'scanner'],
  hasUnassignedConfig: true,
  hasDuplicates: true,
};

describe('deviceFilters AST, tokenized search, and URL sync', () => {
  it('tokenizes free text and double-quoted token values without splitting quoted spaces', () => {
    expect(tokenizeQuery('WH-1 config:"Field Ops" status:offline group:"North Dock"')).toEqual([
      'WH-1',
      'config:"Field Ops"',
      'status:offline',
      'group:"North Dock"',
    ]);
  });

  it('extracts structured filter tokens and preserves unknown tokens like MAC addresses', () => {
    const parsed = extractFilterTokens(
      'aa:bb:cc:dd status:offline config:"Field Ops" group:"North Dock" android:14 agent:0.7.0 type:kiosk dup:yes battery:<25 WH-9',
      LOOKUPS,
    );
    expect(parsed.matchedCount).toBe(8);
    expect(parsed.remainingText).toBe('aa:bb:cc:dd WH-9');
    expect(parsed.patch).toEqual({
      status: 'offline',
      config: '3',
      group: '10',
      android: '14',
      agent: '0.7.0',
      type: 'kiosk',
      dup: true,
      batteryMax: 25,
    });
  });

  it('parses unassigned config and unreported agent tokens', () => {
    const parsed = extractFilterTokens('config:none agent:none battery:low', LOOKUPS);
    expect(parsed.matchedCount).toBe(3);
    expect(parsed.remainingText).toBe('');
    expect(parsed.patch).toEqual({
      config: 'none',
      agent: AGENT_VERSION_NONE,
      batteryMax: 25,
    });
  });

  it('round-trips filters through URLSearchParams while preserving unrelated params like view=cards', () => {
    const state = {
      ...EMPTY_DEVICE_FILTERS,
      text: 'dock',
      status: 'offline' as const,
      config: '3',
      group: '10',
      android: '14',
      agent: '0.7.0',
      type: 'kiosk' as const,
      dup: true,
      batteryMax: 25,
    };
    const base = new URLSearchParams('view=cards&sort=name');
    const written = writeFiltersToParams(base, state);
    expect(written.get('view')).toBe('cards');
    expect(written.get('sort')).toBe('name');
    expect(readFiltersFromParams(written)).toEqual(state);

    // Clearing filters removes filter params but keeps view=cards.
    const cleared = writeFiltersToParams(written, EMPTY_DEVICE_FILTERS);
    expect(cleared.toString()).toBe('view=cards&sort=name');
  });

  it('maps server-supported facets into DeviceServerFilters while leaving type:kiosk and dup client-side', () => {
    const server = toServerFilters({
      ...EMPTY_DEVICE_FILTERS,
      config: '3',
      group: '10',
      android: '14',
      agent: '0.7.0',
      type: 'kiosk',
      dup: false,
      batteryMax: 25,
    });
    expect(server).toEqual({
      configurationId: 3,
      groupId: 10,
      androidVersion: '14',
      agentVersion: '0.7.0',
    });
    expect(hasActiveServerFilters(server)).toBe(true);

    // type:kiosk stays client-side so name-derived kiosks match deriveDeviceKind() and Views → Kiosks.
    expect(toServerFilters({ ...EMPTY_DEVICE_FILTERS, type: 'kiosk' })).toEqual({});

    // When duplicates filter is active, omit narrowing server facets so cross-config duplicate pairs aren't split.
    expect(
      toServerFilters({
        ...EMPTY_DEVICE_FILTERS,
        config: '3',
        group: '10',
        android: '14',
        dup: true,
      }),
    ).toEqual({});

    const unassigned = toServerFilters({ ...EMPTY_DEVICE_FILTERS, config: 'none', type: 'phone' });
    expect(unassigned).toEqual({});
    expect(hasActiveServerFilters(unassigned)).toBe(false);
  });

  it('strips only targeted live filter tokens while preserving unrelated tokens and free text', () => {
    const raw = 'WH-1 status:offline config:"Field Ops" group:"North Dock"';
    expect(stripFilterTokensFor(raw, ['status'], LOOKUPS)).toBe('WH-1 config:"Field Ops" group:"North Dock"');
    expect(stripFilterTokensFor(raw, ['status', 'group'], LOOKUPS)).toBe('WH-1 config:"Field Ops"');
    expect(stripFilterTokensFor('status:offline', ['status'], LOOKUPS)).toBe('');
    expect(stripFilterTokensFor('aa:bb:cc:dd status:offline', ['status'], LOOKUPS)).toBe('aa:bb:cc:dd');
  });

  it('preserves literal search text "all" in URLSearchParams', () => {
    const written = writeFiltersToParams(new URLSearchParams(), { ...EMPTY_DEVICE_FILTERS, text: 'all' });
    expect(written.get('q')).toBe('all');
    expect(readFiltersFromParams(written).text).toBe('all');
  });

  it('does not silently coerce battery:<=25 into exclusive < 25', () => {
    const inclusive = extractFilterTokens('battery:<=25', LOOKUPS);
    expect(inclusive.matchedCount).toBe(0);
    expect(inclusive.patch.batteryMax).toBeUndefined();
    expect(inclusive.remainingText).toBe('battery:<=25');

    const exclusive = extractFilterTokens('battery:<25', LOOKUPS);
    expect(exclusive.matchedCount).toBe(1);
    expect(exclusive.patch.batteryMax).toBe(25);
  });

  it('suggests matching field starters and facet values for inline autocomplete', () => {
    const fieldSugs = buildFilterSuggestions('st', LOOKUPS);
    expect(fieldSugs.map((s) => s.token)).toEqual(['status:']);

    const configSugs = buildFilterSuggestions('config:fie', LOOKUPS);
    expect(configSugs.map((s) => s.token)).toEqual(['config:"Field Ops"']);
    expect(configSugs[0].patch).toEqual({ config: '3' });

    const batSugs = buildFilterSuggestions('battery:<2', LOOKUPS);
    expect(batSugs.map((s) => s.token)).toEqual(['battery:<25']);
    expect(batSugs[0].patch).toEqual({ batteryMax: 25 });
  });
});
