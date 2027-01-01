import { AGENT_VERSION_NONE } from '../api/devices';
import type { Presence } from './fleetHealth';
import { LOW_BATTERY_THRESHOLD } from './useFleetViews';
import type { DeviceKind } from '../ui';
import type { DeviceServerFilters } from './useDevices';

export type DeviceStatusFilter = 'all' | Presence;
export type FilterFieldKey = 'status' | 'config' | 'group' | 'android' | 'agent' | 'type' | 'battery' | 'dup';

export interface DeviceFilterState {
  text: string;
  status: DeviceStatusFilter;
  /** 'all' | 'none' | '<configurationId>' */
  config: string;
  /** 'all' | '<groupId>' */
  group: string;
  /** 'all' | '<androidVersion>' */
  android: string;
  /** 'all' | AGENT_VERSION_NONE | '<agentVersion>' */
  agent: string;
  type: 'all' | DeviceKind;
  dup: boolean;
  /** Maximum battery percentage (exclusive, e.g. 25 for battery:<25), or null when inactive. */
  batteryMax: number | null;
}

export const EMPTY_DEVICE_FILTERS: DeviceFilterState = {
  text: '',
  status: 'all',
  config: 'all',
  group: 'all',
  android: 'all',
  agent: 'all',
  type: 'all',
  dup: false,
  batteryMax: null,
};

export interface FilterOptionItem {
  id: string;
  name: string;
}

export interface FilterLookups {
  configs: readonly FilterOptionItem[];
  groups: readonly FilterOptionItem[];
  androidVersions: readonly string[];
  agentVersions: readonly string[];
  types: readonly DeviceKind[];
  hasUnassignedConfig?: boolean;
  hasDuplicates?: boolean;
}

const VALID_STATUSES = new Set<DeviceStatusFilter>(['all', 'online', 'attention', 'outsideSchedule', 'offline', 'wiped']);
const VALID_TYPES = new Set<DeviceKind>(['kiosk', 'signage', 'tablet', 'phone', 'scanner']);

/** Reads the canonical filter AST from URL search params. */
export function readFiltersFromParams(params: URLSearchParams): DeviceFilterState {
  const rawStatus = params.get('status');
  const status: DeviceStatusFilter =
    rawStatus && VALID_STATUSES.has(rawStatus as DeviceStatusFilter) ? (rawStatus as DeviceStatusFilter) : 'all';
  const rawType = params.get('type');
  const type: 'all' | DeviceKind = rawType && VALID_TYPES.has(rawType as DeviceKind) ? (rawType as DeviceKind) : 'all';
  const rawBattery = params.get('battery');
  const parsedBat = rawBattery ? Number(rawBattery) : NaN;
  const batteryMax = Number.isInteger(parsedBat) && parsedBat >= 1 && parsedBat <= 100 ? parsedBat : null;
  const dup = params.get('dup') === '1' || params.get('dup') === 'true';

  return {
    text: params.get('q') ?? '',
    status,
    config: params.get('config') || 'all',
    group: params.get('group') || 'all',
    android: params.get('android') || 'all',
    agent: params.get('agent') || 'all',
    type,
    dup,
    batteryMax,
  };
}

/** Writes the canonical filter AST into URL search params, preserving unrelated params (e.g. view=cards). */
export function writeFiltersToParams(prev: URLSearchParams, next: DeviceFilterState): URLSearchParams {
  const out = new URLSearchParams(prev);
  const setOrDel = (key: string, value: string | null) => {
    if (value) out.set(key, value);
    else out.delete(key);
  };
  setOrDel('q', next.text.trim() ? next.text.trim() : null);
  setOrDel('status', next.status === 'all' ? null : next.status);
  setOrDel('config', next.config === 'all' ? null : next.config);
  setOrDel('group', next.group === 'all' ? null : next.group);
  setOrDel('android', next.android === 'all' ? null : next.android);
  setOrDel('agent', next.agent === 'all' ? null : next.agent);
  setOrDel('type', next.type === 'all' ? null : next.type);
  setOrDel('dup', next.dup ? '1' : null);
  setOrDel('battery', next.batteryMax != null ? String(next.batteryMax) : null);
  return out;
}

/** Maps the canonical filter AST into the server-side facets supported by POST /private/devices/search. */
export function toServerFilters(state: DeviceFilterState): DeviceServerFilters {
  // When filtering by duplicates, fetch the full fleet so cross-facet duplicate pairs
  // (e.g. same hardwareId enrolled under two configs) aren't split before duplicate detection.
  if (state.dup) return {};
  const out: DeviceServerFilters = {};
  if (state.agent !== 'all') out.agentVersion = state.agent;
  if (state.config !== 'all' && state.config !== 'none') {
    const id = Number(state.config);
    if (Number.isInteger(id) && id > 0) out.configurationId = id;
  }
  if (state.group !== 'all') {
    const id = Number(state.group);
    if (Number.isInteger(id) && id > 0) out.groupId = id;
  }
  if (state.android !== 'all') out.androidVersion = state.android;
  // `type` stays consistently derived client-side via `deriveDeviceKind()` so `type:kiosk` matches
  // name-derived kiosks and `Views → Kiosks` counts rather than narrowing to SQL `kioskMode = true`.
  return out;
}

export function hasActiveServerFilters(filters: DeviceServerFilters): boolean {
  return Boolean(
    filters.agentVersion ||
      filters.configurationId != null ||
      filters.groupId != null ||
      filters.androidVersion ||
      typeof filters.kioskMode === 'boolean',
  );
}

/** Splits raw query text into tokens, keeping double-quoted values (e.g. config:"Field Ops") intact. */
export function tokenizeQuery(raw: string): string[] {
  const tokens: string[] = [];
  let i = 0;
  const len = raw.length;
  while (i < len) {
    while (i < len && /\s/.test(raw[i])) i += 1;
    if (i >= len) break;
    let tok = '';
    let inQuotes = false;
    while (i < len) {
      const ch = raw[i];
      if (ch === '"') {
        inQuotes = !inQuotes;
        tok += ch;
        i += 1;
      } else if (!inQuotes && /\s/.test(ch)) {
        break;
      } else {
        tok += ch;
        i += 1;
      }
    }
    if (tok) tokens.push(tok);
  }
  return tokens;
}

function unquote(v: string): string {
  const trimmed = v.trim();
  if (trimmed.length >= 2 && trimmed.startsWith('"') && trimmed.endsWith('"')) {
    return trimmed.slice(1, -1);
  }
  return trimmed;
}

export function quoteTokenValue(v: string): string {
  return /\s/.test(v) ? `"${v.replace(/"/g, '')}"` : v;
}

function resolveOptionId(value: string, options: readonly FilterOptionItem[]): string | null {
  const lower = value.toLowerCase();
  const byId = options.find((o) => o.id === value);
  if (byId) return byId.id;
  const byName = options.find((o) => o.name.toLowerCase() === lower);
  if (byName) return byName.id;
  if (/^\d+$/.test(value)) return value;
  return null;
}

export interface ParsedTokensResult {
  patch: Partial<DeviceFilterState>;
  remainingText: string;
  matchedCount: number;
}

interface MatchedFilterToken {
  field: FilterFieldKey;
  patch: Partial<DeviceFilterState>;
}

function matchFilterToken(token: string, lookups: FilterLookups): MatchedFilterToken | null {
  const colon = token.indexOf(':');
  if (colon <= 0) return null;
  const key = token.slice(0, colon).toLowerCase();
  const rawVal = token.slice(colon + 1);
  const val = unquote(rawVal);
  if (!val) return null;

  switch (key) {
    case 'status': {
      const lower = val.toLowerCase();
      if (lower === 'online' || lower === 'offline' || lower === 'attention' || lower === 'wiped') {
        return { field: 'status', patch: { status: lower } };
      }
      if (lower === 'outsideschedule' || lower === 'outside-schedule' || lower === 'outside_schedule' || lower === 'quiet' || lower === 'scheduled') {
        return { field: 'status', patch: { status: 'outsideSchedule' } };
      }
      return null;
    }
    case 'config':
    case 'configuration': {
      const lower = val.toLowerCase();
      if (lower === 'none' || lower === 'unassigned') {
        return { field: 'config', patch: { config: 'none' } };
      }
      const resolved = resolveOptionId(val, lookups.configs);
      return resolved ? { field: 'config', patch: { config: resolved } } : null;
    }
    case 'group': {
      const resolved = resolveOptionId(val, lookups.groups);
      return resolved ? { field: 'group', patch: { group: resolved } } : null;
    }
    case 'android':
      return { field: 'android', patch: { android: val } };
    case 'agent': {
      const lower = val.toLowerCase();
      if (lower === 'none' || lower === 'unreported' || lower === AGENT_VERSION_NONE) {
        return { field: 'agent', patch: { agent: AGENT_VERSION_NONE } };
      }
      return { field: 'agent', patch: { agent: val } };
    }
    case 'type': {
      const lower = val.toLowerCase() as DeviceKind;
      return VALID_TYPES.has(lower) ? { field: 'type', patch: { type: lower } } : null;
    }
    case 'dup':
    case 'duplicates': {
      const lower = val.toLowerCase();
      if (lower === 'yes' || lower === 'true' || lower === '1' || lower === 'on') {
        return { field: 'dup', patch: { dup: true } };
      }
      if (lower === 'no' || lower === 'false' || lower === '0') {
        return { field: 'dup', patch: { dup: false } };
      }
      return null;
    }
    case 'battery': {
      const lower = val.toLowerCase();
      if (lower === 'low') {
        return { field: 'battery', patch: { batteryMax: LOW_BATTERY_THRESHOLD } };
      }
      const m = /^<?(\d{1,3})%?$/.exec(lower);
      if (m) {
        const n = Number(m[1]);
        if (n >= 1 && n <= 100) {
          return { field: 'battery', patch: { batteryMax: n } };
        }
      }
      return null;
    }
    default:
      return null;
  }
}

/**
 * Extracts structured `key:value` filter tokens from a search string (`status:offline`, `config:"Field Ops"`,
 * `group:Warehouse`, `android:14`, `agent:0.7.0`, `type:kiosk`, `dup:yes`, `battery:<25`).
 * Unknown tokens (such as MAC addresses or serials) stay untouched in `remainingText`.
 */
export function extractFilterTokens(raw: string, lookups: FilterLookups): ParsedTokensResult {
  const tokens = tokenizeQuery(raw);
  const patch: Partial<DeviceFilterState> = {};
  const rest: string[] = [];
  let matchedCount = 0;

  for (const token of tokens) {
    const matched = matchFilterToken(token, lookups);
    if (matched) {
      Object.assign(patch, matched.patch);
      matchedCount += 1;
    } else {
      rest.push(token);
    }
  }

  return { patch, remainingText: rest.join(' '), matchedCount };
}

/** Maps a filter-state patch to the structured `FilterFieldKey`s it touches. */
export function filterKeysFromPatch(patch: Partial<DeviceFilterState>): FilterFieldKey[] {
  const keys: FilterFieldKey[] = [];
  if (patch.status !== undefined) keys.push('status');
  if (patch.config !== undefined) keys.push('config');
  if (patch.group !== undefined) keys.push('group');
  if (patch.android !== undefined) keys.push('android');
  if (patch.agent !== undefined) keys.push('agent');
  if (patch.type !== undefined) keys.push('type');
  if (patch.dup !== undefined) keys.push('dup');
  if (patch.batteryMax !== undefined) keys.push('battery');
  return keys;
}

/**
 * Removes live-parsed structured filter tokens matching any field in `keys` from a raw search string while
 * preserving unrelated tokens and free-text terms cleanly.
 */
export function stripFilterTokensFor(
  raw: string,
  keys: ReadonlySet<FilterFieldKey> | readonly FilterFieldKey[],
  lookups: FilterLookups,
): string {
  const keySet = keys instanceof Set ? keys : new Set(keys);
  if (keySet.size === 0 || !raw.trim()) return raw;
  const tokens = tokenizeQuery(raw);
  const kept: string[] = [];
  let removed = false;
  for (const token of tokens) {
    const matched = matchFilterToken(token, lookups);
    if (matched && keySet.has(matched.field)) {
      removed = true;
    } else {
      kept.push(token);
    }
  }
  return removed ? kept.join(' ') : raw;
}

export type FilterSuggestionHint =
  | { kind: 'field'; field: FilterFieldKey }
  | { kind: 'status'; status: Presence }
  | { kind: 'type'; deviceType: DeviceKind }
  | { kind: 'unassigned' }
  | { kind: 'notReported' }
  | { kind: 'batteryUnder'; max: number }
  | { kind: 'dupOnly' };

export interface FilterSuggestion {
  id: string;
  kind: 'field' | 'value';
  field: FilterFieldKey;
  token: string;
  hint?: FilterSuggestionHint;
  /** When `kind === 'field'`, replaces the trailing fragment with this prefix (e.g. `config:`). */
  insertPrefix?: string;
  /** When `kind === 'value'`, applies this filter patch and removes the trailing fragment. */
  patch?: Partial<DeviceFilterState>;
}

const FIELD_STARTERS: ReadonlyArray<{ field: FilterFieldKey; token: string }> = [
  { field: 'status', token: 'status:' },
  { field: 'config', token: 'config:' },
  { field: 'group', token: 'group:' },
  { field: 'agent', token: 'agent:' },
  { field: 'android', token: 'android:' },
  { field: 'type', token: 'type:' },
  { field: 'battery', token: 'battery:' },
  { field: 'dup', token: 'dup:' },
];

/** Extracts the active trailing fragment (preserving an open quote) and the prefix before it. */
export function splitTrailingFragment(raw: string): { before: string; fragment: string } {
  if (!raw || /\s$/.test(raw)) return { before: raw, fragment: '' };
  // Walk backwards to the start of the active token, respecting an unclosed quote.
  let inQuote = false;
  let start = 0;
  for (let i = 0; i < raw.length; i += 1) {
    if (raw[i] === '"') inQuote = !inQuote;
    else if (!inQuote && /\s/.test(raw[i])) start = i + 1;
  }
  return { before: raw.slice(0, start), fragment: raw.slice(start) };
}

/**
 * Builds lightweight inline autocomplete suggestions for the tokenized search box.
 * Returns field starters when typing a field prefix, or matching values once `field:` is typed.
 */
export function buildFilterSuggestions(
  raw: string,
  lookups: FilterLookups,
  labels?: {
    statusLabels?: Record<Presence, string>;
    typeLabels?: Record<DeviceKind, string>;
    unassigned?: string;
    notReported?: string;
  },
): FilterSuggestion[] {
  const { fragment } = splitTrailingFragment(raw);
  if (!fragment) return [];

  const colon = fragment.indexOf(':');
  if (colon === -1) {
    const q = fragment.toLowerCase();
    // Only suggest fields once the user starts typing a matching prefix (at least 1 char).
    return FIELD_STARTERS.filter((f) => {
      if (f.field === 'group' && lookups.groups.length === 0) return false;
      if (f.field === 'dup' && !lookups.hasDuplicates) return false;
      return f.token.startsWith(q);
    }).map((f) => ({
      id: `field:${f.field}`,
      kind: 'field',
      field: f.field,
      token: f.token,
      hint: { kind: 'field', field: f.field },
      insertPrefix: f.token,
    }));
  }

  const key = fragment.slice(0, colon).toLowerCase();
  const valPrefix = fragment.slice(colon + 1).replace(/^"/, '').toLowerCase();

  if (key === 'status') {
    const statuses: Presence[] = ['online', 'attention', 'outsideSchedule', 'offline', 'wiped'];
    return statuses
      .filter((s) => s.toLowerCase().startsWith(valPrefix) || (labels?.statusLabels?.[s]?.toLowerCase().includes(valPrefix) ?? false))
      .map((s) => ({
        id: `status:${s}`,
        kind: 'value',
        field: 'status',
        token: `status:${s}`,
        hint: { kind: 'status', status: s },
        patch: { status: s },
      }));
  }

  if (key === 'config' || key === 'configuration') {
    const items: FilterSuggestion[] = lookups.configs
      .filter((c) => c.name.toLowerCase().includes(valPrefix) || c.id.startsWith(valPrefix))
      .slice(0, 8)
      .map((c) => ({
        id: `config:${c.id}`,
        kind: 'value',
        field: 'config',
        token: `config:${quoteTokenValue(c.name)}`,
        patch: { config: c.id },
      }));
    if (
      lookups.hasUnassignedConfig &&
      ('none'.startsWith(valPrefix) || (labels?.unassigned ?? '').toLowerCase().includes(valPrefix))
    ) {
      items.push({
        id: 'config:none',
        kind: 'value',
        field: 'config',
        token: 'config:none',
        hint: { kind: 'unassigned' },
        patch: { config: 'none' },
      });
    }
    return items;
  }

  if (key === 'group') {
    return lookups.groups
      .filter((g) => g.name.toLowerCase().includes(valPrefix) || g.id.startsWith(valPrefix))
      .slice(0, 8)
      .map((g) => ({
        id: `group:${g.id}`,
        kind: 'value',
        field: 'group',
        token: `group:${quoteTokenValue(g.name)}`,
        patch: { group: g.id },
      }));
  }

  if (key === 'android') {
    return lookups.androidVersions
      .filter((v) => v.toLowerCase().includes(valPrefix))
      .slice(0, 8)
      .map((v) => ({
        id: `android:${v}`,
        kind: 'value',
        field: 'android',
        token: `android:${v}`,
        patch: { android: v },
      }));
  }

  if (key === 'agent') {
    const items: FilterSuggestion[] = lookups.agentVersions
      .filter((v) => v.toLowerCase().includes(valPrefix))
      .slice(0, 8)
      .map((v) => ({
        id: `agent:${v}`,
        kind: 'value',
        field: 'agent',
        token: `agent:${v}`,
        patch: { agent: v },
      }));
    if ('none'.startsWith(valPrefix) || (labels?.notReported ?? '').toLowerCase().includes(valPrefix)) {
      items.push({
        id: `agent:${AGENT_VERSION_NONE}`,
        kind: 'value',
        field: 'agent',
        token: 'agent:none',
        hint: { kind: 'notReported' },
        patch: { agent: AGENT_VERSION_NONE },
      });
    }
    return items;
  }

  if (key === 'type') {
    return lookups.types
      .filter((t) => t.startsWith(valPrefix) || (labels?.typeLabels?.[t]?.toLowerCase().includes(valPrefix) ?? false))
      .map((t) => ({
        id: `type:${t}`,
        kind: 'value',
        field: 'type',
        token: `type:${t}`,
        hint: { kind: 'type', deviceType: t },
        patch: { type: t },
      }));
  }

  if (key === 'battery') {
    const presets = [15, 25, 50];
    return presets
      .filter((n) => `<${n}`.includes(valPrefix) || String(n).startsWith(valPrefix.replace(/^<=?/, '')))
      .map((n) => ({
        id: `battery:${n}`,
        kind: 'value',
        field: 'battery',
        token: `battery:<${n}`,
        hint: { kind: 'batteryUnder', max: n },
        patch: { batteryMax: n },
      }));
  }

  if (key === 'dup' || key === 'duplicates') {
    if ('yes'.startsWith(valPrefix)) {
      return [
        {
          id: 'dup:yes',
          kind: 'value',
          field: 'dup',
          token: 'dup:yes',
          hint: { kind: 'dupOnly' },
          patch: { dup: true },
        },
      ];
    }
  }

  return [];
}
