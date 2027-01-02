import { describe, expect, it } from 'vitest';
import {
  DEVICE_RESET_LABEL,
  DEVICE_RESET_REVISION,
  SOME_DEFERRED_LABEL,
  STALE_CAUSE_WINDOW_MS,
  effectiveState,
  isApplying,
  staleCause,
  summarizeStatus,
  type ConfigStatus,
} from './configSync';

// The agent reports 64 zeros when its configuration is out of date on the device: the Wi-Fi radio self-heal, storage
// recovery, a wipe that lifted Factory reset: Block, an unsaved newer configuration, a failed re-apply (#222, #220).
describe('a configuration out of date on the device', () => {
  const status = {
    configurationId: 3,
    currentRevision: 'b'.repeat(64),
    appliedRevision: DEVICE_RESET_REVISION,
    inSync: false,
    supported: true,
  } as ConfigStatus;

  it('gets a neutral label, not the Wi-Fi self-heal', () => {
    expect(DEVICE_RESET_LABEL).toBe('Out of date on the device');
    expect(summarizeStatus(status)).toEqual({ tone: 'warn', label: 'Out of date on the device' });
  });

  // When the device first reported the configuration out of date (server time).
  const appliedAt = 10_000_000;

  it('names the cause from the latest event that marks it, ignoring other events', () => {
    expect(
      staleCause(
        [
          { id: 1, type: 'storageRecovered', ts: appliedAt - 3000 },
          { id: 2, type: 'wipeNotStarted', ts: appliedAt - 1000 },
          { id: 3, type: 'boot', ts: appliedAt },
          { id: 4, type: 'configReapplyFailed', ts: appliedAt - 2000 },
        ],
        { appliedAt },
      ),
    ).toBe('A factory reset didn’t start, so the device went back to its settings.');
    expect(staleCause([{ id: 1, type: 'storageRecovered', ts: appliedAt }], { appliedAt })).toBe(
      'The device restored settings its storage had damaged.',
    );
    expect(staleCause([{ id: 1, type: 'configReapplyFailed', ts: appliedAt + 5000 }], { appliedAt })).toBe(
      'The device couldn’t fully apply its configuration again after a restart.',
    );
    expect(staleCause([{ id: 1, type: 'privateDnsFallback', ts: appliedAt }], { appliedAt })).toMatchObject({
      defaultMessage: 'The device set Private DNS to automatic after losing contact with the server.',
    });
  });

  it('names a cause recorded shortly before the report (device clock skew, the check-in after it)', () => {
    const fresh = { id: 1, type: 'storageRecovered', ts: appliedAt - STALE_CAUSE_WINDOW_MS };
    expect(staleCause([fresh], { appliedAt })).toBe('The device restored settings its storage had damaged.');
  });

  it('names no cause from an event older than the report: it would mislabel today’s state', () => {
    const old = { id: 1, type: 'storageRecovered', ts: appliedAt - STALE_CAUSE_WINDOW_MS - 1 };
    expect(staleCause([old], { appliedAt })).toBeNull();
    expect(staleCause([{ id: 1, type: 'storageRecovered', ts: appliedAt }], { appliedAt: null })).toBeNull();
  });

  // PR #227 review: a config.apply that completed after the event re-applied everything, so the event is resolved; the
  // configuration is out of date again for another reason (the Wi-Fi self-heal records no event).
  it('names no cause from an event a later successful apply resolved', () => {
    const wipe = { id: 1, type: 'wipeNotStarted', ts: appliedAt - 5 * 60_000 };
    const reapplied = { id: 7, status: 'done', completedAt: appliedAt - 2 * 60_000 };
    expect(staleCause([wipe], { appliedAt, lastCommand: reapplied })).toBeNull();
    expect(staleCause([wipe], { appliedAt, lastCommand: { ...reapplied, completedAt: wipe.ts } })).toBeNull();
  });

  it('names an event recorded after the last successful apply', () => {
    const wipe = { id: 1, type: 'wipeNotStarted', ts: appliedAt - 60_000 };
    const reapplied = { id: 7, status: 'done', completedAt: appliedAt - 2 * 60_000 };
    expect(staleCause([wipe], { appliedAt, lastCommand: reapplied })).toBe(
      'A factory reset didn’t start, so the device went back to its settings.',
    );
    // Only a completed apply resolves it: one that expired or never finished didn't run.
    const expired = { ...reapplied, status: 'expired', completedAt: appliedAt };
    expect(staleCause([wipe], { appliedAt, lastCommand: expired })).toBe(
      'A factory reset didn’t start, so the device went back to its settings.',
    );
  });

  it('names no cause when no such event is known', () => {
    expect(staleCause([], { appliedAt })).toBeNull();
    expect(staleCause([{ id: 1, type: 'boot', ts: appliedAt }], { appliedAt })).toBeNull();
    expect(staleCause([{ id: 1, type: 'toString', ts: appliedAt }], { appliedAt })).toBeNull();
    expect(staleCause([{ id: 1, type: 'constructor', ts: appliedAt }], { appliedAt })).toBeNull();
    expect(staleCause(undefined, { appliedAt })).toBeNull();
  });
});

describe('canonical config sync state classification', () => {
  const base: ConfigStatus = {
    configurationId: 3,
    currentRevision: 'a'.repeat(64),
    appliedRevision: null,
    inSync: false,
    supported: true,
  };

  it('uses server-classified state directly when provided', () => {
    expect(summarizeStatus({ ...base, state: 'apply_failed' })).toEqual({
      tone: 'alert',
      label: 'Apply failed',
      state: 'apply_failed',
    });
    expect(summarizeStatus({ ...base, inSync: true, state: 'in_sync_deferred' })).toEqual({
      tone: 'warn',
      label: SOME_DEFERRED_LABEL,
      state: 'in_sync_deferred',
    });
    expect(summarizeStatus({ ...base, state: 'applying' })).toEqual({
      tone: 'warn',
      label: 'Applying',
      state: 'applying',
    });
    expect(isApplying({ ...base, state: 'applying' })).toBe(true);
    expect(summarizeStatus({ ...base, state: 'app_permissions_unsupported' })).toEqual({
      tone: 'warn',
      label: 'Out of sync',
      state: 'app_permissions_unsupported',
    });
    expect(summarizeStatus({ ...base, state: 'sections_unsupported', unsupportedSections: ['wifi'] })).toEqual({
      tone: 'warn',
      label: 'Out of sync',
      state: 'sections_unsupported',
    });
    expect(summarizeStatus({ ...base, state: 'never_seen' })).toEqual({
      tone: 'idle',
      label: 'Not reported yet',
      state: 'never_seen',
    });
  });

  it('classifies legacy server payloads without state consistently with ConfigSyncState', () => {
    // M2: first apply failed/unsupported with no appliedRevision -> apply_failed (not never_seen).
    expect(effectiveState({ ...base, lastCommand: { id: 1, status: 'failed', detail: 'bad pin' } })).toBe('apply_failed');
    expect(effectiveState({ ...base, lastCommand: { id: 1, status: 'unsupported' } })).toBe('apply_failed');
    // Expired command with no appliedRevision -> out_of_sync (not never_seen).
    expect(effectiveState({ ...base, lastCommand: { id: 1, status: 'expired' } })).toBe('out_of_sync');
    // Active pending/delivered retry -> applying.
    expect(effectiveState({ ...base, lastCommand: { id: 2, status: 'pending' } })).toBe('applying');
    expect(isApplying({ ...base, lastCommand: { id: 2, status: 'delivered' } })).toBe(true);
    // Partial failure when inSync -> apply_failed.
    expect(
      effectiveState({
        ...base,
        inSync: true,
        appliedRevision: base.currentRevision,
        lastCommand: { id: 3, status: 'done', detail: JSON.stringify({ outcomes: { 'policies.usb': 'failed: denied' } }) },
      }),
    ).toBe('apply_failed');
    // No command and no appliedRevision -> never_seen.
    expect(effectiveState(base)).toBe('never_seen');
    // unsupportedSections fallback when state is absent.
    expect(effectiveState({ ...base, unsupportedSections: ['appPermissions'] })).toBe('app_permissions_unsupported');
    expect(effectiveState({ ...base, unsupportedSections: ['wifi'] })).toBe('sections_unsupported');
    expect(effectiveState({ ...base, unsupportedSections: ['appPermissions', 'wifi'] })).toBe('sections_unsupported');
  });

  it('handles non-string outcome values in legacy payloads without throwing', () => {
    const nullOutcome: ConfigStatus = {
      ...base,
      lastCommand: { id: 4, status: 'failed', detail: JSON.stringify({ outcomes: { 'policies.usb': null } }) },
    };
    expect(summarizeStatus(nullOutcome)).toEqual({ tone: 'alert', label: 'Apply failed' });

    const numericOutcome: ConfigStatus = {
      ...base,
      lastCommand: { id: 5, status: 'failed', detail: JSON.stringify({ outcomes: { 'policies.usb': 42 } }) },
    };
    expect(summarizeStatus(numericOutcome)).toEqual({ tone: 'alert', label: 'Apply failed' });

    const inSyncNonString: ConfigStatus = {
      ...base,
      inSync: true,
      appliedRevision: base.currentRevision,
      lastCommand: { id: 6, status: 'done', detail: JSON.stringify({ outcomes: { 'policies.usb': null, kiosk: 1 } }) },
    };
    expect(effectiveState(inSyncNonString)).toBe('in_sync');
  });

  it('matches server revision-guard rules in legacy fallback', () => {
    const revOther = 'b'.repeat(64);
    // Same-revision resend failed -> apply_failed even when inSync is true.
    expect(
      effectiveState({
        ...base,
        inSync: true,
        appliedRevision: base.currentRevision,
        lastCommand: {
          id: 7,
          status: 'failed',
          detail: JSON.stringify({ revision: base.currentRevision, outcomes: { 'policies.usb': 'failed: denied' } }),
        },
      }),
    ).toBe('apply_failed');

    // Stale failure for another revision -> ignored (in_sync when revisions match, out_of_sync when behind).
    expect(
      effectiveState({
        ...base,
        inSync: true,
        appliedRevision: base.currentRevision,
        lastCommand: {
          id: 8,
          status: 'failed',
          detail: JSON.stringify({ revision: revOther, outcomes: { 'policies.usb': 'failed: denied' } }),
        },
      }),
    ).toBe('in_sync');
    expect(
      effectiveState({
        ...base,
        inSync: false,
        appliedRevision: 'c'.repeat(64),
        lastCommand: {
          id: 9,
          status: 'failed',
          detail: JSON.stringify({ revision: revOther, outcomes: { 'policies.usb': 'failed: denied' } }),
        },
      }),
    ).toBe('out_of_sync');
  });
});
